import { inlineImage } from "../native-images.mjs";
import { createHash } from "node:crypto";
import { generatedImageId } from "./generated-media.mjs";

// Desktop turns carry their image bytes inline in the same JSONL record as the text.
export const codexMediaRecordOptions = {
  maxRecordBytes: 6 * 1024 * 1024,
  mayAcceptLarge: line => line.includes('"image_gen.generation"') ||
    (line.includes('"input_image"') && line.includes('"message"') && line.includes('"user"')),
  acceptLarge: row => Boolean(generatedImageId(row)) || (row?.type === "response_item" && row.payload?.type === "message" &&
    row.payload.role === "user" && Array.isArray(row.payload.content) &&
    row.payload.content.some(part => part?.type === "input_image")),
};
export function codexUserImages(parts) {
  const slots = [];
  for (const [index, part] of parts.entries()) {
    if (part?.type !== "input_image" || typeof part.image_url !== "string") continue;
    const image = inlineImage(part.image_url);
    if (!image) continue;
    const { mime, bytes } = image;
    slots.push({ slot: index, mime, bytes,
      identity: "result-" + createHash("sha256").update(bytes).digest("hex") });
  }
  return slots;
}
