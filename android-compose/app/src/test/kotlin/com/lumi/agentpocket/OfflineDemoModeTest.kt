package com.lumi.agentpocket

import com.lumi.agentpocket.core.port.HomeHeadlessPresenter
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit & architectural invariant tests for A3 5-Second Offline Demo Mode across
 * Liquid Glass and Paper Journal.
 */
class OfflineDemoModeTest {

    private val forbiddenPersonalTokens = listOf(
        "c:\\users",
        "c:/users",
        "@gmail.com",
        "d:/workspace",
        "d:\\workspace"
    )

    private fun assertNoPersonalLeaks(label: String, text: String) {
        val lower = text.lowercase()
        for (token in forbiddenPersonalTokens) {
            assertFalse(
                "Personal token '$token' leaked in $label: $text",
                lower.contains(token.lowercase())
            )
        }
    }

    @Test
    fun enterAndExitDemoModeWorksWhenDemoToolsDisabledAndRestoresRealLiveState() {
        val realSession = PocketModels.SessionItem().apply {
            id = "codex:real-session-1"
            agent = "codex"
            nativeId = "real-session-1"
            displayTitle = "Real Gateway Session"
            preview = "Connected to desktop"
            status = "idle"
            writable = true
            updatedAt = "2026-12-01T10:00:00.000Z"
            timestampMs = 1_796_119_200_000L
            projectId = "real-proj"
            projectName = "Real Project"
            projectColor = 0xFF2ABAAA.toInt()
            accountRef = "codex:local"
            modelId = "gpt-5.4"
            capabilities.addAll(listOf("read", "send"))
            raw = JSONObject().apply {
                put("id", "codex:real-session-1")
                put("agent", "codex")
                put("displayTitle", "Real Gateway Session")
                put("preview", "Connected to desktop")
                put("status", "idle")
                put("writable", true)
                put("updatedAt", "2026-12-01T10:00:00.000Z")
                put("capabilities", JSONArray(listOf("read", "send")))
            }
        }
        val realAccount = WorkbenchModels.AccountQuotaOverview(
            accountRef = "codex:local",
            platform = "codex",
            accountAlias = "Real Account",
            status = WorkbenchModels.ObservationStatus.AVAILABLE,
            source = "gateway",
            observedAt = "2026-12-01T10:00:00.000Z"
        )
        val realConn = PocketModels.ConnectionMeta().apply {
            online = false
            via = "lan"
            observedAt = "2026-12-01T09:55:00.000Z"
            stale = true
        }
        val initialLiveState = AgentPocketUiState(
            demoTools = false,
            offlineDemoMode = false,
            sessions = listOf(realSession),
            directoryAccounts = mapOf("codex:local" to realAccount),
            connMeta = realConn,
            statusLine = "Offline cached",
            rttMs = 42L,
            fixtureScenario = WorkbenchModels.FixtureScenario.LIVE
        )

        val snapshot = WorkbenchDirectoryController.capturePreDemoSnapshot(initialLiveState)
        val demoSessions = WorkbenchFixtures.offlineDemoSessions(isZh = false)
        val demoProjects = WorkbenchFixtures.offlineDemoProjects(demoSessions)
        val demoAccounts = WorkbenchFixtures.offlineDemoDirectoryAccounts(isZh = false)

        val entered = WorkbenchDirectoryController.applyOfflineDemoEnterState(
            current = initialLiveState,
            demoSessions = demoSessions,
            demoProjects = demoProjects,
            demoAccounts = demoAccounts,
            demoStatusLine = "Offline Demo · ${demoSessions.size} sessions"
        )

        assertFalse("demoTools remains false in release builds", entered.demoTools)
        assertTrue("offlineDemoMode must activate even when demoTools == false", entered.offlineDemoMode)
        assertEquals(4, entered.sessions.size)
        assertFalse("Offline demo pack has 4 complete sessions -> hasMoreSessions must be false", entered.hasMoreSessions)
        assertEquals(4, entered.totalSessionCount)
        assertTrue(entered.sessions.all { WorkbenchFixtures.isOfflineDemoSessionId(it.id) })
        assertTrue(entered.connMeta.online)
        assertFalse(entered.connMeta.stale)
        assertEquals("demo", entered.connMeta.via)
        assertTrue(entered.directoryProjection().offlineDemoMode)
        assertTrue(entered.settingsProjection().offlineDemoMode)
        assertTrue(entered.chatProjection().offlineDemoMode)

        val derivedDemo = HomeHeadlessPresenter.derive(entered.directoryProjection())
        assertFalse(derivedDemo.offline)
        assertFalse(derivedDemo.loading)
        assertEquals(listOf("codex", "antigravity"), derivedDemo.visiblePlatforms)

        val exited = WorkbenchDirectoryController.applyOfflineDemoExitState(
            current = entered,
            snapshot = snapshot
        )

        assertFalse(exited.offlineDemoMode)
        assertEquals(listOf(realSession), exited.sessions)
        assertEquals(mapOf("codex:local" to realAccount), exited.directoryAccounts)
        assertEquals("Offline cached", exited.statusLine)
        assertEquals(42L, exited.rttMs)
        assertEquals(false, exited.connMeta.online)
        assertEquals(true, exited.connMeta.stale)
        assertEquals("lan", exited.connMeta.via)
    }

    @Test
    fun offlineDemoFixturesPopulateRichSessionsMessagesTelemetryAndZeroPersonalLeaks() {
        for (isZh in listOf(false, true)) {
            val langTag = if (isZh) "ZH" else "EN"
            val sessions = WorkbenchFixtures.offlineDemoSessions(isZh = isZh)
            assertEquals("Expected 4 showcase demo sessions ($langTag)", 4, sessions.size)
            assertEquals(
                listOf(
                    WorkbenchFixtures.DEMO_LIVE_QUEUE_SESSION_ID,
                    WorkbenchFixtures.DEMO_AGY_SESSION_ID,
                    WorkbenchFixtures.DEMO_CODEX_SESSION_ID,
                    WorkbenchFixtures.DEMO_READER_SESSION_ID
                ),
                sessions.map { it.id }
            )
            assertEquals(listOf("codex", "antigravity", "codex", "antigravity"), sessions.map { it.agent })
            assertEquals(setOf("running", "waiting", "idle"), sessions.map { it.status }.toSet())

            val accounts = WorkbenchFixtures.offlineDemoDirectoryAccounts(isZh = isZh)
            assertEquals(setOf("demo:codex", "demo:antigravity"), accounts.keys)
            accounts.values.forEach { acct ->
                assertNoPersonalLeaks("account[$langTag:${acct.accountRef}]", acct.toString())
                assertTrue(acct.quotaPools.isNotEmpty())
            }

            // Verify live mid-run queued operations, active goal, past goals, and running progress
            val queued = WorkbenchFixtures.offlineDemoInitialQueuedOperations(WorkbenchFixtures.DEMO_LIVE_QUEUE_SESSION_ID, isZh = isZh)
            assertEquals("Expected 3 pre-populated queued operations ($langTag)", 3, queued.size)
            queued.forEach { q ->
                assertTrue(q.canCancel == true)
                assertTrue(q.canPromote == true)
                assertNoPersonalLeaks("queued[$langTag:${q.operationId}]", q.text)
            }
            val liveProgress = WorkbenchFixtures.offlineDemoRunProgress(WorkbenchFixtures.DEMO_LIVE_QUEUE_SESSION_ID, isZh = isZh)
            assertNotNull("Expected live RunProgressSnapshot ($langTag)", liveProgress)
            assertEquals("running", liveProgress!!.status)
            assertNotNull(liveProgress.goal)
            assertTrue(liveProgress.goal!!.isLongGoal)
            assertTrue(liveProgress.pastGoals.size >= 2)
            assertTrue(liveProgress.steps.any { it.isInProgress })
            assertTrue(liveProgress.activities.any { it.state == "running" })

            // Verify interactive pending interactions (1 approval with diff + 1 multi-choice Q&A)
            val pending = WorkbenchFixtures.offlineDemoPendingInteractions(isZh = isZh)
            assertEquals("Expected 2 pending interactions ($langTag)", 2, pending.size)
            val approval = pending.first { it.kind == "approval" }
            assertTrue(approval.detailSupported)
            assertTrue(approval.approval!!.reviewable)
            assertNoPersonalLeaks("pendingApproval[$langTag]", approval.toString())
            val question = pending.first { it.kind == "question" }
            assertTrue(question.detailSupported)
            assertTrue(question.question!!.items.size >= 2)
            assertNoPersonalLeaks("pendingQuestion[$langTag]", question.toString())

            // Verify inspectable subagents on dual-skin session
            val subagents = WorkbenchFixtures.offlineDemoSubagentSessions(WorkbenchFixtures.DEMO_AGY_SESSION_ID, isZh = isZh)
            assertEquals("Expected 2 subagents ($langTag)", 2, subagents.size)
            subagents.forEach { sub ->
                val subMsgs = WorkbenchFixtures.offlineDemoMessages(sub.id, isZh = isZh)
                assertTrue(subMsgs.size >= 2)
                assertNoPersonalLeaks("subagent[$langTag:${sub.id}]", subMsgs.joinToString("\n") { it.toString() })
            }

            // Verify usage heatmap & day/week/month recap
            val heatmap = WorkbenchFixtures.offlineDemoUsageHeatmap(28, isZh = isZh)
            assertEquals(2, heatmap.series.size)
            assertTrue(heatmap.series.all { it.points.size == 28 })
            for (period in listOf("day", "week", "month")) {
                val recap = WorkbenchFixtures.offlineDemoUsageRecap(period, isZh = isZh)
                assertEquals(period, recap.period)
                assertTrue(recap.overall.summary.totalRequests > 0L)
                assertNoPersonalLeaks("recap[$langTag:$period]", recap.toString())
            }

            sessions.forEach { session ->
                assertTrue(session.writable)
                assertNoPersonalLeaks("session[$langTag:${session.id}]", session.displayTitle)
                assertNoPersonalLeaks("sessionPreview[$langTag:${session.id}]", session.preview)
                assertNoPersonalLeaks("sessionRaw[$langTag:${session.id}]", session.raw.toString())

                val messages = WorkbenchFixtures.offlineDemoMessages(session.id, isZh = isZh)
                assertTrue("Expected at least 4 demo messages in ${session.id}", messages.size >= 4)
                val mapData = PocketModels.buildMapFromMessages(session.id, messages)
                assertEquals(messages.size, mapData.turns.size)

                // Verify expandable tool process + children + R19 code diffs resolve cleanly
                val turnProcess = WorkbenchFixtures.offlineDemoTurnProcess(session.id, "m2", isZh = isZh)
                assertTrue("Expected tool activities in ${session.id}", turnProcess.tools.size >= 2)
                turnProcess.tools.forEach { tool ->
                    assertTrue(tool.detailAvailable)
                    assertNoPersonalLeaks("tool[$langTag:${tool.id}]", "${tool.name} ${tool.summary}")
                    val detail = WorkbenchFixtures.offlineDemoActivityDetail(session.id, tool.id, isZh = isZh)
                    assertTrue("Expected expandable children for ${tool.id}", detail.children.isNotEmpty())
                    assertNoPersonalLeaks("toolDetail[$langTag:${tool.id}]", detail.text)
                    detail.children.filter { it.hasDiff }.forEach { child ->
                        val diff = OfflineDemoPackRepository.fileDiff(
                            ReaderSheetRequest.ToolChildDiff(
                                sessionId = session.id,
                                activityId = tool.id,
                                childId = child.id,
                                fileName = child.target.orEmpty(),
                                op = child.fileOp.name.lowercase(),
                                added = child.added,
                                removed = child.removed
                            ),
                            isZh = isZh
                        )
                        assertTrue("Expected non-empty unifiedDiff for ${child.id}", diff.unifiedDiff.isNotBlank())
                        assertNoPersonalLeaks("diff[$langTag:${child.id}]", diff.unifiedDiff)
                    }
                }

                // Verify R19 Markdown docRefs resolve cleanly
                mapData.turns.flatMap { it.documentRefs }.forEach { ref ->
                    val doc = OfflineDemoPackRepository.markdownDoc(
                        ReaderSheetRequest.MessageMarkdownDoc(
                            sessionId = session.id,
                            messageId = "m2",
                            refIndex = ref.refIndex,
                            fileName = ref.label,
                            fallbackPath = "docs/${ref.label}",
                            rev = ref.rev
                        ),
                        isZh = isZh
                    )
                    assertTrue("Expected non-empty markdown doc for ${ref.label}", doc.content.isNotBlank())
                    assertNoPersonalLeaks("doc[$langTag:${ref.label}]", doc.content)
                }

                // Verify telemetry, round usage, model settings, and simulated replies
                val telemetry = WorkbenchFixtures.offlineDemoTelemetry(session.id, session.agent, session.modelId, isZh = isZh)
                assertNotNull(telemetry.overview)
                assertNotNull(telemetry.buckets)
                assertTrue(telemetry.buckets!!.items.isNotEmpty())
                assertTrue(telemetry.stepsPage!!.items.isNotEmpty())
                assertNoPersonalLeaks("telemetry[$langTag:${session.id}]", telemetry.toString())

                val rounds = WorkbenchFixtures.offlineDemoRoundUsage(session.id, RoundUsagePart.Rounds, MAIN_ROUND_AGENT, isZh = isZh)
                assertEquals(RoundPageStatus.Ready, rounds.status)
                assertTrue(rounds.page!!.rounds.isNotEmpty())

                val modelSettings = WorkbenchFixtures.offlineDemoModelSettings(session.id, session.agent, isZh = isZh)
                assertTrue(modelSettings.writable)
                assertTrue(modelSettings.options.isNotEmpty())
                assertNoPersonalLeaks("modelSettings[$langTag:${session.id}]", modelSettings.toString())

                val reply = WorkbenchFixtures.offlineDemoSimulatedReply(session.id, session.agent, "Check tests", isZh = isZh)
                assertTrue(reply.contains("Check tests"))
                assertNoPersonalLeaks("simReply[$langTag:${session.id}]", reply)

                // Verify offline demo in-chat message search (P-1QQ)
                val firstText = messages.firstOrNull { it.optString("text", "").isNotBlank() }
                    ?.optString("text", "")
                    .orEmpty()
                val probeWord = Regex("[\\p{L}\\p{N}]{2,6}").find(firstText)?.value ?: "demo"
                val msgSearch = WorkbenchFixtures.offlineDemoSearchMessages(session.id, probeWord, isZh = isZh)
                assertEquals(session.id, msgSearch.sessionId)
                assertFalse(msgSearch.unsupported)
                assertTrue("Expected offline demo message search hit for '$probeWord' in ${session.id} ($langTag)", msgSearch.matches.isNotEmpty())
                msgSearch.matches.forEach { hit ->
                    assertTrue(hit.snippet.isNotBlank())
                    assertTrue(hit.matchStart >= 0 && hit.matchLength > 0)
                    assertNoPersonalLeaks("msgSearch[$langTag:${session.id}:${hit.messageId}]", hit.snippet)
                }
            }

            // Verify offline demo home session search & pagination (P-1QQ)
            val demoSearchAll = WorkbenchFixtures.offlineDemoSearchSessions("", isZh = isZh)
            assertEquals(4, demoSearchAll.size)
            val codexSearch = WorkbenchFixtures.offlineDemoSearchSessions("codex", isZh = isZh)
            assertEquals(2, codexSearch.size)
            assertTrue(codexSearch.all { it.agent == "codex" })
            val noHitSearch = WorkbenchFixtures.offlineDemoSearchSessions("nonexistent-token-xyz", isZh = isZh)
            assertTrue(noHitSearch.isEmpty())
        }

        val codexPerm = WorkbenchFixtures.offlineDemoCodexPermissions()
        assertTrue(codexPerm.writable)
        assertEquals("workspace-write", codexPerm.sandbox)
        val agyPerm = WorkbenchFixtures.offlineDemoAntigravityPermissions()
        assertTrue(agyPerm.writable)
        assertEquals("auto", agyPerm.terminalAutoExecution)
    }

    @Test
    fun demoResourceFilesAndDataPacksHaveZeroPersonalLeaks() {
        val enDemo = File("src/main/res/values/strings_demo.xml")
        val zhDemo = File("src/main/res/values-zh/strings_demo.xml")
        val enPack = File("src/main/assets/offline-demo/pack-en.json")
        val zhPack = File("src/main/assets/offline-demo/pack-zh.json")
        assertTrue(enDemo.isFile)
        assertTrue(zhDemo.isFile)
        assertTrue(enPack.isFile)
        assertTrue(zhPack.isFile)
        assertNoPersonalLeaks("values/strings_demo.xml", enDemo.readText(Charsets.UTF_8))
        assertNoPersonalLeaks("values-zh/strings_demo.xml", zhDemo.readText(Charsets.UTF_8))
        assertNoPersonalLeaks("assets/offline-demo/pack-en.json", enPack.readText(Charsets.UTF_8))
        assertNoPersonalLeaks("assets/offline-demo/pack-zh.json", zhPack.readText(Charsets.UTF_8))
    }

    @Test
    fun dualSkinEntryPointsAndPaperJournalRedlinesHold() {
        val kotlinRoot = File("src/main/kotlin/com/lumi/agentpocket")
        val glassHome = File(kotlinRoot, "feature/workbench/PlatformWorkbenchScreen.kt").readText(Charsets.UTF_8)
        val paperHome = File(kotlinRoot, "feature/journal/JournalDirectoryScreen.kt").readText(Charsets.UTF_8)
        val glassSettings = File(kotlinRoot, "feature/workbench/PocketSettingsSheet.kt").readText(Charsets.UTF_8)
        val paperSettings = File(kotlinRoot, "core/theme/sheet/PaperSettingsPage.kt").readText(Charsets.UTF_8)
        val directoryCtrl = File(kotlinRoot, "feature/workbench/WorkbenchDirectoryController.kt").readText(Charsets.UTF_8)
        val historyCtrl = File(kotlinRoot, "feature/workbench/SessionHistoryController.kt").readText(Charsets.UTF_8)
        val draftsCtrl = File(kotlinRoot, "feature/workbench/send/SessionSendDrafts.kt").readText(Charsets.UTF_8)

        // Home empty state two-button CTAs, active demo pill & one-tap reset in BOTH skins
        for ((name, src) in listOf("LiquidGlassHome" to glassHome, "PaperJournalHome" to paperHome)) {
            assertTrue("$name must render demo_cta_try_offline", src.contains("R.string.demo_cta_try_offline"))
            assertTrue("$name must render demo_cta_connect_pc", src.contains("R.string.demo_cta_connect_pc"))
            assertTrue("$name must render demo_active_pill_label", src.contains("R.string.demo_active_pill_label"))
            assertTrue("$name must render demo_reset_pill_label", src.contains("R.string.demo_reset_pill_label"))
            assertTrue("$name must expose onEnterOfflineDemo", src.contains("onEnterOfflineDemo"))
            assertTrue("$name must expose onExitOfflineDemo", src.contains("onExitOfflineDemo"))
            assertTrue("$name must expose onResetOfflineDemo", src.contains("onResetOfflineDemo"))
            assertTrue("$name must expose onOpenConnectionSettings", src.contains("onOpenConnectionSettings"))
        }

        // Settings Offline Demo Mode & Reset entry in BOTH skins (ungated by demoTools)
        for ((name, src) in listOf("LiquidGlassSettings" to glassSettings, "PaperJournalSettings" to paperSettings)) {
            assertTrue("$name must expose settings_offline_demo_title", src.contains("R.string.settings_offline_demo_title"))
            assertTrue("$name must expose settings_offline_demo_value_active", src.contains("R.string.settings_offline_demo_value_active"))
            assertTrue("$name must expose settings_offline_demo_value_idle", src.contains("R.string.settings_offline_demo_value_idle"))
            assertTrue("$name must expose settings_offline_demo_reset_title", src.contains("R.string.settings_offline_demo_reset_title"))
            assertTrue("$name must wire onToggleOfflineDemo", src.contains("onToggleOfflineDemo"))
            assertTrue("$name must wire onResetOfflineDemo", src.contains("onResetOfflineDemo"))
        }

        // Pure in-memory isolation: never write PocketStore on demo enter/open/close/draft
        assertTrue(directoryCtrl.contains("fun enterOfflineDemo("))
        assertTrue(directoryCtrl.contains("fun resetOfflineDemo("))
        assertFalse(
            "enterOfflineDemo must NOT be gated by demoTools",
            directoryCtrl.substringAfter("fun enterOfflineDemo(").substringBefore("fun resetOfflineDemo(").contains("demoTools")
        )
        assertTrue(historyCtrl.contains("if (!isOfflineDemo && history.chatGeneration.get() == openChatGen)"))
        assertTrue(draftsCtrl.contains("if (WorkbenchFixtures.isOfflineDemoSessionId(draft.sessionId)) return"))

        // Strict Paper Journal redlines: 0 GlassProbe, 0 surfaceVariant, 0 emoji, 0 LocalPaperJournal.current
        for ((name, src) in listOf("JournalDirectoryScreen.kt" to paperHome, "PaperSettingsPage.kt" to paperSettings)) {
            assertFalse("$name must have 0 GlassProbe references", src.contains("GlassProbe"))
            assertFalse("$name must have 0 surfaceVariant references", src.contains("surfaceVariant"))
            assertFalse("$name must have 0 LocalPaperJournal.current references", src.contains("LocalPaperJournal.current"))
            val hasEmoji = src.codePoints().anyMatch { cp ->
                cp in 0x1F300..0x1FAFF || cp in 0x2600..0x27BF
            }
            assertFalse("$name must have 0 emoji characters", hasEmoji)
        }
    }
}
