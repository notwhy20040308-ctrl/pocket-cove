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
        val uri = "agentpocket://pair?v=1&lan=${enc("http://192.168.50.10:8899///")}&key=$key&host=${enc("DEV-WORKSTATION")}"
        assertTrue(isAgentPocketPairingUri(uri))

        val res = parseAgentPocketPairingUri(uri)
        assertTrue("Expected Valid result, got $res", res is PairingParseResult.Valid)
        val payload = (res as PairingParseResult.Valid).payload
        assertEquals("1", payload.version)
        assertEquals("http://192.168.50.10:8899", payload.lanBase)
        assertEquals("", payload.publicBase)
        assertEquals(key, payload.appKey)
        assertEquals("lan", payload.mode)
        assertEquals("DEV-WORKSTATION", payload.hostLabel)
        assertEquals("a1b2••••k1l2", payload.maskedKey())

        val summary = buildAgentPocketPairingSummary(payload)
        assertTrue(summary.contains("DEV-WORKSTATION"))
        assertTrue(summary.contains("http://192.168.50.10:8899"))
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

        val httpsTail = "agentpocket://pair?lan=${enc("https://dev-box.tail000000.ts.net///")}&key=$key"
        val httpsRes = parseAgentPocketPairingUri(httpsTail) as PairingParseResult.Valid
        assertEquals("https://dev-box.tail000000.ts.net", httpsRes.payload.lanBase)
        assertEquals("lan", httpsRes.payload.mode)
    }

    @Test
    fun parsesDualLanAndPublicWithAutoModeAndExplicitOverride() {
        val key = "dualkey_0987654321fedcba"
        val dual = "agentpocket://pair?lan=${enc("http://192.168.50.10:8899/")}" +
            "&pub=${enc("https://gateway.example.test:18899/p-abc123///")}&key=$key"
        val autoRes = parseAgentPocketPairingUri(dual) as PairingParseResult.Valid
        assertEquals("http://192.168.50.10:8899", autoRes.payload.lanBase)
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
            "agentpocket://pair?lan=${enc("http://192.168.1.8:8899")}"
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
        assertInvalid("https://example.com/pair?lan=http://192.168.50.10:8899", PairingErrorCode.BAD_SCHEME)
        assertInvalid("agentpocket://settings?lan=http://192.168.50.10:8899", PairingErrorCode.BAD_SCHEME)
        assertInvalid("agentpocket://pair?v=2&lan=http://192.168.50.10:8899", PairingErrorCode.UNSUPPORTED_VERSION)
        assertInvalid("agentpocket://pair?host=DEV-PC", PairingErrorCode.MISSING_FIELDS)
        assertInvalid("agentpocket://pair?lan=${enc("javascript:alert(1)")}", PairingErrorCode.INVALID_LAN_URL)
        assertInvalid("agentpocket://pair?lan=${enc("file:///etc/passwd")}", PairingErrorCode.INVALID_LAN_URL)
        assertInvalid("agentpocket://pair?pub=${enc("javascript:alert(1)")}", PairingErrorCode.INVALID_PUBLIC_URL)
        assertInvalid("agentpocket://pair?pub=${enc("http://plain.example.test:8899")}", PairingErrorCode.INVALID_PUBLIC_URL)
        assertInvalid("agentpocket://pair?lan=${enc("http://192.168.50.10:8899")}&key=too_short", PairingErrorCode.INVALID_KEY)
        assertInvalid(
            "agentpocket://pair?lan=${enc("http://192.168.50.10:8899")}&key=${enc("12345678 90abcdef")}",
            PairingErrorCode.INVALID_KEY
        )
        assertInvalid(
            "agentpocket://pair?lan=${enc("http://192.168.50.10:8899")}&mode=relay",
            PairingErrorCode.INVALID_MODE
        )
    }

    @Test
    fun connectionSettingsDraftValidatesRuntimeAppKey() {
        val saved = ConnectionSettingsDraft(
            mode = "auto",
            publicBase = "https://public.example.test:18899/p-1234",
            lanBase = "http://192.168.50.10:8899",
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

        // Verify source wiring: runtime activeAppKey is used instead of BuildConfigLocal.APP_KEY directly
        val pocketHttpSrc = File("src/main/java/com/lumi/agentpocket/PocketHttp.java").readText(Charsets.UTF_8)
        assertTrue(pocketHttpSrc.contains("public static String activeAppKey(PocketStore store)"))
        assertTrue(pocketHttpSrc.contains("mtlsSocketFactory(context, store)"))
        assertTrue(pocketHttpSrc.contains("public static void importMtlsCert("))
        assertTrue(pocketHttpSrc.contains("public static void clearImportedMtlsCert("))
        assertTrue(pocketHttpSrc.contains("public static synchronized void invalidateMtlsCache()"))
        assertFalse(
            "PocketHttp.open must not read BuildConfigLocal.APP_KEY directly",
            pocketHttpSrc.contains("setRequestProperty(\"X-Pocket-App-Key\", BuildConfigLocal.APP_KEY)")
        )

        val transportSrc = File("src/main/kotlin/com/lumi/agentpocket/feature/pending/PendingInteractionTransport.kt")
            .readText(Charsets.UTF_8)
        assertTrue(transportSrc.contains("PocketHttp.activeAppKey(store)"))
        assertFalse(transportSrc.contains("BuildConfigLocal.APP_KEY"))

        val controllerSrc = File("src/main/kotlin/com/lumi/agentpocket/feature/pending/PendingInteractionsController.kt")
            .readText(Charsets.UTF_8)
        assertTrue(controllerSrc.contains("PocketHttp.activeAppKey(store)"))
        assertFalse(controllerSrc.contains("BuildConfigLocal.APP_KEY"))
    }

    @Test
    fun manifestDeclaresSingleTopAndAgentPocketPairDeepLinkIntentFilter() {
        val manifest = File("src/main/AndroidManifest.xml").readText(Charsets.UTF_8)
        assertTrue("MainActivity must use launchMode=singleTop", manifest.contains("android:launchMode=\"singleTop\""))
        assertTrue(manifest.contains("android.intent.action.VIEW"))
        assertTrue(manifest.contains("android.intent.category.DEFAULT"))
        assertTrue(manifest.contains("android.intent.category.BROWSABLE"))
        assertTrue(manifest.contains("android:scheme=\"agentpocket\""))
        assertTrue(manifest.contains("android:host=\"pair\""))
    }

    @Test
    fun pairingAndConnectionUiPreservePaperZeroGlassAndZeroCouplingContracts() {
        // Runtime GlassProbe trace stays strictly 0 hits across pairing parser & summary helpers
        val hits = mutableListOf<String>()
        val prev = GlassProbe.testTrace
        try {
            GlassProbe.testTrace = GlassTrace { hits.add(it) }
            val parsed = parseAgentPocketPairingUri(
                "agentpocket://pair?lan=http://192.168.50.10:8899&key=paper_zero_glass_key_1234&host=STUDIO"
            ) as PairingParseResult.Valid
            assertTrue(buildAgentPocketPairingSummary(parsed.payload).isNotEmpty())
            assertEquals("Paper pairing path must trigger 0 GlassProbe hits", emptyList<String>(), hits)
        } finally {
            GlassProbe.testTrace = prev
        }

        // Source-level Paper 0-glass & 0 LocalPaperJournal.current check on pairing/connection UI
        val glassCall = Regex("""\b(liquidGlass\w*|drawBackdrop|GlassProbe\.hit)\s*\(""")
        val pairingFile = File("src/main/kotlin/com/lumi/agentpocket/core/network/PairingPayload.kt").readText(Charsets.UTF_8)
        val dialogsFile = File("src/main/kotlin/com/lumi/agentpocket/feature/workbench/Dialogs.kt").readText(Charsets.UTF_8)
        assertFalse("PairingPayload.kt must stay free of glass calls", glassCall.containsMatchIn(pairingFile))
        assertFalse("Dialogs.kt must stay free of LocalPaperJournal.current", dialogsFile.contains("LocalPaperJournal.current"))

        val pairDialogStart = dialogsFile.indexOf("internal fun PairingConfirmationDialog")
        val connDialogStart = dialogsFile.indexOf("internal fun ConnectionDialog")
        val updatePageStart = dialogsFile.indexOf("internal fun SettingsAppUpdatePage")
        assertTrue(pairDialogStart >= 0 && connDialogStart > pairDialogStart && updatePageStart > connDialogStart)
        val pairingAndConnSlice = dialogsFile.substring(pairDialogStart, updatePageStart)
        assertFalse(
            "PairingConfirmationDialog & ConnectionDialog must have strictly 0 LiquidGlass / GlassProbe calls",
            glassCall.containsMatchIn(pairingAndConnSlice)
        )
        assertFalse(
            "PairingConfirmationDialog & ConnectionDialog must have strictly 0 glassInlay calls",
            pairingAndConnSlice.contains("glassInlay(")
        )
    }
}
