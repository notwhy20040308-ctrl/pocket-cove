package com.lumi.agentpocket;

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import org.json.JSONObject;
import java.io.IOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.util.Base64;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import static java.nio.charset.StandardCharsets.UTF_8;

public final class PocketRelay {
    private static final class CachedIdentity {
        final PrivateKey privateKey;
        final String publicKeyB64;
        final String deviceId;
        final String signatureAlgorithm;

        CachedIdentity(PrivateKey privateKey, String publicKeyB64, String deviceId, String signatureAlgorithm) {
            this.privateKey = privateKey;
            this.publicKeyB64 = publicKeyB64;
            this.deviceId = deviceId;
            this.signatureAlgorithm = signatureAlgorithm;
        }
    }

    static String signatureAlgorithmForKey(java.security.PublicKey key) {
        if (key instanceof java.security.interfaces.ECPublicKey) {
            int bits = ((java.security.interfaces.ECPublicKey) key).getParams().getOrder().bitLength();
            if (bits >= 384) return "SHA384withECDSA";
        }
        return "SHA256withECDSA";
    }

    private static final ConcurrentHashMap<String, CachedIdentity> IDENTITY_CACHE = new ConcurrentHashMap<>();
    private static final Set<String> REGISTERED = ConcurrentHashMap.newKeySet();
    private static final Object KEY_LOCK = new Object();
    private static final Object PAIR_LOCK = new Object();
    private static final byte[] EMPTY = new byte[0];

    public static boolean validOrigin(String raw) {
        try {
            URI address = URI.create(raw);
            return "https".equalsIgnoreCase(address.getScheme()) && address.getHost() != null
                    && address.getUserInfo() == null && address.getQuery() == null && address.getFragment() == null
                    && (address.getPath().isEmpty() || "/".equals(address.getPath()));
        } catch (IllegalArgumentException error) {
            return false;
        }
    }

    public static boolean validInvite(String invite) {
        return invite.matches("[a-zA-Z0-9_-]{43}");
    }

    private static String b64(byte[] value) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value);
    }

    private static String mac(String invite, String message) throws Exception {
        Mac hmac = Mac.getInstance("HmacSHA256");
        hmac.init(new SecretKeySpec(invite.getBytes(UTF_8), "HmacSHA256"));
        return b64(hmac.doFinal(message.getBytes(UTF_8)));
    }

    private static String hexSha256(byte[] bytes) throws Exception {
        byte[] hash = MessageDigest.getInstance("SHA-256").digest(bytes);
        StringBuilder result = new StringBuilder(64);
        for (byte value : hash) {
            result.append(Character.forDigit((value & 0xff) >>> 4, 16));
            result.append(Character.forDigit(value & 15, 16));
        }
        return result.toString();
    }

    private static CachedIdentity identity(String node) throws Exception {
        CachedIdentity cached = IDENTITY_CACHE.get(node);
        if (cached != null) return cached;
        synchronized (KEY_LOCK) {
            cached = IDENTITY_CACHE.get(node);
            if (cached != null) return cached;
            String alias = "AgentPocket-Relay-v1-" + node;
            KeyStore keys = KeyStore.getInstance("AndroidKeyStore");
            keys.load(null);
            if (!keys.containsAlias(alias)) {
                KeyPairGenerator generator = KeyPairGenerator.getInstance("EC", "AndroidKeyStore");
                generator.initialize(new KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
                        .setAlgorithmParameterSpec(new ECGenParameterSpec("secp256r1"))
                        .setDigests(KeyProperties.DIGEST_SHA256).build());
                generator.generateKeyPair();
            }
            KeyStore.PrivateKeyEntry entry = (KeyStore.PrivateKeyEntry) keys.getEntry(alias, null);
            java.security.PublicKey publicKey = entry.getCertificate().getPublicKey();
            byte[] publicBytes = publicKey.getEncoded();
            CachedIdentity created = new CachedIdentity(
                    entry.getPrivateKey(),
                    b64(publicBytes),
                    hexSha256(publicBytes).substring(0, 32),
                    signatureAlgorithmForKey(publicKey)
            );
            IDENTITY_CACHE.put(node, created);
            return created;
        }
    }

    private static void pair(String base, String invite, String node, String device, String key, String bearer) throws Exception {
        String pairing = base + ":" + device;
        if (REGISTERED.contains(pairing)) return;
        synchronized (PAIR_LOCK) {
            if (REGISTERED.contains(pairing)) return;
            String proof = mac(invite, String.join("\n", "AP-PAIR-V1", node, device, key));
            byte[] body = new JSONObject().put("device", device).put("key", key).put("proof", proof)
                    .toString().getBytes(UTF_8);
            String pairUrl = base + "/api/relay/pair";
            PocketHttp.validateEndpointTransportSecurity("relay", pairUrl);
            HttpURLConnection conn = (HttpURLConnection) new URL(pairUrl).openConnection();
            try {
                conn.setInstanceFollowRedirects(false);
                conn.setConnectTimeout(5500);
                conn.setReadTimeout(14000);
                conn.setRequestMethod("POST");
                conn.setRequestProperty("Authorization", "Bearer " + bearer);
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                conn.setDoOutput(true);
                conn.setFixedLengthStreamingMode(body.length);
                try (OutputStream output = conn.getOutputStream()) { output.write(body); }
                PocketHttp.readJsonResponse(conn);
                REGISTERED.add(pairing);
            } finally {
                conn.disconnect();
            }
        }
    }

    static boolean isAllowedPostTarget(String target) {
        if (target == null) return false;
        if (target.startsWith("/api/pending-interactions/")) {
            return target.matches("/api/pending-interactions/pi_[A-Za-z0-9_-]{1,128}/answer");
        }
        return target.endsWith("/messages")
                || "/api/attachments/relay".equals(target)
                || "/api/agents/sessions".equals(target)
                || target.matches("/api/agents/sessions/(?:codex|antigravity)(?::|%3[aA])[a-zA-Z0-9_.-]{1,128}/slash-commands/execute")
                || target.matches("/api/agents/sessions/(?:codex|antigravity)(?::|%3[aA])[a-zA-Z0-9_-]{1,128}/(?:archive|unarchive)")
                || target.matches("/api/agents/sessions/(?:codex|antigravity)(?::|%3[aA])[a-zA-Z0-9_-]{1,128}/stop")
                || target.matches("/api/agents/sessions/aistudio(?::|%3[aA])[a-zA-Z0-9_.-]{1,128}/turn-action")
                || target.matches("/api/workbench/(?:issues|ideas|batches)")
                || target.matches("/api/workbench/(?:ideas/[A-Za-z0-9_-]{1,128}/promote|batches/[A-Za-z0-9_-]{1,128}/(?:issues|l1|freeze|verify|release))")
                || target.matches("/api/workbench/missions/[A-Za-z0-9_-]{1,128}/(?:settle|halt)");
    }

    static String extractPostOperationId(JSONObject json) {
        if (json == null) return "";
        String[] keys = new String[]{"operationId", "clientOpId", "op_id", "operation_id"};
        for (String key : keys) {
            if (!json.isNull(key)) {
                String value = json.optString(key, "").trim();
                if (!value.isEmpty()) return value;
            }
        }
        return "";
    }

    static void authorize(HttpURLConnection conn, String invite, String base, String method,
                          String target, JSONObject json, byte[] body) throws Exception {
        if (!validOrigin(base)) throw new IOException("中继地址需要使用 HTTPS");
        if (!validInvite(invite)) throw new IOException("请在连接设置里填写中继配对码");
        String operation = "";
        if ("POST".equals(method)) {
            if (json == null || !isAllowedPostTarget(target)) throw new IOException("当前中继不支持该操作");
            operation = extractPostOperationId(json);
            if (operation.isEmpty()) throw new IOException("缺少操作编号");
        }
        String node = mac(invite, "agent-pocket/relay/node/v1");
        String bearer = mac(invite, "agent-pocket/relay/bearer/v1");
        CachedIdentity id = identity(node);
        String device = id.deviceId;
        pair(base, invite, node, device, id.publicKeyB64, bearer);
        String timestamp = Long.toString(System.currentTimeMillis() / 1000);
        String input = String.join("\n", "AP-SIG-V1", device, node, operation, timestamp, method, target,
                hexSha256(body == null ? EMPTY : body));
        byte[] sigBytes;
        try {
            Signature signer = Signature.getInstance(id.signatureAlgorithm);
            signer.initSign(id.privateKey);
            signer.update(input.getBytes(UTF_8));
            sigBytes = signer.sign();
        } catch (Exception firstError) {
            IDENTITY_CACHE.remove(node);
            CachedIdentity refreshed = identity(node);
            Signature retrySigner = Signature.getInstance(refreshed.signatureAlgorithm);
            retrySigner.initSign(refreshed.privateKey);
            retrySigner.update(input.getBytes(UTF_8));
            sigBytes = retrySigner.sign();
            device = refreshed.deviceId;
        }
        conn.setRequestProperty("Authorization", "Bearer " + bearer);
        conn.setRequestProperty("X-Pocket-Device-Id", device);
        conn.setRequestProperty("X-Pocket-Timestamp", timestamp);
        conn.setRequestProperty("X-Pocket-Sig", b64(sigBytes));
    }
}
