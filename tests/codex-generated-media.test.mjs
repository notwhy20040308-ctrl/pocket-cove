import assert from "node:assert/strict";
import { createHash } from "node:crypto";
import { appendFile, mkdir, mkdtemp, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { DatabaseSync } from "node:sqlite";
import { test } from "node:test";
import { codexAdapter } from "../gateway/adapters/codex/adapter.mjs";
import { generatedImageRecord } from "../gateway/adapters/codex/generated-media.mjs";
import { nativeGeneratedImageSlots } from "../gateway/contracts/rich-media-source.mjs";

const thread = "12345678-0000-4000-8000-0123456789ab";
const sibling = "12345678-0000-4000-8000-0123456789ac";
const generation = "abcd1234-0000-4000-8000-0123456789ab";
const png = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAusB9Wl6/4wAAAAASUVORK5CYII=";
const completed = (options = {}) => ({
  type: "event_msg", timestamp: "2026-12-02T08:48:38Z", payload: {
    thread_id: thread, turn_id: "this-turn", type: "item_completed",
    item: { type:"Extension", kind:"image_gen.generation", status:"completed", generationId:generation,
      savedPath:"D:/ignored.png", result:png, ...options },
  },
});
const row = entry => JSON.stringify(entry) + "\n";

test("Codex only projects the owning thread's completed native PNG generation", () => {
  for (const options of [{type:"CommandExecution"}, {kind:"screenshot"}, {status:"in_progress"},
    {failure:"cancelled"}, {result:""}, {result:"iVBORw0KGgo%%%"}, {generationId:undefined}]) {
    assert.equal(generatedImageRecord(completed(options), thread), undefined);
  }
  assert.equal(generatedImageRecord(completed(), sibling), undefined);
  const {message} = generatedImageRecord(completed(), thread);
  assert.equal(message.text, "生成的图片");
  assert.equal(message[nativeGeneratedImageSlots][0].identity,
    "result-" + createHash("sha256").update(Buffer.from(png, "base64")).digest("hex"));
  assert.doesNotMatch(JSON.stringify(message), /iVBOR|savedPath|ignored\.png/);
});

test("large Codex output has one stable image message in the page, live delta and source reread", async t => {
  const home = await mkdtemp(join(tmpdir(), "pocket-generated-media-"));
  let adapter;
  t.after(async () => {
    adapter?.close();
    await rm(home, {recursive:true, force:true});
  });
  const sessions = join(home, "sessions");
  await mkdir(sessions);
  const file = join(sessions, "turn.jsonl");
  const db = new DatabaseSync(join(home, "state_5.sqlite"));
  db.exec("CREATE TABLE threads(id TEXT PRIMARY KEY,title TEXT,updated_at INT,preview TEXT,rollout_path TEXT,archived INT)");
  db.prepare("INSERT INTO threads VALUES(?, 'Generated', 1, '', ?, 0)").run(thread,file);
  db.close();
  await writeFile(file, row({type:"response_item", timestamp:"2026-12-02T08:45:00Z",
    payload:{type:"message",id:"request",role:"user",content:[{type:"input_text",text:"请画图"}]}}));
  adapter = codexAdapter({codexHome:home});
  const first = await adapter.page(thread, null, 2);
  const image = completed({revisedPrompt:"x".repeat(3_900_000)});
  await appendFile(file, row(completed({status:"in_progress"})) +
    row({...image, payload:{...image.payload,thread_id:sibling}}) + row(image) +
    row({type:"response_item", payload:{type:"custom_tool_call_output",call_id:"exec",
      output:[{type:"input_image",image_url:"data:image/png;base64,"+png}]}}));
  const live = await adapter.changes(thread, first.latestEventId);
  const images = live.events.flatMap(event => event.message ? [event.message] : []);
  assert.equal(images.length,1);
  const result = await adapter.page(thread, null, 1);
  const [message] = result.messages;
  assert.equal(message.id,images[0].id);
  assert.equal(message.status,"final");
  const earlier = await adapter.page(thread, result.nextBefore, 2);
  assert.equal(earlier.messages.at(-1)?.id,"request");
  const source = await adapter.mediaSource(thread,message.id);
  assert.deepEqual(source.message[nativeGeneratedImageSlots], message[nativeGeneratedImageSlots]);
  // A copied row in the same log must not supply a sibling thread's asset.
  const foreign = generatedImageRecord({...image,payload:{...image.payload,thread_id:sibling}},sibling);
  assert.equal((await adapter.mediaSource(thread,foreign.message.id)).message,undefined);
});
