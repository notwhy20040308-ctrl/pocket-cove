package com.lumi.agentpocket

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64

class ReleaseChannelContractTest {

    private class ChannelTestSigner {
        private val gen = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }
        val root = gen.generateKeyPair()
        val stableLeaf = gen.generateKeyPair()
        val devLeaf = gen.generateKeyPair()

        val rootPubB64: String = b64(root.public.encoded)
        private val stableLeafPubB64: String = b64(stableLeaf.public.encoded)
        private val devLeafPubB64: String = b64(devLeaf.public.encoded)

        private fun b64(bytes: ByteArray): String =
            Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

        private fun sign(key: PrivateKey, payload: JSONObject): JSONObject {
            val bytes = payload.toString().toByteArray(Charsets.UTF_8)
            val sig = Signature.getInstance("SHA256withECDSA").apply {
                initSign(key)
                update(bytes)
            }.sign()
            return JSONObject()
                .put("payload", b64(bytes))
                .put("signature", b64(sig))
        }

        fun grant(channel: String): JSONObject {
            val leafPub = if (channel == "dev") devLeafPubB64 else stableLeafPubB64
            return sign(
                root.private,
                JSONObject()
                    .put("schema", 1)
                    .put("packageName", "com.lumi.agentpocket")
                    .put("channel", channel)
                    .put("publicKey", leafPub)
                    .put("firstVersion", 44)
                    .put("lastVersion", 99999)
                    .put("expiresAt", "2099-01-01T00:00:00+00:00")
            )
        }

        fun signedUiEnvelope(channel: String, revision: Long, uiVersion: String, homeOrder: List<String>): JSONObject {
            val leaf = if (channel == "dev") devLeaf.private else stableLeaf.private
            val descriptor = JSONObject()
                .put("schema", 1)
                .put("packageName", "com.lumi.agentpocket")
                .put("channel", channel)
                .put("revision", revision)
                .put("publishedAt", "2026-11-29T10:00:00Z")
                .put("strings", JSONObject())
                .put("glass", JSONObject())
                .put("flags", JSONObject())
                .put("layout", JSONObject().put("homeSectionOrder", JSONArray(homeOrder)))
                .put("compatibility", JSONObject().put("layoutSchema", 1))
            val contentSha = UiConfigStore.computeDescriptorContentSha256(descriptor)
            descriptor.put(
                "release",
                JSONObject()
                    .put("version", uiVersion)
                    .put("label", "Label $uiVersion")
                    .put("summary", "Summary $uiVersion")
                    .put("contentSha256", contentSha)
            )
            return JSONObject()
                .put("schema", 1)
                .put("channel", channel)
                .put("revision", revision)
                .put("publishedAt", "2026-11-29T10:00:00Z")
                .put("uiVersion", uiVersion)
                .put("contentSha256", contentSha)
                .put("grant", grant(channel))
                .put("config", sign(leaf, descriptor))
        }

        fun signedUpdateManifest(
            channel: String,
            versionCode: Long,
            versionName: String,
            baseVersionCode: Long,
            grantChannelOverride: String = channel
        ): JSONObject {
            val leaf = if (grantChannelOverride == "dev") devLeaf.private else stableLeaf.private
            val suffix = ReleaseChannel.querySuffix(channel)
            val apkSha = "a".repeat(64)
            val signerSha = "b".repeat(64)
            val patchSha = "c".repeat(64)
            val baseSha = "d".repeat(64)
            val publishedAt = "2026-11-29T10:15:00Z"
            val downloadPath = "/api/app/updates/$versionCode/apk$suffix"
            val deltaPath = "/api/app/updates/$versionCode/delta/$patchSha$suffix"
            val deltas = JSONArray().put(
                JSONObject()
                    .put("format", "bsdiff40-v1")
                    .put("baseVersionCode", baseVersionCode)
                    .put("baseSha256", baseSha)
                    .put("bytes", 1024L)
                    .put("sha256", patchSha)
                    .put("downloadPath", deltaPath)
            )
            val descriptor = JSONObject()
                .put("schema", 1)
                .put("channel", channel)
                .put("packageName", "com.lumi.agentpocket")
                .put("versionCode", versionCode)
                .put("versionName", versionName)
                .put("bytes", 100_000L)
                .put("sha256", apkSha)
                .put("signerSha256", signerSha)
                .put("publishedAt", publishedAt)
                .put("downloadPath", downloadPath)
                .put("deltas", deltas)
            val signedUpdate = JSONObject()
                .put("grant", grant(grantChannelOverride))
                .put("release", sign(leaf, descriptor))
            return JSONObject()
                .put("channel", channel)
                .put("packageName", "com.lumi.agentpocket")
                .put("versionCode", versionCode)
                .put("versionName", versionName)
                .put("bytes", 100_000L)
                .put("sha256", apkSha)
                .put("signerSha256", signerSha)
                .put("publishedAt", publishedAt)
                .put("downloadPath", downloadPath)
                .put("signedUpdate", signedUpdate)
        }
    }

    private class MemoryKv : UiReleaseKeyValueStore {
        private val map = LinkedHashMap<String, String>()
        override fun getString(key: String, default: String): String = map[key] ?: default
        override fun putString(key: String, value: String) {
            map[key] = value
        }
    }

    @Test
    fun channelWirePathsAndStorageKeysAreStrictAndIsolated() {
        assertEquals("stable", ReleaseChannel.REL.wire)
        assertEquals("rel", ReleaseChannel.REL.displayLabel)
        assertEquals("dev", ReleaseChannel.DEV.wire)
        assertEquals("dev", ReleaseChannel.DEV.displayLabel)
        assertEquals(ReleaseChannel.REL, ReleaseChannel.parse(null))
        assertEquals(ReleaseChannel.REL, ReleaseChannel.parse("stable"))
        assertEquals(ReleaseChannel.REL, ReleaseChannel.parse(" rel "))
        assertEquals(ReleaseChannel.REL, ReleaseChannel.parse("unknown"))
        assertEquals(ReleaseChannel.DEV, ReleaseChannel.parse("dev"))

        assertEquals("/api/app/updates/current", ReleaseChannel.updatesCurrentPath(ReleaseChannel.REL))
        assertEquals("/api/app/updates/current?channel=dev", ReleaseChannel.updatesCurrentPath(ReleaseChannel.DEV))
        assertEquals("/api/app/ui-config", ReleaseChannel.uiConfigPath(ReleaseChannel.REL))
        assertEquals("/api/app/ui-config?channel=dev", ReleaseChannel.uiConfigPath(ReleaseChannel.DEV))

        assertEquals("cached_app_update_manifest", ReleaseChannel.storeKey("cached_app_update_manifest", ReleaseChannel.REL))
        assertEquals("cached_app_update_manifest:dev", ReleaseChannel.storeKey("cached_app_update_manifest", ReleaseChannel.DEV))
        assertEquals("agent-pocket-", ReleaseChannel.cacheFilePrefix(ReleaseChannel.REL))
        assertEquals("agent-pocket-dev-", ReleaseChannel.cacheFilePrefix(ReleaseChannel.DEV))
    }

    @Test
    fun sseStreamPathAppendsChannelDevOnlyForDevChannel() {
        assertEquals(
            "/api/agents/sessions/codex%3As1/stream",
            PocketStreamClient.buildStreamPath("codex%3As1", "", emptyList(), "stable")
        )
        assertEquals(
            "/api/agents/sessions/codex%3As1/stream?channel=dev",
            PocketStreamClient.buildStreamPath("codex%3As1", "", emptyList(), "dev")
        )
        assertEquals(
            "/api/agents/sessions/codex%3As1/stream?after=42&channel=dev",
            PocketStreamClient.buildStreamPath("codex%3As1", "42", emptyList(), "dev")
        )
        assertEquals(
            "/api/agents/sessions/codex%3As1/stream?repairFrom=10%7Eabc&channel=dev",
            PocketStreamClient.buildStreamPath("codex%3As1", "42", listOf("10~abc"), "dev")
        )
        assertEquals(
            "/api/agents/sessions/codex%3As1/stream?after=42",
            PocketStreamClient.buildStreamPath("codex%3As1", "42", emptyList(), "stable")
        )
    }

    @Test
    fun appUpdaterAndDeltaEnforceExactChannelAndQuerySuffix() {
        val signer = ChannelTestSigner()
        val devJson = signer.signedUpdateManifest("dev", 185L, "1.0.166", 184L)
        val devManifest = AppUpdater.parseManifest(devJson)
        assertNotNull(devManifest)
        assertEquals("dev", devManifest!!.channel)
        assertEquals("/api/app/updates/185/apk?channel=dev", devManifest.downloadPath)

        // Dev manifest accepted for dev, rejected for stable
        assertEquals(
            AppUpdater.CheckVerdict.UPDATE_AVAILABLE,
            AppUpdater.evaluateRelease(devManifest, "com.lumi.agentpocket", 184L, "b".repeat(64), expectedChannel = "dev").verdict
        )
        assertEquals(
            AppUpdater.CheckVerdict.INVALID_MANIFEST,
            AppUpdater.evaluateRelease(devManifest, "com.lumi.agentpocket", 184L, "b".repeat(64), expectedChannel = "stable").verdict
        )

        // Dev signed delta verifies under dev grant & carries ?channel=dev
        val offer = UpdateDelta.offer(signer.rootPubB64, devJson, devManifest, 184L, System.currentTimeMillis())
        assertNotNull(offer)
        assertEquals("/api/app/updates/185/delta/${"c".repeat(64)}?channel=dev", offer!!.delta!!.path)

        // Cross-channel grant (stable grant trying to sign dev release) MUST be rejected
        val crossGrantJson = signer.signedUpdateManifest("dev", 185L, "1.0.166", 184L, grantChannelOverride = "stable")
        assertNull(UpdateDelta.offer(signer.rootPubB64, crossGrantJson, devManifest, 184L, System.currentTimeMillis()))

        // Mismatched query suffix rejected by parseManifest
        val badDevPath = JSONObject(devJson.toString()).put("downloadPath", "/api/app/updates/185/apk")
        assertNull(AppUpdater.parseManifest(badDevPath))
        val badStablePath = JSONObject(signer.signedUpdateManifest("stable", 185L, "1.0.166", 184L).toString())
            .put("downloadPath", "/api/app/updates/185/apk?channel=dev")
        assertNull(AppUpdater.parseManifest(badStablePath))
    }

    @Test
    fun uiReleaseManagersIsolateRelAndDevSnapshotsEtagsAndCrossChannelSignatures() {
        val signer = ChannelTestSigner()
        val kv = MemoryKv()
        val relMgr = UiReleaseManager(kv, signer.rootPubB64, gatewayIdentity = "gw-same", channel = "stable")
        val devMgr = UiReleaseManager(kv, signer.rootPubB64, gatewayIdentity = "gw-same", channel = "dev")

        relMgr.load(185L)
        devMgr.load(185L)
        relMgr.saveEtag("\"etag-rel\"")
        devMgr.saveEtag("\"etag-dev\"")
        assertEquals("\"etag-rel\"", relMgr.currentEtag())
        assertEquals("\"etag-dev\"", devMgr.currentEtag())

        val relEnv = signer.signedUiEnvelope("stable", 2L, "rel-2", listOf("sessions", "platforms_quota", "project_hub"))
        val devEnv = signer.signedUiEnvelope("dev", 1L, "dev-ideas-1", listOf("platforms_quota", "sessions", "project_hub"))

        // Cross-channel envelopes MUST be rejected cryptographically
        assertTrue(relMgr.onIncomingEnvelope(devEnv, "test", 185L) is UiReleaseDecision.Ignored)
        assertTrue(devMgr.onIncomingEnvelope(relEnv, "test", 185L) is UiReleaseDecision.Ignored)

        // Same-channel envelopes apply independently with independent watermarks and rollback preferences
        val relApplied = relMgr.onIncomingEnvelope(relEnv, "test", 185L)
        assertTrue(relApplied is UiReleaseDecision.Applied)
        relMgr.markDisplayed((relApplied as UiReleaseDecision.Applied).state.activeConfig, "home")

        val devApplied = devMgr.onIncomingEnvelope(devEnv, "test", 185L)
        assertTrue(devApplied is UiReleaseDecision.Applied)
        assertEquals(2L, relMgr.snapshotState().highestReceivedRevision)
        assertEquals(1L, devMgr.snapshotState().highestReceivedRevision)

        // Pinning builtin on dev does NOT affect rel's saved snapshot or selection mode
        devMgr.restoreBuiltin()
        val relReloaded = UiReleaseManager(kv, signer.rootPubB64, gatewayIdentity = "gw-same", channel = "stable").load(185L)
        val devReloaded = UiReleaseManager(kv, signer.rootPubB64, gatewayIdentity = "gw-same", channel = "dev").load(185L)
        assertEquals(UiSelectionMode.FOLLOW_STABLE, relReloaded.selectionMode)
        assertEquals("rel-2", relReloaded.activeConfig.uiVersion)
        assertEquals(UiSelectionMode.BUILTIN_DEFAULT, devReloaded.selectionMode)
        assertTrue(devReloaded.activeConfig.isBuiltin)
    }

    @Test
    fun defaultAndPersistedLegacyChannelsConvergeToSingleMainlineRel() {
        val sampleSha = "a".repeat(64)
        for (saved in listOf(null, "dev", " DEV ", "rel", "unknown", "")) {
            val values = mutableMapOf("cached_app_update_manifest" to "legacy manifest")
            if (saved != null) values[ReleaseChannel.STORE_KEY] = saved
            val read = { key: String, fallback: String -> values[key] ?: fallback }
            var writes = 0
            val write = { key: String, value: String ->
                values[key] = value
                writes += 1
            }

            val loaded = ReleaseChannel.load(read, write)
            assertEquals(ReleaseChannel.REL, loaded)
            assertEquals("stable", values[ReleaseChannel.STORE_KEY])
            assertEquals("legacy manifest", values["cached_app_update_manifest"])
            assertEquals("/api/app/updates/current", ReleaseChannel.updatesCurrentPath(loaded))
            assertEquals("/api/app/ui-config", ReleaseChannel.uiConfigPath(loaded))
            assertEquals("/api/app/themes/$sampleSha.json", ReleaseChannel.themeFilePath(sampleSha, loaded))
            assertEquals(
                "/api/agents/sessions/codex%3As1/stream",
                PocketStreamClient.buildStreamPath("codex%3As1", "", emptyList(), values[ReleaseChannel.STORE_KEY]!!)
            )
            assertEquals(ReleaseChannel.REL, ReleaseChannel.load(read, write))
            assertEquals(1, writes)
        }

        val stableValues = mutableMapOf(
            ReleaseChannel.STORE_KEY to "stable",
            "cached_app_update_manifest" to "stable manifest"
        )
        var stableWrites = 0
        val loadedStable = ReleaseChannel.load(
            read = { key, fallback -> stableValues[key] ?: fallback },
            write = { key, value ->
                stableValues[key] = value
                stableWrites += 1
            }
        )
        assertEquals(ReleaseChannel.REL, loadedStable)
        assertEquals("stable", stableValues[ReleaseChannel.STORE_KEY])
        assertEquals("stable manifest", stableValues["cached_app_update_manifest"])
        assertEquals(0, stableWrites)
    }

    @Test
    fun dualSkinSettingsKeepFirstCardActionsAndOneMainline() {
        val base = File("src/main/kotlin/com/lumi/agentpocket").let {
            if (it.isDirectory) it else File("app/src/main/kotlin/com/lumi/agentpocket")
        }
        val glass = File(base, "feature/workbench/PocketSettingsSheet.kt").readText()
        val paper = File(base, "core/theme/sheet/PaperSettingsPage.kt").readText()
        val mainActivity = File(base, "MainActivity.kt").readText()

        for (settings in listOf(glass, paper)) {
            val appearanceStart = settings.indexOf("SettingsAppearanceQuickSwitch(", settings.indexOf("onDiagnostics: () -> Unit"))
            assertTrue(appearanceStart > 0)
            val firstCard = settings.substring(0, appearanceStart)
            val calls = listOf("onClick = onConnection", "onClick = onUpdates", "onClick = onTelemetry",
                "onClick = onDiagnostics")
            val positions = calls.map(firstCard::indexOf)
            assertTrue(positions.all { it >= 0 } && positions == positions.sorted())
            assertTrue(firstCard.contains("state.connectionStatus"))
            assertTrue(firstCard.contains("state.versionStatus"))
            assertTrue(firstCard.contains("state.linkStatus"))
            assertFalse(settings.contains("ReleaseChannel.entries"))
            assertFalse(settings.contains("onSelectReleaseChannel("))
            assertEquals(1, Regex("onSelectReleaseChannel").findAll(settings).count())
            assertFalse(settings.contains("发行频道"))
            assertFalse(settings.contains("跟随稳定版"))
            assertFalse(settings.contains("跟随 dev 版"))
            assertFalse(settings.contains("字体与动效"))
            assertTrue(
                settings.contains("R.string.settings_ui_follow_mainline") || settings.contains("跟随主线")
            )
        }
        assertTrue(glass.contains("settingsDestination: SettingsDestination"))
        assertFalse(paper.contains("JournalBottomSheet("))
        assertTrue(paper.contains("PaperSettingsSection("))
        val glassCall = Regex("""\b(liquidGlass\w*|drawBackdrop|GlassProbe\.hit)\s*\(""")
        assertFalse("PaperSettingsPage must stay free of Liquid Glass calls", glassCall.containsMatchIn(paper))
        assertTrue(mainActivity.contains("LaunchedEffect(lifecycle, workbenchVisible, state.releaseChannel)"))

        val controller = File(base, "core/update/AppUpdateController.kt").readText()
        assertTrue(controller.contains("channelGeneration.incrementAndGet()"))
        assertTrue(controller.contains("activeDownloadJob?.cancel()"))
        assertTrue(controller.contains("isDownloadCurrent(downloadGen, downloadChannel)"))
    }
}
