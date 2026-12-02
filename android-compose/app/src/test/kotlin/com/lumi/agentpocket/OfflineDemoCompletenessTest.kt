package com.lumi.agentpocket

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Completeness, interactivity & zero-leak verification for Offline Demo Showcase Mode (P-1RZ #3 / P-1S0):
 * - Engineering Hub (`ProjectHubState`: ideas, issues, batches, missions) + Edge Handle project key alignment
 * - Active Goal + multi-step checklist + focus + Past Goals history across demo sessions
 * - `/` Slash Command catalog (`SlashCommandCatalogStore` offline bypass, categories, search, writable composer)
 * - Strict zero private-data / OSS hygiene checks across ZH and EN locales
 */
class OfflineDemoCompletenessTest {

    private val forbiddenLeakTokens = listOf(
        "\u9732\u7c73",
        "\u006c\u0075\u006d\u0069",
        "\u0066\u0072\u0069\u0064\u0067\u0065",
        "\u0063\u0079\u0062\u0065\u0072\u006c\u0069\u0066\u0065",
        "\u638c\u6e7e",
        "\u0064:/",
        "\u0064:\\",
        "\u0063:/\u0075\u0073\u0065\u0072\u0073",
        "\u0063:\\\u0075\u0073\u0065\u0072\u0073",
        "192.\u0031\u0036\u0038.",
        "127.0.0.1",
        "surfacevariant"
    )

    private val apmTokenRegex = Regex("""\bapm\b""", RegexOption.IGNORE_CASE)
    private val privateLan10IpRegex = Regex("""\b10\.\d{1,3}\.\d{1,3}\.\d{1,3}\b""")

    private fun assertCleanDemoText(label: String, text: String) {
        val lower = text.lowercase()
        for (token in forbiddenLeakTokens) {
            assertFalse(
                "Forbidden token '$token' leaked in $label: $text",
                lower.contains(token)
            )
        }
        assertFalse(
            "Forbidden token 'APM' leaked in $label: $text",
            apmTokenRegex.containsMatchIn(text)
        )
        assertFalse(
            "Private 10.x IP leaked in $label: $text",
            privateLan10IpRegex.containsMatchIn(text)
        )
        val hasEmoji = text.codePoints().anyMatch { cp ->
            cp in 0x1F300..0x1FAFF || cp in 0x2600..0x27BF
        }
        assertFalse("Emoji leaked in $label: $text", hasEmoji)
    }

    @Test
    fun offlineDemoProjectHubIsRichConsistentAndAlignedWithDemoSessionsInBothLocales() {
        for (isZh in listOf(false, true)) {
            val lang = if (isZh) "ZH" else "EN"
            val hub = OfflineDemoPackRepository.projectHub(isZh = isZh)
            assertTrue("Expected >= 3 ideas in $lang", hub.ideas.size >= 3)
            assertTrue("Expected >= 3 issues in $lang", hub.issues.size >= 3)
            assertTrue("Expected >= 1 batch in $lang", hub.batches.size >= 1)
            assertTrue("Expected >= 1 mission in $lang", hub.missions.size >= 1)
            assertTrue("Expected remoteAvailable=true in offline showcase ($lang)", hub.remoteAvailable)
            assertFalse("Expected loading=false in offline showcase ($lang)", hub.loading)
            assertTrue("Expected 0 sectionErrors in offline showcase ($lang)", hub.sectionErrors.isEmpty())

            val summary = hub.summary()
            assertTrue("Expected open issues > 0 ($lang)", summary.openIssues > 0)
            assertTrue("Expected active ideas > 0 ($lang)", summary.activeIdeas > 0)
            assertTrue("Expected active batches > 0 ($lang)", summary.activeBatches > 0)
            assertTrue("Expected working or standby mission members > 0 ($lang)", summary.workingMembers + summary.standbyMembers > 0)

            val overview = BacklogModels.hubOverview(hub.issues, hub.ideas, hub.batches)
            assertTrue("Expected non-empty hub overview active ideas ($lang)", overview.activeIdeas.isNotEmpty())
            assertTrue("Expected non-empty hub overview active batches ($lang)", overview.activeBatches.isNotEmpty())

            // Verify every demo session maps cleanly via hubDrawerProjectKey to a known hub project & auto-enabled handle key
            val sessions = OfflineDemoPackRepository.sessions(isZh = isZh)
            val projectNames = sessions.associate { it.projectId.lowercase() to it.projectName }
            val knownHubProjects = (
                hub.ideas.map { it.project } +
                    hub.issues.map { it.project } +
                    hub.batches.map { it.project } +
                    hub.missions.map { it.project }
                ).map(ProjectCoordinatorStore::normalizeProjectKey).toSet()
            val handleKeys = OfflineDemoPackRepository.demoProjectHandleKeys().toSet()

            sessions.forEach { session ->
                val resolvedKey = hubDrawerProjectKey(
                    raw = session.projectId,
                    names = projectNames,
                    knownProjects = knownHubProjects,
                    fallbackName = session.projectName
                )
                assertNotNull("Expected non-null drawer project key for ${session.id} ($lang)", resolvedKey)
                assertTrue(
                    "Session ${session.id} resolved key '$resolvedKey' must exist in offline ProjectHub ($lang)",
                    resolvedKey in knownHubProjects
                )
                assertTrue(
                    "Session ${session.id} resolved key '$resolvedKey' must be in auto-enabled edge handle keys ($lang)",
                    resolvedKey in handleKeys
                )
            }

            // Leak scan every ProjectHub item
            hub.ideas.forEach { assertCleanDemoText("hub.idea[$lang:${it.id}]", it.toString()) }
            hub.issues.forEach { assertCleanDemoText("hub.issue[$lang:${it.id}]", it.toString()) }
            hub.batches.forEach { assertCleanDemoText("hub.batch[$lang:${it.id}]", it.toString()) }
            hub.missions.forEach { assertCleanDemoText("hub.mission[$lang:${it.missionId}]", it.toString()) }
        }
    }

    @Test
    fun offlineDemoGoalsAndPastGoalsAreCompleteAndInspectableInBothLocales() {
        for (isZh in listOf(false, true)) {
            val lang = if (isZh) "ZH" else "EN"
            val sessions = OfflineDemoPackRepository.sessions(isZh = isZh)
            assertEquals(4, sessions.size)

            val liveSession = sessions.first { it.id == WorkbenchFixtures.DEMO_LIVE_QUEUE_SESSION_ID }
            val parsedLiveGoal = RunProgressModels.parseSessionGoalField(liveSession).goal
            assertNotNull("Primary demo session must expose an active sessionGoal ($lang)", parsedLiveGoal)
            assertTrue("Primary demo goal must be long_goal ($lang)", parsedLiveGoal!!.isLongGoal)
            assertTrue("Primary demo goal must be active ($lang)", isServerGoalActive(parsedLiveGoal))

            val liveProgress = OfflineDemoPackRepository.runProgress(liveSession.id, isZh = isZh)
            assertNotNull("Primary demo session must expose RunProgressSnapshot ($lang)", liveProgress)
            assertFalse("Primary demo runProgress.focus must be populated ($lang)", liveProgress!!.focus.isNullOrBlank())
            assertTrue("Expected >= 3 checklist steps on primary demo session ($lang)", liveProgress.steps.size >= 3)
            assertTrue("Expected completed step in primary checklist ($lang)", liveProgress.steps.any { it.isDone })
            assertTrue("Expected in_progress step in primary checklist ($lang)", liveProgress.steps.any { it.isInProgress })
            assertTrue("Expected pending step in primary checklist ($lang)", liveProgress.steps.any { !it.isDone && !it.isInProgress })

            val cardState = resolveGoalTaskCardState(
                sessionId = liveSession.id,
                chatStatus = liveSession.status,
                sessionStatus = liveSession.status,
                runProgress = liveProgress,
                planSteps = emptyList(),
                receiptGroups = emptyList(),
                sessionGoal = parsedLiveGoal
            )
            assertTrue("GoalTaskStatusCard must be active for primary demo session ($lang)", cardState.active)
            assertTrue("GoalTaskStatusCard must show totalSteps >= 3 ($lang)", cardState.totalSteps >= 3)
            assertFalse("GoalTaskStatusCard must show non-blank focus ($lang)", cardState.focusText.isNullOrBlank())

            // Every primary demo session has pastGoals (>= 2) including completed & paused/stopped history where relevant
            sessions.forEach { session ->
                val sessionGoal = RunProgressModels.parseSessionGoalField(session).goal
                val sessionPast = RunProgressModels.parseSessionPastGoalsField(session).pastGoals
                val progress = OfflineDemoPackRepository.runProgress(session.id, isZh = isZh)
                val resolvedPast = resolveGoalInspectorPastGoals(
                    activeGoalMode = isServerGoalActive(sessionGoal),
                    sessionGoal = sessionGoal,
                    runProgress = progress,
                    sessionPastGoals = sessionPast
                )
                assertTrue(
                    "Expected >= 2 pastGoals on ${session.id} ($lang), got ${resolvedPast.size}",
                    resolvedPast.size >= 2
                )
                assertTrue(
                    "Expected at least one completed past goal on ${session.id} ($lang)",
                    resolvedPast.any { it.status.equals("completed", ignoreCase = true) }
                )
                assertTrue(
                    "Expected at least one paused past goal on ${session.id} ($lang)",
                    resolvedPast.any { it.status.equals("paused", ignoreCase = true) }
                )
                resolvedPast.forEach { pg ->
                    assertTrue(pg.title.isNotBlank())
                    assertTrue(pg.detail.isNotBlank())
                    assertCleanDemoText("pastGoal[$lang:${session.id}:${pg.id}]", "${pg.title} ${pg.detail}")
                }
            }

            // Starting a new goal in offline demo produces a clean 3-step checklist
            val newSteps = OfflineDemoShowcaseData.newDemoGoalSteps("Ship release", isZh = isZh)
            assertEquals(3, newSteps.size)
            assertTrue(newSteps.any { it.isDone } && newSteps.any { it.isInProgress })
            newSteps.forEach { assertCleanDemoText("newGoalStep[$lang:${it.id}]", it.title) }
        }
    }

    @Test
    fun offlineDemoSlashCatalogAndInteractiveComposerWorkWithoutNetworkInBothLocales() {
        val noNetworkStore = SlashCommandCatalogStore(
            read = { "" },
            write = { _, _ -> throw AssertionError("Offline demo slash sync must not persist to PocketStore") },
            get = { path, _ -> throw AssertionError("Offline demo slash sync must never perform HTTP GET ($path)") }
        )
        val requiredCommands = setOf("plan", "goal", "review", "compact", "status", "diff", "test", "brainstorm")

        for (isZh in listOf(false, true)) {
            val lang = if (isZh) "ZH" else "EN"
            val sessions = OfflineDemoPackRepository.sessions(isZh = isZh)

            sessions.forEach { session ->
                assertTrue("Demo session ${session.id} must be writable ($lang)", session.writable)

                // Verify sendModes normalize cleanly so composer is NEVER stuck as read-only!
                val parsedModes = WorkbenchModels.parseSendModes(session.raw?.optJSONObject("sendModes"))
                val controls = WorkbenchModels.resolveSendControls(
                    capabilities = session.capabilities,
                    writable = session.writable,
                    online = true,
                    chatStatus = session.status,
                    currentTurnId = session.currentTurnId,
                    liveSteerAvailable = session.status in setOf("running", "streaming"),
                    sendModes = parsedModes
                )
                assertTrue("Demo session ${session.id} must allow queue/write in composer ($lang)", controls.canQueue)

                // Verify SlashCatalogHint is pre-populated as available
                val hint = SlashCatalogHint.read(session.id, session.raw)
                assertNotNull("Expected SlashCatalogHint on ${session.id} ($lang)", hint)
                assertEquals("available", hint!!.availability)

                // Verify SlashCommandCatalogStore offline bypass succeeds with 0 network calls
                val syncOutcome = noNetworkStore.syncWithStatus("demo-ns", hint)
                assertEquals(SlashSyncState.READY, syncOutcome.status.state)
                assertNotNull(syncOutcome.snapshot)
                assertTrue(syncOutcome.snapshot!!.rows.size >= 8)

                // Verify bilingual repository snapshot
                val snapshot = OfflineDemoPackRepository.slashSnapshot(session.id, isZh = isZh)
                val merged = SlashCommand.merged(snapshot.rows)
                assertTrue("Expected >= 8 merged slash commands ($lang)", merged.size >= 8)
                val names = merged.map { it.name.lowercase() }.toSet()
                for (req in requiredCommands) {
                    assertTrue("Missing /$req in offline demo slash catalog ($lang)", req in names)
                }
                assertTrue("Expected local builtin /model ($lang)", "model" in names)
                assertTrue("Expected local builtin /outline ($lang)", "outline" in names)

                // Verify palette categories and fuzzy search work
                val categories = slashAvailableCategories(merged)
                assertTrue(
                    "Expected multiple slash category chips ($lang), got $categories",
                    categories.containsAll(listOf(SlashCategory.ALL, SlashCategory.PLATFORM, SlashCategory.LOCAL, SlashCategory.SKILL, SlashCategory.WORKFLOW, SlashCategory.PROMPT))
                )
                assertTrue("Expected fuzzy match for 'pl' -> /plan ($lang)", slashMatches(merged, "pl").any { it.name == "plan" })
                assertTrue("Expected fuzzy match for 'go' -> /goal ($lang)", slashMatches(merged, "go").any { it.name == "goal" })

                merged.forEach { cmd ->
                    assertTrue("Slash command /${cmd.name} must have non-blank name", cmd.name.isNotBlank())
                    assertFalse("Slash command name must not start with '/' (palette prepends '/')", cmd.name.startsWith("/"))
                    assertTrue("Slash command /${cmd.name} must have non-blank description ($lang)", cmd.description.isNotBlank())
                    assertTrue("Slash command /${cmd.name} must be executable ($lang)", cmd.executable)
                    assertCleanDemoText("slash[$lang:${cmd.name}]", "${cmd.name} ${cmd.description} ${cmd.aliases.joinToString(" ")}")
                }
            }

            // Verify simulated slash replies & metrics/workspaces are non-blank and zero-leak
            for (cmd in requiredCommands) {
                val reply = OfflineDemoPackRepository.slashCommandReply(cmd, "unit test check", isZh = isZh)
                assertTrue("Expected non-blank simulated reply for /$cmd ($lang)", reply.isNotBlank())
                assertCleanDemoText("slashReply[$lang:$cmd]", reply)
            }
            val metrics = OfflineDemoPackRepository.demoMetricsSummary(isZh = isZh)
            assertTrue(metrics.isNotBlank())
            assertCleanDemoText("demoMetrics[$lang]", metrics)
            OfflineDemoPackRepository.demoWorkspaces().forEach { ws ->
                assertTrue(ws.startsWith("~/workspace/"))
                assertCleanDemoText("demoWorkspace[$lang]", ws)
            }
        }
    }

    @Test
    fun offlineDemoShowcaseSourceFileContainsZeroPrivateLeaks() {
        val candidates = listOf(
            File("src/main/kotlin/com/lumi/agentpocket/feature/workbench/OfflineDemoShowcaseData.kt"),
            File("app/src/main/kotlin/com/lumi/agentpocket/feature/workbench/OfflineDemoShowcaseData.kt")
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: error("Could not locate OfflineDemoShowcaseData.kt")
        val bodyWithoutPackage = file.readLines(Charsets.UTF_8)
            .filterNot { it.trim().startsWith("package com.lumi.agentpocket") }
            .joinToString("\n")
        assertCleanDemoText("OfflineDemoShowcaseData.kt", bodyWithoutPackage)
    }
}
