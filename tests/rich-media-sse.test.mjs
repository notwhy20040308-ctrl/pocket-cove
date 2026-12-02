import assert from "node:assert/strict";
import { once } from "node:events";
import { createServer } from "node:http";
import test from "node:test";
import { richMedia } from "../gateway/application/rich-media.mjs";
import { stream } from "../gateway/http/sse.mjs";

test("live partials, terminal fallback and messageCorrection share a projection and keep the native cursor", async t => {
  const key = "codex:fixture", session = { id:key, capabilities:["read"] };
  const file = "D:/artifacts/fixture/图.png";
  const message = { id:"native-reply",role:"assistant",status:"final",text:"见 ![结果图](" + file + ")" };
  let current = message;
  let batch, resolveBatch;
  const change = () => {
    const { promise, resolve } = Promise.withResolvers();
    resolveBatch = resolve;
    batch?.();
    return promise;
  };
  const push = value => {
    if (resolveBatch) { resolveBatch(value); resolveBatch = undefined; }
    else batch = () => { batch = undefined; push(value); };
  };
  const media = richMedia({ gatewayId:"test",appKey:"fixture",peer:() => ({page:async()=>({session,messages:[current]})}),
    rootsFor:() => ["D:/artifacts/fixture"], storage:{probe:async()=>"synthetic-id",render:async()=>Buffer.from("x")} });
  t.after(media.close);
  const nativeState = { joined:true, tools:[],messages:[] };
  const server = createServer((req,res)=>stream(req,res,{
    sessionId:key,after:"0",initialState:"idle",change,interval:1,capabilities:["read"],native:{snapshot:()=>nativeState},
    project:(m,options)=>media.project(key,session,m,options),
  }));
  server.listen(0,"127.0.0.1");
  await once(server,"listening");
  t.after(() => { server.closeAllConnections(); server.close(); });
  const abort = new AbortController();
  t.after(() => { abort.abort(); push({events:[],next:"end"}); });
  const response = await fetch("http://127.0.0.1:" + server.address().port,{signal:AbortSignal.any([abort.signal,AbortSignal.timeout(6000)])});
  const reader = response.body.pipeThrough(new TextDecoderStream()).getReader();
  let buffer = "";
  async function next(event) {
    for (;;) {
      const index = buffer.indexOf("\n\n");
      if (index < 0) {
        const {done,value} = await reader.read();
        assert.ok(!done);
        buffer += value;
        continue;
      }
      const frame = buffer.slice(0,index);
      buffer = buffer.slice(index + 2);
      assert.ok(!frame.includes("D:/") && !frame.includes("/artifacts/"));
      if (frame.includes("event: " + event + "\n")) return { frame, data:JSON.parse(frame.split("\ndata: ")[1]) };
    }
  }
  nativeState.messages = [{ ...message,status:"streaming",text:"见 D" }];
  push({ events:[],next:"0" });
  assert.equal((await next("message")).data.text,"见 ");
  nativeState.messages = [{ ...message,status:"streaming",text:"见 " + file }];
  push({ events:[],next:"0" });
  assert.equal((await next("message")).data.text,"见 ");
  const prose = "See https://example.org for the guide. 测试已通过。";
  nativeState.messages = [{...message,status:"streaming",text:"See https://exam"}];
  push({ events:[],next:"0" });
  assert.equal((await next("message")).data.text,"See ");
  nativeState.messages = [{...message,status:"streaming",text:prose}];
  push({ events:[],next:"0" });
  const delta = (await next("delta")).data;
  assert.equal("See " + delta.append,prose);
  message.text = prose + "\n" + message.text;
  push({ events:[],next:"1",turnEnded:true,terminalMessages:[message] });
  const final = (await next("message")).data;
  assert.equal(final.text,"See example.org for the guide. 测试已通过。\n见 结果图");
  assert.equal(final.id,message.id);
  assert.equal(final.richRefs[0].href,"https://example.org/");
  const id = final.richRefs[1].mediaId;
  assert.equal((await media.read({key,id,variant:"thumb"})).bytes.length,1);
  current = {...message,text:"更新完成"};
  push({events:[{id:"2",message:current,correction:true}],next:"2"});
  const corrected = await next("messageCorrection");
  assert.equal(corrected.data.id,message.id);
  assert.equal(corrected.data.text,"更新完成");
  assert.match(corrected.frame,/^id: 2\n/);
  await assert.rejects(media.read({key,id,variant:"thumb"}),{status:404});
});
