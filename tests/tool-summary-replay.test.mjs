import assert from "node:assert/strict";
import { appendFile, mkdir, mkdtemp, rm, rmdir, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import test from "node:test";
import { toolActivity } from "../gateway/adapters/history/tool-activity.mjs";
import { toolDisplay } from "../gateway/adapters/history/tool-display.mjs";
import { antigravityTrace, codexTrace, progressLog } from "../gateway/adapters/history/run-trace.mjs";
import { readTurnTools } from "../gateway/adapters/history/tool-trace.mjs";
import { buildProgress } from "../gateway/application/run-progress.mjs";

function check(name, raw, expected) {
  assert.equal(toolActivity(name, raw).detailSummary, expected);
  assert.equal(toolDisplay(name, raw), expected);
}

test("opened Codex turn returns all 175 activities across a long file without adjacent turns", async t => {
  const { file } = await transcript(t);
  const row = (type, payload) => JSON.stringify({ type, payload }) + "\n";
  const start = turn_id => row("event_msg", { type: "task_started", turn_id });
  const call = id => row("response_item", { type: "function_call", name: "exec_command", call_id: id, arguments: "{}" });
  const ids = Array.from({ length: 175 }, (_, i) => "call-" + i);
  const message = row("response_item", { type: "message", role: "assistant", id: "pick" });
  const filler = row("irrelevant", { data: "x".repeat(128 * 1024) });
  await writeFile(file, start("before") + call("outside") + start("selected") +
    call(ids[0]) + filler.repeat(65) + message + ids.slice(1).map(call).join("") +
    row("event_msg", { type: "task_complete", turn_id: "selected" }) + start("after") + call("other"));
  const result = await readTurnTools(file, "codex", "pick");
  assert.equal(result.availability, "recorded");
  assert.deepEqual(result.tools.map(tool => tool.id), ids);
});

test("opened Antigravity turn keeps every recorded tool from a single planner response", async t => {
  const { file } = await transcript(t);
  const calls = Array.from({ length: 175 }, (_, i) => ({ id: "ag-call-" + i, name: "run_command", args: { CommandLine: "git status" } }));
  const rows = [
    { step_index: 1, type: "USER_INPUT", source: "USER_EXPLICIT", content: "fixture" },
    { step_index: 2, type: "PLANNER_RESPONSE", source: "MODEL", status: "DONE", tool_calls: calls },
    { step_index: 3, type: "USER_INPUT", source: "USER_EXPLICIT", content: "next" },
  ];
  await writeFile(file, rows.map(row => JSON.stringify(row) + "\n").join(""));
  const result = await readTurnTools(file, "antigravity", "ag-2");
  assert.equal(result.availability, "recorded");
  assert.equal(new Set(result.tools.map(tool => tool.id)).size, 175);
});

test("shell setup, quoted operators, business actions and confidential arguments", () => {
  for (const prefix of ["", "chcp 65001>nul && ", '@chcp 65001 > NUL 2>&1 && cd /d "D:\\A && B" && ']) {
    for (const [cmd, expected] of [
      ['git -C "D:\\A && B" log --oneline --grep="a && b"', "查看提交记录"],
      ['type "docs/A && B.md"', "读取 · A && B.md"],
      ['git log -- docs/test.md', "查看提交记录 · test.md"],
      ['rg -g "*.js" -e workspaceRoots gateway', "搜索 · “workspaceRoots”"],
    ]) {
      check("exec_command", { cmd: prefix + cmd }, expected);
      check("run_command", { CommandLine: JSON.stringify(prefix + cmd) }, expected);
    }
  }
  for (const [cmd, expected] of [
    ['"git log && type docs/fake.md"', "运行本机命令"],
    ["chcp", "查看命令行编码"], ["chcp 65001>nul", "切换命令行编码 · UTF-8"],
    ["chcp 936", "切换命令行编码 · 936"],
    ["chcp 65001>nul && git log && type docs/test.md", "查看提交记录，成功后读取 · test.md"],
    ["git diff || git status", "查看代码差异，失败时查看工作区状态"],
    ['echo "git log && type docs/leak.md"', "输出文本"],
    ["type .env", "读取"], ["type D:\\secrets\\private.txt", "读取"],
    ["type keys/signing.p12", "读取"], ["rg sk-privateFixtureKey123 src", "搜索"],
    ["rg https://internal.example/a?x=y src", "搜索"], ["type %SECRET_FILE%", "读取"],
  ]) check("shell", { cmd }, expected);
});

test("script summaries bind literals to the actual tool argument and keep control flow explicit", () => {
  const invoke = cmd => 'tools.exec_command({cmd:' + JSON.stringify(cmd) + '})';
  const read = invoke("chcp 65001>nul && type docs/test.md"), log = invoke("git log"), status = invoke("git status");
  for (const [code, expected] of [
    ["const r = await " + read + "; text(r)", "读取 · test.md"],
    ['const decoy = {cmd:"type wrong.md"}; await ' + log, "查看提交记录"],
    ['const fake=/tools.exec_command\\(/; text("tools.apply_patch()")', "运行工具脚本"],
    ['await tools.exec_command({cmd:"type fake.md", ...options, command:"git log"})', "运行动态命令"],
    ['const unused = () => ' + read + '; await ' + log, "查看提交记录"],
    ['// ' + read + '\ntext(' + JSON.stringify(log) + ')', "运行工具脚本"],
    ['await tools.exec_command({cmd:"chcp 65001>nul && " + next})', "运行动态命令"],
    ['await tools.exec_command({cmd:"type docs/prefix" + suffix})', "运行动态命令"],
    ['await tools.exec_command({cmd:\x60type docs/\x24{file}\x60})', "运行动态命令"],
    ['await tools.exec_command({cmd:"git log", ...options})', "运行动态命令"],
    ['const prefix="chcp 65001>nul && "; const run=c=>tools.exec_command({cmd:prefix+c}); await run("git log")', "查看提交记录"],
    ['await Promise.all([' + [log,read,status].join(",") + '])', "脚本 · 查看提交记录、读取 test.md、查看工作区状态"],
    ['await Promise.all(["git log","type test.md"].map(cmd => tools.exec_command({cmd:"chcp 65001>nul && " + cmd})))', "脚本 · 查看提交记录、读取 test.md"],
    ['await Promise.all(orders.map(cmd => tools.exec_command({cmd:"chcp 65001>nul && " + cmd})))', "脚本可能执行 · 运行动态命令"],
    ['if (flag) await '+log+'; else await '+read, "脚本可能执行 · 查看提交记录、读取 test.md"],
    ['if (false) await '+read+'; await '+log, "查看提交记录"],
    ['await tools.exec_command({cmd: flag ? "git log" : "type docs/test.md"})', "脚本可能执行 · 查看提交记录、读取 test.md"],
    ['if (true) return; await '+read, "运行工具脚本"],
    ['const cmd="git log"; { const {cmd}=options; await tools.exec_command({cmd}) }', "运行动态命令"],
    ['const cmd="git log"; for (const cmd of jobs) await tools.exec_command({cmd})', "脚本可能执行 · 运行动态命令"],
    ['flag && '+read, "脚本可能执行 · 读取 test.md"],
    ['for (const f of files) await tools.exec_command({cmd:"type "+f})', "脚本可能执行 · 运行动态命令"],
    ['text(await inspectPreview())', "运行脚本 · inspectPreview"],
    ['await tools.exec_command({cmd:"git log"', "运行工具脚本"],
  ]) check("functions.exec", code, expected);
});

test("closed command batches survive tuple destructuring and spread beside opaque helpers", () => {
  const cases = [
    ['const rows=[["git","git log -2"],["docs","type docs/test.md"]];await Promise.allSettled(rows.map(async ([key,cmd])=>{const r=await tools.exec_command({cmd:"chcp 65001>nul && "+cmd});return r}));',
      "脚本 · 查看提交记录、读取 test.md"],
    ['const cmds=["git log","type docs/test.md"];const a=await Promise.allSettled([py("opaque"),...cmds.map(cmd=>tools.exec_command({cmd:"chcp 65001>nul && "+cmd}))]);',
      "脚本 · 查看提交记录、读取 test.md"],
    ['const py=eval(load("helper"));const cmds=["rg -n -e /pin -e patchSessionPin .","git worktree list --porcelain"];const out=await Promise.allSettled([py("a"),py("b"),...cmds.map(cmd=>tools.exec_command({cmd}))]);for(const row of out)text(row)',
      "脚本 · 搜索 “patchSessionPin”、列出 Git 工作树"],
    ['const py=eval(load("helper"));await Promise.allSettled([py("a"),py("b"),tools.exec_command({cmd:"dir /b docs & type docs/test.md"}),tools.exec_command({cmd:"type notes.md"})])',
      "脚本 · 列出目录，再读取 test.md、读取 notes.md"],
    ['const cmds=["git log","git status","type docs/test.md","rg workspaceRoots ."]; await Promise.allSettled([...cmds.map(cmd=>tools.exec_command({cmd}))])',
      "脚本 · 查看提交记录、读取 test.md、搜索 “workspaceRoots”…"],
    ['if (!ready) return; await tools.exec_command({cmd:"git log"})',
      "脚本可能执行 · 查看提交记录"],
    ['{if (ready) return; else if (done) return;} await tools.exec_command({cmd:"type docs/test.md"})',
      "脚本可能执行 · 读取 test.md"],
    ['try { if (!ready) return; } finally { text("check"); } await tools.exec_command({cmd:"git log"})',
      "脚本可能执行 · 查看提交记录"],
    ['if (ready) return; else throw error; await tools.exec_command({cmd:"git log"})', "运行工具脚本"],
    ['const py=eval(load("helper")); await py("opaque")', "运行工具脚本"],
    ['await py("opaque")', "运行工具脚本"],
  ];
  for (const [code, expected] of cases) check("functions.exec", code, expected);
});

test("mutable or escaped arrays and tuples have no static command targets", () => {
  const dynamic = "脚本可能执行 · 运行动态命令";
  const commands = 'const cmds=["git log"]; ';
  const map = 'await Promise.all(cmds.map(cmd=>tools.exec_command({cmd})))';
  for (const mutation of ['await populate(cmds);', 'cmds.push(next);', 'cmds[0]=next;', 'const alias=cmds;',
    'function change(){cmds.splice(0,1,next)} change();', 'eval(load("modifier"));']) {
    check("exec", commands + mutation + map, dynamic);
  }
  const tuples = 'const rows=[["key","git log"]]; ';
  const unpack = 'rows.map(([,cmd])=>tools.exec_command({cmd}))';
  for (const escape of ['publish(rows[0]);', 'rows[0][1]=next;', 'rows.map(row=>publish(row));',
    'rows.forEach((row,i,all)=>populate(all));']) {
    check("exec", tuples + escape + unpack, dynamic);
  }
  check("exec",'["git log","git status"].map((cmd,i,all)=>{all[1]=next; return tools.exec_command({cmd})})',dynamic);
  check("exec", tuples + 'rows.map(([,cmd])=>{cmd=next; return tools.exec_command({cmd})})', "运行动态命令");
  check("exec", commands + 'cmds.map(cmd=>{({cmd}=options); return tools.exec_command({cmd})})', "运行动态命令");
});

test("known searches survive unresolved directory prefixes and shadowed callback names", () => {
  const dispatch = 'cmd.map(cmd => tools.exec_command({cmd:"chcp 65001 >nul && " + cmd}))';
  const two = 'const k=load("root"),cmd=[`rg -n -A 5 AppUpdateSheet ${k}ui`,`rg -e ThemeMount ${k}app`];';
  check("exec", two + dispatch, "搜索 · “AppUpdateSheet”、“ThemeMount”");
  check("exec", two + 'mutate(cmd);' + dispatch, "脚本可能执行 · 运行动态命令");
  check("exec", 'const cmd=[unknown,"git status"];' + dispatch, "脚本 · 运行动态命令、查看工作区状态");
  check("exec", 'const root="docs/"; tools.exec_command({cmd:`type ${root}settings.md`})', "读取 · settings.md");
  check("exec", 'tools.exec_command({cmd:`rg -e Half${term} src`})', "运行动态命令");
  check("exec", 'tools.exec_command({cmd:`rg -e Foo ${getPath()}`})', "运行动态命令");
});

async function transcript(t) {
  const base = process.env.AGENT_POCKET_EVIDENCE ?? tmpdir();
  await mkdir(base, { recursive: true });
  const dir = await mkdtemp(join(base, "tool-summary-replay-"));
  const file = join(dir, "synthetic.jsonl");
  if (!process.env.AGENT_POCKET_EVIDENCE) t.after(async () => {
    await rm(file, { force: true });
    await rmdir(dir);
  });
  return { dir, file };
}

test("one native call keeps its ID, summary, duration and observed exit across live progress and completed history", async t => {
  const { dir, file } = await transcript(t);
  const sid = "codex:sample", turnId = "turn-a";
  const at = ms => new Date(Date.UTC(2026, 10, 29, 4, 45) + ms).toISOString();
  const row = (type, payload, ms) => JSON.stringify({ type, payload, timestamp: at(ms) }) + "\n";
  const cases = [
    ["exec_command", {cmd: "chcp 65001>nul && git log --oneline"}, "查看提交记录", 0, 978],
    ["exec_command", {cmd: "type docs/test.md"}, "读取 · test.md", 1, 1100],
    ["exec", 'text(await tools.exec_command({cmd:"chcp 65001>nul && "+which}))', "运行动态命令", null, 1400],
    ["exec", 'await Promise.all([tools.exec_command({cmd:"git log"}), tools.exec_command({cmd:"type docs/test.md"}), tools.exec_command({cmd:"git status"})])',
      "脚本 · 查看提交记录、读取 test.md、查看工作区状态", null, 1300],
    ["exec_command", {cmd:'chcp 65001>nul && type "docs/A && B.md"'}, "读取 · A && B.md", 0, 1600],
  ];
  const start = row("event_msg", {type:"task_started", turn_id:turnId}, 0);
  const user = row("response_item", {type:"message", role:"user", id:"original", content:[]}, 1);
  const calls = cases.map(([name, arg], i) => row("response_item", name === "exec"
    ? {type:"custom_tool_call", call_id:"c"+i, name, input:arg}
    : {type:"function_call", call_id:"c"+i, name, arguments:JSON.stringify(arg)}, 10+i));
  await writeFile(file, [start,user,...calls].join(""));
  const read = progressLog(codexTrace);
  const session = {id:sid, agent:"codex", currentTurnId:turnId, status:"running"};
  const snapshot = async () => buildProgress(session, (await read(file,sid)).turn.snapshot());
  const initial = await snapshot();
  for (const [i, item] of initial.activities.entries()) {
    assert.equal(item.detailSummary, cases[i][2]);
    assert.equal(item.title, item.detailSummary);
    assert.equal(item.state, "running");
    assert.equal(item.exitCode, undefined);
  }
  const results = cases.map(([name,, , code, ms], i) => row("response_item", {
    type: name === "exec" ? "custom_tool_call_output" : "function_call_output", call_id:"c"+i,
    output: code === null ? "Script completed" : {exit_code:code, output:"private-sentinel"},
  }, 10+i+ms));
  // Preserve causal order of the fixture without assuming concurrent calls finish in dispatch order.
  await appendFile(file, results.sort((a,b) => JSON.parse(a).timestamp.localeCompare(JSON.parse(b).timestamp)).join(""));
  const finished = await snapshot();
  await appendFile(file, row("event_msg", {type:"task_complete", turn_id:turnId}, 2500));
  const history = await readTurnTools(file,"codex","original");
  assert.equal(history.complete,true);
  for (const rows of [finished.activities, history.tools]) {
    assert.equal(rows.length, cases.length);
    for (const [i, item] of rows.entries()) {
      assert.equal(item.id,"c"+i);
      assert.equal(item.title,cases[i][2]);
      assert.equal(item.detailSummary,cases[i][2]);
      assert.equal(item.state ?? item.status,cases[i][3] === 1 ? "failed" : "returned");
      assert.equal(item.exitCode,cases[i][3] ?? undefined);
      assert.equal(item.durationMs,cases[i][4]);
    }
    assert.doesNotMatch(JSON.stringify(rows),/private-sentinel|chcp|docs[\\/]/);
  }
  if (process.env.AGENT_POCKET_EVIDENCE) {
    await writeFile(join(dir,"wire.json"), JSON.stringify({initial,finished,history},null,2));
    t.diagnostic(dir);
  }
});

test("Antigravity keeps the summary from scheduling to the recorded result", async t => {
  const { file, dir } = await transcript(t);
  const ag = (step_index, type, ms, extra) => JSON.stringify({step_index, type, source:"MODEL", status:"DONE",
    created_at:new Date(Date.UTC(2026,10,29,4,45) + ms).toISOString(), ...extra}) + "\n";
  const sid = "antigravity:sample", id = "ag-log-call";
  await writeFile(file, ag(1,"USER_INPUT",0,{source:"USER_EXPLICIT",content:"fixture"}) +
    ag(2,"PLANNER_RESPONSE",100,{tool_calls:[{id,name:"run_command",
      args:{CommandLine:JSON.stringify('chcp 65001>nul && git -C "D:/A && B" log -- docs/test.md')}}]}));
  const read = progressLog(antigravityTrace);
  const snapshot = async () => buildProgress({id:sid,agent:"antigravity",status:"running"}, (await read(file,sid)).turn.snapshot());
  const initial = await snapshot();
  assert.equal(initial.activities[0].state,"scheduled");
  assert.equal(initial.activities[0].detailSummary,"查看提交记录 · test.md");
  await appendFile(file,ag(3,"RUN_COMMAND",1190,{call_id:id,output:{exitCode:2,output:"private-result"}}));
  const finished = await snapshot();
  await appendFile(file,ag(4,"PLANNER_RESPONSE",1300,{content:"done"}));
  const history = await readTurnTools(file,"antigravity","ag-1");
  assert.ok(history.complete);
  for (const item of [finished.activities[0],history.tools[0]]) {
    assert.equal(item.id,id);
    assert.equal(item.title,initial.activities[0].detailSummary);
    assert.equal(item.detailSummary,item.title);
    assert.equal(item.state ?? item.status,"failed");
    assert.equal(item.exitCode,2);
    assert.equal(item.durationMs,1090);
    assert.doesNotMatch(JSON.stringify(item),/private-result|D:\/|chcp/);
  }
  if (process.env.AGENT_POCKET_EVIDENCE) {
    await writeFile(join(dir,"wire.json"),JSON.stringify({initial,finished,history},null,2));
    t.diagnostic(dir);
  }
});

test("Antigravity only restores planner records belonging to the selected turn", async t => {
  const { file } = await transcript(t);
  const ag = (step_index, type, fields) => JSON.stringify({
    step_index, type, status: "DONE", source: "MODEL", ...fields,
  }) + "\n";
  const input = i => ag(i, "USER_INPUT", { source: "USER_EXPLICIT", content: "fixture" });
  const slow = i => ag(i, "PLANNER_RESPONSE", { truncated_fields: ["tool_calls"] });
  await writeFile(file, input(100) + slow(101) + input(120) + slow(121) +
    ag(122, "RUN_COMMAND", { call_id: "selected", output: { exitCode: 0 } }) +
    ag(123, "PLANNER_RESPONSE", { content: "done" }) + input(140) + slow(141));
  const calls = [];
  const trace = await readTurnTools(file, "antigravity", "ag-123", { restore(row) {
    if (!row.truncated_fields) return row;
    calls.push(row.step_index);
    return { ...row, truncated_fields: [], tool_calls: [{ id: "selected", name: "run_command", args: { CommandLine: "git status" } }] };
  } });
  assert.deepEqual(calls, [121]);
  assert.equal(trace.availability, "recorded");
  assert.equal(trace.complete, true);
  assert.deepEqual(trace.tools.map(tool => [tool.id, tool.status]), [["selected", "returned"]]);
});

test("Antigravity preserves a reply anchor beyond the first window of a long first turn", async t => {
  const { file } = await transcript(t);
  const ag = (step_index, type, fields) => JSON.stringify({
    step_index, type, status: "DONE", source: "MODEL", ...fields,
  }) + "\n";
  const filler = ag(2, "SYSTEM_MESSAGE", { content: "x".repeat(1024 * 1024) });
  await writeFile(file, ag(1, "USER_INPUT", { source: "USER_EXPLICIT", content: "fixture" }) +
    filler.repeat(9) + ag(11, "PLANNER_RESPONSE", {
      tool_calls: [{ id: "late", name: "run_command", args: { CommandLine: "git status" } }],
    }) + ag(12, "RUN_COMMAND", { call_id: "late", output: { exitCode: 0 } }) +
    ag(13, "PLANNER_RESPONSE", { content: "done" }));
  const trace = await readTurnTools(file, "antigravity", "ag-13");
  assert.equal(trace.availability, "recorded");
  assert.equal(trace.complete, true);
  assert.deepEqual(trace.tools.map(tool => [tool.id, tool.status]), [["late", "returned"]]);
});
