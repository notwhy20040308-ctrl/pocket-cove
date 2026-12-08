package com.lumi.agentpocket

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64

class UpdateDeltaValidationTest {
    private fun fixture(): File {
        val input = System.getenv("POCKET_UPDATE_FIXTURE")
        assumeTrue("Set POCKET_UPDATE_FIXTURE to the output of app_delta_e2e.py", !input.isNullOrBlank())
        return File(input!!)
    }

    @Test
    fun verifiesReleaseAndRebuildsExactSignedApk() {
        val d = fixture()
        val json = JSONObject(File(d, "manifest.json").readText())
        val release = AppUpdater.parseManifest(json)!!
        val baseVersion = requireNotNull(System.getenv("POCKET_UPDATE_BASE_VERSION")).toLong()
        val root = File(d, "trusted-root.txt").readText().trim()
        val delta = UpdateDelta.offer(root, json, release, baseVersion, System.currentTimeMillis())!!.delta!!
        assertTrue(delta.bytes < release.bytes)
        val out = File.createTempFile("pocket-rebuilt", ".apk", d)
        try {
            UpdateDelta.rebuild(File(d, "installed.apk"), File(d, "target.bsdiff"), out, release.bytes)
            assertEquals(release.bytes, out.length())
            assertEquals(release.sha256, sha256(out))
            assertEquals(sha256(File(d, "target.apk")), sha256(out))
        } finally {
            out.delete()
        }
    }

    @Test
    fun rejectsTamperedClaimsAndTruncatedPatch() {
        val d = fixture()
        val json = JSONObject(File(d, "manifest.json").readText())
        val release = AppUpdater.parseManifest(json)!!
        val baseVersion = requireNotNull(System.getenv("POCKET_UPDATE_BASE_VERSION")).toLong()
        val now = System.currentTimeMillis()
        val root = File(d, "trusted-root.txt").readText().trim()
        assertNull(UpdateDelta.offer(root, json, release.copy(sha256 = "0".repeat(64)), baseVersion, now))
        assertNull(UpdateDelta.offer(root, json, release, baseVersion, Long.MAX_VALUE))
        assertNull(UpdateDelta.offer(root, json, release, baseVersion - 1, now)!!.delta)
        json.getJSONObject("signedUpdate").getJSONObject("release").put("signature", "AAAA")
        assertNull(UpdateDelta.offer(root, json, release, baseVersion, now))

        val out = File.createTempFile("pocket-bad-output", ".apk", d)
        val invalid = File.createTempFile("pocket-truncated", ".bsdiff", d)
        try {
            File(d, "target.bsdiff").inputStream().use { input ->
                invalid.writeBytes(input.readNBytes(1_024))
            }
            assertTrue(runCatching {
                UpdateDelta.rebuild(File(d, "installed.apk"), invalid, out, release.bytes)
            }.isFailure)
        } finally {
            invalid.delete()
            out.delete()
        }
    }

    private fun sha256(file: File): String {
        val sha = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(65536)
            while (true) {
                val count = input.read(buffer)
                if (count == -1) break
                sha.update(buffer, 0, count)
            }
        }
        return sha.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    }

    @Test
    fun verifiesP384AndLegacyP256OffersAcrossDualRootTrustRing() {
        fun genKey(curve: String) = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec(curve))
        }.generateKeyPair()
        fun b64u(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        fun signJson(priv: PrivateKey, algo: String, payload: JSONObject): JSONObject {
            val raw = payload.toString().toByteArray(Charsets.UTF_8)
            val sig = Signature.getInstance(algo).apply {
                initSign(priv)
                update(raw)
            }.sign()
            return JSONObject().put("payload", b64u(raw)).put("signature", b64u(sig))
        }

        val root256 = genKey("secp256r1")
        val pub256 = genKey("secp256r1")
        val root384 = genKey("secp384r1")
        val pub384 = genKey("secp384r1")
        val untrusted384 = genKey("secp384r1")

        assertEquals("SHA256withECDSA", UpdateDelta.ecdsaAlgorithmFor(root256.public))
        assertEquals("SHA384withECDSA", UpdateDelta.ecdsaAlgorithmFor(root384.public))
        assertEquals("SHA256withECDSA", PocketRelay.signatureAlgorithmForKey(root256.public))
        assertEquals("SHA384withECDSA", PocketRelay.signatureAlgorithmForKey(root384.public))

        val dualRoots = b64u(root256.public.encoded) + "\n" + b64u(root384.public.encoded) + "\n"
        val nowMs = 1_796_270_000_000L
        val releaseManifest = AppUpdater.ReleaseManifest(
            packageName = "com.lumi.agentpocket",
            channel = "stable",
            versionCode = 263L,
            versionName = "1.0.244",
            sha256 = "a".repeat(64),
            signerSha256 = "b".repeat(64),
            bytes = 12_345_678L,
            publishedAt = "2026-12-03T04:00:00+00:00",
            downloadPath = "/api/app/updates/263/apk",
        )
        val deltaSha = "c".repeat(64)
        val baseSha = "d".repeat(64)
        val descriptor = JSONObject()
            .put("schema", 1)
            .put("packageName", releaseManifest.packageName)
            .put("channel", releaseManifest.channel)
            .put("versionCode", releaseManifest.versionCode)
            .put("versionName", releaseManifest.versionName)
            .put("sha256", releaseManifest.sha256)
            .put("signerSha256", releaseManifest.signerSha256)
            .put("bytes", releaseManifest.bytes)
            .put("publishedAt", releaseManifest.publishedAt)
            .put("downloadPath", releaseManifest.downloadPath)
            .put("deltas", JSONArray().put(
                JSONObject()
                    .put("format", "bsdiff40-v1")
                    .put("baseVersionCode", 262L)
                    .put("baseSha256", baseSha)
                    .put("bytes", 500_000L)
                    .put("sha256", deltaSha)
                    .put("downloadPath", "/api/app/updates/263/delta/$deltaSha")
            ))

        // 1. P-384 signed offer verifies against dual-root ring
        val grant384 = signJson(
            root384.private, "SHA384withECDSA",
            JSONObject()
                .put("schema", 1).put("packageName", "com.lumi.agentpocket").put("channel", "stable")
                .put("publicKey", b64u(pub384.public.encoded))
                .put("firstVersion", 262L).put("lastVersion", 99999L).put("expiresAt", "2028-12-03T00:00:00+08:00")
        )
        val offer384Json = JSONObject().put(
            "signedUpdate",
            JSONObject().put("grant", grant384).put("release", signJson(pub384.private, "SHA384withECDSA", descriptor))
        )
        val verified384 = UpdateDelta.offer(dualRoots, offer384Json, releaseManifest, 262L, nowMs)
        assertNotNull("P-384 offer must verify against dual-root ring", verified384)
        assertEquals(deltaSha, verified384?.delta?.sha256)

        // 2. Legacy P-256 signed offer ALSO verifies against dual-root ring
        val grant256 = signJson(
            root256.private, "SHA256withECDSA",
            JSONObject()
                .put("schema", 1).put("packageName", "com.lumi.agentpocket").put("channel", "stable")
                .put("publicKey", b64u(pub256.public.encoded))
                .put("firstVersion", 44L).put("lastVersion", 99999L).put("expiresAt", "2028-12-03T00:00:00+08:00")
        )
        val offer256Json = JSONObject().put(
            "signedUpdate",
            JSONObject().put("grant", grant256).put("release", signJson(pub256.private, "SHA256withECDSA", descriptor))
        )
        assertNotNull("Legacy P-256 offer must still verify during transition", UpdateDelta.offer(dualRoots, offer256Json, releaseManifest, 262L, nowMs))

        // 3. Untrusted P-384 root is rejected
        val badGrant = signJson(
            untrusted384.private, "SHA384withECDSA",
            JSONObject()
                .put("schema", 1).put("packageName", "com.lumi.agentpocket").put("channel", "stable")
                .put("publicKey", b64u(pub384.public.encoded))
                .put("firstVersion", 262L).put("lastVersion", 99999L).put("expiresAt", "2028-12-03T00:00:00+08:00")
        )
        val badOfferJson = JSONObject().put(
            "signedUpdate",
            JSONObject().put("grant", badGrant).put("release", signJson(pub384.private, "SHA384withECDSA", descriptor))
        )
        assertNull("Untrusted P-384 root must be rejected", UpdateDelta.offer(dualRoots, badOfferJson, releaseManifest, 262L, nowMs))

        // 4. Mainline manifest parse/evaluate rejects mismatched channel & downloadPath query suffix
        val mainlineManifestJson = JSONObject()
            .put("channel", AppUpdater.MAINLINE_CHANNEL)
            .put("packageName", "com.lumi.agentpocket")
            .put("versionCode", 263L)
            .put("versionName", "1.0.244")
            .put("bytes", 12_345_678L)
            .put("sha256", "a".repeat(64))
            .put("signerSha256", "b".repeat(64))
            .put("publishedAt", "2026-12-03T04:00:00+00:00")
            .put("downloadPath", "/api/app/updates/263/apk")
        val parsedMainline = AppUpdater.parseManifest(mainlineManifestJson)
        assertNotNull(parsedMainline)
        assertEquals(
            AppUpdater.CheckVerdict.UPDATE_AVAILABLE,
            AppUpdater.evaluateRelease(parsedMainline, "com.lumi.agentpocket", 262L, "b".repeat(64)).verdict
        )
        assertNull(
            AppUpdater.parseManifest(
                JSONObject(mainlineManifestJson.toString()).put("downloadPath", "/api/app/updates/263/apk?channel=dev")
            )
        )
        assertNull(
            AppUpdater.parseManifest(
                JSONObject(mainlineManifestJson.toString())
                    .put("channel", "dev")
                    .put("downloadPath", "/api/app/updates/263/apk?channel=dev")
            )
        )
        assertNull(
            AppUpdater.parseManifest(
                JSONObject(mainlineManifestJson.toString()).put("channel", "dev")
            )
        )
    }
}
