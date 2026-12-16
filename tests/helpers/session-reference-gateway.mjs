import { mkdir, mkdtemp, writeFile } from "node:fs/promises";
import { join } from "node:path";
import { once } from "node:events";
import { DatabaseSync } from "node:sqlite";
import { createGateway } from "../../gateway/create-gateway.mjs";

export async function referenceGateway({ root, source, target, text, messageId = "reply", port = 0, writable = false }) {
  await mkdir(root, { recursive: true });
  const home = await mkdtemp(join(root, "reference-"));
  await mkdir(join(home, "sessions"));
  await mkdir(join(home, "brain"));
  const db = new DatabaseSync(join(home, "state_5.sqlite"));
  db.exec("CREATE TABLE threads(id TEXT PRIMARY KEY,title TEXT,rollout_path TEXT,updated_at INT,preview TEXT,archived INT,cwd TEXT)");
  const add = db.prepare("INSERT INTO threads VALUES(?,?,?,?,?,0,?)");
  const now = new Date().toISOString();
  const record = (id, role, value) => JSON.stringify({ type: "response_item", timestamp: now, payload: {
    type: "message", id, role, ...(role === "assistant" && { phase: "final_answer", status: "completed" }),
    content: [{ type: role === "user" ? "input_text" : "output_text", text: value }]
  } }) + "\n";
  try {
    for (const [id, title, body] of [[source, "引用验收原会话", text], [target, "引用验收目标会话", "已打开目标会话"]]) {
      const path = join(home, "sessions", id + ".jsonl");
      add.run(id, title, path, Math.floor(Date.now()/1000), title, home);
      await writeFile(path, record("input-" + id, "user", "查看会话引用") +
        record(id === source ? messageId : "target-answer", "assistant", body));
    }
  } finally { db.close(); }
  await writeFile(join(home, "session_index.jsonl"), JSON.stringify({ id: target, thread_name: "引用验收目标会话" }) + "\n");
  const appKey = "p1gp-isolated-qa";
  const host = await createGateway({ appKey, stateDir: join(home, "state"), codexHome: home,
    ...(writable && { codexBridge: { sessions: new Set([source, target]), url: "http://127.0.0.1:1" } }),
    antigravityBrain: join(home, "brain"), antigravityUsageSnapshot: null, usageHeatmapPrewarm: false,
    streamWindowMs: 50 });
  host.server.listen(port, "127.0.0.1");
  await once(host.server, "listening");
  const origin = "http://127.0.0.1:" + host.server.address().port;
  const get = (path, options = {}) => fetch(origin + path, { ...options, headers: { "X-Pocket-App-Key": appKey, ...options.headers } });
  return { host, get, home, file: join(home, "sessions", source + ".jsonl"), record };
}
