import { basename, posix, win32 } from "node:path";
import {
  boardDocumentRoots,
  isSessionPrivateDocumentPath,
  normalizeDocumentPath,
  resolveAllowedDocumentPath,
  workspaceProject,
} from "../contracts/document-roots.mjs";
import { matchBoardRoute, requestLimit } from "../contracts/mobile-routes.mjs";
import {
  HttpError,
  createInFlightCoalescer,
  etagForValidator,
  gzipAccepted,
  matchesEtag,
  sha,
} from "../shared/common.mjs";
import { openProjectBoards } from "../storage/project-boards.mjs";
import { downloadMedia } from "../http/rich-media.mjs";
import { body } from "../http/request.mjs";
import { json, sendNotModified } from "../http/json-response.mjs";

const FEEDBACK_SESSION_PATTERN = /^[a-z][a-z0-9_-]{0,31}:[A-Za-z0-9_.-]{1,128}$/i;
const CONTROL = /[\x00-\x1f\x7f]/;

function pathKey(value, platform = process.platform) {
  const normalized = normalizeDocumentPath(value, { platform });
  return platform === "win32" ? normalized.toLowerCase() : normalized;
}

function isSameOrInside(base, candidate, platform = process.platform) {
  const mod = platform === "win32" ? win32 : posix;
  const sep = platform === "win32" ? "\\" : "/";
  const rel = mod.relative(pathKey(base, platform), pathKey(candidate, platform));
  return rel === "" || (Boolean(rel) && rel !== ".." && !rel.startsWith(".." + sep) && !mod.isAbsolute(rel));
}

function extractHtmlTitle(content) {
  if (typeof content !== "string" || !content) return "";
  const match = /<title[^>]*>([\s\S]{1,200}?)<\/title>/i.exec(content);
  if (!match) return "";
  return match[1].replace(/\s+/g, " ").replace(CONTROL, "").trim().slice(0, 120);
}

function cleanBoardTitle(value) {
  if (typeof value !== "string") return "";
  return value.replace(/\s+/g, " ").replace(CONTROL, "").trim().slice(0, 120);
}

function inferRegisteredProjectWorkspace(config, filePath, platform = process.platform) {
  if (typeof filePath !== "string" || !filePath.trim()) return "";
  const candidates = Array.isArray(config?.defaultWorkspaces) ? config.defaultWorkspaces : [];
  for (const ws of candidates) {
    if (typeof ws === "string" && ws.trim() && isSameOrInside(ws, filePath, platform)) {
      return normalizeDocumentPath(ws, { platform });
    }
  }
  const mod = platform === "win32" ? win32 : posix;
  let cur = mod.dirname(normalizeDocumentPath(filePath, { platform }));
  for (let i = 0; i < 8 && cur && cur !== mod.dirname(cur); i++) {
    const project = workspaceProject(config, cur, { platform });
    if (project) return project;
    cur = mod.dirname(cur);
  }
  return "";
}

function effectiveBoardRoots(config, board) {
  if (!board?.workspace || !board?.authorizedRoot) return [];
  const allowed = boardDocumentRoots(config, board.workspace);
  if (!allowed.length) return [];
  const scoped = [];
  for (const root of allowed) {
    if (isSameOrInside(root, board.authorizedRoot)) {
      scoped.push(board.authorizedRoot);
    } else if (isSameOrInside(board.authorizedRoot, root)) {
      scoped.push(root);
    }
  }
  const seen = new Map();
  for (const item of scoped) {
    seen.set(pathKey(item), item);
  }
  return [...seen.values()];
}

export function boardRoutes({
  config,
  gatewayId,
  dbPath,
  projectContext,
  getDocuments,
  getMedia,
  shutdown,
  clock = Date.now,
}) {
  const store = openProjectBoards(dbPath, { clock });
  const coalesceSnapshot = createInFlightCoalescer();
  const snapshotCache = new Map(); // `${boardId}\0${bindingGeneration}\0${normalizedSub}` -> cached projection
  const MAX_SNAPSHOT_CACHE = 32;

  function dropBoardSnapshotCache(boardId) {
    const prefix = `${boardId}\0`;
    for (const k of [...snapshotCache.keys()]) {
      if (k.startsWith(prefix)) snapshotCache.delete(k);
    }
  }

  function checkExpectedGateway(expected) {
    if (expected !== undefined && expected !== null && expected !== "" && expected !== gatewayId) {
      throw new HttpError(409, "GATEWAY_MISMATCH", "已切换电脑，请重新打开项目看板");
    }
  }

  function confirmBoard(grant) {
    if (!grant?.boardId) return false;
    const board = store.get(grant.boardId);
    if (!board || board.bindingGeneration !== grant.bindingGeneration) return false;
    const roots = effectiveBoardRoots(config, board);
    if (!roots.length) return false;
    if (Array.isArray(grant.request?.roots) && JSON.stringify(roots) !== JSON.stringify(grant.request.roots)) {
      return false;
    }
    const check = resolveAllowedDocumentPath(board.filePath, {
      workspace: board.workspace,
      roots,
      tempReportDir: undefined,
    });
    return !check.error && check.docKind === "html";
  }

  async function resolveProjectIdentity(workspace, fallbackProjectId = "", fallbackProjectName = "") {
    const cleanWs = typeof workspace === "string" ? workspace.trim() : "";
    let projectId = cleanBoardTitle(fallbackProjectId);
    let projectName = cleanBoardTitle(fallbackProjectName);
    if (projectContext?.directory && cleanWs) {
      try {
        const dir = await projectContext.directory({ refresh: false });
        const wsKey = pathKey(cleanWs);
        const matched = (dir?.projects ?? []).find((p) => {
          const roots = [p.workspace, p.path, ...(Array.isArray(p.workspaces) ? p.workspaces : [])].filter(Boolean);
          return roots.some((r) => pathKey(r) === wsKey || isSameOrInside(r, cleanWs));
        });
        if (matched) {
          projectId = projectId || String(matched.id ?? "").trim();
          projectName = projectName || String(matched.name ?? "").trim();
        }
      } catch {
        // Project metadata is optional when APM is offline.
      }
    }
    const base = cleanWs ? basename(cleanWs.replace(/[\\/]+$/, "")) : "";
    if (!projectId) projectId = base || "workspace";
    if (!projectName) projectName = projectId;
    return { projectId, projectName };
  }

  async function buildBoardSnapshot(board, { subPath = "", signal } = {}) {
    const roots = effectiveBoardRoots(config, board);
    if (!roots.length) {
      throw new HttpError(403, "BOARD_FORBIDDEN", "当前网关配置未开放此项目看板目录");
    }
    const rootsKey = JSON.stringify(roots);
    const flightKey = `${board.boardId}\0${board.bindingGeneration}\0${String(subPath || "").trim()}\0${rootsKey}`;
    return coalesceSnapshot(flightKey, signal, async (sharedSignal) => {
      const documents = getDocuments();
      const media = getMedia();
      const read = await documents.readHtmlFileForBoard(
        {
          filePath: board.filePath,
          workspace: board.workspace,
          allowedRoots: roots,
          subPath,
        },
        sharedSignal
      );
      const cacheKey = `${board.boardId}\0${board.bindingGeneration}\0${read.normalizedSubPath}`;
      const cached = snapshotCache.get(cacheKey);
      const nowMs = clock();
      if (
        cached &&
        !cached.hasExternalFiles &&
        cached.rootsKey === rootsKey &&
        cached.identity === read.entry.identity &&
        cached.handleIdentity === read.entry.handleIdentity &&
        cached.boardTitle === board.title &&
        cached.expiresAtMs > nowMs + 60_000 &&
        (!media.hasActiveGrants || media.hasActiveGrants(cached.mediaIds))
      ) {
        snapshotCache.delete(cacheKey);
        snapshotCache.set(cacheKey, cached);
        return { ...cached.snapshot, read };
      }

      const { items: embeddedMedia, mediaDigest, hasExternalFiles, incomplete } = await media.projectBoardMedia(
        {
          boardId: board.boardId,
          bindingGeneration: board.bindingGeneration,
          subPath: read.normalizedSubPath,
          allowedRoots: roots,
        },
        {
          documentFile: read.reviewFile,
          content: read.entry.content,
          inlineImages: read.inlineImages,
        },
        sharedSignal
      );
      const assetsDigest = read.embeddedAssets.length
        ? sha(JSON.stringify(read.embeddedAssets.map((a) => [a.target, a.mime, a.content]))).slice(0, 16)
        : "";
      const contentRevision = sha(
        JSON.stringify([
          "board-doc-v1",
          board.boardId,
          board.bindingGeneration,
          read.normalizedSubPath,
          read.entry.identity,
          read.resolved.displayPath,
          assetsDigest,
          mediaDigest,
        ])
      ).slice(0, 32);
      const htmlTitle = extractHtmlTitle(read.entry.content);
      const effectiveTitle = board.title || htmlTitle || read.resolved.title || "index.html";
      const cover = embeddedMedia.find((item) => item.kind === "image" && item.mediaId) ?? null;

      const snapshot = {
        roots,
        read,
        embeddedMedia,
        contentRevision,
        effectiveTitle,
        cover,
        incomplete: Boolean(incomplete),
      };
      if (!hasExternalFiles && !incomplete) {
        const earliestExpiry = embeddedMedia.reduce((min, item) => {
          const ts = Date.parse(item.expiresAt || "");
          return Number.isFinite(ts) && ts > 0 ? Math.min(min, ts) : min;
        }, nowMs + 14 * 60_000);
        snapshotCache.delete(cacheKey);
        snapshotCache.set(cacheKey, {
          rootsKey,
          identity: read.entry.identity,
          handleIdentity: read.entry.handleIdentity,
          boardTitle: board.title,
          hasExternalFiles: false,
          expiresAtMs: earliestExpiry,
          mediaIds: embeddedMedia.map((m) => m.mediaId).filter(Boolean),
          snapshot: { roots, embeddedMedia, contentRevision, effectiveTitle, cover },
        });
        if (snapshotCache.size > MAX_SNAPSHOT_CACHE) {
          snapshotCache.delete(snapshotCache.keys().next().value);
        }
      } else {
        snapshotCache.delete(cacheKey);
      }
      return snapshot;
    });
  }

  async function projectBoardListEntry(board, signal) {
    const base = {
      boardId: board.boardId,
      projectId: board.projectId,
      projectName: board.projectName || board.projectId,
      title: board.title || "index.html",
      displayPath: "",
      pinned: board.pinned,
      sourceSessionId: board.sourceSessionId,
      feedbackSessionId: board.feedbackSessionId,
      bindingGeneration: board.bindingGeneration,
      updatedAt: board.updatedAt,
    };
    const roots = effectiveBoardRoots(config, board);
    if (!roots.length) {
      return {
        item: { ...base, available: false, reason: "FORBIDDEN", mtimeMs: 0, byteLength: 0, contentRevision: "", coverMedia: null },
        incomplete: false,
      };
    }
    const resolved = resolveAllowedDocumentPath(board.filePath, {
      workspace: board.workspace,
      roots,
      tempReportDir: undefined,
    });
    if (resolved.error || resolved.docKind !== "html") {
      return {
        item: { ...base, available: false, reason: "FORBIDDEN", mtimeMs: 0, byteLength: 0, contentRevision: "", coverMedia: null },
        incomplete: false,
      };
    }
    try {
      const snap = await buildBoardSnapshot(board, { signal, includeContent: false });
      if (snap.incomplete) {
        return {
          item: {
            ...base,
            title: snap.effectiveTitle,
            displayPath: snap.read.resolved.displayPath,
            available: false,
            reason: "MEDIA_PROJECTION_INCOMPLETE",
            mtimeMs: 0,
            byteLength: 0,
            contentRevision: "",
            coverMedia: null,
          },
          incomplete: true,
        };
      }
      return {
        item: {
          ...base,
          title: snap.effectiveTitle,
          displayPath: snap.read.resolved.displayPath,
          available: true,
          truncated: snap.read.entry.truncated,
          mtimeMs: snap.read.entry.mtimeMs,
          byteLength: snap.read.entry.byteLength,
          contentRevision: snap.contentRevision,
          coverMedia: snap.cover
            ? {
                mediaId: snap.cover.mediaId,
                revision: snap.cover.revision,
                expiresAt: snap.cover.expiresAt,
                variants: snap.cover.variants ?? ["thumb", "full"],
                aspectRatio: snap.cover.aspectRatio ?? null,
              }
            : null,
        },
        incomplete: false,
      };
    } catch (error) {
      return {
        item: {
          ...base,
          displayPath: resolved.displayPath,
          available: false,
          reason: error?.code ?? "UNAVAILABLE",
          mtimeMs: 0,
          byteLength: 0,
          contentRevision: "",
          coverMedia: null,
        },
        incomplete: true,
      };
    }
  }

  async function projectBoardListItem(board, signal) {
    return (await projectBoardListEntry(board, signal)).item;
  }

  async function handle(req, res, url) {
    const matched = matchBoardRoute(req.method, req.url);
    if (!matched) return false;

    if (matched.action === "list") {
      const closed = new AbortController();
      const abort = () => closed.abort();
      res.once("close", abort);
      try {
        const signal = AbortSignal.any([closed.signal, shutdown, AbortSignal.timeout(11000)]);
        const rows = store.list();
        const boards = [];
        let anyIncomplete = false;
        for (const row of rows) {
          const entry = await projectBoardListEntry(row, signal);
          boards.push(entry.item);
          if (entry.incomplete) anyIncomplete = true;
        }
        const payload = { ok: true, gatewayId, boards };
        if (anyIncomplete) {
          res.setHeader("Cache-Control", "no-store");
          json(res, 200, payload);
          return true;
        }
        const validator = '"' + sha(JSON.stringify(boards.map((b) => [b.boardId, b.bindingGeneration, b.title, b.pinned, b.available, b.contentRevision, b.feedbackSessionId]))).slice(0, 32) + '"';
        const varies = Buffer.byteLength(JSON.stringify(payload), "utf8") >= 1024;
        const useGzip = varies && gzipAccepted(req.headers["accept-encoding"]);
        const etag = useGzip ? etagForValidator(validator, true) : validator;
        if (req.headers["if-none-match"] && matchesEtag(req.headers["if-none-match"], etag)) {
          sendNotModified(res, etag, { varies, alwaysVary: true });
          return true;
        }
        json(res, 200, payload, { validator, alwaysVary: true });
        return true;
      } finally {
        res.off("close", abort);
      }
    }

    if (matched.action === "bind") {
      if (config.holdSessionWrites) throw new HttpError(503, "SESSION_WRITES_HELD", "正在切换网关，请稍后提交");
      const input = await body(req, requestLimit(req.method, req.url));
      if (!input || typeof input !== "object" || Array.isArray(input)) {
        throw new HttpError(400, "INVALID_BOARD_REQUEST", "请提供有效的文档引用");
      }
      checkExpectedGateway(input.expectedGatewayId);
      const sessionId = typeof input.sessionId === "string" ? input.sessionId.trim() : "";
      const messageId = typeof input.messageId === "string" ? input.messageId.trim() : "";
      const refIndex = Number(input.refIndex);
      const rev = typeof input.rev === "string" && input.rev.trim() ? input.rev.trim() : undefined;
      const subPath = typeof input.subPath === "string" && input.subPath.trim() ? input.subPath.trim() : undefined;
      if (!sessionId || !messageId || !Number.isSafeInteger(refIndex) || refIndex < 0 || refIndex > 63) {
        throw new HttpError(422, "INVALID_BOARD_SOURCE", "请从已授权的 HTML 文档发起固定");
      }

      const closed = new AbortController();
      const abort = () => closed.abort();
      res.once("close", abort);
      try {
        const signal = AbortSignal.any([closed.signal, shutdown, AbortSignal.timeout(11000)]);
        const documents = getDocuments();
        const doc = await documents.resolveDocumentTarget(sessionId, { messageId, refIndex, rev, subPath }, signal);
        if (doc.docKind !== "html") {
          throw new HttpError(422, "BOARD_HTML_REQUIRED", "仅支持将 HTML 文件固定为项目看板");
        }
        if (doc.isTempReport === true || isSessionPrivateDocumentPath(doc.reviewFile, config)) {
          throw new HttpError(403, "BOARD_PRIVATE_SOURCE_FORBIDDEN", "临时报告或会话私有目录文件不能固定为项目看板");
        }
        let workspace = typeof doc.workspace === "string" ? doc.workspace.trim() : "";
        let allowedRoots = workspace ? boardDocumentRoots(config, workspace) : [];
        let verifiedPath = allowedRoots.length
          ? resolveAllowedDocumentPath(doc.reviewFile, { workspace, roots: allowedRoots, tempReportDir: undefined })
          : { error: "FORBIDDEN" };
        if (verifiedPath.error || verifiedPath.docKind !== "html") {
          const inferred = inferRegisteredProjectWorkspace(config, doc.reviewFile);
          if (inferred) {
            workspace = inferred;
            allowedRoots = boardDocumentRoots(config, workspace);
            verifiedPath = allowedRoots.length
              ? resolveAllowedDocumentPath(doc.reviewFile, { workspace, roots: allowedRoots, tempReportDir: undefined })
              : { error: "FORBIDDEN" };
          }
        }
        if (!allowedRoots.length || verifiedPath.error || verifiedPath.docKind !== "html") {
          throw new HttpError(403, "BOARD_OUTSIDE_PROJECT_ROOT", "该 HTML 不在已登记的项目目录白名单内");
        }

        const { projectId, projectName } = await resolveProjectIdentity(
          workspace,
          typeof input.projectId === "string" ? input.projectId : "",
          typeof input.projectName === "string" ? input.projectName : ""
        );
        const requestedTitle = cleanBoardTitle(input.title);
        const pinned = input.pinned !== false;
        const { board, created } = store.upsertFromAuthorized({
          projectId,
          projectName,
          workspace,
          authorizedRoot: verifiedPath.root,
          filePath: verifiedPath.file,
          title: requestedTitle,
          pinned,
          sourceSessionId: sessionId,
        });
        if (!created) {
          dropBoardSnapshotCache(board.boardId);
          getMedia().revokeBoard(board.boardId);
        }
        const item = await projectBoardListItem(board, signal);
        if (!requestedTitle && item.title && item.title !== board.title) {
          store.patch(board.boardId, { title: item.title });
        }
        res.setHeader("Cache-Control", "no-store");
        json(res, created ? 201 : 200, { ok: true, created, gatewayId, board: item });
        return true;
      } finally {
        res.off("close", abort);
      }
    }

    if (matched.action === "patch") {
      if (config.holdSessionWrites) throw new HttpError(503, "SESSION_WRITES_HELD", "正在切换网关，请稍后提交");
      const input = await body(req, requestLimit(req.method, req.url));
      if (!input || typeof input !== "object" || Array.isArray(input)) {
        throw new HttpError(400, "INVALID_BOARD_PATCH", "请提供有效的看板更新字段");
      }
      checkExpectedGateway(input.expectedGatewayId);
      const existing = store.get(matched.boardId);
      if (!existing) throw new HttpError(404, "BOARD_NOT_FOUND", "找不到这个项目看板");

      const patchFields = {};
      if (input.title !== undefined) {
        if (typeof input.title !== "string") throw new HttpError(422, "INVALID_BOARD_TITLE", "标题格式无效");
        patchFields.title = cleanBoardTitle(input.title);
      }
      if (input.pinned !== undefined) {
        if (typeof input.pinned !== "boolean") throw new HttpError(422, "INVALID_BOARD_PIN", "置顶状态格式无效");
        patchFields.pinned = input.pinned;
      }
      if (input.feedbackSessionId !== undefined) {
        if (typeof input.feedbackSessionId !== "string") {
          throw new HttpError(422, "INVALID_FEEDBACK_SESSION", "反馈目标会话格式无效");
        }
        const cleanFb = input.feedbackSessionId.trim();
        if (cleanFb && !FEEDBACK_SESSION_PATTERN.test(cleanFb)) {
          throw new HttpError(422, "INVALID_FEEDBACK_SESSION", "反馈目标会话格式无效");
        }
        patchFields.feedbackSessionId = cleanFb;
      }
      const updated = store.patch(matched.boardId, patchFields);
      dropBoardSnapshotCache(matched.boardId);
      const closed = new AbortController();
      const abort = () => closed.abort();
      res.once("close", abort);
      try {
        const signal = AbortSignal.any([closed.signal, shutdown, AbortSignal.timeout(11000)]);
        const item = await projectBoardListItem(updated, signal);
        res.setHeader("Cache-Control", "no-store");
        json(res, 200, { ok: true, gatewayId, board: item });
        return true;
      } finally {
        res.off("close", abort);
      }
    }

    if (matched.action === "delete") {
      if (config.holdSessionWrites) throw new HttpError(503, "SESSION_WRITES_HELD", "正在切换网关，请稍后提交");
      checkExpectedGateway(url.searchParams.get("expectedGatewayId"));
      const removed = store.remove(matched.boardId);
      dropBoardSnapshotCache(matched.boardId);
      getMedia().revokeBoard(matched.boardId);
      if (!removed) throw new HttpError(404, "BOARD_NOT_FOUND", "找不到这个项目看板");
      res.setHeader("Cache-Control", "no-store");
      json(res, 200, { ok: true, deleted: true, boardId: matched.boardId, gatewayId });
      return true;
    }

    if (matched.action === "document") {
      const board = store.get(matched.boardId);
      if (!board) throw new HttpError(404, "BOARD_NOT_FOUND", "该看板已被取消固定或不存在");
      const subPath = url.searchParams.get("subPath") ?? "";
      const closed = new AbortController();
      const abort = () => closed.abort();
      res.once("close", abort);
      try {
        const signal = AbortSignal.any([closed.signal, shutdown, AbortSignal.timeout(11000)]);
        const snap = await buildBoardSnapshot(board, { subPath, signal });
        if (snap.incomplete) {
          res.setHeader("Cache-Control", "no-store");
          throw new HttpError(503, "MEDIA_PROJECTION_INCOMPLETE", "看板媒体准备未完成，请稍后重试");
        }
        const validator = `"${snap.contentRevision}"`;
        // Avoid JSON.stringify of large HTML payloads when If-None-Match already matches.
        if (req.headers["if-none-match"] && snap.read.entry.byteLength >= 1024) {
          const useGzip = gzipAccepted(req.headers["accept-encoding"]);
          const etag = etagForValidator(validator, useGzip);
          if (matchesEtag(req.headers["if-none-match"], etag)) {
            sendNotModified(res, etag, { varies: true, alwaysVary: true });
            return true;
          }
        }
        const payload = {
          ok: true,
          gatewayId,
          boardId: board.boardId,
          bindingGeneration: board.bindingGeneration,
          projectId: board.projectId,
          projectName: board.projectName || board.projectId,
          title: snap.effectiveTitle,
          displayPath: snap.read.resolved.displayPath,
          ext: snap.read.resolved.ext,
          docKind: "html",
          subPath: snap.read.normalizedSubPath,
          sourceKind: "project_board",
          sourceSessionId: board.sourceSessionId,
          feedbackSessionId: board.feedbackSessionId,
          content: snap.read.entry.content,
          truncated: snap.read.entry.truncated,
          byteLength: snap.read.entry.byteLength,
          mtimeMs: snap.read.entry.mtimeMs,
          contentRevision: snap.contentRevision,
          ...(snap.read.embeddedAssets.length ? { embeddedAssets: snap.read.embeddedAssets } : {}),
          ...(snap.embeddedMedia.length ? { embeddedMedia: snap.embeddedMedia } : {}),
        };
        json(res, 200, payload, { validator, alwaysVary: true });
        return true;
      } finally {
        res.off("close", abort);
      }
    }

    if (matched.action === "media-resolve") {
      const board = store.get(matched.boardId);
      if (!board) throw new HttpError(404, "BOARD_NOT_FOUND", "该看板已被取消固定或不存在");
      const rawTarget = url.searchParams.get("target") ?? "";
      const subPath = url.searchParams.get("subPath") ?? "";
      if (!rawTarget || rawTarget.length > 512) {
        throw new HttpError(400, "INVALID_MEDIA_TARGET", "媒体路径无效");
      }
      const roots = effectiveBoardRoots(config, board);
      if (!roots.length) throw new HttpError(403, "BOARD_FORBIDDEN", "当前网关配置未开放此项目看板目录");
      const closed = new AbortController();
      const abort = () => closed.abort();
      res.once("close", abort);
      try {
        const signal = AbortSignal.any([closed.signal, shutdown, AbortSignal.timeout(11000)]);
        const documents = getDocuments();
        const read = await documents.readHtmlFileForBoard(
          {
            filePath: board.filePath,
            workspace: board.workspace,
            allowedRoots: roots,
            subPath,
          },
          signal
        );
        const item = await getMedia().resolveBoardMedia(
          {
            boardId: board.boardId,
            bindingGeneration: board.bindingGeneration,
            subPath: read.normalizedSubPath,
            allowedRoots: roots,
          },
          {
            documentFile: read.reviewFile,
            rawTarget,
            inlineImages: read.inlineImages,
          },
          signal
        );
        if (!item) throw new HttpError(404, "MEDIA_NOT_FOUND", "媒体不可用");
        res.setHeader("Cache-Control", "no-store");
        json(res, 200, { ok: true, media: item });
        return true;
      } finally {
        res.off("close", abort);
      }
    }

    if (matched.action === "media-download") {
      await downloadMedia(
        getMedia(),
        { key: `board:${matched.boardId}`, id: matched.mediaId, variant: matched.variant },
        req,
        res,
        shutdown
      );
      return true;
    }

    return false;
  }

  return {
    handle,
    confirmBoard,
    store,
    close() {
      store.close();
    },
  };
}
