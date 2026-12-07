package com.lumi.agentpocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

class WorkbenchContractTest {

    @Test
    fun waitingDraftKeepsTheOriginalOperationUntilTheReceiptIsCertain() {
        val draft = WorkbenchModels.SessionDraft("antigravity:fixture", "attached message", revision = 3,
            pendingSubmitRevision = 3, pendingOperationId = "original")
        for (state in listOf("sending", "uncertain")) {
            assertEquals(draft, WorkbenchModels.reconcileSubmittedDraft(draft, "original", state))
            assertTrue(WorkbenchModels.isPendingSend(state))
        }
        assertEquals(draft, WorkbenchModels.reconcileSubmittedDraft(draft, "another", "queued"))
        val queued = WorkbenchModels.reconcileSubmittedDraft(draft, "original", "queued")
        assertEquals("", queued.text)
        assertNull(queued.pendingOperationId)
        val rejected = WorkbenchModels.reconcileSubmittedDraft(draft, "original", "rejected")
        assertEquals(draft.text, rejected.text)
        assertNull(rejected.pendingOperationId)
        val edited = draft.copy(text = "edited while reconnecting", revision = 4)
        val late = WorkbenchModels.reconcileSubmittedDraft(edited, "original", "applied")
        assertEquals(edited.text, late.text)
        assertNull(late.pendingOperationId)
    }

    @Test
    fun anAlreadySentMessageMustBeEditedBeforeSubmittingAgain() {
        assertFalse(WorkbenchModels.canSubmitEditedTurn("same", " same ", alreadySent = true))
        assertTrue(WorkbenchModels.canSubmitEditedTurn("same", "edited", alreadySent = true))
        assertTrue(WorkbenchModels.canSubmitEditedTurn("same", "same", alreadySent = false))
        assertTrue(WorkbenchModels.isPendingSend("accepted"))
        assertTrue(WorkbenchModels.isPendingSend("queued"))
        assertFalse(WorkbenchModels.isPendingSend("rejected"))
    }

    @Test
    fun codexQuotaKeepsTheLastReadingUntilARealReplacement() {
        val timestamp = "2026-11-24T00:00:00Z"
        val now = java.time.Instant.parse(timestamp).toEpochMilli()
        val base = mapOf("accountRef" to "codex:local", "platform" to "codex", "observedAt" to timestamp,
            "accountEpoch" to "first", "status" to "available")
        val first = WorkbenchModels.parseAccountQuotaMap(base + mapOf("quotaPools" to listOf(mapOf(
            "id" to "codex", "windows" to listOf(mapOf("durationSeconds" to 18000, "usedPercent" to 42))))))
        val empty = WorkbenchModels.parseAccountQuotaMap(base)
        val stale = WorkbenchModels.mergeCodexQuota(first, empty, now + 1000)
        assertEquals("5h 剩 58%(旧)", WorkbenchModels.formatTopBarQuota(stale, null))
        assertEquals(timestamp, stale?.observedAt)
        assertEquals(stale, WorkbenchModels.mergeCodexQuota(first, null, now + 1000))
        assertEquals("5h 剩 58%", WorkbenchModels.formatTopBarQuota(WorkbenchModels.mergeCodexQuota(stale, first, now + 1000), null))
        val different = WorkbenchModels.parseAccountQuotaMap(base + ("accountEpoch" to "second"))
        assertTrue(WorkbenchModels.mergeCodexQuota(first, different, now + 1000)!!.quotaPools.isEmpty())
        val signedOut = WorkbenchModels.parseAccountQuotaMap(base + mapOf("status" to "unavailable", "loginState" to "signed_out"))
        assertEquals(signedOut, WorkbenchModels.mergeCodexQuota(first, signedOut, now + 1000))
        assertNull(WorkbenchModels.mergeCodexQuota(first, null, now + 86_400_000))
    }

    @Test
    fun dualQuotaWindowPoolDeduplicationAndLowestSelection() {
        val raw = mapOf<String, Any?>(
            "accountRef" to "acct_1",
            "platform" to "codex",
            "status" to "available",
            "source" to "codex-app-server",
            "observedAt" to "2026-11-23T04:00:00Z",
            "plan" to mapOf("type" to "Pro", "expiresAt" to 1795478400L),
            "quotaPools" to listOf(
                mapOf(
                    "id" to "shared-main",
                    "name" to "主共享池",
                    "modelIds" to listOf("gpt-5.4"),
                    "windows" to listOf(
                        mapOf("durationSeconds" to 18000L, "usedPercent" to 42.0, "resetsAt" to 1795400000L),
                        mapOf("durationSeconds" to 604800L, "usedPercent" to 18.0, "resetsAt" to 1795900000L)
                    )
                ),
                // Duplicate pool id for another model sharing the same pool -> must deduplicate!
                mapOf(
                    "id" to "shared-main",
                    "name" to "主共享池",
                    "modelIds" to listOf("gpt-5.3-codex"),
                    "windows" to listOf(
                        mapOf("durationSeconds" to 18000L, "usedPercent" to 42.0)
                    )
                ),
                mapOf(
                    "id" to "mini-pool",
                    "name" to "轻量池",
                    "modelIds" to listOf("gpt-5.3-mini"),
                    "windows" to listOf(
                        mapOf("durationSeconds" to 18000L, "usedPercent" to 90.0)
                    )
                )
            )
        )

        val parsed = WorkbenchModels.parseAccountQuotaMap(raw)
        assertEquals(2, parsed.quotaPools.size)
        assertEquals(listOf("gpt-5.4", "gpt-5.3-codex"), parsed.quotaPools[0].modelIds)

        // For gpt-5.3-codex, applicable pool is shared-main (5h remaining 58% < 7d remaining 82%)
        val lowestCodex = WorkbenchModels.selectLowestApplicableWindow(parsed, "gpt-5.3-codex")
        assertNotNull(lowestCodex)
        assertEquals(18000L, lowestCodex!!.window.durationSeconds)
        assertEquals(58.0, lowestCodex.remainingPercent, 0.01)
        assertEquals("5h 剩 58%", WorkbenchModels.formatTopBarQuota(parsed, "gpt-5.3-codex"))

        // For gpt-5.3-mini, applicable pool is mini-pool (5h remaining 10%)
        assertEquals("5h 剩 10%", WorkbenchModels.formatTopBarQuota(parsed, "gpt-5.3-mini"))
    }

    @Test
    fun preservesNumericZeroAndOmitsUnknownFields() {
        val rawAccount = mapOf<String, Any?>(
            "accountRef" to "acct_zero",
            "platform" to "codex",
            "status" to "available",
            "source" to "account-read",
            "observedAt" to "2026-11-23T04:10:00Z",
            "plan" to mapOf("type" to "Plus"), // expiresAt intentionally absent
            "quotaPools" to listOf(
                mapOf(
                    "id" to "p0",
                    "name" to "Plus 池",
                    "windows" to listOf(
                        mapOf("durationSeconds" to 18000L, "usedPercent" to 100.0, "limit" to 50.0, "remaining" to 0.0, "unit" to "次")
                    )
                )
            ),
            "credits" to mapOf("available" to 0.0, "unit" to "点数")
        )

        val acct = WorkbenchModels.parseAccountQuotaMap(rawAccount)
        val plan = acct.plan
        assertNotNull(plan)
        assertEquals("Plus", plan!!.type)
        assertNull(plan.expiresAtSec)
        assertNull(acct.billing)
        assertEquals(0.0, acct.credits!!.available!!, 0.0)
        assertEquals(0.0, acct.quotaPools[0].windows[0].remaining!!, 0.0)
        assertEquals("5h 剩 0%", WorkbenchModels.formatTopBarQuota(acct, "gpt-5.4"))

        val rawCtx = mapOf<String, Any?>(
            "status" to "available",
            "source" to "tokenUsage",
            "observedAt" to "2026-11-23T04:10:00Z",
            "inputTokens" to 64000L,
            "cachedInputTokens" to 0L,
            "contextWindowTokens" to 128000L,
            "compactionCount" to 0
        )
        val ctx = WorkbenchModels.parseSessionContextMap(rawCtx)
        assertEquals(0L, ctx.cachedInputTokens)
        assertEquals(0, ctx.compactionCount)
        assertEquals(50.0, ctx.occupancyPercent()!!, 0.01)
        assertEquals("上下文 50%", WorkbenchModels.formatTopBarContext(ctx))
    }

    @Test
    fun rendersUnixSecondsInDeviceLocalTimezoneAndHandlesStaleSnapshots() {
        val shanghai = TimeZone.getTimeZone("Asia/Shanghai")
        val utc = TimeZone.getTimeZone("UTC")
        val sec = java.time.Instant.parse("2026-11-23T00:30:00Z").epochSecond
        assertEquals("11-23 00:30", WorkbenchModels.formatUnixSecondsLocal(sec, utc))
        assertEquals("11-23 08:30", WorkbenchModels.formatUnixSecondsLocal(sec, shanghai))

        val stale = WorkbenchModels.fixtureAccountOverview(WorkbenchModels.FixtureScenario.OFFLINE_STALE)
        assertEquals(WorkbenchModels.ObservationStatus.STALE, stale.status)
        assertEquals("2026-11-23T02:15:00Z", stale.observedAt)
        assertEquals("5h 剩 65%(旧)", WorkbenchModels.formatTopBarQuota(stale, "gpt-5.4"))

        val unsupported = WorkbenchModels.fixtureAccountOverview(WorkbenchModels.FixtureScenario.PARTIAL_CAPABILITIES)
        assertEquals("额度不支持", WorkbenchModels.formatTopBarQuota(unsupported, "gpt-5.4"))
    }

    @Test
    fun draftClearedOnlyWhenExplicitlyAcceptedForMatchingRevision() {
        val d1 = WorkbenchModels.SessionDraft(sessionId = "codex:1", text = "初稿内容", revision = 3L)

        // Rejected / network timeout -> keep draft
        val afterReject = WorkbenchModels.reconcileDraftOnReceipt(d1, acceptedRevision = 3L, explicitlyAccepted = false)
        assertEquals("初稿内容", afterReject.text)

        // User typed more while waiting (revision advanced to 4) -> preserve newer text even if r3 is accepted!
        val d2 = d1.copy(text = "初稿内容 + 等待期间补充的新段落", revision = 4L)
        val afterConcurrentEdit = WorkbenchModels.reconcileDraftOnReceipt(d2, acceptedRevision = 3L, explicitlyAccepted = true)
        assertEquals("初稿内容 + 等待期间补充的新段落", afterConcurrentEdit.text)

        // Explicit acceptance for matching revision -> cleanly clear draft
        val afterAccepted = WorkbenchModels.reconcileDraftOnReceipt(d1, acceptedRevision = 3L, explicitlyAccepted = true)
        assertEquals("", afterAccepted.text)
    }

    @Test
    fun capabilityMatrixSeparatesQueueSteerInterruptCancelAndShortRef() {
        val fullCaps = listOf("read", "observe", "send", "steer", "interruptTurn", "cancelQueued")
        val queueOnlyCaps = listOf("read", "observe", "send")
        val readOnlyCaps = listOf("read", "observe")

        // Running with turnId -> queue + steer + interrupt + cancelQueued all enabled
        val activeFull = WorkbenchModels.resolveSendControls(fullCaps, writable = true, online = true, chatStatus = "running", currentTurnId = "turn-42")
        assertTrue(activeFull.canQueue)
        assertTrue(activeFull.canSteer)
        assertTrue(activeFull.canInterruptTurn)
        assertTrue(activeFull.canCancelQueued)
        assertEquals("turn-42", activeFull.expectedTurnId)

        // Idle -> steer stays enabled to start a new turn immediately via safe queue fallback (P-2UH)
        val idleFull = WorkbenchModels.resolveSendControls(fullCaps, writable = true, online = true, chatStatus = "idle", currentTurnId = "")
        assertTrue(idleFull.canQueue)
        assertTrue(idleFull.steerDeclared)
        assertTrue(idleFull.canSelectSteer)
        assertTrue(idleFull.canSteer)
        assertTrue(idleFull.immediateStartsNewTurn)
        assertEquals("", idleFull.expectedTurnId)
        assertFalse(idleFull.canInterruptTurn)

        // Queue-only platform -> steer not declared
        val queueOnly = WorkbenchModels.resolveSendControls(queueOnlyCaps, writable = true, online = true, chatStatus = "running", currentTurnId = "turn-42")
        assertTrue(queueOnly.canQueue)
        assertFalse(queueOnly.steerDeclared)
        assertFalse(queueOnly.canSelectSteer)
        assertFalse(queueOnly.canSteer)

        val steerOnly = WorkbenchModels.resolveSendControls(listOf("read", "steer"), true, true, "running", "turn-42")
        assertFalse(steerOnly.canSend(WorkbenchModels.SendActionKind.QUEUE, hasAttachments = false))
        assertTrue(steerOnly.canSend(WorkbenchModels.SendActionKind.STEER, hasAttachments = false))
        assertTrue(steerOnly.canSend(WorkbenchModels.SendActionKind.STEER, hasAttachments = true))
        val legacyLive = WorkbenchModels.resolveSendControls(emptyList(), true, true, "running", "turn-42", liveSteerAvailable = true)
        assertTrue(legacyLive.canQueue)
        assertTrue(legacyLive.canSteer)

        // Read-only / offline -> write disabled
        val ro = WorkbenchModels.resolveSendControls(readOnlyCaps, writable = false, online = true, chatStatus = "idle", currentTurnId = "")
        assertFalse(ro.canQueue)
        val offline = WorkbenchModels.resolveSendControls(fullCaps, writable = true, online = false, chatStatus = "running", currentTurnId = "turn-42")
        assertFalse(offline.canQueue)
        assertFalse(offline.canSteer)

        assertEquals("#A1B2C3", WorkbenchModels.formatShortRef("a1b2c3d4-5678-90ab-cdef-111122223333"))
        assertEquals("P-17", WorkbenchModels.formatDisplayRef("P-17", "a1b2c3d4-5678-90ab-cdef-111122223333"))
        assertEquals("#A1B2C3", WorkbenchModels.formatDisplayRef("", "a1b2c3d4-5678-90ab-cdef-111122223333"))
        assertEquals("#A1B2C3", WorkbenchModels.formatDisplayRef(null, "a1b2c3d4-5678-90ab-cdef-111122223333"))
    }

    @Test
    fun immediateStartsANewTurnOnlyFromTheExplicitIdleOffer() {
        val modes = WorkbenchModels.parseSendModesMap(mapOf(
            "wait" to mapOf("supported" to true, "available" to true),
            "immediate" to mapOf("supported" to true, "available" to true, "target" to "new_turn"),
        ))
        val idle = WorkbenchModels.resolveSendControls(listOf("send"), true, true, "idle", "old-turn", sendModes = modes)
        assertTrue(idle.canSend(WorkbenchModels.SendActionKind.STEER, false))
        assertEquals("", idle.expectedTurnId)
        val changed = WorkbenchModels.resolveSendControls(listOf("send", "steer"), true, true, "running", "other-turn", sendModes = modes)
        assertFalse(changed.canSend(WorkbenchModels.SendActionKind.STEER, false))
    }

    @Test
    fun ownerOfflineImmediateShowsExplicitHintAndKeepsPreselection() {
        val modes = WorkbenchModels.parseSendModesMap(mapOf(
            "wait" to mapOf("supported" to true, "available" to true, "queueBehavior" to "wait_turn_end"),
            "immediate" to mapOf("supported" to true, "available" to false, "reasonCode" to "OWNER_OFFLINE"),
        ))
        val controls = WorkbenchModels.resolveSendControls(
            capabilities = listOf("read", "observe", "send"),
            writable = true,
            online = true,
            chatStatus = "running",
            currentTurnId = "turn-live-1",
            sendModes = modes
        )
        assertTrue(controls.canQueue)
        assertTrue(controls.steerDeclared)
        assertTrue(controls.canSelectSteer)
        assertFalse(controls.canSteer)
        assertFalse(controls.canSend(WorkbenchModels.SendActionKind.STEER, false))
        assertTrue(controls.canSend(WorkbenchModels.SendActionKind.QUEUE, false))
        assertEquals("桌面即时连接暂不可用，可用「等待」发送", controls.steerReason)
        assertEquals(controls.steerReason, controls.reason(WorkbenchModels.SendActionKind.STEER, false))
    }

    @Test
    fun savedSendModeRestoresSessionAgentGlobalAndFallsBackWhenSteerUnsupported() {
        assertEquals(
            WorkbenchModels.SendActionKind.STEER,
            WorkbenchModels.resolveInitialSendMode("steer", "queue", "queue", canSelectSteer = true)
        )
        assertEquals(
            WorkbenchModels.SendActionKind.STEER,
            WorkbenchModels.resolveInitialSendMode("", "steer", "queue", canSelectSteer = true)
        )
        assertEquals(
            WorkbenchModels.SendActionKind.STEER,
            WorkbenchModels.resolveInitialSendMode(null, null, "steer", canSelectSteer = true)
        )
        assertEquals(
            WorkbenchModels.SendActionKind.QUEUE,
            WorkbenchModels.resolveInitialSendMode("steer", "steer", "steer", canSelectSteer = false)
        )
    }

    @Test
    fun appUpdaterManifestValidationVersionAndSignerGating() {
        val sha = "a".repeat(64)
        val signer = "b".repeat(64)
        val otherSigner = "c".repeat(64)

        val validMap = mapOf<String, Any?>(
            "channel" to "stable",
            "packageName" to "com.lumi.agentpocket",
            "versionName" to "1.0.8",
            "versionCode" to 26,
            "bytes" to 25541043L,
            "sha256" to sha,
            "signerSha256" to signer,
            "publishedAt" to "2026-11-23T05:00:00Z",
            "downloadPath" to "/api/app/updates/26/apk"
        )
        val rel = AppUpdater.parseManifestMap(validMap)
        assertNotNull(rel)
        assertEquals(26L, rel!!.versionCode)

        // Newer version + matching signer -> UPDATE_AVAILABLE
        val newer = AppUpdater.evaluateRelease(rel, "com.lumi.agentpocket", 25L, signer)
        assertEquals(AppUpdater.CheckVerdict.UPDATE_AVAILABLE, newer.verdict)

        // Same versionCode -> UP_TO_DATE
        val same = AppUpdater.evaluateRelease(rel, "com.lumi.agentpocket", 26L, signer)
        assertEquals(AppUpdater.CheckVerdict.UP_TO_DATE, same.verdict)

        // Signer mismatch -> blocked
        val badSigner = AppUpdater.evaluateRelease(rel, "com.lumi.agentpocket", 25L, otherSigner)
        assertEquals(AppUpdater.CheckVerdict.SIGNER_MISMATCH, badSigner.verdict)

        // Download path versionCode mismatch -> rejected at parse
        val mismatchPath = AppUpdater.parseManifestMap(validMap + ("downloadPath" to "/api/app/updates/99/apk"))
        assertNull(mismatchPath)

        // Bad sha256 -> rejected at parse
        val badSha = AppUpdater.parseManifestMap(validMap + ("sha256" to "not-a-sha"))
        assertNull(badSha)
    }

    @Test
    fun extractPlatformPoolGaugesAndBentoRowsPreserve5hAnd7dWithResetCountdowns() {
        val nowMs = 1_795_600_000_000L // fixed anchor
        assertEquals("即将重置", WorkbenchModels.formatResetCountdown(1_795_599_900L, nowMs))
        assertEquals("45m", WorkbenchModels.formatResetCountdown(1_795_600_000L + 45 * 60, nowMs))
        assertEquals("2h15m", WorkbenchModels.formatResetCountdown(1_795_600_000L + 2 * 3600 + 15 * 60, nowMs))
        assertEquals("4天5h", WorkbenchModels.formatResetCountdown(1_795_600_000L + 4 * 86400 + 5 * 3600, nowMs))

        val codexSinglePool = WorkbenchModels.parseAccountQuotaMap(
            mapOf(
                "accountRef" to "codex:1",
                "platform" to "codex",
                "status" to "available",
                "quotaPools" to listOf(
                    mapOf(
                        "id" to "main",
                        "name" to "Codex",
                        "windows" to listOf(
                            mapOf("durationSeconds" to 604800L, "usedPercent" to 72.0, "resetsAt" to 1_795_964_923L),
                            mapOf("durationSeconds" to 18000L, "usedPercent" to 25.0, "resetsAt" to 1_795_610_000L)
                        )
                    )
                )
            )
        )
        val codexGauges = extractPlatformPoolGauges(codexSinglePool)
        assertEquals(1, codexGauges.size)
        assertEquals("5h", codexGauges[0].primary.label)
        assertEquals(75.0, codexGauges[0].primary.remainingPct, 0.01)
        assertEquals(1_795_610_000L, codexGauges[0].primary.resetsAtSec)
        assertEquals("7d", codexGauges[0].secondary!!.label)
        assertEquals(28.0, codexGauges[0].secondary!!.remainingPct, 0.01)
        assertEquals(1_795_964_923L, codexGauges[0].secondary!!.resetsAtSec)

        val agyMultiPool = WorkbenchModels.parseAccountQuotaMap(
            mapOf(
                "accountRef" to "agy:1",
                "platform" to "antigravity",
                "status" to "available",
                "quotaPools" to listOf(
                    mapOf(
                        "id" to "Gemini",
                        "name" to "Gemini",
                        "windows" to listOf(
                            mapOf("durationSeconds" to 18000L, "usedPercent" to 3.4, "resetsAt" to 1_795_616_698L),
                            mapOf("durationSeconds" to 604800L, "usedPercent" to 28.0, "resetsAt" to 1_796_082_123L)
                        )
                    ),
                    mapOf(
                        "id" to "Claude & GPT",
                        "name" to "Claude & GPT",
                        "windows" to listOf(
                            mapOf("durationSeconds" to 18000L, "usedPercent" to 0.0),
                            mapOf("durationSeconds" to 604800L, "usedPercent" to 12.7, "resetsAt" to 1_796_094_254L)
                        )
                    )
                )
            )
        )
        val agyGauges = extractPlatformPoolGauges(agyMultiPool)
        assertEquals(2, agyGauges.size)
        assertEquals("Gemini", agyGauges[0].poolName)
        assertEquals("5h", agyGauges[0].primary.label)
        assertEquals("7d", agyGauges[0].secondary!!.label)
        assertEquals(72.0, agyGauges[0].secondary!!.remainingPct, 0.01)
        assertEquals("Claude", agyGauges[1].poolName)
        assertEquals(100.0, agyGauges[1].primary.remainingPct, 0.01)
        assertEquals(87.3, agyGauges[1].secondary!!.remainingPct, 0.01)

        val bento = buildPlatformBentoRows(listOf("codex", "antigravity", "lumi")) { it == "antigravity" }
        assertEquals(
            listOf(
                PlatformBentoRow.PairRow("codex", "lumi"),
                PlatformBentoRow.Wide("antigravity")
            ),
            bento
        )
    }

    @Test
    fun idleNewTurnImmediateAllowsAttachmentsWhileMidTurnSteerRemainsTextOnly() {
        val idleModes = WorkbenchModels.parseSendModesMap(
            mapOf(
                "wait" to mapOf("wireMode" to "queue", "supported" to true, "available" to true),
                "immediate" to mapOf("wireMode" to "steer", "supported" to true, "available" to true, "target" to "new_turn")
            )
        )
        val idleControls = WorkbenchModels.resolveSendControls(
            capabilities = listOf("read", "send", "steer"),
            writable = true,
            online = true,
            chatStatus = "idle",
            currentTurnId = "",
            sendModes = idleModes
        )
        assertTrue(idleControls.immediateStartsNewTurn)
        assertTrue(idleControls.canSelect(WorkbenchModels.SendActionKind.STEER, hasAttachments = true))
        assertTrue(idleControls.canSend(WorkbenchModels.SendActionKind.STEER, hasAttachments = true))

        val runningModes = WorkbenchModels.parseSendModesMap(
            mapOf(
                "wait" to mapOf("wireMode" to "queue", "supported" to true, "available" to true),
                "immediate" to mapOf("wireMode" to "steer", "supported" to true, "available" to true, "expectedTurnId" to "turn-123")
            )
        )
        val runningControls = WorkbenchModels.resolveSendControls(
            capabilities = listOf("read", "send", "steer"),
            writable = true,
            online = true,
            chatStatus = "running",
            currentTurnId = "turn-123",
            sendModes = runningModes
        )
        assertFalse(runningControls.immediateStartsNewTurn)
        assertTrue(runningControls.canSelect(WorkbenchModels.SendActionKind.STEER, hasAttachments = true))
        assertTrue(runningControls.canSend(WorkbenchModels.SendActionKind.STEER, hasAttachments = true))
    }
}
