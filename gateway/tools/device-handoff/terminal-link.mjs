import { execFile } from "node:child_process";
import { createHash, randomUUID } from "node:crypto";
import { mkdir, readFile, readdir, rename, writeFile } from "node:fs/promises";
import { join } from "node:path";
import { promisify } from "node:util";
import { discoveredPeers, personalPeers, readLocalStatus } from "./discover.mjs";

const execute = promisify(execFile);
export const terminalCardPath = "/api/device/terminal-card";
const uuid = /^[0-9a-f]{8}(?:-[a-f0-9]{4}){3}-[0-9a-f]{12}$/;
const user = /^[a-zA-Z0-9_][a-zA-Z0-9_.-]{0,63}$/;

function folder(config, id) {
  if (!uuid.test(id)) throw Error("INVALID_GATEWAY_ID");
  return join(config.stateDir, "terminal-peers", id);
}

async function readJson(path) {
  try { return JSON.parse(await readFile(path,"utf8")); }
  catch (e) { if (e.code !== "ENOENT") throw e; }
}
async function save(path, item) {
  const tmp = path + "." + randomUUID() + ".tmp";
  await writeFile(tmp, JSON.stringify(item)+"\n",{mode:0o600});
  await rename(tmp,path);
}

export function publicKey(line) {
  const [type,raw] = String(line).trim().split(/\s+/);
  if (type !== "ssh-ed25519" || !/^[a-zA-Z0-9+/]{68}$/.test(raw)) throw Error("INVALID_PUBLIC_KEY");
  const bytes = Buffer.from(raw,"base64");
  if (bytes.length!==51 || bytes.readUInt32BE(0)!==11 || bytes.toString("ascii",4,15)!==type ||
      bytes.readUInt32BE(15)!==32) throw Error("INVALID_PUBLIC_KEY");
  return { key:type+" "+raw, fingerprint:"SHA256:"+createHash("sha256").update(bytes).digest("base64").replace(/=+$/, "") };
}

async function localId(config) {
  const id = (await readFile(join(config.stateDir,"gateway-id"),"utf8")).trim().toLowerCase();
  if (!uuid.test(id)) throw Error("LOCAL_ID_REQUIRED");
  return id;
}

function match(peers, value) {
  const rows=peers.filter(p=>p.gatewayId===value || p.name.toLowerCase()===value.toLowerCase());
  if (rows.length!==1) throw Error(rows.length ? "AMBIGUOUS_DEVICE" : "DEVICE_NOT_FOUND");
  return rows[0];
}

function identity(status, peer) {
  const source = personalPeers(status).find(p=>p.ip===peer.address);
  if (!source || !uuid.test(peer.gatewayId)) throw Error("DEVICE_NOT_FOUND");
  return {gatewayId:peer.gatewayId, node:source.node, localNode:status.Self.ID};
}
function matches(record, binding) {
  return record?.gatewayId===binding.gatewayId && record.node===binding.node && record.localNode===binding.localNode;
}

// A local grant identifies a live tailnet peer even when its gateway has no
// inbound route. Keep this display-only record out of offer() and routing.
export function knownTerminalPeers(discovered, incoming) {
  const rows = [...discovered];
  for (const peer of incoming) {
    if (!peer.accepted || rows.some(r => r.gatewayId === peer.gatewayId || r.address === peer.ip)) continue;
    rows.push({name:peer.name, gatewayId:peer.gatewayId, incomingOnly:true});
  }
  return rows;
}

export function terminalLink(config, {readStatus=readLocalStatus, discover=discoveredPeers, request=fetch}={}) {
  // Public material travels directly between the two named PCs on their existing tailnet.
  // No password, private key, shell or management endpoint is exposed to remote callers.
  async function card(input, from, address) {
    const gatewayId=await localId(config);
    if (input?.target!==gatewayId || !uuid.test(input.source) || !from || !address) return null;
    const status=await readStatus();
    if (!status?.Self?.TailscaleIPs?.includes(address)) return null;
    const peer=personalPeers(status).find(p=>p.ip===from);
    if (!peer || peer.node!==input.node || status.Self.ID!==input.peer) return null;
    const binding=identity(status,{gatewayId:input.source,address:from});
    const pub=publicKey(input.key);
    const dir=folder(config,input.source);
    const grant=await readJson(join(dir,"grant.json"));
    if (matches(grant,binding) && grant.ip===from && grant.address===address && grant.fingerprint===pub.fingerprint) {
      return {gatewayId,accepted:{account:grant.account,fingerprint:grant.fingerprint,hostKey:grant.hostKey}};
    }
    const path=join(dir,"incoming.json");
    const prior=await readJson(path);
    if (!matches(prior,binding) || prior.key!==pub.key || prior.ip!==from || prior.address!==address ||
        Date.now()-prior.at>3600000) {
      await mkdir(dir,{recursive:true,mode:0o700});
      await save(path,{...binding,...pub,ip:from,address,at:Date.now()});
    }
    return {gatewayId,pending:true};
  }

  async function remote(peer,own) {
    const source=await localId(config);
    const response=await request("http://"+peer.address+":8899"+terminalCardPath,{
      method:"POST",headers:{"Content-Type":"application/json"},
      body:JSON.stringify({source,target:peer.gatewayId,node:own.localNode,peer:own.node,key:own.key}),
      credentials:"omit", redirect:"error", signal:AbortSignal.timeout(8000),
    });
    if (!response.ok) { await response.body?.cancel(); return null; }
    const data=await response.json();
    if (data.gatewayId!==peer.gatewayId || response.headers.get("x-pocket-gateway-id")!==peer.gatewayId) {
      throw Error("GATEWAY_MISMATCH");
    }
    return data;
  }

  async function offer(value) {
    const peer=match(await discover(),value);
    const binding=identity(await readStatus(),peer);
    const dir=folder(config,peer.gatewayId);
    await mkdir(dir,{recursive:true,mode:0o700});
    const path=join(dir,"request.json");
    const previous=await readJson(path);
    if (previous && !matches(previous,binding)) throw Error("DEVICE_CHANGED");
    const privateFile=join(dir,"identity");
    if (!previous) {
      await execute("ssh-keygen",["-q","-t","ed25519","-C","PocketCove","-N","","-f",privateFile],{windowsHide:true,timeout:10000});
    }
    const pub=publicKey(await readFile(privateFile+".pub","utf8"));
    if (previous && previous.key!==pub.key) throw Error("KEY_CHANGED");
    const item={...binding,...pub,at:Date.now()};
    await save(path,item);
    const reply=await remote(peer,item).catch(()=>null);
    return {name:peer.name,gatewayId:peer.gatewayId,fingerprint:pub.fingerprint,
      status:reply?.accepted?"confirmed":reply?.pending?"waiting_for_local_approval":"waiting_for_peer_update"};
  }

  async function records(name) {
    const root=join(config.stateDir,"terminal-peers");
    const dirs=await readdir(root).catch(e=>{ if (e.code!=="ENOENT") throw e; return []; });
    const rows=await Promise.all(dirs.filter(x=>uuid.test(x)).map(id=>readJson(join(root,id,name))));
    return rows.filter(Boolean);
  }

  async function incoming() {
    const rows=await records("incoming.json");
    if (!rows.length) return [];
    const status=await readStatus();
    const peers=personalPeers(status);
    const results=[];
    for (const row of rows) {
      const peer=peers.find(p=>p.node===row.node && p.ip===row.ip);
      if (!peer || row.localNode!==status.Self.ID || !status.Self.TailscaleIPs.includes(row.address)) continue;
      const grant=await readJson(join(folder(config,row.gatewayId),"grant.json"));
      const accepted=matches(grant,row) && grant.ip===row.ip && grant.address===row.address && grant.fingerprint===row.fingerprint;
      if (accepted || Date.now()-row.at<86400000) results.push({...row,name:peer.name,accepted});
    }
    return results;
  }

  async function approve({gatewayId, fingerprint, account, administrator}, setup) {
    const item=(await incoming()).find(p=>p.gatewayId===gatewayId && p.fingerprint===fingerprint);
    if (!item || typeof account!=="string" || !user.test(account) || typeof administrator!=="boolean") throw Error("REQUEST_CHANGED");
    const result=await setup({ ...item,account,administrator });
    if (!result.ok) return {ok:false,code:result.code};
    const hostKey=publicKey(result.hostKey).key;
    const dir=folder(config,gatewayId);
    await mkdir(dir,{recursive:true,mode:0o700});
    await save(join(dir,"grant.json"),{...item,account,hostKey});
    return {ok:true,code:"CONFIGURED"};
  }

  async function connection(gatewayId) {
    const dir=folder(config,gatewayId);
    const own=await readJson(join(dir,"request.json"));
    if (!own) throw Error("REQUEST_REQUIRED");
    const status=await readStatus();
    const node=personalPeers(status).find(p=>p.node===own.node);
    if (!node || status.Self.ID!==own.localNode) throw Error("DEVICE_NOT_REACHABLE");
    const saved=await readJson(join(dir,"connection.json"));
    const peer={gatewayId,address:node.ip};
    // Once enrolled use the pinned host even when the application gateway is down.
    const accepted=saved ?? (await remote(peer,own))?.accepted;
    if (!accepted || accepted.fingerprint!==own.fingerprint || typeof accepted.account!=="string" || !user.test(accepted.account)) {
      throw Error("WAITING_FOR_LOCAL_APPROVAL");
    }
    const hostKey=publicKey(accepted.hostKey).key;
    if (saved && (saved.hostKey!==hostKey || saved.account!==accepted.account)) throw Error("SSH_IDENTITY_CHANGED");
    const known=join(dir,"known_hosts");
    await writeFile(known,gatewayId+" "+hostKey+"\n",{mode:0o600});
    if (!saved) await save(join(dir,"connection.json"),{account:accepted.account,hostKey,fingerprint:own.fingerprint});
    return ["-F","none","-o","IdentitiesOnly=yes","-i",join(dir,"identity"),
      "-o","StrictHostKeyChecking=yes","-o","UserKnownHostsFile=\""+known.replaceAll("\\","/")+"\"",
      "-o","HostKeyAlias="+gatewayId,"-o","ConnectTimeout=8","-l",accepted.account,node.ip];
  }
  async function resume() {
    for (const row of await records("request.json")) {
      if (!Number.isFinite(row.at) || Date.now()-row.at>86400000) continue;
      if (await readJson(join(folder(config,row.gatewayId),"connection.json"))) continue;
      let wait=0;
      const attempt=async()=>{
        if (Date.now()-row.at>86400000) return;
        try {
          await connection(row.gatewayId);
          return;
        } catch (error) {
          if (["DEVICE_CHANGED","GATEWAY_MISMATCH","SSH_IDENTITY_CHANGED"].includes(error.message)) return;
        }
        wait=Math.min(60000,wait?wait*2:5000);
        setTimeout(attempt,wait).unref();
      };
      void attempt();
    }
  }
  async function outgoing() {
    const rows = await records("request.json");
    return Promise.all(rows.map(async row => {
      const saved = await readJson(join(folder(config,row.gatewayId),"connection.json"));
      const status = saved?.fingerprint === row.fingerprint ? "configured" :
        Date.now()-row.at < 86400000 ? "requested" : "expired";
      return {gatewayId:row.gatewayId,status};
    }));
  }
  return {card,offer,incoming,outgoing,approve,connection,resume};
}
