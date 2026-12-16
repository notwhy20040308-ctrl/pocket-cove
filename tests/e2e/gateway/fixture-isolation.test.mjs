import { strict as assert } from "node:assert";
import { createServer } from "node:http";
import { writeFile } from "node:fs/promises";
import { join } from "node:path";
import { test } from "node:test";
import { antigravityTrajectorySource } from "../../../gateway/adapters/antigravity/trajectory-source.mjs";
import { fixture } from "./fixture.mjs";

test("gateway fixtures resolve only their own usage cache across restarts", async t => {
  let source;
  // Observe the actual gateway options without starting an indexer on an unverified path.
  const run = await fixture(t, {}, config => {
    source = antigravityTrajectorySource(config);
    const server = createServer(), runtimeServer = createServer();
    return { server, runtimeServer, close() { server.close(); runtimeServer.close(); } };
  });
  const local = join(run.root, "trajectory_usage_cache.json");
  await writeFile(local, JSON.stringify({ synthetic: {} }));
  for (const path of [source.defaultFile, source.telemetryFile]) {
    assert.ok(path === local, "usage source escaped the temporary gateway");
    assert.deepEqual((await source.read(path, 1024)).entries, { synthetic: {} });
  }
  await run.close();
  await run.start({ antigravityUsageSnapshot: null });
  assert.equal(source.defaultFile, undefined);
  assert.equal(source.telemetryFile, undefined);
});
