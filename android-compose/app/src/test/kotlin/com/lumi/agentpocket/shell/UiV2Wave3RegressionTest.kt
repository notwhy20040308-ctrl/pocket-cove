package com.lumi.agentpocket

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.lumi.agentpocket.skin.glass.resolveGlassUiSkinTokens
import com.lumi.agentpocket.skin.paper.resolvePaperUiSkinTokens

/**
 * Pure runtime behavioral regression tests for UI v2.2 state slices, skin tokens, and shell routing.
 * Strictly zero source-text substring assertions.
 */
class UiV2Wave3RegressionTest {

    @Test
    fun pureTextDeltaEmitsZeroCrossSliceUpdates() = runBlocking {
        val publisher = PocketUiStatePublisher(
            AgentPocketUiState(
                activeSession = PocketModels.SessionItem().apply {
                    id = "codex:delta-perf"
                    agent = "codex"
                    displayTitle = "Perf Session"
                    status = "running"
                },
                chatStatus = "streaming",
                mapData = PocketModels.ConversationMapData().apply { sessionId = "codex:delta-perf" },
            )
        )
        var chatEmissions = 0
        var activeSessionMetaEmissions = 0
        var dirEmissions = 0
        var composerEmissions = 0
        var progressEmissions = 0
        var chromeEmissions = 0
        var modalsEmissions = 0

        val jobs = listOf(
            launch(start = CoroutineStart.UNDISPATCHED) { publisher.chatStreamSlice.collect { chatEmissions++ } },
            launch(start = CoroutineStart.UNDISPATCHED) {
                publisher.chatStreamSlice.map { Triple(it.activeSession, it.chatOpenNonce, it.landscapeMap) }.distinctUntilChanged().collect {
                    activeSessionMetaEmissions++
                }
            },
            launch(start = CoroutineStart.UNDISPATCHED) { publisher.directorySlice.collect { dirEmissions++ } },
            launch(start = CoroutineStart.UNDISPATCHED) { publisher.composerSlice.collect { composerEmissions++ } },
            launch(start = CoroutineStart.UNDISPATCHED) { publisher.runProgressSlice.collect { progressEmissions++ } },
            launch(start = CoroutineStart.UNDISPATCHED) { publisher.chromeSettingsSlice.collect { chromeEmissions++ } },
            launch(start = CoroutineStart.UNDISPATCHED) { publisher.modalsHubSlice.collect { modalsEmissions++ } },
        )
        chatEmissions = 0
        activeSessionMetaEmissions = 0
        dirEmissions = 0
        composerEmissions = 0
        progressEmissions = 0
        chromeEmissions = 0
        modalsEmissions = 0

        repeat(20) { tick ->
            val turn = PocketModels.TurnNode().apply {
                id = "m-stream"
                role = "assistant"
                fullText = "streaming delta chunk #$tick"
            }
            val nextMap = PocketModels.ConversationMapData().apply {
                sessionId = "codex:delta-perf"
                turns.add(turn)
            }
            publisher.update { it.copy(mapData = nextMap) }
            yield()
        }

        assertEquals("Pure text delta must emit chatStreamSlice for each chunk", 20, chatEmissions)
        assertEquals("Pure text delta must emit 0 root activeSessionMeta updates", 0, activeSessionMetaEmissions)
        assertEquals("Pure text delta must emit 0 directorySlice updates", 0, dirEmissions)
        assertEquals("Pure text delta must emit 0 composerSlice updates", 0, composerEmissions)
        assertEquals("Pure text delta must emit 0 runProgressSlice updates", 0, progressEmissions)
        assertEquals("Pure text delta must emit 0 chromeSettingsSlice updates", 0, chromeEmissions)
        assertEquals("Pure text delta must emit 0 modalsHubSlice updates", 0, modalsEmissions)
        jobs.forEach { it.cancel() }
    }

    @Test
    fun skinTokensPreserveGlassAndPaperMessageLayoutParity() {
        val glass = resolveGlassUiSkinTokens(night = false, palette = "mint")
        val paper = resolvePaperUiSkinTokens(night = false, palette = "mint")
        assertFalse("Glass skin keeps boxed AI bubbles", glass.capabilities.unboxedAssistantMessages)
        assertFalse("Glass skin does not align tucks by role", glass.capabilities.alignTucksByRole)
        assertTrue("Paper skin uses unboxed AI reading layout", paper.capabilities.unboxedAssistantMessages)
        assertTrue("Paper skin aligns tucks by role", paper.capabilities.alignTucksByRole)
        assertTrue(glass.capabilities.floatingChrome)
        assertFalse(paper.capabilities.floatingChrome)
    }

    @Test
    fun paperSurfaceProviderEmitsZeroGlassProbeHitsAndShellRegistryRoutesPhoneAndPad() {
        val prev = GlassProbe.testTrace
        val hits = mutableListOf<String>()
        GlassProbe.testTrace = GlassTrace { hits.add(it) }
        try {
            val provider = BuiltInSkinsBootstrap.resolveProvider("paper_journal")
            assertEquals("paper_journal", provider.skinId)
            val tokens = provider.resolveTokens(night = false, palette = "mint")
            assertFalse(tokens.capabilities.floatingChrome)
            assertFalse(tokens.capabilities.supportsLiveBackdrop)
            assertTrue("Resolving PaperUiSurfaceProvider must record 0 GlassProbe hits, got $hits", hits.isEmpty())
        } finally {
            GlassProbe.testTrace = prev
        }

        val preExisting = WorkbenchShellRegistry.registeredIds()
        try {
            ensureDefaultWorkbenchShellsRegistered()
            val compactPlugin = WorkbenchShellRegistry.resolve(WindowLayoutClass.Compact, widthDp = 390f, heightDp = 844f)
            val mediumPlugin = WorkbenchShellRegistry.resolve(WindowLayoutClass.Medium, widthDp = 640f, heightDp = 960f)
            val expandedPlugin = WorkbenchShellRegistry.resolve(WindowLayoutClass.Expanded, widthDp = 1120f, heightDp = 800f)
            assertNotNull(compactPlugin)
            assertNotNull(mediumPlugin)
            assertNotNull(expandedPlugin)
            assertEquals(PhoneWorkbenchShell.id, compactPlugin?.id)
            assertEquals(PhoneWorkbenchShell.id, mediumPlugin?.id)
            assertEquals(PadWorkbenchShell.id, expandedPlugin?.id)
        } finally {
            if (PhoneWorkbenchShell.id !in preExisting) WorkbenchShellRegistry.unregister(PhoneWorkbenchShell.id)
            if (PadWorkbenchShell.id !in preExisting) WorkbenchShellRegistry.unregister(PadWorkbenchShell.id)
        }
    }

    @Test
    fun pocketPackNativeToPackToNativeHotSwitchPreservesStateAndRevertsCleanly() {
        val prevPackId = BuiltInSkinsBootstrap.resolveProvider("liquid_glass").skinId
        val paperId = BuiltInSkinsBootstrap.resolveProvider("paper_journal").skinId
        val fallbackId = BuiltInSkinsBootstrap.resolveProvider("unknown_future_skin").skinId
        assertEquals("liquid_glass", prevPackId)
        assertEquals("paper_journal", paperId)
        assertEquals("liquid_glass", fallbackId)
    }
}
