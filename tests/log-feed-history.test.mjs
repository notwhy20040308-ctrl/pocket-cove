import assert from "node:assert/strict";
import test from "node:test";
import { appendFile, mkdtemp, mkdir, rm, rmdir, writeFile } from "node:fs/promises";
import { join } from "node:path";
import { logChanges, logPage } from "../gateway/adapters/history/log-feed.mjs";
import { tmpdir } from "node:os";

async function fixture(t) {
  const base = process.env.AGENT_POCKET_EVIDENCE ?? tmpdir();
  await mkdir(base, { recursive: true });
  const dir = await mkdtemp(join(base, "sparse-history-"));
  const file = join(dir, "session.jsonl");
  t.after(async () => { await rm(file, { force: true }); await rmdir(dir); });
  return file;
}
function row(role, text) {
  return JSON.stringify({ role, text }) + "\n";
}
function parse(value) {
  return ["user","assistant"].includes(value.role) ? { message: value } : undefined;
}

test("conversation is visible on first open through 10 MiB of newer internal lines", async (t) => {
  const file = await fixture(t);
  const original = "这一条是实际对话";
  const noise = row("tool", "a".repeat(900 * 1024));
  await writeFile(file, row("user",original));
  for (let i=0; i<12; i++) await appendFile(file,noise);
  const page = await logPage(file,"sample",parse,null,3);
  assert.deepEqual(page.messages,[{ role:"user",text:original }]);

  const reply = "首次打开之后才到达的回复";
  await appendFile(file,row("assistant",reply));
  const live = await logChanges(file,"sample",parse,page.latestEventId);
  assert.deepEqual(live.events.map(x=>x.message),[{ role:"assistant",text:reply }]);
});

test("a page budget boundary halfway through an earlier message preserves it once",async(t)=>{
  const file = await fixture(t);
  const message = "跨越读取分块的对话。".repeat(60);
  const original = row("user",message);
  const trailing = row("tool","0".repeat(64*1024-300));
  await writeFile(file,original+trailing);
  const first = await logPage(file,"boundary",parse,null,3,64*1024);
  assert.deepEqual(first.messages,[]);
  assert(first.nextBefore);
  const second = await logPage(file,"boundary",parse,first.nextBefore,3,64*1024);
  assert.deepEqual(second.messages,[{role:"user",text:message}]);
  assert.equal(second.nextBefore,null);
});
