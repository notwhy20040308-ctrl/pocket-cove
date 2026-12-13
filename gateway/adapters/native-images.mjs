import { open } from "node:fs/promises";

// Keep data URLs within the native history reader's one-megabyte record limit.
const imageBudget = 512 * 1024;
const signatures = {
  "image/png": head => head.subarray(0, 8).equals(Buffer.from("89504e470d0a1a0a", "hex")),
  "image/jpeg": head => head.subarray(0, 3).equals(Buffer.from("ffd8ff", "hex")),
  "image/webp": head => head.toString("ascii", 0, 4) === "RIFF" && head.toString("ascii", 8, 12) === "WEBP",
  "image/gif": head => ["GIF87a", "GIF89a"].includes(head.toString("ascii", 0, 6)),
};

export async function nativeImages(items, makePart, byteBudget = imageBudget) {
  const parts = [];
  let remaining = byteBudget;
  for (const item of items) {
    const matches = signatures[item.mediaType];
    if (item.kind !== "image" || !matches || item.byteLength > remaining) continue;
    try {
      const file = await open(item.localPath, "r");
      try {
        const { size } = await file.stat();
        if (size !== item.byteLength || size < 12) continue;
        const head = Buffer.alloc(12);
        await file.read(head, 0, head.length, 0);
        if (!matches(head)) continue;
        const part = await makePart(item, file);
        parts.push({ id: item.id, part });
        remaining -= size;
      } finally {
        await file.close();
      }
    } catch (error) {
      if (error.code !== "ENOENT") throw error;
    }
  }
  return parts;
}

// Both tool results and native user inputs carry data URLs. Keep the same
// canonical subtype at the decoder boundary regardless of producer spelling.
export function inlineImage(url) {
  const header = /^data:image\/(png|jpe?g|webp|gif|bmp);base64,/i.exec(url);
  if (!header) return;
  const encoded = url.slice(header[0].length);
  if (!encoded || encoded.length % 4 || /[^A-Za-z0-9+/=]/.test(encoded)) return;
  const bytes = Buffer.from(encoded, "base64");
  if (!bytes.length || bytes.toString("base64") !== encoded) return;
  const type = header[1].toLowerCase();
  return { mime: type === "jpg" ? "jpeg" : type, bytes };
}

export function generatedImageType(bytes) {
  if (bytes.length < 12) return;
  for (const [mime, matches] of Object.entries(signatures)) {
    if (matches(bytes)) return mime.slice(6);
  }
  if (bytes[0] === 0x42 && bytes[1] === 0x4d) return "bmp";
}
