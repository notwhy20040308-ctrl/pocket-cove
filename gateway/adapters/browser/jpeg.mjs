// Accept a single browser-canvas JPEG scan. Strip the colour profile included by Chromium.
export function viewportJpeg(bytes) {
  if (!bytes || bytes.length < 16 || bytes.readUInt16BE() !== 0xffd8 || bytes.readUInt16BE(bytes.length - 2) !== 0xffd9) return;
  const segments = [bytes.subarray(0, 2)];
  let dimensions;
  for (let at = 2; at + 4 < bytes.length;) {
    if (bytes[at] !== 0xff) return;
    const marker = bytes[at + 1], size = bytes.readUInt16BE(at + 2), end = at + 2 + size;
    if (size < 2 || end > bytes.length) return;
    if (marker === 0xe2 && bytes.toString("ascii", at + 4, at + 16) === "ICC_PROFILE\0") {
      at = end;
      continue;
    }
    if (![0xe0, 0xdb, 0xc0, 0xc4, 0xdd, 0xda].includes(marker)) return;
    if (marker === 0xe0 && (size !== 16 || bytes.toString("ascii", at + 4, at + 9) !== "JFIF\0")) return;
    if (marker === 0xc0) {
      if (dimensions || size < 8) return;
      const height = bytes.readUInt16BE(at + 5), width = bytes.readUInt16BE(at + 7);
      if (Math.min(height, width) < 1 || Math.max(height, width) > 1600) return;
      dimensions = { width, height };
    }
    segments.push(bytes.subarray(at, end));
    if (marker === 0xda) {
      if (!dimensions || end >= bytes.length - 2) return;
      for (let i = bytes.indexOf(0xff, end); i < bytes.length - 2; i = bytes.indexOf(0xff, i + 2)) {
        const next = bytes[i + 1];
        if (next !== 0 && (next < 0xd0 || next > 0xd7)) return;
      }
      segments.push(bytes.subarray(end));
      return { ...dimensions, bytes: Buffer.concat(segments) };
    }
    at = end;
  }
}
