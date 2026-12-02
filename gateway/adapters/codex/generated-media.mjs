import { createHash } from "node:crypto";
import { message, iso } from "../../shared/common.mjs";
import { nativeGeneratedImageSlots } from "../../contracts/rich-media-source.mjs";

const uuid = /^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/i;
const png = Buffer.from([137, 80, 78, 71, 13, 10, 26, 10]);

export function generatedImageId(record) {
  const event = record?.payload;
  const item = event?.item;
  if (record?.type !== "event_msg" || event?.type !== "item_completed" ||
      item?.type !== "Extension" || item.kind !== "image_gen.generation" ||
      item.status !== "completed" || item.failure || !uuid.test(event.thread_id) ||
      !uuid.test(item.generationId) || typeof item.result !== "string" || !item.result.length) return;
  return "codex-image-" + event.thread_id + "-" + item.generationId;
}

export function generatedImageRecord(record, threadId) {
  const event = record.payload;
  if (event?.thread_id !== threadId) return;
  const id = generatedImageId(record);
  if (!id) return;
  // The byte limit is enforced by the JSONL reader before this decoder runs.
  const encoded = event.item.result;
  if (encoded.length % 4 !== 0 || !encoded.startsWith("iVBORw0KGgo")) return;
  const bytes = Buffer.from(encoded, "base64");
  if (!bytes.subarray(0, png.length).equals(png) || bytes.toString("base64") !== encoded) return;
  const identity = "result-" + createHash("sha256").update(bytes).digest("hex");
  return { message: {
    ...message(id, "assistant", "生成的图片", iso(record.timestamp)),
    ...(typeof event.turn_id === "string" && { turnId: event.turn_id }),
    [nativeGeneratedImageSlots]: [{ slot: 0, mime: "png", bytes, identity }],
  } };
}
