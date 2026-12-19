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

test("rejected multi-MiB tool blobs do not starve default logPage budget or trigger JSON.parse", async (t) => {
  const file = await fixture(t);
  const bigTool = JSON.stringify({
    type: "response_item",
    payload: { type: "custom_tool_call_output", output: "b".repeat(2 * 1024 * 1024) },
  }) + "\n";
  const bigAccepted = JSON.stringify({
    role: "user",
    text: "user-with-image",
    marker: "input_image",
    blob: "c".repeat(1200 * 1024),
  }) + "\n";

  // Older messages sit behind >10 MiB of rejected 2 MiB tool blobs after the newest message.
  let body = "";
  for (let i = 1; i <= 4; i++) body += row("user", `msg-${i}`);
  body += bigAccepted;
  for (let i = 0; i < 3; i++) body += bigTool; // 6 MiB of rejected blobs
  body += row("assistant", "msg-5");
  for (let i = 0; i < 3; i++) body += bigTool; // 6 MiB more of rejected blobs at EOF
  await writeFile(file, body);

  let acceptLargeCalls = 0;
  const page = await logPage(file, "large-blobs", value => {
    if (value?.role === "user" || value?.role === "assistant") {
      return { message: { role: value.role, text: value.text } };
    }
    return undefined;
  }, null, 10, undefined, {
    maxRecordBytes: 6 * 1024 * 1024,
    mayAcceptLarge: line => line.includes('"input_image"'),
    acceptLarge: value => {
      acceptLargeCalls++;
      return value?.marker === "input_image";
    },
  });

  assert.equal(acceptLargeCalls, 1, "only lines passing mayAcceptLarge should reach acceptLarge");
  assert.deepEqual(page.messages.map(m => m.text), [
    "msg-1", "msg-2", "msg-3", "msg-4", "user-with-image", "msg-5",
  ]);
  assert.equal(page.nextBefore, null);
});

test("sparse default page does not stop at 1 message when additional messages sit within sparse budget", async (t) => {
  const file = await fixture(t);
  const filler = row("tool", "z".repeat(850 * 1024)); // <1 MiB normal line
  let body = row("user", "earlier-1") + row("assistant", "earlier-2");
  for (let i = 0; i < 6; i++) body += filler; // ~5.1 MiB between earlier-2 and latest-1
  body += row("assistant", "latest-1");
  for (let i = 0; i < 5; i++) body += filler; // ~4.25 MiB after latest-1 (total > 9.3 MiB > 8 MiB)
  await writeFile(file, body);

  const page = await logPage(file, "sparse-floor", parse, null, 20);
  assert.deepEqual(page.messages.map(m => m.text), ["earlier-1", "earlier-2", "latest-1"]);
  assert.equal(page.nextBefore, null);
});
