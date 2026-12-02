import {DatabaseSync} from "node:sqlite";

// filename belongs to the calling gateway's stateDir. No network service is required.
export function openLocalLedger(filename) {
  const db = new DatabaseSync(filename);
  return {
    check() { db.prepare("SELECT 1").get(); },
    // handle(method, upstreamPathIncludingQuery, parsedJson) -> {status, body}
    handle() { return {status:501, body:{ok:false, code:"UNSUPPORTED"}}; },
    // Native project context contract, including all collections even on an empty ledger.
    snapshot() { return {available:true, projects:[], tasks:[], bindings:[]}; },
    close() { db.close(); },
  };
}
