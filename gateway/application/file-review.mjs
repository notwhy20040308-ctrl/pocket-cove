import { createHmac } from "node:crypto";
import { previewPolicyRevision } from "../shared/document-redaction.mjs";
import { HttpError, sha } from "../shared/common.mjs";
import { LINE_DELTA_FORMAT, applyLineDelta, createLineDelta } from "../shared/line-delta.mjs";

const MIN_DELTA_TARGET_CHARS = 512;
const DELTA_SAVINGS_RATIO = 0.65;

const missing = () => new HttpError(410, "REVIEW_EXPIRED", "这个版本已过期或已不再开放");
const invalid = () => new HttpError(400, "INVALID_REVIEW", "审阅参数无效");
const uuid = /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/;
const HEX = /^[0-9a-f]{64}$/;

export function reviewLocator(key, params) {
  const view = params.get("view");
  if (view === "document") {
    const messageId = params.get("messageId"), idx = params.get("refIndex");
    const rev = params.get("rev") ?? undefined;
    if (!/^[\w.:|-]{1,200}$/.test(messageId ?? "") || !/^\d{1,2}$/.test(idx ?? "") || Number(idx) > 63 ||
        (rev !== undefined && !/^[a-f0-9]{8,64}$/i.test(rev))) throw invalid();
    return { key, view, messageId, refIndex:Number(idx), rev };
  }
  const activityId = params.get("activityId"), childId = params.get("childId") ?? undefined;
  if (view !== "activity" || !/^[\w.:-]{1,115}$/.test(activityId ?? "") ||
      (childId === undefined ? params.get("includeDiff") !== "1" : !/^[\w.:-]{1,120}$/.test(childId))) throw invalid();
  return { key, view, activityId, childId, includeDiff:childId === undefined };
}

export function fileReview({ gatewayId, key, storage, grant, enrichDocumentMedia }) {
  const sign = (...parts) => createHmac("sha256", key).update(JSON.stringify(["review-v1",previewPolicyRevision,gatewayId,...parts])).digest("hex");
  async function authorize(source, signal) {
    const { file, payload, evidence, sourceTime, locator = source, mediaContext } = await grant(source, signal);
    signal?.throwIfAborted();
    if (!payload) throw missing();
    const kind = source.view === "document" ? "document" : "diff";
    const field = kind === "document" ? "content" : "diff";
    const { [field]: text, embeddedMedia: _ephemeralMedia, ...metadata } = payload;
    if (typeof text !== "string") throw missing();
    const checksum = sha(text);
    const digest = sign("body",kind,checksum,Boolean(metadata.truncated));
    metadata.contentSha256 = checksum;
    const originId = sign("source",locator);
    const fileId = sign("file",kind,file ?? originId);
    return { fileId, originId, locator, sourceTime, digest, text, meta:metadata, version:sign("version",fileId,digest,evidence), kind, field, file, mediaContext };
  }
  async function read(source, params, signal) {
    const mode = params.get("review"), requested = params.get("event"), wanted = params.get("contentId");
    const before = params.get("before"), baseContentId = params.get("baseContentId");
    if (!["meta","body","history"].includes(mode) || (requested !== null && !uuid.test(requested)) ||
        (wanted !== null && !HEX.test(wanted)) || (baseContentId !== null && !HEX.test(baseContentId)) ||
        (before !== null && (!/^\d{1,16}$/.test(before) || !Number.isSafeInteger(Number(before))))) throw invalid();
    const live = await authorize(source, signal);
    const current = storage.record(live);
    const checked = new Map([[live.originId,live]]);
    async function accessible(row) {
      if (!row || row.file !== live.fileId) return false;
      if (!checked.has(row.origin)) {
        const original = JSON.parse(row.source);
        try { checked.set(row.origin, await authorize(original, signal)); }
        catch (error) {
          signal?.throwIfAborted();
          if (![403,404,409,410].includes(error.status)) throw error;
          checked.set(row.origin, null);
        }
      }
      const authorized = checked.get(row.origin);
      return authorized?.fileId === row.file && (live.kind === "document" || authorized.version === row.version);
    }
    function descriptor(row) {
      return { eventId:row.id, contentId:row.digest, fileId:row.file, observedAt:row.time, changedAt:row.changed, gatewayId, kind:live.kind,
        platform:JSON.parse(row.source).key.split(":")[0] };
    }
    if (mode === "history") {
      const rows = storage.page(live.fileId,before ? Number(before) : undefined,9);
      const events = [];
      for (const row of rows.slice(0,8)) if (await accessible(row)) events.push(descriptor(row));
      return { ok:true, events, nextBefore:rows.length > 8 ? rows[7].seq : null };
    }
    const row = requested ? storage.event(requested, live.fileId) : current;
    if (!await accessible(row) || (wanted && wanted !== row.digest)) throw missing();
    const result = { ...JSON.parse(row.metadata), review:descriptor(row) };
    if (live.kind === "document" && row.id !== current.id) result.sourceKind = "captured_snapshot";
    async function attachEmbeddedMedia(docText) {
      if (!enrichDocumentMedia || live.kind !== "document") return;
      const isHtml = result.docKind === "html";
      if (typeof docText !== "string" || (!isHtml && !docText.includes("!["))) return;
      const items = await enrichDocumentMedia({
        source,
        documentFile: live.file,
        content: docText,
        docKind: result.docKind,
        mediaContext: live.mediaContext,
      }, signal).catch(() => []);
      if (Array.isArray(items) && items.length) {
        result.embeddedMedia = items;
      }
    }
    if (mode === "meta") {
      let prev;
      if (storage.previousCandidates) {
        for (const candidate of storage.previousCandidates(live.fileId, row.id, 8)) {
          if (await accessible(candidate)) {
            let contentSha256;
            try { contentSha256 = JSON.parse(candidate.metadata)?.contentSha256; } catch {}
            prev = { eventId: candidate.id, contentId: candidate.digest, contentSha256 };
            break;
          }
        }
      } else if (storage.previousObservation) {
        prev = storage.previousObservation(live.fileId, row.id);
      }
      if (prev) {
        result.review = {
          ...result.review,
          previousEventId: prev.eventId,
          previousContentId: prev.contentId,
          ...(prev.contentSha256 ? { previousSha256: prev.contentSha256 } : {}),
        };
      }
      const metaDocText = row.id === current.id ? live.text : storage.text(row.digest);
      await attachEmbeddedMedia(metaDocText);
      return result;
    }
    if (mode === "body") {
      const targetText = storage.text(row.digest);
      if (targetText === undefined) throw missing();
      await attachEmbeddedMedia(targetText);
      if (baseContentId !== null && targetText.length >= MIN_DELTA_TARGET_CHARS && storage.readBodyForFile) {
        let baseAuthorized = true;
        if (storage.eventsForContent) {
          baseAuthorized = false;
          for (const baseEvent of storage.eventsForContent(live.fileId, baseContentId, 8)) {
            if (await accessible(baseEvent)) { baseAuthorized = true; break; }
          }
        }
        const baseBody = baseAuthorized ? storage.readBodyForFile(live.fileId, baseContentId) : undefined;
        if (baseBody && typeof baseBody.text === "string") {
          const ops = createLineDelta(baseBody.text, targetText);
          if (applyLineDelta(baseBody.text, ops) === targetText) {
            const patchBytes = Buffer.byteLength(JSON.stringify(ops), "utf8");
            const fullBytes = Buffer.byteLength(targetText, "utf8");
            if (patchBytes < Math.floor(fullBytes * DELTA_SAVINGS_RATIO)) {
              result.review = {
                ...result.review,
                mode: "body",
                transfer: "delta",
                baseContentId,
                baseSha256: baseBody.contentSha256 ?? sha(baseBody.text),
                fullBytes,
                patchBytes,
              };
              result.delta = { format: LINE_DELTA_FORMAT, ops };
              return result;
            }
          }
        }
      }
      result.review = { ...result.review, transfer: "full" };
      result[live.field] = targetText;
    }
    return result;
  }
  return { read, close:storage.close };
}
