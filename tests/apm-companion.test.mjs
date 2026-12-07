import assert from "node:assert/strict";
import { existsSync } from "node:fs";
import { mkdtemp, readFile, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import test from "node:test";
import { argumentsFor, profileFor, provision } from "../packages/apm/up.mjs";

test("packages/apm/up.mjs wires apmConnectionFile and --local cleanly clears it", async (t) => {
  const dir = await mkdtemp(join(tmpdir(), "pocket-apm-up-"));
  t.after(async () => rm(dir, { recursive: true, force: true }));

  const configPath = join(dir, "gateway.json");
  await writeFile(configPath, JSON.stringify({ host: "0.0.0.0", port: 8899, appKey: "secret-app-key" }));

  let spawned = null;
  let healthChecked = null;
  const profile = await provision(configPath, { port: 18766 }, {
    health: async () => false,
    spawnService: (prof, port) => {
      spawned = { ledger: prof.ledger, connection: prof.connection, port };
      return { pid: 43210, exitCode: null };
    },
    ready: async (url) => {
      healthChecked = url;
    },
  });

  assert.equal(spawned.port, 18766);
  assert.equal(healthChecked, "http://127.0.0.1:18766");
  assert.ok(existsSync(profile.connection));
  assert.ok(existsSync(profile.pidFile));

  const updated = JSON.parse(await readFile(configPath, "utf8"));
  assert.match(updated.apmConnectionFile, /^local[/\\]pocket-cove-apm-[0-9a-f]{16}[/\\]ledger[/\\]connection\.json$/);
  const connJson = JSON.parse(await readFile(profile.connection, "utf8"));
  assert.equal(connJson.url, "http://127.0.0.1:18766");
  assert.match(connJson.token, /^[0-9a-f]{64}$/);

  let stoppedPidFile = null;
  await provision(configPath, { stop: true }, {
    stopProcess: (pidFile) => {
      stoppedPidFile = pidFile;
    },
  });
  assert.equal(stoppedPidFile, profile.pidFile);
  const disabled = JSON.parse(await readFile(configPath, "utf8"));
  assert.equal(disabled.apmConnectionFile, null);
});

test("packages/apm/up.mjs refuses to overwrite an existing different external APM connection", async (t) => {
  const dir = await mkdtemp(join(tmpdir(), "pocket-apm-conflict-"));
  t.after(async () => rm(dir, { recursive: true, force: true }));

  const configPath = join(dir, "gateway.json");
  await writeFile(
    configPath,
    JSON.stringify({ appKey: "secret-app-key", apmConnectionFile: "local/other-hub/connection.json" }),
  );
  await assert.rejects(() => provision(configPath), /another APM connection/);
  assert.equal(profileFor(configPath).config.endsWith("gateway.json"), true);
  assert.deepEqual(argumentsFor(["--config", configPath, "--port", "8766", "--local"]).stop, true);
});
