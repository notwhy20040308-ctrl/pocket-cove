import assert from "node:assert/strict";
import { createServer } from "node:http";
import { once } from "node:events";
import { mkdir, mkdtemp, rename, writeFile, appendFile } from "node:fs/promises";
import { join } from "node:path";
import { setTimeout as wait } from "node:timers/promises";
import { test } from "node:test";
import { createGateway } from "../gateway/create-gateway.mjs";
import { antigravityAgentApi } from "../gateway/adapters/antigravity/native.mjs";
import { tmpdir } from "node:os";

test("Antigravity saves during an active turn and retries a queued phone send with its original profile after restart", { timeout:18000 }, async t => {
  const base = process.env.AGENT_POCKET_EVIDENCE ?? tmpdir();
  await mkdir(base, { recursive:true });
  const dir = await mkdtemp(join(base,"ag-model-"));
  const id = "local-antigravity-model";
  const brain = join(dir,"brain"), logs = join(brain,id,".system_generated","logs"), history = join(logs,"transcript.jsonl");
  await mkdir(logs,{recursive:true});
  await writeFile(history,"");
  const route = "/api/agents/sessions/antigravity%3A" + id;
  const sends = [];
  const nativeSteps = [{
    type: "CORTEX_STEP_TYPE_USER_INPUT", status: "CORTEX_STEP_STATUS_DONE",
    metadata: { executionId: "previous-turn" }, userInput: { userResponse: "Earlier user input" },
  }];
  let running = true;
  let gateway;
  let gatewayUrl;
  const usage = join(dir,"trajectory_usage_cache.json");
  const hub = createServer(async (req,res) => {
    let body = "";
    for await (const chunk of req) body += chunk;
    const payload = JSON.parse(body || "{}");
    const reply = (v,status=200) => res.writeHead(status,{"content-type":"application/json"}).end(JSON.stringify(v));
    const method = req.url.split("/").at(-1);
    if (method === "GetAllCascadeTrajectories") {
      return reply({trajectorySummaries:{[id]:{status:running?"CASCADE_RUN_STATUS_RUNNING":"CASCADE_RUN_STATUS_IDLE",stepCount:nativeSteps.length}}});
    }
    if (method === "GetCascadeTrajectorySteps") {
      const from = payload.stepOffset ?? 0;
      return reply({ steps: nativeSteps.slice(from, payload.limit ? from + payload.limit : undefined) });
    }
    if (method === "GetCascadeModelConfigData") return reply({clientModelConfigs:[
      {modelId:"neon-low",label:"Neon (Low)",modelOrAlias:{model:"MODEL_LOW"}},
      {modelId:"neon-high",label:"Gemini 3.1 Pro (High)",supportsImages:true,modelOrAlias:{model:"MODEL_HIGH"}},
      {modelId:"opus",label:"Claude Opus 4.6 (Thinking)",modelOrAlias:{alias:"opus"}},
      {modelId:"preview",label:"Gemini (Preview)",modelOrAlias:{alias:"preview"}},
    ]});
    if (method === "SendUserCascadeMessage") {
      sends.push(payload);
      const step = nativeSteps.length;
      const stamp = new Date().toISOString();
      const input = {step_index:step,type:"USER_INPUT",source:"USER_EXPLICIT",status:"DONE",content:payload.items[0].text,created_at:stamp};
      const metadata = { executionId: "native-test-turn-" + sends.length, createdAt: stamp };
      nativeSteps.push(
        { type: "CORTEX_STEP_TYPE_USER_INPUT", status: "CORTEX_STEP_STATUS_DONE", metadata, userInput: { userResponse: input.content } },
        { type: "CORTEX_STEP_TYPE_PLANNER_RESPONSE", status: "CORTEX_STEP_STATUS_DONE", metadata, plannerResponse: { response: "Native reply" } },
      );
      let exported = input;
      if (input.content.length > 4500) {
        await appendFile(join(logs,"transcript_full.jsonl"),JSON.stringify(input)+"\n");
        exported = { ...input, content:input.content.slice(0,200)+"<truncated 4500 bytes>", truncated_fields:["content"] };
      }
      await appendFile(history,[
        exported,
        {step_index:step+1,type:"PLANNER_RESPONSE",source:"MODEL",status:"DONE",content:"Native reply",created_at:stamp},
      ].map(row=>JSON.stringify(row)+"\n").join(""));
      const level = payload.cascadeConfig?.plannerConfig.planModel === "MODEL_HIGH" ? "High" : "Low";
      await writeFile(usage,JSON.stringify({[id]:{steps:[{stepIndex:step+1,modelKey:"neon",responseModel:"gemini-neon",
        modelDisplayName:"Neon ("+level+")",createdAt:stamp,isComplete:true,inputTokens:50,outputTokens:10}]}}));
      return reply({});
    }
    reply({},404);
  });
  hub.listen(0,"127.0.0.1");
  await once(hub,"listening");
  t.after(async () => { await gateway?.close(); hub.closeAllConnections(); hub.close(); });
  const connectionFile = join(dir,"owner.json");
  await writeFile(connectionFile,JSON.stringify({httpPort:hub.address().port,csrfToken:"fixture",lsVersion:"2.34.0"}));
  const native = antigravityAgentApi({ connectionFile }, { read: () => ({ profile: null }) });
  const { options } = await native.readModelSettings(id);
  assert.deepEqual(options.map(({ baseModel, thinkingLevel, thinkingLabel }) => [baseModel, thinkingLevel, thinkingLabel]), [
    ["沿用反重力默认", null, null], ["Neon", "low", "低"], ["Gemini 3.1 Pro", "high", "高"],
    ["Claude Opus 4.6", "thinking", "思考"], ["Gemini (Preview)", null, null],
  ]);
  assert.deepEqual(options.map(({ id, label, thinking, inputTypes }) => [id, label, thinking, inputTypes]), [
    ["__native_default__", "沿用反重力默认", [], undefined], ["neon-low", "Neon (Low)", [], ["text"]],
    ["neon-high", "Gemini 3.1 Pro (High)", [], ["text", "image"]], ["opus", "Claude Opus 4.6 (Thinking)", [], ["text"]],
    ["preview", "Gemini (Preview)", [], ["text"]],
  ]);
  const appKey = "native-model-fixture";
  const config = {appKey,stateDir:join(dir,"runtime"),codexHome:dir,antigravityBrain:brain,
    antigravityTelemetryCache:usage,antigravityAgentApi:{connectionFile,sessions:new Set([id])},usageHeatmapPrewarm:false};
  const open = async () => {
    gateway = await createGateway(config);
    gateway.server.listen(0,"127.0.0.1");
    await once(gateway.server,"listening");
    gatewayUrl = "http://127.0.0.1:" + gateway.server.address().port;
  };
  await open();
  const request = (path,method="GET",payload) => fetch(gatewayUrl+path,{method,
    headers:{"x-pocket-app-key":appKey,"content-type":"application/json"},body:JSON.stringify(payload)});
  const settings = () => request(route+"/model-settings?observed=1").then(r=>r.json());
  const save = (revision,modelId) => request(route+"/model-settings","PATCH",{revision,modelId});
  const mobile = (operationId, mode) => request(route+"/messages","POST",{operationId,mode,text:"Phone "+operationId});
  async function eventually(fn) {
    for (let i=0;i<40;i++) {
      const value = await fn();
      if (value) return value;
      await wait(150);
    }
    assert.fail("native result timed out");
  }

  const first = await settings();
  assert.equal(first.effective,"next_gateway_turn");
  assert.equal(first.writable,true);
  const operationId = "agy-model-settings-alias";
  const low = await (await request(route+"/model-settings","PATCH", { operationId, expectedRevision: first.revision, modelId: "neon-low" })).json();
  const replay = await request(route+"/model-settings","PATCH", { operationId, revision: first.revision, modelId: "neon-low" });
  assert.equal(replay.status, 200);
  assert.equal((await replay.json()).revision, low.revision);
  assert.equal(low.current.modelId,"neon-low");
  assert.equal((await save(first.revision,"neon-high")).status,409);
  await rename(connectionFile, connectionFile + ".offline");
  await wait(850); // Expire the last successful Hub snapshot.
  const queued = await (await mobile("agy-model-queued", "queue")).json();
  assert.equal(queued.receiptState,"accepted");
  assert.equal(sends.length,0);
  await rename(connectionFile + ".offline", connectionFile);
  await wait(850);
  const high = await (await save(low.revision,"neon-high")).json();
  assert.equal(high.current.modelId,"neon-high");
  await gateway.close();
  running = false;
  await open();

  assert.equal((await settings()).current.modelId,"neon-high");
  await eventually(()=>sends.length===1);
  assert.deepEqual(sends[0].cascadeConfig,{plannerConfig:{planModel:"MODEL_LOW"}});
  assert.equal(sends[0].deliveryStrategy,"MESSAGE_DELIVERY_STRATEGY_NEXT_INVOCATION");
  assert.equal((await mobile("agy-model-queued", "queue")).status,202);
  assert.equal(sends.length,1);
  const completed = await eventually(async () => {
    const state = await (await request("/api/operations/agy-model-queued")).json();
    return state.receiptState==="completed" && state;
  });
  assert.equal(completed.result,"Native reply");
  assert.equal((await mobile("agy-model-next")).status,202);
  assert.deepEqual(sends[1].cascadeConfig,{plannerConfig:{planModel:"MODEL_HIGH"}});
  await eventually(async()=>(await settings()).lastExecution?.thinking==="high");
  const reset = await (await save(high.revision,"__native_default__")).json();
  assert.equal(reset.current.modelId,null);
  assert.equal((await mobile("agy-model-reset")).status,202);
  assert.equal(sends[2].cascadeConfig,undefined);
  const upload = await fetch(gatewayUrl + "/api/attachments", { method: "POST", body: Buffer.from("iVBORw0KGgoAAAANSUhEUgAAABkAAAAZCAIAAABLixI0AAAAN0lEQVR4nO3MwQ0AQAgCQaRyS78KNNnE3zFv2Gq1jvgqpLQo48csLcZwv0mLMdxv0mIM9/q89QArcAEye/Y3pgAAAABJRU5ErkJggg==", "base64"),
    headers: { "x-pocket-app-key":appKey, "content-type":"image/png", "x-attachment-name":"agy-photo.png", "x-attachment-session":"antigravity:" + id } });
  assert.equal(upload.status, 201);
  const { attachment } = await upload.json();
  const queuedImage = { operationId: "agy-queue-native-image", mode: "queue", text: "Same caption", attachments: [attachment.id] };
  assert.equal((await request(route + "/messages", "POST", queuedImage)).status, 202);
  await eventually(() => sends.length === 4);
  assert.deepEqual(sends[3].media, [{ mimeType: "image/png", inlineData: "iVBORw0KGgoAAAANSUhEUgAAABkAAAAZCAIAAABLixI0AAAAN0lEQVR4nO3MwQ0AQAgCQaRyS78KNNnE3zFv2Gq1jvgqpLQo48csLcZwv0mLMdxv0mIM9/q89QArcAEye/Y3pgAAAABJRU5ErkJggg==", displayName: "agy-photo.png" }]);
  assert.equal(sends[3].items[0].text.split("\n").at(-1), queuedImage.text);
  await eventually(async () => (await (await request("/api/operations/" + queuedImage.operationId)).json()).receiptState === "completed");
  const immediate = { operationId:"agy-idle-attachment", mode:"steer", text:"A long native input ".repeat(340), attachments:[attachment.id] };
  assert.equal((await request(route+"/messages","POST",immediate)).status,202);
  assert.equal((await request(route+"/messages","POST",immediate)).status,202);
  assert.equal(sends.length,5);
  assert.equal(sends[4].deliveryStrategy,"MESSAGE_DELIVERY_STRATEGY_NEXT_INVOCATION");
  assert.equal(sends[4].items[0].text.split("\n").slice(1).join("\n"), immediate.text);
  assert.deepEqual(sends[4].media, [{ mimeType: "image/png", inlineData: "iVBORw0KGgoAAAANSUhEUgAAABkAAAAZCAIAAABLixI0AAAAN0lEQVR4nO3MwQ0AQAgCQaRyS78KNNnE3zFv2Gq1jvgqpLQo48csLcZwv0mLMdxv0mIM9/q89QArcAEye/Y3pgAAAABJRU5ErkJggg==", displayName: "agy-photo.png" }]);
  await eventually(async () => (await (await request("/api/operations/" + immediate.operationId)).json()).receiptState === "completed");
  const historyWithAttachment = await (await request(route+"/messages")).json();
  const savedInput = historyWithAttachment.messages.find(item => item.text === immediate.text);
  assert.equal(savedInput.attachments[0].id, attachment.id);
  running = true;
  nativeSteps.push({ type: "CORTEX_STEP_TYPE_USER_INPUT", status: "CORTEX_STEP_STATUS_DONE",
    metadata: { executionId: "competing-native-turn" }, userInput: { userResponse: "Another turn" } });
  const staleIdle = await request(route+"/messages","POST",{ ...immediate, operationId:"agy-idle-became-active" });
  assert.equal(staleIdle.status,409);
  assert.equal((await staleIdle.json()).error,"TURN_CHANGED");
  assert.equal(sends.length,5);
});
