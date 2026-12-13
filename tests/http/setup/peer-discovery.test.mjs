import test from "node:test";
import assert from "node:assert/strict";
import { discoverGateways, discoveryReader } from "../../../gateway/tools/device-handoff/discover.mjs";

const id = "39b29f97-83f7-45bf-955b-7adbe51bc22a";
const windows = { ID:"work", HostName:"Office", OS:"windows", UserID:7, Online:true, TailscaleIPs:["100.99.1.2"] };
const home = { ...windows, ID:"home", TailscaleIPs:["100.99.1.1"] };
const status = (Self,Peer) => async () => ({BackendState:"Running",Self,Peer});

test("two computers discover each other with no connection file, token or login", async () => {
  for (const [source, target] of [[home, windows], [windows, home]]) {
    const calls = [];
    const list = await discoverGateways({
      readStatus: status(source, {source,target}),
      request: async (url, options) => {
        calls.push([url,options.headers,options.credentials,options.redirect]);
        return new Response(null,{ status:401, headers:{"x-pocket-gateway-id":id} });
      },
    });
    assert.deepEqual(calls, [["http://" + target.TailscaleIPs[0] + ":8899/api/health?readonly=1",undefined,"omit","error"]]);
    assert.deepEqual(list,[{ name:target.HostName, gatewayId:id, address:target.TailscaleIPs[0] }]);
  }
});

test("ignore off-network, shared, non-PC and offline nodes; no gateway inferred from a generic HTTP reply", async () => {
  let calls = 0;
  const peers = [{UserID:8},{Online:false},{OS:"android"},{Tags:["x"]},{ShareeNode:true},
    {TailscaleIPs:["127.0.0.1"]},{TailscaleIPs:["100.128.0.1"]}].map((v,i)=>({...windows,ID:String(i),...v}));
  const request = async () => { calls++;return new Response(null,{status:401}); };
  assert.deepEqual(await discoverGateways({readStatus:status(home,peers),request}),[]);
  assert.equal(calls,0);
  assert.deepEqual(await discoverGateways({readStatus:status(home,[windows]),request}),[]);
  assert.equal(calls,1);
});

test("simultaneous reads share one discovery and a late peer can appear after refresh", async () => {
  let now=0, calls=0;
  const read=discoveryReader(async()=>++calls===1?[]:[id],()=>now);
  assert.deepEqual(await Promise.all([read(),read()]),[[],[]]);
  assert.deepEqual(await read(),[]);
  now=5010;
  assert.deepEqual(await read(),[id]);
  assert.equal(calls,2);
});

test("one slow first reply recovers without a manual refresh or another login", async () => {
  let calls = 0;
  const peers = await discoverGateways({readStatus:status(home,[windows]),request:async () => {
    if (++calls === 1) throw new DOMException("slow","TimeoutError");
    return new Response(null,{status:401,headers:{"x-pocket-gateway-id":id}});
  }});
  assert.equal(peers[0]?.gatewayId,id);
  assert.equal(calls,2);
});
