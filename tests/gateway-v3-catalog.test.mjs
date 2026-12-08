import assert from "node:assert/strict";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import test from "node:test";
import { permitted } from "../gateway/contracts/mobile-routes.mjs";
import { createV3CatalogStore, scanV3Catalog } from "../gateway/http/v3-catalog-store.mjs";

const VALID_FRAG = `#version 300 es
precision mediump float;
out vec4 fragColor;
void main() { fragColor = vec4(0.8, 0.7, 0.6, 1.0); }
`;

test("mobile route allowlist permits GET /api/app/v3/catalog and rejects POST", () => {
  assert.equal(permitted("GET", "/api/app/v3/catalog"), true);
  assert.equal(permitted("POST", "/api/app/v3/catalog"), false);
});

test("scanV3Catalog loads repo starter v3 themes (GLES3 .frag) and DivKit home block", () => {
  const starterDir = path.resolve("theme-kit/v3");
  const { catalog, etag } = scanV3Catalog(starterDir);
  assert.equal(catalog.schemaVersion, 3);
  assert.ok(etag.startsWith('"') && etag.endsWith('"'));
  assert.deepEqual(
    catalog.themes.map((t) => t.id),
    ["brushed-titanium", "ceramic-ivory"],
  );
  assert.ok(catalog.themes[0].shaders.backdropFrag.startsWith("#version 300 es"));
  assert.ok(catalog.themes[0].shaders.surfaceFrag.startsWith("#version 300 es"));
  assert.ok(catalog.themes[1].shaders.backdropFrag.startsWith("#version 300 es"));
  assert.equal(catalog.blocks.length, 1);
  assert.equal(catalog.blocks[0].slot, "home");
  assert.equal(catalog.blocks[0].card.log_id, "agentpocket_home_v3");
});

test("createV3CatalogStore live-watches add, edit (.frag & .div.json), and delete with zero APK rebuild", async () => {
  const tmp = fs.mkdtempSync(path.join(os.tmpdir(), "ap-v3-catalog-"));
  const store = createV3CatalogStore(tmp, { debounceMs: 25 });
  const events = [];
  store.on("change", (snap) => events.push(snap.catalog));
  store.startWatch();

  try {
    const waitNext = (prevCount) =>
      new Promise((resolve, reject) => {
        const deadline = Date.now() + 2500;
        const tick = () => {
          if (events.length > prevCount) return resolve(events[events.length - 1]);
          if (Date.now() > deadline) return reject(new Error("Timed out waiting for catalog change event"));
          setTimeout(tick, 20);
        };
        tick();
      });

    // 1. ADD new material theme folder dynamically
    const themeDir = path.join(tmp, "themes", "anodized-jade");
    fs.mkdirSync(themeDir, { recursive: true });
    fs.writeFileSync(
      path.join(themeDir, "theme.json"),
      JSON.stringify({ id: "anodized-jade", displayName: "阳极翡翠", version: "1.0.0", day: { accent: "#2D8A68" } }),
    );
    fs.writeFileSync(path.join(themeDir, "backdrop.frag"), VALID_FRAG);
    const afterAdd = await waitNext(0);
    assert.deepEqual(afterAdd.themes.map((t) => t.id), ["anodized-jade"]);
    assert.ok(afterAdd.themes[0].shaders.backdropFrag.includes("0.8, 0.7, 0.6"));

    // 2. EDIT .frag shader + ADD DivKit block
    const countBeforeEdit = events.length;
    fs.writeFileSync(path.join(themeDir, "backdrop.frag"), VALID_FRAG.replace("0.8, 0.7, 0.6", "0.2, 0.9, 0.5"));
    fs.writeFileSync(
      path.join(tmp, "blocks", "home.div.json"),
      JSON.stringify({ id: "home-v3", slot: "home", version: "1.0.0", card: { log_id: "home_live", states: [] } }),
    );
    const afterEdit = await waitNext(countBeforeEdit);
    assert.ok(afterEdit.themes[0].shaders.backdropFrag.includes("0.2, 0.9, 0.5"));
    assert.equal(afterEdit.blocks.length, 1);
    assert.equal(afterEdit.blocks[0].card.log_id, "home_live");

    // 3. DELETE theme folder dynamically
    const countBeforeDelete = events.length;
    fs.rmSync(themeDir, { recursive: true, force: true });
    const afterDelete = await waitNext(countBeforeDelete);
    assert.deepEqual(afterDelete.themes, []);
  } finally {
    store.close();
    fs.rmSync(tmp, { recursive: true, force: true });
  }
});
