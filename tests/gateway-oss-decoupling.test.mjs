import assert from "node:assert/strict";
import { cp, mkdtemp, readFile, readdir, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join, relative, resolve } from "node:path";
import { once } from "node:events";
import { test } from "node:test";
import { fileURLToPath, pathToFileURL } from "node:url";

const source = fileURLToPath(new URL("../gateway/", import.meta.url));
const privateTrees = new Set(["adapters/lumi", "bff/fridge"]);
const isolatedExtensions = new Set(["adapters/ai-studio", "tools/ai-studio"]);
const fromSource = file => relative(source, file).replaceAll("\\", "/");
const isPrivate = file => [...privateTrees].some(dir => file === dir || file.startsWith(dir + "/"));
const isIsolated = file => isPrivate(file) ||
  [...isolatedExtensions].some(dir => file === dir || file.startsWith(dir + "/")) ||
  file === "tools/setup/ai-studio.mjs";

function violations(name, code) {
  const privateName = /fridge|lumi|ai-?studio|cyberlife/i;
  const modulePaths = /(?:\bfrom\s*|\bimport\s*(?:\(\s*)?|\brequire\s*\(\s*)["'`]([^"'`\n]+)["'`]/g;
  const problems = [];
  for (const [index, line] of code.split(/\r?\n/).entries()) {
    if (privateName.test(line)) problems.push(name + ":" + (index + 1) + " names a private extension");
  }
  for (const [, specifier] of code.matchAll(modulePaths)) {
    if (/(^|[\\/])relay[\\/]/i.test(specifier)) problems.push(name + " imports " + specifier);
  }
  return problems;
}

async function scanCore(directory, root = directory) {
  const problems = [];
  for (const entry of await readdir(directory, { withFileTypes: true })) {
    const file = resolve(directory, entry.name);
    const name = relative(root, file).replaceAll("\\", "/");
    if (isIsolated(name)) continue;
    if (entry.isDirectory()) problems.push(...await scanCore(file, root));
    else if (/\.(?:[cm]?js|[cm]?ts)$/.test(entry.name)) problems.push(...violations(name, await readFile(file, "utf8")));
  }
  return problems;
}

test("gateway core has no private platform, BFF or Relay dependencies", async () => {
  assert.deepEqual(await scanCore(source), []);
});

test("the source gate rejects private names and static Relay dependencies across lines", () => {
  for (const name of ["fridge", "lumi", "aistudio", "ai-studio", "cyberlife"]) {
    assert.equal(violations("bff/synthetic.mjs", 'const provider = "' + name + '";').length, 1, name);
  }
  for (const code of ['import "../../relay/protocol.mjs";', 'export { route }\n  from "../../relay/protocol.mjs";']) {
    assert.equal(violations("contracts/synthetic.mjs", code).length, 1);
  }
  assert.deepEqual(violations("contracts/synthetic.mjs", 'const uploadPath = "/api/attachments/relay";'), []);
});

test("the gateway starts from a copy with only the public platform and BFF modules", async t => {
  const dir = await mkdtemp(join(tmpdir(), "agentpocket-oss-"));
  let gateway;
  t.after(async () => {
    await gateway?.close();
    await rm(dir, { recursive: true, force: true });
  });
  await cp(source, join(dir, "gateway"), {
    recursive: true,
    filter: filename => !isPrivate(fromSource(filename)),
  });
  const load = name => import(pathToFileURL(join(dir, "gateway", name)));
  const { readConfig } = await load("config.mjs");
  const { createGateway } = await load("create-gateway.mjs");
  const appKey = "oss-smoke-fixture-key";
  const configFile = join(dir, "gateway.json");
  await writeFile(configFile, JSON.stringify({ appKey, codexHome: join(dir, "codex"),
    antigravityBrain: join(dir, "brain"), antigravityUsageSnapshot: null }));
  const config = await readConfig(configFile);
  gateway = await createGateway({ ...config, codexHome: join(dir, "codex"), codexNativeDesktop: undefined });
  await once(gateway.server.listen(0, "127.0.0.1"), "listening");
  const get = async path => {
    const response = await fetch(`http://127.0.0.1:${gateway.server.address().port}${path}`, {
      headers: { "X-Pocket-App-Key": appKey },
    });
    assert.equal(response.status, 200, path);
    return response.json();
  };
  const expected = ["codex", "antigravity", "aistudio"];
  assert.deepEqual(gateway.registry.catalog().map(item => item.id), expected);
  const health = await get("/api/health");
  assert.equal(health.ok, true);
  assert.deepEqual((await get("/api/agents/platforms")).platforms.map(item => item.id), expected);
  assert.equal((await get("/api/agents/sessions")).sessions.length, 0);
  const { permitted } = await load("contracts/mobile-routes.mjs");
  assert.equal(permitted("GET", "/api/ext/fridge/v1/snapshot"), false);
  assert.equal(permitted("POST", "/api/ext/fridge/v1/commands"), false);
});
