package com.lumi.agentpocket

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.min
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class StreamProcessOpticsInteractionTest {
    @get:Rule val compose = createComposeRule()

    @Test fun glassSurveyProcessControls() = exercise(paper = false)
    @Test fun paperSurveyProcessControls() = exercise(paper = true)

    private fun exercise(paper: Boolean) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val skin = if (paper) "paper" else "glass"
        val surfaces = if (paper) JournalChatSurfaces else GlassChatSurfaces
        val (registry, original) = productionSurveyFixture()
        val (_, withTopPill) = productionSurveyFixture(withSecondProcessUpdate = true)
        val library = AndroidPocketPackLibrary(context)
        val base = library.builtins().single { it.identity.baseSkin == if (paper) "paper_journal" else "liquid_glass" }
        val forms = listOf(StreamPolicy.Form.TERMINAL, StreamPolicy.Form.BUBBLES, StreamPolicy.Form.JOURNAL, StreamPolicy.Form.READER)
        val packs = forms.associateWith { form ->
            library.inspect(PocketStudioDraft.copyOf(base, "Survey").copy(streamPolicy = StreamPolicy(form = form)).archive())
        }
        var pack by mutableStateOf(packs.getValue(forms.first()))
        var night by mutableStateOf(false)
        var topPillScene by mutableStateOf(false)
        val glassHits = CopyOnWriteArrayList<String>()
        val oldTrace = GlassProbe.testTrace
        val readings = JSONArray()
        val failures = mutableListOf<String>()
        if (paper) GlassProbe.testTrace = GlassTrace { glassHits.add(it) }
        try {
            compose.setContent {
                CompositionLocalProvider(
                    LocalChatPlatformRegistry provides registry,
                    LocalPocketPack provides pack,
                    LocalPocketRenderer provides DefaultPocketSurfaceRenderer,
                    LocalChatSurfaces provides surfaces,
                    LocalPaperJournal provides paper,
                    LocalReduceMotion provides true,
                ) {
                    key(topPillScene) {
                        val continuity = remember { ChatContinuity() }
                        val source = if (topPillScene) withTopPill else original
                        val state = remember(source, night) { source.copy(nightMode = night).chatProjection() }
                        AgentPocketTheme(night) { NativeChatScreen(state, streamResources, continuity, { true }, paper) }
                    }
                }
            }
            val expandedOne = context.getString(R.string.chat_process_collapse_desc, 1)
            val collapsedOne = context.getString(R.string.chat_process_expand_desc, 1)
            val collapsedTwo = context.getString(R.string.chat_process_expand_desc, 2)
            val topDesc = context.getString(R.string.chat_process_collapse_expanded_desc)
            for (showTop in listOf(false, true)) {
                compose.runOnIdle { topPillScene = showTop }
                for (dark in listOf(false, true)) for (form in forms) {
                    compose.runOnIdle { pack = packs.getValue(form); night = dark }
                    val mode = if (dark) "night" else "day"
                    val prefix = "process-optics-$skin-$mode-${form.name.lowercase()}"
                    if (showTop) {
                        reveal(collapsedTwo).performClick()
                        reveal(topDesc)
                        collect(context, "$prefix-top-pill-expanded", topDesc, up = true, top = true, readings, failures)
                        control(topDesc).performClick()
                        reveal(collapsedTwo)
                        control(topDesc).assertDoesNotExist()
                    } else {
                        // Same survey transcript and anchor as the review's terminal screenshot.
                        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Due north.", substring = true))
                        reveal(collapsedOne)
                        collect(context, "$prefix-toggle-collapsed", collapsedOne, up = false, top = false, readings, failures)
                        control(collapsedOne).performClick()
                        reveal(expandedOne)
                        collect(context, "$prefix-toggle-expanded", expandedOne, up = true, top = false, readings, failures)
                        control(expandedOne).performClick()
                        reveal(collapsedOne)
                    }
                }
            }
            assertTrue(failures.joinToString("\n"), failures.isEmpty())
            if (paper) assertTrue(glassHits.toString(), glassHits.isEmpty())
        } finally {
            GlassProbe.testTrace = oldTrace
            val report = JSONObject().put("skin", skin).put("frames", readings)
                .put("glassProbeHits", JSONArray(glassHits)).put("contrastFailures", JSONArray(failures))
            context.openFileOutput("process-optics-$skin.json", 0).bufferedWriter().use { it.write(report.toString(2)) }
        }
    }

    private fun control(description: String) = compose.onNodeWithContentDescription(description)

    private fun reveal(description: String): SemanticsNodeInteraction {
        val list = compose.onNode(hasScrollToIndexAction())
        val control = control(description)
        list.performScrollToNode(hasContentDescription(description))
        compose.mainClock.advanceTimeBy(400)
        compose.waitForIdle()
        val root = compose.onRoot().fetchSemanticsNode().boundsInRoot
        val center = control.fetchSemanticsNode().boundsInRoot.center.y
        val relativeY = (center - root.top) / root.height
        if (relativeY !in 0.19f..0.70f) {
            val shift = (root.top + root.height * 0.45f - center).coerceIn(-root.height * 0.35f, root.height * 0.35f)
            list.performTouchInput {
                val start = Offset(width * 0.65f, height * 0.48f)
                swipe(start, start + Offset(0f, shift), durationMillis = 420)
            }
            compose.mainClock.advanceTimeBy(400)
            compose.waitForIdle()
        }
        return control.assertIsDisplayed()
    }

    private fun part(tag: String, description: String) =
        compose.onNode(hasTestTag(tag) and hasAnyAncestor(hasContentDescription(description)), useUnmergedTree = true)
            .assertIsDisplayed()

    private fun collect(
        context: Context, name: String, description: String, up: Boolean, top: Boolean,
        readings: JSONArray, failures: MutableList<String>,
    ) {
        val arrow = part(if (top) ProcessControlTags.PillArrow else ProcessControlTags.ToggleArrow, description)
        val title = part(if (top) ProcessControlTags.PillTitle else ProcessControlTags.ToggleTitle, description)
        val count = part(if (top) ProcessControlTags.PillCount else ProcessControlTags.ToggleCount, description)
        val arrowBounds = arrow.fetchSemanticsNode().boundsInRoot
        val titleBounds = textBounds(title)
        val countBounds = textBounds(count)
        val root = compose.onRoot()
        val origin = root.fetchSemanticsNode().boundsInRoot.topLeft
        val arrowRegion = arrowBounds.translate(-origin)
        val titleRegion = titleBounds.translate(-origin)
        val countRegion = countBounds.translate(-origin)
        val png = "$name.png"
        val frame = root.captureToImage().asAndroidBitmap()
        try {
            context.openFileOutput(png, 0).use { check(frame.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            val samples = arrowPixels(frame, arrowRegion, up) +
                textPixels(frame, titleRegion, "title", minimum = 7.0) +
                textPixels(frame, countRegion, "count", minimum = 4.5)
            for (sample in samples) if (sample.ratio < sample.minimum) {
                failures += "$png ${sample.part}: ${sample.ratio} < ${sample.minimum}"
            }
            readings.put(JSONObject().put("png", png).put("control", description)
                .put("arrowDirection", if (up) "up" else "down")
                .put("width", frame.width).put("height", frame.height)
                .put("arrowBounds", arrowRegion.json()).put("titleBounds", titleRegion.json())
                .put("countBounds", countRegion.json())
                .put("samples", JSONArray(samples.map { it.json() })))
        } finally {
            frame.recycle()
        }
    }

    private fun Rect.json() = JSONObject().put("left", left.toDouble()).put("top", top.toDouble())
        .put("right", right.toDouble()).put("bottom", bottom.toDouble())

    private fun textBounds(node: SemanticsNodeInteraction): Rect {
        val bounds = node.fetchSemanticsNode().boundsInRoot
        val layouts = mutableListOf<TextLayoutResult>()
        node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        val layout = layouts.single()
        return Rect(bounds.left + layout.getLineLeft(0), bounds.top,
            min(bounds.right, bounds.left + layout.getLineRight(0)), bounds.bottom)
    }

    private fun arrowPixels(bitmap: Bitmap, bounds: Rect, up: Boolean): List<PixelContrast> {
        // KeyboardArrowDown uses a 24-unit viewport. Between each tip and the point, the
        // two faces of each stroke lie at y = min(x,24-x) + 1.18 and + 4. The tagged
        // rectangle contains only the icon; sample both legs away from the tip and joint.
        fun screenY(value: Float) = bounds.top + (if (up) 24f - value else value) * bounds.height / 24f
        return listOf("arrow-left" to (8.2f..10.6f), "arrow-right" to (13.4f..15.8f)).map { (part, leg) ->
            val columns = (ceil(bounds.left).toInt() until floor(bounds.right).toInt()).mapNotNull { x ->
                val vectorX = (x + 0.5f - bounds.left) * 24f / bounds.width
                if (vectorX !in leg) return@mapNotNull null
                val mirrored = min(vectorX, 24f - vectorX)
                val centerY = screenY(mirrored + 2.59f)
                Triple(x, mirrored, centerY)
            }
            val (x, mirrored, coreY) = columns.minBy { (_, _, y) -> abs(y - floor(y) - 0.5f) }
            val faces = listOf(screenY(mirrored + 1.18f), screenY(mirrored + 4f))
            val core = bitmap.pixel(x, floor(coreY).toInt())
            listOf(floor(faces.min() - 1f).toInt(), ceil(faces.max() + 0.5f).toInt())
                .map { y -> PixelContrast(part, core, bitmap.pixel(x, y), minimum = 7.0) }
                .minBy { it.ratio }
        }
    }

    private fun textPixels(bitmap: Bitmap, bounds: Rect, part: String, minimum: Double): PixelContrast {
        // Use the measured line width, excluding any trailing weight slot, border, and adjacent icon.
        val samples = (ceil(bounds.left).toInt() until floor(bounds.right).toInt()).flatMap { x ->
            val adjacent = bitmap.pixel(x, ceil(bounds.bottom).toInt())
            (ceil(bounds.top).toInt() until floor(bounds.bottom).toInt()).map { y ->
                PixelContrast(part, bitmap.pixel(x, y), adjacent, minimum)
            }
        }
        return samples.groupBy { it.ink.argb }.values.filter { it.size >= 3 }
            .map { sameInk -> sameInk.maxBy { it.ratio } }.maxBy { it.ratio }
    }

    private fun Bitmap.pixel(x: Int, y: Int): Pixel {
        require(x in 0 until width && y in 0 until height) { "Sample ($x,$y) is outside ${width}x$height" }
        return Pixel(x, y, getPixel(x, y))
    }

    private data class Pixel(val x: Int, val y: Int, val argb: Int) {
        fun json() = JSONObject().put("x", x).put("y", y).put("argb", "#%08X".format(argb))
    }

    private data class PixelContrast(val part: String, val ink: Pixel, val background: Pixel, val minimum: Double) {
        val ratio get() = ContrastGuard.contrastRatio(ink.argb, background.argb)
        fun json() = JSONObject().put("part", part).put("ink", ink.json()).put("background", background.json())
            .put("ratio", ratio).put("minimum", minimum)
    }
}
