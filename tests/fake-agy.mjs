import { appendFile, mkdir, writeFile } from "node:fs/promises";
import { join } from "node:path";

const [brainDir, logFile, ...args] = process.argv.slice(2);
const pIndex = args.indexOf("-p");
const prompt = pIndex >= 0 ? args[pIndex + 1] : "";
const cIndex = args.indexOf("--conversation");
const existingId = cIndex >= 0 ? args[cIndex + 1] : "";
const conversationId = existingId || ("ag-created-" + Date.now() + "-fixture");

await appendFile(logFile, JSON.stringify({ conversationId, prompt, cwd: process.cwd(), args }) + "\n");

const dir = join(brainDir, conversationId, ".system_generated", "logs");
await mkdir(dir, { recursive: true });
const transcript = join(dir, "transcript.jsonl");
const nowIso = new Date().toISOString();
const entry = JSON.stringify({
  source: "USER_EXPLICIT",
  type: "USER_INPUT",
  status: "DONE",
  created_at: nowIso,
  step_index: existingId ? 20 : 1,
  content: prompt,
}) + "\n";

if (existingId) {
  await appendFile(transcript, entry, "utf8");
} else {
  await writeFile(transcript, entry, "utf8");
}

console.log(JSON.stringify({ event: "init", conversation_id: conversationId }));
console.log(JSON.stringify({ event: "result", status: "ok", conversation_id: conversationId }));
