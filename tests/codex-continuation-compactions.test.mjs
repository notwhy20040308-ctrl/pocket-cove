import assert from "node:assert/strict";
import { appendFile, mkdir, mkdtemp, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import test from "node:test";
import { continuationCompactions } from "../gateway/adapters/codex/continuation-compactions.mjs";
import { codexRolloutReader } from "../gateway/adapters/codex/rollout-source.mjs";

test("count committed native compactions across the inherited boundary, append and cold reopen", async t => {
  const home = await mkdtemp(join(tmpdir(),"codex-compaction-"));
  t.after(() => rm(home,{recursive:true,force:true}));
  const id = "01a22100-0000-7000-8000-000000000001";
  const dir = join(home,"sessions","2026","11","29");
  await mkdir(dir,{recursive:true});
  const stem = join(dir,"rollout-2026-11-29T03-48-56-" + id);
  const base = stem + ".jsonl", leaf = stem + "_01900000-0000-7000-8000-000000000002.jsonl";
  const time = i => "2026-11-29T03:00:0" + i + ".000Z";
  const line = (ordinal,type,payload) => JSON.stringify({timestamp:time(ordinal),ordinal,type,payload}) + "\n";
  const meta = {id,history_mode:"paginated"};
  const event = (i,response) => line(i,"compacted",{compaction_response_id:response});
  const prefix = line(0,"session_meta",meta) + event(1,"same") + event(2);
  await writeFile(base,prefix + event(3,"abandoned"));
  await writeFile(leaf,line(3,"session_meta",{...meta,history_base:{thread_id:id,end_ordinal_exclusive:3,end_byte_offset:Buffer.byteLength(prefix)}}) +
    event(4,"same") + line(5,"response_item",{type:"compacted"}) + event(6,"fresh").trimEnd());
  const reader = codexRolloutReader(leaf), count = continuationCompactions(home);
  const read = () => count(id,leaf,reader,false);
  assert.equal((await read()).compactionCount,2);
  await appendFile(leaf,"\n");
  const expected={compactionCount:3,lastCompactedAt:time(6)};
  assert.deepEqual(await read(),expected);
  assert.deepEqual(await continuationCompactions(home)(id,leaf,reader,false),expected);
});
