export class LedgerError extends Error {
  constructor(status, code, message) {
    super(message);
    this.status = status;
    this.code = code;
  }
}

export function invalid(message) {
  throw new LedgerError(422, "INVALID_LEDGER_INPUT", message);
}

export function conflict(message) {
  throw new LedgerError(409, "LEDGER_CONFLICT", message);
}

export function text(value, field, max = 2048) {
  if (typeof value !== "string" || value.length > max || value.includes("\0")) invalid("Invalid " + field);
  return value.trim();
}

export function requiredText(value, field, max) {
  const result = text(value, field, max);
  if (!result) invalid("Missing " + field);
  return result;
}

export function choice(value, options, field) {
  if (!options.includes(value)) invalid("Invalid " + field);
  return value;
}

export function stringArray(value, field, maxItems = 128) {
  if (!Array.isArray(value) || value.length > maxItems) invalid("Invalid " + field);
  return [...new Set(value.map(v => requiredText(v, field, 128)))];
}

export function projectName(value) {
  return value === undefined || value === null || value === "" ? "local" : requiredText(value, "project", 128);
}

const issueStatuses = ["open", "pending_acceptance", "closed", "wontfix"];
const ideaStatuses = ["inbox", "exploring", "planned", "pending_acceptance", "shipped", "parked"];
const severities = ["p0", "p1", "p2"];
const closed = status => status === "closed" || status === "wontfix";

function issueFields(input) {
  const values = {};
  if ("title" in input) values.title = requiredText(input.title, "title", 512);
  if ("description" in input) values.description = text(input.description, "description", 65536);
  if ("severity" in input) values.severity = choice(input.severity, severities, "severity");
  if ("status" in input) values.status = choice(input.status, issueStatuses, "status");
  for (const field of ["module", "source_ref", "evidence_ref", "fixed_commit",
    "coordinator_session_id", "coordinator_label", "assignee_session_id", "assignee_label"]) {
    if (field in input) values[field] = input[field] == null ? null : text(input[field], field, field === "evidence_ref" ? 8192 : 2048);
  }
  if ("dispatch_state" in input) values.dispatch_state = choice(input.dispatch_state,
    ["unassigned", "pending_pickup", "assigned", "in_progress"], "dispatch_state");
  if ("notify_coordinator" in input && typeof input.notify_coordinator !== "boolean") invalid("Invalid notify_coordinator");
  return values;
}

export function createIssue(store, input) {
  const fields = issueFields(input);
  if (!fields.title) invalid("Missing title");
  return store.create("issues", {
    project:projectName(input.project), status:"open", severity:"p1", description:"", module:"",
    batch_id:null, reopen_count:0, closed_at:closed(fields.status) ? store.now : null,
    dispatch_state:fields.assignee_session_id ? "assigned" : "unassigned",
    ...fields,
    // Notification is an optional preference, not a delivery receipt.
    notify_coordinator:input.notify_coordinator === true,
    operation_id:input.operation_id ?? input.operationId ?? null,
  });
}

export function patchIssue(store, issue, input) {
  const fields = issueFields(input);
  if (issue.batch_id && input.status && input.status !== issue.status && !["closed","pending_acceptance","wontfix"].includes(issue.status)) {
    conflict("Change the active batch before changing this issue's status");
  }
  if (fields.status && fields.status !== issue.status) {
    fields.closed_at = closed(fields.status) ? store.now : null;
    if (closed(issue.status) && !closed(fields.status)) fields.reopen_count = issue.reopen_count + 1;
    if (fields.status === "open" && issue.batch_id) fields.batch_id = null;
  }
  if ("notify_coordinator" in input) fields.notify_coordinator = input.notify_coordinator;
  return store.update("issues", issue, fields);
}

export function ideaFields(input) {
  const values = {};
  if ("title" in input) values.title = requiredText(input.title, "title", 512);
  if ("notes" in input) values.notes = text(input.notes, "notes", 65536);
  if ("tags" in input) values.tags = stringArray(input.tags, "tags", 64);
  if ("status" in input) values.status = choice(input.status, ideaStatuses, "status");
  if ("source_ref" in input) values.source_ref = input.source_ref === null ? null : text(input.source_ref, "source_ref");
  return values;
}

export function createIdea(store, input) {
  const fields = ideaFields(input);
  if (!fields.title) invalid("Missing title");
  return store.create("ideas", {
    project:projectName(input.project), status:"inbox", notes:"", tags:[], promoted_to:null,
    ...fields, operation_id:input.operation_id ?? input.operationId ?? null,
  });
}

export function promote(store, idea, input) {
  if (input.target !== undefined && input.target !== "issue") invalid("Only promotion to an issue is supported");
  if (idea.promoted_to) throw new LedgerError(409, "already_promoted", "This idea already has an issue");
  const issue = createIssue(store, {
    project:idea.project, title:idea.title, description:idea.notes, severity:input.severity ?? "p1", source_ref:idea.id,
  });
  return {issue, idea:store.update("ideas", idea, {promoted_to:issue.id, status:"planned"})};
}
