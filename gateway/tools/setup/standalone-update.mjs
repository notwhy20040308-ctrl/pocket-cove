import { execFileSync, spawn } from "node:child_process";
import { access, mkdir, mkdtemp, readFile, unlink } from "node:fs/promises";
import { join, resolve, dirname, basename } from "node:path";
import { setTimeout as sleep } from "node:timers/promises";
import { DatabaseSync } from "node:sqlite";
import { stopRunningGateway } from "./up.mjs";

// Local maintenance for a standalone public checkout. No network listener or
// desktop dependency. The caller supplies a commit already present in the repo.
async function marker(config) {
  try {
    return JSON.parse(await readFile(join(config.stateDir, "control.json"), "utf8"));
  } catch { return null; }
}

function exec(file, args, cwd) {
  return execFileSync(file, args, {
    cwd, timeout: 45000, windowsHide: true, encoding:"utf8", stdio:["ignore","pipe","pipe"],
    env:{...process.env, GIT_NO_LAZY_FETCH:"1", GIT_TERMINAL_PROMPT:"0"},
  }).trim();
}

async function busy(config) {
  const path = join(config.stateDir, "operations.sqlite");
  try { await access(path); } catch (e) { if (e.code==="ENOENT") return false; throw e; }
  const db = new DatabaseSync(path,{readOnly:true});
  try {
    return !!db.prepare("SELECT 1 FROM operations WHERE phase IN ('dispatching','prepared') OR outcome IN ('accepted','queued','uncertain') LIMIT 1").get();
  } finally { db.close(); }
}

async function stage(repo, commit, releases) {
  await mkdir(releases, { recursive:true });
  const slot = await mkdtemp(join(releases, commit + "-"));
  const tar = join(slot,"gateway.tar");
  const required = ["gateway","config","package.json","relay","themes","AGENTBUS.cmd"];
  const paths = exec("git",["ls-tree","--name-only",commit,"--",...required],repo).split(/\r?\n/);
  if (!paths.includes("gateway")) throw Error("missing_gateway");
  exec("git",["archive","--format=tar","--output="+tar,commit,"--",...paths],repo);
  try { exec("tar",["-xf","gateway.tar"],slot); }
  finally { await unlink(tar); }
  const entry = join(slot,"gateway","main.mjs");
  exec(process.execPath, ["--check",entry],slot);
  return entry;
}

function alive(pid) {
  try { process.kill(pid,0); return true; } catch (e) { return e.code !== "ESRCH"; }
}

async function stop(config, owner) {
  if (!Number.isInteger(owner?.pid) || owner.pid < 1 || owner.port !== config.port || !owner.token) return false;
  const live = await marker(config);
  if (live?.pid !== owner.pid || live.token !== owner.token) return false;
  // The normal startup helper's polling timers are unref'd. This CLI must stay
  // alive through both port release and process exit.
  const keeper = setInterval(() => {}, 1000);
  try {
    const result = await stopRunningGateway({port:config.port, controlToken:owner.token, appKey:config.appKey, timeoutMs:8000});
    if (!result.stopped) return false;
    const end = Date.now()+6000;
    while (alive(owner.pid) && Date.now()<end) await sleep(100);
    return !alive(owner.pid);
  } finally { clearInterval(keeper); }
}

async function launch(entry, config, expectedVersion, inspect) {
  const env = {...process.env, AGENT_POCKET_CONFIG:config.configFile, AGENT_POCKET_PORT:String(config.port)};
  delete env.AGENT_POCKET_SETUP_TOKEN;
  const child = spawn(process.execPath, [entry], {
    env, cwd:dirname(dirname(entry)), detached:true, windowsHide:true, stdio:"ignore",
  });
  let exited = false;
  child.once("error",()=>{ exited=true; });
  child.once("exit",()=>{ exited=true; });
  child.unref();
  const deadline = Date.now()+15000;
  while (!exited && Date.now()<deadline) {
    await sleep(120);
    const owner = await marker(config);
    if (!child.pid || owner?.pid !== child.pid) continue;
    const health = await inspect().catch(()=>null);
    if (health?.state === "ready" && !exited) {
      return {ok:health.version===expectedVersion,owner,health};
    }
  }
  const last = await marker(config);
  return {ok:false, owner:child.pid && last?.pid===child.pid ? last : null, exited};
}

export async function recoverStandalone({repo, config, version, inspect}) {
  const current = await marker(config);
  if (current && (!Number.isInteger(current.pid) || current.pid <= 0 || alive(current.pid))) {
    return {status:"instance_still_present"};
  }
  const entry = resolve(repo, "gateway", "main.mjs");
  await access(entry);
  const result = await launch(entry, config, version, inspect);
  return {status:result.ok ? "recovered" : "recovery_unconfirmed"};
}

export async function updateStandalone({repo,config,git,gateway,version,inspect,checkout}) {
  const original = await marker(config);
  if (!original?.entry || original.mode!=="combined" || original.port!==config.port) {
    return {status:"launch_method_unknown"};
  }
  const releases = join(config.stateDir,"standalone-releases");
  const entry = resolve(original.entry);
  const previousSlot = dirname(dirname(entry));
  const fromCheckout = entry===resolve(repo,"gateway","main.mjs");
  const fromSlot = dirname(previousSlot)===releases && basename(previousSlot).startsWith(git.head+"-") &&
    entry===join(previousSlot,"gateway","main.mjs");
  if (!fromCheckout && !fromSlot) return {status:"unmanaged_instance"};
  await access(entry);
  if (await busy(config)) return {status:"operations_pending"};
  let staged;
  try { staged = await stage(repo,git.target,releases); }
  catch { return {status:"stage_failed"}; }
  const clean = () => {
    const check = checkout();
    return check.head===git.head && check.worktree==="clean" && check.target===git.target;
  };
  if (!clean()) return {status:"checkout_changed"};
  if (await busy(config)) return {status:"operations_pending"};
  if (!await stop(config,original)) return {status:"stop_unconfirmed"};
  let candidate;
  let failure = "candidate_not_ready";
  try {
    candidate = await launch(staged,config,version,inspect);
    if (candidate.ok) {
      failure = "checkout_changed";
      if (clean()) {
        failure = "fast_forward_failed";
        exec("git",["merge","--ff-only",git.target],repo);
        const current = checkout();
        if (current.head===git.target) {
          return {status:"updated",previous:git.head,version:candidate.health.version};
        }
      }
    }
  } catch { /* Recover using the prior entry only when ownership is clear. */ }
  if (candidate?.owner && !await stop(config,candidate.owner)) return {status:"rollback_unconfirmed",failure};
  if (!candidate?.owner && !candidate?.exited) return {status:"rollback_unconfirmed",failure};
  if (fromCheckout && !clean()) return {status:"rollback_unconfirmed",failure};
  const recovery = await launch(entry,config,gateway.version,inspect).catch(()=>null);
  return {status:recovery?.ok ? "rolled_back" : "rollback_unconfirmed",failure};
}
