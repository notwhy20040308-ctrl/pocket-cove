import assert from "node:assert/strict";
import { mkdtemp, readFile, rm, writeFile } from "node:fs/promises";
import { createServer } from "node:http";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { after, before, test } from "node:test";
import { architectureRoutes } from "../gateway/bff/architecture-routes.mjs";
import { createGateway } from "../gateway/create-gateway.mjs";
import { permitted } from "../gateway/contracts/mobile-routes.mjs";

const maxFrame = 256 * 1024;
const source = new URL("../docs/architecture/", import.meta.url);
const manifest = JSON.parse(await readFile(new URL("manifest.json", source), "utf8"));
const path = "/api/workbench/architecture";
const query = path + "?project=agent-pocket";
const headers = { "x-pocket-app-key": "isolated-architecture-key" };
let directory, gateway, origin;

async function listen(server) {
  await new Promise(resolve => server.listen(0, "127.0.0.1", resolve));
  return "http://127.0.0.1:" + server.address().port;
}

before(async () => {
  directory = await mkdtemp(join(tmpdir(), "architecture-api-"));
  gateway = await createGateway({
    stateDir: directory, recapDirectory: directory, appKey: headers["x-pocket-app-key"],
    codexHome: directory, antigravityBrain: directory, antigravityUsageSnapshot: null,
  });
  origin = await listen(gateway.server);
});

after(async () => {
  await gateway?.close();
  if (directory) await rm(directory, { recursive: true, force: true });
});

test("directory preserves manifest metadata and applies each audience", async () => {
  for (const audience of [undefined, "all", "human", "agent"]) {
    const response = await fetch(origin + query + (audience ? "&audience=" + audience : ""), { headers });
    assert.equal(response.status, 200);
    const sections = manifest.sections.filter(s =>
      !audience || audience === "all" || s.audience === "both" || s.audience === audience);
    assert.deepEqual(await response.json(), { ok: true, manifest: { ...manifest, sections } });
  }
});

test("directory sorts an out-of-order manifest from disk", async t => {
  await writeFile(join(directory, "manifest.json"), JSON.stringify({ ...manifest, sections: [...manifest.sections].reverse() }));
  const routes = architectureRoutes(directory);
  const server = createServer((req, res) => routes.handle(req, res, new URL(req.url, origin)));
  const base = await listen(server);
  t.after(() => new Promise(resolve => server.close(resolve)));
  const result = await (await fetch(base + query)).json();
  assert.deepEqual(result.manifest.sections, manifest.sections);
});

test("every section returns exact UTF-8 source and fits the ordinary frame budget", async () => {
  for (const section of manifest.sections) {
    const audience = section.audience === "agent" ? "agent" : "human";
    const response = await fetch(origin + query + "&section=" + section.id + "&audience=" + audience, { headers });
    const body = await response.text();
    assert.equal(response.status, 200);
    assert.ok(Buffer.byteLength(body) < maxFrame);
    const markdown = await readFile(new URL(section.file, source), "utf8");
    assert.deepEqual(JSON.parse(body), { ok: true, section, markdown });
  }
});

test("gzip representations support conditional GET for both response shapes", async () => {
  for (const url of [origin + query, origin + query + "&section=05-core-api-contracts"]) {
    const gzip = { ...headers, "accept-encoding": "gzip" };
    const first = await fetch(url, { headers: gzip });
    assert.equal(first.status, 200);
    assert.equal(first.headers.get("content-encoding"), "gzip");
    assert.equal((await first.json()).ok, true);
    const tag = first.headers.get("etag");
    assert.match(tag, /^"[a-f0-9]{32}"$/);
    const cached = await fetch(url, { headers: { ...gzip, "if-none-match": tag } });
    assert.equal(cached.status, 304);
    assert.equal(await cached.text(), "");
  }
});

test("authentication, bad queries, unknown, hidden and non-manifest IDs", async () => {
  assert.equal((await fetch(origin + query)).status, 401);
  for (const [suffix, expected] of [
    ["", 400], ["?project=", 400], ["?project=other", 404],
    ["?project=agent-pocket&audience=other", 400], ["?project=agent-pocket&audience=", 400],
    ["?project=agent-pocket&section=", 404], ["?project=agent-pocket&section=unknown", 404],
    ["?project=agent-pocket&section=07-agent-brief&audience=human", 404],
    ["?project=agent-pocket&section=06-human-guide&audience=agent", 404],
    ["?project=agent-pocket&section=..%2FARCHITECTURE.md", 404],
  ]) {
    const response = await fetch(origin + path + suffix, { headers });
    assert.equal(response.status, expected, suffix);
    assert.equal((await response.json()).ok, false);
  }
});

test("mobile route policy admits only the GET architecture route", async () => {
  const target = query + "&audience=agent&section=07-agent-brief";
  assert.equal(permitted("GET", target), true);
  const response = await fetch(origin + target, { headers });
  assert.equal(response.status, 200);
  assert.equal((await response.json()).section.id, "07-agent-brief");
  const cached = await fetch(origin + target, { headers: { ...headers, "if-none-match": response.headers.get("etag") } });
  assert.equal(cached.status, 304);
  for (const [method, rejected] of [["POST", path], ["PATCH", path], ["GET", path + "/other"]]) {
    assert.equal(permitted(method, rejected), false);
    assert.equal((await fetch(origin + rejected, { method, headers })).status, 404);
  }
});
