import { DatabaseSync } from "node:sqlite";
import { mkdirSync, createReadStream } from "node:fs";
import { copyFile, rename, stat, unlink } from "node:fs/promises";
import { basename, extname, join } from "node:path";
import { createHash, randomUUID } from "node:crypto";
import { conversationReference } from "../../contracts/session-key.mjs";
import { deviceTarget, targetKey } from "../../contracts/device-target.mjs";
import { connectPeer, matchingAnswer, uploadFile } from "./peer.mjs";
import { fileTransferLimits } from "../../contracts/transport-contract.mjs";

const types = {".txt":"text/plain", ".md":"text/markdown", ".pdf":"application/pdf",
  ".png":"image/png", ".jpg":"image/jpeg", ".jpeg":"image/jpeg", ".mp4":"video/mp4",
  ".mp3":"audio/mpeg", ".wav":"audio/wav", ".m4a":"audio/mp4", ".ogg":"audio/ogg", ".flac":"audio/flac", ".aac":"audio/aac",
  ".zip":"application/zip"};
const final = new Set(["cancelled","rejected","failed","returned","completed","return_rejected"]);
const digest = value => createHash("sha256").update(value).digest("hex");
const targetOf = value => deviceTarget(value.gatewayId, value.sessionId);
const ageLimit = 24 * 3600000;

async function snapshot(root, input) {
  const original = typeof input === "string" ? undefined : input;
  const path = original ? original.localPath : input;
  const meta = await stat(path);
  if (original && meta.size !== original.byteLength) throw Error("SOURCE_CHANGED");
  if (!meta.isFile() || !meta.size || meta.size > fileTransferLimits.maxFileBytes) throw Error("File must be 1 byte to 64 MiB");
  const temp = join(root, "." + randomUUID());
  try {
    await copyFile(path,temp);
    const hash = createHash("sha256");
    for await (const chunk of createReadStream(temp)) hash.update(chunk);
    const current = await stat(path);
    if (current.size !== meta.size || current.mtimeMs !== meta.mtimeMs) throw Error("SOURCE_CHANGED");
    const sha256 = hash.digest("hex");
    if (original && sha256 !== original.sha256) throw Error("SOURCE_CHANGED");
    const dest = join(root,sha256);
    if (!await stat(dest).catch(()=>null)) await rename(temp,dest);
    return {name:original?.name ?? basename(path), mediaType:original?.mediaType ?? types[extname(path).toLowerCase()] ?? "application/octet-stream",
      byteLength:meta.size, sha256};
  } finally { await unlink(temp).catch(error=>{if(error.code!=="ENOENT") throw error;}); }
}

export function openOutbox(root) {
  mkdirSync(root,{recursive:true});
  const db = new DatabaseSync(join(root,"handoffs.sqlite"));
  db.exec(`PRAGMA busy_timeout=1000; PRAGMA journal_mode=WAL;
    CREATE TABLE IF NOT EXISTS jobs(id TEXT PRIMARY KEY,revision INTEGER NOT NULL,body TEXT NOT NULL);
    CREATE TABLE IF NOT EXISTS uploads(identity TEXT PRIMARY KEY,upload TEXT NOT NULL);`);
  const read = db.prepare("SELECT body FROM jobs WHERE id=?");
  const update = db.prepare("UPDATE jobs SET revision=revision+1,body=? WHERE id=? AND revision=?");
  const lookup = db.prepare("SELECT upload FROM uploads WHERE identity=?");
  const remember = db.prepare("INSERT OR IGNORE INTO uploads VALUES(?,?)");
  function get(id) {
    const row = read.get(id);
    if (!row) throw Error("Unknown handoff");
    return JSON.parse(row.body);
  }
  function save(job,changes) {
    const next = {...job, ...changes, revision:job.revision+1, updated:Date.now()};
    if (!update.run(JSON.stringify(next),job.id,job.revision).changes) throw Error("JOB_CHANGED");
    Object.assign(job,next);
    return job;
  }
  let closed = false;
  return {
    get, save,
    find: id => read.get(id) ? get(id) : undefined,
    mobileJobs: source => db.prepare("SELECT body FROM jobs WHERE json_extract(body,'$.mobileKey') IS NOT NULL " +
      "AND json_extract(body,'$.source.gatewayId')=? AND json_extract(body,'$.source.sessionId')=? ORDER BY rowid DESC")
      .all(source.gatewayId,source.sessionId).map(row=>JSON.parse(row.body)),
    file: hash=>join(root,hash),
    list: ()=>db.prepare("SELECT body FROM jobs ORDER BY rowid DESC").all().map(row=>JSON.parse(row.body)),
    resumable(now=Date.now()) {
      return db.prepare("SELECT id FROM jobs WHERE json_extract(body,'$.watchUntil') > ?").all(now)
        .map(row=>get(row.id)).filter(job=>!final.has(job.state));
    },
    async submit({id=randomUUID(), target, source, text, files=[], automatic=false, mobileKey,sourceProjectId}) {
      if (!/^[a-zA-Z0-9_-]{1,128}$/.test(id) || typeof text !== "string" || !text.trim() || files.length>8) {
        throw Error("Specify an operation ID, non-empty text, and at most eight files");
      }
      target = targetOf(target);
      source = source ? targetOf(source) : null;
      if (source && targetKey(source) === targetKey(target)) throw Error("Return target must differ");
      const attachments = [];
      for (const path of files) {
        const file = await snapshot(root,path);
        const key = digest(JSON.stringify([target,file]));
        remember.run(key,randomUUID());
        attachments.push({...file, operationId:lookup.get(key).upload, transferred:0});
      }
      const fingerprint = digest(JSON.stringify([target,source,text,attachments]));
      const job = {id, target, source, text, files:attachments, fingerprint, revision:0, state:"staged",
        ...(mobileKey && {mobileKey,sourceProjectId}),
        marker:"[Pocket " + randomUUID() + "]", returnId:randomUUID(), created:Date.now(), updated:Date.now(),
        ...(automatic ? {watchUntil:Date.now()+ageLimit} : {})};
      db.prepare("INSERT OR IGNORE INTO jobs VALUES(?,0,?)").run(id,JSON.stringify(job));
      const existing = get(id);
      if (existing.fingerprint !== fingerprint || existing.mobileKey !== mobileKey) throw Error("Operation ID already used");
      return existing;
    },
    cancel(id) {
      const job=get(id);
      if (job.state === "cancelled") return job;
      if (job.state !== "staged") throw Error("Already attempted; check the target receipt");
      return save(job,{state:"cancelled"});
    },
    close(){ if (!closed) { closed=true; db.close(); } },
  };
}

function receipt(job, value, returning) {
  const id = returning ? job.returnId : job.id;
  const target = returning ? job.source : job.target;
  if (!value || value.sessionId !== target.sessionId || value.operationId !== id) throw Error("RECEIPT_MISMATCH");
  const reference = returning ? job.returnReference : job.reference;
  if (reference && value.reference && value.reference !== reference) throw Error("RECEIPT_MISMATCH");
  const state = value.receiptState ?? value.state;
  if (state === "rejected" || state === "cancelled") {
    return {state:returning ? "return_rejected" : "rejected",reason:value.reasonCode || state};
  }
  if (!["accepted","queued","applied","completed"].includes(state)) throw Error("PENDING_CONFIRMATION");
  if (returning) return {state:["applied","completed"].includes(state) ? "returned" : "return_accepted",
    returnReference:value.reference ?? job.returnReference, returnState:state, reason:null};
  if (state==="completed" && value.turnOutcome && value.turnOutcome!=="completed") {
    return {state:"failed",reference:value.reference ?? job.reference,reason:value.reasonCode || value.turnOutcome};
  }
  // History visibility can close the operation before there is an assistant answer.
  return {state:state==="completed" ? "checking" : state==="applied" ? "running" : "accepted",
    reference:value.reference ?? job.reference, targetState:state, reason:null};
}

async function deliver(box, job, peer, returning) {
  const id = returning ? job.returnId : job.id;
  const target = returning ? job.source : job.target;
  const attachments = [];
  if (!returning) {
    if (job.files.some(file=>file.byteLength > peer.maxFileBytes)) {
      box.save(job,{state:"rejected",reason:"PEER_FILE_LIMIT",maxFileBytes:peer.maxFileBytes});
      return;
    }
    for (const file of job.files) {
      attachments.push(await uploadFile(peer,target.sessionId,file,box.file(file.sha256),bytes=>{
        file.transferred=bytes;
        box.save(job,{files:job.files});
      }));
    }
  }
  let text = job.marker + "\n" + job.text;
  if (!returning && job.source && job.sourceProjectId) {
    const url = conversationReference("conversation://gateway/" + job.source.gatewayId + "/" + job.source.sessionId);
    const origin = url && "\n\n[来源会话](" + url.href + ") · " + JSON.stringify(job.sourceProjectId);
    if (origin && text.length + origin.length <= 12000) text += origin;
  }
  if (returning) {
    const ref = conversationReference("conversation://gateway/" + job.target.gatewayId + "/" + job.target.sessionId);
    const jump = ref ? "[查看目标会话](" + ref.href + ")\n" : "";
    let header = "[委托结果 " + job.id + "]\n" + jump;
    if (job.truncated || header.length + job.answer.length > 12000) {
      header = "[委托结果 " + job.id + " · 摘录]\n" + jump;
      job.truncated = true;
    }
    text = header + job.answer.slice(0,12000-header.length).replace(/[\uD800-\uDBFF]$/, "");
  }
  const pending = returning ? "return_checking" : "checking";
  box.save(job,{state:pending, attempted:Date.now(), reason:null});
  function recordResponse(changes) {
    // A restart can replace the observer while the original POST is in flight.
    // Keep its response only while the same leg is still waiting for that attempt.
    const current=box.get(job.id);
    if (current.attempted!==job.attempted || current.state!==pending) throw Error("JOB_CHANGED");
    Object.assign(job,box.save(current,changes));
  }
  try {
    const sent = await peer.post({operationId:id, text, attachments, mode:"queue", isolated:true});
    recordResponse(receipt(job,sent,returning));
  } catch(error) {
    if (error.message==="OP_CONFLICT" || [400,401,403,404,413,422].includes(error.status)) {
      recordResponse({state:returning?"return_rejected":"rejected",reason:error.message});
      return;
    }
    throw error;
  }
}

export async function runOne(box,id,peers,request=fetch,runner) {
  const job=box.get(id);
  if (final.has(job.state) || (runner && job.runner!==runner)) return job;
  try {
    const returning = job.state.startsWith("return_");
    const peer = await connectPeer(returning ? job.source : job.target, peers, request);
    if (job.state === "staged" || job.state === "sending" || job.state === "return_staged") {
      if (job.mobileKey && job.state === "staged") box.save(job,{state:"sending",reason:null});
      await deliver(box,job,peer,returning);
    } else if (returning) {
      const result = receipt(job,await peer.lookup(job.returnId),true);
      // A desktop queue can still say queued after the native input is
      // visible. Only the source gateway's exact return operation proves it.
      if (job.mobileKey && result.state==="return_accepted" && result.returnReference &&
          await peer.returnVisible?.(job.returnId,result.returnReference)) {
        result.state="returned";
      }
      box.save(job,result);
    } else {
      const value = await peer.lookup(job.id).catch(error=>{
        if (error.status!==404) throw error;
        return null;
      });
      const unconfirmed = !job.reference && !job.targetState;
      if (value && !unconfirmed) box.save(job,receipt(job,value,false));
      else if (!value && job.state!=="checking") box.save(job,{state:"checking",reason:"MISSING_RECEIPT"});
      if (final.has(job.state)) return job;
      const {seen,reply,unbound,cursor,reference} = peer.answer ? await peer.answer(job.id) : await matchingAnswer(peer,job);
      if (cursor || job.historyCursor) box.save(job,{historyCursor:cursor});
      if (unconfirmed && value && reference && reference===value.reference) {
        box.save(job,receipt(job,value,false));
        if (final.has(job.state)) return job;
      }
      if (reply?.turnId && !unbound) {
        box.save(job,{state:job.source?"return_staged":"completed",targetState:"completed",
          answer:reply.text,answerId:reply.id,turnId:reply.turnId, truncated:!!reply.truncated});
        if (job.source) await deliver(box,job,await connectPeer(job.source,peers,request),true);
      } else if (unbound || reply) box.save(job,{state:"checking",reason:"AMBIGUOUS_TURN"});
      else if (seen && job.targetState!=="completed") box.save(job,{state:"running"});
    }
    return job;
  } catch(error) {
    if (error.message==="JOB_CHANGED") return box.get(id);
    const returnLeg = job.state.startsWith("return_");
    const checking = !["staged","sending","return_staged"].includes(job.state);
    const changes = {reason:error.message};
    if (job.historyCursor && [400,404,409,410].includes(error.status)) changes.historyCursor=undefined;
    if (checking && (error.status===404 || Date.now()-job.attempted>=ageLimit)) {
      changes.state=returnLeg?"return_checking":"checking";
    }
    if (!checking && [400,413,422].includes(error.status)) changes.state=returnLeg?"return_rejected":"rejected";
    try { return box.save(job,changes); }
    catch (e) { if (e.message==="JOB_CHANGED") return box.get(id); throw e; }
  }
}
