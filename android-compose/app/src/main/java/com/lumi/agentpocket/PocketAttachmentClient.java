package com.lumi.agentpocket;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.LruCache;
import org.json.JSONObject;
import java.io.*;
import java.net.HttpURLConnection;
import java.net.URLEncoder;
import java.util.ArrayList;

/**
 * Attachment upload (chunked relay + direct binary fallback), disk cache, and sampled bitmap loader.
 */
public final class PocketAttachmentClient {
    private static final long MAX_ATTACHMENT_CACHE_BYTES = 192L * 1024 * 1024;
    private static final int UPLOAD_IMAGE_COMPRESS_THRESHOLD_BYTES = 260 * 1024;
    private static final int UPLOAD_IMAGE_MAX_DIM_PX = 1600;
    private static final int UPLOAD_IMAGE_JPEG_QUALITY = 82;

    public static final class PreparedImage {
        public final byte[] bytes;
        public final String mimeType;
        public final String fileName;
        public final boolean compressed;

        PreparedImage(byte[] bytes, String mimeType, String fileName, boolean compressed) {
            this.bytes = bytes;
            this.mimeType = mimeType;
            this.fileName = fileName;
            this.compressed = compressed;
        }
    }

    /**
     * Client-side bandwidth saver for photo/screenshot uploads:
     * downscales large JPEG/PNG/WebP images to max 1600px side and JPEG 82% quality,
     * adopting the result only when it shrinks the payload meaningfully.
     */
    public static PreparedImage optimizeImageForUpload(byte[] raw, String mimeType, String fileName) {
        if (raw == null || raw.length <= UPLOAD_IMAGE_COMPRESS_THRESHOLD_BYTES) {
            return new PreparedImage(raw, mimeType, fileName, false);
        }
        String lowerMime = mimeType == null ? "" : mimeType.trim().toLowerCase(java.util.Locale.ROOT);
        if (!lowerMime.equals("image/jpeg") && !lowerMime.equals("image/jpg")
                && !lowerMime.equals("image/png") && !lowerMime.equals("image/webp")) {
            return new PreparedImage(raw, mimeType, fileName, false);
        }
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(raw, 0, raw.length, bounds);
            int w = bounds.outWidth;
            int h = bounds.outHeight;
            if (w <= 0 || h <= 0) return new PreparedImage(raw, mimeType, fileName, false);

            int sample = 1;
            int longSide = Math.max(w, h);
            while (longSide / (sample * 2) >= UPLOAD_IMAGE_MAX_DIM_PX) {
                sample *= 2;
            }
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            opts.inPreferredConfig = Bitmap.Config.RGB_565;
            Bitmap decoded = BitmapFactory.decodeByteArray(raw, 0, raw.length, opts);
            if (decoded == null) return new PreparedImage(raw, mimeType, fileName, false);

            Bitmap target = decoded;
            int dw = decoded.getWidth();
            int dh = decoded.getHeight();
            int maxCur = Math.max(dw, dh);
            if (maxCur > UPLOAD_IMAGE_MAX_DIM_PX) {
                float scale = (float) UPLOAD_IMAGE_MAX_DIM_PX / (float) maxCur;
                int nw = Math.max(1, Math.round(dw * scale));
                int nh = Math.max(1, Math.round(dh * scale));
                target = Bitmap.createScaledBitmap(decoded, nw, nh, true);
                if (target != decoded) decoded.recycle();
            }

            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(raw.length, 256 * 1024));
            boolean ok = target.compress(Bitmap.CompressFormat.JPEG, UPLOAD_IMAGE_JPEG_QUALITY, out);
            target.recycle();
            if (!ok) return new PreparedImage(raw, mimeType, fileName, false);
            byte[] compressedBytes = out.toByteArray();
            // Adopt compressed JPEG only if it saves at least 15% bandwidth
            if (compressedBytes.length > 0 && compressedBytes.length < (long) raw.length * 85L / 100L) {
                String safeName = fileName == null || fileName.trim().isEmpty() ? "image.jpg" : fileName.trim();
                String jpgName = safeName.replaceFirst("(?i)\\.(png|webp|bmp)$", ".jpg");
                return new PreparedImage(compressedBytes, "image/jpeg", jpgName, true);
            }
        } catch (Throwable ignored) {
        }
        return new PreparedImage(raw, mimeType, fileName, false);
    }

    private static final LruCache<String, Bitmap> BITMAP_CACHE = new LruCache<String, Bitmap>(18 * 1024) {
        @Override
        protected int sizeOf(String key, Bitmap value) {
            return Math.max(1, value.getByteCount() / 1024);
        }
    };

    public interface AttachmentProgress {
        void onBytes(int received, int total);
    }

    private static JSONObject transferAttachment(
            Context context, PocketStore store, JSONObject payload, PocketHttp.Endpoint endpoint, String gatewayId, String hubMode
    ) throws Exception {
        for (int attempt = 0; ; attempt++) {
            try {
                return endpoint == null
                        ? PocketHttp.request(context, store, "POST", "/api/attachments/relay", payload)
                        : PocketHttp.workbenchRequest(context, store, endpoint, "/api/attachments/relay", "POST", payload, gatewayId, hubMode);
            } catch (PocketHttp.ApiError error) {
                if (attempt >= 2 || (error.status < 500 && error.status != 429)) throw error;
            } catch (IOException error) {
                if (attempt >= 2) throw error;
            }
            Thread.sleep(400L * (attempt + 1));
        }
    }

    public static JSONObject uploadAttachment(
            Context context, PocketStore store, String operationId, String fileName,
            String mimeType, String sessionId, byte[] data, AttachmentProgress progress
    ) throws Exception {
        return uploadAttachment(context, store, operationId, fileName, mimeType, sessionId, data, null, null, null, progress);
    }

    static JSONObject uploadAttachment(
            Context context, PocketStore store, String operationId, String fileName, String mimeType, String sessionId,
            byte[] data, PocketHttp.Endpoint endpoint, String gatewayId, String hubMode, AttachmentProgress progress
    ) throws Exception {
        if (data.length == 0 || data.length > 20 * 1024 * 1024) {
            throw new IOException("请选择 20 MB 以内的非空文件");
        }
        final String safeName = fileName == null || fileName.trim().isEmpty() ? "upload.bin" : fileName.trim();
        byte[] digest = java.security.MessageDigest.getInstance("SHA-256").digest(data);
        StringBuilder hex = new StringBuilder(digest.length * 2);
        for (byte value : digest) {
            int number = value & 0xff;
            hex.append(Character.forDigit(number >>> 4, 16)).append(Character.forDigit(number & 15, 16));
        }
        JSONObject begin = new JSONObject().put("operationId", operationId).put("action", "begin")
                .put("name", safeName).put("mediaType", mimeType).put("sessionId", sessionId)
                .put("byteLength", data.length).put("sha256", hex.toString());
        JSONObject result;
        try {
            result = transferAttachment(context, store, begin, endpoint, gatewayId, hubMode);
        } catch (PocketHttp.ApiError error) {
            // Existing direct gateways accept the original binary upload.
            if (error.status == 404) return uploadDirectAttachment(context, store, fileName, mimeType, sessionId, data, endpoint, gatewayId);
            throw error;
        }
        int offset = result.optInt("received", -1);
        if (offset < 0 || offset > data.length) throw new IOException("电脑返回的附件进度无效");
        progress.onBytes(offset, data.length);
        if (result.optJSONObject("attachment") != null) return result;
        while (offset < data.length) {
            final int length = Math.min(64 * 1024, data.length - offset);
            String chunk = android.util.Base64.encodeToString(data, offset, length, android.util.Base64.NO_WRAP);
            JSONObject append = new JSONObject().put("operationId", operationId).put("action", "append")
                    .put("offset", offset).put("data", chunk);
            int received = transferAttachment(context, store, append, endpoint, gatewayId, hubMode).optInt("received", -1);
            if (received != offset + length) throw new IOException("电脑返回的附件进度无效");
            offset = received;
            progress.onBytes(offset, data.length);
        }
        return transferAttachment(context, store, new JSONObject().put("operationId", operationId).put("action", "finish"), endpoint, gatewayId, hubMode);
    }

    private static JSONObject uploadDirectAttachment(
            Context context, PocketStore store, String fileName, String mimeType, String sessionId, byte[] data, PocketHttp.Endpoint endpoint, String gatewayId
    ) throws Exception {
        java.util.List<PocketHttp.Endpoint> eps = endpoint == null ? PocketHttp.candidateEndpoints(store) : java.util.Collections.singletonList(endpoint);
        if (eps.isEmpty()) throw new Exception("尚未配置电脑网关地址");
        String safeMime = (mimeType == null || mimeType.trim().isEmpty()) ? "application/octet-stream" : mimeType.trim();
        String safeName = (fileName == null || fileName.trim().isEmpty()) ? "upload.bin" : fileName.trim();
        Exception lastErr = null;
        for (PocketHttp.Endpoint ep : eps) {
            if ("relay".equals(ep.channel)) continue;
            HttpURLConnection conn = null;
            try {
                conn = PocketHttp.open(context, store, ep, "/api/attachments", "POST", 8000, 45000);
                conn.setDoOutput(true);
                conn.setRequestProperty("Accept", "application/json");
                if (gatewayId != null) conn.setRequestProperty("X-Pocket-Expected-Gateway-Id", gatewayId);
                conn.setRequestProperty("Content-Type", safeMime);
                conn.setRequestProperty("X-Attachment-Name", URLEncoder.encode(safeName, "UTF-8"));
                if (sessionId != null && !sessionId.isEmpty()) {
                    // Gateway validates X-Attachment-Session raw against /^(codex|antigravity):[a-zA-Z0-9_-]{1,128}$/
                    conn.setRequestProperty("X-Attachment-Session", sessionId);
                }
                conn.setFixedLengthStreamingMode(data.length);
                try (OutputStream out = conn.getOutputStream()) {
                    out.write(data);
                }
                JSONObject res = PocketHttp.readJsonResponse(conn);
                PocketHttp.verifyExpectedGateway(conn, gatewayId);
                store.put("last_good_base", ep.baseUrl);
                store.put("last_good_channel", ep.channel);
                return res;
            } catch (PocketHttp.ApiError apiErr) {
                if (apiErr.status == 404) {
                    throw new PocketHttp.ApiError(404, new JSONObject().put("message", "电脑网关尚未升级至 v0.2 附件接口"));
                }
                if (apiErr.status < 500) throw apiErr;
                lastErr = apiErr;
            } catch (Exception netErr) {
                lastErr = netErr;
            } finally {
                if (conn != null) conn.disconnect();
            }
        }
        throw lastErr != null ? lastErr : new IOException("当前中继尚未启用附件上传");
    }

    private static File attachmentCacheDir(Context context) throws IOException {
        File dir = new File(context.getCacheDir(), "attachment-cache");
        if (!dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory()) {
            throw new IOException("无法打开附件缓存");
        }
        return dir;
    }

    public static String extractAttachmentId(String pathOrId) {
        if (pathOrId == null) return null;
        String t = pathOrId.trim();
        if (t.isEmpty()) return null;
        if (t.matches("[a-zA-Z0-9_-]{4,128}")) return t;
        String norm = normalizeApiPath(t);
        int q = norm.indexOf('?');
        if (q >= 0) norm = norm.substring(0, q);
        if (norm.startsWith("/api/attachments/")) {
            String id = norm.substring("/api/attachments/".length());
            if (id.matches("[a-zA-Z0-9_-]{4,128}")) return id;
        }
        return null;
    }

    public static File getCachedAttachment(Context context, String pathOrId) {
        String id = extractAttachmentId(pathOrId);
        if (id == null) return null;
        File file = new File(new File(context.getCacheDir(), "attachment-cache"), id + ".bin");
        if (file.isFile() && file.length() > 0L) {
            file.setLastModified(System.currentTimeMillis());
            return file;
        }
        return null;
    }

    public static File cacheAttachmentBytes(Context context, String attachmentId, byte[] data) {
        if (data == null || data.length == 0) return null;
        String id = extractAttachmentId(attachmentId);
        if (id == null) return null;
        File temp = null;
        try {
            File dir = attachmentCacheDir(context);
            File target = new File(dir, id + ".bin");
            temp = File.createTempFile("cache-", ".tmp", dir);
            try (OutputStream out = new FileOutputStream(temp)) {
                out.write(data);
            }
            if (target.exists()) target.delete();
            if (!temp.renameTo(target)) {
                temp.delete();
                return null;
            }
            pruneAttachmentCache(dir);
            return target;
        } catch (Exception ignored) {
            if (temp != null && temp.exists()) temp.delete();
            return null;
        }
    }

    private static void pruneAttachmentCache(File dir) {
        File[] files = dir.listFiles();
        if (files == null || files.length == 0) return;
        long total = 0L;
        for (File f : files) {
            if (f.isFile()) total += f.length();
        }
        if (total <= MAX_ATTACHMENT_CACHE_BYTES) return;
        java.util.Arrays.sort(files, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
        for (File f : files) {
            if (total <= MAX_ATTACHMENT_CACHE_BYTES * 3 / 4) break;
            if (!f.isFile()) continue;
            long len = f.length();
            if (f.delete()) total -= len;
        }
    }

    public static Bitmap getCachedBitmap(String url, int maxDimPx) {
        if (url == null || url.trim().isEmpty()) return null;
        Bitmap hit = BITMAP_CACHE.get(url.trim() + "@" + maxDimPx);
        if (hit != null && !hit.isRecycled()) return hit;
        return null;
    }

    public static File fetchAttachment(Context context, PocketStore store, String rawPath) throws Exception {
        if (rawPath == null || rawPath.trim().isEmpty()) throw new IOException("附件地址无效");
        String norm = normalizeApiPath(rawPath.trim());
        int q = norm.indexOf('?');
        String cleanPath = q >= 0 ? norm.substring(0, q) : norm;
        if (!cleanPath.matches("/api/attachments/[a-zA-Z0-9_-]{1,128}")) throw new IOException("附件地址无效");
        String attId = extractAttachmentId(cleanPath);
        File cached = getCachedAttachment(context, attId);
        if (cached != null) return cached;

        File directory = attachmentCacheDir(context);
        File target = new File(directory, attId + ".bin");
        Exception failure = new IOException("未配置地址");
        for (PocketHttp.Endpoint endpoint : PocketHttp.candidateEndpoints(store)) {
            File temp = File.createTempFile("attachment-", ".tmp", directory);
            boolean ready = false;
            HttpURLConnection connection = null;
            try {
                connection = PocketHttp.open(context, store, endpoint, cleanPath, "GET", 6000, 25000);
                int code = connection.getResponseCode();
                if (code != 200) throw new IOException("HTTP " + code);
                long size = 0;
                try (InputStream input = connection.getInputStream(); OutputStream output = new FileOutputStream(temp)) {
                    byte[] buffer = new byte[32 * 1024];
                    int length;
                    while ((length = input.read(buffer)) != -1) {
                        size += length;
                        if (size > 20L * 1024 * 1024) throw new IOException("附件超过 20 MiB");
                        output.write(buffer, 0, length);
                    }
                }
                long expectedLen = connection.getContentLengthLong();
                if (size == 0 || (expectedLen > 0 && size != expectedLen)) {
                    throw new IOException("附件下载未完成");
                }
                if (target.exists()) target.delete();
                if (!temp.renameTo(target)) {
                    throw new IOException("无法写入附件缓存");
                }
                ready = true;
                store.put("last_good_base", endpoint.baseUrl);
                store.put("last_good_channel", endpoint.channel);
                pruneAttachmentCache(directory);
                return target;
            } catch (IOException error) {
                failure = error;
            } finally {
                if (connection != null) connection.disconnect();
                if (!ready && temp.exists()) temp.delete();
            }
        }
        throw failure;
    }

    public static Bitmap fetchBitmap(Context context, PocketStore store, String relativeOrFullUrl, int maxDimPx) throws Exception {
        if (relativeOrFullUrl == null || relativeOrFullUrl.trim().isEmpty()) return null;
        String cleanUrl = relativeOrFullUrl.trim();
        if ("null".equalsIgnoreCase(cleanUrl)) return null;
        String cacheKey = cleanUrl + "@" + maxDimPx;
        Bitmap hit = BITMAP_CACHE.get(cacheKey);
        if (hit != null && !hit.isRecycled()) return hit;

        File localCached = getCachedAttachment(context, cleanUrl);
        if (localCached != null) {
            Bitmap localBmp = decodeSampledBitmapFromFile(localCached, maxDimPx);
            if (localBmp != null) {
                BITMAP_CACHE.put(cacheKey, localBmp);
                return localBmp;
            }
        }

        ArrayList<PocketHttp.Endpoint> eps = PocketHttp.candidateEndpoints(store);
        if (eps.isEmpty()) throw new IOException("未配置地址");
        String normalizedPath = normalizeApiPath(cleanUrl);
        Exception lastErr = null;
        for (PocketHttp.Endpoint ep : eps) {
            String path = normalizedPath;
            if (cleanUrl.startsWith(ep.baseUrl)) {
                path = cleanUrl.substring(ep.baseUrl.length());
            }
            if (!path.startsWith("/")) path = "/" + path;
            HttpURLConnection conn = null;
            try {
                conn = PocketHttp.open(context, store, ep, path, "GET", 6000, 20000);
                int code = conn.getResponseCode();
                if (code == 404 || (code >= 400 && code < 500)) {
                    lastErr = new IOException("HTTP " + code);
                    continue;
                }
                if (code < 200 || code >= 300) {
                    lastErr = new IOException("HTTP " + code);
                    continue;
                }
                ByteArrayOutputStream buf = new ByteArrayOutputStream();
                try (InputStream in = conn.getInputStream()) {
                    byte[] chunk = new byte[8192];
                    int n;
                    while ((n = in.read(chunk)) != -1) {
                        buf.write(chunk, 0, n);
                        if (buf.size() > 16 * 1024 * 1024) throw new IOException("图片过大");
                    }
                }
                byte[] rawBytes = buf.toByteArray();
                Bitmap bmp = decodeSampledBitmap(rawBytes, maxDimPx);
                if (bmp != null) {
                    BITMAP_CACHE.put(cacheKey, bmp);
                    String attId = extractAttachmentId(path);
                    if (attId != null && !path.contains("?thumb=")) {
                        cacheAttachmentBytes(context, attId, rawBytes);
                    }
                    return bmp;
                }
                throw new IOException("图片解码失败");
            } catch (Exception e) {
                lastErr = e;
            } finally {
                if (conn != null) conn.disconnect();
            }
        }
        throw lastErr != null ? lastErr : new IOException("图片加载失败");
    }

    private static Bitmap decodeSampledBitmapFromFile(File file, int maxDimPx) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(file.getAbsolutePath(), bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
        int sample = 1;
        while (maxDimPx > 0 && (bounds.outWidth / sample > maxDimPx || bounds.outHeight / sample > maxDimPx)) {
            sample *= 2;
        }
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = sample;
        return BitmapFactory.decodeFile(file.getAbsolutePath(), opts);
    }

    private static String normalizeApiPath(String url) {
        int apiIdx = url.indexOf("/api/");
        if (apiIdx >= 0) return url.substring(apiIdx);
        return url;
    }

    public static Bitmap decodeSampledBitmap(byte[] raw, int maxDimPx) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(raw, 0, raw.length, bounds);
        int sample = 1;
        int w = bounds.outWidth;
        int h = bounds.outHeight;
        while (maxDimPx > 0 && (w / sample > maxDimPx || h / sample > maxDimPx)) {
            sample *= 2;
        }
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = sample;
        return BitmapFactory.decodeByteArray(raw, 0, raw.length, opts);
    }
}
