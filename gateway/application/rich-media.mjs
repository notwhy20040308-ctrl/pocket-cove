import { referencedNodes } from "./session-references.mjs";
import { createHash, createHmac, randomBytes, randomUUID } from "node:crypto";
import { posix, win32 } from "node:path";
import { Readable } from "node:stream";
import { incompleteMediaSource, nativeGeneratedImageSlots, nativeMediaScope, nativeUserImageSlots, requiresNativeMediaScope, richMessageSource, toolMediaSlots } from "../contracts/rich-media-source.mjs";
import { HttpError } from "../shared/common.mjs";
import { extractHtmlImageRefs, extractMarkdownImageRefs, normalizeHtmlDocumentMediaTarget, resolveLocalImageFile } from "../shared/markdown-embedded-media.mjs";
import { imageStorage } from "../storage/rich-media.mjs";
import { richNodes, safeDisplay, streamingText } from "./rich-text.mjs";

const lifetime = 15 * 60_000;
const MAX_ACTIVE_INLINE_BYTES = 64 * 1024 * 1024;
const MAX_INLINE_META_CACHE = 1024;
const missing = () => new HttpError(404, "MEDIA_NOT_FOUND", "图片不可用");
const gone = () => new HttpError(410, "MEDIA_GONE", "请刷新这条消息");
const hash = text => createHash("sha256").update(text).digest("hex");
function chunkedBufferStream(buf, chunkSize = 65536) {
  return Readable.from((function* () {
    for (let offset = 0; offset < buf.length; offset += chunkSize) {
      yield buf.subarray(offset, Math.min(offset + chunkSize, buf.length));
    }
  })());
}
function clipRange(range, total) {
  if (!range) return { start:0, end:total - 1, partial:false };
  const match = /^bytes=(\d*)-(\d*)$/.exec(range);
  if (!match || !(match[1] || match[2])) return;
  const first = Number(match[1]), last = Number(match[2]);
  if (!Number.isSafeInteger(first) || !Number.isSafeInteger(last)) return;
  const start = match[1] ? first : Math.max(0, total - last);
  const end = match[1] && match[2] ? Math.min(last, total - 1) : total - 1;
  if (start <= end) return { start, end, partial:true };
}
const sourceVersion = m => hash(JSON.stringify([m[nativeMediaScope], m.text]));
const formal = (m, key) => m?.role === "assistant" && m.status === "final" &&
  (!m.kind || m.kind === "notice") && !m[incompleteMediaSource] &&
  (!requiresNativeMediaScope(key) || Boolean(m[nativeMediaScope])) &&
  !m.delivery && !m.attachments?.length &&
  (!m.meta?.phase || m.meta.phase === "final_answer" || m.meta.phase === "commentary") &&
  !m.truncated && typeof m.id === "string" && typeof m.text === "string";

export function richMedia({ gatewayId, appKey, referencesFor, rootsFor, documentMediaRootsFor, confirmBoard, toolResultAllowed = () => true,
    sessionTargetAllowed = () => false, peer, clock = Date.now, storage = imageStorage(), hidden }) {
  const grants = new Map();
  const userAttachments = new Map();
  const messages = new Map();
  const inlineMetadataCache = new Map();
  const inlineBytesByDigest = new Map();
  const inlineStates = new Set();
  let activeInlineBytes = 0;
  const revision = value => createHmac("sha256", appKey).update(JSON.stringify([gatewayId, "image-webp-v1", ...value])).digest("hex");
  function retainInlineGrant(state, grant, digest, bytes) {
    grant.inlineDigest = digest;
    let entry = inlineBytesByDigest.get(digest);
    if (entry) {
      entry.refCount += 1;
    } else {
      entry = { bytes, size: bytes.length, refCount: 1 };
      inlineBytesByDigest.set(digest, entry);
      activeInlineBytes += bytes.length;
    }
    // Share a single immutable Buffer instance per content digest across boards/sessions
    // while keeping every grant's board/session authorization strictly independent.
    grant.inlineBytes = entry.bytes;
    inlineStates.delete(state);
    inlineStates.add(state);
  }
  function releaseInlineGrant(grant) {
    const digest = grant.inlineDigest;
    if (!digest) return;
    grant.inlineDigest = undefined;
    grant.inlineBytes = undefined;
    const entry = inlineBytesByDigest.get(digest);
    if (!entry) return;
    entry.refCount -= 1;
    if (entry.refCount <= 0) {
      inlineBytesByDigest.delete(digest);
      activeInlineBytes = Math.max(0, activeInlineBytes - entry.size);
    }
  }
  function evictInlineStatesIfNeeded(protectedState) {
    while (activeInlineBytes > MAX_ACTIVE_INLINE_BYTES) {
      let oldest;
      for (const candidate of inlineStates) {
        if (candidate !== protectedState) {
          oldest = candidate;
          break;
        }
      }
      if (!oldest) break;
      revoke(oldest);
    }
  }
  function cacheInlineMetadata(metaKey, details) {
    inlineMetadataCache.delete(metaKey);
    inlineMetadataCache.set(metaKey, details);
    if (inlineMetadataCache.size > MAX_INLINE_META_CACHE) {
      inlineMetadataCache.delete(inlineMetadataCache.keys().next().value);
    }
  }
  async function prewarmInlineImageMetadata(sessionKey, allowedRoots, validInline, deadline, signal) {
    signal?.throwIfAborted();
    const resolved = new Map();
    let incomplete = false;
    const uncached = [];
    const seen = new Set();
    for (const img of validInline) {
      if (img.kind === "video" || img.kind === "audio") continue;
      const metaKey = `${img.digest}\0${img.ext}`;
      if (seen.has(metaKey)) continue;
      seen.add(metaKey);
      const cached = inlineMetadataCache.get(metaKey);
      if (cached) {
        inlineMetadataCache.delete(metaKey);
        inlineMetadataCache.set(metaKey, cached);
        resolved.set(metaKey, { ...cached });
      } else {
        uncached.push({ metaKey, mime: img.ext, identity: `result-${img.digest}`, bytes: img.bytes });
      }
    }
    if (!uncached.length) return { resolved, incomplete: false };
    let remaining = uncached;
    if (storage.inspectInlineBatch) {
      try {
        const batch = await storage.inspectInlineBatch(sessionKey, allowedRoots, uncached, deadline);
        signal?.throwIfAborted();
        if (batch?.incomplete) incomplete = true;
        for (const item of uncached) {
          const hit = batch.get(item.identity);
          if (!hit || hit.identity !== item.identity) continue;
          const { identity: _checked, ...details } = hit;
          cacheInlineMetadata(item.metaKey, details);
          resolved.set(item.metaKey, { ...details });
        }
        return { resolved, incomplete: incomplete || deadline.aborted };
      } catch (error) {
        signal?.throwIfAborted();
        if (deadline.aborted) return { resolved, incomplete: true };
        // Batch path threw unexpectedly; fall through to bounded individual recovery.
        incomplete = true;
      }
    }
    if (!storage.inspect) {
      for (const item of remaining) {
        resolved.set(item.metaKey, { kind: "image", variants: ["thumb", "full"], sizeBytes: item.bytes.length });
      }
      return { resolved, incomplete: false };
    }
    // Bounded concurrency=2 recovery / fallback for storage implementations without inspectInlineBatch.
    let cursor = 0;
    let recoveredAll = true;
    const workers = Array.from({ length: Math.min(2, remaining.length) }, async () => {
      while (cursor < remaining.length) {
        if (signal?.aborted) throw signal.reason;
        if (deadline.aborted) {
          recoveredAll = false;
          break;
        }
        const item = remaining[cursor++];
        try {
          const { identity: checked, ...details } = await storage.inspect(
            { session: sessionKey, roots: allowedRoots, mime: item.mime, bytes: item.bytes, identity: item.identity },
            deadline
          );
          if (checked !== item.identity) continue;
          cacheInlineMetadata(item.metaKey, details);
          resolved.set(item.metaKey, { ...details });
        } catch (error) {
          signal?.throwIfAborted();
          recoveredAll = false;
        }
      }
    });
    await Promise.all(workers);
    return { resolved, incomplete: !recoveredAll || deadline.aborted };
  }
  async function inspectInlineMediaEntry(img, request, identity, deadline, signal) {
    if (img.kind === "video") {
      return { kind: "video", variants: ["clip"], sizeBytes: img.bytes.length };
    }
    if (img.kind === "audio") {
      return { kind: "audio", variants: ["audio"], sizeBytes: img.bytes.length };
    }
    const metaKey = `${img.digest}\0${img.ext}`;
    const cached = inlineMetadataCache.get(metaKey);
    if (cached) {
      inlineMetadataCache.delete(metaKey);
      inlineMetadataCache.set(metaKey, cached);
      return { ...cached };
    }
    if (storage.inspect) {
      try {
        const { identity: checked, ...details } = await storage.inspect(
          { ...request, bytes: img.bytes, identity },
          deadline
        );
        if (checked !== identity) return null;
        cacheInlineMetadata(metaKey, details);
        return { ...details };
      } catch {
        signal?.throwIfAborted();
        return null;
      }
    }
    return { kind: "image", variants: ["thumb", "full"], sizeBytes: img.bytes.length };
  }
  function dropGrant(grant) {
    grants.delete(grant.id);
    if (grant.attachmentId) userAttachments.delete(grant.attachmentId);
    releaseInlineGrant(grant);
  }
  function revoke(state) {
    for (const grant of state.files.values()) dropGrant(grant);
    messages.delete(state.key);
    inlineStates.delete(state);
  }
  function hasActiveGrants(mediaIds) {
    if (!Array.isArray(mediaIds)) return true;
    for (const id of mediaIds) {
      if (id && !grants.has(id)) return false;
    }
    return true;
  }
  function sweep() {
    const now = clock();
    for (const state of messages.values()) if (state.until <= now) revoke(state);
  }
  const timer = setInterval(sweep, 60_000);
  timer.unref();

  const readable = (key, session) => session?.id === key && !session.archived && !hidden?.has(key) && session.capabilities?.includes("read");

  function isAllowedFile(roots, file) {
    return roots.some(root => {
      if (file.startsWith("/") && root.startsWith("/")) {
        const part = posix.relative(root, file);
        return part && part !== ".." && !part.startsWith("../") && !posix.isAbsolute(part);
      }
      const part = win32.relative(root, file);
      return part && part !== ".." && !part.startsWith("..\\") && !win32.isAbsolute(part);
    });
  }

  async function projectNativeImages(key, message, slots, workspace, signal) {
    const generated = message.role === "assistant";
    const roots = rootsFor(key, workspace);
    const eligible = slots.filter(slot => slot.bytes
      ? toolResultAllowed(key)
      : !generated && Boolean(slot.file && roots.length > 0 && isAllowedFile(roots, slot.file)));
    const stateKey = JSON.stringify([generated ? "generated-images" : "user-images", key, message.id]);
    const source = hash(JSON.stringify([roots, eligible.map(slot => [slot.slot, slot.mime, slot.identity, slot.file])]));
    let state = messages.get(stateKey);
    if (state && (state.source !== source || state.until <= clock())) {
      revoke(state);
      state = undefined;
    }
    if (!eligible.length) return [];
    if (!state) {
      state = { key: stateKey, until: clock() + lifetime, files: new Map(), source };
      messages.set(stateKey, state);
    }
    let deadline;
    const images = [];
    for (const item of eligible) {
      let request;
      let identity;
      if (item.bytes) {
        request = { session: key, roots, mime: item.mime };
        identity = item.identity;
      } else {
        deadline ??= signal ? AbortSignal.any([signal, AbortSignal.timeout(7000)]) : AbortSignal.timeout(7000);
        if (deadline.aborted) break;
        request = { session: key, roots, file: item.file };
        try { identity = await storage.probe(request, deadline); }
        catch {
          const stale = state.files.get(item.slot);
          if (stale) { dropGrant(stale); state.files.delete(item.slot); }
          continue;
        }
        if (messages.get(stateKey) !== state || state.until <= clock()) break;
      }
      let grant = state.files.get(item.slot);
      if (!grant || grant.identity !== identity || !grants.has(grant.id)) {
        if (grant) dropGrant(grant);
        let preview;
        if (generated && storage.inspect) {
          deadline ??= signal ? AbortSignal.any([signal, AbortSignal.timeout(7000)]) : AbortSignal.timeout(7000);
          try {
            const { identity:checked, ...details } = await storage.inspect({ ...request, bytes:item.bytes, identity }, deadline);
            if (checked !== identity || messages.get(stateKey) !== state) continue;
            preview = details;
          } catch { continue; }
        }
        const day = new Date(clock()).toISOString().slice(0, 10).replaceAll("-", "");
        const attachmentId = generated ? undefined : `att-${day}-${randomUUID()}`;
        grant = { id: randomBytes(16).toString("base64url"), key, messageId: message.id, nativeImageSlot: item.slot,
          role:message.role, request, identity, preview, until: state.until, tags: new Map(), attachmentId };
        state.files.set(item.slot, grant);
        grants.set(grant.id, grant);
        if (attachmentId) userAttachments.set(attachmentId, grant.id);
      }
      if (generated) {
        images.push({kind:"image", ...grant.preview, label:message.text, start:0, end:message.text.length, mediaId:grant.id,
          revision:revision([key,message.id,item.slot,identity]), expiresAt:new Date(grant.until).toISOString()});
        continue;
      }
      const url = `/api/attachments/${grant.attachmentId}`;
      images.push({ id: grant.attachmentId, name: `图片 ${images.length + 1}`, kind: "image", mediaType: "image/webp",
        ...(item.bytes ? { byteLength: item.bytes.length } : {}), url, thumbUrl: `${url}?thumb=1` });
    }
    if (!state.files.size && messages.get(stateKey) === state) revoke(state);
    return images;
  }

  function userAttachment(attachmentId, variant) {
    const grant = grants.get(userAttachments.get(attachmentId));
    return grant && { key: grant.key, id: grant.id, variant };
  }

  async function project(key, session, message, { workspace, provisional = false, delivery = false, signal, documentTarget } = {}) {
    if (typeof message?.text !== "string") return message;
    const mediaSupported = richMessageSource(key);
    const trusted = !delivery && !provisional && readable(key, session);
    let references;
    if (referencesFor && trusted && message.role === "assistant" && !message.kind && !message.truncated) {
      try { references = await referencesFor(key, message); } catch { /* Preserve readable prose on a missing native index. */ }
    }
    if (!mediaSupported && !references) return message;
    const pending = references?.pendingFrom;
    const text = message.status === "streaming" && Number.isSafeInteger(pending) && pending >= 0
      ? message.text.slice(0, pending) : message.text;
    const { richRefs: ignored, [nativeUserImageSlots]: userImages, [nativeGeneratedImageSlots]: generatedImages, ...base } = message;
    if (mediaSupported && base.kind === "question" && base.meta?.question) {
      base.meta = { ...base.meta, question: { items: base.meta.question.items.map(q => ({
        ...q, prompt: safeDisplay(q.prompt), options: q.options.map(o => ({ ...o, label: safeDisplay(o.label) })),
      })) } };
    }
    if (mediaSupported && base.kind === "question_answer" && base.meta?.questionAnswer) {
      const answer = base.meta.questionAnswer;
      base.meta = { ...base.meta, questionAnswer: { ...answer, items: answer.items.map(item => ({
        ...item, prompt: safeDisplay(item.prompt), writeInText: safeDisplay(item.writeInText),
        selectedLabels: item.selectedLabels.map(safeDisplay),
      })) } };
    }
    if (userImages?.length && message.role === "user" && !base.attachments?.length && trusted) {
      const attachments = await projectNativeImages(key, message, userImages, workspace, signal);
      return { ...base, text: safeDisplay(text), ...(attachments.length ? { attachments } : {}) };
    }
    const verified = trusted && formal(message, key);
    if (verified && generatedImages?.length) {
      const richRefs = await projectNativeImages(key, message, generatedImages, workspace, signal);
      return {...base, ...(richRefs.length ? {richRefs} : {})};
    }
    const msgKey = JSON.stringify([key, message.id]);
    let state = messages.get(msgKey);
    const source = verified ? sourceVersion(message) : undefined;
    const observed = !delivery && !provisional && Array.isArray(session?.capabilities);
    if (state && (state.until <= clock() || observed && state.source !== source)) {
      revoke(state);
      state = undefined;
    }
    if (message.status === "streaming" && references?.refs?.length) {
      const prose = value => [mediaSupported ? streamingText(value) : value];
      return { ...base, text: Array.from(referencedNodes(text, references.refs, prose, hidden),
        node => typeof node === "string" ? node : node.label).join("") };
    }
    if (!verified && !mediaSupported) return { ...base, text };
    if (!verified) return { ...base, text: message.status === "streaming" ? streamingText(text) : safeDisplay(text) };
    let output = "";
    let deadline;
    const probed = new Map();
    const richRefs = [];
    const relativeImageTarget = workspace
      ? rawTarget => resolveLocalImageFile(rawTarget, undefined, { baseDir: workspace })
      : undefined;
    const prose = mediaSupported
      ? value => richNodes(value, true, false, (target, owner) =>
          owner && owner !== gatewayId?.toLowerCase() ? true : sessionTargetAllowed(target) && !hidden?.has(target), documentTarget, relativeImageTarget)
      : value => [value];
    const nodes = [...referencedNodes(text, references?.refs, prose, hidden)];
    const paths = [...new Set(nodes.filter(n => n.kind === "image" || n.kind === "video" || n.kind === "audio").map(n => n.file))];
    const allowed = paths.length ? rootsFor(key, workspace) : [];
    const eligible = paths.filter(file => isAllowedFile(allowed, file));
    let batch;
    if (eligible.length > 1 && storage.inspectFiles) {
      deadline = signal ? AbortSignal.any([signal, AbortSignal.timeout(7000)]) : AbortSignal.timeout(7000);
      batch = await storage.inspectFiles(key, allowed, eligible, deadline).catch(() => new Map());
    }
    for (const n of nodes) {
      if (typeof n === "string") { output += n; continue; }
      const start = output.length;
      output += n.label;
      const ref = { start, end: output.length, label: n.label, kind: n.kind };
      if (n.kind === "session") richRefs.push({ ...ref, sessionId: n.sessionId });
      if (n.kind === "link") richRefs.push({ ...ref, href: n.href });
      if (n.kind !== "image" && n.kind !== "video" && n.kind !== "audio") continue;
      if (!eligible.includes(n.file)) continue;
      if (!state) {
        state = messages.get(msgKey);
        if (state && state.source !== source) continue;
        if (!state) {
          state = { key: msgKey, until: clock() + lifetime, files: new Map(), source };
          messages.set(msgKey, state);
        }
      }
      const request = { session: key, roots: allowed, file: n.file };
      deadline ??= signal ? AbortSignal.any([signal, AbortSignal.timeout(7000)]) : AbortSignal.timeout(7000);
      if (deadline.aborted) continue;
      let metadata = batch ? batch.get(n.file) : probed.get(n.file);
      if (batch && !metadata) continue;
      if (!metadata) {
        try { metadata = storage.inspect ? await storage.inspect(request, deadline) : {identity:await storage.probe(request, deadline)}; }
        catch { continue; }
        probed.set(n.file, metadata);
      }
      const { identity, ...preview } = metadata;
      if (n.kind === "video" && !preview.variants?.includes("clip")) continue;
      if (n.kind === "audio" && !preview.variants?.includes("audio")) continue;
      if (messages.get(msgKey) !== state || state.until <= clock()) continue;
      const slot = n.file.replaceAll("/", "\\").toLowerCase();
      let grant = state.files.get(slot);
      if (grant?.identity !== identity || !grants.has(grant.id)) {
        if (grant) dropGrant(grant);
        grant = { id: randomBytes(16).toString("base64url"), key, messageId: message.id, source,
          request, identity, preview, tags: new Map(), until: state.until, revision: revision([key, message.id, source, slot, identity]) };
        state.files.set(slot, grant);
        grants.set(grant.id, grant);
      }
      const { transcode: _transcode, ...publicPreview } = preview;
      richRefs.push({ ...ref, ...publicPreview, mediaId: grant.id, revision: grant.revision, expiresAt: new Date(grant.until).toISOString() });
    }
    return { ...base, text: output, ...(richRefs.length || state ? { richRefs } : {}) };
  }

  const slotVersion = slot => hash(JSON.stringify([slot.slot, slot.role, slot.source, slot.file, slot.digest]));
  async function projectActivity(key, view, signal) {
    const detail = view?.detail;
    if (!detail) return;
    const { [toolMediaSlots]:slots = [], ...publicDetail } = detail;
    const stateKey = JSON.stringify(["activity", key, detail.id]);
    const allowed = rootsFor(key, view.mediaWorkspace);
    const eligible = readable(key, view.session) ? slots.filter(slot => slot.bytes ? toolResultAllowed(key) : allowed.length > 0) : [];
    const source = hash(JSON.stringify([allowed, eligible.map(slotVersion)]));
    let state = messages.get(stateKey);
    if (state && (state.source !== source || state.until <= clock())) {
      revoke(state);
      state = undefined;
    }
    if (!eligible.length) return publicDetail;
    if (!state) {
      state = { key:stateKey, until:clock() + lifetime, files:new Map(), source };
      messages.set(stateKey, state);
    }
    const media = [];
    for (const slot of eligible) {
      signal?.throwIfAborted();
      const request = { session:key, roots:allowed, ...(slot.file ? { file:slot.file } : { mime:slot.mime }) };
      let identity, preview;
      try {
        const input = slot.bytes ? { ...request, bytes:slot.bytes } : request;
        if (storage.inspect) {
          const { identity: checked, ...details } = await storage.inspect(input, signal);
          identity = checked;
          preview = details;
        } else identity = await storage.probe(input, signal);
      } catch {
        signal?.throwIfAborted();
        continue;
      }
      if (messages.get(stateKey) !== state || state.until <= clock()) break;
      let grant = state.files.get(slot.slot);
      if (!grant || grant.identity !== identity || !grants.has(grant.id)) {
        if (grant) dropGrant(grant);
        const version = slotVersion(slot);
        grant = { id:randomBytes(16).toString("base64url"), key, activityId:detail.id, slot:slot.slot,
          source:version, request, identity, preview, until:state.until, tags:new Map(),
          revision:revision(["activity", key, detail.id, version, identity]) };
        state.files.set(slot.slot, grant);
        grants.set(grant.id, grant);
      }
      media.push({ ...grant.preview, slot:slot.slot, role:slot.role, label:slot.label, availability:"available",
        mediaId:grant.id, revision:grant.revision, expiresAt:new Date(grant.until).toISOString() });
    }
    return media.length ? { ...publicDetail, media } : publicDetail;
  }

  async function projectDocumentMedia(
    key,
    { session, workspace, messageId, documentFile, content, docKind, inlineImages = [], includeDocRoots = false },
    signal
  ) {
    if (!readable(key, session) || typeof content !== "string") return [];
    const isHtml = docKind === "html";
    if (!isHtml && !content.includes("![")) return [];
    const extracted = isHtml
      ? extractHtmlImageRefs(content, documentFile, { allowParent: includeDocRoots })
      : extractMarkdownImageRefs(content, documentFile);
    const allowed = includeDocRoots && documentMediaRootsFor
      ? documentMediaRootsFor(key, workspace)
      : rootsFor(key, workspace);
    const eligible = allowed.length ? extracted.filter(item => isAllowedFile(allowed, item.file)) : [];
    const validInline = isHtml && Array.isArray(inlineImages)
      ? inlineImages.filter(img => img && typeof img.target === "string" && typeof img.ext === "string" &&
          typeof img.digest === "string" && Buffer.isBuffer(img.bytes) && img.bytes.length > 0)
      : [];
    if (!eligible.length && !validInline.length) return [];

    const normalizedDoc = typeof documentFile === "string" ? documentFile.replaceAll("/", "\\").toLowerCase() : "";
    const stateKey = JSON.stringify(["document", key, normalizedDoc || messageId || ""]);
    const uniqueFiles = [...new Set(eligible.map(item => item.file))];
    const inlineSig = validInline.map(img => [img.target, img.digest]);
    const source = hash(JSON.stringify([allowed, uniqueFiles, inlineSig]));
    let state = messages.get(stateKey);
    if (state && (state.until <= clock() || state.source !== source)) {
      revoke(state);
      state = undefined;
    }
    if (!state) {
      state = { key: stateKey, until: clock() + lifetime, files: new Map(), source };
      messages.set(stateKey, state);
    }

    const deadline = signal ? AbortSignal.any([signal, AbortSignal.timeout(7000)]) : AbortSignal.timeout(7000);
    let batch;
    const probed = new Map();
    if (uniqueFiles.length > 1 && storage.inspectFiles) {
      batch = await storage.inspectFiles(key, allowed, uniqueFiles, deadline, { documentMedia: includeDocRoots }).catch(() => new Map());
    }

    const results = [];
    for (const item of eligible) {
      if (deadline.aborted) break;
      const request = { session: key, roots: allowed, file: item.file, ...(includeDocRoots ? { document_media: true } : {}) };
      let metadata = batch ? batch.get(item.file) : probed.get(item.file);
      if (batch && !metadata) continue;
      if (!metadata) {
        try {
          metadata = storage.inspect
            ? await storage.inspect(request, deadline)
            : { identity: await storage.probe(request, deadline) };
        } catch {
          signal?.throwIfAborted();
          continue;
        }
        probed.set(item.file, metadata);
      }
      if (messages.get(stateKey) !== state || state.until <= clock()) break;
      const { identity, ...preview } = metadata;
      const slot = item.file.replaceAll("/", "\\").toLowerCase();
      let grant = state.files.get(slot);
      if (!grant || grant.identity !== identity || !grants.has(grant.id)) {
        if (grant) dropGrant(grant);
        grant = {
          id: randomBytes(16).toString("base64url"),
          key,
          messageId,
          documentFile: normalizedDoc || "document",
          includeDocRoots,
          source,
          request,
          identity,
          preview,
          tags: new Map(),
          until: state.until,
          revision: revision(["document", key, normalizedDoc, slot, identity]),
        };
        state.files.set(slot, grant);
        grants.set(grant.id, grant);
      }
      const { transcode: _transcode, ...publicPreview } = preview;
      results.push({
        target: item.target,
        kind: publicPreview.kind || (/\.mp3$/i.test(item.file) ? "audio" : /\.mp4$/i.test(item.file) ? "video" : "image"),
        label: item.label,
        ...publicPreview,
        mediaId: grant.id,
        revision: grant.revision,
        expiresAt: new Date(grant.until).toISOString(),
      });
    }

    let incomplete = false;
    if (validInline.length) {
      const { resolved: prewarmedMeta, incomplete: inlineIncomplete } = await prewarmInlineImageMetadata(key, allowed, validInline, deadline, signal);
      if (inlineIncomplete) incomplete = true;
      for (const img of validInline) {
        if (deadline.aborted) {
          incomplete = true;
          break;
        }
        const slot = `inline:${img.target.toLowerCase()}`;
        const identity = `result-${img.digest}`;
        let grant = state.files.get(slot);
        if (!grant || grant.identity !== identity || !grants.has(grant.id)) {
          if (grant) dropGrant(grant);
          const request = { session: key, roots: allowed, mime: img.ext };
          const preview = img.kind === "video"
            ? { kind: "video", variants: ["clip"], sizeBytes: img.bytes.length }
            : img.kind === "audio"
              ? { kind: "audio", variants: ["audio"], sizeBytes: img.bytes.length }
              : prewarmedMeta.get(`${img.digest}\0${img.ext}`) ?? null;
          if (!preview) continue;
          if (messages.get(stateKey) !== state || state.until <= clock()) break;
          grant = {
            id: randomBytes(16).toString("base64url"),
            key,
            messageId,
            documentFile: normalizedDoc || "document",
            includeDocRoots,
            source,
            request,
            identity,
            preview,
            tags: new Map(),
            until: state.until,
            revision: revision(["document-inline", key, normalizedDoc, slot, identity]),
          };
          retainInlineGrant(state, grant, img.digest, img.bytes);
          state.files.set(slot, grant);
          grants.set(grant.id, grant);
        } else {
          inlineStates.delete(state);
          inlineStates.add(state);
        }
        const { transcode: _transcode, ...publicPreview } = grant.preview ?? {};
        results.push({
          target: img.target,
          kind: publicPreview.kind || img.kind || "image",
          label: img.label,
          ...publicPreview,
          mediaId: grant.id,
          revision: grant.revision,
          expiresAt: new Date(grant.until).toISOString(),
        });
      }
      evictInlineStatesIfNeeded(state);
    }

    if (!state.files.size && messages.get(stateKey) === state) revoke(state);
    if (incomplete || deadline.aborted) {
      Object.defineProperty(results, "incomplete", { value: true });
    }
    return results;
  }

  async function resolveDocumentMedia(
    key,
    { session, workspace, messageId, documentFile, rawTarget, inlineImages = [], includeDocRoots = false },
    signal
  ) {
    if (!readable(key, session) || typeof documentFile !== "string" || !documentFile.trim()) return null;
    const trimmedTarget = typeof rawTarget === "string" ? rawTarget.trim() : "";
    const normalizedDoc = documentFile.replaceAll("/", "\\").toLowerCase();
    const allowed = includeDocRoots && documentMediaRootsFor
      ? documentMediaRootsFor(key, workspace)
      : rootsFor(key, workspace);

    // Re-sign externalized inline media (`__pocket_inline/...`) strictly from the authorized document's inline manifest; never fall back to disk.
    const lowerTarget = trimmedTarget.replace(/^\.\//, "").toLowerCase();
    if (lowerTarget.startsWith("__pocket_inline/")) {
      const matched = (Array.isArray(inlineImages) ? inlineImages : []).find(
        img => img && typeof img.target === "string" && img.target.toLowerCase() === lowerTarget && Buffer.isBuffer(img.bytes)
      );
      if (!matched) return null;
      const stateKey = JSON.stringify(["document-inline-asset", key, normalizedDoc, lowerTarget]);
      const identity = `result-${matched.digest}`;
      const source = hash(JSON.stringify([allowed, lowerTarget, matched.digest]));
      let state = messages.get(stateKey);
      if (state && (state.until <= clock() || state.source !== source)) {
        revoke(state);
        state = undefined;
      }
      if (!state) {
        state = { key: stateKey, until: clock() + lifetime, files: new Map(), source, isDynamicAsset: true };
        messages.set(stateKey, state);
      }
      const deadline = signal ? AbortSignal.any([signal, AbortSignal.timeout(7000)]) : AbortSignal.timeout(7000);
      const request = { session: key, roots: allowed, mime: matched.ext };
      const preview = await inspectInlineMediaEntry(matched, request, identity, deadline, signal);
      if (!preview) return null;
      if (messages.get(stateKey) !== state || state.until <= clock()) return null;
      const slot = `inline:${lowerTarget}`;
      let grant = state.files.get(slot);
      if (!grant || grant.identity !== identity || !grants.has(grant.id)) {
        if (grant) dropGrant(grant);
        grant = {
          id: randomBytes(16).toString("base64url"),
          key,
          messageId,
          documentFile: normalizedDoc || "document",
          includeDocRoots,
          source,
          request,
          identity,
          preview,
          tags: new Map(),
          until: state.until,
          revision: revision(["document-inline", key, normalizedDoc, slot, identity]),
        };
        retainInlineGrant(state, grant, matched.digest, matched.bytes);
        state.files.set(slot, grant);
        grants.set(grant.id, grant);
      } else {
        inlineStates.delete(state);
        inlineStates.add(state);
      }
      evictInlineStatesIfNeeded(state);
      const { transcode: _transcode, ...publicPreview } = grant.preview ?? {};
      return {
        target: matched.target,
        kind: publicPreview.kind || matched.kind || "image",
        label: matched.label,
        ...publicPreview,
        mediaId: grant.id,
        revision: grant.revision,
        expiresAt: new Date(grant.until).toISOString(),
      };
    }

    const cleanTarget = normalizeHtmlDocumentMediaTarget(trimmedTarget);
    if (!cleanTarget) return null;
    const resolved = resolveLocalImageFile(cleanTarget, documentFile, { allowVideo: true });
    if (!resolved) return null;
    if (!allowed.length || !isAllowedFile(allowed, resolved.file)) return null;

    const slot = resolved.file.replaceAll("/", "\\").toLowerCase();
    const stateKey = JSON.stringify(["document-asset", key, normalizedDoc, slot]);
    const source = hash(JSON.stringify([allowed, resolved.file]));
    let state = messages.get(stateKey);
    if (state && (state.until <= clock() || state.source !== source)) {
      revoke(state);
      state = undefined;
    }
    if (!state) {
      if (messages.size >= 1024) {
        for (const candidate of messages.values()) {
          if (candidate.isDynamicAsset) {
            revoke(candidate);
            if (messages.size < 1024) break;
          }
        }
      }
      state = { key: stateKey, until: clock() + lifetime, files: new Map(), source, isDynamicAsset: true };
      messages.set(stateKey, state);
    }

    const deadline = signal ? AbortSignal.any([signal, AbortSignal.timeout(7000)]) : AbortSignal.timeout(7000);
    const request = { session: key, roots: allowed, file: resolved.file, ...(includeDocRoots ? { document_media: true } : {}) };
    let metadata;
    try {
      metadata = storage.inspect
        ? await storage.inspect(request, deadline)
        : { identity: await storage.probe(request, deadline) };
    } catch {
      signal?.throwIfAborted();
      if (!state.files.size && messages.get(stateKey) === state) revoke(state);
      return null;
    }
    if (messages.get(stateKey) !== state || state.until <= clock()) return null;
    const { identity, ...preview } = metadata;
    let grant = state.files.get(slot);
    if (!grant || grant.identity !== identity || !grants.has(grant.id)) {
      if (grant) dropGrant(grant);
      grant = {
        id: randomBytes(16).toString("base64url"),
        key,
        messageId,
        documentFile: normalizedDoc || "document",
        includeDocRoots,
        source,
        request,
        identity,
        preview,
        tags: new Map(),
        until: state.until,
        revision: revision(["document", key, normalizedDoc, slot, identity]),
      };
      state.files.set(slot, grant);
      grants.set(grant.id, grant);
    }
    const { transcode: _transcode, ...publicPreview } = preview;
    return {
      target: cleanTarget,
      kind: publicPreview.kind || (/\.mp3$/i.test(resolved.file) ? "audio" : /\.mp4$/i.test(resolved.file) ? "video" : "image"),
      label: resolved.fileName,
      ...publicPreview,
      mediaId: grant.id,
      revision: grant.revision,
      expiresAt: new Date(grant.until).toISOString(),
    };
  }

  async function projectBoardMedia(
    { boardId, bindingGeneration, subPath = "", allowedRoots },
    { documentFile, content, inlineImages = [] },
    signal
  ) {
    if (!boardId || !Array.isArray(allowedRoots) || !allowedRoots.length || typeof content !== "string") {
      return { items: [], mediaDigest: "", hasExternalFiles: false, incomplete: false };
    }
    const boardKey = `board:${boardId}`;
    const extracted = extractHtmlImageRefs(content, documentFile, { allowParent: true, includeScriptLiterals: false });
    const eligible = extracted.filter(item => isAllowedFile(allowedRoots, item.file));
    const validInline = Array.isArray(inlineImages)
      ? inlineImages.filter(img => img && typeof img.target === "string" && typeof img.ext === "string" &&
          typeof img.digest === "string" && Buffer.isBuffer(img.bytes) && img.bytes.length > 0)
      : [];
    if (!eligible.length && !validInline.length) return { items: [], mediaDigest: "", hasExternalFiles: false, incomplete: false };

    const normalizedDoc = typeof documentFile === "string" ? documentFile.replaceAll("/", "\\").toLowerCase() : "";
    const stateKey = JSON.stringify(["board-doc", boardId, bindingGeneration, subPath, normalizedDoc]);
    const uniqueFiles = [...new Set(eligible.map(item => item.file))];
    const inlineSig = validInline.map(img => [img.target, img.digest]);
    const source = hash(JSON.stringify([bindingGeneration, allowedRoots, uniqueFiles, inlineSig]));
    let state = messages.get(stateKey);
    if (state && (state.until <= clock() || state.source !== source)) {
      revoke(state);
      state = undefined;
    }
    if (!state) {
      state = { key: stateKey, boardId, bindingGeneration, until: clock() + lifetime, files: new Map(), source };
      messages.set(stateKey, state);
    }

    const deadline = signal ? AbortSignal.any([signal, AbortSignal.timeout(7000)]) : AbortSignal.timeout(7000);
    let batch;
    const probed = new Map();
    if (uniqueFiles.length > 1 && storage.inspectFiles) {
      batch = await storage.inspectFiles(boardKey, allowedRoots, uniqueFiles, deadline, { documentMedia: true }).catch(() => new Map());
    }

    const results = [];
    for (const item of eligible) {
      if (deadline.aborted) break;
      const request = { session: boardKey, roots: allowedRoots, file: item.file, document_media: true };
      let metadata = batch ? batch.get(item.file) : probed.get(item.file);
      if (batch && !metadata) continue;
      if (!metadata) {
        try {
          metadata = storage.inspect
            ? await storage.inspect(request, deadline)
            : { identity: await storage.probe(request, deadline) };
        } catch {
          signal?.throwIfAborted();
          continue;
        }
        probed.set(item.file, metadata);
      }
      if (messages.get(stateKey) !== state || state.until <= clock()) break;
      const { identity, ...preview } = metadata;
      const slot = item.file.replaceAll("/", "\\").toLowerCase();
      let grant = state.files.get(slot);
      if (!grant || grant.identity !== identity || !grants.has(grant.id)) {
        if (grant) dropGrant(grant);
        grant = {
          id: randomBytes(16).toString("base64url"),
          key: boardKey,
          boardId,
          bindingGeneration,
          subPath,
          documentFile: normalizedDoc || "board",
          source,
          request,
          identity,
          preview,
          tags: new Map(),
          until: state.until,
          revision: revision(["board", boardId, bindingGeneration, subPath, slot, identity]),
        };
        state.files.set(slot, grant);
        grants.set(grant.id, grant);
      }
      const { transcode: _transcode, ...publicPreview } = preview;
      results.push({
        target: item.target,
        kind: publicPreview.kind || (/\.mp3$/i.test(item.file) ? "audio" : /\.mp4$/i.test(item.file) ? "video" : "image"),
        label: item.label,
        ...publicPreview,
        mediaId: grant.id,
        revision: grant.revision,
        expiresAt: new Date(grant.until).toISOString(),
      });
    }

    let incomplete = false;
    if (validInline.length) {
      const { resolved: prewarmedMeta, incomplete: inlineIncomplete } = await prewarmInlineImageMetadata(
        boardKey,
        allowedRoots,
        validInline,
        deadline,
        signal
      );
      if (inlineIncomplete) incomplete = true;
      for (const img of validInline) {
        if (deadline.aborted) {
          incomplete = true;
          break;
        }
        const slot = `inline:${img.target.toLowerCase()}`;
        const identity = `result-${img.digest}`;
        let grant = state.files.get(slot);
        if (!grant || grant.identity !== identity || !grants.has(grant.id)) {
          if (grant) dropGrant(grant);
          const request = { session: boardKey, roots: allowedRoots, mime: img.ext };
          const preview = img.kind === "video"
            ? { kind: "video", variants: ["clip"], sizeBytes: img.bytes.length }
            : img.kind === "audio"
              ? { kind: "audio", variants: ["audio"], sizeBytes: img.bytes.length }
              : prewarmedMeta.get(`${img.digest}\0${img.ext}`) ?? null;
          if (!preview) continue;
          if (messages.get(stateKey) !== state || state.until <= clock()) break;
          grant = {
            id: randomBytes(16).toString("base64url"),
            key: boardKey,
            boardId,
            bindingGeneration,
            subPath,
            documentFile: normalizedDoc || "board",
            source,
            request,
            identity,
            preview,
            tags: new Map(),
            until: state.until,
            revision: revision(["board-inline", boardId, bindingGeneration, subPath, slot, identity]),
          };
          retainInlineGrant(state, grant, img.digest, img.bytes);
          state.files.set(slot, grant);
          grants.set(grant.id, grant);
        } else {
          inlineStates.delete(state);
          inlineStates.add(state);
        }
        const { transcode: _transcode, ...publicPreview } = grant.preview ?? {};
        results.push({
          target: img.target,
          kind: publicPreview.kind || img.kind || "image",
          label: img.label,
          ...publicPreview,
          mediaId: grant.id,
          revision: grant.revision,
          expiresAt: new Date(grant.until).toISOString(),
        });
      }
      evictInlineStatesIfNeeded(state);
    }

    if (!state.files.size && messages.get(stateKey) === state) revoke(state);
    if (deadline.aborted) incomplete = true;
    const mediaDigest = results.length
      ? hash(JSON.stringify(results.map(item => [item.target, item.revision]))).slice(0, 24)
      : "";
    return { items: results, mediaDigest, hasExternalFiles: eligible.length > 0, incomplete };
  }

  async function resolveBoardMedia(
    { boardId, bindingGeneration, subPath = "", allowedRoots },
    { documentFile, rawTarget, inlineImages = [] },
    signal
  ) {
    if (!boardId || !Array.isArray(allowedRoots) || !allowedRoots.length || typeof documentFile !== "string" || !documentFile.trim()) {
      return null;
    }
    const boardKey = `board:${boardId}`;
    const trimmedTarget = typeof rawTarget === "string" ? rawTarget.trim() : "";
    const normalizedDoc = documentFile.replaceAll("/", "\\").toLowerCase();

    // Support silent re-sign for externalized inline images (`__pocket_inline/...`) after grant expiry/restart.
    const lowerTarget = trimmedTarget.replace(/^\.\//, "").toLowerCase();
    if (lowerTarget.startsWith("__pocket_inline/")) {
      const matched = (Array.isArray(inlineImages) ? inlineImages : []).find(
        img => img && typeof img.target === "string" && img.target.toLowerCase() === lowerTarget && Buffer.isBuffer(img.bytes)
      );
      if (!matched) return null;
      const stateKey = JSON.stringify(["board-inline-asset", boardId, bindingGeneration, subPath, normalizedDoc, lowerTarget]);
      const identity = `result-${matched.digest}`;
      const source = hash(JSON.stringify([bindingGeneration, allowedRoots, lowerTarget, matched.digest]));
      let state = messages.get(stateKey);
      if (state && (state.until <= clock() || state.source !== source)) {
        revoke(state);
        state = undefined;
      }
      if (!state) {
        state = { key: stateKey, boardId, bindingGeneration, until: clock() + lifetime, files: new Map(), source, isDynamicAsset: true };
        messages.set(stateKey, state);
      }
      const deadline = signal ? AbortSignal.any([signal, AbortSignal.timeout(7000)]) : AbortSignal.timeout(7000);
      const request = { session: boardKey, roots: allowedRoots, mime: matched.ext };
      const preview = await inspectInlineMediaEntry(matched, request, identity, deadline, signal);
      if (!preview) return null;
      if (messages.get(stateKey) !== state || state.until <= clock()) return null;
      const slot = `inline:${lowerTarget}`;
      let grant = state.files.get(slot);
      if (!grant || grant.identity !== identity || !grants.has(grant.id)) {
        if (grant) dropGrant(grant);
        grant = {
          id: randomBytes(16).toString("base64url"),
          key: boardKey,
          boardId,
          bindingGeneration,
          subPath,
          documentFile: normalizedDoc,
          source,
          request,
          identity,
          preview,
          tags: new Map(),
          until: state.until,
          revision: revision(["board-inline", boardId, bindingGeneration, subPath, slot, identity]),
        };
        retainInlineGrant(state, grant, matched.digest, matched.bytes);
        state.files.set(slot, grant);
        grants.set(grant.id, grant);
      } else {
        inlineStates.delete(state);
        inlineStates.add(state);
      }
      evictInlineStatesIfNeeded(state);
      const { transcode: _transcode, ...publicPreview } = grant.preview ?? {};
      return {
        target: matched.target,
        kind: publicPreview.kind || matched.kind || "image",
        label: matched.label,
        ...publicPreview,
        mediaId: grant.id,
        revision: grant.revision,
        expiresAt: new Date(grant.until).toISOString(),
      };
    }

    const cleanTarget = normalizeHtmlDocumentMediaTarget(trimmedTarget);
    if (!cleanTarget) return null;
    const resolved = resolveLocalImageFile(cleanTarget, documentFile, { allowVideo: true });
    if (!resolved || !isAllowedFile(allowedRoots, resolved.file)) return null;

    const slot = resolved.file.replaceAll("/", "\\").toLowerCase();
    const stateKey = JSON.stringify(["board-asset", boardId, bindingGeneration, subPath, normalizedDoc, slot]);
    const source = hash(JSON.stringify([bindingGeneration, allowedRoots, resolved.file]));
    let state = messages.get(stateKey);
    if (state && (state.until <= clock() || state.source !== source)) {
      revoke(state);
      state = undefined;
    }
    if (!state) {
      state = { key: stateKey, boardId, bindingGeneration, until: clock() + lifetime, files: new Map(), source, isDynamicAsset: true };
      messages.set(stateKey, state);
    }
    const deadline = signal ? AbortSignal.any([signal, AbortSignal.timeout(7000)]) : AbortSignal.timeout(7000);
    const request = { session: boardKey, roots: allowedRoots, file: resolved.file, document_media: true };
    let metadata;
    try {
      metadata = storage.inspect
        ? await storage.inspect(request, deadline)
        : { identity: await storage.probe(request, deadline) };
    } catch {
      signal?.throwIfAborted();
      if (!state.files.size && messages.get(stateKey) === state) revoke(state);
      return null;
    }
    if (messages.get(stateKey) !== state || state.until <= clock()) return null;
    const { identity, ...preview } = metadata;
    let grant = state.files.get(slot);
    if (!grant || grant.identity !== identity || !grants.has(grant.id)) {
      if (grant) dropGrant(grant);
      grant = {
        id: randomBytes(16).toString("base64url"),
        key: boardKey,
        boardId,
        bindingGeneration,
        subPath,
        documentFile: normalizedDoc,
        source,
        request,
        identity,
        preview,
        tags: new Map(),
        until: state.until,
        revision: revision(["board", boardId, bindingGeneration, subPath, slot, identity]),
      };
      state.files.set(slot, grant);
      grants.set(grant.id, grant);
    }
    const { transcode: _transcode, ...publicPreview } = preview;
    return {
      target: cleanTarget,
      kind: publicPreview.kind || (/\.mp3$/i.test(resolved.file) ? "audio" : /\.mp4$/i.test(resolved.file) ? "video" : "image"),
      label: resolved.fileName,
      ...publicPreview,
      mediaId: grant.id,
      revision: grant.revision,
      expiresAt: new Date(grant.until).toISOString(),
    };
  }

  function revokeBoard(boardId) {
    if (!boardId) return;
    for (const state of [...messages.values()]) {
      if (state.boardId === boardId) revoke(state);
    }
    for (const grant of [...grants.values()]) {
      if (grant.boardId === boardId) dropGrant(grant);
    }
  }

  function matches(grant, message, provisional) {
    if (provisional) throw new Error("Source repair pending");
    return message?.id === grant.messageId && formal(message, grant.key) && sourceVersion(message) === grant.source;
  }
  function inScope(grant, view) {
    if (!view?.session || !Array.isArray(view.session.capabilities)) throw new Error("Incomplete session read");
    const currentRoots = grant.includeDocRoots && documentMediaRootsFor
      ? documentMediaRootsFor(grant.key, view.mediaWorkspace)
      : rootsFor(grant.key, view.mediaWorkspace);
    return readable(grant.key, view.session) &&
      JSON.stringify(currentRoots) === JSON.stringify(grant.request.roots);
  }
  async function confirm(grant, reader, signal, preflight) {
    signal?.throwIfAborted();
    if (grant.activityId) {
      const view = await reader.activitySource(grant.activityId, signal);
      if (!inScope(grant, view) || view.detail?.id !== grant.activityId || (grant.request.mime && !toolResultAllowed(grant.key))) return false;
      const slot = view.detail[toolMediaSlots]?.find(item => item.slot === grant.slot && slotVersion(item) === grant.source);
      return slot?.bytes ?? Boolean(slot);
    }
    if (grant.documentFile) {
      let ok;
      if (reader.mediaSource && grant.messageId) {
        const view = await reader.mediaSource(grant.messageId, signal);
        ok = inScope(grant, view) && view.message?.id === grant.messageId;
      } else {
        const page = await reader.page(null, 1, { includeProject: false, signal });
        ok = inScope(grant, page);
      }
      if (!ok) return false;
      return grant.inlineBytes ?? true;
    }
    if (reader.mediaSource) {
      const view = await reader.mediaSource(grant.messageId, signal);
      if (grant.nativeImageSlot !== undefined) {
        if (!inScope(grant, view) || view.provisional ||
            view.message?.role !== grant.role || view.message.id !== grant.messageId) return false;
        if (grant.role === "assistant" && !formal(view.message, grant.key)) return false;
        const slots = view.message[grant.role === "assistant" ? nativeGeneratedImageSlots : nativeUserImageSlots];
        if (grant.request.file) {
          return Boolean(slots?.find(slot =>
            slot.slot === grant.nativeImageSlot && slot.file === grant.request.file));
        }
        if (!toolResultAllowed(grant.key)) return false;
        return slots?.find(slot => slot.slot === grant.nativeImageSlot &&
          slot.mime === grant.request.mime && slot.identity === grant.identity)?.bytes ?? false;
      }
      return inScope(grant, view) && matches(grant, view.message, view.provisional);
    }
    // Page-only readers have no revision proof. Check the current session before
    // file I/O and search newest-first before releasing bytes or a validator.
    let before = null;
    const seen = new Set();
    do {
      if (seen.has(before)) throw new Error("Incomplete history traversal");
      seen.add(before);
      signal?.throwIfAborted();
      const page = await reader.page(before, 50, { includeProject: false, signal });
      if (!inScope(grant, page)) return false;
      const msg = page.messages.findLast(m => m.id === grant.messageId);
      if (msg) return matches(grant, msg, page.provisionalMessageIds?.includes(msg.id));
      before = page.nextBefore;
      if (preflight && before) return true;
    } while (before);
    return false;
  }

  async function read({ key, id, variant }, signal, validator, {range, ifRange} = {}) {
    const grant = grants.get(id);
    if (!grant || grant.key !== key || !(grant.preview?.variants ?? ["thumb", "full"]).includes(variant)) throw missing();
    let reader;
    async function requireSource(preflight = false) {
      if (grants.get(id) !== grant) throw missing();
      if (grant.boardId) {
        let valid = false;
        try {
          valid = Boolean(confirmBoard && await confirmBoard(grant));
        } catch (error) {
          signal?.throwIfAborted();
          dropGrant(grant);
          throw missing();
        }
        signal?.throwIfAborted();
        if (valid && grants.get(id) === grant) return grant.inlineBytes ?? true;
        dropGrant(grant);
        throw missing();
      }
      let valid;
      try {
        reader ??= peer(key);
        valid = await confirm(grant, reader, signal, preflight);
      } catch (error) {
        signal?.throwIfAborted();
        if (error.status === 401 || error.status === 403 || error.code === "SESSION_NOT_FOUND") {
          dropGrant(grant);
          throw missing();
        }
        if (error.status === 404) throw missing();
        throw new HttpError(503, "MEDIA_SOURCE_UNAVAILABLE", "暂时读不到原消息，请重试");
      }
      signal?.throwIfAborted();
      if (valid && grants.get(id) === grant) return valid;
      dropGrant(grant);
      throw missing();
    }
    const evidence = await requireSource(true);
    const request = Buffer.isBuffer(evidence) ? { ...grant.request, bytes:evidence } : grant.request;
    if (grant.until <= clock()) throw gone();
    if (variant === "clip" || variant === "audio") {
      let etag = '"' + revision([variant, grant.identity]) + '"';
      let total = Buffer.isBuffer(evidence) ? evidence.length : grant.preview.sizeBytes;
      let prepared;
      let span;
      let stream;
      try {
        if (Buffer.isBuffer(evidence)) {
          span = clipRange(!ifRange || ifRange === etag ? range : undefined, total);
          if (span && validator !== etag) {
            stream = chunkedBufferStream(evidence.subarray(span.start, span.end + 1));
          }
        } else {
          if (variant === "clip" && grant.preview.transcode && storage.prepareClip) {
            prepared = await storage.prepareClip({ ...request, identity: grant.identity, durationMs: grant.preview.durationMs }, signal);
            etag = '"' + revision(["clip", prepared.profile, grant.identity]) + '"';
            total = prepared.size;
          }
          span = clipRange(!ifRange || ifRange === etag ? range : undefined, total);
          if (span && validator !== etag) {
            const openDirect = variant === "audio" ? (storage.openAudio ?? storage.openClip) : storage.openClip;
            stream = prepared
              ? storage.openPreparedClip(prepared.file, span.start, span.end)
              : await openDirect({ ...request, identity:grant.identity, start:span.start, end:span.end }, signal);
          } else if (!prepared) {
            await storage.probe({ ...request, identity:grant.identity }, signal);
          }
        }
      } catch (error) {
        if (signal?.aborted || error.status === 429) throw error;
        dropGrant(grant);
        throw gone();
      }
      try {
        await requireSource();
        if (grant.until <= clock()) throw gone();
        return { stream, etag, total, span, seconds:Math.floor((grant.until - clock()) / 1000) };
      } catch (error) { stream?.destroy(); throw error; }
    }
    let bytes;
    let etag = grant.tags.get(variant);
    try {
      if (etag && etag === validator) {
        if (!Buffer.isBuffer(evidence)) await storage.probe({ ...request, identity: grant.identity }, signal);
      } else {
        bytes = await storage.render({ ...request, identity: grant.identity, variant }, signal);
        etag = '"' + createHash("sha256").update("webp-v1/" + variant + "\0").update(bytes).digest("hex") + '"';
        grant.tags.set(variant, etag);
      }
    } catch (error) {
      if (error.status === 429 || signal?.aborted) throw error;
      dropGrant(grant);
      throw gone();
    }
    await requireSource();
    if (grants.get(id) !== grant || hidden?.has(key)) throw missing();
    if (grant.until <= clock()) throw gone();
    return { bytes, etag,
      seconds: Math.floor((grant.until - clock()) / 1000) };
  }
  return { project, projectActivity, projectDocumentMedia, resolveDocumentMedia, projectBoardMedia, resolveBoardMedia, revokeBoard, hasActiveGrants, userAttachment, read, close() {
    clearInterval(timer); messages.clear(); grants.clear(); userAttachments.clear();
    inlineMetadataCache.clear(); inlineBytesByDigest.clear(); inlineStates.clear(); activeInlineBytes = 0;
  } };
}
