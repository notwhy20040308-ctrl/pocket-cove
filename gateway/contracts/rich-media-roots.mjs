import { posix, win32 } from "node:path";
import { workspaceProject } from "./document-roots.mjs";

// Native Codex cwd may carry the Win32 extended-length prefix. Convert only
// drive paths when comparing workspace registrations, never media destinations.
const drivePath = path => path.replace(/^\\\\\?\\(?=[a-z]:\\)/i, "");
const isWinDrive = path => typeof path === "string" && /^[a-z]:[\\/]/i.test(drivePath(path));
const joinPath = (base, ...rest) => (isWinDrive(base) ? win32 : posix).join(drivePath(base), ...rest);
const normalize = path => win32.normalize(drivePath(path)).replace(/[\\]+$/, "").toLowerCase();

// Only local configuration and native workspace registration can contribute roots.
export function mediaRoots(config, sessionKey, workspace) {
  if (Object.hasOwn(config.richMediaRoots ?? {}, sessionKey)) {
    const declared = config.richMediaRoots[sessionKey];
    return Array.isArray(declared) ? declared.filter(p => typeof p === "string") : [];
  }
  const roots = [];
  if (typeof workspace === "string" && win32.isAbsolute(workspace)) {
    const cwd = normalize(workspace);
    const registered = new Map((config.defaultWorkspaces ?? []).map(base => [normalize(base), base]));
    const exact = registered.get(cwd);
    const entry = Object.entries(config.toolMediaWorkspaces ?? {}).find(([base, settings]) => {
      if (!registered.has(normalize(base))) return false;
      if (exact) return cwd === normalize(base);
      const parent = settings?.worktreeParent;
      return typeof parent === "string" && win32.isAbsolute(parent) && win32.dirname(cwd) === normalize(parent);
    });
    const project = workspaceProject(config, workspace, {platform: isWinDrive(workspace) ? "win32" : "posix"});
    if (exact || entry || project) {
      roots.push(...["artifacts", "outputs", "var/previews", ".evidence", "docs", "assets"].map(name => joinPath(exact ?? project ?? workspace, name)));
      const extra = entry?.[1]?.roots;
      if (Array.isArray(extra)) roots.push(...extra.filter(p => typeof p === "string" && win32.isAbsolute(p)));
    }
  }
  if (config.antigravityBrain && /^antigravity:[a-zA-Z0-9_-]+$/.test(sessionKey)) {
    roots.push(joinPath(config.antigravityBrain, sessionKey.slice("antigravity:".length)));
  }
  return [...new Map(roots.map(path => [normalize(path), path])).values()];
}
