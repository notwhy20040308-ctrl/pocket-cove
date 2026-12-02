import { createHash } from "node:crypto";
import { generatedImageId } from "./generated-media.mjs";

// Desktop turns carry their image bytes inline in the same JSONL record as the text.
export const codexMediaRecordOptions = {
  maxRecordBytes: 6 * 1024 * 1024,
  acceptLarge: row => Boolean(generatedImageId(row)) || (row?.type === "response_item" && row.payload?.type === "message" &&
    row.payload.role === "user" && Array.isArray(row.payload.content) &&
    row.payload.content.some(part => part?.type === "input_image")),
};
const dataImage = /^data:image\/(png|jpeg|webp);base64,([A-Za-z0-9+/]+={0,2})$/;

export function codexUserImages(parts) {
  const slots = [];
  for (const [index, part] of parts.entries()) {
    if (part?.type !== "input_image" || typeof part.image_url !== "string") continue;
    const match = dataImage.exec(part.image_url);
    if (!match || match[2].length % 4 !== 0) continue;
    const bytes = Buffer.from(match[2], "base64");
    if (!bytes.length || bytes.toString("base64") !== match[2]) continue;
    slots.push({ slot: index, mime: match[1], bytes,
      identity: "result-" + createHash("sha256").update(bytes).digest("hex") });
  }
  return slots;
}
