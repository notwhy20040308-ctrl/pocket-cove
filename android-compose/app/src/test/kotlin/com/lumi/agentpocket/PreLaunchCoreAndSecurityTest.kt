package com.lumi.agentpocket

import androidx.compose.ui.graphics.Color
import java.io.File
import java.io.IOException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Pre-launch security, stability, branding, session-goal lifecycle, and high-frequency English tests:
 * - [P0-1] End-to-end sessionGoal persistence across idle snapshots, task_boundary, follow-up/compact, completion & new goal
 * - [B-1 / P1-3] Private-LAN cleartext HTTP support, leading-zero IPv4 rejection, & channel-strict HTTPS for direct_mtls/relay
 * - [P1-4] PocketStore unified busy_timeout + transactional putAll + cold-start hydration/pairing/theme serialization
 * - [P1-5] OTA APK verification off Main/SSE thread + atomic binding against same-channel swap + failure reset
 * - [P1-9 / P2] Dual-skin About & Open-Source Licenses Paper redlines, dual-license scope wording, & brand hygiene
 * - [B-5 / P1-5 / P1-8] Unified K/M/B token formatting, PocketDiagnosticsSheet i18n, and English model labels
 */
class PreLaunchCoreAndSecurityTest {

    private fun resolveKotlinRoot(): File =
        File("src/main/kotlin/com/lumi/agentpocket").let {
            if (it.isDirectory) it else File("app/src/main/kotlin/com/lumi/agentpocket")
        }

    private fun resolveJavaRoot(): File =
        File("src/main/java/com/lumi/agentpocket").let {
            if (it.isDirectory) it else File("app/src/main/java/com/lumi/agentpocket")
        }

    private fun stripComments(src: String): String =
        src.replace(Regex("""/\*[\s\S]*?\*/|//[^\n]*"""), "")

    @Test
    fun sessionGoalEndToEndClosedLoopThroughSnapshotLoaderAndStreamEventProcessor() {
        val sid = "antigravity:goal-e2e-1"

        // 1. Open an IDLE session that already has an active long_goal in session.goal + idle progress.goal
        val activeGoalJson = JSONObject()
            .put("id", "goal-1")
            .put("title", "Ship Pocket Cove v1.0")
            .put("detail", "Complete all P0/P1 fixes and verify")
            .put("status", "active")
            .put("mode", "long_goal")
            .put("startedAt", "2026-12-02T00:00:00Z")
            .put("updatedAt", "2026-12-02T00:10:00Z")
        val sessionJson = JSONObject()
            .put("id", sid)
            .put("agent", "antigravity")
            .put("status", "idle")
            .put("displayTitle", "Release Goal Thread")
            .put("goal", activeGoalJson)
        val parsedSession = PocketModels.SessionItem().apply {
            id = sid
            agent = "antigravity"
            status = "idle"
            displayTitle = "Release Goal Thread"
            raw = sessionJson
            PocketModels.parseSessionGoal(sessionJson, this)
        }
        assertTrue("PocketModels.parseSessionGoal must capture explicit session.goal", parsedSession.hasGoalField)
        assertNotNull(parsedSession.goalJson)
        // Verify PocketModels.parseSession delegates to parseSessionGoal
        val pocketModelsSrc = stripComments(File(resolveJavaRoot(), "PocketModels.java").readText(Charsets.UTF_8))
        assertTrue("PocketModels.parseSession must invoke parseSessionGoal", pocketModelsSrc.contains("parseSessionGoal(s, item);"))

        val idleProgressJson = JSONObject()
            .put("schemaVersion", 2)
            .put("sessionId", sid)
            .put("platform", "antigravity")
            .put("status", "idle")
            .put("goal", activeGoalJson)
        val messagesRes = JSONObject()
            .put("status", "idle")
            .put("session", sessionJson)
            .put("progress", idleProgressJson)

        val openedState = AgentPocketUiState(
            activeSession = parsedSession,
            sessions = listOf(parsedSession),
            chatStatus = "idle"
        )
        val afterSnapshot = applySessionSnapshotMetadata(
            st = openedState,
            sid = sid,
            res = messagesRes,
            snapshotObj = sessionJson,
            progressObj = idleProgressJson,
            refreshed = parsedSession
        )
        assertEquals("idle", afterSnapshot.chatStatus)
        assertNull("Idle session must keep runProgress null so it is never falsely marked running", afterSnapshot.runProgress)
        assertNotNull("Idle session MUST preserve sessionGoal", afterSnapshot.sessionGoal)
        assertEquals("goal-1", afterSnapshot.sessionGoal?.id)
        assertEquals("active", afterSnapshot.sessionGoal?.status)
        assertTrue(afterSnapshot.sessionGoal?.isLongGoal == true)
        assertEquals("2026-12-02T00:00:00Z", afterSnapshot.sessionGoal?.startedAt)
        assertEquals("2026-12-02T00:10:00Z", afterSnapshot.sessionGoal?.updatedAt)

        // 2. Follow-up user message or /compact (newInput == true) clears turn tools/progress but keeps sessionGoal!
        val afterFollowUp = SessionStreamEventProcessor.applyMessageEventState(
            current = afterSnapshot.copy(
                runProgress = RunProgressModels.RunProgressSnapshot(platform = "antigravity", status = "running"),
                liveTools = listOf(LiveToolActivity("t1", "grep", "running"))
            ),
            mapData = afterSnapshot.mapData,
            nextQueued = emptyList(),
            newInput = true
        )
        assertNull("newInput clears turn-level runProgress", afterFollowUp.runProgress)
        assertTrue("newInput clears turn-level liveTools", afterFollowUp.liveTools.isEmpty())
        assertEquals("Follow-up / /compact MUST NOT clear sessionGoal", afterSnapshot.sessionGoal, afterFollowUp.sessionGoal)

        // 3. Mid-turn task_boundary (missing mode) arrives via SSE progress: must NOT masquerade as long_goal or clobber sessionGoal
        val taskBoundaryPayload = JSONObject()
            .put("schemaVersion", 2)
            .put("sessionId", sid)
            .put("platform", "antigravity")
            .put("status", "running")
            .put("goal", JSONObject().put("title", "Inspect PocketHttp.java").put("status", "active"))
        val parsedBoundary = RunProgressModels.parseProgressJson(taskBoundaryPayload, "antigravity")
        assertFalse("Missing mode must NOT default to long_goal", parsedBoundary.goal?.isLongGoal == true)
        assertEquals("", parsedBoundary.goal?.mode)

        val afterBoundary = SessionStreamEventProcessor.applyProgressEventState(
            current = afterFollowUp,
            sid = sid,
            payload = taskBoundaryPayload
        ).state
        assertEquals("running", afterBoundary.chatStatus)
        assertEquals("Inspect PocketHttp.java", afterBoundary.runProgress?.goal?.title)
        assertEquals("Turn task_boundary must not overwrite active sessionGoal", "goal-1", afterBoundary.sessionGoal?.id)
        assertEquals("Ship Pocket Cove v1.0", afterBoundary.sessionGoal?.title)

        // 4. Turn ends -> SSE event: status (idle) arrives without goal field -> clears runProgress, KEEPS sessionGoal!
        val afterIdleStatus = SessionStreamEventProcessor.applyStatusEventState(
            current = afterBoundary,
            sid = sid,
            payload = JSONObject().put("status", "idle")
        ).state
        assertEquals("idle", afterIdleStatus.chatStatus)
        assertNull("Idle status clears turn runProgress", afterIdleStatus.runProgress)
        assertEquals("Idle status MUST preserve active sessionGoal", "goal-1", afterIdleStatus.sessionGoal?.id)
        assertEquals("active", afterIdleStatus.sessionGoal?.status)

        // 5. Goal finishes -> SSE progress delivers completed long_goal while idle
        val completedGoalPayload = JSONObject()
            .put("schemaVersion", 2)
            .put("sessionId", sid)
            .put("platform", "antigravity")
            .put("status", "idle")
            .put(
                "goal",
                JSONObject()
                    .put("goalId", "goal-1")
                    .put("title", "Ship Pocket Cove v1.0")
                    .put("status", "completed")
                    .put("mode", "long_goal")
                    .put("updatedAt", "2026-12-02T00:25:00Z")
            )
        val afterCompleted = SessionStreamEventProcessor.applyProgressEventState(
            current = afterIdleStatus,
            sid = sid,
            payload = completedGoalPayload
        ).state
        assertEquals("idle", afterCompleted.chatStatus)
        assertNull(afterCompleted.runProgress)
        assertEquals("goal-1", afterCompleted.sessionGoal?.id)
        assertEquals("completed", afterCompleted.sessionGoal?.status)

        // 6. User starts a NEW /goal -> SSE progress updates sessionGoal to goal-2 (active)
        val newGoalPayload = JSONObject()
            .put("schemaVersion", 2)
            .put("sessionId", sid)
            .put("platform", "antigravity")
            .put("status", "running")
            .put(
                "goal",
                JSONObject()
                    .put("id", "goal-2")
                    .put("title", "Prepare Play Store listing")
                    .put("status", "active")
                    .put("mode", "long_goal")
            )
        val afterNewGoal = SessionStreamEventProcessor.applyProgressEventState(
            current = afterCompleted,
            sid = sid,
            payload = newGoalPayload
        ).state
        assertEquals("goal-2", afterNewGoal.sessionGoal?.id)
        assertEquals("active", afterNewGoal.sessionGoal?.status)
        assertEquals("Prepare Play Store listing", afterNewGoal.sessionGoal?.title)

        // 7. Explicit "goal": null clears goal cleanly (distinct from missing goal field!)
        val explicitNullProgress = RunProgressModels.parseProgressJson(
            JSONObject()
                .put("schemaVersion", 2)
                .put("sessionId", sid)
                .put("platform", "antigravity")
                .put("status", "running")
                .put("goal", JSONObject.NULL),
            fallbackPlatform = "antigravity",
            existing = afterNewGoal.runProgress
        )
        assertTrue(explicitNullProgress.hasGoalField)
        assertNull("Explicit goal:null must NOT inherit existing.goal", explicitNullProgress.goal)

        val afterExplicitClear = SessionStreamEventProcessor.applySessionEventState(
            current = afterNewGoal,
            sid = sid,
            payload = JSONObject().put("id", sid).put("goal", JSONObject.NULL)
        )
        assertNull("Explicit session goal:null clears sessionGoal", afterExplicitClear.sessionGoal)

        // 8. Pure mergeSessionGoal sessionChanged resets cleanly
        assertNull(
            mergeSessionGoal(
                current = afterNewGoal.sessionGoal,
                incoming = null,
                hasGoalField = false,
                sessionChanged = true
            )
        )
        assertEquals(
            afterNewGoal.sessionGoal,
            mergeSessionGoal(
                current = afterNewGoal.sessionGoal,
                incoming = null,
                hasGoalField = false,
                sessionChanged = false
            )
        )
    }

    @Test
    fun cleartextGuardPermitsPrivateLanRejectsLeadingZerosAndForcesHttpsOnDirectMtlsAndRelay() {
        // Allowed private / local / Tailscale / mDNS HTTP endpoints on LAN channel
        val permittedLan = listOf(
            "http://192.168.50.10:8899",
            "http://10.0.0.5:8899",
            "http://172.16.0.8:8899",
            "http://172.31.255.254:8899",
            "http://100.64.1.2:8899",
            "http://100.127.255.254:8899",
            "http://127.0.0.1:8899",
            "http://localhost:8899",
            "http://[::1]:8899",
            "http://169.254.1.5:8899",
            "http://my-pc.local:8899",
            "https://example.com",
            "https://relay.example.com/api/relay/pair"
        )
        for (url in permittedLan) {
            assertTrue("Expected LAN endpoint to be permitted: $url", PocketHttp.isCleartextEndpointPermitted(url))
            assertTrue("Expected lan channel to permit: $url", PocketHttp.isEndpointTransportPermitted("lan", url))
            PocketHttp.validateEndpointTransportSecurity("lan", url)
        }

        // Hard-rejected public HTTP AND leading-zero octal-ambiguous IPv4 endpoints
        val blockedLan = listOf(
            "http://example.com",
            "http://example.com:8899/api/health",
            "http://8.8.8.8:8899",
            "http://172.32.0.1:8899",
            "http://172.15.255.255:8899",
            "http://100.63.255.255:8899",
            "http://100.128.0.1:8899",
            "http://192.169.1.1:8899",
            "http://notlocal.com.local.evil.com:8899",
            "http://010.8.8.8:8899",
            "http://192.168.01.1:8899",
            "http://0127.0.0.1:8899",
            "http://10.00.0.1:8899"
        )
        for (url in blockedLan) {
            assertFalse("Expected endpoint to be BLOCKED: $url", PocketHttp.isCleartextEndpointPermitted(url))
            try {
                PocketHttp.validateEndpointTransportSecurity("lan", url)
                fail("Expected validateEndpointTransportSecurity to throw IOException for $url")
            } catch (expected: IOException) {
                assertTrue(
                    "Expected CleartextNotPermittedException for $url, got ${expected.javaClass.name}",
                    expected is PocketHttp.CleartextNotPermittedException
                )
            }
        }

        // direct_mtls and relay MUST strictly require HTTPS — even private LAN / loopback / .local HTTP is forbidden!
        val blockedForSecureChannels = listOf(
            "http://192.168.50.10:8899",
            "http://10.0.0.5:8899",
            "http://127.0.0.1:8899",
            "http://localhost:8899",
            "http://my-pc.local:8899",
            "http://example.com"
        )
        for (channel in listOf("direct_mtls", "relay")) {
            assertTrue("$channel must allow https://", PocketHttp.isEndpointTransportPermitted(channel, "https://gateway.example.com:8899"))
            for (url in blockedForSecureChannels) {
                assertFalse("$channel MUST reject cleartext $url", PocketHttp.isEndpointTransportPermitted(channel, url))
                try {
                    PocketHttp.validateEndpointTransportSecurity(channel, url)
                    fail("Expected $channel to reject $url")
                } catch (expected: IOException) {
                    assertTrue(expected is PocketHttp.CleartextNotPermittedException)
                }
            }
        }

        // ConnectionProbe maps CleartextNotPermittedException to explicit troubleshooting detail
        val attempt = ConnectionProbe.failed(
            PocketHttp.Endpoint("lan", "http://example.com"),
            "TCP 建连",
            PocketHttp.CleartextNotPermittedException("http://example.com"),
            0,
            12L
        )
        assertTrue(attempt.detail.contains("HTTPS", ignoreCase = true) || attempt.detail.contains("HTTP", ignoreCase = true))
        val probe = ConnectionProbe(false, "lan", listOf(attempt), 12L, "")
        assertFalse(probe.isConnected())
        assertTrue(probe.summary().contains("HTTPS", ignoreCase = true))
    }

    @Test
    fun networkSecurityConfigAllowsCleartextWithSystemCertificatesForPrivateLanSupport() {
        val xmlFile = File("src/main/res/xml/network_security_config.xml").let {
            if (it.isFile) it else File("app/src/main/res/xml/network_security_config.xml")
        }
        val xml = xmlFile.readText(Charsets.UTF_8)
        assertTrue(
            "network_security_config.xml must enable base-config cleartextTrafficPermitted for RFC1918 LAN IPs",
            xml.contains("""<base-config cleartextTrafficPermitted="true">""")
        )
        assertTrue(
            "network_security_config.xml must trust system certificates",
            xml.contains("""<certificates src="system" />""")
        )
    }

    @Test
    fun pocketRelayAllowlistsOnlyAiStudioTurnActionAlignedWithGatewayContracts() {
        assertTrue(PocketRelay.isAllowedPostTarget("/api/agents/sessions/aistudio:abc/turn-action"))
        assertTrue(PocketRelay.isAllowedPostTarget("/api/agents/sessions/aistudio%3Aabc_1.2-3/turn-action"))
        assertTrue(PocketRelay.isAllowedPostTarget("/api/agents/sessions/aistudio%3aXYZ/turn-action"))

        // Non-aistudio platforms and malformed paths MUST be rejected (strictly aligned with gateway/contracts/mobile-routes.mjs)
        assertFalse(PocketRelay.isAllowedPostTarget("/api/agents/sessions/codex%3A123/turn-action"))
        assertFalse(PocketRelay.isAllowedPostTarget("/api/agents/sessions/codex:123/turn-action"))
        assertFalse(PocketRelay.isAllowedPostTarget("/api/agents/sessions/antigravity:sess_1.2-3/turn-action"))
        assertFalse(PocketRelay.isAllowedPostTarget("/api/agents/sessions/unknown:abc/turn-action"))
        assertFalse(PocketRelay.isAllowedPostTarget("/api/agents/sessions/aistudio:abc/turn-action?foo=bar"))
        assertFalse(PocketRelay.isAllowedPostTarget("/api/agents/sessions/aistudio:abc/other-action"))
    }

    @Test
    fun pocketStoreCentralizesBusyTimeoutAndTransactionalPutAllAndColdStartProtectsUserAndPairingState() {
        // 1. PocketStore configures PRAGMA busy_timeout in onConfigure + onOpen and exposes transactional putAll
        val storeSrc = stripComments(File(resolveJavaRoot(), "PocketStore.java").readText(Charsets.UTF_8))
        assertTrue("PocketStore must configure busy_timeout in onConfigure", storeSrc.contains("public void onConfigure(SQLiteDatabase db)"))
        assertTrue("PocketStore must configure busy_timeout in onOpen", storeSrc.contains("public void onOpen(SQLiteDatabase db)"))
        assertTrue("PocketStore must read back PRAGMA busy_timeout", storeSrc.contains("PRAGMA busy_timeout = ") && storeSrc.contains("configuredBusyTimeoutMs = c.getInt(0)"))
        assertTrue("PocketStore must expose transactional putAll(Map<String, String>)", storeSrc.contains("synchronized void putAll(Map<String, String> entries)") && storeSrc.contains("db.beginTransaction()"))

        // No scattered PRAGMA rawQuery calls in ViewModel or AppUpdateCheckJob
        val vmSrc = stripComments(File(resolveKotlinRoot(), "ui/AgentPocketViewModel.kt").readText(Charsets.UTF_8))
        val jobSrc = stripComments(File(resolveKotlinRoot(), "AppUpdateCheckJob.kt").readText(Charsets.UTF_8))
        assertFalse("AgentPocketViewModel must not issue ad-hoc PRAGMA busy_timeout", vmSrc.contains("PRAGMA busy_timeout"))
        assertFalse("AppUpdateCheckJob must not issue ad-hoc PRAGMA busy_timeout", jobSrc.contains("PRAGMA busy_timeout"))
        assertTrue("AgentPocketViewModel must use initReady barrier", vmSrc.contains("CompletableDeferred<Unit>()") && vmSrc.contains("initReady.await()"))
        assertTrue("AgentPocketViewModel must serialize preference writes", vmSrc.contains("Dispatchers.IO.limitedParallelism(1)"))

        // WorkbenchDirectoryController persists connection keys atomically via putAll on Dispatchers.IO
        val dirSrc = stripComments(File(resolveKotlinRoot(), "feature/workbench/WorkbenchDirectoryController.kt").readText(Charsets.UTF_8))
        assertTrue("WorkbenchDirectoryController must use store.putAll in saveConnectionSuspend", dirSrc.contains("store.putAll(batch)") && dirSrc.contains("suspend fun saveConnectionSuspend"))

        // 2. Pure behavioral verification of mergeColdStartHydration:
        //    - User toggled nightMode & activeSkinId BEFORE SQLite init completed -> init MUST NOT revert them!
        //    - Cold-start Deep Link pairing arrived (allowCachedDirectory = false) -> stale cachedDir MUST NOT overwrite sessions!
        val staleSession = PocketModels.SessionItem().apply { id = "codex:old"; agent = "codex"; status = "idle" }
        val freshSession = PocketModels.SessionItem().apply { id = "codex:paired"; agent = "codex"; status = "idle" }
        val currentUi = AgentPocketUiState(
            nightMode = true,
            themePalette = "sky",
            activeSkinId = "paper_journal",
            paperJournal = true,
            sessions = listOf(freshSession),
            statusLine = "Connected to newly paired gateway"
        )
        val hydratedFromOldDb = ColdStartHydrationData(
            nightMode = false,
            themePalette = "mint",
            activeSkinId = "liquid_glass",
            streamPacePreset = StreamingRenderPacer.PacePreset.BALANCED,
            edgeHandleLeft = false,
            useBubbleCanvas = true,
            useMapMode = false,
            fixtureScenario = WorkbenchModels.FixtureScenario.LIVE,
            demoTools = false,
            draftSessionIds = emptySet(),
            sharedChanges = emptyList(),
            platformSchedules = emptyList(),
            savedHeroId = "hero-old",
            sessions = listOf(staleSession),
            projects = emptyList(),
            serverTimelineSupported = true,
            statusLine = "Stale cache",
            initUpdate = AppUpdateController.InitialUpdateState(
                releaseChannel = ReleaseChannel.REL,
                devChannelNotice = "",
                appUpdate = AppUpdater.AppUpdateUiState(currentVersionName = "1.0.218", currentVersionCode = 218L),
                uiConfig = UiRemoteConfig()
            ),
            usageHeatmap = null,
            usageRecap = null,
            projectHub = BacklogModels.ProjectHubState(),
            architecture = ArchitectureModels.UiState(),
            xmlTagRules = RichTagParser.DEFAULT_RULES,
            richMediaCacheQuotaMb = 192,
            richMediaCacheUsedBytes = 0L,
            sessionCacheRetentionDays = 14
        )
        val merged = mergeColdStartHydration(
            current = currentUi,
            hydrated = hydratedFromOldDb,
            userModifiedPrefs = setOf("theme_night", "theme_palette", "active_skin_id"),
            allowCachedDirectory = false
        )
        assertTrue("User-toggled nightMode must be preserved", merged.nightMode)
        assertEquals("User-toggled themePalette must be preserved", "sky", merged.themePalette)
        assertEquals("User-toggled activeSkinId must be preserved", "paper_journal", merged.activeSkinId)
        assertTrue(merged.paperJournal)
        assertEquals("Stale cachedDir must NOT overwrite paired gateway sessions", listOf(freshSession), merged.sessions)
        assertEquals("Connected to newly paired gateway", merged.statusLine)
        assertEquals(218L, merged.appUpdate.currentVersionCode)
    }

    @Test
    fun appUpdateControllerBindsVerificationAtomicallyResetsOnFailureAndOffloadsSseManifest() {
        val relV1 = AppUpdater.ReleaseManifest(
            channel = "stable",
            packageName = "com.lumi.agentpocket",
            versionName = "1.0.218",
            versionCode = 218L,
            bytes = 41_000_000L,
            sha256 = "a".repeat(64),
            signerSha256 = "b".repeat(64),
            publishedAt = "2026-12-02T00:00:00Z",
            downloadPath = "/api/app/updates/218/apk"
        )
        val relV2SameChannel = relV1.copy(
            versionName = "1.0.219",
            versionCode = 219L,
            sha256 = "c".repeat(64),
            downloadPath = "/api/app/updates/219/apk"
        )
        val binding = AppUpdateController.ApkVerificationBinding(
            channel = ReleaseChannel.REL,
            channelGeneration = 1L,
            versionCode = 218L,
            expectedSha256 = relV1.sha256,
            apkPath = "/cache/app-updates/rel-218.apk",
            fileLength = 41_000_000L,
            fileLastModified = 1_700_000_000_000L
        )
        val stateV1 = AppUpdater.AppUpdateUiState(
            currentVersionName = "1.0.217",
            currentVersionCode = 217L,
            availableRelease = relV1,
            downloadedApkPath = binding.apkPath,
            downloadedBytes = 41_000_000L,
            totalBytes = 41_000_000L,
            statusMessage = "v1.0.218 is verified and ready to install"
        )

        // 1. Exact binding match on failure atomically resets path, bytes, errorMessage, AND statusMessage!
        val (failedState, matchedFailure) = AppUpdateController.applyVerificationFailureIfMatched(
            binding = binding,
            currentState = stateV1,
            currentChannel = ReleaseChannel.REL,
            currentChannelGen = 1L,
            currentFileLength = 41_000_000L,
            currentFileLastModified = 1_700_000_000_000L,
            errorMessage = "Signature mismatch"
        )
        assertTrue(matchedFailure)
        assertEquals("", failedState.downloadedApkPath)
        assertEquals(0L, failedState.downloadedBytes)
        assertEquals("Signature mismatch", failedState.errorMessage)
        assertEquals("Signature mismatch", failedState.statusMessage)

        // 2. Same-channel swap (v219 manifest arrived while v218 was verifying) MUST discard stale result!
        val stateV2 = stateV1.copy(
            availableRelease = relV2SameChannel,
            downloadedApkPath = "/cache/app-updates/rel-219.apk",
            statusMessage = "v1.0.219 is verified and ready to install"
        )
        assertFalse(
            "Same-channel newer versionCode must invalidate stale verification binding",
            AppUpdateController.matchesVerificationBinding(
                binding = binding,
                currentState = stateV2,
                currentChannel = ReleaseChannel.REL,
                currentChannelGen = 1L,
                currentFileLength = 41_000_000L,
                currentFileLastModified = 1_700_000_000_000L
            )
        )
        val (preservedV2, matchedStale) = AppUpdateController.applyVerificationFailureIfMatched(
            binding = binding,
            currentState = stateV2,
            currentChannel = ReleaseChannel.REL,
            currentChannelGen = 1L,
            currentFileLength = 41_000_000L,
            currentFileLastModified = 1_700_000_000_000L,
            errorMessage = "Old v218 failure"
        )
        assertFalse(matchedStale)
        assertEquals("Stale failure MUST NOT touch newer v219 state", stateV2, preservedV2)

        // 3. Modified file metadata (length/lastModified) also invalidates stale binding
        assertFalse(
            AppUpdateController.matchesVerificationBinding(
                binding = binding,
                currentState = stateV1,
                currentChannel = ReleaseChannel.REL,
                currentChannelGen = 1L,
                currentFileLength = 41_000_000L,
                currentFileLastModified = 1_700_000_099_999L
            )
        )

        // 4. Source contracts: no magic 25L default, verifying status set, IO offload for both install & SSE manifest
        val src = stripComments(File(resolveKotlinRoot(), "core/update/AppUpdateController.kt").readText(Charsets.UTF_8))
        assertFalse("AppUpdateController must not hardcode magic versionCode 25L", src.contains("25L"))
        assertTrue("AppUpdateController must set verifying status before IO verify", src.contains("R.string.app_update_ctrl_verifying_apk"))
        assertTrue("AppUpdateController must offload SSE manifest handling to Dispatchers.IO", src.contains("if (fromSse)") && src.contains("applyIncomingReleaseJsonOnIo("))
    }

    @Test
    fun formatTokensCompactUsesUnifiedUppercaseKmbUnits() {
        assertEquals("2.43B", WorkbenchModels.formatTokensCompact(2_434_360_000L))
        assertEquals("1.00B", WorkbenchModels.formatTokensCompact(1_000_000_000L))
        assertEquals("12.4M", WorkbenchModels.formatTokensCompact(12_400_000L))
        assertEquals("1.0M", WorkbenchModels.formatTokensCompact(1_000_000L))
        assertEquals("399.1K", WorkbenchModels.formatTokensCompact(399_100L))
        assertEquals("1.0K", WorkbenchModels.formatTokensCompact(1_000L))
        assertEquals("999", WorkbenchModels.formatTokensCompact(999L))
        assertEquals("0", WorkbenchModels.formatTokensCompact(0L))
        assertEquals("", WorkbenchModels.formatTokensCompact(null))
    }

    @Test
    fun aboutLicenseSheetRespectsPaperRedlinesAndDualLicenseScopeWording() {
        val src = stripComments(File(resolveKotlinRoot(), "feature/workbench/AboutLicenseSheet.kt").readText(Charsets.UTF_8))
        val glassCall = Regex("""\b(liquidGlass\w*|drawBackdrop|GlassProbe)\b""")
        assertFalse("AboutLicenseSheet must have 0 GlassProbe / liquidGlass / drawBackdrop references", glassCall.containsMatchIn(src))
        assertFalse("AboutLicenseSheet must have 0 surfaceVariant references", src.contains("surfaceVariant"))
        assertFalse("AboutLicenseSheet must have 0 LocalPaperJournal.current references", src.contains("LocalPaperJournal.current"))
        val cjkLiteral = Regex("\"[^\"\\n]*[\\u4e00-\\u9fff][^\"\\n]*\"")
        assertFalse("AboutLicenseSheet must have 0 hardcoded Chinese string literals", cjkLiteral.containsMatchIn(src))
        assertTrue("AboutLicenseSheet must use rememberAdaptiveSheetTokens", src.contains("rememberAdaptiveSheetTokens("))

        val credits = aboutOpenSourceCredits()
        val names = credits.map { it.name }
        assertTrue(names.any { it.contains("Jetpack Compose") })
        assertTrue(names.any { it.contains("Material 3") })
        assertTrue(names.any { it.contains("Kotlin") })
        assertTrue(names.any { it.contains("Kyant Backdrop") })
        assertTrue(names.any { it.contains("Coil") })
        assertTrue(names.any { it.contains("Markdown-M3") })
        assertTrue(names.any { it.contains("Apache Commons Compress") })

        // Verify rigorous dual-license scope wording in both EN and ZH strings_settings.xml
        val enXml = File("src/main/res/values/strings_settings.xml").readText(Charsets.UTF_8)
        val zhXml = File("src/main/res/values-zh/strings_settings.xml").readText(Charsets.UTF_8)
        assertTrue(enXml.contains("original code owned by the copyright holder"))
        assertTrue(enXml.contains("Apache-2.0 / MIT / BSD"))
        assertTrue(zhXml.contains("商业双许可仅覆盖版权持有人自有原创代码"))
        assertTrue(zhXml.contains("Apache-2.0 / MIT / BSD"))
    }

    @Test
    fun pocketDiagnosticsSheetHasZeroHardcodedChineseAndNoLegacyBrandString() {
        val src = stripComments(File(resolveKotlinRoot(), "feature/workbench/PocketDiagnosticsSheet.kt").readText(Charsets.UTF_8))
        val cjkLiteral = Regex("\"[^\"\\n]*[\\u4e00-\\u9fff][^\"\\n]*\"")
        assertFalse(
            "PocketDiagnosticsSheet.kt must have 0 hardcoded Chinese string literals",
            cjkLiteral.containsMatchIn(src)
        )
        assertFalse(
            "PocketDiagnosticsSheet.kt must use R.string.app_name instead of hardcoded AgentPocket",
            src.contains("\"AgentPocket\"")
        )
    }

    @Test
    fun modelFormattersProvideCleanEnglishLabelsWhenEnglishLocaleIsSelected() {
        val ink = Color(0xFF0A1F1A)
        val activeSpec = SubagentRatioDisplay.resolveTextSpec(
            counts = SubagentCounts(active = 2, total = 128),
            night = false,
            paper = false,
            ink = ink,
            inMenu = true,
            english = true
        )
        assertEquals("Subagents · 2 active / 128 total", SubagentRatioDisplay.buildLabel(activeSpec).text)
        assertEquals("Subagents", SubagentRatioDisplay.resolveMenuTitle(activeSpec, english = true))
        assertEquals("Subagents: 2 running of 128 total. Open dashboard", activeSpec.contentDescription)

        assertEquals("Verifying", RunProgressModels.phaseLabel("verification", english = true))
        assertEquals("Active", RunProgressModels.goalStatusLabel("active", english = true))
        assertEquals("Running tool", RunProgressModels.waitReasonLabel("tool", english = true))
        assertEquals("Done", RunProgressModels.activityStateLabel("returned", english = true))
        assertEquals(
            "2 files changed · 1 commits · 1 docs",
            RunProgressModels.RunChanges(
                files = listOf(
                    RunProgressModels.ChangedFileItem("a.kt", "a.kt"),
                    RunProgressModels.ChangedFileItem("b.kt", "b.kt")
                ),
                commits = listOf(RunProgressModels.ChangedCommitItem("abc", "msg")),
                docs = listOf(RunProgressModels.ChangedDocItem("d.md", "doc"))
            ).summaryChipLabel(english = true)
        )

        val env = SessionTelemetryModels.TelemetryEnvironment(
            workspace = "pocket-cove",
            branch = "main",
            mode = "plan",
            permission = "workspace",
            personaRevision = 3
        )
        assertEquals(
            listOf("pocket-cove", "main", "Plan Mode", "Workspace Write", "Persona v3"),
            env.toCompactChips(english = true)
        )
        assertEquals("Multi-call / tool turn", SessionTelemetryModels.speedReasonLabel("multi_call_or_tool_turn", english = true))
        assertEquals("High", SessionTelemetryModels.thinkingEffortLabel("high", english = true))
        assertEquals("Routed · Gemini 4 Neon", SessionTelemetryModels.formatReroutedModelBadge("gemini-4-neon", english = true))
        assertEquals("Compact", SessionTelemetryModels.stepPurposeBadgeLabel("compaction", english = true))
        assertEquals("Failed", SessionTelemetryModels.stepStatusBadgeLabel("error", english = true))
    }
}
