import { HttpError } from "../shared/common.mjs";

export async function downloadMedia(media, route, req, res, shutdown) {
  const closed = new AbortController();
  const abort = () => closed.abort();
  res.once("close", abort);
  try {
    const signal = AbortSignal.any([closed.signal, shutdown, AbortSignal.timeout(11000)]);
    const validator = req.headers["if-none-match"]?.replace(/^W\//, "");
    const { bytes, etag, seconds } = await media.read(route, signal, validator);
    if (res.destroyed) return;
    const headers = { etag, "cache-control": "private, max-age=" + seconds + ", immutable", "x-content-type-options": "nosniff" };
    if (validator === etag) return res.writeHead(304, headers).end();
    let body = bytes, status = 200;
    if (route.variant === "full") {
      headers["accept-ranges"] = "bytes";
      if (req.headers.range && req.headers["if-range"] === etag) {
        const range = /^bytes=(\d*)-(\d*)$/.exec(req.headers.range);
        const first = range?.[1], last = range?.[2];
        const start = first ? Number(first) : Math.max(0, bytes.length - Number(last));
        const end = first && last ? Math.min(Number(last), bytes.length - 1) : bytes.length - 1;
        if (!range || (!first && !last) || !Number.isSafeInteger(start) || start > end || start >= bytes.length) {
          res.setHeader("content-range", "bytes */" + bytes.length);
          throw new HttpError(416, "MEDIA_RANGE", "下载范围已失效");
        }
        body = bytes.subarray(start, end + 1);
        status = 206;
        headers["content-range"] = "bytes " + start + "-" + end + "/" + bytes.length;
      }
    }
    res.writeHead(status, { ...headers, "content-type": "image/webp", "content-length": body.length }).end(body);
  } catch (error) {
    if (error.status === 429 || error.code === "MEDIA_SOURCE_UNAVAILABLE") res.setHeader("retry-after", "1");
    throw error;
  } finally { res.off("close", abort); }
}
