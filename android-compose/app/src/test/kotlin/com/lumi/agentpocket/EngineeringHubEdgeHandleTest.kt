package com.lumi.agentpocket

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression suite for P-1RZ Item #2 (OSS Engineering Hub edge handle visibility & usability):
 * 1. Pocket Cove (low versionCodes 1..6) and AgentPocket (249+) both enable built-in Project Ideas host.
 * 2. When Engineering Hub is enabled, a fresh install (per-project preference == null) shows the edge
 *    handle by default, respects explicit per-project hide (false), and hides completely when Hub is off.
 * 3. Fresh OSS gateways with empty hub data or unassigned/default sessions gracefully fall back to the
 *    default hub project key without crashes or broken labels.
 * 4. Dual-skin mounting (Liquid Glass + Paper Journal) stays free of GlassProbe leaks and redlines.
 */
class EngineeringHubEdgeHandleTest {

    private fun createPrefs(backing: MutableMap<String, String> = mutableMapOf()): IdeaPanelPreferences =
        IdeaPanelPreferences(
            read = { key, fallback -> backing[key] ?: fallback },
            write = { key, value -> backing[key] = value },
        )

    private fun createHost(
        prefs: IdeaPanelPreferences = createPrefs(),
        hub: BacklogModels.ProjectHubState = BacklogModels.ProjectHubState(),
        projectNames: Map<String, String> = emptyMap(),
    ): ProjectIdeasHost = ProjectIdeasHost(
        continuity = ChatContinuity(),
        hub = hub,
        prefs = prefs,
        projectNames = projectNames,
        refresh = {},
        openFullHub = { _, _ -> },
    )

    @Test
    fun pocketCoveAndAgentPocketVersionCodesBothEnableBuiltInProjectIdeas() {
        val pocketCoveVersions = listOf(1L, 2L, 5L, 6L)
        val mainlineVersions = listOf(186L, 187L, 249L)

        for (channel in ReleaseChannel.entries) {
            for (vc in pocketCoveVersions + mainlineVersions) {
                assertTrue(
                    "supportsBuiltInProjectIdeas must be true for $channel versionCode=$vc",
                    supportsBuiltInProjectIdeas(channel, vc),
                )
            }
            assertTrue(supportsBuiltInProjectIdeas(channel, 0L))
            assertFalse(supportsBuiltInProjectIdeas(channel, -1L))
        }
    }

    @Test
    fun freshInstallDefaultsHandleVisibleWhenHubEnabledAndRespectsExplicitHide() {
        val backing = mutableMapOf<String, String>()
        val prefs = createPrefs(backing)
        val host = createHost(
            prefs = prefs,
            projectNames = mapOf("workspace-demo" to "Demo App"),
        )

        // Fresh install: preference is null -> visible when Engineering Hub is ON, hidden when OFF
        assertNull(prefs.preference("demo-app"))
        assertNull(host.handlePreference("workspace-demo", "Demo App"))
        assertTrue(prefs.isEnabled("demo-app"))
        assertTrue(
            resolveEdgeHandleVisible(
                hubEnabled = true,
                projectPreference = host.handlePreference("workspace-demo", "Demo App"),
            ),
        )
        assertFalse(
            resolveEdgeHandleVisible(
                hubEnabled = false,
                projectPreference = host.handlePreference("workspace-demo", "Demo App"),
            ),
        )

        // Explicit hide -> hidden even while Engineering Hub is ON
        val prefKey = host.preferenceProjectKey("workspace-demo", "Demo App")
        prefs.setEnabled(prefKey, false)
        assertEquals(false, host.handlePreference("workspace-demo", "Demo App"))
        assertFalse(prefs.isEnabled(prefKey))
        assertFalse(
            resolveEdgeHandleVisible(
                hubEnabled = true,
                projectPreference = host.handlePreference("workspace-demo", "Demo App"),
            ),
        )

        // Re-enable -> visible when Hub ON, still hidden when Hub OFF
        prefs.setEnabled(prefKey, true)
        assertEquals(true, host.handlePreference("workspace-demo", "Demo App"))
        assertTrue(prefs.isEnabled(prefKey))
        assertTrue(
            resolveEdgeHandleVisible(
                hubEnabled = true,
                projectPreference = host.handlePreference("workspace-demo", "Demo App"),
            ),
        )
        assertFalse(
            resolveEdgeHandleVisible(
                hubEnabled = false,
                projectPreference = host.handlePreference("workspace-demo", "Demo App"),
            ),
        )
    }

    @Test
    fun emptyHubAndUnassignedOrDefaultSessionResolveFallbackChoicesAndToggleCleanly() {
        val prefs = createPrefs()
        val host = createHost(
            prefs = prefs,
            hub = BacklogModels.ProjectHubState(),
            projectNames = emptyMap(),
        )

        for ((rawProjectId, rawProjectName) in listOf(
            "" to "",
            "default" to "Default",
            "general" to "",
        )) {
            assertNull(host.key(rawProjectId, rawProjectName))
            assertEquals(DEFAULT_HUB_PROJECT_KEY, host.preferenceProjectKey(rawProjectId, rawProjectName))
            assertTrue(host.choices(rawProjectId, rawProjectName).isEmpty())

            val resolved = resolveDrawerChoicesWithFallback(
                choices = host.choices(rawProjectId, rawProjectName),
                fallbackLabel = "Engineering Hub",
            )
            assertEquals(mapOf(DEFAULT_HUB_PROJECT_KEY to "Engineering Hub"), resolved)
            assertTrue(
                shouldShowProjectIdeasEdge(
                    hasChoices = resolved.isNotEmpty(),
                    hasPendingApproval = false,
                    hasOpenedAttachment = false,
                    hasOpenedRichMedia = false,
                    hasProcessTurn = false,
                    pureReadingMode = false,
                    useMapMode = false,
                    hubEnabled = true,
                ),
            )
            assertFalse(
                shouldShowProjectIdeasEdge(
                    hasChoices = resolved.isNotEmpty(),
                    hasPendingApproval = false,
                    hasOpenedAttachment = false,
                    hasOpenedRichMedia = false,
                    hasProcessTurn = false,
                    pureReadingMode = false,
                    useMapMode = false,
                    hubEnabled = false,
                ),
            )
            assertEquals(
                DEFAULT_HUB_PROJECT_KEY,
                prefs.recentProjects("session-1").restoreDrawerProject(resolved.keys, resolved.keys.first()),
            )
            assertTrue(
                resolveEdgeHandleVisible(
                    hubEnabled = true,
                    projectPreference = host.handlePreference(rawProjectId, rawProjectName),
                ),
            )
        }

        // Hiding the fallback key hides unassigned/default sessions; re-enabling restores them
        prefs.setEnabled(DEFAULT_HUB_PROJECT_KEY, false)
        assertFalse(
            resolveEdgeHandleVisible(
                hubEnabled = true,
                projectPreference = host.handlePreference("", ""),
            ),
        )
        assertFalse(
            resolveEdgeHandleVisible(
                hubEnabled = true,
                projectPreference = host.handlePreference("default", "Default"),
            ),
        )
        prefs.setEnabled(DEFAULT_HUB_PROJECT_KEY, true)
        assertTrue(
            resolveEdgeHandleVisible(
                hubEnabled = true,
                projectPreference = host.handlePreference("", ""),
            ),
        )

        // Blank fallback label never produces an empty display label
        assertEquals(
            mapOf(DEFAULT_HUB_PROJECT_KEY to DEFAULT_HUB_PROJECT_KEY),
            resolveDrawerChoicesWithFallback(emptyMap(), "   "),
        )

        // Existing real choices are preserved without injecting fallback key
        val realChoices = mapOf("sample-project" to "Sample Project")
        assertEquals(realChoices, resolveDrawerChoicesWithFallback(realChoices, "Engineering Hub"))
    }

    @Test
    fun bothSkinsMountEdgeHandleCleanlyWithZeroPaperGlassProbeHitsAndZeroRedlines() {
        val kotlinRoot = File("src/main/kotlin/com/lumi/agentpocket")
        val archipelagoSrc = File(kotlinRoot, "feature/map/ArchipelagoChatScreen.kt").readText(Charsets.UTF_8)
        val journalSrc = File(kotlinRoot, "feature/journal/JournalChatScreen.kt").readText(Charsets.UTF_8)
        assertTrue("Liquid Glass chat must mount ProjectIdeasEdge", archipelagoSrc.contains("ProjectIdeasEdge("))
        assertTrue("Paper Journal chat must mount ProjectIdeasEdge", journalSrc.contains("ProjectIdeasEdge("))

        // Paper mode handle & caustic specs emit strictly 0 GlassProbe hits
        val hits = mutableListOf<String>()
        val prev = GlassProbe.testTrace
        try {
            GlassProbe.testTrace = GlassTrace { hits.add(it) }
            for (night in listOf(false, true)) {
                for (palette in listOf("mint", "sky", "cream")) {
                    val paperEar = resolveEdgeHandleVisualSpec(night = night, palette = palette, paper = true)
                    assertNull("Paper handle must not bind any GlassMaterialTier", paperEar.glassTier)
                    resolveEdgeCausticStageVisualSpec(night = night, palette = palette, paper = true)
                    resolveEdgeHandleDraftBeadVisualSpec(night = night, palette = palette, paper = true)
                    resolveQuickNoteCardCornerSpec(leftSide = false, paper = true)
                    resolveQuickNoteCardCornerSpec(leftSide = true, paper = true)
                }
            }
            assertTrue("Paper edge handle paths must trigger 0 GlassProbe hits, got $hits", hits.isEmpty())
        } finally {
            GlassProbe.testTrace = prev
        }

        val forbiddenSkinToken = "LocalPaperJournal" + ".current"
        val emojiPattern = Regex("[\\uD83C-\\uDBFF][\\uDC00-\\uDFFF]")
        for (rel in listOf(
            "feature/workbench/ideas/ProjectIdeasHost.kt",
            "feature/workbench/ideas/ProjectIdeasEdge.kt",
            "feature/workbench/ideas/HubDrawerControls.kt",
        )) {
            val raw = File(kotlinRoot, rel).readText(Charsets.UTF_8)
            assertFalse("$rel must not contain surfaceVariant", raw.contains("surfaceVariant"))
            assertFalse("$rel must not contain $forbiddenSkinToken", raw.contains(forbiddenSkinToken))
            assertFalse("$rel must not contain emoji", emojiPattern.containsMatchIn(raw))
        }
    }
}
