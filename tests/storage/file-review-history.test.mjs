import { test } from "node:test";
import assert from "node:assert/strict";
import { reviewObservations } from "../../gateway/storage/review-observations.mjs";
import { fileReview } from "../../gateway/application/file-review.mjs";

test("tool changes retain distinct occurrences in operation order, bound old bytes and reauthorize the origin", async t => {
  let now = 100;
  const store = reviewObservations(":memory:",{ clock:()=>now, maxBytes:5, maxEvents:4, ttl:15 });
  t.after(store.close);
  const items = new Map(), revoked = new Set();
  const api = fileReview({ gatewayId:"test", key:"synthetic", storage:store, grant: async source => {
    if (revoked.has(source.key)) throw Object.assign(new Error("revoked"),{status:403});
    const {text, at} = items.get(source.key);
    return { file:"/fixture/project/file.md", evidence:at, sourceTime:at,
      payload:{ok:true,diff:text,truncated:false,sessionId:source.key} };
  } });
  function source(id) { return {key:id,view:"activity",activityId:"edit",childId:"0"}; }
  function call(id,mode,extra={}) { return api.read(source(id), new URLSearchParams({review:mode,...extra})); }
  items.set("codex:later",{text:"A",at:900});
  items.set("antigravity:earlier",{text:"A",at:100});
  const late = (await call("codex:later","meta")).review;
  const early = (await call("antigravity:earlier","meta")).review;
  assert.equal(late.contentId,early.contentId);
  assert.notEqual(late.eventId,early.eventId);
  assert.deepEqual((await call("codex:later","history")).events.map(e=>e.eventId),[late.eventId,early.eventId]);
  revoked.add("antigravity:earlier");
  assert.deepEqual((await call("codex:later","history")).events.map(e=>e.eventId),[late.eventId]);
  await assert.rejects(call("codex:later","body",{event:early.eventId,contentId:early.contentId}),e=>e.status===410);
  revoked.clear();
  now++;
  items.set("codex:new",{text:"NEW!", at:1000});
  await call("codex:new","meta");
  now++;
  items.set("codex:large",{text:"12345",at:1200});
  await call("codex:large","meta");
  assert.equal(store.text(late.contentId),undefined);
  now += 20;
  assert.equal(store.event(late.eventId,late.fileId),undefined);
});

test("reviewObservations scopes readBodyForFile strictly to fileId and returns most recent distinct previousObservation", (t) => {
  let now = 1000;
  const store = reviewObservations(":memory:", { clock: () => now, maxBytes: 1024 * 1024, maxEvents: 32, ttl: 60_000 });
  t.after(store.close);

  const e1 = store.record({
    fileId: "file-a",
    originId: "orig-a",
    locator: { key: "codex:s1", view: "document", messageId: "m1", refIndex: 0 },
    digest: "1".repeat(64),
    text: "alpha-v1\n",
    meta: { contentSha256: "a1" },
    version: "v1",
  });
  now += 10;
  const e2 = store.record({
    fileId: "file-a",
    originId: "orig-a-2",
    locator: { key: "antigravity:s2", view: "document", messageId: "m2", refIndex: 0 },
    digest: "1".repeat(64),
    text: "alpha-v1\n",
    meta: { contentSha256: "a1" },
    version: "v1b",
  });
  now += 10;
  const e3 = store.record({
    fileId: "file-a",
    originId: "orig-a",
    locator: { key: "codex:s1", view: "document", messageId: "m1", refIndex: 0 },
    digest: "2".repeat(64),
    text: "alpha-v2\n",
    meta: { contentSha256: "a2" },
    version: "v2",
  });
  now += 10;
  store.record({
    fileId: "file-b",
    originId: "orig-b",
    locator: { key: "codex:s1", view: "document", messageId: "m1", refIndex: 1 },
    digest: "3".repeat(64),
    text: "beta-v1\n",
    meta: { contentSha256: "b1" },
    version: "vb1",
  });

  // Same digest earlier observation is skipped; distinct earlier observation is returned.
  assert.equal(store.previousObservation("file-a", e1.id), undefined);
  assert.equal(store.previousObservation("file-a", e2.id), undefined);
  assert.deepEqual(store.previousObservation("file-a", e3.id), {
    eventId: e2.id,
    contentId: "1".repeat(64),
    contentSha256: "a1",
    at: 1010,
  });

  // readBodyForFile allows same fileId and strictly rejects cross-file contentId.
  assert.equal(store.readBodyForFile("file-a", "1".repeat(64))?.text, "alpha-v1\n");
  assert.equal(store.readBodyForFile("file-a", "3".repeat(64)), undefined);
  assert.equal(store.readBodyForFile("file-b", "1".repeat(64)), undefined);

  // Expired observations are no longer returned.
  now += 70_000;
  assert.equal(store.readBodyForFile("file-a", "1".repeat(64)), undefined);
  assert.equal(store.previousObservation("file-a", e3.id), undefined);
});
