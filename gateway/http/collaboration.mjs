import { join } from "node:path";
import { unlink } from "node:fs/promises";
import { HttpError } from "../shared/common.mjs";
import { fileTransferLimits } from "../contracts/transport-contract.mjs";
import { splitSessionKey } from "../contracts/session-key.mjs";
import { collaborationStore } from "../storage/collaboration.mjs";
import { admitSubmission, validOperationId } from "../storage/operations.mjs";
import { discoveredPeers } from "../tools/device-handoff/discover.mjs";
import { connectPeer, matchingAnswer } from "../tools/device-handoff/peer.mjs";
import { profile, profilePath, registerHandoff } from "../tools/device-handoff/profile.mjs";
import { mobileDelegations } from "../tools/device-handoff/delegations.mjs";

const uuid = /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/;
const invalid = () => new HttpError(422,"INVALID_HANDOFF","请指定已配对的两台电脑和有效的协作操作");
const missing = () => new HttpError(404,"NO_HANDOFF","尚未找到这次委托");
const denied = () => new HttpError(403,"HANDOFF_DENIED","这台电脑尚未获准投递");
const offline = () => new HttpError(503,"PEER_UNREACHABLE","发起端暂时连不上接收端，请检查两端组网");
function publicReceipt(value,sessionId,operationId) {
  if (!value || value.sessionId!==sessionId) throw missing();
  const {state,receiptState,reference,reasonCode,turnOutcome}=value;
  return {sessionId,operationId,state,receiptState,reference,reasonCode,turnOutcome};
}

export function collaboration({config,gatewayId,files,delivery,coordination}) {
  const store=collaborationStore(config.stateDir);
  const path=profilePath(config.handoffProfile);
  const host={gatewayId,configFile:config.configFile,port:config.port};
  const discover=config.discoverCollaborationPeers ?? discoveredPeers;

  // Only the normal paired-phone transport can enter management.
  async function manage(input,port) {
    const {action,peerId,linkKey}=input ?? {};
    if (input?.gatewayId!==gatewayId || typeof peerId!=="string" || !uuid.test(peerId) || peerId===gatewayId) throw invalid();
    if (action==="grant") return {linkKey:store.grant(peerId)};
    if (action==="revoke") {
      store.revoke(peerId);
      return {granted:false};
    }
    if (action==="status") return {granted:!!store.token(peerId)};
    const file=join(config.stateDir,"handoff-"+peerId+".json");
    if (action==="disconnect") {
      await registerHandoff(path,host,{gatewayId:peerId},null);
      await unlink(file).catch(e=>{if (e.code!=="ENOENT") throw e;});
      return {connected:false};
    }
    if (!["prepare","connect"].includes(action)) throw invalid();
    const existing=await profile(path).catch(e=>{if (e.code!=="ENOENT") throw e;});
    const known=existing?.peers[peerId];
    if (known?.appKey) throw new HttpError(409,"MANUAL_PAIRING","已有手动配对，已保留原有连接");
    const peer=discover.findGateway ? await discover.findGateway(peerId) :
      (await discover()).find(p=>p.gatewayId===peerId);
    if (!peer) throw offline();
    const urls=["http://"+peer.address+":"+(peer.port ?? 8899)];
    const candidate={sourceId:gatewayId,urls,linkKey:action==="prepare" ? known?.linkKey : linkKey};
    if (action==="prepare" && !candidate.linkKey) return {connected:false};
    if (!/^[a-f0-9]{64}$/.test(candidate.linkKey)) throw invalid();
    try { await connectPeer({gatewayId:peerId},{[peerId]:candidate},fetch); }
    catch (error) {
      if (error.message==="PAIRING_REJECTED") {
        if (action==="prepare") return {connected:false};
        throw denied();
      }
      throw offline();
    }
    if (action==="connect" || !known.urls.includes(urls[0])) {
      await registerHandoff(path,{...host,port:host.port || port},peer,{...candidate,file});
    }
    return {connected:true};
  }

  async function receive(token,request) {
    const {sourceId,sessionId,action,input}=request ?? {};
    if (!token || typeof sourceId!=="string" || !uuid.test(sourceId) || sourceId===gatewayId || request.gatewayId!==gatewayId ||
        store.token(sourceId)!==token) throw denied();
    if (action==="hello") return {fileTransfer:fileTransferLimits};
    const create=action==="upload" || action==="post";
    const operationId=create ? input?.operationId : request.operationId;
    if (!["post","upload","lookup","result"].includes(action) || !validOperationId(operationId) ||
        !splitSessionKey(sessionId)) throw invalid();
    if (create && config.holdSessionWrites) throw new HttpError(503,"SESSION_WRITES_HELD","正在切换网关");
    const peer=coordination.peer(sessionId);
    const row=store.transfer(sourceId,sessionId,action==="upload"?"upload":"message",operationId,create);
    if (!row) throw missing();
    const {id}=row;
    if (action==="upload") {
      if (peer.attachmentMode==="none") throw invalid();
      const result=await files.chunkedUpload({...input,sessionId,operationId:id});
      if (result.attachment) {
        const {id:fileId,byteLength,sha256}=result.attachment;
        store.attach(id,fileId);
        return {received:result.received,attachment:{id:fileId,byteLength,sha256}};
      }
      return {received:result.received};
    }
    // The server, not the calling peer, chooses the unique history anchor.
    const marker="[Pocket "+id+"]";
    if (action==="post") {
      const ids=input.attachments ?? [];
      if (!Array.isArray(ids) || ids.length>8 || new Set(ids).size!==ids.length ||
          (ids.length && peer.attachmentMode==="none") ||
          ids.some(file=>typeof file!=="string" || !store.owns(sourceId,sessionId,file)) ||
          typeof input.text!=="string" || input.text.length>12000 || !/^\[Pocket [0-9a-f-]{36}\]\n/.test(input.text)) throw invalid();
      const text=marker+input.text.slice(marker.length);
      const {submission}=await admitSubmission(()=>delivery.send(peer,{
        clientOpId:id,text,attachmentIds:ids,isolated:true,useMobileModel:true,
      },true));
      return publicReceipt(await submission,sessionId,operationId);
    }
    const value=delivery.receipt(id);
    if (action==="lookup") return publicReceipt(value,sessionId,operationId);
    const page=before=>peer.page(before,50,{includeProject:false});
    const {seen,reply,reference,cursor,unbound}=await matchingAnswer({page},{
      marker,id,reference:value?.reference,historyCursor:row.cursor ? JSON.parse(row.cursor) : undefined,
    });
    if (cursor || row.cursor) store.cursor(id,cursor);
    return {seen,reference,unbound,reply:reply && {
      id:reply.id,turnId:reply.turnId,text:reply.text,truncated:reply.truncated,
    }};
  }
  const delegate = mobileDelegations({ config, gatewayId, files, path, sourceProjectId:coordination.sourceProjectId });
  return {manage,receive,delegate,close:store.close};
}
