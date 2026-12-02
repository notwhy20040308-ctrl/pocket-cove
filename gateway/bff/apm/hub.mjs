import {existsSync, writeFileSync} from "node:fs";
import {join} from "node:path";
import {openLocalLedger} from "./local-ledger.mjs";
import {apmServiceProjectSource, hasApmConnection, readApmConnection} from "./project-source.mjs";
import {hubStatus} from "../../contracts/workbench-hub.mjs";
import {readWorkbenchResponse} from "./workbench-proxy.mjs";
import {HttpError} from "../../shared/common.mjs";

const unavailable = {available:false, projects:[], tasks:[], bindings:[]};

export function workbenchHub(config) {
  const external = hasApmConnection(config);
  const filename = join(config.stateDir, "workbench-local.sqlite");
  const marker = join(config.stateDir, "workbench-local.enabled");
  let ledger;
  const configured = () => external || existsSync(marker);
  function local(create = false) {
    if (!ledger) {
      if (!create && !existsSync(filename)) throw Error("Ledger missing");
      ledger = openLocalLedger(filename);
    }
    return ledger;
  }
  function snapshot() {
    if (!configured()) return unavailable;
    try { return local().snapshot(); } catch { return unavailable; }
  }
  const projectState = external ? apmServiceProjectSource(config.apmConnectionFile) : {
    snapshot, cached:snapshot, close() { ledger?.close(); ledger = undefined; }
  };
  async function status(gatewayId, enable = false) {
    const mode = external ? "external" : "local";
    if (!configured() && !enable) return hubStatus(gatewayId, mode, "disabled");
    try {
      if (external) {
        const {origin,headers} = await readApmConnection(config.apmConnectionFile);
        const res = await fetch(origin + "/api/issues?limit=1", {headers,redirect:"error",signal:AbortSignal.timeout(3000)});
        if (!res.ok) { await res.body?.cancel(); throw Error("Upstream unavailable"); }
        const page = await readWorkbenchResponse(res);
        if (page?.ok !== true || !Array.isArray(page.items ?? page.issues)) throw Error("Invalid issue list");
      } else {
        const first = !configured();
        const db = local(enable && first);
        db.check();
        const page = db.handle("GET","/api/issues?limit=1");
        if (page.status !== 200 || page.body.ok !== true || !Array.isArray(page.body.items ?? page.body.issues)) {
          throw Error("Cannot read issues");
        }
        if (first) writeFileSync(marker, "1\n", {mode:0o600});
      }
      return hubStatus(gatewayId, mode, "ready");
    } catch {
      return hubStatus(gatewayId, mode, "unavailable");
    }
  }
  function handleLocal(method, path, input) {
    if (external || !configured()) throw new HttpError(503, "APM_DISABLED", "请在设置中开启工程中枢");
    try { return local().handle(method,path,input); }
    catch (error) {
      if (error instanceof HttpError) throw error;
      throw new HttpError(503, "HUB_STORAGE_UNAVAILABLE", "工程中枢账本暂时不可用");
    }
  }
  return {external, configured, projectState, status, handleLocal};
}
