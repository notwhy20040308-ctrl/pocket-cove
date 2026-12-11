import assert from "node:assert/strict";
import { once } from "node:events";
import { mkdtemp, writeFile } from "node:fs/promises";
import { createServer } from "node:http";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { test } from "node:test";
import { readConfig } from "../../gateway/config.mjs";
import { codexDesktop } from "../../gateway/adapters/codex/desktop.mjs";
import { creationParameters, parameterCapabilities, parseModelOverrides, resolveModelParameterDefaults,
  validateSessionParameters } from "../../gateway/contracts/session-parameters.mjs";

const invalid = { code: "INVALID_SESSION_PARAMETERS", status: 422 };

test("session parameter bounds, scopes and compaction apply independently of output tokens", () => {
  for (const [key, min, max] of [
    ["contextWindowTokens", 4096, 10_000_000], ["autoCompactTokens", 1024, 10_000_000], ["maxOutputTokens", 1, 1_000_000],
  ]) {
    for (const value of [min, max]) assert.deepEqual(validateSessionParameters({ [key]: value }), { [key]: value });
    for (const value of [min - 1, max + 1, null, true, String(min), min + 0.1, Infinity]) {
      assert.throws(() => validateSessionParameters({ [key]: value }), invalid);
    }
  }
  validateSessionParameters({ contextWindowTokens: 4096, autoCompactTokens: 4096, maxOutputTokens: 1 });
  assert.throws(() => validateSessionParameters({ contextWindowTokens: 4096, autoCompactTokens: 4097 }), invalid);
  assert.throws(() => creationParameters("codex", { maxOutputTokens: 42 }), invalid);
  assert.throws(() => creationParameters("antigravity", { contextWindowTokens: 500000 }), invalid);
  for (const [platform, scopes] of Object.entries({
    codex: ["create_only", "create_only", "unsupported"], aistudio: ["read_only", "unsupported", "session"],
    lumi: ["read_only", "unsupported", "unsupported"], antigravity: ["read_only", "unsupported", "unsupported"],
  })) {
    if (parameterCapabilities[platform]) assert.deepEqual(Object.values(parameterCapabilities[platform]).map(field => field.scope), scopes);
  }
  if (parameterCapabilities.aistudio) assert.equal(parameterCapabilities.aistudio.maxOutputTokens.nativeField, "maxOutputLength");
});

test("gateway configuration validates override keys, bounds and platform support", async () => {
  const dir = await mkdtemp(join(tmpdir(), "model-overrides-"));
  const file = join(dir, "gateway.json");
  const load = async modelOverrides => {
    await writeFile(file, JSON.stringify({ appKey: "session-parameter-test", modelOverrides }));
    return readConfig(file);
  };
  const overrides = { "codex:gpt-6*-astra": { contextWindowTokens: 600000 } };
  assert.deepEqual((await load(overrides)).modelOverrides, overrides);
  for (const value of [null, [], { "invalid:model": {} }, { "codex:": {} }, { "codex:gpt[6]": {} },
    { "codex:*": { contextWindowTokens: 10 } }, { "codex:*": { maxOutputTokens: 1 } },
    { "codex:*": JSON.parse('{"__proto__":1}') }, { "codex:*": { contextWindowTokens: 4096, autoCompactTokens: 4097 } },
  ]) await assert.rejects(load(value), invalid);
});

test("exact overrides win per field over specific and general globs and the built-in Astra window", () => {
  const defaults = resolveModelParameterDefaults;
  for (const model of ["gpt-6-astra", "gpt-6.2-astra", "openai/astra-preview"]) {
    assert.deepEqual(defaults("codex", model), { contextWindowTokens: 500000 });
  }
  assert.deepEqual(defaults("codex", "gpt-6.2-sol"), {});
  assert.deepEqual(defaults("lumi", "gpt-6.2-astra"), {});
  const overrides = parseModelOverrides({
    "codex:gpt-6.2-astra": { contextWindowTokens: 650000 },
    "codex:gpt-6*-astra": { autoCompactTokens: 480000, contextWindowTokens: 600000 },
    "codex:*astra*": { contextWindowTokens: 550000 },
  });
  assert.deepEqual(defaults("codex", "gpt-6.2-astra", overrides), { contextWindowTokens: 650000, autoCompactTokens: 480000 });
  assert.deepEqual(defaults("codex", "gpt-6-astra", overrides), { contextWindowTokens: 600000, autoCompactTokens: 480000 });
});

test("desktop binds creation config to the responding bridge's explicit capability", async t => {
  const root = await mkdtemp(join(tmpdir(), "desktop-config-"));
  let advertised;
  const calls = [];
  const server = createServer(async (req, res) => {
    if (req.url === "/status") return res.end(JSON.stringify({
      initialized: true, canCreate: true, canCreateConfig: advertised, canResumeConfig: advertised,
    }));
    let body = "";
    for await (const chunk of req) body += chunk;
    const { params } = JSON.parse(body);
    calls.push(params);
    if (advertised !== true && "config" in params) return res.writeHead(403).end();
    res.end(JSON.stringify({ result: { thread: { id: "7351bec7-54d8-4fde-8c57-562966d24444" } } }));
  }).listen(0, "127.0.0.1");
  await once(server, "listening");
  t.after(() => { server.closeAllConnections(); server.close(); });
  const controlFile = join(root, "bridge-ready.json"), tokenFile = join(root, "bridge.auth");
  await writeFile(controlFile, JSON.stringify({ port: server.address().port }));
  await writeFile(tokenFile, "a".repeat(64));
  const desktop = codexDesktop({ codexNativeDesktop: { controlFile, tokenFile, sessions: [] } });
  const base = { ephemeral: false, model: "gpt-6.2-astra" };
  const params = { ...base, config: { model_context_window: 500000, model_auto_compact_token_limit: 400000 } };
  for (advertised of [undefined, false, "true", true]) {
    const status = await desktop.lifecycleCapabilities(true);
    assert.equal(status.canCreateConfig, advertised === true);
    assert.equal(status.canResumeConfig, advertised === true);
    assert.ok((await desktop.createThread(params)).thread.id);
    assert.deepEqual(calls.at(-1), advertised === true ? params : base);
  }
  assert.equal(calls.length, 4);
});
