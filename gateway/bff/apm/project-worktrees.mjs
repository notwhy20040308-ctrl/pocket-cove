import { execFile } from "node:child_process";
import { existsSync, readdirSync, readFileSync, statSync } from "node:fs";
import { dirname, join, resolve } from "node:path";
import { promisify } from "node:util";
import { containsWorkspace, realWorkspace, workspaceKey } from "../../shared/workspace-path.mjs";

const exec = promisify(execFile);
const git = async (cwd, ...args) => (await exec("git", ["-C", cwd, ...args], {
  timeout: 2000, windowsHide: true, encoding: "utf8",
})).stdout;

export function projectRoots(project) {
  return Array.isArray(project.workspaceRoots) ? project.workspaceRoots : [project.workspace].filter(Boolean);
}

function repository(path) {
  for (let dir = path; dir; dir = workspaceKey(dirname(dir))) {
    if (existsSync(join(dir, ".git"))) return dir;
    if (dir === workspaceKey(dirname(dir))) break;
  }
}

function readGitPath(dir, file) {
  return resolve(dir, readFileSync(join(dir, file), "utf8").trimEnd());
}

function registeredTreeCommon(tree) {
  try {
    const marker = join(tree, ".git");
    const pointer = /^gitdir: (.+)$/.exec(readFileSync(marker, "utf8").trimEnd());
    if (!pointer) return;
    const admin = resolve(tree, pointer[1]);
    if (realWorkspace(readGitPath(admin, "gitdir")) === realWorkspace(marker)) {
      return realWorkspace(readGitPath(admin, "commondir"));
    }
  } catch { return undefined; }
}

function stamp(path) {
  const stat = statSync(path, { throwIfNoEntry: false });
  return stat?.mtimeMs ?? 0;
}

function conventionalRoots(checkout, marker) {
  const common = workspaceKey(marker);
  if (realWorkspace(marker) !== common || !existsSync(join(marker, "HEAD")) ||
      existsSync(join(marker, "commondir"))) return;
  const config = readFileSync(join(marker, "config"), "utf8");
  if (/\[\s*include|^\s*(?:worktree\b|bare\b(?![ \t]*=[ \t]*false[ \t]*\r?$))/im.test(config)) return;
  const worktrees = join(marker, "worktrees");
  const names = existsSync(worktrees) ? readdirSync(worktrees).sort() : [];
  const linked = names.flatMap(name => {
    try {
      const tree = realWorkspace(dirname(readGitPath(join(worktrees, name), "gitdir")));
      return tree && registeredTreeCommon(tree) === common ? [tree] : [];
    } catch { return []; }
  });
  return { common, main: checkout, linked };
}

async function linkedRoots(checkout) {
  if (registeredTreeCommon(checkout)) return;
  try {
    const local = conventionalRoots(checkout, join(checkout, ".git"));
    if (local) return local;
  } catch {}
  const common = realWorkspace((await git(checkout, "rev-parse", "--path-format=absolute", "--git-common-dir")).trimEnd());
  if (!common) return;
  const listing = await git(checkout, "worktree", "list", "--porcelain", "-z");
  const records = listing.split("\0\0").filter(Boolean).map(record => record.split("\0"));
  if (!records.length || records[0].includes("bare")) return;
  const location = record => realWorkspace(record[0]?.startsWith("worktree ") && record[0].slice(9));
  const main = location(records[0]);
  if (!main || main !== checkout) return;
  const linked = records.slice(1).filter(record => !record.some(field => /^prunable(?: |$)/.test(field)))
    .map(location).filter(Boolean);
  return { common, main, linked };
}

function longest(roots, key, source) {
  let length = -1;
  let winner;
  for (const [root, id] of roots) {
    if (root.length < length || !containsWorkspace(root, key)) continue;
    if (root.length > length) {
      length = root.length;
      winner = id;
    } else if (winner !== id) winner = null;
  }
  if (length >= 0) return winner ? { projectId: winner, projectSource: source }
    : { projectId: null, projectSource: "unassigned", projectReason: "root_conflict" };
}

export function createWorktreeIndex() {
  const cache = new Map();
  async function inventory(repo) {
    const old = cache.get(repo);
    // Git updates the administrative directory when linked checkouts are added or removed.
    const signature = common => [stamp(join(repo, ".git")), common && stamp(join(common, "worktrees"))].join(":");
    if (old && old.until > Date.now() && old.signature === signature(old.common)) return old.read;
    const entry = { until: Date.now() + 5000, signature: signature(), common: undefined };
    entry.read = linkedRoots(repo).then(record => {
      entry.common = record?.common;
      entry.signature = signature(entry.common);
      return record;
    }).catch(() => undefined);
    cache.set(repo, entry);
    return entry.read;
  }

  return async projects => {
    const roots = projects.flatMap(project => projectRoots(project).map(root => [realWorkspace(root), project.id]))
      .filter(([root]) => root);
    const repos = new Map();
    const owners = new Map();
    for (const [root, id] of roots) {
      const repo = repository(root);
      owners.set(root, repo);
      if (!repo) continue;
      if (!repos.has(repo)) repos.set(repo, []);
      repos.get(repo).push([root, id]);
    }
    for (const key of cache.keys()) if (!repos.has(key)) cache.delete(key);
    const records = await Promise.all([...repos.keys()].map(repo => inventory(repo).catch(() => undefined)));
    const trees = new Map();
    for (const record of records.filter(Boolean)) {
      for (const tree of record.linked) trees.set(tree, record);
    }
    return {
      signature: [roots, [...trees].map(([tree, record]) => [tree, record.main])],
      resolve(workspace) {
        const key = realWorkspace(workspace);
        if (key) {
          const repo = repository(key);
          const record = trees.get(repo);
          if (record && registeredTreeCommon(repo) === record.common) {
            const mapped = record.main + key.slice(repo.length);
            const found = longest(repos.get(record.main), mapped, "worktree_git_root");
            if (found) return found;
          }
          const eligible = roots.filter(([root]) => !owners.get(root) || owners.get(root) === repo);
          const found = longest(eligible, key, "cwd_prefix");
          if (found) return found;
        }
        return { projectId: null, projectSource: "unassigned", projectReason: workspace ? "unregistered_path" : "missing_workspace" };
      },
    };
  };
}
