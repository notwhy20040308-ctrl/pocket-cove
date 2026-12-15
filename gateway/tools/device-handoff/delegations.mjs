import { HttpError, sha } from "../../shared/common.mjs";
import { splitSessionKey } from "../../contracts/session-key.mjs";
import { validOperationId } from "../../storage/operations.mjs";
import { openOutbox } from "./outbox.mjs";
import { profile, outboxForHost } from "./profile.mjs";
import { startWatcher } from "./resume.mjs";

const invalid = () => new HttpError(422,"INVALID_DELEGATION","请核对发起会话、接收会话和文件");
const conflict = () => new HttpError(409,"OP_CONFLICT","该编号已用于另一项委托");
const terminal = new Set(["returned","cancelled","failed","rejected","return_rejected"]);

function view(job) {
  const {id:operationId,source,target,revision,reference,turnId,updated,answer,truncated,returnReference} = job;
  const bytes = job.files.reduce((n,file) => n+file.byteLength,0);
  const transferred = job.files.reduce((n,file) => n+file.transferred,0);
  let state = job.state;
  if (!terminal.has(state) && job.watchUntil <= Date.now()) state = "checking";
  else if (state === "sending") state = bytes && transferred < bytes ? "transferring" : "claimed";
  else if (["return_staged","return_accepted"].includes(state)) state = "returning";
  else if (state === "return_checking") state = job.reason ? "checking" : "returning";
  return {operationId,source,target,sourceProjectId:job.sourceProjectId,state,revision,reference,turnId,returnReference,updated,
    answer,truncated,bytes,transferred,files:job.files.map(({name,byteLength})=>({name,byteLength}))};
}

export function mobileDelegations({config,gatewayId,path,files,sourceProjectId}) {
  return async function delegate({action,id},input) {
    if (input?.gatewayId !== gatewayId || !splitSessionKey(input.sessionId)) throw invalid();
    const source = {gatewayId, sessionId:input.sessionId};
    const dir = config.configFile && await outboxForHost(path,config).catch(error => {
      if (error.code !== "ENOENT") throw error;
    });
    const available = dir && await profile(path);
    const peers = available?.peers[gatewayId]?.appKey ? Object.entries(available.peers)
      .filter(([,p])=>p.sourceId === gatewayId && p.linkKey).map(([key])=>key) : [];
    if (action === "list" && !dir) return {peers,delegations:[]};
    if (!dir) throw new HttpError(409,"NO_HANDOFF_PROFILE","请先连接协作电脑");
    const box = openOutbox(dir);
    try {
      if (action === "list") {
        let finished = 0;
        const delegations = box.mobileJobs(source)
          .filter(job=>!terminal.has(job.state) || ++finished<=40).map(view);
        return {peers,delegations};
      }
      if (action === "cancel") {
        const job = box.find(id);
        if (!job?.mobileKey || job.source.gatewayId !== gatewayId || job.source.sessionId !== source.sessionId) {
          throw new HttpError(404,"NO_HANDOFF","未找到该委托");
        }
        try { return {delegation:view(box.cancel(id))}; }
        catch { throw new HttpError(409,"ALREADY_CLAIMED","已开始投递，请刷新进度"); }
      }
      const {operationId, target, attachmentIds=[], text=""} = input;
      if (!validOperationId(operationId) || typeof text !== "string" || text.length > 11954 ||
          !Array.isArray(attachmentIds) || attachmentIds.length > 8 || attachmentIds.some(id=>typeof id !== "string") ||
          new Set(attachmentIds).size !== attachmentIds.length || (!text.trim() && !attachmentIds.length) ||
          !splitSessionKey(target?.sessionId) || typeof target.gatewayId !== "string" || target.gatewayId===gatewayId) throw invalid();
      const mobileKey = sha(JSON.stringify([gatewayId,source.sessionId,target.gatewayId,target.sessionId,text,attachmentIds]));
      // Check the immutable request before resolving expiring phone uploads.
      const existing = box.find(operationId);
      if (existing) {
        if (existing.mobileKey !== mobileKey) throw conflict();
        return {delegation:view(existing)};
      }
      if (config.holdSessionWrites) throw new HttpError(503,"SESSION_WRITES_HELD","正在切换网关");
      if (!peers.includes(target.gatewayId)) throw new HttpError(409,"NO_HANDOFF_LINK","电脑协作连接不可用");
      const items = files.resolve(attachmentIds,source.sessionId);
      const projectId=await sourceProjectId?.(source.sessionId);
      const job = await box.submit({id:operationId,source,target,automatic:true,mobileKey,sourceProjectId:projectId,
        text:text.trim() || items.map(item=>item.name).join("\n"),files:items});
      if (job.revision === 0) startWatcher(path,job.id);
      return {delegation:view(job)};
    } catch (error) {
      if (error.message === "Operation ID already used") throw conflict();
      if (error.message === "SOURCE_CHANGED" || error.code === "ENOENT") {
        throw new HttpError(409,"SOURCE_CHANGED","原文件已变化，请重新选择文件");
      }
      throw error;
    } finally { box.close(); }
  };
}
