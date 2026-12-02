import {createHash} from "node:crypto";
import {choice, conflict, invalid, projectName, requiredText, stringArray, text} from "./local-ledger-records.mjs";

const editable = ["collecting", "developing", "failed"];

function membership(store, batch, add, remove) {
  const ids = new Set(batch.issue_ids);
  const checks = {...batch.l1_checks};
  for (const id of remove) {
    if (add.includes(id)) invalid("Cannot both add and remove an issue");
    if (!ids.delete(id)) continue;
    delete checks[id];
    store.update("issues", store.get("issues", id), {batch_id:null, status:"open"});
  }
  for (const id of add) {
    if (ids.has(id)) continue;
    const issue = store.get("issues", id);
    if (issue.project !== batch.project || issue.batch_id || issue.status !== "open") {
      conflict("Only open issues in the same project can join this batch");
    }
    ids.add(id);
    store.update("issues", issue, {batch_id:batch.id, status:"in_batch"});
  }
  return store.update("batches", batch, {issue_ids:[...ids], l1_checks:checks});
}

export function createBatch(store, input) {
  const batch = store.create("batches", {
    project:projectName(input.project), title:requiredText(input.title, "title", 512), status:"collecting",
    issue_ids:[], l1_checks:{}, l2_gate:{status:"pending"}, l3_smoke:{status:"pending"}, freeze_round:0,
    operation_id:input.operation_id ?? input.operationId ?? null,
  });
  return membership(store, batch, stringArray(input.issue_ids ?? [], "issue_ids"), []);
}

function requireState(batch, states) {
  if (!states.includes(batch.status)) conflict("This action is unavailable in batch state " + batch.status);
}

function resetFailedChecks(store, batch, input) {
  const ids = stringArray(input.failed_issue_ids ?? [], "failed_issue_ids");
  if (ids.some(id => !batch.issue_ids.includes(id))) invalid("Unknown failed issue in this batch");
  const checks = {...batch.l1_checks};
  for (const id of ids.length ? ids : batch.issue_ids) {
    delete checks[id];
    store.update("issues", store.get("issues", id), {status:"in_batch"});
  }
  return checks;
}

export function batchAction(store, batch, action, input) {
  if (action === "issues") {
    requireState(batch, editable);
    return membership(store, batch, stringArray(input.add ?? [], "add"), stringArray(input.remove ?? [], "remove"));
  }
  if (action === "l1") {
    requireState(batch, editable);
    const id = requiredText(input.issue_id, "issue_id", 128);
    if (!batch.issue_ids.includes(id)) conflict("Issue does not belong to this batch");
    if (typeof input.passed !== "boolean") invalid("Provide the recorded L1 result");
    const summary = requiredText(input.summary, "summary");
    const commit = input.commit ? text(input.commit, "commit") : null;
    const issue = store.get("issues", id);
    store.update("issues", issue, {status:input.passed ? "fixed_unverified" : "in_batch", fixed_commit:commit ?? issue.fixed_commit ?? null});
    return store.update("batches", batch, {status:"developing",
      l1_checks:{...batch.l1_checks, [id]:{passed:input.passed, summary, commit}}});
  }
  if (action === "freeze") {
    requireState(batch, editable);
    if (!batch.issue_ids.length || batch.issue_ids.some(id => !batch.l1_checks[id]?.passed)) {
      conflict("Each issue needs a passing L1 result before freeze");
    }
    const freeze_round = batch.freeze_round + 1;
    const candidate_digest = createHash("sha256").update(JSON.stringify([batch.id, freeze_round, batch.l1_checks])).digest("hex");
    return store.update("batches", batch, {status:"frozen", freeze_round, candidate_digest,
      l2_gate:{status:"pending"}, l3_smoke:{status:"pending"}});
  }
  if (input.freeze_round !== undefined && input.freeze_round !== batch.freeze_round ||
      input.candidate_digest !== undefined && input.candidate_digest !== batch.candidate_digest) {
    conflict("The frozen candidate changed");
  }
  const evidence_ref = input.evidence_ref ? text(input.evidence_ref, "evidence_ref", 8192) : null;
  const passed = choice(input.status, ["pass","fail"], "status") === "pass";
  if (action === "verify") {
    requireState(batch, ["frozen","verifying"]);
    const verdict = input.review_verdict ? text(input.review_verdict, "review_verdict") : null;
    if (passed && verdict && !["approved","pass","passed"].includes(verdict)) conflict("Review did not pass");
    const command = input.command ?? input.verify_command;
    const l2_gate = {status:passed ? "passed" : "failed", review_verdict:verdict, evidence_ref,
      command:command ? text(command, "command") : null};
    if (!passed) return store.update("batches", batch, {status:"failed", l2_gate, l1_checks:resetFailedChecks(store, batch, input)});
    for (const id of batch.issue_ids) store.update("issues", store.get("issues", id), {status:"verified"});
    return store.update("batches", batch, {status:"verifying", l2_gate});
  }
  requireState(batch, ["verifying"]);
  if (batch.l2_gate.status !== "passed") conflict("The batch needs a passing L2 result before release");
  const release_version = requiredText(input.release_version, "release_version", 128);
  if (input.await_acceptance !== undefined && typeof input.await_acceptance !== "boolean") invalid("Invalid await_acceptance");
  const l3_smoke = {status:passed ? "released" : "failed", release_version, evidence_ref};
  if (!passed) return store.update("batches", batch, {status:"failed", l3_smoke, l1_checks:resetFailedChecks(store, batch, input)});
  for (const id of batch.issue_ids) {
    store.update("issues", store.get("issues", id), {status:input.await_acceptance ? "pending_acceptance" : "closed",
      closed_at:input.await_acceptance ? null : store.now});
  }
  return store.update("batches", batch, {status:"released", l3_smoke});
}
