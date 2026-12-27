import { accessSync, constants as fsConstants, lstatSync } from "node:fs";
import { posix, win32 } from "node:path";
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
  normalizeMarkdownFileTarget,
  safeDocumentLabel,
} from "../shared/markdown-file-refs.mjs";
import {
  externalizeHtmlInlineImages,
  extractHtmlTextAssetRefs,
  normalizeHtmlRelativePageTarget,
} from "../shared/markdown-embedded-media.mjs";
import { documentRoots, resolveAllowedDocumentPath, tempReportRoot } from "../contracts/document-roots.mjs";
import { documentStorage } from "../storage/safe-document.mjs";

const MAX_DOCUMENT_BYTES = 131072;
export const MAX_HTML_DOCUMENT_BYTES = 4 * 1024 * 1024;
const MAX_HTML_RAW_READ_BYTES = 32 * 1024 * 1024;
const MAX_HTML_TEXT_ASSET_BYTES = 65536;
const MAX_HTML_TEXT_ASSETS_TOTAL_BYTES = 262144;
const MAX_INLINE_MEDIA_CACHE_BYTES = 32 * 1024 * 1024;
const MAX_INLINE_MEDIA_CACHE_DOCS = 8;
const READ_HEADROOM_BYTES = 8192;
const MAX_FALLBACK_PAGES = 10;
const MAX_CACHE_BYTES = 16 * 1024 * 1024;
const MAX_HANDLE_HINTS = 512;
const MAX_PARSED_REFS_CACHE = 512;
const MAX_EXISTS_CACHE = 512;
const DEFAULT_EXISTS_TTL_MS = 3000;
const MAX_ROUTE_VALIDATORS_PER_DOC = 16;

const notFound = () => new HttpError(404, "DOCUMENT_NOT_FOUND", "该消息中未找到对应的文档引用");
const fileMissing = () => new HttpError(404, "DOCUMENT_FILE_MISSING", "文件不存在（可能尚未生成、已删除或只是示例路径）");
const outsideRoot = () => new HttpError(403, "DOCUMENT_OUTSIDE_ROOT", "该文件不在网关允许预览的文档目录范围内");
const forbidden = () => new HttpError(403, "DOCUMENT_FORBIDDEN", "当前会话未开放该文档预览");
const unsupportedType = () => new HttpError(403, "DOCUMENT_UNSUPPORTED_TYPE", "仅支持预览 Markdown（.md / .markdown）与 HTML（.html / .htm）文档");

function defaultRegularFileExists(file) {
  if (typeof file !== "string" || !file || file.includes("\0")) return false;
  try {
    const st = lstatSync(file);
    if (st.isSymbolicLink() || !st.isFile()) return false;
    accessSync(file, fsConstants.R_OK);
    return true;
  } catch {
    return false;
  }
}

export function documentPreview({
  config,
  coordination,
  hidden,
  storage = documentStorage(),
  maxCacheBytes = MAX_CACHE_BYTES,
  existsTtlMs = DEFAULT_EXISTS_TTL_MS,
  maxExistsCache = MAX_EXISTS_CACHE,
  clock = Date.now,
}) {
  const coalesceRead = createInFlightCoalescer();
  const redactedCache = new Map();
  let cachedBytes = 0;
  const inlineMediaCache = new Map();
  let inlineMediaCachedBytes = 0;
  const latestHandleByFile = new Map();
  const parsedRefsCache = new Map();
  const existsCache = new Map();
  const probeExists = typeof storage?.exists === "function"
    ? (file) => Boolean(storage.exists(file))
    : defaultRegularFileExists;

  function fileExists(file) {
    const cacheKey = process.platform === "win32" ? file.toLowerCase() : file;
    const nowMs = clock();
    const hit = existsCache.get(cacheKey);
    if (hit !== undefined && nowMs < hit.expiresAt) {
      existsCache.delete(cacheKey);
      existsCache.set(cacheKey, hit);
      return hit.exists;
    }
    if (hit !== undefined) existsCache.delete(cacheKey);
    let exists = false;
    try {
      exists = Boolean(probeExists(file));
    } catch {
      exists = false;
    }
    if (existsTtlMs > 0 && maxExistsCache > 0) {
      existsCache.set(cacheKey, { exists, expiresAt: nowMs + existsTtlMs });
      if (existsCache.size > maxExistsCache) {
        existsCache.delete(existsCache.keys().next().value);
      }
    }
    return exists;
  }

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

  function getCachedInlineImages(identity) {
    if (!identity) return undefined;
    const hit = inlineMediaCache.get(identity);
    if (!hit) return undefined;
    inlineMediaCache.delete(identity);
    inlineMediaCache.set(identity, hit);
    return hit.inlineImages;
  }

  function putCachedInlineImages(identity, inlineImages) {
    if (!identity || !inlineImages?.length) return;
    const totalBytes = inlineImages.reduce((sum, item) => sum + (item.bytes?.length ?? 0), 0);
    if (totalBytes > MAX_INLINE_MEDIA_CACHE_BYTES) return;
    const existing = inlineMediaCache.get(identity);
    if (existing) {
      inlineMediaCachedBytes -= existing.totalBytes;
      inlineMediaCache.delete(identity);
    }
    inlineMediaCache.set(identity, { inlineImages, totalBytes });
    inlineMediaCachedBytes += totalBytes;
    while (
      (inlineMediaCachedBytes > MAX_INLINE_MEDIA_CACHE_BYTES || inlineMediaCache.size > MAX_INLINE_MEDIA_CACHE_DOCS) &&
      inlineMediaCache.size > 0
    ) {
      const oldestKey = inlineMediaCache.keys().next().value;
      const oldest = inlineMediaCache.get(oldestKey);
      inlineMediaCachedBytes -= oldest.totalBytes;
      inlineMediaCache.delete(oldestKey);
    }
  }

  /**
   * Lightweight projection of markdown file references for GET /messages and SSE.
   * Verifies target file existence through a bounded short-TTL LRU cache so non-existent
   * or placeholder paths are never projected as clickable `documentRefs` or rewritten to
   * `pocket-doc://ref/<n>`, while exposing zero host paths and preserving the raw text's
   * `refIndex` and `rev` for `view=document`.
   */
  function projectMessage(key, session, rawMessage, workspace, { provisional = false, delivery = false } = {}) {
    if (
      provisional ||
      delivery ||
      !isReadableSession(key, session) ||
      rawMessage?.role !== "assistant" ||
      rawMessage.status !== "final" ||
      rawMessage.kind ||
      typeof rawMessage.text !== "string"
    ) {
      return { refs: [], resolveLink: undefined };
    }
    const roots = documentRoots(config, key, workspace);
    if (!roots.length) return { refs: [], resolveLink: undefined };
    const tempDir = tempReportRoot(config);
    const { rev, refs: parsed, projections } = getCachedRefs(rawMessage.id, rawMessage.text);
    if (!parsed.length) return { refs: [], resolveLink: undefined };
    const rootsKey = `${typeof workspace === "string" ? workspace.toLowerCase() : ""}\0${roots.join("\0").toLowerCase()}\0${(tempDir ?? "").toLowerCase()}`;
    let candidates = projections?.get(rootsKey);
    if (candidates === undefined) {
      candidates = [];
      for (const ref of parsed) {
        const resolved = resolveAllowedDocumentPath(ref.rawPath, { workspace, roots, tempReportDir: tempDir });
        if (resolved.error) continue;
        candidates.push({ ref, file: resolved.file, docKind: resolved.docKind });
      }
      if (projections) {
        projections.set(rootsKey, candidates);
        if (projections.size > 4) projections.delete(projections.keys().next().value);
      }
    }
    if (!candidates.length) return { refs: [], resolveLink: undefined };
    const refs = [];
    const allowedByKey = new Map();
    for (const { ref, file, docKind } of candidates) {
      if (!fileExists(file)) continue;
      refs.push({
        refIndex: ref.refIndex,
        label: ref.label,
        ext: ref.ext,
        docKind: docKind ?? ref.docKind ?? "markdown",
        rev,
      });
      if (ref.dedupeKey) {
        allowedByKey.set(ref.dedupeKey, { refIndex: ref.refIndex, label: ref.label });
      }
    }
    const resolveLink = allowedByKey.size
      ? (rawDest, caption) => {
          if (typeof rawDest !== "string") return undefined;
          const normalized =
            normalizeMarkdownFileTarget(rawDest) ??
            (rawDest.includes("\\") ? normalizeMarkdownFileTarget(rawDest.replace(/\\([()])/g, "$1")) : undefined);
          if (!normalized) return undefined;
          const hit = allowedByKey.get(normalized.dedupeKey);
          if (!hit) return undefined;
          const cleanCaption = typeof caption === "string" ? caption.replace(/^`(.+)`$/, "$1") : undefined;
          return {
            refIndex: hit.refIndex,
            label: safeDocumentLabel(cleanCaption, hit.label),
          };
        }
      : undefined;
    return { refs, resolveLink };
  }

  function projectRefs(key, session, rawMessage, workspace, opts) {
    return projectMessage(key, session, rawMessage, workspace, opts).refs;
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

  async function readOrVerifyFile(file, roots, maxDocBytes, signal, { topLevelOnly = false, isHtml = false } = {}) {
    const readMaxBytes = (isHtml ? MAX_HTML_RAW_READ_BYTES : maxDocBytes) + READ_HEADROOM_BYTES;
    const canonicalFile = process.platform === "win32" ? file.toLowerCase() : file;
    const fileKey = `${canonicalFile}\0${maxDocBytes}\0${topLevelOnly ? "1" : "0"}\0${isHtml ? "h" : "m"}`;
    const flightKey = JSON.stringify([canonicalFile, maxDocBytes, topLevelOnly, isHtml, roots]);
    return coalesceRead(flightKey, signal, async (sharedSignal) => {
      const knownHandle = latestHandleByFile.get(fileKey);
      const cachedKey = knownHandle ? `${knownHandle}\0${maxDocBytes}` : undefined;
      let cached = cachedKey ? redactedCache.get(cachedKey) : undefined;
      let cachedInline = cached?.hasInlineImages ? getCachedInlineImages(cached.identity) : [];
      if (cached?.hasInlineImages && !cachedInline) {
        // Inline image buffers were evicted from the bounded cache; force a fresh read.
        cached = undefined;
      }
      if (cached) {
        touchRedactedCache(cachedKey, cached);
      }

      const readResult = await storage.read(
        {
          file,
          roots,
          maxBytes: readMaxBytes,
          topLevelOnly,
          ...(cached?.handleIdentity ? { ifHandleIdentity: cached.handleIdentity } : {}),
        },
        sharedSignal
      );

      if (readResult.notModified === true && cached && readResult.handleIdentity === cached.handleIdentity) {
        touchRedactedCache(cachedKey, cached);
        return { entry: cached, inlineImages: cachedInline ?? [] };
      }

      const rawUtf8 = readResult.bytes.toString("utf8").replace(/^\uFEFF/, "");
      const { html: preparedUtf8, inlineImages } = isHtml
        ? externalizeHtmlInlineImages(rawUtf8)
        : { html: rawUtf8, inlineImages: [] };
      const redacted = redactTextForPreview(preparedUtf8, {
        maxBytes: maxDocBytes,
        maxInputBytes: maxDocBytes + READ_HEADROOM_BYTES,
        stripAbsolutePathHeaders: false,
        htmlCodeSafe: isHtml,
      });
      const truncated = readResult.hasMore || redacted.truncated;
      const entry = {
        maxBytes: maxDocBytes,
        handleIdentity: typeof readResult.handleIdentity === "string" ? readResult.handleIdentity : null,
        identity: readResult.identity,
        content: redacted.text,
        truncated,
        byteLength: redacted.byteLength,
        mtimeMs: readResult.mtimeMs,
        hasInlineImages: inlineImages.length > 0,
        estBytes: redacted.byteLength + 512,
        routes: new Map(),
      };
      putRedactedCache(fileKey, entry.handleIdentity, entry);
      if (inlineImages.length) {
        putCachedInlineImages(entry.identity, inlineImages);
      }
      return { entry, inlineImages };
    });
  }

  function buildPayload(key, messageId, refIndex, resolved, entry, embeddedAssets = []) {
    return {
      ok: true,
      sessionId: key,
      messageId,
      refIndex,
      title: resolved.title,
      displayPath: resolved.displayPath,
      ext: resolved.ext,
      docKind: resolved.docKind ?? "markdown",
      sourceKind: "current_file",
      content: entry.content,
      truncated: entry.truncated,
      byteLength: entry.byteLength,
      mtimeMs: entry.mtimeMs,
      ...(embeddedAssets.length ? { embeddedAssets } : {}),
    };
  }

  async function readHtmlEmbeddedAssets(documentFile, content, roots, signal, { topLevelOnly = false } = {}) {
    if (topLevelOnly || typeof content !== "string" || !content) return [];
    const refs = extractHtmlTextAssetRefs(content, documentFile);
    if (!refs.length) return [];
    const assets = [];
    let totalBytes = 0;
    for (const ref of refs) {
      signal?.throwIfAborted();
      if (totalBytes >= MAX_HTML_TEXT_ASSETS_TOTAL_BYTES) break;
      try {
        const remaining = MAX_HTML_TEXT_ASSETS_TOTAL_BYTES - totalBytes;
        const limit = Math.min(MAX_HTML_TEXT_ASSET_BYTES, remaining);
        const readResult = await storage.read(
          { file: ref.file, roots, maxBytes: limit + 1, topLevelOnly: false, allowHtmlAsset: true },
          signal
        );
        if (readResult.hasMore || readResult.bytes.length > limit) continue;
        const rawUtf8 = readResult.bytes.toString("utf8").replace(/^\uFEFF/, "");
        const redacted = redactTextForPreview(rawUtf8, {
          maxBytes: limit,
          maxInputBytes: limit,
          stripAbsolutePathHeaders: false,
          preserveCodeSyntax: true,
        });
        if (redacted.truncated || totalBytes + redacted.byteLength > MAX_HTML_TEXT_ASSETS_TOTAL_BYTES) continue;
        totalBytes += redacted.byteLength;
        assets.push({ target: ref.target, mime: ref.mime, content: redacted.text });
      } catch (err) {
        if (err?.name === "AbortError") throw err;
      }
    }
    return assets;
  }

  function getRouteValidator(entry, key, messageId, refIndex, currentRev, resolved, embeddedAssets = []) {
    const assetsDigest = embeddedAssets.length
      ? sha(JSON.stringify(embeddedAssets.map((a) => [a.target, a.mime, a.content]))).slice(0, 16)
      : "";
    const routeKey = JSON.stringify([key, messageId, refIndex, currentRev, resolved.displayPath, assetsDigest]);
    const existing = entry.routes.get(routeKey);
    if (existing) return existing;

    const validator =
      '"' +
      sha(
        JSON.stringify([
          resolved.docKind === "html" ? "doc-preview-html-v4" : "doc-preview-v1",
          key,
          messageId,
          refIndex,
          currentRev,
          entry.identity,
          resolved.displayPath,
          entry.content,
          entry.truncated,
          assetsDigest,
        ])
      ).slice(0, 32) +
      '"';
    const gzipValidator = etagForValidator(validator, true);
    const payload = buildPayload(key, messageId, refIndex, resolved, entry, embeddedAssets);
    const varies = Buffer.byteLength(JSON.stringify(payload), "utf8") >= 1024;
    const meta = { validator, gzipValidator, varies };
    entry.routes.set(routeKey, meta);
    if (entry.routes.size > MAX_ROUTE_VALIDATORS_PER_DOC) {
      entry.routes.delete(entry.routes.keys().next().value);
    }
    return { ...meta, payload };
  }

  async function authorizeDocumentRef(key, { messageId, refIndex, rev, subPath }, signal) {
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
    const { session, workspace, message } = await locateRawMessage(key, messageId, signal);

    // 2. Verify optional message revision/hash invalidation.
    const currentRev = messageContentRevision(message.text);
    if (message.role !== "assistant" || (message.status ?? "final") !== "final" || message.kind) throw notFound();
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
    const tempDir = tempReportRoot(config);
    let resolved = resolveAllowedDocumentPath(ref.rawPath, { workspace, roots, tempReportDir: tempDir });
    if (resolved.error === "UNSUPPORTED_TYPE") throw unsupportedType();
    if (resolved.error) throw resolved.reason === "OUTSIDE_ROOT" ? outsideRoot() : forbidden();

    if (subPath !== undefined && subPath !== "") {
      if (resolved.docKind !== "html" || resolved.isTempReport === true) throw forbidden();
      const cleanSub = normalizeHtmlRelativePageTarget(subPath);
      if (!cleanSub) throw new HttpError(400, "INVALID_DOCUMENT_SUBPATH", "子页面路径无效");
      const isWinFile = /^[a-z]:[\\/]/i.test(resolved.file);
      const baseDir = isWinFile ? win32.dirname(resolved.file) : posix.dirname(resolved.file);
      const siblingCandidate = isWinFile ? win32.resolve(baseDir, cleanSub) : posix.resolve(baseDir, cleanSub);
      const subResolved = resolveAllowedDocumentPath(siblingCandidate, {
        workspace,
        roots,
        tempReportDir: undefined,
      });
      if (subResolved.error === "UNSUPPORTED_TYPE") throw unsupportedType();
      if (subResolved.error || subResolved.docKind !== "html") {
        throw subResolved.reason === "OUTSIDE_ROOT" ? outsideRoot() : forbidden();
      }
      resolved = subResolved;
    }

    return { session, workspace, currentRev, roots, resolved };
  }

  async function resolveDocumentTarget(key, { messageId, refIndex, rev, subPath }, signal) {
    const { session, workspace, currentRev, resolved } = await authorizeDocumentRef(
      key,
      { messageId, refIndex, rev, subPath },
      signal
    );
    return {
      session,
      workspace,
      sourceRevision: currentRev,
      reviewFile: resolved.file,
      docKind: resolved.docKind ?? "markdown",
      isTempReport: resolved.isTempReport === true,
    };
  }

  async function readDocument(
    key,
    { messageId, refIndex, rev, subPath, ifNoneMatch, acceptEncoding },
    signal
  ) {
    const { session, workspace, currentRev, roots, resolved } = await authorizeDocumentRef(
      key,
      { messageId, refIndex, rev, subPath },
      signal
    );

    // 5. Verify current regular-file handle identity (and read bounded bytes only on miss/change).
    const isHtml = resolved.docKind === "html";
    const maxDocBytes = isHtml ? MAX_HTML_DOCUMENT_BYTES : MAX_DOCUMENT_BYTES;
    const effectiveRoots = resolved.isTempReport ? [resolved.root] : roots;
    let entry;
    let inlineImages = [];
    try {
      const verified = await readOrVerifyFile(resolved.file, effectiveRoots, maxDocBytes, signal, {
        topLevelOnly: resolved.isTempReport === true,
        isHtml,
      });
      entry = verified.entry;
      inlineImages = verified.inlineImages ?? [];
    } catch (error) {
      if (error?.code === "ENOENT" || error?.code === "ENOTDIR") throw fileMissing();
      throw error;
    }

    const embeddedAssets = isHtml
      ? await readHtmlEmbeddedAssets(resolved.file, entry.content, effectiveRoots, signal, {
          topLevelOnly: resolved.isTempReport === true,
        })
      : [];

    // 6. Compute/retrieve strong validators for both identity and gzip encodings.
    const routeMeta = getRouteValidator(entry, key, messageId, refIndex, currentRev, resolved, embeddedAssets);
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

    const payload = routeMeta.payload ?? buildPayload(key, messageId, refIndex, resolved, entry, embeddedAssets);
    return {
      notModified: false,
      reviewFile: resolved.file,
      session,
      workspace,
      sourceRevision: currentRev,
      isTempReport: resolved.isTempReport === true,
      payload,
      ...(inlineImages.length ? { inlineImages } : {}),
      validator: routeMeta.validator,
      etag,
      varies: routeMeta.varies,
    };
  }

  async function readHtmlFileForBoard(
    { filePath, workspace, allowedRoots, subPath },
    signal
  ) {
    if (!Array.isArray(allowedRoots) || !allowedRoots.length) throw forbidden();
    let resolved = resolveAllowedDocumentPath(filePath, {
      workspace,
      roots: allowedRoots,
      tempReportDir: undefined,
    });
    if (resolved.error === "UNSUPPORTED_TYPE") throw unsupportedType();
    if (resolved.error || resolved.docKind !== "html") {
      throw resolved.reason === "OUTSIDE_ROOT" ? outsideRoot() : forbidden();
    }
    let normalizedSubPath = "";
    if (subPath !== undefined && subPath !== "") {
      const cleanSub = normalizeHtmlRelativePageTarget(subPath);
      if (!cleanSub) throw new HttpError(400, "INVALID_DOCUMENT_SUBPATH", "子页面路径无效");
      const isWinFile = /^[a-z]:[\\/]/i.test(resolved.file);
      const baseDir = isWinFile ? win32.dirname(resolved.file) : posix.dirname(resolved.file);
      const siblingCandidate = isWinFile ? win32.resolve(baseDir, cleanSub) : posix.resolve(baseDir, cleanSub);
      const subResolved = resolveAllowedDocumentPath(siblingCandidate, {
        workspace,
        roots: allowedRoots,
        tempReportDir: undefined,
      });
      if (subResolved.error === "UNSUPPORTED_TYPE") throw unsupportedType();
      if (subResolved.error || subResolved.docKind !== "html") {
        throw subResolved.reason === "OUTSIDE_ROOT" ? outsideRoot() : forbidden();
      }
      resolved = subResolved;
      normalizedSubPath = cleanSub;
    }

    let entry;
    let inlineImages = [];
    try {
      const verified = await readOrVerifyFile(resolved.file, allowedRoots, MAX_HTML_DOCUMENT_BYTES, signal, {
        topLevelOnly: false,
        isHtml: true,
      });
      entry = verified.entry;
      inlineImages = verified.inlineImages ?? [];
    } catch (error) {
      if (error?.code === "ENOENT" || error?.code === "ENOTDIR") throw fileMissing();
      throw error;
    }

    const embeddedAssets = await readHtmlEmbeddedAssets(resolved.file, entry.content, allowedRoots, signal, {
      topLevelOnly: false,
    });
    return {
      reviewFile: resolved.file,
      resolved,
      normalizedSubPath,
      entry,
      inlineImages,
      embeddedAssets,
    };
  }

  function close() {
    storage.close?.();
  }

  return { projectMessage, projectRefs, resolveDocumentTarget, readDocument, readHtmlFileForBoard, close };
}
