import { DatabaseSync } from "node:sqlite";
import { clip, iso, message } from "../../shared/common.mjs";
import { field, wire } from "./sqlite-fallback.mjs";

export const questionStep = 132;
export const terminalQuestionStatuses = "3,4,6,7,12";
// SQLite screens out unrelated generic steps before any protobuf parsing in JS.
export const questionCandidate = `step_type=${questionStep} AND length(step_payload)<=4194304
  AND instr(step_payload, X'61736b5f7175657374696f6e')>0`;
const child = (raw, key) => {
  const value = field(raw, key);
  return value instanceof Uint8Array ? value : undefined;
};
const text = value => value instanceof Uint8Array ? Buffer.from(value).toString("utf8") : "";
const string = (raw, key) => text(child(raw, key));

export function belongsToSession(metadata, id) {
  const origin = string(child(metadata, 20), 4);
  return !origin || origin.toLowerCase() === id.toLowerCase();
}

export function isQuestionStep(row, id) {
  try {
    return belongsToSession(row.metadata, id) && string(child(child(row.step_payload, 5), 4), 2) === "ask_question";
  } catch { return false; }
}

function timestamp(metadata, fallback) {
  for (const key of [8, 7, 1]) {
    const stamp = child(metadata, key), seconds = field(stamp, 1);
    if (typeof seconds === "bigint") return iso(new Date(Number(seconds) * 1000 + Number(field(stamp, 2) ?? 0n) / 1e6).toISOString());
  }
  return iso(fallback);
}

export function readQuestionAnswer(row, id, fallback) {
  if (!row || !isQuestionStep(row, id)) return;
  const cancelled = row.status === 6 || row.status === 12;
  if (row.status !== 3 && !cancelled) return;
  try {
    // Native UI response, with the render envelope as a fallback for older exports.
    const reply = child(child(child(row.step_payload, 147), 2), 22) ??
      child(child(child(child(row.step_payload, 140), 2), 6), 2);
    const items = [];
    let remaining = 11000;
    let truncated = false;
    const fit = value => {
      const result = clip(value, remaining);
      remaining -= result.length;
      truncated ||= result !== value;
      return result;
    };
    for (const [tag, question] of wire(reply)) {
      if (tag !== 1 || !(question instanceof Uint8Array)) continue;
      const prompt = string(question, 1);
      if (!prompt.trim()) continue;
      if (items.length >= 32 || remaining <= 0) { truncated = true; break; }
      const options = new Map(), selected = new Set();
      for (const [key, value] of wire(question)) {
        if (key === 2 && value instanceof Uint8Array) options.set(string(value, 1), string(value, 2));
        if (key === 4 && text(value)) selected.add(text(value));
      }
      items.push({
        prompt: fit(prompt),
        mode: options.size === 0 ? "text" : field(question, 3) === 1n ? "multi" : "single",
        selectedLabels: [...selected].map(id => fit(options.get(id) || id)).filter(Boolean),
        writeInText: fit(string(question, 5)),
        skipped: field(question, 6) === 1n,
      });
    }
    if (!cancelled && !items.some(item => item.skipped || item.selectedLabels.length || item.writeInText.trim())) return;
    const lines = cancelled ? ["已取消问答"] : [];
    for (const item of items) {
      lines.push([item.prompt, ...(item.selectedLabels.length ? ["已选：" + item.selectedLabels.join("、")] : []),
        ...(item.writeInText ? ["补充：" + item.writeInText] : []), ...(item.skipped ? ["已跳过"] : [])].join("\n"));
    }
    return { ...message("ag-" + row.idx, "user", lines.join("\n\n"), timestamp(row.metadata, fallback), "final"),
      kind: "question_answer", meta: { questionAnswer: { version: 1, cancelled, items } },
      ...(truncated && { truncated: true }) };
  } catch { return; }
}

export function questionAnswerLookup(resolveNative, id) {
  let opening, db, degraded = false;
  async function prepare() {
    let file;
    try { file = await resolveNative(id); } catch { return; }
    try {
      db = new DatabaseSync(file, { readOnly: true });
      db.exec("PRAGMA busy_timeout=25; PRAGMA temp_store=MEMORY; PRAGMA cache_size=-2000");
      if (db.prepare("SELECT cascade_id FROM trajectory_meta LIMIT 1").get()?.cascade_id !== id) return;
      return db.prepare(`SELECT idx,status,metadata,step_payload FROM steps WHERE idx=? AND ${questionCandidate}
        AND status IN (${terminalQuestionStatuses})`);
    } catch { degraded = true; return; }
  }
  return {
    get degraded() { return degraded; },
    async read(record) {
      try {
        const query = await (opening ??= prepare());
        return readQuestionAnswer(query?.get(record.step_index), id, record.created_at);
      } catch { degraded = true; return; }
    },
    close() { db?.close(); },
  };
}
