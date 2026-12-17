import assert from "node:assert/strict";
import { mkdir, mkdtemp, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { test } from "node:test";
import { discoverModules } from "../gateway/shared/discover-modules.mjs";

test("discoverModules loads external overlay modules and resolves base gateway imports", async t => {
  const overlayRoot = await mkdtemp(join(tmpdir(), "pocket-overlay-test-"));
  const prevOverlay = process.env.AGENT_POCKET_OVERLAY_DIR;
  t.after(async () => {
    if (prevOverlay === undefined) delete process.env.AGENT_POCKET_OVERLAY_DIR;
    else process.env.AGENT_POCKET_OVERLAY_DIR = prevOverlay;
    await rm(overlayRoot, { recursive: true, force: true });
  });

  const pluginDir = join(overlayRoot, "gateway", "bff", "synthetic-ext");
  await mkdir(pluginDir, { recursive: true });
  await writeFile(join(pluginDir, "local-helper.mjs"), 'export const label = "overlay-local";\n', "utf8");
  await writeFile(
    join(pluginDir, "extension.mjs"),
    [
      'import { message } from "../../shared/common.mjs";',
      'import { label } from "./local-helper.mjs";',
      "export const extension = { label, build: () => message('1', 'assistant', 'ok', '2026-01-01T00:00:00Z', 'final') };",
      "",
    ].join("\n"),
    "utf8",
  );

  const bffUrl = new URL("../gateway/bff/", import.meta.url);
  delete process.env.AGENT_POCKET_OVERLAY_DIR;
  const baseUrls = discoverModules(bffUrl, "extension.mjs");
  assert.equal(baseUrls.some(url => url.href.includes("synthetic-ext")), false);

  process.env.AGENT_POCKET_OVERLAY_DIR = overlayRoot;
  const overlayUrls = discoverModules(bffUrl, "extension.mjs");
  const matched = overlayUrls.find(url => url.href.includes("synthetic-ext/extension.mjs"));
  assert.ok(matched, "expected synthetic overlay extension to be discovered");

  const loaded = await import(matched.href);
  assert.equal(loaded.extension.label, "overlay-local");
  assert.equal(loaded.extension.build().text, "ok");
});
