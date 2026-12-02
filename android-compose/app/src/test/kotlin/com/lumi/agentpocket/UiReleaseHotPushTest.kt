package com.lumi.agentpocket

import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64

class UiReleaseHotPushTest {

    private class MemoryKvStore : UiReleaseKeyValueStore {
        val data = LinkedHashMap<String, String>()
        override fun getString(key: String, default: String): String = data[key] ?: default
        override fun putString(key: String, value: String) {
            data[key] = value
        }
    }

    private class EphemeralSigner {
        val root: KeyPair = genKeyPair()
        val leaf: KeyPair = genKeyPair()
        val rootPubB64: String = b64(root.public.encoded)
        val leafPubB64: String = b64(leaf.public.encoded)

        private fun genKeyPair(): KeyPair {
            val gen = KeyPairGenerator.getInstance("EC")
            gen.initialize(ECGenParameterSpec("secp256r1"))
            return gen.generateKeyPair()
        }

        private fun b64(bytes: ByteArray): String =
            Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

        private fun signObj(pair: KeyPair, obj: JSONObject): JSONObject {
            val payloadBytes = obj.toString().toByteArray(Charsets.UTF_8)
            val sig = Signature.getInstance("SHA256withECDSA")
            sig.initSign(pair.private)
            sig.update(payloadBytes)
            return JSONObject()
                .put("payload", b64(payloadBytes))
                .put("signature", b64(sig.sign()))
        }

        fun grant(
            channel: String = "stable",
            expiresAt: String = "2099-01-01T00:00:00Z"
        ): JSONObject = signObj(
            root,
            JSONObject()
                .put("schema", 1)
                .put("packageName", "com.lumi.agentpocket")
                .put("channel", channel)
                .put("publicKey", leafPubB64)
                .put("firstVersion", 1)
                .put("lastVersion", 999999)
                .put("expiresAt", expiresAt)
        )

        fun envelope(
            revision: Long,
            uiVersion: String = "ui-$revision",
            label: String = "版本 $uiVersion",
            summary: String = "布局变更 $uiVersion",
            homeOrder: List<String>? = listOf("sessions", "platforms_quota", "project_hub"),
            rollbackOf: String? = null,
            minAppVersionCode: Long = 179L,
            maxAppVersionCode: Long? = null,
            layoutSchema: Int = 1,
            minCaps: List<String> = listOf("home_layout_v1"),
            reqComponents: List<String> = listOf("sessions", "platforms_quota", "project_hub"),
            channel: String = "stable",
            expiresAt: String = "2099-01-01T00:00:00Z",
            legacyPayloadOnly: Boolean = false,
            corruptContentHash: Boolean = false,
            extensions: JSONObject? = null,
            sendModeQueue: String = "等待"
        ): JSONObject {
            val descriptor = JSONObject()
                .put("schema", 1)
                .put("packageName", "com.lumi.agentpocket")
                .put("channel", channel)
                .put("revision", revision)
                .put("publishedAt", "2026-11-29T05:00:0${revision % 10}Z")
                .put("strings", JSONObject().put("sendModeQueue", sendModeQueue))
                .put("glass", JSONObject().put("nightCardAlpha", 0.46).put("blurScale", 1.0))
                .put("flags", JSONObject().put("collapseSubagentSessions", true))

            if (!legacyPayloadOnly) {
                if (homeOrder != null) {
                    descriptor.put("layout", JSONObject().put("homeSectionOrder", JSONArray(homeOrder)))
                }
                val compat = JSONObject()
                    .put("minAppVersionCode", minAppVersionCode)
                    .put("layoutSchema", layoutSchema)
                    .put("minHostCapabilities", JSONArray(minCaps))
                    .put("requiredComponents", JSONArray(reqComponents))
                if (maxAppVersionCode != null) compat.put("maxAppVersionCode", maxAppVersionCode)
                descriptor.put("compatibility", compat)

                extensions?.let { descriptor.getJSONObject("layout").put("extensions", it) }
                val sha = UiConfigStore.computeDescriptorContentSha256(descriptor)
                val release = JSONObject()
                    .put("version", uiVersion)
                    .put("label", label)
                    .put("summary", summary)
                    .put("contentSha256", if (corruptContentHash) "0".repeat(64) else sha)
                if (rollbackOf != null) release.put("rollbackOf", rollbackOf)
                descriptor.put("release", release)
            }

            return JSONObject()
                .put("schema", 1)
                .put("revision", revision)
                .put("publishedAt", descriptor.getString("publishedAt"))
                .put("grant", grant(channel = channel, expiresAt = expiresAt))
                .put("config", signObj(leaf, descriptor))
        }
    }

    @Test
    fun existingStableHasNoPanelAndPromotionRequiresSigningForTheSelectedChannel() {
        val signer = EphemeralSigner()
        val ext = JSONObject().put("projectIdeas", JSONObject()
            .put("component", "edgePanel.v1").put("enabled", true).put("source", "project.ideas")
            .put("actions", JSONArray().put("copy").put("insertDraft")))
        fun verify(envelope: JSONObject, channel: String) = UiConfigStore.verifyEnvelope(
            rootPublicKey = signer.rootPubB64, envelope = envelope, expectedChannel = channel)
        val stableR2 = verify(signer.envelope(2), "stable") as UiConfigVerificationResult.Verified
        assertTrue(stableR2.config.edgeSlots.isEmpty())
        val dev = signer.envelope(1, channel = "dev", extensions = ext, reqComponents = listOf("edgePanel.v1"))
        assertTrue(verify(dev, "stable") is UiConfigVerificationResult.Rejected)
        assertTrue((verify(dev, "dev") as UiConfigVerificationResult.Verified).config.edgeSlots.single() is ProjectIdeasExtension)
        val promoted = signer.envelope(3, channel = "stable", extensions = ext, reqComponents = listOf("edgePanel.v1"))
        assertTrue(verify(promoted, "dev") is UiConfigVerificationResult.Rejected)
        assertTrue((verify(promoted, "stable") as UiConfigVerificationResult.Verified).config.edgeSlots.single() is ProjectIdeasExtension)
    }

    @Test
    fun crossLanguageCanonicalFixtureMatchesPythonPublisherSha256Exactly() {
        val fixtureText = javaClass.classLoader
            ?.getResourceAsStream("ui-config.canonical-fixture.json")
            ?.bufferedReader(Charsets.UTF_8)
            ?.use { it.readText() }
            ?: File("src/test/resources/ui-config.canonical-fixture.json")
                .takeIf { it.isFile }
                ?.readText(Charsets.UTF_8)
        assertNotNull("Shared canonical fixture must exist", fixtureText)
        val fixtureJson = JSONObject(fixtureText!!)
        val sha = UiConfigStore.computeDescriptorContentSha256(fixtureJson)
        assertEquals(
            "Kotlin and Python canonical contentSha256 MUST match bit-for-bit",
            "3735cfa821deb407288389fb4f873d3a27ded1037b13fc95bbbd3d6fe29af088",
            sha
        )
    }

    @Test
    fun publishSequenceAToBToARollbackMaintainsContentIdentityAndIgnoresLateNotifications() {
        val signer = EphemeralSigner()
        val kv = MemoryKvStore()
        val mgr = UiReleaseManager(kv, signer.rootPubB64, gatewayIdentity = "gw-main")
        mgr.load(hostAppVersionCode = 179L, nowMs = 1_000L)

        // r1 = A (default sessions-first)
        val envA1 = signer.envelope(
            revision = 1L,
            uiVersion = "ui-1",
            label = "首页会话卡优先",
            homeOrder = listOf("sessions", "platforms_quota", "project_hub")
        )
        val d1 = mgr.onIncomingEnvelope(envA1, "home_enter", 179L, 2_000L) as UiReleaseDecision.Applied
        assertTrue(d1.changed)
        assertEquals(HomeLayoutSection.DEFAULT_ORDER, d1.state.activeConfig.homeSectionOrder)
        val shaA = d1.state.activeConfig.contentSha256
        mgr.markDisplayed(d1.state.activeConfig, nowMs = 2_100L)

        // r2 = B (quota-first pilot)
        val envB2 = signer.envelope(
            revision = 2L,
            uiVersion = "ui-2",
            label = "首页额度卡优先",
            homeOrder = listOf("platforms_quota", "sessions", "project_hub")
        )
        val d2 = mgr.onIncomingEnvelope(envB2, "home_backoff", 179L, 3_000L) as UiReleaseDecision.Applied
        assertTrue(d2.changed)
        assertEquals(
            listOf(HomeLayoutSection.PLATFORMS_QUOTA, HomeLayoutSection.SESSIONS, HomeLayoutSection.PROJECT_HUB),
            d2.state.activeConfig.homeSectionOrder
        )
        assertEquals(shaA, d2.state.previousGood?.contentSha256)
        mgr.markDisplayed(d2.state.activeConfig, nowMs = 3_100L)

        // r3 = A rollback (higher revision, exact same contentSha256 & uiVersion as A, rollbackOf = ui-2)
        val envA3 = signer.envelope(
            revision = 3L,
            uiVersion = "ui-1",
            label = "首页会话卡优先",
            summary = "回退至 ui-1",
            rollbackOf = "ui-2",
            homeOrder = listOf("sessions", "platforms_quota", "project_hub")
        )
        val d3 = mgr.onIncomingEnvelope(envA3, "chat_sse", 179L, 4_000L) as UiReleaseDecision.Applied
        assertTrue(d3.changed)
        assertEquals(3L, d3.state.activeConfig.revision)
        assertEquals("ui-1", d3.state.activeConfig.uiVersion)
        assertEquals("ui-2", d3.state.activeConfig.rollbackOf)
        assertEquals(shaA, d3.state.activeConfig.contentSha256)
        assertEquals(HomeLayoutSection.DEFAULT_ORDER, d3.state.activeConfig.homeSectionOrder)

        // Late r2 notification arriving after r3 MUST be ignored cleanly (zero flash-back)
        val late = mgr.onIncomingEnvelope(envB2, "chat_sse", 179L, 4_500L) as UiReleaseDecision.Ignored
        assertEquals("STALE_REVISION", late.code)
        assertEquals(3L, late.state.activeConfig.revision)
        assertEquals(HomeLayoutSection.DEFAULT_ORDER, late.state.activeConfig.homeSectionOrder)
    }

    @Test
    fun sameRevisionDifferentContentIsRejectedAsConflictAndPreservesAcceptedRecord() {
        val signer = EphemeralSigner()
        val kv = MemoryKvStore()
        val mgr = UiReleaseManager(kv, signer.rootPubB64, gatewayIdentity = "gw-main")
        mgr.load(179L, 1_000L)

        val envA12 = signer.envelope(revision = 12L, uiVersion = "ui-1", homeOrder = listOf("sessions", "platforms_quota", "project_hub"))
        val envB12 = signer.envelope(revision = 12L, uiVersion = "ui-2", homeOrder = listOf("platforms_quota", "sessions", "project_hub"))

        val applied = mgr.onIncomingEnvelope(envA12, "home_enter", 179L, 2_000L) as UiReleaseDecision.Applied
        assertTrue(applied.changed)
        val conflict = mgr.onIncomingEnvelope(envB12, "home_backoff", 179L, 2_500L)
        assertTrue("Same revision with different content must trigger Conflict", conflict is UiReleaseDecision.Conflict)
        val state = mgr.snapshotState()
        assertEquals(HomeLayoutSection.DEFAULT_ORDER, state.activeConfig.homeSectionOrder)
        assertTrue(state.lastConflictMessage.contains("r12"))
    }

    @Test
    fun offlineRollbackPinsPreviousGoodAcrossRestartAndReconnectUntilFollowStable() {
        val signer = EphemeralSigner()
        val kv = MemoryKvStore()
        val mgr1 = UiReleaseManager(kv, signer.rootPubB64, gatewayIdentity = "gw-main")
        mgr1.load(179L, 1_000L)

        val envA = signer.envelope(revision = 10L, uiVersion = "ui-10", label = "稳定版 A", homeOrder = listOf("sessions", "platforms_quota", "project_hub"))
        val envB = signer.envelope(revision = 11L, uiVersion = "ui-11", label = "不好用的 B", homeOrder = listOf("platforms_quota", "sessions", "project_hub"))

        val aState = (mgr1.onIncomingEnvelope(envA, "home_enter", 179L, 2_000L) as UiReleaseDecision.Applied).state
        mgr1.markDisplayed(aState.activeConfig, nowMs = 2_100L)
        val bState = (mgr1.onIncomingEnvelope(envB, "home_backoff", 179L, 3_000L) as UiReleaseDecision.Applied).state
        mgr1.markDisplayed(bState.activeConfig, nowMs = 3_100L)

        // User goes offline and taps "恢复上一版"
        val rolledBack = mgr1.restorePreviousGood(179L, 4_000L)
        assertEquals(UiSelectionMode.PINNED_SNAPSHOT, rolledBack.selectionMode)
        assertEquals("ui-10", rolledBack.activeConfig.uiVersion)
        assertEquals(HomeLayoutSection.DEFAULT_ORDER, rolledBack.activeConfig.homeSectionOrder)
        assertEquals(11L, rolledBack.highestReceivedRevision)

        // Simulated process kill & cold boot while offline
        val mgr2 = UiReleaseManager(kv, signer.rootPubB64, gatewayIdentity = "gw-main")
        val rebooted = mgr2.load(179L, 5_000L)
        assertEquals(UiSelectionMode.PINNED_SNAPSHOT, rebooted.selectionMode)
        assertEquals("ui-10", rebooted.activeConfig.uiVersion)
        assertEquals(HomeLayoutSection.DEFAULT_ORDER, rebooted.activeConfig.homeSectionOrder)

        // Reconnect: server still pushes B (r11) and even a newer C (r12) -> MUST NOT override user's pinned A!
        val reconnectB = mgr2.onIncomingEnvelope(envB, "reconnect", 179L, 6_000L) as UiReleaseDecision.Ignored
        assertEquals("LOCAL_SELECTION_PRESERVED", reconnectB.code)
        assertEquals("ui-10", reconnectB.state.activeConfig.uiVersion)

        val envC = signer.envelope(revision = 12L, uiVersion = "ui-12", label = "后续版 C", homeOrder = listOf("project_hub", "platforms_quota", "sessions"))
        val reconnectC = mgr2.onIncomingEnvelope(envC, "reconnect", 179L, 6_500L) as UiReleaseDecision.Ignored
        assertEquals("LOCAL_SELECTION_PRESERVED", reconnectC.code)
        assertEquals("ui-10", reconnectC.state.activeConfig.uiVersion)
        // Channel target is still recorded so Settings accurately shows what stable currently points to
        assertEquals(12L, reconnectC.state.channelTarget?.revision)
        assertEquals("ui-12", reconnectC.state.channelTarget?.uiVersion)

        // User taps "跟随稳定版" -> immediately transitions to channel target C (r12)
        val (followed, needsFetch) = mgr2.followStable(179L, 7_000L)
        assertTrue(needsFetch)
        assertEquals(UiSelectionMode.FOLLOW_STABLE, followed.selectionMode)
        assertEquals("ui-12", followed.activeConfig.uiVersion)
        assertEquals(
            listOf(HomeLayoutSection.PROJECT_HUB, HomeLayoutSection.PLATFORMS_QUOTA, HomeLayoutSection.SESSIONS),
            followed.activeConfig.homeSectionOrder
        )

        // Built-in default recovery works offline and survives restart & reconnect
        val builtin = mgr2.restoreBuiltin(8_000L)
        assertEquals(UiSelectionMode.BUILTIN_DEFAULT, builtin.selectionMode)
        assertTrue(builtin.activeConfig.isBuiltin)
        val mgr3 = UiReleaseManager(kv, signer.rootPubB64, gatewayIdentity = "gw-main")
        val bootedBuiltin = mgr3.load(179L, 8_500L)
        assertEquals(UiSelectionMode.BUILTIN_DEFAULT, bootedBuiltin.selectionMode)
        assertTrue(bootedBuiltin.activeConfig.isBuiltin)
        val ignoredWhileBuiltin = mgr3.onIncomingEnvelope(envC, "reconnect", 179L, 9_000L) as UiReleaseDecision.Ignored
        assertEquals("LOCAL_SELECTION_PRESERVED", ignoredWhileBuiltin.code)
        assertTrue(ignoredWhileBuiltin.state.activeConfig.isBuiltin)
    }

    @Test
    fun fiveSlotHistoryNeverEvictsPinnedOrPreviousGoodAndScopesByGatewayIdentity() {
        val signer = EphemeralSigner()
        val kv = MemoryKvStore()
        val mgr = UiReleaseManager(kv, signer.rootPubB64, gatewayIdentity = "gw-alpha")
        mgr.load(179L, 1_000L)

        // Apply r1 and r2, mark displayed, then pin r1
        val r1 = (mgr.onIncomingEnvelope(signer.envelope(1L, "ui-1", sendModeQueue = "q1"), "home_enter", 179L, 2_000L) as UiReleaseDecision.Applied).state
        mgr.markDisplayed(r1.activeConfig, nowMs = 2_100L)
        val r2 = (mgr.onIncomingEnvelope(signer.envelope(2L, "ui-2", sendModeQueue = "q2"), "home_backoff", 179L, 2_500L) as UiReleaseDecision.Applied).state
        mgr.markDisplayed(r2.activeConfig, nowMs = 2_600L)
        val pinned = mgr.restorePreviousGood(179L, 3_000L)
        assertEquals("ui-1", pinned.pinnedSnapshot?.uiVersion)

        // Now follow stable and push 7 distinct revisions -> history capped at 5, active & previousGood stay intact
        mgr.followStable(179L, 3_500L)
        for (rev in 3L..9L) {
            val applied = mgr.onIncomingEnvelope(
                signer.envelope(rev, "ui-$rev", sendModeQueue = "q$rev"),
                "home_backoff",
                179L,
                4_000L + rev * 100L
            ) as UiReleaseDecision.Applied
            mgr.markDisplayed(applied.state.activeConfig, nowMs = 4_050L + rev * 100L)
        }
        val finalState = mgr.snapshotState()
        assertEquals(UiReleaseManager.DEFAULT_HISTORY_CAPACITY, finalState.recentHistory.size)
        assertEquals("ui-9", finalState.activeConfig.uiVersion)
        assertEquals("ui-8", finalState.previousGood?.uiVersion)

        // Different gatewayIdentity is strictly isolated; same gatewayIdentity shares state across LAN & Relay
        val otherGw = UiReleaseManager(kv, signer.rootPubB64, gatewayIdentity = "gw-beta")
        val otherState = otherGw.load(179L, 9_000L)
        assertEquals(0L, otherState.highestReceivedRevision)
        assertTrue(otherState.activeConfig.isBuiltin)

        val sameGwViaRelay = UiReleaseManager(kv, signer.rootPubB64, gatewayIdentity = "GW-ALPHA")
        val sharedState = sameGwViaRelay.load(179L, 9_000L)
        assertEquals(9L, sharedState.highestReceivedRevision)
        assertEquals("ui-9", sharedState.activeConfig.uiVersion)
    }

    @Test
    fun incompatibilityCorruptHashExpiredGrantMountFailureAndLegacyPayloadAreHandledSafely() {
        val signer = EphemeralSigner()
        val kv = MemoryKvStore()
        val mgr = UiReleaseManager(kv, signer.rootPubB64, gatewayIdentity = "gw-safe")
        mgr.load(179L, 1_000L)

        // Legacy payload (no release / compatibility / layout) verifies and defaults to standard home order
        val legacyEnv = signer.envelope(revision = 1L, legacyPayloadOnly = true, sendModeQueue = "旧等待")
        val legacyApplied = mgr.onIncomingEnvelope(legacyEnv, "home_enter", 179L, 2_000L) as UiReleaseDecision.Applied
        assertEquals(HomeLayoutSection.DEFAULT_ORDER, legacyApplied.state.activeConfig.homeSectionOrder)
        assertEquals("旧等待", legacyApplied.state.activeConfig.sendModeQueue)
        mgr.markDisplayed(legacyApplied.state.activeConfig, nowMs = 2_100L)

        // Incompatible APK versionCode -> rejected, active good UI preserved, channelTarget notes rejection
        val futureApk = signer.envelope(revision = 2L, uiVersion = "ui-2", minAppVersionCode = 250L)
        val rejApk = mgr.onIncomingEnvelope(futureApk, "home_backoff", 179L, 3_000L) as UiReleaseDecision.Ignored
        assertEquals("INCOMPATIBLE_APP_VERSION", rejApk.code)
        assertEquals(1L, rejApk.state.activeConfig.revision)
        assertFalse(rejApk.state.channelTarget?.compatible ?: true)

        // Unsupported layoutSchema -> rejected, active preserved
        val futureSchema = signer.envelope(revision = 3L, uiVersion = "ui-3", layoutSchema = 99)
        val rejSchema = mgr.onIncomingEnvelope(futureSchema, "home_backoff", 179L, 3_200L) as UiReleaseDecision.Ignored
        assertEquals("UNSUPPORTED_LAYOUT_SCHEMA", rejSchema.code)
        assertEquals(1L, rejSchema.state.activeConfig.revision)

        // Missing registered component -> rejected, active preserved
        val missingComp = signer.envelope(revision = 4L, uiVersion = "ui-4", reqComponents = listOf("sessions", "nonexistent_widget"))
        val rejComp = mgr.onIncomingEnvelope(missingComp, "home_backoff", 179L, 3_400L) as UiReleaseDecision.Ignored
        assertEquals("MISSING_COMPONENT", rejComp.code)
        assertEquals(1L, rejComp.state.activeConfig.revision)

        // Corrupted contentSha256 -> rejected
        val badHash = signer.envelope(revision = 5L, uiVersion = "ui-5", corruptContentHash = true)
        val rejHash = mgr.onIncomingEnvelope(badHash, "home_backoff", 179L, 3_600L) as UiReleaseDecision.Ignored
        assertEquals("CONTENT_HASH_MISMATCH", rejHash.code)
        assertEquals(1L, rejHash.state.activeConfig.revision)

        // Expired grant -> rejected (using realistic 2026 epoch timestamp so 2020 grant is strictly expired)
        val now2026Ms = 1_795_920_000_000L
        val expired = signer.envelope(revision = 6L, uiVersion = "ui-6", expiresAt = "2020-01-01T00:00:00Z")
        val rejExp = mgr.onIncomingEnvelope(expired, "home_backoff", 179L, now2026Ms) as UiReleaseDecision.Ignored
        assertEquals("EXPIRED_GRANT", rejExp.code)

        // Mount / first-frame failure on r7 -> auto falls back to r1 and does NOT remount r7 on restart
        val env7 = signer.envelope(revision = 7L, uiVersion = "ui-7", homeOrder = listOf("platforms_quota", "sessions", "project_hub"))
        val applied7 = mgr.onIncomingEnvelope(env7, "home_backoff", 179L, 4_000L) as UiReleaseDecision.Applied
        assertEquals(7L, applied7.state.activeConfig.revision)
        val afterCrash = mgr.markMountFailed(applied7.state.activeConfig, "compose_crash", 179L, 4_100L)
        assertEquals(1L, afterCrash.activeConfig.revision)

        val mgrRestart = UiReleaseManager(kv, signer.rootPubB64, gatewayIdentity = "gw-safe")
        val afterRestart = mgrRestart.load(179L, 5_000L)
        assertEquals(1L, afterRestart.activeConfig.revision)
        val retryBad7 = mgrRestart.onIncomingEnvelope(env7, "reconnect", 179L, 5_500L) as UiReleaseDecision.Ignored
        assertEquals("KNOWN_FAILED_SNAPSHOT", retryBad7.code)
        assertEquals(1L, retryBad7.state.activeConfig.revision)
    }

    @Test
    fun backoffScheduleMetricsAndDualSkinSourceContractsHold() {
        assertEquals(4_000L, UiReleaseManager.nextHomeCheckBackoffMs(0))
        assertEquals(8_000L, UiReleaseManager.nextHomeCheckBackoffMs(1))
        assertEquals(15_000L, UiReleaseManager.nextHomeCheckBackoffMs(2))
        assertEquals(30_000L, UiReleaseManager.nextHomeCheckBackoffMs(3))
        assertEquals(60_000L, UiReleaseManager.nextHomeCheckBackoffMs(4))
        assertEquals(60_000L, UiReleaseManager.nextHomeCheckBackoffMs(99))

        val signer = EphemeralSigner()
        val mgr = UiReleaseManager(MemoryKvStore(), signer.rootPubB64)
        mgr.recordHomeCheckMetric(notModified = false, bodyBytes = 1480L, latencyMs = 12L)
        mgr.recordHomeCheckMetric(notModified = true, bodyBytes = 0L, latencyMs = 5L)
        mgr.recordChatSseMetric(bodyBytes = 1520L, latencyMs = 3L)
        val m = mgr.snapshotState().syncMetrics
        assertEquals(2, m.homeCheckRequests)
        assertEquals(1, m.homeCheck200Count)
        assertEquals(1, m.homeCheck304Count)
        assertEquals(1480L, m.homeCheckBytes)
        assertEquals(5L, m.homeCheckLastLatencyMs)
        assertEquals(1, m.chatSseEvents)
        assertEquals(1520L, m.chatSseBytes)

        // Paper Journal 0 GlassProbe check
        val prev = GlassProbe.testTrace
        val hits = mutableListOf<String>()
        try {
            GlassProbe.testTrace = GlassTrace { hits.add(it) }
            Modifier.journalStamp(night = false, tint = JournalPaper.stamp("mint", false), selected = true, cornerRadius = 6.dp)
            assertTrue("Paper UI version controls must trigger 0 GlassProbe hits", hits.isEmpty())
        } finally {
            GlassProbe.testTrace = prev
        }

        // Source contracts: Home has NO persistent UI version buttons; Settings Appearance has them in both skins
        val root = File("src/main/kotlin/com/lumi/agentpocket")
        val comments = Regex("""/\*[\s\S]*?\*/|//[^\n]*""")
        fun readCode(rel: String) = File(root, rel).readText().replace(comments, "")

        val glassHome = readCode("feature/workbench/PlatformWorkbenchScreen.kt")
        assertTrue(glassHome.contains("LocalUiConfig.current") && glassHome.contains("uiConfig.homeSectionOrder"))
        assertFalse("Glass Home must NOT add persistent rollback button", glassHome.contains("恢复上一版"))
        assertFalse("Glass Home must NOT add persistent follow button", glassHome.contains("跟随稳定版"))

        val paperHome = readCode("feature/journal/JournalDirectoryScreen.kt")
        assertTrue(paperHome.contains("LocalUiConfig.current") && paperHome.contains("uiConfig.homeSectionOrder"))
        assertFalse("Paper Home must NOT add persistent rollback button", paperHome.contains("恢复上一版"))
        assertFalse("Paper Home must NOT add persistent follow button", paperHome.contains("跟随稳定版"))

        val glassSettings = readCode("feature/workbench/PocketSettingsSheet.kt")
        val paperSettings = readCode("core/theme/sheet/PaperSettingsPage.kt")
        for (settings in listOf(glassSettings, paperSettings)) {
            assertTrue(settings.contains("R.string.settings_ui_version") || settings.contains("界面版本"))
            assertTrue(settings.contains("R.string.settings_ui_restore_previous") || settings.contains("恢复上一版"))
            assertTrue(settings.contains("R.string.settings_ui_follow_mainline") || settings.contains("跟随主线"))
            assertTrue(settings.contains("R.string.settings_ui_restore_builtin") || settings.contains("内置界面"))
            assertTrue(settings.contains("onRestorePrevious = onRestorePreviousUiVersion"))
            assertTrue(settings.contains("onFollowStable = onFollowStableUiVersion"))
            assertTrue(settings.contains("onRestoreBuiltin = onRestoreBuiltinUiVersion"))
        }
        val glassCall = Regex("""\b(liquidGlass\w*|drawBackdrop|GlassProbe\.hit)\s*\(""")
        assertFalse("Paper Settings must stay 100% free of Liquid Glass calls", glassCall.containsMatchIn(paperSettings))

        // Responsibility boundary: UiConfigStore strictly owns signed config verification/parsing, NOT session display helpers
        val uiConfigStoreSrc = readCode("core/update/UiConfigStore.kt")
        assertFalse(uiConfigStoreSrc.contains("cleanSessionPreview"))
        assertFalse(uiConfigStoreSrc.contains("compactRelativeTime"))
        assertFalse(uiConfigStoreSrc.contains("isSubagentOrAutoSession"))

        // P-WN target-page mount proof contracts: MainActivity must NOT blindly markDisplayed at root,
        // must wire ThemeMount failure recovery & ON_STOP cancel, and both Home screens must host HomeUiLayoutMountProof
        val mainActivitySrc = readCode("MainActivity.kt")
        assertFalse("MainActivity root must NOT call vm.markUiConfigDisplayed directly", mainActivitySrc.contains("vm.markUiConfigDisplayed("))
        assertTrue("MainActivity must wire LocalHomeUiMountObserver", mainActivitySrc.contains("LocalHomeUiMountObserver provides"))
        assertTrue("MainActivity ON_STOP must cancel in-flight mount attempt", mainActivitySrc.contains("vm.cancelUiConfigMountAttempt()"))
        assertTrue("MainActivity ThemeMount onFailure must invoke markUiConfigMountFailed", mainActivitySrc.contains("vm.markUiConfigMountFailed("))
        assertTrue("Glass Home must mount HomeUiLayoutMountProof", glassHome.contains("HomeUiLayoutMountProof("))
        assertTrue("Paper Home must mount HomeUiLayoutMountProof", paperHome.contains("HomeUiLayoutMountProof("))
        assertTrue("Glass Home must preserve outer viewport anchor on reorder", glassHome.contains("HomeUiLayoutViewportAnchor("))
        assertTrue("Paper Home must preserve outer viewport anchor on reorder", paperHome.contains("HomeUiLayoutViewportAnchor("))
    }

    @Test
    fun outerViewportAnchorKeepsTopHeaderAndPinnedRowsInViewportAcrossAToBToAAndPreservesScrolledSection() {
        val orderA = listOf(HomeLayoutSection.SESSIONS, HomeLayoutSection.PLATFORMS_QUOTA, HomeLayoutSection.PROJECT_HUB)
        val orderB = listOf(HomeLayoutSection.PLATFORMS_QUOTA, HomeLayoutSection.SESSIONS, HomeLayoutSection.PROJECT_HUB)
        val glassKey: (HomeLayoutSection) -> String = { section ->
            when (section) {
                HomeLayoutSection.SESSIONS -> "home_sessions_tabs"
                HomeLayoutSection.PLATFORMS_QUOTA -> "platforms_grid"
                HomeLayoutSection.PROJECT_HUB -> "home_project_hub"
            }
        }
        val paperKey: (HomeLayoutSection) -> String = { section ->
            when (section) {
                HomeLayoutSection.SESSIONS -> "journal_home_sessions"
                HomeLayoutSection.PLATFORMS_QUOTA -> "journal_platform_ledger"
                HomeLayoutSection.PROJECT_HUB -> "journal_project_folio"
            }
        }

        // 1. P-XC exact repro: user starts at top of A1 -> B2 -> A3 on both Glass and Paper.
        // Without anchor restoration, Compose's LazyListState tracks the old index-0 key ("platforms_grid")
        // down to index 1 on B2->A3, scrolling the Sessions card header & pinned rows above the viewport!
        for (keyFn in listOf(glassKey, paperKey)) {
            val a1ToB2 = resolveHomeViewportAnchorAfterReorder(
                preReorderAnchor = HomeViewportAnchor(0, 0, keyFn(HomeLayoutSection.SESSIONS)),
                oldOrder = orderA,
                newOrder = orderB,
                hasUpdateBanner = false,
                sectionKeyOf = keyFn
            )
            assertEquals(HomeViewportTarget(0, 0), a1ToB2)

            val b2ToA3 = resolveHomeViewportAnchorAfterReorder(
                preReorderAnchor = HomeViewportAnchor(0, 0, keyFn(HomeLayoutSection.PLATFORMS_QUOTA)),
                oldOrder = orderB,
                newOrder = orderA,
                hasUpdateBanner = false,
                sectionKeyOf = keyFn
            )
            assertEquals("B2->A3 must anchor cleanly at (0,0) so Sessions header & pinned rows return to top", HomeViewportTarget(0, 0), b2ToA3)

            // 2. If user explicitly scrolled down to place Sessions at index 1 in B2, B2->A3 follows Sessions to index 0
            val scrolledSessionsB2ToA3 = resolveHomeViewportAnchorAfterReorder(
                preReorderAnchor = HomeViewportAnchor(1, 0, keyFn(HomeLayoutSection.SESSIONS)),
                oldOrder = orderB,
                newOrder = orderA,
                hasUpdateBanner = false,
                sectionKeyOf = keyFn
            )
            assertEquals(HomeViewportTarget(0, 0), scrolledSessionsB2ToA3)

            // 3. If user explicitly scrolled down to Project Hub (index 2, offset 40), reorder keeps them on Project Hub
            val scrolledProjectHub = resolveHomeViewportAnchorAfterReorder(
                preReorderAnchor = HomeViewportAnchor(2, 40, keyFn(HomeLayoutSection.PROJECT_HUB)),
                oldOrder = orderA,
                newOrder = orderB,
                hasUpdateBanner = false,
                sectionKeyOf = keyFn
            )
            assertEquals(HomeViewportTarget(2, 40), scrolledProjectHub)

            // 4. With update banner at index 0, scrolled Sessions at index 2 in B2 shifts to index 1 in A3
            val withBanner = resolveHomeViewportAnchorAfterReorder(
                preReorderAnchor = HomeViewportAnchor(2, 12, keyFn(HomeLayoutSection.SESSIONS)),
                oldOrder = orderB,
                newOrder = orderA,
                hasUpdateBanner = true,
                sectionKeyOf = keyFn
            )
            assertEquals(HomeViewportTarget(1, 12), withBanner)
        }
    }

    @Test
    fun targetPageMountProofProtectsPreviousGoodFromUnmountedChatPushAndDistinguishesCrashFromOsKill() {
        val signer = EphemeralSigner()
        val kv = MemoryKvStore()
        val mgr = UiReleaseManager(kv, signer.rootPubB64, gatewayIdentity = "gw-mount")
        mgr.load(179L, 1_000L)

        // 1. User genuinely renders A (r1) on Platform Home -> marked displayed
        val envA = signer.envelope(1L, "ui-1", homeOrder = listOf("sessions", "platforms_quota", "project_hub"))
        val stA = (mgr.onIncomingEnvelope(envA, "home_enter", 179L, 2_000L) as UiReleaseDecision.Applied).state
        mgr.beginMountAttempt(stA.activeConfig, "platform_home_glass", 2_050L)
        val displayedA = mgr.markDisplayed(stA.activeConfig, "platform_home_glass", 2_100L)
        assertTrue(displayedA.activeDisplayed)

        // 2. User enters Chat; Chat SSE pushes B (r2) and then C (r3) while Home is NOT mounted
        val envB = signer.envelope(2L, "ui-2", homeOrder = listOf("platforms_quota", "sessions", "project_hub"))
        val stB = (mgr.onIncomingEnvelope(envB, "chat_sse", 179L, 3_000L) as UiReleaseDecision.Applied).state
        assertFalse("Unmounted B received in Chat must NOT be marked displayed", stB.activeDisplayed)
        assertEquals("ui-1", stB.previousGood?.uiVersion)

        val envC = signer.envelope(3L, "ui-3", homeOrder = listOf("project_hub", "sessions", "platforms_quota"))
        val stC = (mgr.onIncomingEnvelope(envC, "chat_sse", 179L, 3_500L) as UiReleaseDecision.Applied).state
        assertFalse("Unmounted C received in Chat must NOT be marked displayed", stC.activeDisplayed)
        // Crucial: previousGood is STILL truly-displayed A (ui-1), NOT unmounted B (ui-2)!
        assertEquals("ui-1", stC.previousGood?.uiVersion)

        // 3. OS kills process while user is still in Chat (no beginMountAttempt for C) -> reboot does NOT treat C as failed!
        val afterChatKill = UiReleaseManager(kv, signer.rootPubB64, gatewayIdentity = "gw-mount").load(179L, 4_000L)
        assertEquals("ui-3", afterChatKill.activeConfig.uiVersion)
        assertFalse(afterChatKill.activeDisplayed)
        assertEquals("ui-1", afterChatKill.previousGood?.uiVersion)

        // 4. User visits Home, then leaves/backgrounds normally (cancelMountAttempt via onDispose / ON_STOP) before first frame -> OS kill is STILL NOT treated as failure!
        val mgrNormalBg = UiReleaseManager(kv, signer.rootPubB64, gatewayIdentity = "gw-mount")
        mgrNormalBg.load(179L, 4_100L)
        mgrNormalBg.beginMountAttempt(afterChatKill.activeConfig, "platform_home_glass", 4_200L)
        mgrNormalBg.cancelMountAttempt(afterChatKill.activeConfig)
        val afterNormalKill = UiReleaseManager(kv, signer.rootPubB64, gatewayIdentity = "gw-mount").load(179L, 4_500L)
        assertEquals("ui-3", afterNormalKill.activeConfig.uiVersion)

        // 5. Real crash mid-mount on Home (beginMountAttempt WITHOUT cancel or markDisplayed) -> next reopen auto-recovers to truly-used A (ui-1) and blocks C!
        val mgrCrash = UiReleaseManager(kv, signer.rootPubB64, gatewayIdentity = "gw-mount")
        val beforeCrash = mgrCrash.load(179L, 5_000L)
        mgrCrash.beginMountAttempt(beforeCrash.activeConfig, "platform_home_glass", 5_100L)
        // Simulated hard crash here (process dies without onDispose/ON_STOP/markDisplayed)

        val mgrRecovered = UiReleaseManager(kv, signer.rootPubB64, gatewayIdentity = "gw-mount")
        val recovered = mgrRecovered.load(179L, 6_000L)
        assertEquals("Must automatically recover to truly-displayed previous good ui-1", "ui-1", recovered.activeConfig.uiVersion)
        assertTrue(recovered.activeDisplayed)
        assertTrue(recovered.lastFailureMessage.contains("ui-3"))

        // Reconnect pushing failed C (r3) again MUST NOT remount failed C
        val retryC = mgrRecovered.onIncomingEnvelope(envC, "reconnect", 179L, 6_500L) as UiReleaseDecision.Ignored
        assertEquals("KNOWN_FAILED_SNAPSHOT", retryC.code)
        assertEquals("ui-1", retryC.state.activeConfig.uiVersion)
    }

    @Test
    fun homePositionMemoryHostWiringCoordinatesInitialRestoreAndHotReorderWithoutCompetingScroll() {
        // 1. Gateway identity scope: blank/empty yields null; skin and layout version never enter scope
        assertEquals(null, normalizeHomePositionGatewayScope(null))
        assertEquals(null, normalizeHomePositionGatewayScope(""))
        assertEquals(null, normalizeHomePositionGatewayScope("   "))
        assertEquals(
            "550e8400-e29b-41d4-a716-446655440000",
            normalizeHomePositionGatewayScope("  550e8400-e29b-41d4-a716-446655440000  ")
        )

        // 2. Shared logical section keys cover optional update banner and hot homeSectionOrder identically across skins
        val orderA = listOf(HomeLayoutSection.SESSIONS, HomeLayoutSection.PLATFORMS_QUOTA, HomeLayoutSection.PROJECT_HUB)
        val orderB = listOf(HomeLayoutSection.PLATFORMS_QUOTA, HomeLayoutSection.SESSIONS, HomeLayoutSection.PROJECT_HUB)
        val keysA = buildHomeLogicalSectionKeys(orderA, hasUpdateBanner = false)
        val keysBWithUpdate = buildHomeLogicalSectionKeys(orderB, hasUpdateBanner = true)
        assertEquals(listOf("sessions", "platforms_quota", "project_hub"), keysA)
        assertEquals(listOf("update", "platforms_quota", "sessions", "project_hub"), keysBWithUpdate)

        // 3. Initial mount restore resolves saved sections anchor across skin switch & hot-reordered sections
        val backing = mutableMapOf<String, String>()
        val memory = HomePositionMemory("gw-unified", backing::get) { k, v -> backing[k] = v }
        assertEquals(null, resolveHomeInitialSectionRestore(null, keysA))
        assertEquals(null, resolveHomeInitialSectionRestore(memory, keysA))

        saveHomeSectionAnchorIfValid(memory, keysA, index = 2, offset = 64)
        val restoredOnB = resolveHomeInitialSectionRestore(memory, keysBWithUpdate)
        assertEquals(HomeViewportTarget(index = 3, scrollOffset = 64), restoredOnB)

        // 4. Settled hot-reorder A -> B -> A persists clean top anchor without losing sessions header
        val savedAfterB = saveHomeSectionAnchorIfValid(memory, buildHomeLogicalSectionKeys(orderB, false), 0, 0)
        assertNotNull(savedAfterB)
        assertEquals(listOf("platforms_quota", "sessions", "project_hub"), memory.anchor(HOME_SECTIONS_MEMORY_SLOT)?.keys)
        val savedAfterA = saveHomeSectionAnchorIfValid(memory, keysA, 0, 0)
        assertNotNull(savedAfterA)
        assertEquals(HomeViewportTarget(0, 0), resolveHomeInitialSectionRestore(memory, keysA))

        // 5. Source contracts: MainActivity provides LocalHomePositionMemory outside ThemeMount/home route;
        //    both skins share logicalSectionKeys via HomeUiLayoutViewportAnchor without competing outer rememberHomeListState;
        //    HomeUiLayoutMountProof preserved; Paper Journal remains 100% Liquid-Glass-free.
        val root = File("src/main/kotlin/com/lumi/agentpocket")
        val comments = Regex("""/\*[\s\S]*?\*/|//[^\n]*""")
        fun readCode(rel: String) = File(root, rel).readText().replace(comments, "")

        val mainSrc = readCode("MainActivity.kt")
        val memIdx = mainSrc.indexOf("rememberHomePositionMemory(")
        val themeMountIdx = mainSrc.indexOf("ThemeMount(")
        assertTrue("MainActivity must construct rememberHomePositionMemory outside ThemeMount/home route", memIdx in 0 until themeMountIdx)
        assertTrue("MainActivity must derive scope from PocketHttp.knownGatewayId", mainSrc.contains("PocketHttp.knownGatewayId("))
        assertTrue("MainActivity must provide LocalHomePositionMemory", mainSrc.contains("LocalHomePositionMemory provides"))

        val glassHome = readCode("feature/workbench/PlatformWorkbenchScreen.kt")
        val paperHome = readCode("feature/journal/JournalDirectoryScreen.kt")
        for ((name, src) in listOf("Glass Home" to glassHome, "Paper Home" to paperHome)) {
            assertTrue("$name must pass logicalSectionKeys to HomeUiLayoutViewportAnchor", src.contains("logicalSectionKeys = logicalSectionKeys"))
            assertTrue("$name must preserve HomeUiLayoutMountProof", src.contains("HomeUiLayoutMountProof("))
            assertFalse("$name outer list must NOT use rememberHomeListState(\"sections\") to avoid competing scrollToItem", src.contains("rememberHomeListState(\"sections\""))
        }
        val glassCall = Regex("""\b(liquidGlass\w*|drawBackdrop|GlassProbe\.hit)\s*\(""")
        assertFalse("Paper Home must stay 100% free of Liquid Glass calls", glassCall.containsMatchIn(paperHome))
    }

    @Test
    fun reverseStreamOutlineAndPrevQuestionJumpsClearBottomFloatingBar() {
        // Negative scrollOffset in reverseLayout = true shifts the jumped item UP above the bottom-right jump bar
        assertEquals(
            -160,
            ReverseStreamExpandCompensation.resolveReverseStreamJumpScrollOffsetPx(
                targetReverseIndex = 30,
                pureReadingMode = false,
                clearancePx = 160
            )
        )
        assertEquals(
            0,
            ReverseStreamExpandCompensation.resolveReverseStreamJumpScrollOffsetPx(
                targetReverseIndex = 0,
                pureReadingMode = false,
                clearancePx = 160
            )
        )
        assertEquals(
            0,
            ReverseStreamExpandCompensation.resolveReverseStreamJumpScrollOffsetPx(
                targetReverseIndex = 30,
                pureReadingMode = true,
                clearancePx = 160
            )
        )
        assertTrue(ReverseStreamExpandCompensation.OUTLINE_JUMP_CLEARANCE_DP >= 72)

        val root = File("src/main/kotlin/com/lumi/agentpocket")
        val comments = Regex("""/\*[\s\S]*?\*/|//[^\n]*""")
        val paperStream = File(root, "feature/journal/chat/JournalMessageStream.kt").readText().replace(comments, "")
        val glassStream = File(root, "feature/map/ArchipelagoMessageStream.kt").readText().replace(comments, "")
        assertTrue("Paper chat stream must clear floating bar on outline/prev jump", paperStream.contains("resolveReverseStreamJumpScrollOffsetPx("))
        assertTrue("Glass chat stream must clear floating bar on outline/prev jump", glassStream.contains("resolveReverseStreamJumpScrollOffsetPx("))
        assertFalse("Paper chat stream must not call zero-offset animateScrollToItem(revIdx)", paperStream.contains("animateScrollToItem(revIdx)"))
        assertFalse("Glass chat stream must not call zero-offset animateScrollToItem(revIdx)", glassStream.contains("animateScrollToItem(revIdx)"))
    }

    @Test
    fun coldStartClampedInitialRestorePreservesTargetOffsetAndBlocksPrematureOverwrite() {
        val target = HomeViewportTarget(index = 0, scrollOffset = 473)
        // Frame 0 clamps 473 -> 429 before Paper masthead headerHeightPx (+44px) finishes measuring
        assertFalse(isHomeInitialRestoreSatisfied(currentIndex = 0, currentOffset = 429, target = target))
        // Must NOT overwrite persisted 473 with clamped 429 while pendingInitialTarget is still active
        assertFalse(
            shouldPersistHomeSectionAnchor(
                restoredForMemory = true,
                pendingInitialTarget = target,
                orderSettled = true
            )
        )
        // Once Frame 1 layout grows and re-applies 473, restore is satisfied and persistence resumes
        assertTrue(isHomeInitialRestoreSatisfied(currentIndex = 0, currentOffset = 473, target = target))
        assertTrue(
            shouldPersistHomeSectionAnchor(
                restoredForMemory = true,
                pendingInitialTarget = null,
                orderSettled = true
            )
        )
        // Active hot-reorder still blocks mid-transition write-back
        assertFalse(
            shouldPersistHomeSectionAnchor(
                restoredForMemory = true,
                pendingInitialTarget = null,
                orderSettled = false
            )
        )
    }
}
