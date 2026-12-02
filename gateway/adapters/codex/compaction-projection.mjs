import { StringDecoder } from "node:string_decoder";
import { parseRecord } from "./telemetry-records.mjs";

// Large snapshots often consist mainly of inline screenshots. Keep the JSON
// structure and text while skipping image data, even across file-reader chunks.
export async function readCompactionProjection(fd, start, end) {
  const decoder = new StringDecoder("utf8");
  const buffer = Buffer.allocUnsafe(128 * 1024);
  const chunks = [];
  const imagePrefix = "data:image/";
  let insideString = false, escaped = false, image = false, prefix = "";
  let imageKey = false, imageValue = false, expected = "";
  let retained = 0;
  while (start < end) {
    const { bytesRead } = await fd.read(buffer, 0, Math.min(buffer.length, end - start), start);
    if (!bytesRead) return;
    start += bytesRead;
    const text = decoder.write(buffer.subarray(0, bytesRead));
    let segment = 0;
    const parts = [];
    for (let i = 0; i < text.length; i++) {
      const c = text[i];
      if (!insideString) {
        if (c === '"') {
          insideString = true;
          prefix = "";
          expected = imageValue ? imagePrefix : "image_url";
          imageKey = imageValue = false;
        } else if (c === ":") {
          imageValue = imageKey;
          imageKey = false;
        } else if (!/\s/.test(c)) imageKey = imageValue = false;
        continue;
      }
      if (escaped) { escaped = false; continue; }
      if (c === "\\") {
        escaped = true;
        prefix = null;
      } else if (c === '"') {
        insideString = false;
        imageKey = prefix === "image_url";
        if (image) segment = i;
        image = false;
      } else if (prefix !== null) {
        prefix += c;
        if (prefix === imagePrefix && expected === imagePrefix) {
          // Preserve the short prefix in the string. Its body has no text tokens.
          parts.push(text.slice(segment, i + 1));
          image = true;
          prefix = null;
        } else if (!expected.startsWith(prefix)) prefix = null;
      }
    }
    if (!image) parts.push(text.slice(segment));
    const part = parts.join("");
    retained += Buffer.byteLength(part);
    if (retained > 4 * 1024 * 1024) return;
    chunks.push(part);
  }
  return parseRecord(chunks.join("") + decoder.end());
}
