import { attachmentUploadPath, gatewayIdHeader, handoffPath } from "../../contracts/mobile-routes.mjs";
import { open } from "node:fs/promises";
import { fileTransferLimits, peerFileLimit } from "../../contracts/transport-contract.mjs";

export async function connectPeer(target, peers, request) {
  const peer = typeof peers === "function" ? await peers(target.gatewayId) : peers[target.gatewayId];
  if (!peer) throw Error("TARGET_NOT_CONFIGURED");
  let reason = "TARGET_UNREACHABLE";
  for (const url of peer.urls) {
    const base = url.replace(/\/$/, "");
    async function call(path, body) {
      const response = await request(base + path, {
        headers:{ ...(peer.linkKey ? {"x-pocket-handoff":peer.linkKey} : {"x-pocket-app-key":peer.appKey}), "content-type":"application/json" },
        redirect:"error", signal:AbortSignal.timeout(15000),
        ...(body ? {method:"POST",body:JSON.stringify(body)} : {}),
      });
      const value = await response.json();
      if (response.headers.get(gatewayIdHeader)?.toLowerCase() !== target.gatewayId) {
        throw Error("GATEWAY_MISMATCH");
      }
      if (!response.ok) {
        const error = Object.assign(Error(value.error || "HTTP_" + response.status), {status:response.status});
        throw error;
      }
      return value;
    }
    const exchange = (action, args) => call(handoffPath,{...target,sourceId:peer.sourceId,action,...args});
    let health;
    try {
      health = peer.linkKey ? await exchange("hello") : await call("/api/health?readonly=1");
      if (health.gatewayId?.toLowerCase() !== target.gatewayId) {
        reason = "GATEWAY_MISMATCH";
        continue;
      }
    } catch (error) {
      if (error.status===401 || error.status===403) reason="PAIRING_REJECTED";
      if (error.message==="GATEWAY_MISMATCH") reason=error.message;
      continue;
    }
    if (peer.linkKey) return {
      maxFileBytes:peerFileLimit(health),
      post:input=>exchange("post",{input}),
      lookup:operationId=>exchange("lookup",{operationId}),
      answer:operationId=>exchange("result",{operationId}),
      upload:input=>exchange("upload",{input}),
    };
    const messages = "/api/agents/sessions/" + encodeURIComponent(target.sessionId) + "/messages";
    return {
      maxFileBytes: peerFileLimit(health),
      post: body => call(messages, body),
      lookup: id => call("/api/operations/" + encodeURIComponent(id)),
      returnVisible: async (operationId, reference) => {
        const page = await call(messages + "?limit=5");
        return page.messages?.some(row => row.role === "user" && row.operationId === operationId &&
          row.reference === reference);
      },
      page: before => call(messages + "?limit=50" + (before ? "&before=" + encodeURIComponent(before) : "")),
      upload: body => call(attachmentUploadPath, body),
    };
  }
  throw Error(reason);
}

export async function uploadFile(peer, sessionId, file, snapshot, progress) {
  const { name, byteLength, mediaType, sha256, operationId } = file;
  const start = await peer.upload({action:"begin", operationId, sessionId, name, byteLength, mediaType, sha256,
    ...(byteLength>fileTransferLimits.regularBytes && {asFile:true})});
  let offset = start.received;
  if (!Number.isSafeInteger(offset) || offset < 0 || offset > byteLength) throw Error("INVALID_OFFSET");
  progress(offset);
  if (!start.attachment) {
    const reader = await open(snapshot, "r");
    try {
      const buffer = Buffer.allocUnsafe(fileTransferLimits.chunkBytes);
      while (offset < byteLength) {
        const {bytesRead} = await reader.read(buffer, 0, Math.min(buffer.length,byteLength-offset),offset);
        if (!bytesRead) throw Error("SNAPSHOT_INCOMPLETE");
        const result = await peer.upload({action:"append", operationId, offset, data:buffer.toString("base64",0,bytesRead)});
        if (result.received !== offset + bytesRead) throw Error("INVALID_OFFSET");
        offset = result.received;
        progress(offset);
      }
    } finally { await reader.close(); }
  }
  const attachment = start.attachment ?? (await peer.upload({action:"finish",operationId})).attachment;
  if (!attachment?.id || attachment.sha256 !== sha256 || attachment.byteLength !== byteLength) {
    throw Error("UPLOAD_NOT_CONFIRMED");
  }
  return attachment.id;
}

async function followTurn(peer, {turnId, reference, remaining}, after) {
  for (let i=0; ; i++) {
    const boundary = after.findIndex(m => m.role==="user");
    if (boundary!==-1 && after[boundary].turnId===turnId) return {seen:true,unbound:true};
    const turn = boundary===-1 ? after : after.slice(0,boundary);
    const reply = turn.findLast(m => m.turnId === turnId && m.role === "assistant" &&
      m.status === "final" && m.meta?.phase === "final_answer" && m.text?.trim());
    if (reply) return {seen:true,reply,reference};
    if (turn.some(m=>m.role==="assistant" && m.status==="final" && m.meta?.phase==="final_answer" && !m.turnId)) {
      return {seen:true,unbound:true};
    }
    if (boundary!==-1 || !remaining.length) return {seen:true,reference};
    if (i===5) return {seen:true,reference,cursor:{turnId,reference,remaining}};
    after = (await peer.page(remaining.pop())).messages ?? [];
  }
}

export async function matchingAnswer(peer, job) {
  if (job.historyCursor?.turnId) return followTurn(peer, job.historyCursor, []);
  const newer = [];
  let before = job.historyCursor?.before;
  const previous = job.historyCursor?.remaining ?? [];
  const current = [];
  for (let i=0; i<5; i++) {
    const page = await peer.page(before);
    const messages = page.messages ?? [];
    const anchor = messages.findLast(m => {
      if (m.role !== "user" || (m.operationId && m.operationId !== job.id)) return false;
      if (m.reference && job.reference && m.reference !== job.reference) return false;
      const text = m.text?.replace(/^\[来自手机 AgentPocket\]\r?\n/, "");
      return text?.split(/\r?\n/,1)[0] === job.marker;
    });
    if (anchor) {
      if (!anchor.turnId) return {seen:true,unbound:true};
      const after = messages.slice(messages.indexOf(anchor)+1).concat(newer);
      // Retain only pagination positions, never unrelated message bodies.
      return followTurn(peer,{turnId:anchor.turnId,reference:anchor.reference,remaining:previous},after);
    }
    if (!page.nextBefore || before === page.nextBefore) return {seen:false};
    newer.unshift(...messages);
    current.push(before ?? null);
    before = page.nextBefore;
  }
  return {seen:false,cursor:{before,remaining:previous.concat(current)}};
}
