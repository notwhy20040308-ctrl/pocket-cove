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
