"""60s swarm stall, pending-approval, session-loss, and token-budget watchdog."""

from datetime import datetime, timezone
import json
from pathlib import Path
from urllib.error import HTTPError
from urllib.request import ProxyHandler, Request, build_opener

from ..domain.errors import digest, now
from ..domain.swarm_state import make_synthetic_id
from ..domain.views.presentation import reference
from ..storage.ledger import Runtime
from ..storage.swarm_store import (
    append_alert, get_lease, get_mission_record, get_watchdog, install_swarm, list_leases,
    put_lease, put_mission_record, put_observed_subagent, put_watchdog,
)
from . import git_worktree
from .swarm_land import is_stop_confirmed


def _safe_pos(value, default, cast):
    if value is None or isinstance(value, bool):
        return default
    try:
        num = cast(value)
        return num if num > 0 else default
    except (TypeError, ValueError):
        return default


def _safe_float(value, default):
    return _safe_pos(value, default, float)

def _safe_int(value, default):
    return _safe_pos(value, default, int)


def _safe_nonneg_int(value):
    if value is None or isinstance(value, bool):
        return None
    try:
        num = int(value)
        return num if num >= 0 else None
    except (TypeError, ValueError):
        return None


_WEBHOOK_OPENER = build_opener(ProxyHandler({}))
APPROVAL_COOLDOWN_S, STALL_COOLDOWN_S, LOST_COOLDOWN_S, DEFAULT_STALL_TIMEOUT_S, CATALOG_LIMIT = 300, 600, 600, 300, 100


def _parse_iso(value):
    if not value:
        return None
    try:
        parsed = datetime.fromisoformat(str(value).replace("Z", "+00:00"))
        return parsed if parsed.tzinfo else parsed.replace(tzinfo=timezone.utc)
    except ValueError:
        return None


def _cooldown_passed(last_iso, now_dt, cooldown_s):
    last_dt = _parse_iso(last_iso)
    return last_dt is None or (now_dt - last_dt).total_seconds() >= cooldown_s


class SwarmWatchdog:
    def __init__(self, ledger_root, bus_client, *, alert_webhook=None, clock=None, auto_stop_on_budget=False):
        self.ledger_root = ledger_root
        self.bus = bus_client
        self._last_probe = ""
        self.alert_webhook = alert_webhook
        self._clock = clock or (lambda: datetime.now(timezone.utc))
        self.auto_stop_on_budget = bool(auto_stop_on_budget)

    def tick(self):
        if self.bus is None:
            return {"checked": 0, "alerts": [], "diagnostics": [], "has_active": False}
        now_dt = self._clock()
        now_iso = now_dt.isoformat(timespec="microseconds")
        runtime = Runtime(self.ledger_root)
        emitted, diagnostics = [], []
        checked, has_active = 0, False
        try:
            install_swarm(runtime)
            leases = list_leases(runtime.db, statuses=("active",))
            for lease in leases:
                session_key = lease.get("session_key")
                if not session_key:
                    continue
                checked += 1
                try:
                    if self._inspect_lease(runtime, lease, session_key, now_dt, now_iso, emitted):
                        has_active = True
                except Exception as err:
                    cid = lease.get("change_id") or lease.get("id")
                    diagnostics.append({"change_id": cid, "session_key": session_key, "error": str(err)})
                    try:
                        prior = get_watchdog(runtime.db, cid) or {"payload": {}}
                        p = dict(prior.get("payload") or {})
                        p["last_diagnostic"] = str(err)[:240]
                        self._save_wd(runtime, cid, session_key, prior.get("state") or "healthy", prior.get("telemetry_etag"), p, now_iso)
                    except Exception:
                        pass
            observed_count, sub_active = self._observe_native_subagents(runtime, now_iso)
            has_active = has_active or sub_active
            return {"checked": checked, "alerts": emitted, "observed_subagents": observed_count, "diagnostics": diagnostics, "has_active": has_active, "last_tick_at": now_iso}
        finally:
            runtime.close()

    def _inspect_lease(self, runtime, lease, session_key, now_dt, now_iso, emitted):
        change = runtime.get("changes", lease["change_id"])
        if change["state"] in {"paused", "done", "cancelled"}:
            self._reconcile_ended_lease(runtime, change, lease, now_iso)
            return
        prior = get_watchdog(runtime.db, change["id"]) or {
            "change_id": change["id"], "session_key": session_key, "state": "healthy", "telemetry_etag": None,
            "payload": {"unreachable_count": 0, "stalled_rounds": 0, "budget_warned": False}, "updated_at": now_iso,
        }
        state_payload = dict(prior.get("payload") or {})
        if state_payload.get("generation") not in (None, change.get("generation")):
            state_payload["turn_aborted_count"] = 0
        state_payload["generation"] = change.get("generation")
        new_state = "healthy"
        try:
            status_doc = self.bus.get_status(session_key)
            if not isinstance(status_doc, dict):
                raise ValueError("status payload must be an object")
            state_payload["unreachable_count"] = 0
        except (HTTPError, OSError, TimeoutError, ValueError) as error:
            if isinstance(error, HTTPError):
                error.close()
            misses = int(state_payload.get("unreachable_count", 0)) + 1
            state_payload["unreachable_count"] = misses
            if misses >= 3:
                new_state = "session_lost"
                if _cooldown_passed(state_payload.get("last_lost_alert_at"), now_dt, LOST_COOLDOWN_S):
                    emitted.append(self._emit(runtime, change, lease, "session_lost", "warn", f"工蜂会话 {session_key} 连续 {misses} 次不可达", now_iso))
                    state_payload["last_lost_alert_at"] = now_iso
                    self._notify_coordinator(runtime, change, f"【APM 哨兵】任务 {reference(change['id'])} 工蜂 {session_key} 连续 {misses} 次不可达，请核对存活状态。")
            self._save_wd(runtime, change["id"], session_key, new_state, prior.get("telemetry_etag"), state_payload, now_iso)
            return

        state_payload["session_status"] = status_doc.get("status")
        state_payload["wait_reason"] = status_doc.get("waitReason")
        state_payload["pending_approval"] = status_doc.get("pendingApproval")
        ext = status_doc.get("extensions") if isinstance(status_doc.get("extensions"), dict) else {}
        state_payload["background_active"] = bool(ext.get("backgroundActive") or status_doc.get("backgroundActive"))
        pending_ops = status_doc.get("pendingOperations") or []
        if isinstance(pending_ops, list):
            # P1-02: Read canonical AgentBus `receiptState` (fallback `outcome`), never match None as queued
            def _op_state(op):
                return op.get("receiptState") or op.get("outcome") if isinstance(op, dict) else None
            state_payload["pending_queue_count"] = sum(1 for op in pending_ops if _op_state(op) in {"accepted", "queued"})
            state_payload["pending_delivery_uncertain"] = any(_op_state(op) == "uncertain" for op in pending_ops)
        if status_doc.get("headline"):
            state_payload["headline"] = str(status_doc["headline"])[:120]

        telemetry_etag = prior.get("telemetry_etag")
        try:
            telem, new_etag = self.bus.get_telemetry(session_key, include="overview", agent_scope="all", if_none_match=telemetry_etag)
            if new_etag:
                telemetry_etag = new_etag
            if isinstance(telem, dict):
                overview = telem.get("overview") if isinstance(telem.get("overview"), dict) else {}
                totals = overview.get("totals") if isinstance(overview.get("totals"), dict) else (telem.get("totals") if isinstance(telem.get("totals"), dict) else {})
                total_tokens = _safe_nonneg_int(totals.get("totalTokens"))
                if total_tokens is None and any(k in totals for k in ("inputTokens", "outputTokens")):
                    total_tokens = (_safe_nonneg_int(totals.get("inputTokens")) or 0) + (_safe_nonneg_int(totals.get("outputTokens")) or 0)
                elif total_tokens is None and any(k in totals for k in ("prompt", "output")):
                    prompt_t = _safe_nonneg_int(totals.get("prompt")) or 0
                    cached_t = _safe_nonneg_int(totals.get("cached")) or 0
                    output_t = _safe_nonneg_int(totals.get("output")) or 0
                    thinking_t = _safe_nonneg_int(totals.get("thinking")) or 0
                    total_tokens = max(0, prompt_t - cached_t) + output_t
                    state_payload.update(raw_total_tokens=prompt_t + output_t, cached_tokens=cached_t, output_tokens=output_t, thinking_tokens=thinking_t)
                if total_tokens is not None:
                    state_payload["tokens_used"] = total_tokens
                for src_k, dst_k in (("occupiedTokens", "occupied_tokens"), ("contextWindowTokens", "context_window_tokens")):
                    parsed = _safe_nonneg_int(overview.get(src_k))
                    if parsed is not None:
                        state_payload[dst_k] = parsed
                if overview.get("requestedModelId"):
                    state_payload["model"] = overview["requestedModelId"]
                calls = overview.get("calls") if isinstance(overview.get("calls"), dict) else {}
                calls_total = _safe_nonneg_int(calls.get("total"))
                if calls_total is not None:
                    state_payload["calls_total"] = calls_total
                alerts_list = telem.get("alerts") if isinstance(telem.get("alerts"), list) else []
                if any(isinstance(a, dict) and a.get("code") == "turn_aborted" for a in alerts_list):
                    state_payload["turn_aborted_count"] = int(state_payload.get("turn_aborted_count", 0)) + 1
        except (HTTPError, OSError, TimeoutError, ValueError, TypeError) as error:
            if isinstance(error, HTTPError):
                error.close()
            state_payload["last_telemetry_error"] = str(error)[:160]

        budget = change.get("budget") if isinstance(change.get("budget"), dict) else {}
        max_tokens = _safe_int(budget.get("max_total_tokens"), 0)
        warn_ratio = _safe_float(budget.get("warn_ratio", 0.8), 0.8)
        tokens_used = state_payload.get("tokens_used")
        if max_tokens > 0 and isinstance(tokens_used, (int, float)):
            if tokens_used >= max_tokens:
                new_state = "budget_exceeded"
                auto_stop = budget["auto_stop"] if isinstance(budget.get("auto_stop"), bool) else self.auto_stop_on_budget
                if auto_stop:
                    self._trip_budget_breaker(runtime, change, lease, int(tokens_used), int(max_tokens), now_iso)
                    detail = f"Token 消耗 {int(tokens_used)}/{int(max_tokens)} 已达上限，已自动暂停锁写域并急停工蜂"
                else:
                    detail = f"Token 消耗 {int(tokens_used)}/{int(max_tokens)} 已达上限（只读告警，请在工作台核对并手动急停）"
                    self._notify_coordinator(runtime, change, f"【APM 预算超限】任务 {reference(change['id'])} 已消耗 {int(tokens_used)}/{int(max_tokens)} Token，请核对是否急停。")
                emitted.append(self._emit(runtime, change, lease, "budget_exceeded", "critical", detail, now_iso))
                self._save_wd(runtime, change["id"], session_key, new_state, telemetry_etag, state_payload, now_iso)
                return
            if tokens_used >= max_tokens * warn_ratio and not state_payload.get("budget_warned"):
                new_state = "budget_warning"
                state_payload["budget_warned"] = True
                emitted.append(self._emit(runtime, change, lease, "budget_warning", "warn", f"Token 消耗已达 {int(tokens_used)}/{int(max_tokens)}（≥{int(warn_ratio * 100)}%）", now_iso))
                self._notify_coordinator(runtime, change, f"【APM 预算预警】任务 {reference(change['id'])} 已消耗 {int(tokens_used)}/{int(max_tokens)} Token。")

        wait_reason, pending_approval = status_doc.get("waitReason"), status_doc.get("pendingApproval")
        if wait_reason == "approval" or pending_approval:
            new_state = "pending_approval"
            first_seen = _parse_iso(state_payload.get("approval_since"))
            if first_seen is None:
                state_payload["approval_since"] = now_iso
            elif (now_dt - first_seen).total_seconds() >= 60 and _cooldown_passed(state_payload.get("last_approval_alert_at"), now_dt, APPROVAL_COOLDOWN_S):
                title = (pending_approval or {}).get("title") if isinstance(pending_approval, dict) else "工蜂等待权限或人工确认"
                emitted.append(self._emit(runtime, change, lease, "pending_approval", "high", title or "工蜂等待权限或人工确认", now_iso))
                state_payload["last_approval_alert_at"] = now_iso
            self._save_wd(runtime, change["id"], session_key, new_state, telemetry_etag, state_payload, now_iso)
            return
        state_payload.pop("approval_since", None)

        stall_timeout = _safe_int(budget.get("stall_timeout_seconds", DEFAULT_STALL_TIMEOUT_S), DEFAULT_STALL_TIMEOUT_S)
        session_status = status_doc.get("status")
        last_event = max([dt for dt in (_parse_iso(status_doc.get("lastEventAt")), _parse_iso(change.get("last_progress_at"))) if dt is not None], default=_parse_iso(lease.get("updated_at")))
        silent_s = (now_dt - last_event).total_seconds() if last_event else 0
        max_failures = _safe_int(budget.get("max_consecutive_failures"), 0)
        fail_count = self._recent_failure_count(runtime, change["id"], limit=max(20, max_failures + 10)) + int(state_payload.get("turn_aborted_count", 0))
        if max_failures > 0 and fail_count >= max_failures:
            new_state = "failure_breaker"
            self._trip_breaker(runtime, change, lease, now_iso, pause_source="watchdog:failure_breaker", abort_mode="failure_breaker", resume_condition=f"Consecutive failures reached limit ({fail_count}/{max_failures}); inspect worktree and resume explicitly", op_prefix="wd-fail-", interrupt_reason="consecutive_failures_exceeded")
            detail = f"连续失败/中断 {fail_count}/{max_failures} 次已达熔断阈值，已自动暂停并急停工蜂（保留 worktree 现场）"
            self._notify_coordinator(runtime, change, f"【APM 连续失败熔断】任务 {reference(change['id'])} 连续失败 {fail_count}/{max_failures} 次，已自动暂停并急停工蜂。")
            emitted.append(self._emit(runtime, change, lease, "failure_breaker", "critical", detail, now_iso))
            self._save_wd(runtime, change["id"], session_key, new_state, telemetry_etag, state_payload, now_iso)
            return
        if (session_status == "running" and silent_s >= stall_timeout) or fail_count >= 3:
            new_state = "stalled"
            rounds = int(state_payload.get("stalled_rounds", 0)) + 1
            state_payload["stalled_rounds"] = rounds
            reason = f"连续失败/中断 {fail_count} 次" if fail_count >= 3 else f"运行静默已达 {int(silent_s)}s（阈值 {stall_timeout}s）"
            if _cooldown_passed(state_payload.get("last_stall_alert_at"), now_dt, STALL_COOLDOWN_S):
                self._notify_coordinator(runtime, change, f"【APM 停滞告警】任务 {reference(change['id'])}（{session_key}）{reason}，建议核对进度、切换模型或执行 halt。")
                if rounds >= 2:
                    emitted.append(self._emit(runtime, change, lease, "stalled", "high", f"工蜂停滞升级：{reason}", now_iso))
                state_payload["last_stall_alert_at"] = now_iso
        else:
            state_payload["stalled_rounds"] = 0
        self._save_wd(runtime, change["id"], session_key, new_state, telemetry_etag, state_payload, now_iso)
        return bool(session_status in {"running", "busy", "streaming", "waiting"} or state_payload.get("background_active") or state_payload.get("pending_queue_count"))

    def _observe_native_subagents(self, runtime, stamp):
        if not hasattr(self.bus, "list_sessions"):
            return 0, False
        try:
            sessions = self.bus.list_sessions(platform="all", limit=CATALOG_LIMIT, include_subagents=True)
            if not isinstance(sessions, list):
                return 0, False
        except Exception:
            return 0, False
        by_key = {s.get("sessionKey") or s.get("id"): s for s in sessions if isinstance(s, dict)}
        active = runtime.db.execute("SELECT session_key,parent_session_key FROM swarm_observed_subagents "
                                    "WHERE status IN ('running','busy','streaming','waiting') AND archived=0 ORDER BY session_key")
        missing = [(key, parent) for key, parent in active if key not in by_key]
        probe = next((row for row in missing if row[0] > self._last_probe), missing[0] if missing else None)
        if probe and probe[1] and len(sessions) >= CATALOG_LIMIT:
            try:
                siblings = self.bus.list_sessions(platform="all", limit=CATALOG_LIMIT, include_subagents=True, parent_session_id=probe[1])
                by_key.update((s.get("sessionKey") or s.get("id"), s) for s in siblings if isinstance(s, dict))
            except Exception:
                pass
        count, any_active = 0, False
        runtime.db.execute("BEGIN IMMEDIATE")
        try:
            for sk, s in by_key.items():
                if not sk or not (s.get("sessionKind") == "subagent" or s.get("parentSessionId")):
                    continue
                parent_sk = s.get("parentSessionId")
                root_sk, seen = parent_sk, set()
                while root_sk and root_sk not in seen and len(seen) < 8:
                    seen.add(root_sk)
                    p = by_key.get(root_sk)
                    if not p or not p.get("parentSessionId"):
                        break
                    root_sk = p["parentSessionId"]
                ext = s.get("extensions") if isinstance(s.get("extensions"), dict) else {}
                plat = s.get("platform") or s.get("agent") or (sk.split(":", 1)[0] if ":" in sk else "native")
                root_obj = by_key.get(root_sk or parent_sk) or {}
                if root_obj and (root_obj.get("displayTitle") or root_obj.get("title")):
                    rkey, rplat = root_sk or parent_sk, root_obj.get("platform") or root_obj.get("agent") or plat
                    vmid = make_synthetic_id("native", rplat, rkey.split(":", 1)[-1] if ":" in str(rkey) else str(rkey))
                    em = get_mission_record(runtime.db, vmid) or {"mission_id": vmid, "status": "open"}
                    em.update(title=root_obj.get("displayTitle") or root_obj.get("title"), updated_at=stamp)
                    put_mission_record(runtime.db, em)
                bg_active = bool(ext.get("backgroundActive") or s.get("backgroundActive"))
                if s.get("status") in {"running", "busy", "streaming", "waiting"} or bg_active or s.get("pendingApproval"):
                    any_active = True
                put_observed_subagent(runtime.db, {
                    "session_key": sk, "root_session_key": root_sk or parent_sk, "parent_session_key": parent_sk,
                    "platform": plat, "cwd": s.get("cwd") or s.get("workspace"), "title": s.get("displayTitle") or s.get("title"),
                    "status": s.get("status"), "wait_reason": s.get("waitReason"), "pending_approval": s.get("pendingApproval"),
                    "background_active": bg_active, "headline": s.get("runHeadline") or s.get("headline"),
                    "preview": s.get("preview") or s.get("lastPreview"), "model": s.get("model") or s.get("modelId"),
                    "archived": bool(s.get("archived")),
                    "spawn_edge_status": s.get("spawnEdgeStatus") or (s.get("subagentMeta") or {}).get("edgeStatus"),
                    "created_at": s.get("createdAt") or s.get("updatedAt") or stamp, "updated_at": s.get("updatedAt") or stamp,
                })
                count += 1
            runtime.db.commit()
        except BaseException:
            runtime.db.rollback()
            raise
        if probe:
            self._last_probe = probe[0]
        if probe and probe[0] not in by_key:
            sk = probe[0]
            try:
                st_doc = self.bus.get_status(sk)
                st_val = st_doc.get("status") if isinstance(st_doc, dict) else None
                if not st_val:
                    return count, any_active
                if st_val in {"running", "busy", "streaming", "waiting"}:
                    any_active = True
                runtime.db.execute("UPDATE swarm_observed_subagents SET status=?, updated_at=? WHERE session_key=?", (st_val, stamp, sk))
                runtime.db.commit()
            except HTTPError as err:
                if err.code == 404:
                    runtime.db.execute("UPDATE swarm_observed_subagents SET status='idle', archived=1, updated_at=? WHERE session_key=?", (stamp, sk))
                    runtime.db.commit()
                err.close()
            except Exception:
                pass
        return count, any_active

    def _reconcile_ended_lease(self, runtime, change, lease, stamp):
        state = change["state"]
        target = None
        if state == "done":
            if lease.get("role") == "reviewer":
                target = "completed"
            elif (change.get("swarm") or {}).get("landed_commit"):
                target = "landed"
        elif state in {"paused", "cancelled"}:
            # P0-01/P0-02: Never overwrite stop_pending or release a bound session lease as aborted without stop confirmation
            target = "stop_pending" if lease.get("session_key") else "aborted"
        if target is None:
            return
        runtime.db.execute("BEGIN IMMEDIATE")
        try:
            # P0-02: Re-read fresh lease inside write tx (CAS on status=='active'); never clobber stop_pending/landing
            fresh = get_lease(runtime.db, lease["id"])
            if fresh is None or fresh.get("status") != "active":
                runtime.db.rollback()
                return
            fresh.update(status=target, updated_at=stamp)
            if target == "completed":
                fresh.setdefault("completed_at", change.get("completed_at") or stamp)
            elif target in {"aborted", "stop_pending"}:
                fresh.setdefault("abort_mode", state)
            put_lease(runtime.db, fresh)
            runtime.db.commit()
        except BaseException:
            runtime.db.rollback()
            raise
        if target == "completed" and lease.get("role") == "reviewer" and lease.get("worktree_path") and Path(lease["worktree_path"]).is_dir():
            git_worktree.remove_worktree(lease["base_repo"], lease["worktree_path"], force=True)

    def _trip_budget_breaker(self, runtime, change, lease, used, limit, stamp):
        self._trip_breaker(runtime, change, lease, stamp, pause_source="watchdog:budget_exceeded", abort_mode="budget_exceeded", resume_condition=f"Token budget exceeded ({used}/{limit}); raise budget and resume explicitly", op_prefix="wd-budget-", interrupt_reason="token_budget_exceeded")

    def _trip_breaker(self, runtime, change, lease, stamp, *, pause_source, abort_mode, resume_condition, op_prefix, interrupt_reason):
        """Pause change and emergency-stop worker while preserving worktree untouched for forensics."""
        runtime.db.execute("BEGIN IMMEDIATE")
        try:
            fresh = runtime.get("changes", change["id"])
            if fresh["state"] not in {"paused", "done", "cancelled"}:
                fresh.update(resume_state=fresh["state"], state="paused", pause_source=pause_source, resume_condition=resume_condition, active_run_id=None, generation=fresh["generation"] + 1, revision=fresh["revision"] + 1)
                runtime.put("changes", fresh)
            lease.update(status="stop_pending", abort_mode=abort_mode, updated_at=stamp)
            put_lease(runtime.db, lease)
            runtime.db.commit()
        except BaseException:
            runtime.db.rollback()
            raise
        try:
            stop_ok = is_stop_confirmed(self.bus.interrupt(lease["session_key"], operation_id=op_prefix + digest({"c": change["id"], "t": stamp})[:12], mode="emergency_stop", clear_queue=True, reason=interrupt_reason))
        except Exception:
            stop_ok = False
        if stop_ok:
            runtime.db.execute("BEGIN IMMEDIATE")
            try:
                lease.update(status="aborted", stop_confirmed=True, updated_at=now())
                put_lease(runtime.db, lease)
                runtime.db.commit()
            except BaseException:
                runtime.db.rollback()
                raise

    def _recent_failure_count(self, runtime, change_id, limit=20):
        rows = runtime.db.execute("SELECT kind FROM events WHERE json_extract(payload,'$.request.change_id')=? ORDER BY sequence DESC LIMIT ?", (change_id, limit)).fetchall()
        count = 0
        for (kind,) in rows:
            if kind == "report_failure":
                count += 1
            elif kind in {"progress", "submit", "complete", "resume"}:
                break
        return count

    def _notify_coordinator(self, runtime, change, text_msg):
        if not change.get("parent_id"):
            return
        try:
            coord_session = runtime.get("changes", change["parent_id"]).get("owner")
        except Exception:
            return
        if coord_session and ":" in str(coord_session):
            try:
                self.bus.send_message(coord_session, operation_id="wd-note-" + digest({"c": change["id"], "m": text_msg, "t": now()[:16]})[:16], text=text_msg[:300], mode="queue")
            except Exception:
                pass

    def _emit(self, runtime, change, lease, kind, severity, detail, stamp):
        alert_id = f"alert-{kind}-{digest({'c': change['id'], 'k': kind, 'b': stamp[:16]})[:12]}"
        payload = {"title": f"[{kind}] {change['title']} ({reference(change['id'])})", "detail": detail}
        runtime.db.execute("BEGIN IMMEDIATE")
        try:
            saved = append_alert(runtime.db, {"alert_id": alert_id, "kind": kind, "change_id": change["id"], "session_key": lease.get("session_key"), "severity": severity, "payload": payload, "created_at": stamp})
            runtime.db.commit()
        except BaseException:
            runtime.db.rollback()
            raise
        if self.alert_webhook and self.alert_webhook.get("url"):
            try:
                headers = {"Content-Type": "application/json"}
                if self.alert_webhook.get("header") and self.alert_webhook.get("token"):
                    headers[self.alert_webhook["header"]] = self.alert_webhook["token"]
                body = json.dumps({"sourceId": saved["alert_id"], "title": saved["payload"]["title"][:90], "detail": saved["payload"]["detail"][:240], "sessionId": saved.get("session_key")}, ensure_ascii=False).encode("utf-8")
                with _WEBHOOK_OPENER.open(Request(self.alert_webhook["url"], data=body, headers=headers, method="POST"), timeout=3):
                    pass
            except Exception:
                pass
        return saved

    @staticmethod
    def _save_wd(runtime, change_id, session_key, state, etag, payload, stamp):
        runtime.db.execute("BEGIN IMMEDIATE")
        put_watchdog(runtime.db, {"change_id": change_id, "session_key": session_key, "state": state, "telemetry_etag": etag, "payload": payload, "updated_at": stamp})
        runtime.db.commit()
