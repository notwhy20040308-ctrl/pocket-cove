package com.lumi.agentpocket

import java.io.File
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PairingPayloadTest {

    private fun enc(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8.name())

    @Test
    fun parsesLanOnlyUriWithNormalizationAndInferredLanMode() {
        val key = "a1b2c3d4e5f6g7h8i9j0k1l2"
        val uri = "agentpocket://pair?v=1&lan=${enc("http://10.0.0.6:8899///")}&key=$key&host=${enc("DEV-WORKSTATION")}"
        assertTrue(isAgentPocketPairingUri(uri))

        val res = parseAgentPocketPairingUri(uri)
        assertTrue("Expected Valid result, got $res", res is PairingParseResult.Valid)
        val payload = (res as PairingParseResult.Valid).payload
        assertEquals("1", payload.version)
        assertEquals("http://10.0.0.6:8899", payload.lanBase)
        assertEquals("", payload.publicBase)
        assertEquals(key, payload.appKey)
        assertEquals("lan", payload.mode)
        assertEquals("DEV-WORKSTATION", payload.hostLabel)
        assertEquals("a1b2••••k1l2", payload.maskedKey())

        val summary = buildAgentPocketPairingSummary(payload)
        assertTrue(summary.contains("DEV-WORKSTATION"))
        assertTrue(summary.contains("http://10.0.0.6:8899"))
        assertTrue(summary.contains("a1b2••••k1l2"))
        assertFalse("Summary must never leak full appKey", summary.contains(key))
        assertFalse("toString() must never leak full appKey", payload.toString().contains(key))
    }

    @Test
    fun parsesTailscaleHttpAndHttpsEndpoints() {
        val key = "tskey_1234567890abcdef"
        val httpTail = "agentpocket://pair?lan=${enc("http://100.64.12.34:8899/")}&key=$key"
        val httpRes = parseAgentPocketPairingUri(httpTail) as PairingParseResult.Valid
        assertEquals("http://100.64.12.34:8899", httpRes.payload.lanBase)
        assertEquals("lan", httpRes.payload.mode)

        val httpsTail = "agentpocket://pair?lan=${enc("https://dev-host.tail1234.ts.net///")}&key=$key"
        val httpsRes = parseAgentPocketPairingUri(httpsTail) as PairingParseResult.Valid
        assertEquals("https://dev-host.tail1234.ts.net", httpsRes.payload.lanBase)
        assertEquals("lan", httpsRes.payload.mode)

        // Gateway buildPairingUri encodes Tailscale as `ts=` and gateway identity as `gid=`
        val gwUri = "agentpocket://pair?v=1&lan=${enc("http://10.0.0.42:8899")}&ts=${enc("http://100.64.12.34:8899/")}&key=$key&host=WORK-PC&gid=11111111-2222-4333-8444-555555555555"
        val gwRes = parseAgentPocketPairingUri(gwUri) as PairingParseResult.Valid
        assertEquals("http://10.0.0.42:8899", gwRes.payload.lanBase)
        assertEquals("http://100.64.12.34:8899", gwRes.payload.tailscaleUrl)
        assertEquals("auto", gwRes.payload.mode)
        assertEquals("11111111-2222-4333-8444-555555555555", gwRes.payload.gatewayId)
        assertTrue(buildAgentPocketPairingSummary(gwRes.payload).contains("Tailscale: http://100.64.12.34:8899"))

        val tsOnly = parseAgentPocketPairingUri("agentpocket://pair?ts=${enc("http://100.64.12.34:8899")}&key=$key") as PairingParseResult.Valid
        assertEquals("", tsOnly.payload.lanBase)
        assertEquals("http://100.64.12.34:8899", tsOnly.payload.tailscaleUrl)
        assertEquals("lan", tsOnly.payload.mode)

        // Private LAN in ts= is NOT a real remote route -> inferred mode MUST stay "lan"
        val fakeTs = parseAgentPocketPairingUri(
            "agentpocket://pair?lan=${enc("http://192.168.50.6:8899")}&ts=${enc("http://10.1.2.3:8899")}&key=$key"
        ) as PairingParseResult.Valid
        assertEquals("lan", fakeTs.payload.mode)
    }

    @Test
    fun parsesDualLanAndPublicWithAutoModeAndExplicitOverride() {
        val key = "dualkey_0987654321fedcba"
        val dual = "agentpocket://pair?lan=${enc("http://10.0.0.6:8899/")}" +
            "&pub=${enc("https://gateway.example.test:18899/p-abc123///")}&key=$key"
        val autoRes = parseAgentPocketPairingUri(dual) as PairingParseResult.Valid
        assertEquals("http://10.0.0.6:8899", autoRes.payload.lanBase)
        assertEquals("https://gateway.example.test:18899/p-abc123", autoRes.payload.publicBase)
        assertEquals("auto", autoRes.payload.mode)

        val forcedLan = parseAgentPocketPairingUri("$dual&mode=lan") as PairingParseResult.Valid
        assertEquals("lan", forcedLan.payload.mode)

        val forcedPub = parseAgentPocketPairingUri("$dual&mode=public") as PairingParseResult.Valid
        assertEquals("public", forcedPub.payload.mode)
    }

    @Test
    fun parsesPublicOnlyAndKeyOnlyAndUrlOnlyLinks() {
        val key = "pubkey_1122334455667788"
        val pubOnly = parseAgentPocketPairingUri(
            "agentpocket://pair?pub=${enc("https://edge.example.test:18899/")}&key=$key"
        ) as PairingParseResult.Valid
        assertEquals("", pubOnly.payload.lanBase)
        assertEquals("https://edge.example.test:18899", pubOnly.payload.publicBase)
        assertEquals("public", pubOnly.payload.mode)

        val keyOnly = parseAgentPocketPairingUri("agentpocket://pair?key=$key") as PairingParseResult.Valid
        assertEquals("", keyOnly.payload.lanBase)
        assertEquals("", keyOnly.payload.publicBase)
        assertEquals(key, keyOnly.payload.appKey)
        assertEquals("auto", keyOnly.payload.mode)

        val urlOnly = parseAgentPocketPairingUri(
            "agentpocket://pair?lan=${enc("http://10.0.0.8:8899")}"
        ) as PairingParseResult.Valid
        assertEquals("", urlOnly.payload.appKey)
        assertEquals("", urlOnly.payload.maskedKey())
        assertEquals("lan", urlOnly.payload.mode)
    }

    @Test
    fun rejectsInvalidSchemesBadUrlsShortOrWhitespaceKeysAndMissingFields() {
        fun assertInvalid(raw: String, expectedCode: PairingErrorCode) {
            val res = parseAgentPocketPairingUri(raw)
            assertTrue("Expected Invalid for '$raw', got $res", res is PairingParseResult.Invalid)
            assertEquals(expectedCode, (res as PairingParseResult.Invalid).reasonCode)
        }

        assertInvalid("", PairingErrorCode.EMPTY)
        assertInvalid("https://example.com/pair?lan=http://10.0.0.6:8899", PairingErrorCode.BAD_SCHEME)
        assertInvalid("agentpocket://settings?lan=http://10.0.0.6:8899", PairingErrorCode.BAD_SCHEME)
        assertInvalid("agentpocket://pair?v=2&lan=http://10.0.0.6:8899", PairingErrorCode.UNSUPPORTED_VERSION)
        assertInvalid("agentpocket://pair?host=DEV-PC", PairingErrorCode.MISSING_FIELDS)
        assertInvalid("agentpocket://pair?lan=${enc("javascript:alert(1)")}", PairingErrorCode.INVALID_LAN_URL)
        assertInvalid("agentpocket://pair?lan=${enc("file:///etc/passwd")}", PairingErrorCode.INVALID_LAN_URL)
        assertInvalid("agentpocket://pair?pub=${enc("javascript:alert(1)")}", PairingErrorCode.INVALID_PUBLIC_URL)
        assertInvalid("agentpocket://pair?pub=${enc("http://plain.example.test:8899")}", PairingErrorCode.INVALID_PUBLIC_URL)
        assertInvalid("agentpocket://pair?lan=${enc("http://10.0.0.6:8899")}&key=too_short", PairingErrorCode.INVALID_KEY)
        assertInvalid(
            "agentpocket://pair?lan=${enc("http://10.0.0.6:8899")}&key=${enc("12345678 90abcdef")}",
            PairingErrorCode.INVALID_KEY
        )
        assertInvalid(
            "agentpocket://pair?lan=${enc("http://10.0.0.6:8899")}&mode=relay",
            PairingErrorCode.INVALID_MODE
        )
    }

    @Test
    fun connectionSettingsDraftValidatesRuntimeAppKey() {
        val saved = ConnectionSettingsDraft(
            mode = "auto",
            publicBase = "https://public.example.test:18899/p-1234",
            lanBase = "http://10.0.0.6:8899",
            relayBase = "",
            invite = "",
            appKey = "initial_key_1234567890"
        )
        // Too-short partial key keeps previously saved key while typing
        assertEquals(
            "initial_key_1234567890",
            saved.copy(appKey = "short").accepted(saved).appKey
        )
        // Valid 16+ char key trims and saves
        assertEquals(
            "updated_key_abcdef1234",
            saved.copy(appKey = "  updated_key_abcdef1234  ").accepted(saved).appKey
        )
        // Blank clears runtime override (falling back to BuildConfigLocal.APP_KEY)
        assertEquals("", saved.copy(appKey = "   ").accepted(saved).appKey)
    }

    @Test
    fun pocketHttpActiveAppKeyFallbackAndRuntimeOverrideContract() {
        assertEquals("build_default_key", PocketHttp.resolveAppKey("", "build_default_key"))
        assertEquals("build_default_key", PocketHttp.resolveAppKey("   ", "  build_default_key  "))
        assertEquals("build_default_key", PocketHttp.resolveAppKey(null, "build_default_key"))
        assertEquals("runtime_override_key", PocketHttp.resolveAppKey("  runtime_override_key  ", "build_default_key"))
        assertEquals("", PocketHttp.resolveAppKey("", ""))

    }

    @Test
    fun pairingAndConnectionUiPreservePaperZeroGlassAndZeroCouplingContracts() {
        // Runtime GlassProbe trace stays strictly 0 hits across pairing parser & summary helpers
        val hits = mutableListOf<String>()
        val prev = GlassProbe.testTrace
        try {
            GlassProbe.testTrace = GlassTrace { hits.add(it) }
            val parsed = parseAgentPocketPairingUri(
                "agentpocket://pair?lan=http://10.0.0.6:8899&key=paper_zero_glass_key_1234&host=STUDIO"
            ) as PairingParseResult.Valid
            assertTrue(buildAgentPocketPairingSummary(parsed.payload).isNotEmpty())
            assertEquals("Paper pairing path must trigger 0 GlassProbe hits", emptyList<String>(), hits)
        } finally {
            GlassProbe.testTrace = prev
        }

    }
}
