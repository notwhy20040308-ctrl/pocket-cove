import { test } from "node:test";
import assert from "node:assert/strict";
import { textRelations, relationHeader } from "../gateway/contracts/session-topology.mjs";
import { issuePrefixes } from "../gateway/bff/apm/issue-prefixes.mjs";

test("only configured project keys extend built-in tickets in prose", () => {
  const line = "ISS-123456 IDEA-22 BATCH-1 [XY-001] ab2-1234567 SHA-256 HTTP-404 UTF-8 ISO-1 RFC-42 ERR-1 PROJ-1";
  assert.deepEqual([...textRelations(line).taskRefs], ["ISS-123456", "IDEA-22", "BATCH-1"]);
  const knownPrefixes = ["XY", "AB2", "SHA", "HTTP", "UTF", "ISO", "ERR", "RFC", "PROJ", "A", "AB12"];
  assert.deepEqual([...textRelations(line + " A-1 AB12-1", { knownPrefixes }).taskRefs],
    ["ISS-123456", "IDEA-22", "BATCH-1", "XY-001", "AB2-1234567"]);
  assert.equal(relationHeader({fromSessionId:"codex:abc",kind:"reference",taskRef:"UNLISTED-1"}).taskRef, "UNLISTED-1");
});

test("offline prefix cache keeps configured projects only", async () => {
  const cache = issuePrefixes({ apmConnectionFile: "missing-config-file", knownPrefixes: ["XY", "HTTP"] });
  assert.deepEqual([...(await cache.ready()).knownPrefixes], ["XY"]);
});

import { createServer } from "node:http";
import { once } from "node:events";
import { join } from "node:path";
import { tmpdir } from "node:os";
import { mkdtempSync, rmSync, writeFileSync } from "node:fs";

test("the project directory is fetched once and separates the current project", async t => {
  let requests = 0;
  const server = createServer((req, res) => {
    requests++;
    assert.equal(req.url,"/api/projects/prefixes");
    res.end(JSON.stringify({prefixes:[{project:"agent-pocket",prefix:"XY"},{project:"demo",prefix:"ZT"},{prefix:"HTTP"}]}));
  }).listen(0,"127.0.0.1");
  await once(server,"listening");
  const root = mkdtempSync(join(tmpdir(),"prefix-set-"));
  const file = join(root,"test.json");
  t.after(() => {
    server.closeAllConnections();
    server.close();
    rmSync(root, {recursive:true,force:true});
  });
  writeFileSync(file, JSON.stringify({url:"http://127.0.0.1:"+server.address().port, token:"test"}));
  const cache = issuePrefixes({apmConnectionFile:file});
  const [view] = await Promise.all([cache.ready(), cache.ready()]);
  assert.deepEqual([...view.knownPrefixes],["XY","ZT"]);
  assert.deepEqual([...view.selfPrefixes],["XY"]);
  assert.equal(requests,1);
});
