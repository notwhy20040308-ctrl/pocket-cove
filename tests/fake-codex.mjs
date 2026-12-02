import { appendFile, mkdir, writeFile } from "node:fs/promises";
import { join } from "node:path";
import { randomUUID } from "node:crypto";
import { createInterface } from "node:readline";
import { DatabaseSync } from "node:sqlite";

const [file, ...args] = process.argv.slice(2);
const appServerAt = args.indexOf("app-server");
const action = appServerAt >= 0 ? "app-server" : args[0];
const arguments_ = args.slice(1);

if (action === "app-server") {
  const codexHome = process.env.CODEX_HOME;
  const respond = (id, result) => process.stdout.write(JSON.stringify({ id, result }) + "\n");
  const fail = (id, message) => process.stdout.write(JSON.stringify({ id, error: { code: -32000, message } }) + "\n");

  const rl = createInterface({ input: process.stdin });
  rl.on("line", async (line) => {
    let req;
    try { req = JSON.parse(line); } catch { return; }
    if (req.id === undefined) return;
    try {
      if (req.method === "initialize") {
        respond(req.id, { userAgent: "fake-codex/0.1" });
      } else if (req.method === "thread/start") {
        await appendFile(file + ".thread-starts.jsonl", JSON.stringify(req.params) + "\n");
        const threadId = "codex-created-" + randomUUID();
        const sessionsDir = join(codexHome, "sessions");
        await mkdir(sessionsDir, { recursive: true });
        const rolloutPath = join(sessionsDir, threadId + ".jsonl");
        await writeFile(rolloutPath, "", "utf8");
        const db = new DatabaseSync(join(codexHome, "state_5.sqlite"));
        const nowSec = Math.floor(Date.now() / 1000);
        const hasCwd = db.prepare("PRAGMA table_info(threads)").all().some(({ name }) => name === "cwd");
        if (hasCwd) {
          db.prepare("INSERT INTO threads(id,title,rollout_path,updated_at,updated_at_ms,preview,archived,cwd) VALUES(?,?,?,?,?,?,?,?)")
            .run(threadId, "", rolloutPath, nowSec, Date.now(), "", 0, req.params?.cwd ?? "");
        } else {
          db.prepare("INSERT INTO threads(id,title,rollout_path,updated_at,updated_at_ms,preview,archived) VALUES(?,?,?,?,?,?,?)")
            .run(threadId, "", rolloutPath, nowSec, Date.now(), "", 0);
        }
        db.close();
        respond(req.id, { thread: { id: threadId, cwd: req.params?.cwd ?? "", model: req.params?.model ?? "gpt-6.2" } });
      } else if (req.method === "thread/name/set") {
        const db = new DatabaseSync(join(codexHome, "state_5.sqlite"));
        db.prepare("UPDATE threads SET title=? WHERE id=?").run(req.params.name, req.params.threadId);
        db.close();
        respond(req.id, {});
      } else if (req.method === "thread/resume") {
        respond(req.id, {});
      } else if (req.method === "thread/queue/add") {
        const { threadId, input } = req.params;
        await appendFile(file, JSON.stringify({ id: threadId, text: input[0].text }) + "\n");
        respond(req.id, { queuedSubmission: { id: "fixture-queued" } });
      } else if (req.method === "thread/queue/start") {
        respond(req.id, { turn: { id: "fixture-turn" } });
      } else if (req.method === "thread/read") {
        respond(req.id, { thread: { id: req.params.threadId, status: { type: "idle" } } });
      } else if (req.method === "thread/queue/list") {
        respond(req.id, { data: [] });
      } else if (req.method === "thread/archive") {
        const db = new DatabaseSync(join(codexHome, "state_5.sqlite"));
        db.prepare("UPDATE threads SET archived=1 WHERE id=?").run(req.params.threadId);
        db.close();
        respond(req.id, {});
      } else if (req.method === "thread/unarchive") {
        const db = new DatabaseSync(join(codexHome, "state_5.sqlite"));
        db.prepare("UPDATE threads SET archived=0 WHERE id=?").run(req.params.threadId);
        db.close();
        respond(req.id, {});
      } else {
        fail(req.id, "unsupported method: " + req.method);
      }
    } catch (error) {
      fail(req.id, error.message);
    }
  });
} else {
  if (action !== "queue") process.exit(2);
  if (arguments_.includes("--help")) process.exit(0);
  const id = arguments_[arguments_.indexOf("--thread") + 1];
  const text = arguments_.find((value) => value.startsWith("--message="))?.slice(10);
  if (!id || !text || arguments_.includes("--resume")) process.exit(3);
  await appendFile(file, JSON.stringify({ id, text }) + "\n");
  // A lost receipt after persistence exercises queue recovery in the HTTP integration test.
  console.log(text.endsWith("\nHead input") ? "Queued message; receipt unavailable" : "Queued message fixture-queued for thread " + id + ".");
}
