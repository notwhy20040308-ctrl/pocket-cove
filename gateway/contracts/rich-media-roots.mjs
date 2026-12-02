import { posix, win32 } from "node:path";

const sensitiveMediaSegment = /^(?:\.git.*|\.ssh|\.aws|\.codex|\.system_generated|windows|programdata|gateway-runtime|credentials?|secrets?|tokens?|certificates?|private|transcripts?|logs?|backups?|config|configs|database|databases)(?:[._-].*)?$/i;

export function isSensitiveMediaSegment(part) {
  return typeof part !== "string" || !part || sensitiveMediaSegment.test(part);
}

export function allowedPosixMediaRoot(file, root, session) {
  const rel = posix.relative(root, file);
  if (!rel || rel === "." || rel === ".." || rel.startsWith("../") || posix.isAbsolute(rel)) return false;
  const rootParts = root.split("/").filter(Boolean);
  if (rootParts.length < 2) return false;
  const parts = file.split("/").filter(Boolean).map(p => p.toLowerCase());
  const brainIdx = parts.indexOf("brain");
  if (brainIdx >= 0) {
    return rootParts.length >= brainIdx + 2 && typeof session === "string" &&
      session.toLowerCase() === "antigravity:" + parts[brainIdx + 1];
  }
  if (parts.includes("appdata")) return false;
  const names = rootParts.map(p => p.toLowerCase());
  return names.includes("artifacts") || names.includes("outputs") ||
    (names.length >= 2 && names[names.length - 2] === "var" && names[names.length - 1] === "previews");
}

// Native Codex cwd may carry the Win32 extended-length prefix. Convert only
// drive paths when comparing workspace registrations, never media destinations.
const drivePath = path => path.replace(/^\\\\\?\\(?=[a-z]:\\)/i, "");
const isPosixAbsolute = path => typeof path === "string" && path.startsWith("/") && !path.startsWith("//") && !path.includes("\\");
const isWinAbsolute = path => typeof path === "string" && (/^[a-z]:[\\/]/i.test(path) || /^\\\\\?\\[a-z]:\\/i.test(path));
const isAbsolutePath = path => isWinAbsolute(path) || isPosixAbsolute(path);
const normalize = path => isPosixAbsolute(path)
  ? posix.normalize(path).replace(/\/+$/, "")
  : win32.normalize(drivePath(path)).replace(/[\\]+$/, "").toLowerCase();
const joinPath = (base, ...parts) => isPosixAbsolute(base) ? posix.join(base, ...parts) : win32.join(base, ...parts);
const dirPath = path => isPosixAbsolute(path) ? posix.dirname(path) : win32.dirname(path);

// Only local configuration and native workspace registration can contribute roots.
export function mediaRoots(config, sessionKey, workspace) {
  if (Object.hasOwn(config.richMediaRoots ?? {}, sessionKey)) {
    const declared = config.richMediaRoots[sessionKey];
    return Array.isArray(declared) ? declared.filter(p => typeof p === "string") : [];
  }
  const roots = [];
  if (typeof workspace === "string" && isAbsolutePath(workspace)) {
    const cwd = normalize(workspace);
    const registered = new Map((config.defaultWorkspaces ?? []).map(base => [normalize(base), base]));
    const exact = registered.get(cwd);
    const entry = Object.entries(config.toolMediaWorkspaces ?? {}).find(([base, settings]) => {
      if (!registered.has(normalize(base))) return false;
      if (exact) return cwd === normalize(base);
      const parent = settings?.worktreeParent;
      return typeof parent === "string" && isAbsolutePath(parent) && dirPath(cwd) === normalize(parent);
    });
    if (exact || entry) {
      const baseDir = isPosixAbsolute(exact ?? workspace) ? (exact ?? workspace) : drivePath(exact ?? workspace);
      roots.push(...["artifacts", "outputs", "var/previews"].map(name => joinPath(baseDir, name)));
      const extra = entry?.[1]?.roots;
      if (Array.isArray(extra)) roots.push(...extra.filter(p => isAbsolutePath(p)));
    }
  }
  if (config.antigravityBrain && /^antigravity:[a-zA-Z0-9_-]+$/.test(sessionKey)) {
    roots.push(joinPath(config.antigravityBrain, sessionKey.slice("antigravity:".length)));
  }
  return [...new Map(roots.map(path => [normalize(path), path])).values()];
}
