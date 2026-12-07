package com.lumi.agentpocket;

import android.content.Context;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.security.cert.Certificate;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;

/**
 * Package-private TLS, mTLS certificate persistence/caching, app-key resolution,
 * and channel-aware cleartext transport security policy for {@link PocketHttp}.
 */
final class PocketHttpTls {
    private static final String IMPORTED_MTLS_CERT_FILE = "mtls_client.p12";
    private static final String IMPORTED_MTLS_CA_FILE = "mtls_ca.pem";
    private static final String STORE_KEY_APP_KEY = "app_key";
    private static final String STORE_KEY_MTLS_P12_PASS = "mtls_p12_pass";

    // Guarded by PocketHttp.class monitor to preserve facade synchronization semantics.
    private static final Map<String, SSLSocketFactory> mtlsByHost = new HashMap<>();

    private PocketHttpTls() {}

    static String resolveAppKey(String runtimeOverride, String buildDefault) {
        String runtime = runtimeOverride == null ? "" : runtimeOverride.trim();
        if (!runtime.isEmpty()) return runtime;
        return buildDefault == null ? "" : buildDefault.trim();
    }

    static String activeAppKey(PocketStore store) {
        String runtime = store == null ? "" : store.get(STORE_KEY_APP_KEY, "");
        return resolveAppKey(runtime, store == null || "default".equals(store.hostId) ? BuildConfigLocal.APP_KEY : "");
    }

    static void invalidateMtlsCache() {
        synchronized (PocketHttp.class) {
            mtlsByHost.clear();
        }
    }

    private static File credentialFile(Context context, String hostId, String name) {
        return new File(context.getFilesDir(), "default".equals(hostId) ? name : hostId + "-" + name);
    }

    static boolean hasImportedMtlsCert(Context context) {
        if (context == null) return false;
        File file = credentialFile(context, PairedHostRegistry.activeId(context), IMPORTED_MTLS_CERT_FILE);
        return file.isFile() && file.length() > 0L;
    }

    static boolean hasBuiltInMtlsCert(Context context) {
        if (context == null || !"default".equals(PairedHostRegistry.activeId(context))) return false;
        try (InputStream ignored = context.getAssets().open("client.p12")) {
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    static void importMtlsCert(Context context, PocketStore store, byte[] p12Bytes, String password) throws Exception {
        if (context == null) throw new IllegalArgumentException("Context is required");
        if (p12Bytes == null || p12Bytes.length == 0) {
            throw new IllegalArgumentException("Certificate file is empty");
        }
        String safePass = password == null ? "" : password;
        char[] passChars = safePass.toCharArray();

        // Validate PKCS12 keystore & password BEFORE persisting to filesDir/store.
        KeyStore ks = KeyStore.getInstance("PKCS12");
        try (InputStream in = new ByteArrayInputStream(p12Bytes)) {
            ks.load(in, passChars);
        }
        if (ks.size() <= 0) {
            throw new IllegalArgumentException("Certificate keystore contains no entries");
        }
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(ks, passChars);

        File dir = context.getFilesDir();
        if (dir != null && !dir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
        File target = credentialFile(context, store != null ? store.hostId : PairedHostRegistry.activeId(context), IMPORTED_MTLS_CERT_FILE);
        File tmp = new File(target.getPath() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(p12Bytes);
            out.getFD().sync();
        }
        if (!tmp.renameTo(target)) {
            try (FileOutputStream out = new FileOutputStream(target)) {
                out.write(p12Bytes);
                out.getFD().sync();
            } finally {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
            }
        }
        if (store != null) {
            store.put(STORE_KEY_MTLS_P12_PASS, safePass);
        }
        PocketHttp.invalidateMtlsCache();
    }

    static void clearImportedMtlsCert(Context context, PocketStore store) {
        if (context != null) {
            File target = credentialFile(context, store != null ? store.hostId : PairedHostRegistry.activeId(context), IMPORTED_MTLS_CERT_FILE);
            if (target.exists()) {
                //noinspection ResultOfMethodCallIgnored
                target.delete();
            }
        }
        if (store != null) {
            store.put(STORE_KEY_MTLS_P12_PASS, "");
        }
        PocketHttp.invalidateMtlsCache();
    }

    static SSLSocketFactory mtlsSocketFactory(Context context) throws Exception {
        synchronized (PocketHttp.class) {
            try (PocketStore store = new PocketStore(context)) {
                return mtlsSocketFactory(context, store);
            }
        }
    }

    static SSLSocketFactory mtlsSocketFactory(Context context, PocketStore store) throws Exception {
        synchronized (PocketHttp.class) {
            if (store == null) return mtlsSocketFactory(context);
            SSLSocketFactory cached = mtlsByHost.get(store.hostId);
            if (cached != null) return cached;
            KeyStore ks = KeyStore.getInstance("PKCS12");
            File imported = credentialFile(context, store.hostId, IMPORTED_MTLS_CERT_FILE);
            char[] pass;
            if (imported.isFile() && imported.length() > 0L) {
                String storedPass = store.get(STORE_KEY_MTLS_P12_PASS, "");
                pass = storedPass == null ? new char[0] : storedPass.toCharArray();
                try (InputStream in = new FileInputStream(imported)) {
                    ks.load(in, pass);
                }
            } else if ("default".equals(store.hostId)) {
                String builtInPass = BuildConfigLocal.P12_PASSWORD == null ? "" : BuildConfigLocal.P12_PASSWORD;
                pass = builtInPass.toCharArray();
                try (InputStream in = context.getAssets().open("client.p12")) {
                    ks.load(in, pass);
                }
            } else {
                pass = new char[0];
                ks.load(null, pass);
            }
            KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            kmf.init(ks, pass);

            TrustManager[] trustManagers = buildTrustManagers(context, store.hostId);

            SSLContext sc = SSLContext.getInstance("TLS");
            sc.init(kmf.getKeyManagers(), trustManagers, new SecureRandom());
            SSLSocketFactory factory = sc.getSocketFactory();
            mtlsByHost.put(store.hostId, factory);
            return factory;
        }
    }

    private static TrustManager[] buildTrustManagers(Context context, String hostId) throws Exception {
        TrustManagerFactory defaultTmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        defaultTmf.init((KeyStore) null);
        File customCaFile = credentialFile(context, hostId, IMPORTED_MTLS_CA_FILE);
        if (!customCaFile.isFile() || customCaFile.length() <= 0L) {
            return defaultTmf.getTrustManagers();
        }
        CertificateFactory cf = CertificateFactory.getInstance("X.509");
        Collection<? extends Certificate> certs;
        try (InputStream caIn = new FileInputStream(customCaFile)) {
            certs = cf.generateCertificates(caIn);
        }
        if (certs == null || certs.isEmpty()) {
            return defaultTmf.getTrustManagers();
        }
        KeyStore customTrustStore = KeyStore.getInstance(KeyStore.getDefaultType());
        customTrustStore.load(null, null);
        int idx = 0;
        for (Certificate cert : certs) {
            customTrustStore.setCertificateEntry("custom_ca_" + (idx++), cert);
        }
        TrustManagerFactory customTmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        customTmf.init(customTrustStore);

        X509TrustManager systemTm = findX509TrustManager(defaultTmf.getTrustManagers());
        X509TrustManager customTm = findX509TrustManager(customTmf.getTrustManagers());
        if (systemTm != null && customTm != null) {
            return new TrustManager[]{new CompositeX509TrustManager(systemTm, customTm)};
        }
        return customTmf.getTrustManagers();
    }

    private static X509TrustManager findX509TrustManager(TrustManager[] managers) {
        if (managers == null) return null;
        for (TrustManager tm : managers) {
            if (tm instanceof X509TrustManager) return (X509TrustManager) tm;
        }
        return null;
    }

    private static final class CompositeX509TrustManager implements X509TrustManager {
        private final X509TrustManager primary;
        private final X509TrustManager secondary;

        CompositeX509TrustManager(X509TrustManager primary, X509TrustManager secondary) {
            this.primary = primary;
            this.secondary = secondary;
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            try {
                primary.checkClientTrusted(chain, authType);
            } catch (CertificateException primaryErr) {
                secondary.checkClientTrusted(chain, authType);
            }
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            try {
                primary.checkServerTrusted(chain, authType);
            } catch (CertificateException primaryErr) {
                secondary.checkServerTrusted(chain, authType);
            }
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            List<X509Certificate> out = new ArrayList<>();
            X509Certificate[] p = primary.getAcceptedIssuers();
            if (p != null) Collections.addAll(out, p);
            X509Certificate[] s = secondary.getAcceptedIssuers();
            if (s != null) Collections.addAll(out, s);
            return out.toArray(new X509Certificate[0]);
        }
    }

    /**
     * Channel-aware transport security policy for all outbound HTTP(S) connections:
     * - https:// -> always permitted (with a valid non-empty host).
     * - http:// on "direct_mtls" or "relay" (or any unknown channel) -> HARD-REJECTED!
     * - http:// on "lan" -> ONLY permitted for loopback (127.0.0.0/8, localhost, ::1),
     *   RFC1918 private LAN (10.0.0.0/8, 172.16.0.0/12, 192.168.0.0/16),
     *   link-local (169.254.0.0/16, fe80::/10), IPv6 ULA (fc00::/7),
     *   Tailscale CGNAT (100.64.0.0/10), or mDNS *.local hosts (LAN direct only).
     * - Leading-zero IPv4 octets (e.g. 010.8.8.8) and any public IP/domain -> HARD-REJECTED.
     */
    static boolean isEndpointTransportPermitted(String channel, String url) {
        if (url == null) return false;
        String trimmed = url.trim();
        if (trimmed.isEmpty()) return false;
        URI uri;
        try {
            uri = URI.create(trimmed);
        } catch (IllegalArgumentException ignored) {
            return false;
        }
        String scheme = uri.getScheme();
        if (scheme == null) return false;
        String rawHost = uri.getHost();
        if (rawHost == null || rawHost.isEmpty()) return false;

        if ("https".equalsIgnoreCase(scheme)) {
            return true;
        }
        if (!"http".equalsIgnoreCase(scheme)) {
            return false;
        }
        if (!"lan".equals(channel)) {
            return false;
        }

        String host = rawHost.trim().toLowerCase(Locale.ROOT);
        if (host.startsWith("[") && host.endsWith("]") && host.length() > 2) {
            host = host.substring(1, host.length() - 1);
        }
        int zoneIdx = host.indexOf('%');
        if (zoneIdx >= 0) {
            host = host.substring(0, zoneIdx);
        }
        if (host.endsWith(".")) {
            host = host.substring(0, host.length() - 1);
        }
        if (host.isEmpty()) return false;

        if ("localhost".equals(host)) {
            return true;
        }
        if (host.endsWith(".local") && host.length() > ".local".length() && !host.startsWith(".")) {
            return true;
        }
        if (host.indexOf(':') >= 0) {
            return isPrivateOrLoopbackIpv6(host);
        }
        return isPrivateOrLoopbackIpv4(host);
    }

    static boolean isCleartextEndpointPermitted(String url) {
        return isEndpointTransportPermitted("lan", url);
    }

    private static boolean isPrivateOrLoopbackIpv4(String host) {
        int[] octets = parseStrictIpv4Octets(host);
        if (octets == null) return false;
        int a = octets[0];
        int b = octets[1];
        if (a == 127) return true;                          // Loopback 127.0.0.0/8
        if (a == 10) return true;                           // RFC1918 10.0.0.0/8
        if (a == 172 && b >= 16 && b <= 31) return true;    // RFC1918 172.16.0.0/12
        if (a == 192 && b == 168) return true;              // RFC1918 192.168.0.0/16
        if (a == 169 && b == 254) return true;              // Link-local 169.254.0.0/16
        if (a == 100 && b >= 64 && b <= 127) return true;   // Tailscale CGNAT 100.64.0.0/10
        return false;
    }

    static int[] parseStrictIpv4Octets(String host) {
        String[] parts = host.split("\\.", -1);
        if (parts.length != 4) return null;
        int[] octets = new int[4];
        for (int i = 0; i < 4; i++) {
            String p = parts[i];
            if (p.isEmpty() || p.length() > 3 || (p.length() > 1 && p.charAt(0) == '0')) return null;
            int val = 0;
            for (int j = 0; j < p.length(); j++) {
                char c = p.charAt(j);
                if (c < '0' || c > '9') return null;
                val = val * 10 + (c - '0');
            }
            if (val < 0 || val > 255) return null;
            octets[i] = val;
        }
        return octets;
    }

    private static boolean isPrivateOrLoopbackIpv6(String host) {
        if ("::1".equals(host) || "0:0:0:0:0:0:0:1".equals(host)) {
            return true;
        }
        if (host.startsWith("::ffff:")) {
            return isPrivateOrLoopbackIpv4(host.substring("::ffff:".length()));
        }
        // Parse first 16-bit hextet for ULA (fc00::/7) and link-local (fe80::/10)
        int colon = host.indexOf(':');
        if (colon <= 0 || colon > 4) return false;
        int firstHextet;
        try {
            firstHextet = Integer.parseInt(host.substring(0, colon), 16);
        } catch (NumberFormatException ignored) {
            return false;
        }
        // fc00::/7 => 0xfc00..0xfdff
        if ((firstHextet & 0xfe00) == 0xfc00) return true;
        // fe80::/10 => 0xfe80..0xfebf
        if ((firstHextet & 0xffc0) == 0xfe80) return true;
        return false;
    }

    static void validateEndpointTransportSecurity(String url) throws IOException {
        validateEndpointTransportSecurity("lan", url);
    }

    static void validateEndpointTransportSecurity(String channel, String url) throws IOException {
        if (!isEndpointTransportPermitted(channel, url)) {
            if ("direct_mtls".equals(channel) || "relay".equals(channel)) {
                throw new PocketHttp.CleartextNotPermittedException(
                        "Channel " + channel + " strictly requires HTTPS; cleartext HTTP is forbidden"
                );
            }
            throw new PocketHttp.CleartextNotPermittedException(
                    "Cleartext HTTP is only permitted for local Wi-Fi, loopback, .local, or Tailscale private networks; use HTTPS or Cloud Relay for public endpoints"
            );
        }
    }
}
