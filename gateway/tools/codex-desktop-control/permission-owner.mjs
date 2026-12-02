import { createHash, randomUUID } from "node:crypto";
import { EventEmitter, once } from "node:events";
import { approvalPolicies, sandboxes } from "../../contracts/session-permissions.mjs";
import { nativeSandbox, permissionValues } from "../../adapters/codex/permission-values.mjs";

const validId = /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i;
const loaded = new Set(["idle", "active"]);
const own = (value, keys) => value && typeof value === "object" && !Array.isArray(value) &&
  Object.keys(value).every(key => keys.includes(key));

export function initialDesktopSettings(resumed, id) {
  if (resumed?.thread?.id !== id || resumed.thread.status?.type !== "idle") return;
  const { sandbox, approvalPolicy, approvalsReviewer, collaborationMode, cwd, model, modelProvider,
    reasoningEffort, activePermissionProfile, disabledPluginIds, multiAgentMode, serviceTier, personality } = resumed;
  const normalized = permissionValues(sandbox, approvalPolicy);
  if (!normalized.sandbox || !normalized.approvalPolicy || !approvalsReviewer ||
      !collaborationMode?.settings || ![cwd, model, modelProvider].every(value => typeof value === "string")) return;
  // The native thread/started notification only contains a Thread. Deliver the
  // owner's actual settings through the same notification consumed for a change.
  return { method: "thread/settings/updated", params: { threadId: id, threadSettings: {
    sandboxPolicy: sandbox, approvalPolicy, approvalsReviewer, collaborationMode, cwd, model, modelProvider,
    effort: reasoningEffort, activePermissionProfile, disabledPluginIds, multiAgentMode, serviceTier, personality,
    environments: resumed.thread.environments,
  } } };
}

export function permissionOwner() {
  const snapshots = new Map();
  const events = new EventEmitter();
  const epoch = randomUUID();
  let serial = 0;

  function observe(id, source) {
    if (!validId.test(id ?? "") || !source) return;
    const raw = source.sandboxPolicy ?? source.sandbox;
    const approval = source.approvalPolicy;
    const profile = source.activePermissionProfile ?? null;
    const values = permissionValues(raw, approval);
    if (!values.sandbox || !values.approvalPolicy) return;
    const key = JSON.stringify([raw, approval, profile]);
    if (snapshots.get(id)?.key === key) return;
    const revision = createHash("sha256").update(JSON.stringify([epoch, id, ++serial, key])).digest("hex").slice(0, 32);
    snapshots.delete(id);
    if (snapshots.size >= 1024) snapshots.delete(snapshots.keys().next().value);
    snapshots.set(id, { key, view: { ...values, revision, namedProfile: profile?.id ?? null } });
    events.emit(id);
  }

  function packet(value, method) {
    if (value.method === "thread/settings/updated") observe(value.params?.threadId, value.params?.threadSettings);
    if (value.method === "thread/status/changed" && value.params?.status?.type === "notLoaded")
      snapshots.delete(value.params.threadId);
    if (["thread/start", "thread/resume"].includes(method)) {
      const result = value.result;
      observe(result?.thread?.id, result);
    }
  }

  async function read(params, rpc, deadline) {
    if (!own(params, ["threadId"]) || !validId.test(params.threadId ?? ""))
      return { error: { code: "INVALID_PERMISSIONS" } };
    const { threadId } = params;
    const reply = await rpc("thread/read", { threadId, includeTurns: false }, deadline);
    const thread = reply?.result?.thread;
    if (thread?.id !== threadId) return { error: { code: "PERMISSIONS_OWNER_UNAVAILABLE" } };
    return { result: { status: thread.status?.type, permission: loaded.has(thread.status?.type) ?
      snapshots.get(threadId)?.view ?? null : null } };
  }

  async function update(params, rpc, deadline) {
    const { threadId, expectedRevision, sandbox, approvalPolicy } = params ?? {};
    if (!own(params, ["threadId", "expectedRevision", "sandbox", "approvalPolicy"]) ||
        !validId.test(threadId ?? "") || typeof expectedRevision !== "string" || !/^[0-9a-f]{32}$/.test(expectedRevision) ||
        (sandbox === undefined && approvalPolicy === undefined) ||
        (sandbox !== undefined && !sandboxes.includes(sandbox)) ||
        (approvalPolicy !== undefined && !approvalPolicies.includes(approvalPolicy)))
      return { error: { code: "INVALID_PERMISSIONS" } };
    const observed = await read({ threadId }, rpc, deadline);
    const before = observed.result?.permission;
    if (!before || before.revision !== expectedRevision)
      return observed.error ? observed : { error: { code: "PERMISSIONS_CHANGED" } };

    const desired = { sandbox: sandbox ?? before.sandbox, approvalPolicy: approvalPolicy ?? before.approvalPolicy };
    const changeSandbox = desired.sandbox !== before.sandbox ||
      (sandbox !== undefined && before.namedProfile !== null && !before.namedProfile.startsWith(":"));
    const changeApproval = desired.approvalPolicy !== before.approvalPolicy;
    if (!changeSandbox && !changeApproval) return observed;

    const reply = await rpc("thread/settings/update", { threadId,
      ...(changeSandbox && { sandboxPolicy: nativeSandbox(desired.sandbox) }),
      ...(changeApproval && { approvalPolicy: desired.approvalPolicy }) }, deadline);
    if (reply?.error) return { error: { code: "PERMISSIONS_REJECTED" } };
    if (!reply || !Object.hasOwn(reply, "result")) return { error: { code: "PERMISSIONS_UNCONFIRMED" } };
    const confirmed = () => {
      const after = snapshots.get(threadId)?.view;
      return after && after.revision !== expectedRevision &&
        after.sandbox === desired.sandbox && after.approvalPolicy === desired.approvalPolicy ? after : undefined;
    };
    if (!confirmed()) {
      const remaining = Math.max(1, Math.min(500, Number.isFinite(deadline) ? deadline - Date.now() : 500));
      const controller = new AbortController();
      const timer = setTimeout(() => controller.abort(), remaining);
      try {
        await once(events, threadId, { signal: controller.signal });
      } catch {
        // Timed out waiting for settings confirmation.
      } finally {
        clearTimeout(timer);
      }
    }
    const after = confirmed();
    return after ? { result: { status: observed.result.status, permission: after } } :
      { error: { code: "PERMISSIONS_UNCONFIRMED" } };
  }

  return { packet, read, update };
}
