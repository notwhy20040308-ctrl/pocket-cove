import { approvalDecision, fingerprint } from "../../contracts/pending-interactions.mjs";

const text = x => typeof x === "string" && x.trim().length > 0;
const once = "PERMISSION_SCOPE_ONCE";
const conversation = "PERMISSION_SCOPE_CONVERSATION";
const global = "PERMISSION_SCOPE_GLOBAL";

export function approvalPayload(step, branch) {
  const spec = step.requestedInteraction?.[branch];
  if (!spec) return;
  const answers = new Map();
  const decisions = [];
  function offer(id, result, scope) {
    answers.set(id,result);
    decisions.push(approvalDecision(id,scope));
  }
  let subject, reason;
  if (branch === "runCommand") {
    const tool = step.runCommand ?? step.generic?.result?.payload;
    const cmd = tool?.proposedCommandLine;
    if (!text(cmd)) return;
    subject = cmd;
    reason = [tool.cwd && "工作目录 " + tool.cwd, "执行此命令"].filter(Boolean).join("\n");
    for (const [id,confirm] of [["allow_once",true],["deny",false]])
      offer(id,{ confirm, proposedCommandLine: cmd, submittedCommandLine: cmd });
  } else if (branch === "permission") {
    const { action, target } = spec.resource ?? {};
    if (!text(action) || !text(target) || action === "escalate_admin") return;
    const ruleOnly = ["ask_permission","ask_custom_permission"].includes(step.metadata?.toolCall?.name);
    subject = action + "(" + target + ")";
    reason = [spec.actionDescription, spec.reason, spec.shellName, spec.triggerSource?.detail,
      action === "unsandboxed" && "原生请求在沙箱外访问磁盘与网络"].filter(Boolean).join("\n") || "原生工具请求访问此资源。";
    if (!ruleOnly) offer("allow_once",{ allow:true, scope:once });
    // Persistent grants follow the desktop's exact action(pattern) encoding.
    // Connect omits empty repeated approvalScopeFilter when all scopes are permitted,
    // and standard MCP/resource prompts carry triggerSource.type === "TYPE_EFFECTIVE_GRANT".
    const filter = spec.approvalScopeFilter;
    const suggestion = spec.persistSuggestionType ?? "";
    const triggerType = spec.triggerSource?.type ?? "";
    const forceAsk = Boolean(spec.triggerSource) && triggerType !== "TYPE_EFFECTIVE_GRANT";
    const scopes = Array.isArray(filter) && filter.length > 0 ? filter : [conversation, global];
    if (!suggestion.endsWith("_BLOCKED") && !forceAsk &&
        !(suggestion.endsWith("_SUGGESTED") && !text(spec.suggestedPersistPattern))) {
      const pattern = suggestion.endsWith("_SUGGESTED") ? spec.suggestedPersistPattern : target;
      const rule = action + "(" + pattern + ")";
      if (scopes.includes(conversation) && action !== "custom")
        offer("allow_session",{ allow:true,scope:conversation,persistGrants:{allow:[rule]} }, "本次对话：" + rule);
      if (scopes.includes(global))
        offer("allow_always",{ allow:true,scope:global,persistGrants:{allow:[rule]} }, "所有项目的全局持久规则：" + rule);
    }
    offer("deny",{ allow:false, scope:once });
  } else if (branch === "filePermission") {
    if (!text(spec.absolutePathUri)) return;
    subject = (spec.isDirectory ? "访问目录 " : "访问文件 ") + spec.absolutePathUri;
    reason = spec.blockReason ?? "原生工具请求访问此路径。";
    for (const [id,allow] of [["allow_once",true],["deny",false]])
      offer(id,{ allow, scope:once, absolutePathUri:spec.absolutePathUri });
  } else return;
  const approval = { subject, reason, decisions };
  if (Buffer.byteLength(JSON.stringify(approval)) > 42 * 1024) return;
  return { answers, approval };
}

// Connect omits protobuf default scalars and empty repeated fields from readback.
export function approvalHash(branch, result) {
  if (branch === "runCommand") return fingerprint([branch, result.confirm ?? false, result.proposedCommandLine ?? "",
    result.submittedCommandLine ?? "", result.sandboxOverride ?? null]);
  if (branch === "filePermission") return fingerprint([branch,result.allow ?? false,result.scope,result.absolutePathUri]);
  return fingerprint([branch,result.allow ?? false,result.scope,result.editedTarget ?? "",result.persistGrants?.allow ?? [],
    result.persistGrants?.deny ?? [],result.sandboxOverride ?? null]);
}
