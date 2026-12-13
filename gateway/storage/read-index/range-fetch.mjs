import { open, stat } from "node:fs/promises";

export const readIndexChunkBytes = 256 * 1024;
export const readIndexMaxRecordBytes = 8 * 1024 * 1024;
export const readIndexFileIdentity = info => [info.dev, info.ino, info.birthtimeNs].join(":");
export const readIndexSourceStamp = info => [info.size, info.mtimeNs, info.ctimeNs].join(":");
export const openSource = file => file?.open ? file.open() : open(file, "r");
export const statSource = file => file?.stat ? file.stat({ bigint: true }) : stat(file, { bigint: true });
const statOptions = { bigint: true };
const stale = reason => ({ ok: false, stale: true, reason });

export async function rangeFetchRecord(filePath, locator, { verify, maxBytes = readIndexMaxRecordBytes } = {}) {
  const { file_identity, file_size, source_stamp, byte_offset, byte_len } = locator ?? {};
  if (typeof file_identity !== "string" || !file_identity || !Number.isSafeInteger(byte_offset) || byte_offset < 0 ||
      !Number.isSafeInteger(byte_len) || byte_len < 1) return stale("invalid-locator");
  const end = byte_offset + byte_len;
  if (!Number.isSafeInteger(end)) return stale("invalid-locator");
  if (!Number.isSafeInteger(maxBytes) || byte_len > maxBytes) return stale("record-too-large");

  let fd;
  try {
    fd = await openSource(filePath);
    const before = await fd.stat(statOptions);
    if (readIndexFileIdentity(before) !== file_identity) return stale("file-identity");
    if (BigInt(end) > before.size) return stale("out-of-bounds");
    if (before.size < file_size || (source_stamp && before.size <= file_size && readIndexSourceStamp(before) !== source_stamp)) {
      return stale("file-changed");
    }

    // Include the two delimiters so a valid JSON fragment cannot pass as a complete record.
    const start = Math.max(0, byte_offset - 1);
    const readEnd = BigInt(end) < before.size ? end + 1 : end;
    const chunks = [];
    for (let pos = start; pos < readEnd;) {
      const buffer = Buffer.allocUnsafe(Math.min(readIndexChunkBytes, readEnd - pos));
      const { bytesRead } = await fd.read(buffer, 0, buffer.length, pos);
      if (!bytesRead) return stale("short-read");
      chunks.push(buffer.subarray(0, bytesRead));
      pos += bytesRead;
    }
    const bytes = chunks.length === 1 ? chunks[0] : Buffer.concat(chunks);
    const dataEnd = end - start;
    const contentEnd = bytes[dataEnd - 1] === 10 ? dataEnd - 1 : dataEnd;
    if ((byte_offset > 0 && bytes[0] !== 10) ||
        (contentEnd === dataEnd && readEnd > end && bytes[dataEnd] !== 10)) return stale("record-boundary");
    const data = bytes.subarray(byte_offset - start, contentEnd);
    if (data.includes(10)) return stale("record-boundary");
    const line = data.toString("utf8", 0, data.at(-1) === 13 ? data.length - 1 : data.length);
    let record;
    try { record = JSON.parse(line); } catch { return stale("invalid-json"); }
    if (verify && !await verify(record)) return stale("anchor-mismatch");

    const current = await statSource(filePath);
    const after = await fd.stat(statOptions);
    if (readIndexFileIdentity(current) !== file_identity ||
        readIndexSourceStamp(after) !== readIndexSourceStamp(before) ||
        readIndexSourceStamp(current) !== readIndexSourceStamp(after)) return stale("file-changed");
    return { ok: true, line, record, bytesRead: bytes.length };
  } catch {
    return stale("source-unavailable");
  } finally {
    await fd?.close();
  }
}
