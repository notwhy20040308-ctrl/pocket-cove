import {
  HttpError,
  createInFlightCoalescer,
  etagForValidator,
  gzipAccepted,
  matchesEtag,
  sha,
} from "../shared/common.mjs";
import { redactTextForPreview } from "../shared/document-redaction.mjs";
import {
  extractMarkdownFileRefs,
  mayContainMarkdownFileRefs,
  messageContentRevision,
} from "../shared/markdown-file-refs.mjs";
import { documentRoots, resolveAllowedDocumentPath } from "../contracts/document-roots.mjs";
import { documentStorage } from "../storage/safe-document.mjs";

const MAX_DOCUMENT_BYTES = 131072;
const READ_HEADROOM_BYTES = 8192;
const MAX_READ_BYTES = MAX_DOCUMENT_BYTES + READ_HEADROOM_BYTES;
const MAX_FALLBACK_PAGES = 10;
const MAX_CACHE_BYTES = 4 * 1024 * 1024;
const MAX_HANDLE_HINTS = 512;
const MAX_PARSED_REFS_CACHE = 512;
const MAX_ROUTE_VALIDATORS_PER_DOC = 16;

const notFound = () => new HttpError(404, "DOCUMENT_NOT_FOUND", "当前记录没有对应的文档引用");
const forbidden = () => new HttpError(403, "DOCUMENT_FORBIDDEN", "当前会话未开放该文档预览");
const unsupportedType = () => new HttpError(403, "DOCUMENT_UNSUPPORTED_TYPE", "仅支持预览 Markdown 文档");

export function documentPreview({
  config,
  coordination,
  hidden,
  storage = documentStorage(),
  maxCacheBytes = MAX_CACHE_BYTES,
}) {
  const coalesceRead = createInFlightCoalescer();
  const redactedCache = new Map();
  let cachedBytes = 0;
  const latestHandleByFile = new Map();
  const parsedRefsCache = new Map();

  const isReadableSession = (key, session) =>
    session?.id === key &&
    !session.archived &&
    !hidden?.has(key) &&
    session.capabilities?.includes("read");

  function getCachedRefs(messageId, text, knownRev) {
    if (!mayContainMarkdownFileRefs(text)) return { rev: knownRev, refs: [], projections: null };
    const rev = knownRev ?? messageContentRevision(text);
    const cacheKey = `${messageId ?? ""}\0${rev}`;
    const hit = parsedRefsCache.get(cacheKey);
    if (hit !== undefined) {
      parsedRefsCache.delete(cacheKey);
      parsedRefsCache.set(cacheKey, hit);
      return { rev, refs: hit.refs, projections: hit.projections };
    }
    const refs = extractMarkdownFileRefs(text);
    const entry = { refs, projections: new Map() };
    parsedRefsCache.set(cacheKey, entry);
    if (parsedRefsCache.size > MAX_PARSED_REFS_CACHE) {
      parsedRefsCache.delete(parsedRefsCache.keys().next().value);
    }
    return { rev, refs, projections: entry.projections };
  }

  function touchRedactedCache(key, entry) {
    redactedCache.delete(key);
    redactedCache.set(key, entry);
  }

  function putRedactedCache(fileKey, handleIdentity, entry) {
    if (!handleIdentity || entry.estBytes > maxCacheBytes) return;
    const cacheKey = `${handleIdentity}\0${entry.maxBytes}`;
    const existing = redactedCache.get(cacheKey);
    if (existing) {
      cachedBytes -= existing.estBytes;
      redactedCache.delete(cacheKey);
    }
    redactedCache.set(cacheKey, entry);
    cachedBytes += entry.estBytes;
    while (cachedBytes > maxCacheBytes && redactedCache.size > 0) {
      const oldestKey = redactedCache.keys().next().value;
      const oldest = redactedCache.get(oldestKey);
      cachedBytes -= oldest.estBytes;
      redactedCache.delete(oldestKey);
    }

    latestHandleByFile.delete(fileKey);
    latestHandleByFile.set(fileKey, handleIdentity);
    if (latestHandleByFile.size > MAX_HANDLE_HINTS) {
      latestHandleByFile.delete(latestHandleByFile.keys().next().value);
    }
  }

  /**
   * Lightweight in-memory projection of markdown file references for GET /messages.
   * Performs ZERO filesystem I/O and exposes zero host paths.
   */
  function projectRefs(key, session, rawMessage, workspace, { provisional = false, delivery = false } = {}) {
    if (
      provisional ||
      delivery ||
      !isReadableSession(key, session) ||
      rawMessage?.role !== "assistant" ||
      rawMessage.status !== "final" ||
      rawMessage.kind ||
      typeof rawMessage.text !== "string"
    ) {
      return [];
    }
    const roots = documentRoots(config, key, workspace);
    if (!roots.length) return [];
    const { rev, refs: parsed, projections } = getCachedRefs(rawMessage.id, rawMessage.text);
    if (!parsed.length) return [];
    const rootsKey = `${typeof workspace === "string" ? workspace.toLowerCase() : ""}\0${roots.join("\0").toLowerCase()}`;
    const cachedProjection = projections?.get(rootsKey);
    if (cachedProjection !== undefined) return cachedProjection;
    const out = [];
    for (const ref of parsed) {
      const resolved = resolveAllowedDocumentPath(ref.rawPath, { workspace, roots });
      if (resolved.error) continue;
      out.push({
        refIndex: ref.refIndex,
        label: ref.label,
        ext: ref.ext,
        rev,
      });
    }
    if (projections) {
      projections.set(rootsKey, out);
      if (projections.size > 4) projections.delete(projections.keys().next().value);
    }
    return out;
  }

  async function locateRawMessage(key, messageId, signal) {
    const reader = coordination.peer(key);
    if (reader.mediaSource) {
      const view = await reader.mediaSource(messageId, signal);
      if (!isReadableSession(key, view?.session)) throw notFound();
      if (view.provisional || view.message?.id !== messageId || typeof view.message.text !== "string") {
        throw notFound();
      }
      return { session: view.session, workspace: view.mediaWorkspace, message: view.message };
    }

    let before = null;
    const seen = new Set();
    for (let i = 0; i < MAX_FALLBACK_PAGES; i++) {
      if (seen.has(before)) break;
      seen.add(before);
      signal?.throwIfAborted();
      const page = await reader.page(before, 50, { includeProject: false, signal });
      if (!isReadableSession(key, page?.session)) throw notFound();
      const msg = page.messages?.findLast((item) => item.id === messageId);
      if (msg) {
        if (page.provisionalMessageIds?.includes(msg.id) || typeof msg.text !== "string") throw notFound();
        return { session: page.session, workspace: page.mediaWorkspace, message: msg };
      }
      before = page.nextBefore;
      if (!before) break;
    }
    throw notFound();
  }

  async function readOrVerifyFile(file, roots, maxBytes, signal) {
    const fileKey = `${file.toLowerCase()}\0${maxBytes}`;
    const flightKey = JSON.stringify([file.toLowerCase(), maxBytes, roots]);
    return coalesceRead(flightKey, signal, async (sharedSignal) => {
      const knownHandle = latestHandleByFile.get(fileKey);
      const cachedKey = knownHandle ? `${knownHandle}\0${maxBytes}` : undefined;
      const cached = cachedKey ? redactedCache.get(cachedKey) : undefined;
      if (cached) {
        touchRedactedCache(cachedKey, cached);
      }

      const readResult = await storage.read(
        {
          file,
          roots,
          maxBytes,
          ...(cached?.handleIdentity ? { ifHandleIdentity: cached.handleIdentity } : {}),
        },
        sharedSignal
      );

      if (readResult.notModified === true && cached && readResult.handleIdentity === cached.handleIdentity) {
        touchRedactedCache(cachedKey, cached);
        return cached;
      }

      const rawUtf8 = readResult.bytes.toString("utf8").replace(/^\uFEFF/, "");
      const redacted = redactTextForPreview(rawUtf8, {
        maxBytes: MAX_DOCUMENT_BYTES,
        maxInputBytes: maxBytes,
        stripAbsolutePathHeaders: false,
      });
      const truncated = readResult.hasMore || redacted.truncated;
      const entry = {
        maxBytes,
        handleIdentity: typeof readResult.handleIdentity === "string" ? readResult.handleIdentity : null,
        identity: readResult.identity,
        content: redacted.text,
        truncated,
        byteLength: redacted.byteLength,
        mtimeMs: readResult.mtimeMs,
        estBytes: redacted.byteLength + 512,
        routes: new Map(),
      };
      putRedactedCache(fileKey, entry.handleIdentity, entry);
      return entry;
    });
  }

  function buildPayload(key, messageId, refIndex, resolved, entry) {
    return {
      ok: true,
      sessionId: key,
      messageId,
      refIndex,
      title: resolved.title,
      displayPath: resolved.displayPath,
      sourceKind: "current_file",
      content: entry.content,
      truncated: entry.truncated,
      byteLength: entry.byteLength,
      mtimeMs: entry.mtimeMs,
    };
  }

  function getRouteValidator(entry, key, messageId, refIndex, currentRev, resolved) {
    const routeKey = JSON.stringify([key, messageId, refIndex, currentRev, resolved.displayPath]);
    const existing = entry.routes.get(routeKey);
    if (existing) return existing;

    const validator =
      '"' +
      sha(
        JSON.stringify([
          "doc-preview-v1",
          key,
          messageId,
          refIndex,
          currentRev,
          entry.identity,
          resolved.displayPath,
          entry.content,
          entry.truncated,
        ])
      ).slice(0, 32) +
      '"';
    const gzipValidator = etagForValidator(validator, true);
    const payload = buildPayload(key, messageId, refIndex, resolved, entry);
    const varies = Buffer.byteLength(JSON.stringify(payload), "utf8") >= 1024;
    const meta = { validator, gzipValidator, varies };
    entry.routes.set(routeKey, meta);
    if (entry.routes.size > MAX_ROUTE_VALIDATORS_PER_DOC) {
      entry.routes.delete(entry.routes.keys().next().value);
    }
    return { ...meta, payload };
  }

  async function readDocument(
    key,
    { messageId, refIndex, rev, ifNoneMatch, acceptEncoding },
    signal
  ) {
    if (typeof messageId !== "string" || !/^[\w.:|-]{1,200}$/.test(messageId)) {
      throw new HttpError(400, "INVALID_MESSAGE", "请选择实际消息");
    }
    if (!Number.isSafeInteger(refIndex) || refIndex < 0 || refIndex > 63) {
      throw new HttpError(400, "INVALID_REF_INDEX", "文档索引格式有误");
    }
    if (rev !== undefined && (typeof rev !== "string" || !/^[a-f0-9]{8,64}$/i.test(rev))) {
      throw new HttpError(400, "INVALID_REVISION", "消息版本格式有误");
    }

    // 1. Verify session readability & resolve raw message directly from transcript/rollout.
    const { workspace, message } = await locateRawMessage(key, messageId, signal);

    // 2. Verify optional message revision/hash invalidation.
    const currentRev = messageContentRevision(message.text);
    if (rev !== undefined && rev.toLowerCase() !== currentRev) {
      throw new HttpError(409, "DOCUMENT_REVISION_MISMATCH", "原消息内容已变化，请刷新后再预览");
    }

    // 3. Parse markdown refs (cached by messageId + rev) and select refIndex.
    const { refs } = getCachedRefs(message.id, message.text, currentRev);
    const ref = refs[refIndex];
    if (!ref) throw notFound();

    // 4. Verify documentRoots allowlist (SEPARATE from mediaRoots) & resolve target path.
    const roots = documentRoots(config, key, workspace);
    if (!roots.length) throw forbidden();
    const resolved = resolveAllowedDocumentPath(ref.rawPath, { workspace, roots });
    if (resolved.error === "UNSUPPORTED_TYPE") throw unsupportedType();
    if (resolved.error) throw forbidden();

    // 5. Verify current regular-file handle identity (and read bounded bytes only on miss/change).
    const entry = await readOrVerifyFile(resolved.file, roots, MAX_READ_BYTES, signal);

    // 6. Compute/retrieve strong validators for both identity and gzip encodings.
    const routeMeta = getRouteValidator(entry, key, messageId, refIndex, currentRev, resolved);
    const useGzip = routeMeta.varies && gzipAccepted(acceptEncoding);
    const etag = useGzip ? routeMeta.gzipValidator : routeMeta.validator;

    // 7. Conditional 304 fast-path: skip payload construction/JSON serialization when authorized & unchanged.
    if (ifNoneMatch && matchesEtag(ifNoneMatch, etag)) {
      return {
        notModified: true,
        validator: routeMeta.validator,
        etag,
        varies: routeMeta.varies,
      };
    }

    const payload = routeMeta.payload ?? buildPayload(key, messageId, refIndex, resolved, entry);
    return {
      notModified: false,
      payload,
      validator: routeMeta.validator,
      etag,
      varies: routeMeta.varies,
    };
  }

  function close() {
    storage.close?.();
  }

  return { projectRefs, readDocument, close };
}
