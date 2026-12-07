"""Pure domain Mission & Member snapshot projection and legacy /leases adapter (M-08..M-09)."""

from datetime import datetime, timezone
from pathlib import Path

from .errors import contained, realpath
from .swarm_state import derive_member_state, extract_headline, is_acceptance_ready, make_synthetic_id, safe_segment

_STATE_PRIORITY = {"attention": 0, "working": 1, "standby": 2, "ended": 3}


def _parse_iso(value):
    if not value:
        return None
    try:
        dt = datetime.fromisoformat(str(value).replace("Z", "+00:00"))
        return dt if dt.tzinfo else dt.replace(tzinfo=timezone.utc)
    except ValueError:
        return None


def _resolve_project_roots(projects):
    resolved = []
    seen = {}
    for proj in projects or ():
        wr = proj.get("write_root")
        if not wr:
            continue
        key = str(wr)
        norm_wr = seen.get(key)
        if norm_wr is None:
            norm_wr = realpath(wr)
            seen[key] = norm_wr
        resolved.append((proj.get("project") or proj.get("id"), norm_wr, len(key)))
    return resolved


def _infer_project_from_cwd(cwd, resolved_projects, cwd_cache=None):
    if not cwd:
        return "default"
    cwd_key = str(cwd)
    if cwd_cache is not None and cwd_key in cwd_cache:
        return cwd_cache[cwd_key]
    norm_cwd = realpath(cwd)
    best_name, best_len = None, -1
    for name, norm_wr, wr_len in resolved_projects:
        if wr_len > best_len and contained(norm_cwd, norm_wr):
            best_name, best_len = name, wr_len
    result = best_name or Path(cwd_key).name or "default"
    if cwd_cache is not None:
        cwd_cache[cwd_key] = result
    return result


def _resolve_subagent_mission(obs, *, obs_by_key, bound_by_session, changes_by_id, mission_windows, resolved_projects, cwd_cache):
    """4-level deterministic Mission grouping for native subagents with time-window disambiguation."""
    chain, visited = [], set()
    cur = obs.get("parent_session_key")
    while cur and cur not in visited and len(chain) < 8:
        visited.add(cur)
        chain.append(cur)
        parent_obs = obs_by_key.get(cur)
        cur = parent_obs.get("parent_session_key") if parent_obs else None

    obs_ts = _parse_iso(obs.get("created_at") or obs.get("updated_at"))
    for anc in chain:
        bound_ids = list(dict.fromkeys(bound_by_session.get(anc) or []))
        if not bound_ids:
            continue
        # P1-10: Resolve ALL candidate mission IDs (mapping child tasks to parent_id) before time-window disambiguation
        candidates = []
        for cid in bound_ids:
            ch = changes_by_id.get(cid)
            mid_cand = ch["parent_id"] if (ch and ch.get("parent_id")) else cid
            if mid_cand not in candidates:
                candidates.append(mid_cand)
        if len(candidates) == 1:
            return candidates[0], None
        if len(candidates) > 1 and obs_ts is not None:
            matched = []
            for mid in candidates:
                win = mission_windows.get(mid)
                if not win:
                    continue
                start_dt, end_dt, is_open = win
                lo = start_dt.timestamp() - 60 if start_dt else float("-inf")
                hi = end_dt.timestamp() + 60 if end_dt else float("inf")
                if lo <= obs_ts.timestamp() <= hi:
                    matched.append((0 if is_open else 1, -(start_dt.timestamp() if start_dt else 0), mid))
            if matched:
                matched.sort()
                return matched[0][2], None
        open_cands = [mid for mid in candidates if (mission_windows.get(mid) or (None, None, False))[2]]
        return (open_cands[0] if open_cands else candidates[0]), None

    root_key = obs.get("root_session_key") or (chain[-1] if chain else obs.get("parent_session_key") or obs["session_key"])
    root_obs = obs_by_key.get(root_key) or {}
    plat = root_obs.get("platform") or obs.get("platform") or "native"
    native_id = root_key.split(":", 1)[-1] if ":" in str(root_key) else str(root_key)
    vmid = make_synthetic_id("native", plat, native_id)
    return vmid, {
        "mission_id": vmid,
        "title": root_obs.get("title") or obs.get("title") or f"原生子代理编队 ({plat})",
        "project": _infer_project_from_cwd(root_obs.get("cwd") or obs.get("cwd"), resolved_projects, cwd_cache),
        "coordinator_session_key": root_key,
    }


def _build_lease_member(lease, m, changes_by_id, wd_by_change, obs_by_key):
    cid = lease["change_id"]
    ch = changes_by_id.get(cid) or {}
    wd = wd_by_change.get(cid) or {}
    wd_p = wd.get("payload") or {}
    obs = obs_by_key.get(lease.get("session_key")) or {}
    swarm_meta = ch.get("swarm") or {}
    budget = ch.get("budget") if isinstance(ch.get("budget"), dict) else {}
    cand = (ch.get("submitted_candidate") or {}).get("artifact") or {}
    facts = {
        "origin": lease.get("origin") or "agentbus",
        "role": lease.get("role") or "worker",
        "lease_status": lease.get("status"),
        "change_state": ch.get("state"),
        "session_status": obs.get("status") or wd_p.get("session_status"),
        "watchdog_state": wd.get("state"),
        "wait_reason": obs.get("wait_reason") or wd_p.get("wait_reason"),
        "pending_approval": obs.get("pending_approval") or wd_p.get("pending_approval"),
        "background_active": obs.get("background_active") or wd_p.get("background_active"),
        "pending_queue_count": obs.get("pending_queue_count") or wd_p.get("pending_queue_count") or 0,
        "pending_delivery_uncertain": obs.get("pending_delivery_uncertain") or wd_p.get("pending_delivery_uncertain"),
        "last_merge_conflicts": lease.get("last_merge_conflicts") or [],
        "execution_status": ch.get("execution_status"),
        "spawn_edge_status": obs.get("spawn_edge_status"),
        "mission_closed": m["mission_closed"],
        "session_key": lease.get("session_key"),
        "branch": lease.get("branch"),
        "acceptance_ready": is_acceptance_ready(ch),
        "worktree_clean": lease.get("worktree_clean"),
        "candidate_path": cand.get("path"),
        "handoff_result": (ch.get("handoff") or {}).get("result"),
        "landed_commit": lease.get("landed_commit") or swarm_meta.get("landed_commit"),
        "changed_files": lease.get("changed_files") or [],
        "live_headline": obs.get("headline") or wd_p.get("headline"),
        "last_progress_summary": ch.get("last_progress_summary"),
        "preview": obs.get("preview"),
        "archived": obs.get("archived"),
    }
    state, state_reason, outcome, actions, settle_ok = derive_member_state(facts)
    tokens_used = wd_p.get("tokens_used") if wd_p.get("tokens_used") is not None else obs.get("tokens_used")
    calls_total = wd_p.get("calls_total") if wd_p.get("calls_total") is not None else obs.get("calls_total")
    max_tokens = budget.get("max_total_tokens")
    return {
        "member_id": cid, "mission_id": m["mission_id"], "title": lease.get("title") or ch.get("title") or cid,
        "role": facts["role"], "origin": facts["origin"],
        "platform": lease.get("agent_platform") or swarm_meta.get("agent_platform") or "unknown",
        "session_key": lease.get("session_key"), "state": state, "state_reason": state_reason,
        "outcome": outcome, "settle_eligible": settle_ok,
        "headline": extract_headline(state, state_reason, outcome, facts),
        "artifact_ref": cand.get("path") or facts["landed_commit"],
        "usage": {
            "tokens_used": int(tokens_used) if tokens_used is not None else 0,
            "max_tokens": int(max_tokens) if isinstance(max_tokens, (int, float)) else None,
            "calls_total": int(calls_total) if calls_total is not None else 0,
            "model": wd_p.get("model") or obs.get("model") or swarm_meta.get("model"),
            "thinking": swarm_meta.get("thinking"),
            "occupied_tokens": wd_p.get("occupied_tokens"),
            "context_window_tokens": wd_p.get("context_window_tokens"),
        },
        "actions": actions, "updated_at": lease.get("updated_at") or "",
        "technical": {
            "lease_id": lease.get("id"), "change_id": cid, "lease_status": lease.get("status"),
            "change_state": ch.get("state"), "session_status": facts["session_status"],
            "watchdog_state": wd.get("state"), "branch": lease.get("branch"),
            "worktree_path": lease.get("worktree_path"), "write_scope": lease.get("write_scope") or [],
            "base_repo": lease.get("base_repo"), "base_commit": lease.get("base_commit"),
            "target_branch": lease.get("target_branch"), "run_id": lease.get("run_id"),
            "raw_total_tokens": wd_p.get("raw_total_tokens"), "cached_tokens": wd_p.get("cached_tokens"),
            "output_tokens": wd_p.get("output_tokens"), "budget": budget or None,
            "last_merge_conflicts": facts["last_merge_conflicts"],
        },
    }, settle_ok


def _build_native_member(obs, m, settled_members, *, parent_leases_ended=False, now=None):
    sk = obs["session_key"]
    plat = obs.get("platform") or "native"
    nid = sk.split(":", 1)[-1] if ":" in sk else sk
    member_id = make_synthetic_id("sub", plat, nid)
    facts = {
        "origin": "native_subagent", "role": "subagent", "lease_status": None, "change_state": None,
        "session_status": obs.get("status"), "watchdog_state": None, "wait_reason": obs.get("wait_reason"),
        "pending_approval": obs.get("pending_approval"), "background_active": obs.get("background_active"),
        "pending_queue_count": obs.get("pending_queue_count") or 0,
        "pending_delivery_uncertain": obs.get("pending_delivery_uncertain"),
        "spawn_edge_status": obs.get("spawn_edge_status"), "mission_closed": m["mission_closed"],
        "parent_leases_ended": parent_leases_ended,
        "session_key": sk, "archived": obs.get("archived"),
        "created_at": obs.get("created_at"), "updated_at": obs.get("updated_at"),
        "member_settlement": "completed" if (member_id in settled_members or sk in settled_members) else None,
        "live_headline": obs.get("headline"), "preview": obs.get("preview"),
    }
    state, state_reason, outcome, actions, settle_ok = derive_member_state(facts, now=now)
    return {
        "member_id": member_id, "mission_id": m["mission_id"], "title": obs.get("title") or member_id,
        "role": "subagent", "origin": "native_subagent", "platform": plat, "session_key": sk,
        "state": state, "state_reason": state_reason, "outcome": outcome, "settle_eligible": settle_ok,
        "headline": extract_headline(state, state_reason, outcome, facts), "artifact_ref": None,
        "usage": {
            "tokens_used": int(obs.get("tokens_used") or 0), "max_tokens": None,
            "calls_total": int(obs.get("calls_total") or 0), "model": obs.get("model"),
            "thinking": None, "occupied_tokens": None, "context_window_tokens": None,
        },
        "actions": actions, "updated_at": obs.get("updated_at") or "",
        "technical": {
            "lease_id": None, "change_id": None, "lease_status": None, "change_state": None,
            "session_status": obs.get("status"), "watchdog_state": None, "branch": None,
            "worktree_path": None, "write_scope": [], "parent_session_key": obs.get("parent_session_key"),
            "cwd": obs.get("cwd"), "spawn_edge_status": obs.get("spawn_edge_status"),
        },
    }, settle_ok


def project_swarm_snapshot(inputs, *, project=None, mission_id=None, state_filter=None, include_ended=True, include_native=True, now=None):
    """Single pure projection producing Mission[] + Member[] + summary + alerts."""
    now_dt = now or datetime.now(timezone.utc)
    leases = inputs.get("leases") or []
    watchdogs = inputs.get("watchdogs") or []
    observed = inputs.get("observed_subagents") or []
    mission_records = {m["mission_id"]: m for m in (inputs.get("mission_records") or [])}
    changes_by_id = {c["id"]: c for c in (inputs.get("changes") or [])}
    wd_by_change = {w["change_id"]: w for w in watchdogs}
    obs_by_key = {o["session_key"]: o for o in observed}
    projects = inputs.get("projects") or []
    resolved_projects = _resolve_project_roots(projects)
    cwd_cache = {}

    bound_by_session, lease_sessions, mission_windows = {}, set(), {}
    for ch in changes_by_id.values():
        owner = ch.get("owner")
        if isinstance(owner, str) and ":" in owner:
            bound_by_session.setdefault(owner, []).append(ch["id"])
        st = _parse_iso(ch.get("created_at") or ch.get("last_progress_at"))
        en = _parse_iso(ch.get("completed_at")) if ch.get("state") in {"done", "cancelled"} else None
        mission_windows[ch["id"]] = (st, en, ch.get("state") not in {"done", "cancelled"})
    for ss in inputs.get("sync_sessions") or []:
        ident = ss.get("identity") or {}
        if ss.get("enabled") and ident.get("provider") and ident.get("session") and ss.get("change_id"):
            bound_by_session.setdefault(f"{ident['provider']}:{ident['session']}", []).append(ss["change_id"])
    for r in inputs.get("runs") or []:
        if r.get("provider") and r.get("session"):
            bound_by_session.setdefault(f"{r['provider']}:{r['session']}", []).append(r["change_id"])
    for l in leases:
        if l.get("session_key"):
            lease_sessions.add(l["session_key"])
            bound_by_session.setdefault(l["session_key"], []).append(l["change_id"])

    missions_map = {}

    def _ensure_mission(mid, *, title=None, proj=None, coord=None, parent_change=None):
        m = missions_map.get(mid)
        if m is None:
            rec = mission_records.get(mid) or {}
            pc = parent_change or changes_by_id.get(mid)
            owner = (pc or {}).get("owner")
            coord_key = coord or (owner if isinstance(owner, str) and ":" in owner else None)
            m_closed = bool((pc and pc.get("state") in {"done", "cancelled"}) or rec.get("status") == "settled")
            m = {
                "mission_id": mid, "parent_id": mid if pc is not None else None,
                "title": title or (pc or {}).get("title") or rec.get("title") or mid,
                "parent_state": (pc or {}).get("state"),
                "project": proj or (pc or {}).get("project") or rec.get("project") or "default",
                "coordinator_session_key": coord_key, "mission_closed": m_closed,
                "updated_at": rec.get("updated_at") or "", "members": [], "_eligible_settle": 0,
                "_lease_total": 0, "_lease_ended": 0,
            }
            missions_map[mid] = m
        return m

    # P1-09: Deduplicate leases per change_id (prefer non-terminal lease, then latest updated_at) so member_id never collides
    _lease_rank = {"stop_pending": 0, "uncertain": 1, "landing": 2, "provisioning": 3, "active": 4, "landed": 5, "completed": 6, "aborted": 7}
    latest_lease_by_change = {}
    for lease in leases:
        cid = lease["change_id"]
        prev = latest_lease_by_change.get(cid)
        if prev is None:
            latest_lease_by_change[cid] = lease
        else:
            r_cur = (_lease_rank.get(lease.get("status"), 9), -(int(_parse_iso(lease.get("updated_at")).timestamp()) if _parse_iso(lease.get("updated_at")) else 0))
            r_prev = (_lease_rank.get(prev.get("status"), 9), -(int(_parse_iso(prev.get("updated_at")).timestamp()) if _parse_iso(prev.get("updated_at")) else 0))
            if r_cur < r_prev:
                latest_lease_by_change[cid] = lease

    for lease in latest_lease_by_change.values():
        if not include_native and (lease.get("origin") or "agentbus") == "native_subagent":
            continue
        ch = changes_by_id.get(lease["change_id"]) or {}
        pid = lease.get("parent_id") or ch.get("parent_id")
        proj = lease.get("project") or ch.get("project") or "default"
        mid = pid if pid else make_synthetic_id("standalone", proj)
        pc = changes_by_id.get(pid) if pid else None
        m = _ensure_mission(mid, title=(pc or {}).get("title") or (f"{proj} · 独立任务" if not pid else pid), proj=proj, parent_change=pc)
        member, settle_ok = _build_lease_member(lease, m, changes_by_id, wd_by_change, obs_by_key)
        m["members"].append(member)
        m["_eligible_settle"] += int(settle_ok)
        m["_lease_total"] += 1
        if lease.get("status") in {"landed", "completed", "aborted"}:
            m["_lease_ended"] += 1
        if member["updated_at"] > m["updated_at"]:
            m["updated_at"] = member["updated_at"]

    if include_native:
        for obs in observed:
            if obs["session_key"] in lease_sessions:
                continue
            mid, vmeta = _resolve_subagent_mission(
                obs, obs_by_key=obs_by_key, bound_by_session=bound_by_session,
                changes_by_id=changes_by_id, mission_windows=mission_windows,
                resolved_projects=resolved_projects, cwd_cache=cwd_cache,
            )
            m = _ensure_mission(mid, title=(mission_records.get(mid) or {}).get("title") or vmeta["title"], proj=vmeta["project"], coord=vmeta["coordinator_session_key"]) if vmeta else _ensure_mission(mid, parent_change=changes_by_id.get(mid))
            settled_set = set((mission_records.get(mid) or {}).get("settled_member_ids") or [])
            parent_leases_ended = m["_lease_total"] > 0 and m["_lease_total"] == m["_lease_ended"]
            member, settle_ok = _build_native_member(obs, m, settled_set, parent_leases_ended=parent_leases_ended, now=now_dt)
            m["members"].append(member)
            m["_eligible_settle"] += int(settle_ok)
            if member["updated_at"] > m["updated_at"]:
                m["updated_at"] = member["updated_at"]

    missions = []
    for m in missions_map.values():
        counts = {"total": len(m["members"]), "working": 0, "standby": 0, "attention": 0, "ended": 0}
        for mem in m["members"]:
            counts[mem["state"]] += 1
        all_leases_ended = m["_lease_total"] > 0 and m["_lease_total"] == m["_lease_ended"]
        if (m["mission_closed"] or all_leases_ended) and counts["working"] == 0 and counts["attention"] == 0:
            m_state = "ended"
        elif counts["attention"] > 0:
            m_state = "attention"
        elif counts["working"] > 0:
            m_state = "working"
        elif counts["standby"] > 0:
            m_state = "standby"
        else:
            m_state = "ended"
        m["members"].sort(key=lambda x: (_STATE_PRIORITY.get(x["state"], 9), x["member_id"]))
        eligible_cnt = m.pop("_eligible_settle")
        m.pop("_lease_total")
        m.pop("_lease_ended")
        out_m = {
            "mission_id": m["mission_id"], "parent_id": m["parent_id"], "title": m["title"],
            "parent_state": m["parent_state"], "project": m["project"],
            "coordinator_session_key": m["coordinator_session_key"], "state": m_state,
            "is_active": m_state != "ended", "counts": counts, "eligible_settle_count": eligible_cnt,
            "can_settle_all": counts["working"] == 0 and counts["attention"] == 0 and eligible_cnt > 0 and eligible_cnt == counts["standby"],
            "total_tokens": sum(x["usage"]["tokens_used"] for x in m["members"]),
            "total_calls": sum(x["usage"]["calls_total"] for x in m["members"]),
            "updated_at": m["updated_at"], "members": m["members"],
        }
        if (project and out_m["project"].casefold() != project.casefold()) or (mission_id and out_m["mission_id"] != mission_id):
            continue
        if (state_filter and out_m["state"] != state_filter) or (not include_ended and out_m["state"] == "ended"):
            continue
        missions.append(out_m)

    missions.sort(key=lambda x: x["updated_at"], reverse=True)
    missions.sort(key=lambda x: _STATE_PRIORITY.get(x["state"], 9))
    all_members = [mem for m in missions for mem in m["members"]]
    alerts_page = inputs.get("alerts_page") or {"alerts": [], "next_cursor": 0}
    return {
        "missions": missions,
        "summary": {
            "total_missions": len(missions),
            "active_missions": sum(1 for m in missions if m["state"] != "ended"),
            "ended_missions": sum(1 for m in missions if m["state"] == "ended"),
            "total_members": len(all_members),
            "working_members": sum(1 for x in all_members if x["state"] == "working"),
            "standby_members": sum(1 for x in all_members if x["state"] == "standby"),
            "attention_members": sum(1 for x in all_members if x["state"] == "attention"),
            "ended_members": sum(1 for x in all_members if x["state"] == "ended"),
            "total_tokens": sum(x["usage"]["tokens_used"] for x in all_members),
            "total_calls": sum(x["usage"]["calls_total"] for x in all_members),
        },
        "alerts": alerts_page["alerts"],
        "next_cursor": alerts_page["next_cursor"],
    }


__all__ = ["derive_member_state", "make_synthetic_id", "project_swarm_snapshot", "safe_segment"]
