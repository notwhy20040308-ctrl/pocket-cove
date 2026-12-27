package com.lumi.agentpocket;

import android.content.Context;
import java.io.*;
import java.net.HttpURLConnection;

/**
 * Signed APK / bsdiff delta downloader with HTTP Range resume, size limit, and SHA-256 verification.
 */
public final class PocketUpdateDownloader {
    public static final class UpdateArtifactRejected extends IOException {
        public UpdateArtifactRejected(String message) { super(message); }
    }

    public interface DownloadProgressListener {
        void onProgress(long downloadedBytes, long totalBytes);
    }

    /**
     * Downloads a signed APK or delta patch from /api/app/updates/:versionCode/... with HTTP Range resume,
     * strict byte-length check, and SHA-256 verification.
     */
    public static File downloadAppUpdate(
            Context context,
            PocketStore store,
            String downloadPath,
            long expectedBytes,
            String expectedSha256,
            long versionCode,
            DownloadProgressListener listener
    ) throws Exception {
        String channel = (downloadPath != null && downloadPath.endsWith("?channel=dev")) ? "dev" : "stable";
        return downloadAppUpdate(context, store, downloadPath, expectedBytes, expectedSha256, versionCode, channel, listener);
    }

    /**
     * Downloads a signed APK or delta patch from /api/app/updates/:versionCode/... with HTTP Range resume,
     * strict byte-length check, channel isolation, and SHA-256 verification.
     */
    public static File downloadAppUpdate(
            Context context,
            PocketStore store,
            String downloadPath,
            long expectedBytes,
            String expectedSha256,
            long versionCode,
            String releaseChannel,
            DownloadProgressListener listener
    ) throws Exception {
        boolean isDev = "dev".equals(releaseChannel);
        String suffix = isDev ? "?channel=dev" : "";
        String prefix = "/api/app/updates/" + versionCode + "/";
        boolean delta = expectedSha256 != null && (prefix + "delta/" + expectedSha256 + suffix).equals(downloadPath);
        if (versionCode < 1 || (!delta && !(prefix + "apk" + suffix).equals(downloadPath))) {
            throw new IOException("更新包下载地址无效");
        }
        if (expectedBytes < 1 || expectedBytes > 200L * 1024 * 1024) {
            throw new IOException("更新包大小超出安全范围");
        }
        if (expectedSha256 == null || !expectedSha256.matches("[a-f0-9]{64}")) {
            throw new IOException("更新包校验摘要格式无效");
        }
        File dir = new File(context.getCacheDir(), "app-updates");
        if (!dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory()) {
            throw new IOException("无法创建更新缓存目录");
        }
        String chPrefix = isDev ? "agent-pocket-dev-" : "agent-pocket-";
        String filename = chPrefix + versionCode + (delta ? "-" + expectedSha256 + ".bsdiff" : ".apk");
        File finalApk = new File(dir, filename);
        if (finalApk.isFile() && finalApk.length() == expectedBytes && expectedSha256.equals(PocketHttp.sha256File(finalApk))) {
            if (listener != null) listener.onProgress(expectedBytes, expectedBytes);
            return finalApk;
        }
        File[] existing = dir.listFiles();
        if (existing != null) {
            String currentPrefix = chPrefix + versionCode;
            for (File f : existing) {
                String name = f.getName();
                boolean belongsToChannel = isDev
                        ? name.startsWith("agent-pocket-dev-")
                        : (name.startsWith("agent-pocket-") && !name.startsWith("agent-pocket-dev-"));
                if (belongsToChannel &&
                        !name.startsWith(currentPrefix + ".") && !name.startsWith(currentPrefix + "-")) {
                    f.delete();
                }
            }
        }
        File partFile = new File(dir, filename + ".part");
        Exception failure = new IOException("尚未配置电脑网关地址");
        UpdateArtifactRejected unavailable = null;
        boolean receivedArtifact = false;
        java.util.ArrayList<PocketHttp.Endpoint> eps = PocketHttp.orderedCandidatesForRequest(context, store);
        for (PocketHttp.Endpoint endpoint : eps) {
            HttpURLConnection conn = null;
            try {
                long resumeOffset = (partFile.isFile() && partFile.length() > 0 && partFile.length() < expectedBytes)
                        ? partFile.length() : 0L;
                java.util.Map<String,String> headers = new java.util.HashMap<>();
                if (resumeOffset > 0L) {
                    headers.put("Range", "bytes=" + resumeOffset + "-");
                    headers.put("If-Range", "\"" + expectedSha256 + "\"");
                }
                conn = PocketHttp.open(context, store, endpoint, downloadPath, "GET", 8000, 45000, headers);
                int code = MobileTransport.responseCode(conn,headers);
                boolean append = false;
                if (code == 206 && resumeOffset > 0L) {
                    String expectedRange = "bytes " + resumeOffset + "-" + (expectedBytes - 1) + "/" + expectedBytes;
                    if (!expectedRange.equals(conn.getHeaderField("Content-Range")) ||
                            !("\"" + expectedSha256 + "\"").equals(conn.getHeaderField("ETag"))) {
                        partFile.delete();
                        throw new UpdateArtifactRejected("下载续传指纹不匹配");
                    }
                    append = true;
                } else if (code == 200) {
                    resumeOffset = 0L;
                    append = false;
                } else if (code == 416) {
                    partFile.delete();
                    throw new IOException("断点续传区间失效，请重试");
                } else if (code == 404 || code == 410) {
                    unavailable = new UpdateArtifactRejected("更新文件当前不可用");
                    continue;
                } else {
                    throw new IOException("下载更新包失败 (HTTP " + code + ")");
                }
                receivedArtifact = true;
                long written = resumeOffset;
                if (listener != null) listener.onProgress(written, expectedBytes);
                try (InputStream input = conn.getInputStream();
                     OutputStream output = new FileOutputStream(partFile, append)) {
                    byte[] buffer = new byte[32 * 1024];
                    int len;
                    long lastEmit = 0L;
                    while ((len = input.read(buffer)) != -1) {
                        written += len;
                        if (written > expectedBytes) {
                            partFile.delete();
                            throw new UpdateArtifactRejected("更新文件大小超过发布声明");
                        }
                        output.write(buffer, 0, len);
                        long nowMs = System.currentTimeMillis();
                        if (listener != null && (nowMs - lastEmit >= 120L || written == expectedBytes)) {
                            lastEmit = nowMs;
                            listener.onProgress(written, expectedBytes);
                        }
                    }
                }
                if (written != expectedBytes) {
                    throw new IOException("安装包下载未完成，可继续续传");
                }
                String actualSha = PocketHttp.sha256File(partFile);
                if (!expectedSha256.equals(actualSha)) {
                    partFile.delete();
                    throw new UpdateArtifactRejected("更新文件 SHA-256 校验失败");
                }
                if (finalApk.exists()) finalApk.delete();
                if (!partFile.renameTo(finalApk)) {
                    throw new IOException("无法保存已校验的安装包");
                }
                PocketHttp.rememberSuccessfulRoute(store, eps.get(0), endpoint);
                if (listener != null) listener.onProgress(expectedBytes, expectedBytes);
                return finalApk;
            } catch (UpdateArtifactRejected err) {
                partFile.delete();
                if (delta) throw err;
                failure = err;
            } catch (IOException err) {
                failure = err;
            } finally {
                if (conn != null) conn.disconnect();
            }
        }
        if (unavailable != null && !receivedArtifact) {
            partFile.delete();
            throw unavailable;
        }
        throw failure;
    }
}
