import { readFile, writeFile, rename, mkdir, realpath } from "node:fs/promises";
import { randomUUID } from "node:crypto";
import { dirname, resolve } from "node:path";
import { homedir } from "node:os";
import { conversationReference } from "../../contracts/session-key.mjs";
import { deviceTarget } from "../../contracts/device-target.mjs";
import { gatewayIdHeader } from "../../contracts/mobile-routes.mjs";

export function profilePath(path) {
  return resolve(path || process.env.AGENT_POCKET_HANDOFF_PROFILE ||
    resolve(homedir(), ".agent-pocket", "device-handoff.json"));
}

// A service launcher may still use an older directory junction for the
// identical config. Registration and restart must agree on its owner.
async function sameConfig(root,owner,file) {
  const registered=resolve(root,owner.connectionFile);
  if (registered===resolve(file)) return true;
  try {
    const [left,right]=await Promise.all([realpath(registered),realpath(file)]);
    return left===right;
  } catch {
    return false;
  }
}

export async function outboxForHost(path, {stateDir,configFile}) {
  const data = await config(path);
  const root = dirname(path);
  const gatewayId = await load(resolve(stateDir,"gateway-id"));
  const owner = data.gateways[gatewayId];
  if (!owner || !await sameConfig(root,owner,configFile)) return;
  return resolve(root,data.outbox || "device-outbox");
}

async function load(file) {
  return (await readFile(file,"utf8")).replace(/^\uFEFF/,"").trim();
}

async function readConnection(file) {
  const data = await load(file);
  if (/^(agentpocket|pocketcove):\/\/pair\?/i.test(data)) {
    const query = new URL(data).searchParams;
    return {appKey:query.get("key"), gatewayId:query.get("gid"), urls:["ts","lan"].map(k=>query.get(k)).filter(Boolean)};
  }
  try { return JSON.parse(data); }
  catch { throw Error("Expected a gateway JSON or a pairing link file"); }
}

async function config(path,create=false) {
  try {return JSON.parse(await load(path));}
  catch (error) {
    if (create && error.code==="ENOENT") return {gateways:{},destinations:{}};
    throw error;
  }
}

async function save(path,data) {
  await mkdir(dirname(path),{recursive:true});
  const tmp = path+"."+randomUUID();
  await writeFile(tmp,JSON.stringify(data,null,2)+"\n",{mode:0o600});
  await rename(tmp,path);
}

function namedPeer(data,alias) {
  return Object.entries(data.gateways).find(([,peer])=>peer.alias===alias);
}

export async function pair(path,options) {
  const { alias, url } = options;
  if (!alias || !options["connection-file"]) throw Error("Specify --alias and --connection-file");
  const connectionFile = resolve(options["connection-file"]);
  const conn = await readConnection(connectionFile);
  const urls = url ? [url] : conn.urls;
  if (!conn.appKey || !urls?.length) throw Error("Provide a pairing file and --url for a gateway JSON");
  const data = await config(path,true);
  const previous = namedPeer(data,alias);
  const expected = conn.gatewayId?.toLowerCase() || previous?.[0];
  const verified = [];
  let gatewayId;
  for (const endpoint of urls) {
    const origin = new URL(endpoint).origin;
    const r = await fetch(origin+"/api/health?readonly=1",{
      redirect:"error",headers:{"x-pocket-app-key":conn.appKey},signal:AbortSignal.timeout(8000),
    }).catch(()=>null);
    if (!r?.ok) {await r?.body?.cancel();continue;}
    const health = await r.json();
    const id = health.gatewayId?.toLowerCase();
    if (!health.ok || !id || id!==r.headers.get(gatewayIdHeader)?.toLowerCase()
        || (expected && id!==expected) || (gatewayId && id!==gatewayId) || (previous && id!==previous[0])) {
      throw Error("GATEWAY_MISMATCH");
    }
    gatewayId=id;
    verified.push(origin);
  }
  if (!gatewayId) throw Error("Gateway unavailable or pairing data not accepted");
  data.gateways[gatewayId]={alias,urls:[...new Set(verified)],connectionFile};
  await save(path,data);
  return {alias,gatewayId,routes:data.gateways[gatewayId].urls.length};
}

export async function bind(path,{alias,gateway,session,duty}) {
  const data = await config(path);
  const peer = namedPeer(data,gateway);
  if (!alias || !peer) throw Error("Specify --alias and a paired --gateway");
  const target = deviceTarget(peer[0],session);
  data.destinations[alias]=target;
  if (duty !== undefined) {
    data.duties ??= {};
    data.duties[alias] = duty.trim();
  }
  await save(path,data);
  return {alias,...target};
}

async function readPeer(root,id,value) {
  if (!value) return;
  const conn = await readConnection(resolve(root,value.connectionFile)).catch(()=>null);
  if (value.scoped) {
    if (conn?.gatewayId!==id || !conn.sourceId || !conn.linkKey) return;
    return {urls:value.urls,sourceId:conn.sourceId,linkKey:conn.linkKey};
  }
  if (!conn?.appKey || (conn.gatewayId && id!==conn.gatewayId.toLowerCase())) return;
  return {urls:value.urls,appKey:conn.appKey};
}

// The local return route keeps using this PC's own config. A remote PC only
// receives its dedicated handoff credential, never another gateway's app key.
export async function registerHandoff(path, host, peer, connection) {
  const data = await config(path,true);
  const previous = data.gateways[peer.gatewayId];
  if (!connection) {
    if (previous?.scoped) {
      delete data.gateways[peer.gatewayId];
      await save(path,data);
    }
    return;
  }
  if (previous && !previous.scoped) throw Error("MANUAL_PAIRING");
  const owner = data.gateways[host.gatewayId];
  if (owner && !await sameConfig(dirname(path),owner,host.configFile)) throw Error("PROFILE_CONFLICT");
  data.gateways[host.gatewayId] ??= {
    alias:host.gatewayId,urls:["http://127.0.0.1:"+host.port],connectionFile:host.configFile,
  };
  data.gateways[peer.gatewayId] = {
    alias:previous?.alias || (namedPeer(data,peer.name) ? peer.gatewayId : peer.name),
    urls:connection.urls,connectionFile:connection.file,scoped:true,
  };
  await save(connection.file,{gatewayId:peer.gatewayId,sourceId:host.gatewayId,linkKey:connection.linkKey});
  await save(path,data);
}

export async function profile(path) {
  const data = await config(path);
  const root = dirname(path);
  const dir = resolve(root,data.outbox || "device-outbox");
  const peers = {};
  for (const [id, value] of Object.entries(data.gateways)) {
    const peer = await readPeer(root,id,value);
    if (peer) peers[id] = peer;
  }
  // Keep the submitted destination fixed. Only refresh its route when a job
  // actually needs a connection, including on the return leg.
  async function currentPeer(id) {
    const latest = await config(path).catch(()=>null);
    if (!latest || resolve(root,latest.outbox || "device-outbox") !== dir) return;
    return readPeer(root,id,latest.gateways?.[id]);
  }
  const link = (gateway, session) => {
    const matches = Object.entries(data.gateways).filter(([id, peer]) =>
      id === gateway || peer.alias === gateway);
    if (matches.length !== 1 || !session) throw Error("Specify one paired gateway and a session");
    const [id] = matches[0];
    const ref = conversationReference("conversation://gateway/" + id + "/" + session);
    if (!ref?.gatewayId || !peers[ref.gatewayId]) throw Error("Unknown or unpaired target");
    return ref;
  };
  const target = alias=>{
    if (/^conversation:\/\//i.test(alias)) {
      const ref = conversationReference(alias);
      if (!ref?.gatewayId || !peers[ref.gatewayId]) throw Error("Unknown or unpaired target");
      return deviceTarget(ref.gatewayId, ref.sessionId);
    }
    const endpoint = data.destinations[alias];
    if (!endpoint?.gatewayId || !peers[endpoint.gatewayId]) throw Error("Unknown or unpaired destination: " + alias);
    return endpoint;
  };
  const directory = {
    gateways:Object.entries(data.gateways).map(([gatewayId,p])=>({alias:p.alias,gatewayId,
      connectionLoaded:!!peers[gatewayId],routes:p.urls.length})),
    destinations:Object.entries(data.destinations).map(([alias,t])=>({alias,...t,
      ...(data.duties?.[alias] ? {duty:data.duties[alias]} : {})})),
  };
  return {dir,peers,currentPeer,target,link,directory};
}
