import { posix, win32 } from "node:path";
import { isForbiddenDocumentSegment, workspaceProject } from "./document-roots.mjs";

// Native Codex cwd may carry the Win32 extended-length prefix. Convert only
// drive paths when comparing workspace registrations, never media destinations.
const drivePath = path => path.replace(/^\\\\\?\\(?=[a-z]:\\)/i, "");
const isWinDrive = path => typeof path === "string" && /^[a-z]:[\\/]/i.test(drivePath(path));
const joinPath = (base, ...rest) => (isWinDrive(base) ? win32 : posix).join(drivePath(base), ...rest);
const normalize = path => win32.normalize(drivePath(path)).replace(/[\\]+$/, "").toLowerCase();
const PREVIEW_SUBDIRS = ["artifacts", "outputs", "var/previews", ".evidence", "docs", "assets", "exports", "review_bundle"];

// Recognize project-nested worktrees (`<project>/.worktrees/<name>`) while
// rejecting traversal, sensitive names, and drive/filesystem roots.
function nestedWorktreeOwner(workspace) {
  const clean = drivePath(workspace);
  const winMode = isWinDrive(clean);
  if (!winMode && (!clean.startsWith("/") || clean.startsWith("//") || clean.includes("\\"))) return undefined;
  const rawParts = clean.replace(winMode ? /^[a-z]:[\\/]/i : /^\//, "").split(/[\\/]/).filter(Boolean);
  if (rawParts.length < 3 || rawParts.some(part => part === "." || part === "..")) return undefined;
  const pathMod = winMode ? win32 : posix;
  const normalized = pathMod.normalize(clean).replace(/[\\/]+$/, "");
  const wtName = pathMod.basename(normalized);
  const wtParent = pathMod.dirname(normalized);
  if (pathMod.basename(wtParent).toLowerCase() !== ".worktrees") return undefined;
  if (isForbiddenDocumentSegment(wtName) || /^(?:appdata|brain)$/i.test(wtName)) return undefined;
  const owner = pathMod.dirname(wtParent);
  if (!owner || owner === wtParent) return undefined;
  return owner;
}

// Only local configuration and native workspace registration can contribute roots.
export function mediaRoots(config, sessionKey, workspace) {
  if (Object.hasOwn(config.richMediaRoots ?? {}, sessionKey)) {
    const declared = config.richMediaRoots[sessionKey];
    return Array.isArray(declared) ? declared.filter(p => typeof p === "string") : [];
  }
  const roots = [];
  if (typeof workspace === "string" && win32.isAbsolute(workspace)) {
    const cleanWorkspace = drivePath(workspace);
    const platform = isWinDrive(cleanWorkspace) ? "win32" : "posix";
    const cwd = normalize(cleanWorkspace);
    const registered = new Map((config.defaultWorkspaces ?? []).map(base => [normalize(base), base]));
    const exact = registered.get(cwd);
    const ownerCandidate = exact ? undefined : nestedWorktreeOwner(cleanWorkspace);
    const registeredOwner = ownerCandidate ? registered.get(normalize(ownerCandidate)) : undefined;
    const projectOwner = ownerCandidate
      ? workspaceProject(config, ownerCandidate, { platform })
      : undefined;
    const matchedOwner = registeredOwner ?? projectOwner;
    const entry = Object.entries(config.toolMediaWorkspaces ?? {}).find(([base, settings]) => {
      const baseKey = normalize(base);
      if (!registered.has(baseKey)) return false;
      if (exact) return cwd === baseKey;
      if (registeredOwner && baseKey === normalize(registeredOwner)) return true;
      const parent = settings?.worktreeParent;
      return typeof parent === "string" && win32.isAbsolute(parent) && win32.dirname(cwd) === normalize(parent);
    });
    const project = workspaceProject(config, workspace, { platform });
    if (exact || entry || project || matchedOwner) {
      const previewBases = exact
        ? [exact]
        : project
          ? [project]
          : [cleanWorkspace, ...(matchedOwner ? [matchedOwner] : entry ? [entry[0]] : [])];
      for (const base of previewBases) {
        roots.push(...PREVIEW_SUBDIRS.map(name => joinPath(base, name)));
      }
      const extra = entry?.[1]?.roots;
      if (Array.isArray(extra)) roots.push(...extra.filter(p => typeof p === "string" && win32.isAbsolute(p)));
    }
  }
  if (config.antigravityBrain && /^antigravity:[a-zA-Z0-9_-]+$/.test(sessionKey)) {
    roots.push(joinPath(config.antigravityBrain, sessionKey.slice("antigravity:".length)));
  }
  return [...new Map(roots.map(path => [normalize(path), path])).values()];
}

/**
 * Resolves allowed media roots for images/videos embedded inside an already-authorized
 * Markdown or HTML document. Preserves explicit empty `[]` per-session disables while
 * merging authorized `documentRoots` with any configured session media roots so HTML
 * reports inside shared or extra document roots (e.g. `Releases/`) resolve local media.
 */
export function documentMediaRoots(config, sessionKey, workspace, docRoots = []) {
  const hasExplicit = Object.hasOwn(config?.richMediaRoots ?? {}, sessionKey);
  if (hasExplicit) {
    const declared = config.richMediaRoots[sessionKey];
    if (!Array.isArray(declared) || declared.length === 0) return [];
  }
  const combined = [...mediaRoots(config ?? {}, sessionKey, workspace)];
  for (const root of Array.isArray(docRoots) ? docRoots : []) {
    if (typeof root === "string" && win32.isAbsolute(root)) {
      combined.push(drivePath(root));
    }
  }
  return [...new Map(combined.map(path => [normalize(path), path])).values()];
}
