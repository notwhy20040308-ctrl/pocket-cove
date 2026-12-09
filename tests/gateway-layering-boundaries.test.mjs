import { tmpdir } from "node:os";
import assert from "node:assert/strict";
import { mkdir, mkdtemp, readFile, readdir } from "node:fs/promises";
import { dirname, join, relative, resolve } from "node:path";
import { test } from "node:test";
import { fileURLToPath } from "node:url";
import { createPlatforms, platformDeclarations } from "../gateway/adapters/index.mjs";
import { message } from "../gateway/shared/common.mjs";
import { validatePlatformModule } from "../gateway/contracts/platform-port.mjs";

const gateway = fileURLToPath(new URL("../gateway/", import.meta.url));
const protectedLayers = ["http", "application", "storage", "recap", "shared"];
const adapterImports = /["'`](?:\.\.?\/)+adapters(?:\/|["'`])/;
const concreteNames = /codex|antigravity|aistudio|ai-studio/i;

async function modulesIn(directory) {
  const entries = await readdir(directory, { withFileTypes: true });
  const entriesByFile = await Promise.all(entries.map(entry => {
    const file = join(directory, entry.name);
    return entry.isDirectory() ? modulesIn(file) : file.endsWith(".mjs") ? [file] : [];
  }));
  return entriesByFile.flat();
}

test("gateway generic layers do not name platforms or import adapters", async () => {
  const files = [
    ...(await Promise.all(protectedLayers.map(layer => modulesIn(join(gateway, layer))))).flat(),
    ...["mobile-routes", "transport-contract", "rich-media-source", "platform-descriptor"]
      .map(name => join(gateway, "contracts", name + ".mjs")),
  ].sort();
  assert(files.length > protectedLayers.length, "the guard must pick up the working gateway modules");
  const leaks = [];
  for (const file of files) {
    const name = relative(gateway, file).replaceAll("\\", "/");
    const source = await readFile(file, "utf8");
    const lines = source.split(/\r?\n/);
    for (const [index, line] of lines.entries()) {
      if (concreteNames.test(line) || adapterImports.test(line)) leaks.push(name + ":" + (index + 1) + " " + line.trim());
    }
  }
  assert.deepEqual(leaks, []);
});

test("mobile ingress and session dispatch import the shared route registry", async () => {
  await Promise.all([
    ["http/session-routes.mjs", "matchSessionPath"],
    ["http/mobile-transport.mjs", "resolveMobileOperation"],
  ].map(async ([file, binding]) => {
    const source = await readFile(resolve(gateway, file), "utf8");
    const registryImports = [...source.matchAll(/(?:import|export)\s*{([^}]+)}\s*from\s*["'][^"']*\/mobile-routes\.mjs["']/g)];
    assert(registryImports.some(([, names]) => new RegExp("\\b" + binding + "\\b").test(names)), file + " must import " + binding);
  }));
  for (const file of ["http/session-routes.mjs", "contracts/transport-contract.mjs", "http/mobile-transport.mjs"]) {
    const source = await readFile(join(gateway, file), "utf8");
    assert.doesNotMatch(source, /\/api\/agents\/sessions|\\\/api\\\/agents\\\/sessions/, file + " must use the registered session routes");
  }
});

test("all registered platforms meet the same startup contract", async t => {
  const directory = process.env.AGENT_POCKET_EVIDENCE ?? join(tmpdir(), "agent-pocket-evidence");
  await mkdir(directory, { recursive: true });
  const stateDir = await mkdtemp(join(directory, "platform-boundaries-"));
  const registry = createPlatforms({
    stateDir,
    appKey: "isolated-boundary-test",
    codexExe: process.execPath,
    codexHome: stateDir,
    antigravityBrain: stateDir,
    antigravityUsageSnapshot: null,
    aiStudio: {
      browserKey: "synthetic-browser-key-for-local-fixture",
      sessions: [{ url: "https://aistudio.google.com/prompts/boundary-fixture" }],
    },
  }, {});
  t.after(() => registry.close());

  const modules = registry.values();
  assert.deepEqual(modules.map(item => item.id), platformDeclarations.map(item => item.id));
  assert.equal(modules.length, 2);
  for (const module of modules) {
    assert.equal(validatePlatformModule(module), module);
    assert.throws(() => validatePlatformModule({ ...module, session: { ...module.session, page: undefined } }), /session\.page/);
  }

  assert.equal(registry.isValidSessionId("codex:fixture-session", "workEvidence"), true);
  assert.equal(registry.isValidSessionId("antigravity:fixture-session", "workEvidence"), true);
  assert.equal(registry.parse("unknown:fixture"), undefined);
});

test("message metadata preserves the legacy shape and respects its UTF-8 budget", () => {
  const base = { id: "fixture", role: "assistant", text: "reply", createdAt: "2026-11-26T10:00:00Z", status: "final" };
  const emit = meta => message(base.id, base.role, base.text, base.createdAt, base.status, meta);
  assert.deepEqual(emit(), base);
  assert.deepEqual(emit({ signal: "已完成", count: 0 }), { ...base, meta: { signal: "已完成", count: 0 } });
  assert.deepEqual(emit({ label: "文".repeat(90) }), base);
  const cyclic = {};
  cyclic.self = cyclic;
  assert.deepEqual(emit(cyclic), base);
});


test("Agent control startup cannot load mobile services or project integration", async () => {
  const forbidden = /^(?:bff\/|mobile\/|integrations\/|recap\/|adapters\/apm\/|storage\/(?:app-releases|notifications|work-changes)\.mjs$|http\/workbench-routes\.mjs$)/;
  const seen = new Set();
  const stack = new Set();
  async function walk(file, enforceControl) {
    const key = relative(gateway, file).replaceAll("\\", "/");
    assert(!stack.has(key), "gateway import cycle: " + [...stack, key].join(" -> "));
    if (enforceControl) assert(!forbidden.test(key), "unexpected Agent control dependency: " + key);
    if (seen.has(key)) return;
    seen.add(key);
    stack.add(key);
    const source = await readFile(file, "utf8");
    for (const dep of source.matchAll(/(?:^\s*(?:import|export)\s+(?:[^;]*?\s+from\s+)?|\bimport\(\s*)["'](\.{1,2}\/[^"'\n]+)["']/gm)) {
      await walk(resolve(dirname(file), dep[1]), enforceControl);
    }
    stack.delete(key);
  }
  await walk(resolve(gateway, "create-agent-control.mjs"), true);
  assert(seen.has("http/server.mjs"));
  assert(seen.has("core/platform-registry.mjs"));
  seen.clear();
  await walk(resolve(gateway, "main.mjs"), false);
  assert(seen.has("bff/routes.mjs"));
  assert(seen.has("bff/project-timeline.mjs"));
  assert(seen.has("bff/apm/project-routes.mjs"));
  assert(seen.has("bff/recap-routes.mjs"));
  assert(seen.has("recap/routes.mjs"));
});
