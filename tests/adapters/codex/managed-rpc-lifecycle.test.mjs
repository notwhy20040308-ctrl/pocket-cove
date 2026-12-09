import assert from "node:assert/strict";
import { mkdtemp, readFile, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { setTimeout as delay } from "node:timers/promises";
import { test } from "node:test";
import { codexRpc } from "../../../gateway/adapters/codex/rpc.mjs";

test("closing an isolated Codex RPC during retirement prevents waiting reads from starting a new writer", { timeout: 6000 }, async t => {
  const home = await mkdtemp(join(tmpdir(), "codex-managed-retire-"));
  const script = join(home, "app-server.mjs");
  const starts = join(home, "starts.txt");
  const draining = join(home, "draining.txt");
  await writeFile(script, `
    import { appendFileSync, writeFileSync } from "node:fs";
    import { createInterface } from "node:readline";
    const [starts, draining] = process.argv.slice(2);
    appendFileSync(starts, process.pid + "\\n");
    const lines = createInterface({ input: process.stdin });
    lines.on("line", line => {
      const { id, method } = JSON.parse(line);
      if (id === undefined) return;
      const result = method === "thread/read" ? { thread: { status: { type: "idle" } } }
        : method === "thread/queue/list" ? { data: [] } : {};
      console.log(JSON.stringify({ id, result }));
    });
    lines.on("close", () => {
      writeFileSync(draining, String(process.pid));
      setTimeout(() => process.exit(0), 4000);
    });
  `);
  const rpc = codexRpc({ codexHome: home, codexManagedInstance: true, codexExe: process.execPath,
    codexCliArgs: [script, starts, draining] });
  t.after(async () => {
    rpc.close();
    await rm(home, { recursive: true, force: true, maxRetries: 5, retryDelay: 50 });
  });
  await rpc.withWriter(async (writer, retain) => {
    retain("fixture");
    await writer.call("fixture/ack", { threadId: "fixture" });
  });
  let pid;
  for (let i = 0; i < 15 && !pid; i++) {
    pid = Number(await readFile(draining, "utf8").catch(() => ""));
    if (!pid) await delay(100);
  }
  assert.ok(pid, "the original process must reach drain before close");
  const blockedRead = rpc.call("thread/read", { threadId: "fixture" });
  rpc.close();
  const [outcome] = await Promise.allSettled([blockedRead]);
  const launched = (await readFile(starts, "utf8")).trim().split("\n").map(Number);
  t.diagnostic(JSON.stringify({ waitingRead: outcome.status, processStarts: launched.length }));
  assert.equal(outcome.status, "rejected");
  assert.match(outcome.reason.message, /connection closed/);
  assert.throws(() => process.kill(pid, 0), { code: "ESRCH" });
  assert.deepEqual(launched, [pid]);
});
