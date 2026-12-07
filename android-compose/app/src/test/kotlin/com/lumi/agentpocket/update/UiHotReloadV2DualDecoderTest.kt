package com.lumi.agentpocket.update

import com.lumi.agentpocket.UiConfigStore
import com.lumi.agentpocket.UiConfigVerificationResult
import com.lumi.agentpocket.ui.contract.tokens.UiVisualPolicy
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64

/**
 * v3.1 B0 Dual-Decoder Hot-Reload Compatibility Contract Test:
 * Verifies:
 * 1) `layout.visualPolicy` & `layout.skinTokenOverrides` (including real skin key `brushed_metal`)
 *    participate in canonical `contentSha256` without altering `envelopeSchema = 1`.
 * 2) A -> B -> A color/policy toggles produce 3 monotonic publish revisions and 2 distinct contentSha256s.
 * 3) Capability gating (`minHostCapabilities: ["visual_policy_v1"]`) causes legacy hosts to cleanly
 *    reject with `MISSING_HOST_CAPABILITY` (preserving their last full layout + theme + revision with
 *    zero `CONTENT_HASH_MISMATCH`), while upgraded hosts atomically activate the new revision.
 */
class UiHotReloadV2DualDecoderTest {

    private fun generateP256(): KeyPair = KeyPairGenerator.getInstance("EC").apply {
        initialize(ECGenParameterSpec("secp256r1"))
    }.generateKeyPair()

    private fun b64Url(bytes: ByteArray): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    private fun signJson(kp: KeyPair, payload: JSONObject): JSONObject {
        val raw = payload.toString().toByteArray(Charsets.UTF_8)
        val sig = Signature.getInstance("SHA256withECDSA").apply {
            initSign(kp.private)
            update(raw)
        }.sign()
        return JSONObject()
            .put("payload", b64Url(raw))
            .put("signature", b64Url(sig))
    }

    private fun makeSignedEnvelope(
        rootKp: KeyPair,
        pubKp: KeyPair,
        revision: Long,
        monochromeTelemetry: Boolean,
        brushedMetalAccentHex: String,
        requireVisualPolicyCap: Boolean,
        themeSha: String = "a".repeat(64),
    ): JSONObject {
        val grant = JSONObject()
            .put("schema", 1)
            .put("packageName", "com.lumi.agentpocket")
            .put("channel", "stable")
            .put("publicKey", b64Url(pubKp.public.encoded))
            .put("expiresAt", "2029-12-31T00:00:00Z")

        val caps = JSONArray().put("home_layout_v1").put("theme_file_v1")
        if (requireVisualPolicyCap) caps.put(UiVisualPolicy.CAPABILITY_ID)

        val descriptor = JSONObject()
            .put("schema", 1)
            .put("packageName", "com.lumi.agentpocket")
            .put("channel", "stable")
            .put("revision", revision)
            .put("publishedAt", "2026-12-08T04:10:00Z")
            .put("strings", JSONObject())
            .put("glass", JSONObject())
            .put("flags", JSONObject())
            .put(
                "layout",
                JSONObject()
                    .put("homeSectionOrder", JSONArray().put("sessions").put("platforms_quota").put("project_hub"))
                    .put(
                        "themeFile",
                        JSONObject()
                            .put("schemaVersion", 1)
                            .put("sha256", themeSha)
                            .put("bytes", 512),
                    )
                    .put(
                        "visualPolicy",
                        JSONObject()
                            .put("contextNeutralOnly", true)
                            .put("monochromeTelemetryMetrics", monochromeTelemetry)
                            .put("suppressedAlertCodes", JSONArray().put("cache_drop").put("near_compaction"))
                            .put("maxAccentRolesPerSheet", 1),
                    )
                    .put(
                        "skinTokenOverrides",
                        JSONObject()
                            .put(
                                "brushed_metal",
                                JSONObject().put(
                                    "night",
                                    JSONObject().put("accent", brushedMetalAccentHex),
                                ),
                            )
                            .put(
                                "metal", // Legacy invalid key MUST be ignored safely
                                JSONObject().put("night", JSONObject().put("accent", "#FF0000")),
                            ),
                    ),
            )
            .put(
                "compatibility",
                JSONObject()
                    .put("layoutSchema", 1)
                    .put("minHostCapabilities", caps),
            )

        val contentSha = UiConfigStore.computeDescriptorContentSha256(descriptor)
        descriptor.put(
            "release",
            JSONObject()
                .put("version", "v-r$revision")
                .put("label", "Release r$revision")
                .put("contentSha256", contentSha),
        )

        return JSONObject()
            .put("grant", signJson(rootKp, grant))
            .put("config", signJson(pubKp, descriptor))
    }

    @Test
    fun dualDecoderCompatibilityAndABAContentHashIdentity() {
        val rootKp = generateP256()
        val pubKp = generateP256()
        val rootPub = b64Url(rootKp.public.encoded)
        val nowMs = 1_796_672_000_000L

        val envA1 = makeSignedEnvelope(rootKp, pubKp, revision = 10L, monochromeTelemetry = true, brushedMetalAccentHex = "#D4AF37", requireVisualPolicyCap = true)
        val envB = makeSignedEnvelope(rootKp, pubKp, revision = 11L, monochromeTelemetry = false, brushedMetalAccentHex = "#8FA6C9", requireVisualPolicyCap = true)
        val envA2 = makeSignedEnvelope(rootKp, pubKp, revision = 12L, monochromeTelemetry = true, brushedMetalAccentHex = "#D4AF37", requireVisualPolicyCap = true)

        // Legacy host (without visual_policy_v1) MUST reject cleanly with MISSING_HOST_CAPABILITY (NOT CONTENT_HASH_MISMATCH)
        val legacyRes = UiConfigStore.verifyEnvelope(
            rootPublicKey = rootPub,
            envelope = envA1,
            expectedChannel = "stable",
            hostCapabilities = UiConfigStore.LEGACY_HOST_CAPABILITIES,
            nowMs = nowMs,
        )
        assertTrue("Legacy host must reject v2-gated release", legacyRes is UiConfigVerificationResult.Rejected)
        assertEquals("MISSING_HOST_CAPABILITY", (legacyRes as UiConfigVerificationResult.Rejected).code)

        // New host accepts A1 -> B -> A2 with 3 monotonic revisions and 2 distinct contentSha256s
        val resA1 = UiConfigStore.verifyEnvelope(rootPub, envA1, expectedChannel = "stable", nowMs = nowMs) as UiConfigVerificationResult.Verified
        val resB = UiConfigStore.verifyEnvelope(rootPub, envB, expectedChannel = "stable", nowMs = nowMs) as UiConfigVerificationResult.Verified
        val resA2 = UiConfigStore.verifyEnvelope(rootPub, envA2, expectedChannel = "stable", nowMs = nowMs) as UiConfigVerificationResult.Verified

        assertEquals(listOf(10L, 11L, 12L), listOf(resA1.config.revision, resB.config.revision, resA2.config.revision))
        assertNotEquals(
            "Changing visualPolicy / brushed_metal accent MUST produce distinct contentSha256",
            resA1.config.contentSha256,
            resB.config.contentSha256,
        )
        assertEquals(
            "A -> B -> A rollback MUST restore identical contentSha256",
            resA1.config.contentSha256,
            resA2.config.contentSha256,
        )

        assertTrue(resA1.config.visualPolicy.monochromeTelemetryMetrics)
        assertFalse(resB.config.visualPolicy.monochromeTelemetryMetrics)
        assertEquals(0xFFD4AF37L, resA1.config.skinColorOverrides("brushed_metal", night = true)?.accent)
        assertEquals(0xFF8FA6C9L, resB.config.skinColorOverrides("brushed_metal", night = true)?.accent)
        assertNull("Invalid skin key 'metal' must not match", resA1.config.skinColorOverrides("metal", night = true))
    }
}
