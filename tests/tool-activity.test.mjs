import { test } from "node:test";
import assert from "node:assert/strict";
import { toolActivity } from "../gateway/adapters/history/tool-activity.mjs";
import { toolResult } from "../gateway/adapters/history/tool-display.mjs";

test("projects native and wrapped calls without patch bodies, file contents or complete commands", () => {
  const cases = [
    ["read_file", { path: "D:\\src\\project-context.mjs" }, "读取 · project-context.mjs"],
    ["exec_command", { cmd: 'rg -n "workspaceRoots" gateway' }, "搜索 · “workspaceRoots”"],
    ["functions.exec", 'const r = await tools.exec_command({cmd:"type gateway/worker.js"}); text(r)', "读取 · worker.js"],
    ["exec_command", {cmd: 'cd /d D:\\repo && rg -g "*.mjs" -e workspaceRoots'}, "搜索 · “workspaceRoots”"],
    ["apply_patch", "*** Begin Patch\n*** Update File: worker.js\n@@\n-x\n+y\n+z\n*** End Patch", "修改 · worker.js (+2/-1)"],
    ["spawn_agent", {task_name:"worker", message:"private prompt"}, "唤起子代理 · worker"],
    ["wait_agent", {target:"00000000-0000-4000-8000-000000000042"}, "等待子代理"],
    ["read_file", {path:".env"}, "读取"],
  ];
  for (const [name, raw, expected] of cases) assert.equal(toolActivity(name, raw).detailSummary, expected);
  assert.equal(toolResult([{type:"text", text:'{"exit_code":1,"output":"failed"}'}]).exitCode, 1);
  assert.equal(toolResult("Script error:\nTypeError").status, "failed");
});
