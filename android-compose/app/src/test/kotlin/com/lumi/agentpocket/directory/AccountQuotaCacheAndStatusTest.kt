package com.lumi.agentpocket

import com.lumi.agentpocket.WorkbenchModels.AccountQuotaOverview
import com.lumi.agentpocket.WorkbenchModels.ObservationStatus
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountQuotaCacheAndStatusTest {

    private fun codexAccount(
        observedAt: String,
        status: String = "available",
        usedPercent: Double? = 39.0,
        accountEpoch: String? = "acct-alpha",
        loginState: String? = "signed_in",
        planType: String? = "Pro",
        resetsAtSec: Long? = 1797200000L,
    ): AccountQuotaOverview {
        val pools = if (usedPercent != null) {
            listOf(
                mapOf(
                    "id" to "codex",
                    "name" to "Codex",
                    "windows" to listOf(
                        mapOf(
                            "durationSeconds" to 604800L,
                            "usedPercent" to usedPercent,
                            "resetsAt" to resetsAtSec,
                        ),
                    ),
                ),
            )
        } else {
            emptyList()
        }
        return WorkbenchModels.parseAccountQuotaMap(
            buildMap {
                put("accountRef", "codex:local")
                put("platform", "codex")
                put("status", status)
                put("source", "codex-app-server")
                put("observedAt", observedAt)
                if (accountEpoch != null) put("accountEpoch", accountEpoch)
                if (loginState != null) put("loginState", loginState)
                if (planType != null) put("plan", mapOf("type" to planType))
                put("quotaPools", pools)
            },
        )
    }

    @Test
    fun coldStartRestorePreservesVerifiedQuotaAsStaleWithOriginalObservedAt() {
        val t0Iso = "2026-12-10T01:51:00Z"
        val t0Ms = Instant.parse(t0Iso).toEpochMilli()
        val liveCodex = codexAccount(observedAt = t0Iso, usedPercent = 39.0, accountEpoch = "acct-alpha")

        val persisted = AccountQuotaCache.applyUpdatesToPersistedEnvelope(
            existingRawJson = "",
            gatewayId = "gw-alpha-1111",
            connectionScope = "gw:gw-alpha-1111",
            updates = mapOf("codex:local" to liveCodex),
            nowMs = t0Ms + 5_000L,
        )
        assertTrue(persisted.isNotBlank())

        val decoded = AccountQuotaCache.decodeEnvelopeForScope(
            rawJson = persisted,
            expectedGatewayId = "gw-alpha-1111",
            expectedConnectionScope = "gw:gw-alpha-1111",
            nowMs = t0Ms + 2 * 3_600_000L,
        )
        assertFalse(decoded.needsPrune)
        val restored = decoded.accounts["codex:local"]
        assertNotNull(restored)
        assertEquals(ObservationStatus.STALE, restored!!.status)
        assertEquals(t0Iso, restored.observedAt)
        assertEquals("acct-alpha", restored.accountEpoch)
        assertEquals("Pro", restored.plan?.type)
        assertEquals(61.0, WorkbenchModels.selectLowestApplicableWindow(restored, null)!!.remainingPercent, 0.001)
    }

    @Test
    fun gatewaySwitchIsolatesPersistedQuota() {
        val t0Iso = "2026-12-10T01:51:00Z"
        val t0Ms = Instant.parse(t0Iso).toEpochMilli()
        val liveCodex = codexAccount(observedAt = t0Iso, usedPercent = 25.0)

        val persisted = AccountQuotaCache.applyUpdatesToPersistedEnvelope(
            existingRawJson = "",
            gatewayId = "gw-alpha-1111",
            connectionScope = "gw:gw-alpha-1111",
            updates = mapOf("codex:local" to liveCodex),
            nowMs = t0Ms + 1_000L,
        )

        val differentGateway = AccountQuotaCache.decodeEnvelopeForScope(
            rawJson = persisted,
            expectedGatewayId = "gw-beta-2222",
            expectedConnectionScope = "gw:gw-beta-2222",
            nowMs = t0Ms + 60_000L,
        )
        assertTrue(differentGateway.accounts.isEmpty())

        val unverifiedNewEndpoint = AccountQuotaCache.decodeEnvelopeForScope(
            rawJson = persisted,
            expectedGatewayId = "",
            expectedConnectionScope = "lan:http://192.168.1.99:8899",
            nowMs = t0Ms + 60_000L,
        )
        assertTrue(unverifiedNewEndpoint.accounts.isEmpty())

        val sameGatewayViaRelay = AccountQuotaCache.decodeEnvelopeForScope(
            rawJson = persisted,
            expectedGatewayId = "GW-ALPHA-1111",
            expectedConnectionScope = "relay:https://relay.example",
            nowMs = t0Ms + 60_000L,
        )
        assertEquals(1, sameGatewayViaRelay.accounts.size)
        assertEquals(t0Iso, sameGatewayViaRelay.accounts["codex:local"]?.observedAt)
    }

    @Test
    fun accountEpochSwitchInvalidatesOldAccountQuotaInCacheAndMerge() {
        val t0Iso = "2026-12-10T01:00:00Z"
        val t1Iso = "2026-12-10T01:10:00Z"
        val t2Iso = "2026-12-10T01:12:00Z"
        val t0Ms = Instant.parse(t0Iso).toEpochMilli()
        val t1Ms = Instant.parse(t1Iso).toEpochMilli()
        val t2Ms = Instant.parse(t2Iso).toEpochMilli()

        val accountA = codexAccount(observedAt = t0Iso, usedPercent = 39.0, accountEpoch = "acct-A")
        val persistedA = AccountQuotaCache.applyUpdatesToPersistedEnvelope(
            existingRawJson = "",
            gatewayId = "gw-1",
            connectionScope = "gw:gw-1",
            updates = mapOf("codex:local" to accountA),
            nowMs = t0Ms + 1_000L,
        )

        val accountBNoReading = codexAccount(
            observedAt = t1Iso,
            status = "unavailable",
            usedPercent = null,
            accountEpoch = "acct-B",
        )
        val mergedRuntime = AccountQuotaCache.mergeDirectoryAccounts(
            current = mapOf("codex:local" to accountA),
            incoming = mapOf("codex:local" to accountBNoReading),
            nowMs = t1Ms,
        )
        assertEquals("acct-B", mergedRuntime["codex:local"]?.accountEpoch)
        assertEquals(ObservationStatus.UNAVAILABLE, mergedRuntime["codex:local"]?.status)
        assertTrue(mergedRuntime["codex:local"]!!.quotaPools.isEmpty())

        val persistedAfterSwitch = AccountQuotaCache.applyUpdatesToPersistedEnvelope(
            existingRawJson = persistedA,
            gatewayId = "gw-1",
            connectionScope = "gw:gw-1",
            updates = mapOf("codex:local" to accountBNoReading),
            nowMs = t1Ms,
        )
        assertEquals("", persistedAfterSwitch)

        val accountBFresh = codexAccount(observedAt = t2Iso, usedPercent = 8.0, accountEpoch = "acct-B")
        val persistedB = AccountQuotaCache.applyUpdatesToPersistedEnvelope(
            existingRawJson = persistedA,
            gatewayId = "gw-1",
            connectionScope = "gw:gw-1",
            updates = mapOf("codex:local" to accountBFresh),
            nowMs = t2Ms,
        )
        val decodedB = AccountQuotaCache.decodeEnvelopeForScope(
            rawJson = persistedB,
            expectedGatewayId = "gw-1",
            expectedConnectionScope = "gw:gw-1",
            nowMs = t2Ms + 30_000L,
        )
        assertEquals("acct-B", decodedB.accounts["codex:local"]?.accountEpoch)
        assertEquals(92.0, WorkbenchModels.selectLowestApplicableWindow(decodedB.accounts["codex:local"]!!, null)!!.remainingPercent, 0.001)
    }

    @Test
    fun signOutAndUnsupportedPurgePersistedQuotaAndStayHonestOffline() {
        val t0Iso = "2026-12-10T01:00:00Z"
        val t1Iso = "2026-12-10T01:05:00Z"
        val t0Ms = Instant.parse(t0Iso).toEpochMilli()
        val t1Ms = Instant.parse(t1Iso).toEpochMilli()

        val accountA = codexAccount(observedAt = t0Iso, usedPercent = 40.0)
        val persisted = AccountQuotaCache.applyUpdatesToPersistedEnvelope(
            existingRawJson = "",
            gatewayId = "gw-1",
            connectionScope = "gw:gw-1",
            updates = mapOf("codex:local" to accountA),
            nowMs = t0Ms + 1_000L,
        )
        assertTrue(persisted.isNotBlank())

        val signedOut = codexAccount(
            observedAt = t1Iso,
            status = "unavailable",
            usedPercent = null,
            loginState = "signed_out",
        )
        val afterSignOut = AccountQuotaCache.applyUpdatesToPersistedEnvelope(
            existingRawJson = persisted,
            gatewayId = "gw-1",
            connectionScope = "gw:gw-1",
            updates = mapOf("codex:local" to signedOut),
            nowMs = t1Ms,
        )
        assertEquals("", afterSignOut)

        val offlineAfterSignOut = AccountQuotaCache.degradeDirectoryAccountsOffline(
            current = mapOf("codex:local" to signedOut),
            nowMs = t1Ms + 60_000L,
        )
        assertTrue(offlineAfterSignOut["codex:local"]?.isSignedOut == true)
        assertEquals(ObservationStatus.UNAVAILABLE, offlineAfterSignOut["codex:local"]?.status)

        val unsupported = codexAccount(
            observedAt = t1Iso,
            status = "unsupported",
            usedPercent = null,
        )
        val afterUnsupported = AccountQuotaCache.applyUpdatesToPersistedEnvelope(
            existingRawJson = persisted,
            gatewayId = "gw-1",
            connectionScope = "gw:gw-1",
            updates = mapOf("codex:local" to unsupported),
            nowMs = t1Ms,
        )
        assertEquals("", afterUnsupported)
    }

    @Test
    fun expiredReadingsAreDroppedWhileMinorClockSkewIsTolerated() {
        val t0Iso = "2026-12-10T01:00:00Z"
        val t0Ms = Instant.parse(t0Iso).toEpochMilli()
        val accountA = codexAccount(observedAt = t0Iso, usedPercent = 45.0)

        val persisted = AccountQuotaCache.applyUpdatesToPersistedEnvelope(
            existingRawJson = "",
            gatewayId = "gw-1",
            connectionScope = "gw:gw-1",
            updates = mapOf("codex:local" to accountA),
            nowMs = t0Ms + 1_000L,
        )

        val slightSkewRestore = AccountQuotaCache.decodeEnvelopeForScope(
            rawJson = persisted,
            expectedGatewayId = "gw-1",
            expectedConnectionScope = "gw:gw-1",
            nowMs = t0Ms - 5_000L,
        )
        assertEquals(ObservationStatus.STALE, slightSkewRestore.accounts["codex:local"]?.status)

        val expiredRestore = AccountQuotaCache.decodeEnvelopeForScope(
            rawJson = persisted,
            expectedGatewayId = "gw-1",
            expectedConnectionScope = "gw:gw-1",
            nowMs = t0Ms + AccountQuotaCache.QUOTA_TTL_MS,
        )
        assertTrue(expiredRestore.accounts.isEmpty())
        assertTrue(expiredRestore.needsPrune)

        val expiredOffline = AccountQuotaCache.degradeDirectoryAccountsOffline(
            current = mapOf("codex:local" to accountA),
            nowMs = t0Ms + AccountQuotaCache.QUOTA_TTL_MS,
        )
        assertNull(expiredOffline["codex:local"])

        val expiredUpstreamStale = codexAccount(observedAt = t0Iso, status = "stale", usedPercent = 45.0)
        val mergedExpiredUpstream = WorkbenchModels.mergeCodexQuota(
            previous = null,
            incoming = expiredUpstreamStale,
            nowMs = t0Ms + AccountQuotaCache.QUOTA_TTL_MS + 60_000L,
        )
        assertEquals(ObservationStatus.UNAVAILABLE, mergedExpiredUpstream?.status)
        assertTrue(mergedExpiredUpstream!!.quotaPools.isEmpty())
    }

    @Test
    fun gatewaySlowRefreshStaleResponsePersistsAndFixturesAreIgnored() {
        val t0Iso = "2026-12-10T01:30:00Z"
        val t1Iso = "2026-12-10T01:35:00Z"
        val t0Ms = Instant.parse(t0Iso).toEpochMilli()
        val t1Ms = Instant.parse(t1Iso).toEpochMilli()

        val gatewayStale = codexAccount(observedAt = t0Iso, status = "stale", usedPercent = 32.0)
        val fixtureAccount = gatewayStale.copy(isFixture = true)
        val demoAccount = gatewayStale.copy(accountRef = "demo:codex")

        val persisted = AccountQuotaCache.applyUpdatesToPersistedEnvelope(
            existingRawJson = "",
            gatewayId = "gw-1",
            connectionScope = "gw:gw-1",
            updates = mapOf(
                "codex:local" to gatewayStale,
                "fixture:codex" to fixtureAccount,
                "demo:codex" to demoAccount,
            ),
            nowMs = t0Ms + 60_000L,
        )
        val restored = AccountQuotaCache.decodeEnvelopeForScope(
            rawJson = persisted,
            expectedGatewayId = "gw-1",
            expectedConnectionScope = "gw:gw-1",
            nowMs = t0Ms + 120_000L,
        )
        assertEquals(setOf("codex:local"), restored.accounts.keys)
        assertEquals(t0Iso, restored.accounts["codex:local"]?.observedAt)

        val liveFresh = codexAccount(observedAt = t1Iso, status = "available", usedPercent = 35.0)
        val mergedFresh = AccountQuotaCache.mergeDirectoryAccounts(
            current = restored.accounts,
            incoming = mapOf("codex:local" to liveFresh),
            nowMs = t1Ms,
        )
        assertEquals(ObservationStatus.AVAILABLE, mergedFresh["codex:local"]?.status)
        assertEquals(t1Iso, mergedFresh["codex:local"]?.observedAt)
    }

    @Test
    fun coldStartHydrationRestoresCachedAccountsWithoutClobberingLiveData() {
        val cachedCodex = codexAccount(observedAt = "2026-12-10T01:00:00Z", status = "stale", usedPercent = 40.0)
        val liveCodex = codexAccount(observedAt = "2026-12-10T02:00:00Z", status = "available", usedPercent = 20.0)
        val hydrated = ColdStartHydrationData(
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
            savedHeroId = "",
            sessions = emptyList(),
            projects = emptyList(),
            serverTimelineSupported = false,
            statusLine = "本地缓存",
            initUpdate = AppUpdateController.InitialUpdateState(AppUpdater.AppUpdateUiState()),
            usageHeatmap = null,
            usageRecap = null,
            projectHub = BacklogModels.ProjectHubState(),
            architecture = ArchitectureModels.UiState(),
            xmlTagRules = emptyList(),
            richMediaCacheQuotaMb = 192,
            richMediaCacheUsedBytes = 0L,
            sessionCacheRetentionDays = 7,
            directoryAccounts = mapOf("codex:local" to cachedCodex),
        )

        val restored = mergeColdStartHydration(
            current = AgentPocketUiState(),
            hydrated = hydrated,
            userModifiedPrefs = emptySet(),
            allowCachedDirectory = true,
        )
        assertEquals(cachedCodex, restored.directoryAccounts["codex:local"])

        val suppressedOnPairing = mergeColdStartHydration(
            current = AgentPocketUiState(),
            hydrated = hydrated,
            userModifiedPrefs = emptySet(),
            allowCachedDirectory = false,
        )
        assertTrue(suppressedOnPairing.directoryAccounts.isEmpty())

        val keepLive = mergeColdStartHydration(
            current = AgentPocketUiState(directoryAccounts = mapOf("codex:local" to liveCodex)),
            hydrated = hydrated,
            userModifiedPrefs = emptySet(),
            allowCachedDirectory = true,
        )
        assertEquals(liveCodex, keepLive.directoryAccounts["codex:local"])
    }

    @Test
    fun homeQuotaEmptyStatusAndObservedTimestampDistinguishEveryState() {
        val codexSession = SessionProjection(
            id = "codex:1",
            agent = "codex",
            displayTitle = "Codex Task",
            preview = "",
            status = "idle",
            updatedAt = "2026-12-10T09:00:00Z",
            accountRef = "codex:local",
            runHeadline = "",
            turnStartedAt = "",
            sessionKind = "",
            modelId = "",
            timestampMs = 1L,
            writable = true,
            capabilities = setOf("accountQuota"),
            subagentCount = 0,
            activeSubagentCount = 0,
            projectId = "",
            projectName = "",
        )
        val nonQuotaDescriptor = PlatformDescriptor(
            id = "custom",
            label = "Custom",
            iconKey = "agent",
            accentColor = null,
            quotaModel = "none",
            accountRef = null,
            ready = true,
            capabilities = emptySet(),
        )

        assertEquals(
            HomeQuotaEmptyStatus.OFFLINE_NO_CACHE,
            AccountQuotaCache.resolveHomeQuotaEmptyStatus(
                primary = null,
                hasQuotaReading = false,
                descriptor = null,
                sessions = listOf(codexSession),
                online = false,
                loading = false,
            ),
        )
        assertEquals(
            HomeQuotaEmptyStatus.SYNCING,
            AccountQuotaCache.resolveHomeQuotaEmptyStatus(
                primary = null,
                hasQuotaReading = false,
                descriptor = null,
                sessions = listOf(codexSession),
                online = true,
                loading = true,
            ),
        )
        assertEquals(
            HomeQuotaEmptyStatus.NO_READING_YET,
            AccountQuotaCache.resolveHomeQuotaEmptyStatus(
                primary = codexAccount(observedAt = "2026-12-10T01:00:00Z", status = "unavailable", usedPercent = null),
                hasQuotaReading = false,
                descriptor = null,
                sessions = listOf(codexSession),
                online = true,
                loading = false,
            ),
        )
        assertEquals(
            HomeQuotaEmptyStatus.SIGNED_OUT,
            AccountQuotaCache.resolveHomeQuotaEmptyStatus(
                primary = codexAccount(
                    observedAt = "2026-12-10T01:00:00Z",
                    status = "unavailable",
                    usedPercent = null,
                    loginState = "signed_out",
                ),
                hasQuotaReading = false,
                descriptor = null,
                sessions = listOf(codexSession),
                online = false,
                loading = false,
            ),
        )
        assertEquals(
            HomeQuotaEmptyStatus.UNSUPPORTED,
            AccountQuotaCache.resolveHomeQuotaEmptyStatus(
                primary = codexAccount(observedAt = "2026-12-10T01:00:00Z", status = "unsupported", usedPercent = null),
                hasQuotaReading = false,
                descriptor = null,
                sessions = listOf(codexSession),
                online = true,
                loading = false,
            ),
        )
        assertEquals(
            HomeQuotaEmptyStatus.NONE,
            AccountQuotaCache.resolveHomeQuotaEmptyStatus(
                primary = null,
                hasQuotaReading = false,
                descriptor = nonQuotaDescriptor,
                sessions = emptyList(),
                online = false,
                loading = false,
            ),
        )

        val staleWithReading = codexAccount(observedAt = "2026-12-10T01:51:00Z", status = "stale", usedPercent = 39.0)
        assertEquals(
            "2026-12-10T01:51:00Z",
            AccountQuotaCache.resolveQuotaObservedAt(staleWithReading, hasQuotaReading = true),
        )
        assertEquals(
            "",
            AccountQuotaCache.resolveQuotaObservedAt(staleWithReading, hasQuotaReading = false),
        )
    }
}
