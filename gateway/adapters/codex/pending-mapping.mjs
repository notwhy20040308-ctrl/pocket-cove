import { approvalDecision, fingerprint } from "../../contracts/pending-interactions.mjs";

const text = value => typeof value === "string" && value.trim().length > 0;
export const approvalMethods = new Set(["item/commandExecution/requestApproval", "item/fileChange/requestApproval", "item/tool/requestUserInput"]);

function approval(summary, subject, reason, choices, extra = {}) {
  return { kind: "approval", summary, approval: { subject, reason,
    decisions: choices.map(([id, , scope]) => approvalDecision(id, scope)), ...extra }, choices };
}

function command(p) {
  if ((p.kind ?? "command") !== "command" || !text(p.command) || !text(p.cwd)) return;
  const offered = p.availableDecisions ?? ["accept", "decline"];
  if (!Array.isArray(offered)) return;
  const choices = [];
  if (offered.includes("accept")) choices.push(["allow_once", "accept"]);
  if (offered.includes("decline")) choices.push(["deny", "decline"]);
  if (offered.includes("acceptForSession")) choices.push(["allow_session", "acceptForSession", "本会话原生审批缓存中匹配此命令的请求"]);
  const amendments = offered.filter(o => o && typeof o === "object" &&
    o.acceptWithExecpolicyAmendment && typeof o.acceptWithExecpolicyAmendment === "object");
  const prefix = p.proposedExecpolicyAmendment;
  const amendmentPrefix = amendments.length === 1 ? amendments[0].acceptWithExecpolicyAmendment.execpolicy_amendment : undefined;
  const validPrefix = (arr) => Array.isArray(arr) && arr.length > 0 && arr.every(text);
  if (validPrefix(prefix) && validPrefix(amendmentPrefix) &&
      amendmentPrefix.length === prefix.length && amendmentPrefix.every((part, i) => part === prefix[i])) {
    choices.push(["allow_always", amendments[0], "持久命令规则，将允许以后以这些参数开头的命令：" + JSON.stringify(prefix)]);
  }
  const details = ["工作目录 " + p.cwd, p.reason];
  if (p.additionalPermissions) details.push("额外权限 " + JSON.stringify(p.additionalPermissions));
  if (p.networkApprovalContext) details.push("网络目标 " + JSON.stringify(p.networkApprovalContext));
  if (p.environmentId) details.push("执行环境 " + p.environmentId);
  return approval("命令执行审批", p.command, details.filter(Boolean).join("\n"), choices, { command: p.command, cwd: p.cwd });
}

function files(p, changes) {
  const valid = Array.isArray(changes) && changes.length > 0 && changes.every(c => text(c?.path));
  const normalizedChanges = valid ? changes.map(c => ({
    ...c,
    kind: c.kind && typeof c.kind === "object" ? c.kind : { type: "unknown" },
    diff: typeof c.diff === "string" ? c.diff : "",
  })) : [];
  const paths = valid ? changes.map(c => c.path + (c.kind?.move_path ? " → " + c.kind.move_path : "")) : [];
  const choices = [];
  if (valid && !p.grantRoot) choices.push(["allow_once", "accept"]);
  choices.push(["deny", "decline"]);
  if (valid && !p.grantRoot) choices.push(["allow_session", "acceptForSession", "原生会话授权，后续匹配的文件修改请求可能直接放行。"]);
  return approval("文件修改审批", paths.length ? "修改文件：" + paths.join("、") : "文件修改请求",
    [p.reason, p.grantRoot && "原生请求写入根目录 " + p.grantRoot, !valid && "完整文件变更尚未到达，请在原端检查"]
      .filter(Boolean).join("\n") || "此工具请求写入所列文件。", choices, { preview: valid ? "complete" : "missing",
        ...(valid ? { changes: normalizedChanges } : {}) });
}

function questions(p) {
  if (p.isBlocking === false || !Array.isArray(p.questions) || !p.questions.length) return;
  const items = [];
  for (const q of p.questions) {
    if (!text(q?.id) || !text(q.question) || q.isSecret || items.some(i => i.id === q.id)) return;
    const native = q.options ?? [];
    if (!Array.isArray(native) || native.some(o => !text(o?.label)) || new Set(native.map(o => o.label)).size !== native.length) return;
    const options = native.map((o, i) => ({ id: "o" + i + "_" + fingerprint(o).slice(0,10), label: o.label, description: o.description }));
    items.push({ id: q.id, header: q.header, prompt: q.question, mode: options.length ? "single" : "text", options,
      required: true, skippable: false, sensitive: false, textPolicy: options.length ? q.isOther ? "supplement" : "none" : "required" });
  }
  return { kind: "question", summary: items[0].prompt.slice(0,96), question: { items } };
}

export function projectRequest(method, p, changes) {
  let view;
  if (method === "item/commandExecution/requestApproval") view = command(p);
  if (method === "item/fileChange/requestApproval") view = files(p, changes);
  if (method === "item/tool/requestUserInput") view = questions(p);
  if (!view || (view.choices && !view.choices.length) || Buffer.byteLength(JSON.stringify(view)) > 44 * 1024) return;
  return view;
}

export function nativeResult(view, answer) {
  if (view.kind === "approval") return { decision: view.choices.find(([id]) => id === answer.decision)[1] };
  const byId = new Map(answer.items.map(a => [a.id,a]));
  return { answers: Object.fromEntries(view.question.items.map(q => {
    const a = byId.get(q.id);
    const answers = (a.optionIds ?? []).map(id => q.options.find(o => o.id === id).label);
    if (a.text?.trim()) answers.push(answers.length ? "user_note: " + a.text : a.text);
    return [q.id, { answers }];
  })) };
}
