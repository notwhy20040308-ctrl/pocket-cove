import { test } from "node:test";
import assert from "node:assert/strict";
import { mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { DatabaseSync } from "node:sqlite";
import { openGatewayIndexWriter } from "../../gateway/storage/gateway-index.mjs";

test("paged publication preserves overlapping changes, reset, restart and atomic rollback", t => {
  const stateDir = mkdtempSync(join(tmpdir(), "rss-pages-"));
  let writer = openGatewayIndexWriter({stateDir});
  const reader = new DatabaseSync(join(stateDir, "gateway-index.sqlite"), {readOnly:true});
  t.after(() => { reader.close(); writer.close(); rmSync(stateDir, {recursive:true,force:true}); });
  const view = () => reader.prepare("SELECT contrib_key k,input_tokens n FROM usage_contributions ORDER BY k")
    .all().map(r => [r.k,r.n]);
  const group = (id,n, key=id) => ({
    source:{platform:"sample",sourceKey:"sample:"+id,basis:"as_reported"},
    events:[{key,sessionId:"sample:"+id,atMs:1800000000000,inputTokens:n}],
  });
  const write = (changes, more={}) => writer.ingestion().page("sample","UTC",{changes,done:false,...more});
  write([group("old",4)],{done:true});
  write([group("ignored",1)]);
  write([group("a",1),group("b",2)],{reset:true});
  writer.close();
  writer = openGatewayIndexWriter({stateDir});
  write([group("a",3),group("a",4,"a2")]);
  assert.deepEqual(view(),[["old",4]]);
  assert.throws(()=>write([group("c",8,"b")],{done:true}),/another scope/);
  assert.deepEqual(view(),[["old",4]]);
  write([group("c",8)],{done:true});
  assert.deepEqual(view(),[["a",3],["a2",4],["b",2],["c",8]]);
});
