import { homedir, tmpdir } from "node:os";
import { posix, win32 } from "node:path";

const CONTROL = /[\x00-\x1f\x7f]/;
const FORBIDDEN_SEGMENTS = new Set([
  ".git",
  ".ssh",
  ".aws",
  ".system_generated",
  "keys",
  "secrets",
  "secret",
  "credentials",
  "credential",
  "node_modules",
]);

const DOCUMENT_EXT = /\.(md|markdown|html|htm)$/i;
const HTML_EXT = /\.(html|htm)$/i;
// Strictly bounded top-level temporary HTML report filename whitelist (IDEA-052).
const TEMP_REPORT_FILENAME = /^(?:architecture-review-[a-z0-9._-]+|[a-z0-9][a-z0-9._-]*-report-[a-z0-9._-]+)\.html?$/i;

function safeTmpdir() {
  try {
    return tmpdir();
  } catch {
    return "";
  }
}

export function isAllowedTempReportFilename(fileName) {
  return typeof fileName === "string" && fileName.length > 0 && fileName.length <= 160 && TEMP_REPORT_FILENAME.test(fileName);
}

export function tempReportRoot(config, opts = {}) {
  if (config?.tempReportDir === false || config?.tempReportDir === null) return undefined;
  const rawConfigRoots = config?.documentRoots;
  if (Array.isArray(rawConfigRoots)) {
    // Explicit global disable or explicit narrowed documentRoots array disables implicit OS temp fallback unless tempReportDir is explicitly configured.
    if (!rawConfigRoots.length || typeof config?.tempReportDir !== "string") return undefined;
  }
  const candidate = typeof config?.tempReportDir === "string" ? config.tempReportDir : safeTmpdir();
  const pathOpts = {
    platform: opts?.platform ?? process.platform,
    home: opts?.home ?? safeHomedir(),
  };
  return isValidAbsolutePath(candidate, pathOpts) ? normalizeDocumentPath(candidate, pathOpts) : undefined;
}

function safeHomedir() {
  try {
    return homedir();
  } catch {
    return "";
  }
}

function expandPosixHome(value, home) {
  if (typeof value !== "string") return value;
  if (value !== "~" && !value.startsWith("~/")) return value;
  if (typeof home !== "string" || !home.startsWith("/") || home.startsWith("//")) return value;
  const cleanHome = posix.normalize(home).replace(/\/+$/, "");
  if (!cleanHome || cleanHome === "/") return value;
  return value === "~" ? cleanHome : cleanHome + value.slice(1);
}

export function normalizeWinPath(value) {
  return win32.normalize(value).replace(/[\\]+$/, "");
}

export function normalizeDocumentPath(value, { platform = process.platform, home = safeHomedir() } = {}) {
  if (platform === "win32") return normalizeWinPath(value);
  return posix.normalize(expandPosixHome(value, home)).replace(/\/+$/, "");
}

function keyOf(value, opts) {
  const normalized = normalizeDocumentPath(value, opts);
  return opts.platform === "win32" ? normalized.toLowerCase() : normalized;
}

export function isForbiddenDocumentSegment(part) {
  if (typeof part !== "string" || !part || part === "." || part === "..") return true;
  if (CONTROL.test(part) || /[<>|?*"%:]/.test(part) || /[. ]$/.test(part)) return true;
  const lower = part.toLowerCase();
  if (FORBIDDEN_SEGMENTS.has(lower)) return true;
  if (lower === ".env" || lower.startsWith(".env.")) return true;
  return false;
}

function isValidAbsolutePath(value, opts) {
  if (typeof value !== "string" || value.length > 2048 || CONTROL.test(value)) return false;
  if (opts.platform === "win32") {
    if (!/^[A-Za-z]:[\\/]/.test(value)) return false;
    const normalized = normalizeWinPath(value);
    const rest = normalized.slice(3);
    if (!rest) return false; // Reject drive roots like D:\
    const parts = rest.split("\\");
    return parts.length > 0 && parts.every((part) => !isForbiddenDocumentSegment(part));
  }
  const expanded = expandPosixHome(value, opts.home);
  if (!expanded.startsWith("/") || expanded.startsWith("//") || expanded.includes("\\")) return false;
  const normalized = posix.normalize(expanded).replace(/\/+$/, "");
  if (!normalized || !normalized.startsWith("/") || normalized.startsWith("//")) return false;
  const rest = normalized.slice(1);
  if (!rest) return false; // Reject filesystem root /
  const parts = rest.split("/");
  return parts.length > 0 && parts.every((part) => !isForbiddenDocumentSegment(part));
}

function isSameOrInside(base, candidate, opts) {
  const pathMod = opts.platform === "win32" ? win32 : posix;
  const sep = opts.platform === "win32" ? "\\" : "/";
  const rel = pathMod.relative(keyOf(base, opts), keyOf(candidate, opts));
  return rel === "" || (Boolean(rel) && rel !== ".." && !rel.startsWith(".." + sep) && !pathMod.isAbsolute(rel));
}

function dedupeRoots(paths, opts) {
  const out = new Map();
  for (const item of paths) {
    if (!isValidAbsolutePath(item, opts)) continue;
    const normalized = normalizeDocumentPath(item, opts);
    out.set(keyOf(normalized, opts), normalized);
  }
  return [...out.values()];
}

function stripWinExtendedDrive(value) {
  return typeof value === "string" ? value.replace(/^\\\\\?\\(?=[a-z]:\\)/i, "") : value;
}

// A configured parent is never a preview root. Match only a session's
// native project directory; message paths cannot select a different project.
export function workspaceProject(config, workspace, opts) {
  if (!Array.isArray(config?.workspaceRoots) || !config.workspaceRoots.length) return;
  const windows = opts.platform === "win32";
  const path = windows ? win32 : posix;
  const valid = value => isValidAbsolutePath(value, opts) &&
    !value.split(/[\\/]/).some(part => /^(?:\.{1,2}|appdata|brain)$/i.test(part));
  const cwd = windows ? stripWinExtendedDrive(workspace) : workspace;
  if (!valid(cwd)) return;
  const normalized = normalizeDocumentPath(cwd, opts);
  const parent = path.dirname(keyOf(normalized, opts));
  if (config.workspaceRoots.some(base => valid(base) && keyOf(base, opts) === parent)) return normalized;
}

function matchedWorkspaceRoots(config, workspace, opts) {
  const candidateWorkspace = opts.platform === "win32" ? stripWinExtendedDrive(workspace) : workspace;
  if (!isValidAbsolutePath(candidateWorkspace, opts)) return { workspaceRoot: undefined, pairedRoots: [] };
  const pathMod = opts.platform === "win32" ? win32 : posix;
  const normalizedWorkspace = normalizeDocumentPath(candidateWorkspace, opts);
  const cwdKey = keyOf(normalizedWorkspace, opts);
  const registered = (config.defaultWorkspaces ?? [])
    .filter((base) => isValidAbsolutePath(base, opts))
    .map((base) => normalizeDocumentPath(base, opts));

  const exact = registered.find((base) => keyOf(base, opts) === cwdKey);
  const inside = exact ?? registered.find((base) => isSameOrInside(base, normalizedWorkspace, opts));
  const registeredKeys = new Set(registered.map((base) => keyOf(base, opts)));

  // Look up workspace-paired media/artifact roots using the same normalized workspace matching as rich-media-roots.
  const entry = Object.entries(config.toolMediaWorkspaces ?? {}).find(([base, settings]) => {
    if (!isValidAbsolutePath(base, opts) || !registeredKeys.has(keyOf(base, opts))) return false;
    if (exact) return cwdKey === keyOf(base, opts);
    if (isSameOrInside(base, normalizedWorkspace, opts)) return true;
    const parent = settings?.worktreeParent;
    return isValidAbsolutePath(parent, opts) && pathMod.dirname(cwdKey) === keyOf(parent, opts);
  });

  if (!inside && !entry && !workspaceProject(config, workspace, opts)) return { workspaceRoot: undefined, pairedRoots: [] };
  const extra = entry?.[1]?.roots;
  const pairedRoots = Array.isArray(extra) ? extra.filter((p) => typeof p === "string") : [];
  return { workspaceRoot: normalizedWorkspace, pairedRoots };
}

function ownSessionBrainRoot(config, sessionKey, opts) {
  if (typeof sessionKey !== "string" || !/^antigravity:[a-zA-Z0-9_-]+$/.test(sessionKey)) {
    return undefined;
  }
  const brain = config?.antigravityBrain;
  if (!isValidAbsolutePath(brain, opts)) return undefined;
  const nativeId = sessionKey.slice("antigravity:".length);
  if (isForbiddenDocumentSegment(nativeId)) return undefined;
  const pathMod = opts.platform === "win32" ? win32 : posix;
  const dir = pathMod.join(normalizeDocumentPath(brain, opts), nativeId);
  return isValidAbsolutePath(dir, opts) ? dir : undefined;
}

/**
 * Document preview root allowlist — strictly SEPARATE from richMediaRoots.
 * Default: the session's registered workspace directory, workspace-paired toolMediaWorkspaces roots,
 * own-session Antigravity brain directory (strictly scoped to that session ID), and extraDocumentRoots.
 * Configurable via `config.documentRoots`:
 *  - `[]`: disabled globally
 *  - `string[]`: narrowed global allowlist (intersected with session workspace)
 *  - `{ [sessionKey]: string[] }`: per-session override (`[]` disables that session)
 *  - `(sessionKey, workspace) => ...`: dynamic resolver
 * `config.extraDocumentRoots` adds explicitly shared Markdown directories.
 * Global disable and per-session overrides take precedence.
 */
export function documentRoots(config, sessionKey, workspace, opts = {}) {
  const pathOpts = {
    platform: opts?.platform ?? process.platform,
    home: opts?.home ?? safeHomedir(),
  };
  const raw = typeof config?.documentRoots === "function"
    ? config.documentRoots(sessionKey, workspace)
    : config?.documentRoots;

  const shared = Array.isArray(config?.extraDocumentRoots) ? config.extraDocumentRoots : [];

  if (raw !== undefined) {
    if (Array.isArray(raw)) {
      if (!raw.length) return [];
      const configured = dedupeRoots(raw, pathOpts);
      const candidateWorkspace = pathOpts.platform === "win32" ? stripWinExtendedDrive(workspace) : workspace;
      if (!isValidAbsolutePath(candidateWorkspace, pathOpts)) return dedupeRoots(shared, pathOpts);
      const ws = normalizeDocumentPath(candidateWorkspace, pathOpts);
      const narrowed = [];
      for (const root of configured) {
        if (isSameOrInside(ws, root, pathOpts)) narrowed.push(root);
        else if (isSameOrInside(root, ws, pathOpts)) narrowed.push(ws);
      }
      return dedupeRoots([...narrowed, ...shared], pathOpts);
    }
    if (raw && typeof raw === "object" && Object.hasOwn(raw, sessionKey)) {
      const declared = raw[sessionKey];
      return Array.isArray(declared) ? dedupeRoots(declared, pathOpts) : [];
    }
  }

  const { workspaceRoot, pairedRoots } = matchedWorkspaceRoots(config ?? {}, workspace, pathOpts);
  const ownBrain = ownSessionBrainRoot(config ?? {}, sessionKey, pathOpts);
  const combined = [];
  if (workspaceRoot) combined.push(workspaceRoot);
  if (pairedRoots.length) combined.push(...pairedRoots);
  if (ownBrain) combined.push(ownBrain);
  if (shared.length) combined.push(...shared);
  return dedupeRoots(combined, pathOpts);
}

/**
 * Resolves strictly project-scoped allowed roots for a persistent Project Live Board.
 * Respects global `config.documentRoots` disable/narrowing and registered workspace checks,
 * while strictly excluding session-private directories (e.g. `antigravityBrain`) and temp report dirs.
 */
export function boardDocumentRoots(config, workspace, opts = {}) {
  const pathOpts = {
    platform: opts?.platform ?? process.platform,
    home: opts?.home ?? safeHomedir(),
  };
  const raw = typeof config?.documentRoots === "function"
    ? config.documentRoots("board:project", workspace)
    : config?.documentRoots;

  if (Array.isArray(raw) && !raw.length) return [];

  const { workspaceRoot, pairedRoots } = matchedWorkspaceRoots(config ?? {}, workspace, pathOpts);
  const shared = Array.isArray(config?.extraDocumentRoots) ? config.extraDocumentRoots : [];
  const candidatePool = [];
  if (workspaceRoot) candidatePool.push(workspaceRoot);
  if (pairedRoots.length) candidatePool.push(...pairedRoots);
  if (!workspaceRoot && shared.length) {
    // Allow explicit extraDocumentRoots only when workspace itself lives inside one of them.
    const candidateWorkspace = pathOpts.platform === "win32" ? stripWinExtendedDrive(workspace) : workspace;
    if (isValidAbsolutePath(candidateWorkspace, pathOpts)) {
      const normalizedWs = normalizeDocumentPath(candidateWorkspace, pathOpts);
      for (const root of dedupeRoots(shared, pathOpts)) {
        if (isSameOrInside(root, normalizedWs, pathOpts)) candidatePool.push(normalizedWs);
      }
    }
  }
  const baseRoots = dedupeRoots(candidatePool, pathOpts);
  if (!baseRoots.length) return [];

  if (Array.isArray(raw)) {
    const configured = dedupeRoots(raw, pathOpts);
    const narrowed = [];
    for (const base of baseRoots) {
      for (const root of configured) {
        if (isSameOrInside(base, root, pathOpts)) narrowed.push(root);
        else if (isSameOrInside(root, base, pathOpts)) narrowed.push(base);
      }
    }
    return dedupeRoots(narrowed, pathOpts);
  }
  return baseRoots;
}

export function isSessionPrivateDocumentPath(filePath, config, opts = {}) {
  const pathOpts = {
    platform: opts?.platform ?? process.platform,
    home: opts?.home ?? safeHomedir(),
  };
  if (!isValidAbsolutePath(filePath, pathOpts)) return true;
  const normalized = normalizeDocumentPath(filePath, pathOpts);
  const brain = config?.antigravityBrain;
  if (isValidAbsolutePath(brain, pathOpts) && isSameOrInside(normalizeDocumentPath(brain, pathOpts), normalized, pathOpts)) {
    return true;
  }
  const tempDir = tempReportRoot(config, pathOpts);
  if (tempDir && isSameOrInside(tempDir, normalized, pathOpts)) {
    return true;
  }
  return false;
}

function isStrictlyInsideNormalized(baseKey, candidateKey, sepCode) {
  return (
    candidateKey.length > baseKey.length + 1 &&
    candidateKey.charCodeAt(baseKey.length) === sepCode &&
    candidateKey.startsWith(baseKey)
  );
}

/**
 * Syntactically resolve a parsed document reference path (`.md` / `.markdown` / `.html` / `.htm`)
 * against workspace, documentRoots, and optional top-level temporary HTML report allowlist.
 * Returns `{ file, root, title, displayPath, ext, docKind, isTempReport }`
 * or `{ error: "FORBIDDEN"|"UNSUPPORTED_TYPE", reason? }`.
 */
export function resolveAllowedDocumentPath(rawPath, {
  workspace,
  roots = [],
  tempReportDir,
  platform = process.platform,
  home = safeHomedir(),
} = {}) {
  if (typeof rawPath !== "string" || !rawPath.trim() || rawPath.length > 2048 || CONTROL.test(rawPath)) {
    return { error: "FORBIDDEN" };
  }
  let trimmed = rawPath.trim();
  if (platform === "win32" && /^\/[A-Za-z]:[\\/]/.test(trimmed)) {
    trimmed = trimmed.slice(1);
  }
  const extMatch = DOCUMENT_EXT.exec(trimmed);
  if (!extMatch) {
    return { error: "UNSUPPORTED_TYPE" };
  }
  const ext = "." + extMatch[1].toLowerCase();
  const docKind = HTML_EXT.test(ext) ? "html" : "markdown";

  const pathOpts = { platform, home };
  const isWin = platform === "win32";
  const sep = isWin ? "\\" : "/";
  const sepCode = isWin ? 92 : 47;
  const pathMod = isWin ? win32 : posix;

  // Reject forbidden raw segments before normalization (e.g. .git/../README.md).
  const rawSegments = trimmed
    .replace(isWin ? /^[A-Za-z]:[\\/]/ : /^(?:~\/|\/)/, "")
    .split(/[\\/]/)
    .filter((segment) => segment !== "" && segment !== "." && segment !== "..");
  if (!rawSegments.length || rawSegments.some((segment) => isForbiddenDocumentSegment(segment))) {
    return { error: "FORBIDDEN" };
  }

  const normalizedWorkspace = isValidAbsolutePath(workspace, pathOpts)
    ? normalizeDocumentPath(workspace, pathOpts)
    : undefined;
  let candidate;
  if (isWin) {
    if (/^[A-Za-z]:[\\/]/.test(trimmed)) {
      candidate = normalizeWinPath(trimmed);
    } else if (/^[\\/]|^[a-z][a-z0-9+.-]*:/i.test(trimmed)) {
      return { error: "FORBIDDEN" };
    } else {
      const base = normalizedWorkspace ?? (roots.length === 1 && isValidAbsolutePath(roots[0], pathOpts)
        ? normalizeWinPath(roots[0])
        : undefined);
      if (!base) return { error: "FORBIDDEN" };
      candidate = normalizeWinPath(win32.resolve(base, trimmed));
    }
  } else {
    if (trimmed.includes("\\") || trimmed.startsWith("//") || /^[a-z][a-z0-9+.-]*:/i.test(trimmed)) {
      return { error: "FORBIDDEN" };
    }
    if (trimmed.startsWith("/") || trimmed.startsWith("~/")) {
      candidate = normalizeDocumentPath(trimmed, pathOpts);
    } else {
      const base = normalizedWorkspace ?? (roots.length === 1 && isValidAbsolutePath(roots[0], pathOpts)
        ? normalizeDocumentPath(roots[0], pathOpts)
        : undefined);
      if (!base) return { error: "FORBIDDEN" };
      candidate = normalizeDocumentPath(pathMod.resolve(base, trimmed), pathOpts);
    }
  }

  if (!isValidAbsolutePath(candidate, pathOpts) || !DOCUMENT_EXT.test(candidate)) {
    return { error: "FORBIDDEN" };
  }

  const candidateKey = isWin ? candidate.toLowerCase() : candidate;
  let matchedRoot;
  let isTempReport = false;
  for (const root of roots) {
    if (!isValidAbsolutePath(root, pathOpts)) continue;
    const rootNorm = normalizeDocumentPath(root, pathOpts);
    const rootKey = isWin ? rootNorm.toLowerCase() : rootNorm;
    if (isStrictlyInsideNormalized(rootKey, candidateKey, sepCode)) {
      matchedRoot = rootNorm;
      break;
    }
  }

  // Strictly scoped top-level OS temp HTML report fallback (never allows subdirs, traversal, or arbitrary temp files).
  if (!matchedRoot && docKind === "html" && isValidAbsolutePath(tempReportDir, pathOpts)) {
    const hasTraversalSegment = trimmed.split(/[\\/]/).some((part) => part === "..");
    if (!hasTraversalSegment) {
      const tempNorm = normalizeDocumentPath(tempReportDir, pathOpts);
      const tempKey = isWin ? tempNorm.toLowerCase() : tempNorm;
      if (isStrictlyInsideNormalized(tempKey, candidateKey, sepCode)) {
        const rel = candidate.slice(tempNorm.length + 1);
        if (!rel.includes(sep) && !rel.includes("/") && !rel.includes("\\") && isAllowedTempReportFilename(rel)) {
          matchedRoot = tempNorm;
          isTempReport = true;
        }
      }
    }
  }

  if (!matchedRoot) {
    return { error: "FORBIDDEN", reason: "OUTSIDE_ROOT" };
  }

  // The explicit session brain root already includes its owner. Do not
  // implicitly expose another brain tree or AppData through a project.
  if (candidate.slice(matchedRoot.length + 1).split(sep).slice(0, -1)
      .some(part => /^(?:brain|appdata)$/i.test(part))) return { error: "FORBIDDEN" };

  const lastSep = candidate.lastIndexOf(sep);
  const title = lastSep >= 0 ? candidate.slice(lastSep + 1) : candidate;
  if (isTempReport) {
    return { file: candidate, root: matchedRoot, title, displayPath: title, ext, docKind, isTempReport: true };
  }

  const workspaceKey = normalizedWorkspace ? (isWin ? normalizedWorkspace.toLowerCase() : normalizedWorkspace) : undefined;
  const relativeBase =
    workspaceKey && isStrictlyInsideNormalized(workspaceKey, candidateKey, sepCode)
      ? normalizedWorkspace
      : matchedRoot;
  const displayPath = candidate.slice(relativeBase.length + 1).replaceAll("\\", "/");
  return { file: candidate, root: matchedRoot, title, displayPath, ext, docKind, isTempReport: false };
}
