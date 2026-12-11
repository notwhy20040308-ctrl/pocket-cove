import assert from "node:assert/strict";
import { mkdir, writeFile, unlink } from "node:fs/promises";
import { join } from "node:path";
import test from "node:test";
import { fixture, id, path, subscribe } from "./fixture.mjs";

test("an open chat sees native task creation and removal, and re-entry gets the same schedule", { timeout: 20000 }, async t => {
  const f = await fixture(t);
  const chat = "codex:" + id;
  const status = path(chat, "status");
  const snapshot = async () => (await (await f.fetcher(status + "?include=scheduledTasks")).json()).scheduledTasks;
  assert.equal((await (await f.fetcher(status)).json()).scheduledTasks, undefined);
  const empty = { availability: "available", tasks: [] };
  assert.deepEqual(await snapshot(), empty);
  const stream = await subscribe(f.fetcher, path(chat, "stream"));
  try {
    assert.deepEqual((await stream.next("scheduledTasks")).data, empty);
    const folder = join(f.root, "codex", "automations", "demo");
    await mkdir(folder, { recursive: true });
    const file = join(folder, "automation.toml");
    await writeFile(file, [
      'id = "demo"', 'name = "Example check"', 'kind = "heartbeat"', 'status = "ACTIVE"',
      'rrule = "FREQ=MINUTELY;INTERVAL=20"', 'prompt = "private instructions"', 'target_thread_id = "' + id + '"',
    ].join("\n"));
    const visible = { availability: "available", tasks: [
      { id: "demo", name: "Example check", state: "active", cadence: { unit: "minute", interval: 20 } },
    ] };
    assert.deepEqual((await stream.next("scheduledTasks")).data, visible);
    assert.deepEqual(await snapshot(), visible);
    await unlink(file);
    assert.deepEqual((await stream.next("scheduledTasks")).data, empty);
  } finally { stream.close(); }
});
