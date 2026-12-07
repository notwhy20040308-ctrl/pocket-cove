import { homedir } from "node:os";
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

const MARKDOWN_EXT = /\.(?:md|markdown)$/i;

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

function registeredWorkspace(config, workspace, opts) {
  if (!isValidAbsolutePath(workspace, opts)) return undefined;
  const pathMod = opts.platform === "win32" ? win32 : posix;
  const normalizedWorkspace = normalizeDocumentPath(workspace, opts);
  const cwdKey = keyOf(normalizedWorkspace, opts);
  const registered = (config.defaultWorkspaces ?? [])
    .filter((base) => isValidAbsolutePath(base, opts))
    .map((base) => normalizeDocumentPath(base, opts));

  // Match exact registered workspace or a subdirectory of one.
  if (registered.some((base) => isSameOrInside(base, normalizedWorkspace, opts))) {
    return normalizedWorkspace;
  }

  // Match a direct worktree child of a registered workspace's worktreeParent.
  const registeredKeys = new Set(registered.map((base) => keyOf(base, opts)));
  const worktreeMatch = Object.entries(config.toolMediaWorkspaces ?? {}).some(([base, settings]) => {
    if (!isValidAbsolutePath(base, opts) || !registeredKeys.has(keyOf(base, opts))) return false;
    const parent = settings?.worktreeParent;
    return isValidAbsolutePath(parent, opts) && pathMod.dirname(cwdKey) === keyOf(parent, opts);
  });
  return worktreeMatch ? normalizedWorkspace : undefined;
}

/**
 * Document preview root allowlist — strictly SEPARATE from mediaRoots.
 * Default: the session's registered workspace directory.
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
      if (!isValidAbsolutePath(workspace, pathOpts)) return dedupeRoots(shared, pathOpts);
      const ws = normalizeDocumentPath(workspace, pathOpts);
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

  const ws = registeredWorkspace(config ?? {}, workspace, pathOpts);
  if (!shared.length) return ws ? [ws] : [];
  return dedupeRoots(ws ? [ws, ...shared] : shared, pathOpts);
}

function isStrictlyInsideNormalized(baseKey, candidateKey, sepCode) {
  return (
    candidateKey.length > baseKey.length + 1 &&
    candidateKey.charCodeAt(baseKey.length) === sepCode &&
    candidateKey.startsWith(baseKey)
  );
}

/**
 * Syntactically resolve a parsed markdown reference path against workspace and documentRoots.
 * Returns `{ file, root, title, displayPath }` or `{ error: "FORBIDDEN"|"UNSUPPORTED_TYPE" }`.
 */
export function resolveAllowedDocumentPath(rawPath, {
  workspace,
  roots = [],
  platform = process.platform,
  home = safeHomedir(),
} = {}) {
  if (typeof rawPath !== "string" || !rawPath.trim() || rawPath.length > 2048 || CONTROL.test(rawPath)) {
    return { error: "FORBIDDEN" };
  }
  const trimmed = rawPath.trim();
  if (!MARKDOWN_EXT.test(trimmed)) {
    return { error: "UNSUPPORTED_TYPE" };
  }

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

  if (!isValidAbsolutePath(candidate, pathOpts) || !MARKDOWN_EXT.test(candidate)) {
    return { error: "FORBIDDEN" };
  }

  const candidateKey = isWin ? candidate.toLowerCase() : candidate;
  let matchedRoot;
  for (const root of roots) {
    if (!isValidAbsolutePath(root, pathOpts)) continue;
    const rootNorm = normalizeDocumentPath(root, pathOpts);
    const rootKey = isWin ? rootNorm.toLowerCase() : rootNorm;
    if (isStrictlyInsideNormalized(rootKey, candidateKey, sepCode)) {
      matchedRoot = rootNorm;
      break;
    }
  }
  if (!matchedRoot) {
    return { error: "FORBIDDEN" };
  }

  const workspaceKey = normalizedWorkspace ? (isWin ? normalizedWorkspace.toLowerCase() : normalizedWorkspace) : undefined;
  const relativeBase =
    workspaceKey && isStrictlyInsideNormalized(workspaceKey, candidateKey, sepCode)
      ? normalizedWorkspace
      : matchedRoot;
  const displayPath = candidate.slice(relativeBase.length + 1).replaceAll("\\", "/");
  const lastSep = candidate.lastIndexOf(sep);
  const title = lastSep >= 0 ? candidate.slice(lastSep + 1) : candidate;
  return { file: candidate, root: matchedRoot, title, displayPath };
}
