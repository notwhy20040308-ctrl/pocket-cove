import assert from "node:assert/strict";
import test from "node:test";
import { setTimeout as delay } from "node:timers/promises";
import { fixture, id, path } from "./fixture.mjs";

test("a blocked or failed project lookup does not swallow history, and fresh metadata recovers", { timeout: 15000 }, async t => {
  const opts = { usageIndexMode: "legacy", readIndexMode: "legacy" };
  const f = await fixture(t, opts);
  await f.close();
  const { projectContext } = await f.start(opts);
  const original = projectContext.snapshot;
  const hold = Promise.withResolvers();
  const entered = Promise.withResolvers();
  const read = async () => {
    const res = await f.fetcher(path("codex:" + id) + "?limit=2");
    assert.equal(res.status, 200);
    const page = await res.json();
    assert.equal(page.messages.length, 2);
    assert.equal(page.session.id, "codex:" + id);
    return page.session;
  };
  const baseline = await read();
  assert.ok(baseline.projectRevision);
  projectContext.snapshot = () => { entered.resolve(); return hold.promise; };
  let partial;
  try {
    const request = read();
    await entered.promise;
    partial = await Promise.race([request, delay(1500, null, { ref: false })]);
  } finally {
    hold.resolve(await original.call(projectContext));
  }
  assert.ok(partial, "history waited for project state");
  assert.equal(partial.projectMetadataPending, true);
  assert.equal(partial.projectRevision, undefined);
  projectContext.snapshot = async () => { throw new Error("APM unavailable"); };
  assert.equal((await read()).projectMetadataPending, true);
  projectContext.snapshot = original;
  const recovered = await read();
  assert.equal(recovered.projectRevision, baseline.projectRevision);
  assert.equal(recovered.projectMetadataPending, undefined);
});
