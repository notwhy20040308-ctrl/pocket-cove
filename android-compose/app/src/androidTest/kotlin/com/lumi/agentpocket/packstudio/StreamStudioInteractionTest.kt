package com.lumi.agentpocket

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontFamily
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import kotlin.math.abs

class StreamStudioInteractionTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun editingInStudioChangesTheActualPaperStreamSpacingWithNoGlassCalls() {
        val library = AndroidPocketPackLibrary(InstrumentationRegistry.getInstrumentation().targetContext)
        val builtin = library.builtins().single { it.identity.baseSkin == "paper_journal" }
        val studio = PocketPackController(library).apply { preview(builtin) }
        val hits = mutableListOf<String>()
        val previous = GlassProbe.testTrace
        GlassProbe.testTrace = GlassTrace { hits.add(it) }
        try {
            compose.setContent {
                MaterialTheme {
                    CompositionLocalProvider(
                        LocalPocketRenderer provides DefaultPocketSurfaceRenderer,
                        LocalPaperJournal provides true,
                        LocalChatSurfaces provides JournalChatSurfaces,
                        LocalReduceMotion provides true
                    ) {
                        PocketPackStudioPanel(studio, night = false, palette = "mint", activeSkinId = builtin.identity.baseSkin) {}
                    }
                }
            }

            compose.onNodeWithText(label(R.string.pocket_studio_edit)).performClick()
            setOption("density", "comfortable")
            updatePreview()
            val comfortable = gapBetweenHostMessages()

            compose.onNodeWithText(label(R.string.pocket_studio_edit_again)).performClick()
            setOption("density", "compact")
            updatePreview()
            val compact = gapBetweenHostMessages()

            compose.runOnIdle {
                assertEquals(StreamPolicy.Density.COMPACT, studio.candidate?.streamPolicy?.density)
                assertTrue("Comfortable spacing ${comfortable}dp, compact spacing ${compact}dp", comfortable > compact)
                assertTrue("Paper preview used glass: $hits", hits.isEmpty())
            }
        } finally {
            GlassProbe.testTrace = previous
        }
    }

    @Test
    fun reducedMotionKeepsTheFullHostReplyAndRemovesReplay() {
        val library = AndroidPocketPackLibrary(InstrumentationRegistry.getInstrumentation().targetContext)
        val original = library.builtins().single { it.identity.baseSkin == "liquid_glass" }
        val pack = library.inspect(
            PocketStudioDraft.copyOf(original, "Flow test").copy(
                streamPolicy = StreamPolicy(rhythm = StreamPolicy.Rhythm.FADE)
            ).archive()
        )
        val reduced = mutableStateOf(false)
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(
                    LocalPocketRenderer provides DefaultPocketSurfaceRenderer,
                    LocalReduceMotion provides reduced.value
                ) {
                    PocketStudioPreview(pack, night = false, palette = "mint", tokens = rememberAdaptiveSheetTokens(false, "mint"))
                }
            }
        }
        compose.onNodeWithTag("studio-stream-replay").performClick().assertIsNotEnabled()
        compose.runOnIdle { reduced.value = true }
        compose.onNodeWithTag("studio-stream-replay").assertDoesNotExist()
        compose.onNodeWithText(label(R.string.studio_stream_sample_reply_tail), substring = true).assertExists()
    }

    @Test
    fun terminalChatAndMessageSamplesShareTheGlassHost() =
        compareDeclaredSamples("liquid_glass", StreamPolicy.Form.TERMINAL, FontFamily.Monospace)

    @Test
    fun readerChatAndMessageSamplesShareThePaperHost() =
        compareDeclaredSamples("paper_journal", StreamPolicy.Form.READER, FontFamily.Serif)

    private fun compareDeclaredSamples(skin: String, form: StreamPolicy.Form, font: FontFamily) {
        val library = AndroidPocketPackLibrary(InstrumentationRegistry.getInstrumentation().targetContext)
        val original = library.builtins().single { it.identity.baseSkin == skin }
        val policy = StreamPolicy(
            form = form,
            density = StreamPolicy.Density.COMPACT,
            process = StreamPolicy.Process.DETAIL,
            grouping = StreamPolicy.Grouping.SEPARATE,
            metadata = StreamPolicy.Metadata.LEADING,
            actions = StreamPolicy.Actions.HEADER,
            rhythm = StreamPolicy.Rhythm.INSTANT
        )
        val pack = library.inspect(PocketStudioDraft.copyOf(original, "Shared samples").copy(streamPolicy = policy).archive())
        val paper = skin == "paper_journal"
        val processLabel = label(if (paper) R.string.chat_paper_process_chevron else R.string.chat_turn_process_chevron)
        val previous = GlassProbe.testTrace
        val hits = mutableListOf<String>()
        GlassProbe.testTrace = GlassTrace { hits.add(it) }
        try {
            compose.setContent {
                MaterialTheme {
                    CompositionLocalProvider(
                        LocalPocketRenderer provides DefaultPocketSurfaceRenderer,
                        LocalPaperJournal provides paper,
                        LocalReduceMotion provides true
                    ) {
                        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                            PocketStudioPreview(pack, night = false, palette = "mint", tokens = rememberAdaptiveSheetTokens(false, "mint"))
                        }
                    }
                }
            }
            selectSample(PocketSlot.Chat)
            compose.onNodeWithTag("studio-sample-chat").assertExists()
            val chat = inspectReplyLayout(processLabel, font)
            val field = compose.onNodeWithTag("studio-composer-field")
            field.performScrollTo().performClick().performTextInput("Draft kept through samples")
            field.assertIsFocused()

            selectSample(PocketSlot.Message)
            compose.onNodeWithTag("studio-sample-message").assertExists()
            field.assertIsFocused().assertTextContains("Draft kept through samples")
            val flow = inspectReplyLayout(processLabel, font)
            assertEquals(chat, flow)

            for (slot in listOf(PocketSlot.Message, PocketSlot.Chat)) {
                selectSample(slot)
                compose.onNode(hasText(processLabel) and hasTestTag("stream-process-studio-stream:studio-stream-3")).performScrollTo().performClick()
                compose.onNodeWithText(label(R.string.chat_paper_turn_process_title)).assertExists()
                compose.onNodeWithContentDescription(label(R.string.common_close_panel)).performClick()
                field.performScrollTo().assertTextContains("Draft kept through samples")
            }
            compose.onNodeWithText(label(R.string.pocket_studio_sample_send)).performScrollTo().performClick()
            val viewport = compose.onNode(hasScrollAction() and hasAnyAncestor(hasTestTag("studio-sample-stream")))
            viewport.performScrollToNode(hasText("Draft kept through samples"))
            compose.onNodeWithText("Draft kept through samples", useUnmergedTree = true).assertExists()
            if (paper) compose.runOnIdle { assertTrue("Paper preview used glass: $hits", hits.isEmpty()) }
        } finally {
            GlassProbe.testTrace = previous
        }
    }

    private fun inspectReplyLayout(processLabel: String, font: FontFamily): List<Float> {
        compose.onNodeWithTag("studio-sample-stream").performScrollTo()
        val reply = compose.onNodeWithText(label(R.string.pocket_studio_sample_reply), substring = true, useUnmergedTree = true)
        val layouts = mutableListOf<TextLayoutResult>()
        reply.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertEquals(font, layouts.single().layoutInput.style.fontFamily)
        val body = reply.getUnclippedBoundsInRoot()
        val meta = compose.onNodeWithText(PocketModels.shortTime("2026-01-10T10:03:00"), useUnmergedTree = true)
            .getUnclippedBoundsInRoot()
        val process = compose.onNode(hasText(processLabel) and hasTestTag("stream-process-studio-stream:studio-stream-3")).getUnclippedBoundsInRoot()
        assertTrue("Reply details should lead the body", meta.top < body.top)
        assertTrue("The host process action should be in the reply header", process.top < body.top)
        val menus = compose.onAllNodesWithContentDescription(label(R.string.stream_message_more_actions))
        val processCenter = (process.top + process.bottom) / 2f
        val centers = menus.fetchSemanticsNodes().indices.map { index ->
            val bounds = menus[index].getUnclippedBoundsInRoot()
            (bounds.top + bounds.bottom) / 2f
        }
        assertTrue("Reply menu centers $centers must align with the process action at $processCenter",
            centers.any { abs((it - processCenter).value) <= 1f })
        return listOf(
            (body.right - body.left).value, (body.bottom - body.top).value,
            (body.top - meta.top).value, (body.top - process.top).value
        )
    }

    private fun selectSample(slot: PocketSlot) {
        compose.onNodeWithTag("studio-sample-picker").performScrollTo().performClick()
        compose.onNodeWithTag("studio-select-${slot.wire}").performScrollTo().performClick()
    }

    private fun setOption(field: String, value: String) {
        compose.onNodeWithTag("studio-stream-field-$field").performScrollTo().performClick()
        compose.onNodeWithTag("studio-stream-option-$field-$value").performScrollTo().performClick()
    }

    private fun updatePreview() {
        compose.onNodeWithText(label(R.string.pocket_studio_refresh_preview)).performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasTestTag("studio-sample-stream")).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun gapBetweenHostMessages(): Float {
        val question = compose.onNodeWithText(label(R.string.pocket_studio_sample_user), substring = true, useUnmergedTree = true)
            .getUnclippedBoundsInRoot()
        val reply = compose.onNodeWithText(label(R.string.pocket_studio_sample_reply), substring = true, useUnmergedTree = true)
            .getUnclippedBoundsInRoot()
        return (reply.top - question.bottom).value
    }

    private fun label(id: Int) = InstrumentationRegistry.getInstrumentation().targetContext.getString(id)
}
