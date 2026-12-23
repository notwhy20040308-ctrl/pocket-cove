import assert from "node:assert/strict";
import test from "node:test";
import { pendingOwner } from "../../gateway/adapters/codex/pending-owner.mjs";
import { codexRpc } from "../../gateway/adapters/codex/rpc.mjs";
import { discoverPlatforms } from "../../gateway/http/runtime-routes.mjs";
import { projectRequest } from "../../gateway/adapters/codex/pending-mapping.mjs";
import { codexPendingPort } from "../../gateway/adapters/codex/pending-port.mjs";
import { questionPort } from "../../gateway/adapters/antigravity/pending-interactions.mjs";
import { validateAnswer } from "../../gateway/contracts/pending-interactions.mjs";

const cmd = "item/commandExecution/requestApproval", file = "item/fileChange/requestApproval", ask = "item/tool/requestUserInput";
const identity = { threadId:"thread", turnId:"turn", itemId:"item" };
const prefix = ["format","--check"], persistent = { acceptWithExecpolicyAmendment: { execpolicy_amendment: prefix } };
const command = { ...identity, command:"format --check", cwd:"D:/qa", reason:"检查格式", proposedExecpolicyAmendment:prefix,
  availableDecisions:["decline","accept","acceptForSession",persistent] };
function create(lane="desktop") {
  const writes = [];
  const owner = pendingOwner({lane,sessionKey:id=>"codex:"+id,write:p=>writes.push(p)});
  return { owner, writes, list:()=>owner.observePending().rows,
    request:(id,method,params)=>owner.packet({id,method,params}),
    resolved:id=>owner.packet({method:"serverRequest/resolved",params:{threadId:"thread",requestId:id}}) };
}
test("typed Codex callback ids arbitrate on their original stdio and wait for native resolution", () => {
  const f=create(), desktopResult={id:7,result:{decision:"decline"}};
  f.request(7,cmd,command);f.request("7",cmd,{...command,approvalId:"different"});
  const [a,b]=f.list();assert.notEqual(a.key,b.key);
  assert.equal(f.owner.desktopReply(desktopResult),false);
  assert.deepEqual(f.owner.answer(a.binding,a.nativeRevision,{kind:"approval",decision:"allow_once"},"already-answered"),{changed:true});
  f.resolved(7);
  assert.equal(f.owner.readPending(a.binding).resolvedBy,"desktop");
  const submitted=f.owner.answer(b.binding,b.nativeRevision,{kind:"approval",decision:"allow_once"},"op-mobile");
  assert.deepEqual(f.writes,[{id:"7",result:{decision:"accept"}}]);assert.ok(submitted.acceptedHash);
  assert.equal(f.owner.readPending(b.binding).closed,undefined);
  assert.equal(f.owner.desktopReply({id:"7",result:{decision:"decline"}}),true);
  f.resolved("7");
  assert.equal(f.owner.readPending(b.binding).confirmedOperationId,"op-mobile");
  assert.equal(f.owner.readPending(b.binding).resultHash,submitted.acceptedHash);
  f.request("7","unknown/tool",identity);
  assert.equal(f.owner.desktopReply({id:"7",result:{}}),false);
  assert.deepEqual(create().owner.answer(b.binding,b.nativeRevision,{},"new-owner"),{changed:true});
});
test("command persistent grant requires the exact offered prefix; a forged or unoffered rule cannot be answered",()=>{
  const f=create(); f.request(0,cmd,command);const [a]=f.list();
  assert.match(a.item.approval.decisions.find(d=>d.id==="allow_always").scopeLabel,/format.*--check/);
  f.owner.answer(a.binding,a.nativeRevision,{kind:"approval",decision:"allow_always"},"fixture-only");
  assert.deepEqual(f.writes,[{id:0,result:{decision:persistent}}]);
  for(const p of [{...command,proposedExecpolicyAmendment:["other"]},{...command,availableDecisions:["accept","cancel"]}]) {
    const v=projectRequest(cmd,p);
    assert.throws(()=>validateAnswer(v,{kind:"approval",decision:"allow_always"}));
  }
  assert.equal(projectRequest(cmd,{...command,kind:"writeStdin"}),undefined);
});
test("file revisions bind the changes of the same item and disallow extending an unknown grant root",()=>{
  const f=create();f.request("file",file,identity);let [c]=f.list();
  assert.deepEqual(c.item.approval.decisions.map(d=>d.id),["deny"]);
  const patch=(itemId,path)=>f.owner.packet({method:"item/fileChange/patchUpdated",params:{...identity,itemId,changes:[{path,kind:{type:"update"},diff:"+x"}]}});
  patch("other","wrong");assert.equal(f.list()[0].nativeRevision,c.nativeRevision);
  patch("item","first");assert.deepEqual(f.owner.answer(c.binding,c.nativeRevision,{kind:"approval",decision:"allow_once"},"stale"),{changed:true});
  c=f.list()[0];assert.equal(c.item.approval.changes[0].path,"first");assert.match(c.item.approval.decisions.at(-1).scopeLabel,/原生会话授权/);
  assert.deepEqual(projectRequest(file,{...identity,grantRoot:"D:/"},c.item.approval.changes).choices.map(c=>c[0]),["deny"]);
  f.owner.answer(c.binding,c.nativeRevision,{kind:"approval",decision:"deny"},"file-denied");
  assert.deepEqual(f.writes,[{id:"file",result:{decision:"decline"}}]);
});
test("blocking Codex question maps only declared options and direct text, skipping secret and asynchronous requests",()=>{
  const q={id:"q",question:"Which?",options:[{label:"Blue",description:"B"}],isOther:true};
  const f=create();for(const params of [{isBlocking:false,questions:[q]},{isBlocking:true,questions:[{...q,isSecret:true}]},
    {isBlocking:true,questions:[{...q,options:[q.options[0],q.options[0]]}]}])
    f.request("invalid",ask,{...identity,...params});
  assert.equal(f.list().length,0);f.request("question",ask,{...identity,isBlocking:true,questions:[q]});
  const [c]=f.list();const combination={kind:"question",items:[{id:"q",optionIds:[c.item.question.items[0].options[0].id],text:"extra"}]};
  validateAnswer(c.item,combination);
  const strict=projectRequest(ask,{...identity,isBlocking:true,questions:[{...q,isOther:false}]});
  assert.throws(()=>validateAnswer(strict,combination));
  const other=create();other.request(9,ask,{...identity,isBlocking:true,questions:[q]});
  const [combo]=other.list();other.owner.answer(combo.binding,combo.nativeRevision,combination,"combo-owner");
  assert.deepEqual(other.writes[0].result,{answers:{q:{answers:["Blue","user_note: extra"]}}});
  f.owner.answer(c.binding,c.nativeRevision,{kind:"question",items:[{id:"q",text:"Custom"}]},"native-question");
  assert.deepEqual(f.writes[0].result,{answers:{q:{answers:["Custom"]}}});
});
test("retired desktop bridge honestly reports unsupported and worker IDs stay under the managed namespace",async()=>{
  const desktop={lifecycleCapabilities:async()=>({initialized:true})};
  assert.equal((await codexPendingPort({desktop}).capabilities()).approval.answer,false);
  const f=create("managed");const source=f.owner;
  const port=codexPendingPort({desktop,worker:source,instance:"managed-qa"});
  assert.ok((await port.capabilities()).question.observe);
  assert.equal(await port.readPending({lane:"managed",sessionId:"codex:foreign"}),undefined);
});
test("managed child retirement keeps its exact confirmed callback available for the next poll", {timeout:5000}, async t=>{
  const request = {id:12,method:cmd,params:command};
  const child = `
    const send=p=>process.stdout.write(JSON.stringify(p)+'\\n');
    require('node:readline').createInterface({input:process.stdin}).on('line',line=>{
      const p=JSON.parse(line);
      if(p.method==='initialized')return;
      if(p.method==='turn/start')send(${JSON.stringify(request)});
      if(!p.method){send({method:'serverRequest/resolved',params:{threadId:'thread',requestId:p.id}});return;}
      const result=p.method==='thread/read'?{thread:{status:{type:'idle'}}}:p.method==='thread/queue/list'?{data:[]}:{};
      send({id:p.id,result});
    });`;
  const rpc=codexRpc({codexManagedInstance:true,codexHome:import.meta.dirname,codexExe:process.execPath,codexCliArgs:["-e",child,"--"]});
  t.after(()=>rpc.close());
  const gone=Promise.withResolvers();rpc.subscribe(method=>{if(method==="disconnect")gone.resolve();});
  await rpc.withWriter(async(r,keep)=>{keep("thread");await r.call("turn/start",{});});
  const [c]=rpc.pending.observePending([]).rows;
  rpc.pending.answer(c.binding,c.nativeRevision,{kind:"approval",decision:"deny"},"retired-op");
  await gone.promise;
  assert.equal(rpc.pending.readPending(c.binding).confirmedOperationId,"retired-op");
  assert.equal(rpc.pending.observePending([c.binding]).rows[0].key,c.key);
});

test("platform discovery reports per-owner pending capability for all four mobile platforms",async()=>{
  let connected=false;
  const port=codexPendingPort({desktop:{lifecycleCapabilities:async()=>({canAnswerPending:connected})}});
  const modules=["codex","antigravity","lumi","aistudio"].map(id=>({id,label:id,session:{health:async()=>({ready:true})},
    capabilities:id==="antigravity"?{pendingInteractions:{schemaVersion:1,approval:{observe:true,answer:false},question:{observe:true,answer:false}}}:{},
    pendingInteractions:id==="codex"?port:undefined}));
  const registry={catalog:()=>modules,get:id=>modules.find(m=>m.id===id)};
  const values=async()=> (await discoverPlatforms(registry)).map(m=>m.capabilities.pendingInteractions);
  assert.deepEqual((await values()).map(p=>p.approval.observe),[false,true,false,false]);
  connected=true;
  assert.deepEqual((await values()).map(p=>p.question.answer),[true,false,false,false]);
});
function ag(step, { lsVersion = "2.34.0", readOnly = false } = {}) {
  const connection={lsVersion,csrfToken:"fixture",httpPort:1};
  const resident={summaries:{qa:{stepCount:1}},connection};
  const raw={metadata:{sourceTrajectoryStepInfo:{cascadeId:"qa",trajectoryId:"T",stepIndex:0}},status:"WAITING",...step};
  let submitted;
  const port=questionPort({config:{connectionFile:"fixture",pendingInteractions:{enabled:true,readOnly}},sessions:new Set(["qa"]),
    has:()=>true,connections:async()=>[connection],views:async()=>[resident],owner:()=>resident,executionTail:async()=>({steps:[raw]}),
    nativeRequest:async(_c,method,body)=>{assert.equal(method,"HandleCascadeUserInteraction");submitted=body.interaction;
      raw.status="DONE";delete raw.requestedInteraction;raw.completedInteractions=[{response:submitted}];}});
  return {port,raw,submitted:()=>submitted};
}
for (const [branch,spec,extra,decision,expected] of [
  ["runCommand",{}, {runCommand:{proposedCommandLine:"echo QA",cwd:"D:/qa"}},"deny",{confirm:false,proposedCommandLine:"echo QA",submittedCommandLine:"echo QA"}],
  ["filePermission",{absolutePathUri:"file:///D:/qa/note"},{},"allow_once",{allow:true,scope:"PERMISSION_SCOPE_ONCE",absolutePathUri:"file:///D:/qa/note"}],
  ["permission",{resource:{action:"read",target:"D:/qa/note"},approvalScopeFilter:["PERMISSION_SCOPE_CONVERSATION"]},{},"allow_session",
    {allow:true,scope:"PERMISSION_SCOPE_CONVERSATION",persistGrants:{allow:["read(D:/qa/note)"]}}],
  ["permission",{resource:{action:"read",target:"D:/qa/note"},approvalScopeFilter:["PERMISSION_SCOPE_GLOBAL"]},{},"allow_always",
    {allow:true,scope:"PERMISSION_SCOPE_GLOBAL",persistGrants:{allow:["read(D:/qa/note)"]}}],
]) test("AG original "+branch+" maps "+decision+" and reads its completed response",async()=>{
  const f=ag({requestedInteraction:{[branch]:spec},...extra});
  const [row]=(await f.port.observePending([])).rows; const current=await f.port.readPending(row.binding);
  const answer={kind:"approval",decision};validateAnswer(current.item,answer);
  const hash=await f.port.answerPending(current,answer);assert.deepEqual(f.submitted(),{trajectoryId:"T",stepIndex:0,[branch]:expected});
  assert.equal((await f.port.readPending(row.binding)).resultHash,hash);
});
test("AG standard MCP permission with TYPE_EFFECTIVE_GRANT and omitted approvalScopeFilter offers session and global grants", async () => {
  const f = ag({
    requestedInteraction: {
      permission: {
        resource: { action: "mcp", target: "chrome_devtools/evaluate_script" },
        actionDescription: "Run evaluate_script from MCP server chrome_devtools",
        triggerSource: { type: "TYPE_EFFECTIVE_GRANT", detail: "mcp(chrome_devtools/evaluate_script)" },
      },
    },
  });
  const [row] = (await f.port.observePending([])).rows;
  assert.deepEqual(
    row.item.approval.decisions.map(d => d.id),
    ["allow_once", "allow_session", "allow_always", "deny"],
  );
  const current = await f.port.readPending(row.binding);
  const answer = { kind: "approval", decision: "allow_always" };
  validateAnswer(current.item, answer);
  const hash = await f.port.answerPending(current, answer);
  assert.deepEqual(f.submitted(), {
    trajectoryId: "T",
    stepIndex: 0,
    permission: {
      allow: true,
      scope: "PERMISSION_SCOPE_GLOBAL",
      persistGrants: { allow: ["mcp(chrome_devtools/evaluate_script)"] },
    },
  });
  assert.equal((await f.port.readPending(row.binding)).resultHash, hash);
});

test("AG force-ask permission excludes persistent scope; clearing without a completion expires its original branch",async()=>{
  const f=ag({requestedInteraction:{permission:{resource:{action:"read",target:"file"},approvalScopeFilter:["PERMISSION_SCOPE_GLOBAL"],
    triggerSource:{type:"FORCE_ASK_HOOK",detail:"fresh human decision"}}}});
  const [row]=(await f.port.observePending([])).rows;assert.deepEqual(row.item.approval.decisions.map(d=>d.id),["allow_once","deny"]);
  delete f.raw.requestedInteraction; f.raw.status="CLEARED";
  assert.equal((await f.port.readPending(row.binding)).closed,true);
});

test("AG LS >= 2.34.0 (including 2.36.0, 2.38.0, and 3.0.0) answers both questions and approvals while rejecting readOnly, <2.34.0, and malformed", async () => {
  const qa = { requestedInteraction: { askQuestion: { questions: [
    { question:"Single",options:[{id:"a",text:"A"},{id:"b",text:"B"}] },
    { question:"Multi",isMultiSelect:true,options:[{id:"a",text:"A"},{id:"b",text:"B"}] },
    { question:"Free",options:[{id:"a",text:"A"}] },
    { question:"Note",options:[{id:"a",text:"A"}] },
  ] } } };
  for (const lsVersion of ["2.36.0", "2.38.0", "2.42.1", "3.0.0"]) {
    const f = ag(qa,{lsVersion});
    assert.deepEqual(await f.port.capabilities(), {
      schemaVersion:1, approval:{observe:true,answer:true}, question:{observe:true,answer:true},
    });
    const [row] = (await f.port.observePending([])).rows;
    assert.equal(row.item.canAnswer,true);
    const values = [{optionIds:["b"]},{optionIds:["a","b"]},{text:"standalone"},{optionIds:["a"],text:"note"}];
    const answer = { kind:"question", items:row.item.question.items.map(({id},index) => ({id,...values[index]})) };
    validateAnswer(row.item,answer);
    const hash = await f.port.answerPending(await f.port.readPending(row.binding),answer);
    assert.deepEqual(f.submitted().askQuestion.responses.map(({selectedOptionIds,writeInResponse})=>[selectedOptionIds,writeInResponse]),
      [[["b"],""],[["a","b"],""],[[],"standalone"],[["a"],"note"]]);
    assert.equal((await f.port.readPending(row.binding)).resultHash,hash);

    const approval = ag({requestedInteraction:{permission:{resource:{action:"mcp",target:"chrome_devtools/evaluate_script"}}}},{lsVersion});
    const [appRow] = (await approval.port.observePending([])).rows;
    assert.equal(appRow.item.canAnswer,true);
    const appHash = await approval.port.answerPending(await approval.port.readPending(appRow.binding),{kind:"approval",decision:"allow_once"});
    assert.equal((await approval.port.readPending(appRow.binding)).resultHash,appHash);
  }
  const canceled = ag(qa,{lsVersion:"2.38.0"});
  const [waiting] = (await canceled.port.observePending([])).rows;
  canceled.raw.status = "CORTEX_STEP_STATUS_CANCELED";
  delete canceled.raw.requestedInteraction;
  const closed = await canceled.port.readPending(waiting.binding);
  assert.equal(closed.closed,true);
  assert.equal(closed.resultHash,undefined);
  for (const settings of [{lsVersion:"2.38.0",readOnly:true},{lsVersion:"2.33.9"},{lsVersion:"1.99.0"},{lsVersion:""},{lsVersion:"not-semver"}]) {
    const locked = ag(qa,settings);
    assert.equal((await locked.port.capabilities()).question.answer,false);
    assert.equal((await locked.port.capabilities()).approval.answer,false);
    assert.equal((await locked.port.observePending([])).rows[0].item.canAnswer,false);
  }
});

test("AG observePending prioritizes RUNNING/WAITING and changed sessions immediately and sweeps all idle sessions without livelock (ISS-487)", async () => {
  const connection = { lsVersion: "2.42.0", csrfToken: "fixture", httpPort: 59441, pid: 53752 };
  const idleIds = Array.from({ length: 88 }, (_, i) => `idle-${String(i).padStart(3, "0")}`);
  const targetId = "zzzz-running-ask";
  const summaries = Object.fromEntries([
    ...idleIds.map(id => [id, { status: "CASCADE_RUN_STATUS_IDLE", stepCount: 10 }]),
    [targetId, { status: "CASCADE_RUN_STATUS_RUNNING", stepCount: 40276 }],
  ]);
  const resident = { summaries, connection };
  const sessions = new Set([...idleIds, targetId]);
  const scannedCounts = new Map();
  let now = 1_700_000_000_000;
  const waitingStep = {
    type: "CORTEX_STEP_TYPE_GENERIC",
    status: "CORTEX_STEP_STATUS_WAITING",
    metadata: {
      toolCall: { id: "call-1", name: "ask_question" },
      sourceTrajectoryStepInfo: { cascadeId: targetId, trajectoryId: "traj-1", stepIndex: 40275 },
    },
    generic: {
      args: {
        questions: JSON.stringify([{ question: "Ship fix?", is_multi_select: false, options: ["Yes", "No"] }]),
      },
    },
  };
  const port = questionPort({
    config: { daemonDirectory: "fixture", pendingInteractions: { enabled: true, readOnly: false } },
    sessions,
    has: () => true,
    connections: async () => [connection],
    views: async () => [resident],
    owner: (_views, id) => (summaries[id] ? resident : undefined),
    executionTail: async (_conn, id) => {
      scannedCounts.set(id, (scannedCounts.get(id) ?? 0) + 1);
      return { steps: id === targetId ? [waitingStep] : [], stepOffset: 0 };
    },
    nativeRequest: async () => ({}),
    clock: () => now,
  });

  // Tick 1: RUNNING session sorted alphabetically LAST must still be observed immediately on the very first tick.
  const first = await port.observePending([]);
  assert.equal(first.rows.length, 1);
  assert.equal(first.rows[0].item.kind, "question");
  assert.equal(first.rows[0].item.sessionId, `antigravity:${targetId}`);
  assert.equal(first.rows[0].item.canAnswer, true);

  // Switch target to IDLE, then advance 23 more 3s ticks (past the 30s idleRecheckMs window):
  // every single one of the 88 idle sessions must be visited with zero starvation.
  summaries[targetId] = { status: "CASCADE_RUN_STATUS_IDLE", stepCount: 40276 };
  for (let tick = 2; tick <= 24; tick++) {
    now += 3000;
    await port.observePending([]);
  }
  const missedIdle = idleIds.filter(id => !scannedCounts.has(id));
  assert.deepEqual(missedIdle, []);

  // When an already-clean idle session's stepCount increments, it is promoted immediately on the next tick.
  const bumpedId = "idle-087";
  const beforeBump = scannedCounts.get(bumpedId) ?? 0;
  summaries[bumpedId] = { status: "CASCADE_RUN_STATUS_IDLE", stepCount: 11 };
  now += 3000;
  await port.observePending([]);
  assert.equal(scannedCounts.get(bumpedId), beforeBump + 1);
});
