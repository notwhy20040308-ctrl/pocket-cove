import { strict as assert } from "node:assert";
import { mkdir, mkdtemp, writeFile } from "node:fs/promises";
import { join, resolve } from "node:path";
import { test } from "node:test";
import { codexPlatform } from "../gateway/adapters/codex/index.mjs";
import { platformDirectory } from "../gateway/adapters/index.mjs";
import { readConfig } from "../gateway/config.mjs";
import { validatePlatformModule } from "../gateway/contracts/platform-port.mjs";
import { FirstMessage } from "../gateway/contracts/session-commands.mjs";
import { tmpdir } from "node:os";

test("config accepts classic case-insensitive project peers without loosening aliases or routing", async () => {
  const evidence = resolve(process.env.AGENT_POCKET_EVIDENCE ?? tmpdir());
  await mkdir(evidence, { recursive: true });
  const directory = await mkdtemp(join(evidence, "platform-config-"));
  const path = join(directory, "gateway.json");
  const uppercase = "CoDeX:Mixed-Case_0";
  const canonical = "codex:Mixed-Case_0";
  const project = { id: "pilot", name: "隔离项目" };
  const config = { appKey: "project-peers-fixture-key", projectPeers: { [uppercase]: project } };
  await writeFile(path, JSON.stringify({ ...config, customAliases: { [canonical]: "本地别名" } }));
  const loaded = await readConfig(path);
  assert.deepEqual(loaded.projectPeers, { [uppercase]: project });
  assert.deepEqual(loaded.customAliases, { [canonical]: "本地别名" });
  assert.equal(platformDirectory.parse(uppercase, { includeDisabled: true }), undefined);
  await writeFile(path, JSON.stringify({ ...config, customAliases: { [uppercase]: "旧别名" } }));
  await assert.rejects(readConfig(path), /Invalid session alias/);
  await writeFile(path, JSON.stringify({ ...config, projectPeers: { "aistudio:pilot": project } }));
  await assert.rejects(readConfig(path), /Invalid project peer registration/);
});

test("platform startup validates first-message policy and optional usage readers", () => {
  const noop = () => {};
  const session = Object.fromEntries([
    "health", "list", "describe", "page", "changes", "validateCursor", "validateSend", "send", "stop", "interrupt",
    "create", "archive", "unarchive", "rollbackTurn",
  ].map(name => [name, noop]));
  const port = {
    ...codexPlatform, session, close: noop,
    telemetry: { ...codexPlatform.telemetry, read: noop },
  };
  assert.equal(validatePlatformModule(port).capabilities.firstMessage, FirstMessage.AFTER_CREATE);
  assert.doesNotThrow(() => validatePlatformModule({ ...port, usage: undefined }));
  assert.throws(() => validatePlatformModule({ ...port, usage: {} }), /usage\.heatmapMeta/);
  assert.doesNotThrow(() => validatePlatformModule({
    ...port, usage: { ...port.usage, readHeatmap: noop, readRecapEvents: noop },
  }));
  assert.throws(() => validatePlatformModule({
    ...port, capabilities: { ...port.capabilities, firstMessage: undefined },
  }), /capabilities\.firstMessage/);
  assert.throws(() => validatePlatformModule({
    ...port, capabilities: { ...port.capabilities, canCreate: false },
  }), /capabilities\.firstMessage/);
  assert.throws(() => validatePlatformModule({
    ...port, usage: { ...port.usage, readHeatmap: true },
  }), /usage\.readHeatmap/);
  assert.throws(() => validatePlatformModule({
    ...port, usage: { ...port.usage, readRecapEvents: null },
  }), /usage\.readRecapEvents/);
});
