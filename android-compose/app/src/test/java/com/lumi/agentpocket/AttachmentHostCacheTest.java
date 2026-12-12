package com.lumi.agentpocket;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.file.Files;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.*;

public class AttachmentHostCacheTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void sameAttachmentIdOnTwoHostsRetainsBothFilesAndIgnoresUnownedCache() throws Exception {
        File root = temp.getRoot();
        File legacy = new File(temp.newFolder("attachment-cache"), "att-test.bin");
        Files.write(legacy.toPath(), new byte[]{9});
        String first = "default";
        String second = "2f83ce60-6043-491b-abdd-e52c7bdb7f31";
        String url = "/api/attachments/att-test?download=1";
        assertNull(PocketAttachmentClient.getCachedAttachment(root, first, url));
        PocketAttachmentClient.cacheAttachmentBytes(root, first, "att-test", new byte[]{1});
        assertNull(PocketAttachmentClient.getCachedAttachment(root, second, url));
        PocketAttachmentClient.cacheAttachmentBytes(root, second, "att-test", new byte[]{2});
        assertArrayEquals(new byte[]{1}, Files.readAllBytes(PocketAttachmentClient.getCachedAttachment(root, first, url).toPath()));
        assertArrayEquals(new byte[]{2}, Files.readAllBytes(PocketAttachmentClient.getCachedAttachment(root, second, url).toPath()));
        assertArrayEquals(new byte[]{9}, Files.readAllBytes(legacy.toPath()));
    }

    @Test public void thumbnailIdentityIncludesHostAndDimensions() {
        String url = "/api/attachments/att-test?thumb=1";
        String a = PocketAttachmentClient.bitmapKey("default", url, 640);
        assertNotEquals(a, PocketAttachmentClient.bitmapKey("pc2", url, 640));
        assertNotEquals(a, PocketAttachmentClient.bitmapKey("default", url, 96));
    }

    @Test public void mobileAttachmentAccepts64MiBButRejectsOneMoreByte() throws Exception {
        long limit = 64L * 1024 * 1024;
        assertEquals(200, MobileTransport.responseCode(response(limit)));
        assertThrows(IOException.class, () -> MobileTransport.responseCode(response(limit + 1)));
    }

    @Test public void streamAccepts64MiBAndRejectsOverflowAndTruncation() throws Exception {
        int limit = 64 * 1024 * 1024;
        OutputStream sink = OutputStream.nullOutputStream();
        PocketAttachmentClient.copyAttachment(stream(limit), sink, limit);
        assertThrows(IOException.class, () -> PocketAttachmentClient.copyAttachment(stream(limit + 1), sink, -1));
        assertThrows(IOException.class, () -> PocketAttachmentClient.copyAttachment(stream(1024), sink, limit));
    }

    private InputStream stream(int size) {
        return new InputStream() {
            int remaining = size;
            @Override public int read() { return remaining-- > 0 ? 0 : -1; }
            @Override public int read(byte[] buffer, int offset, int length) {
                if (remaining <= 0) return -1;
                int count = Math.min(remaining, length);
                remaining -= count;
                return count;
            }
        };
    }

    private HttpURLConnection response(long length) throws Exception {
        return new HttpURLConnection(new URL("http://localhost/m/v1/download/attachment/attachments/att-test")) {
            @Override public int getResponseCode() { return 200; }
            @Override public String getContentType() { return "application/octet-stream"; }
            @Override public long getContentLengthLong() { return length; }
            @Override public void disconnect() {}
            @Override public void connect() {}
            @Override public boolean usingProxy() { return false; }
        };
    }
}
