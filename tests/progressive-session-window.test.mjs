import { strict as assert } from "node:assert";
import { test } from "node:test";
import { createCoordination } from "../gateway/application/coordination.mjs";

function makeStubPlatform(rows) {
  return {
    id: "codex",
    capabilities: { actions: [] },
    session: {
      async list() { return rows; },
      async describe(id) { return rows.find(r => r.id === "codex:" + id); },
    },
  };
}

test("listPage enforces 21d warm cutoff, slims 8-21d warm rows, keeps 7d hot/pinned/running, and bypasses cutoff on search", async () => {
  const now = Date.UTC(2026, 11, 3, 10, 0, 0);
  const daysAgo = d => new Date(now - d * 86_400_000).toISOString();
  const rows = [
    { id: "codex:hot", agent: "codex", title: "Hot Task", preview: "Recent reply preview", status: "idle", updatedAt: daysAgo(2) },
    { id: "codex:warm", agent: "codex", title: "Warm Task", preview: "Two week old preview", status: "idle", updatedAt: daysAgo(14) },
    { id: "codex:cold", agent: "codex", title: "Ancient Task", preview: "Old preview", status: "idle", updatedAt: daysAgo(35) },
    { id: "codex:cold-running", agent: "codex", title: "Old Running", preview: "Still active", status: "running", updatedAt: daysAgo(40) },
  ];
  const platform = makeStubPlatform(rows);
  const registry = {
    values: () => [platform],
    get: id => (id === "codex" ? platform : undefined),
    parse: key => ({ platform, id: key.slice("codex:".length) }),
  };
  const coord = createCoordination({ registry });
  const hotAfterMs = now - 7 * 86_400_000;
  const updatedAfterMs = now - 21 * 86_400_000;

  const windowed = await coord.listPage("all", 60, {}, undefined, { updatedAfterMs, hotAfterMs });
  assert.deepEqual(windowed.sessions.map(s => s.id), ["codex:hot", "codex:warm", "codex:cold-running"]);
  assert.equal(windowed.olderCount, 1);
  assert.equal(windowed.hasMore, true);
  assert.equal(windowed.sessions.find(s => s.id === "codex:hot").preview, "Recent reply preview");
  const warm = windowed.sessions.find(s => s.id === "codex:warm");
  assert.equal(warm.title, "Warm Task");
  assert.equal(warm.preview, "");
  assert.equal(warm.loadTier, "warm");
  assert.equal(windowed.sessions.find(s => s.id === "codex:cold-running").preview, "Still active");

  // Search bypasses the 21-day cutoff and finds cold sessions
  const searched = await coord.listPage("all", 60, {}, undefined, { q: "Ancient", updatedAfterMs, hotAfterMs });
  assert.deepEqual(searched.sessions.map(s => s.id), ["codex:cold"]);

  // Omitting updatedAfterMs loads full history
  const full = await coord.listPage("all", 60, {}, undefined, {});
  assert.equal(full.sessions.length, 4);
  assert.equal(full.olderCount, undefined);
});
