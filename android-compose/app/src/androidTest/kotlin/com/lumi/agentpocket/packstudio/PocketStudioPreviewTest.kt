package com.lumi.agentpocket

import android.content.res.Configuration
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.lumi.pocket.theme.ScalarWasm
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import kotlin.math.abs

class PocketStudioPreviewTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun onePackChangesBothPresentationsWithViewportAndInvalidIndexFallsBack() {
        val pack = mutableStateOf(studioPreviewFixture())
        val width = mutableIntStateOf(360)
        compose.setContent { Preview(pack.value, width.intValue) }

        compose.onNodeWithTag("studio-home-cards").assertExists()
        compose.runOnIdle { width.intValue = 620 }
        compose.onNodeWithTag("studio-home-index").assertExists()
        compose.onNodeWithTag("studio-home-cards").assertDoesNotExist()

        selectSample(PocketSlot.Process)
        compose.onNodeWithTag("studio-process-page").assertExists()
        compose.runOnIdle { width.intValue = 360 }
        compose.onNodeWithTag("studio-process-sheet").assertExists()
        compose.onNodeWithTag("studio-process-page").assertDoesNotExist()

        compose.runOnIdle {
            pack.value = studioPreviewFixture(invalidIndex = true, staticHome = "index", staticProcess = "page")
        }
        compose.onNodeWithTag("studio-process-page").assertExists()
        selectSample(PocketSlot.Home)
        compose.onNodeWithTag("studio-home-index").assertExists()
    }

    @Test
    fun wasmReleaseOpensTheSampleProcessOnlyFromTheAssistantMessage() {
        val pack = studioPreviewFixture()
        compose.setContent { Preview(pack, 360) }
        openChat()

        dragMessage("studio-user")
        compose.onNodeWithTag("studio-process-sheet").assertDoesNotExist()
        dragMessage("studio-assistant")
        compose.onNodeWithTag("studio-process-sheet").assertExists()
        compose.onNodeWithText(label(R.string.pocket_studio_sample_step_one)).assertExists()
    }

    @Test
    fun legacyChatKeepsTheDraftAfterOpeningItsProcessSample() {
        compose.setContent { Preview(studioPreviewFixture(), 360) }
        openChat()
        compose.onNodeWithTag("studio-sample-stream").assertDoesNotExist()
        val field = compose.onNodeWithTag("studio-composer-field")
        field.performScrollTo().performClick().performTextInput("Legacy draft")

        compose.onNodeWithText(label(R.string.pocket_studio_sample_view_process)).performScrollTo().performClick()
        compose.onNodeWithTag("studio-process-sheet").assertExists()
        openChat()
        field.performScrollTo().assertTextContains("Legacy draft")
        compose.onNodeWithTag("studio-assistant").assertExists()
    }

    @Test
    fun matteWithNativeDefaultsKeepsPaperStockForGlassIsland() = traceGlass { hits ->
        val pack = mutableStateOf(appearancePack("paper_journal", "matte", "glass_island"))
        compose.setContent { Preview(pack.value, 360) }
        openChat()

        assertBubblePaint(JournalPaper.note(false))
        assertTrue(abs(userWidthRatio() - 1f) < 0.02f)
        val paper = appearancePack("paper_journal", "paper", "glass_island")
        compose.runOnIdle { pack.value = paper }
        assertBubblePaint(JournalPaper.note(false))
        compose.runOnIdle { assertTrue("Paper preview used glass paint: $hits", hits.isEmpty()) }
    }

    @Test
    fun paperMaterialAndPaperNoteKeepTheGlassBaseAndItsNativeGlassPreset() = traceGlass { hits ->
        val pack = mutableStateOf(appearancePack("liquid_glass", "paper", "paper_note"))
        compose.setContent { Preview(pack.value, 360) }
        openChat()

        assertBubblePaint(JournalPaper.note(false))
        assertTrue(abs(userWidthRatio() - 0.86f) < 0.02f)
        compose.runOnIdle {
            assertTrue("Paper-note preset used a glass bubble: $hits", hits.none { "chatBubbleGlass" in it })
        }

        val glassIsland = appearancePack("liquid_glass", "paper", "glass_island")
        compose.runOnIdle { pack.value = glassIsland }
        assertTrue(abs(userWidthRatio() - 0.86f) < 0.02f)
        compose.runOnIdle {
            assertTrue("The glass native preset did not reach chatBubbleGlass: $hits", hits.any { "chatBubbleGlass" in it })
        }
    }

    @Test
    fun messageRecipePaintWinsOverNativeBubbleEvenWithNativeDefaults() = traceGlass { hits ->
        val pack = mutableStateOf(appearancePack("liquid_glass", "matte", "glass_island", namedRecipe = true))
        compose.setContent { Preview(pack.value, 360) }
        openChat()
        assertBubblePaint(Color(0xFFDCEBFF))

        val global = appearancePack("liquid_glass", "matte", "glass_island", nativeDefaults = false)
        compose.runOnIdle { pack.value = global }
        assertBubblePaint(Color(0xFFFAD9E9))
        compose.runOnIdle {
            assertTrue("Native glass was composed on top of a message recipe: $hits", hits.none { "chatBubbleGlass" in it })
        }
    }

    @Test
    fun processOnlyRecipeIsVisibleInPageAndSheetContent() {
        fun processPack(presentation: String) = editedPack("liquid_glass", editTokens = {
            bindSampleFills(PocketSlot.Process to "#FFC02E")
        }) {
            put("process", JSONObject().put("presentation", presentation))
        }
        val pack = mutableStateOf(processPack("page"))
        compose.setContent { Preview(pack.value, 360) }
        val expected = Color(0xFFFFC02E)

        assertTrue(colorDistance(samplePaint("studio-sample-home"), expected) > 0.25f)
        selectSample(PocketSlot.Process)
        compose.onNodeWithTag("studio-process-page").assertIsDisplayed()
        assertPaint("studio-sample-process", expected)

        val sheet = processPack("sheet")
        compose.runOnIdle { pack.value = sheet }
        compose.onNodeWithTag("studio-process-sheet").assertIsDisplayed()
        assertPaint("studio-sample-process", expected)

        selectSample(PocketSlot.Sheet)
        assertTrue(colorDistance(samplePaint("studio-sample-sheet"), expected) > 0.25f)
    }

    @Test
    fun homeCardAndComposerFieldKeepTheirSlotPaintVisible() {
        val pack = editedPack("liquid_glass", editTokens = {
            bindSampleFills(PocketSlot.Home to "#CCEBD7", PocketSlot.Composer to "#DCEBFF")
        }) {
            getJSONObject("home").put("presentation", "cards")
        }
        compose.setContent { Preview(pack, 360) }

        assertPaint("studio-home-cards", Color(0xFFCCEBD7))
        openChat()
        assertPaint("studio-composer-field", Color(0xFFDCEBFF))
    }

    @Test
    fun samplePickerAndInteractionsReachEverySlotBeforeApply() {
        val pack = studioPreviewFixture()
        compose.setContent { Preview(pack, 360) }
        sample(PocketSlot.Home).assertIsDisplayed()

        selectSample(PocketSlot.Search)
        sample(PocketSlot.Search).assertIsDisplayed()
        compose.onNodeWithTag("studio-search-submit").performClick()
        sample(PocketSlot.Results).assertIsDisplayed()
        compose.onNodeWithTag("studio-result-session").performClick()
        sample(PocketSlot.Chat).assertIsDisplayed()
        compose.onNodeWithTag("studio-assistant").assertIsDisplayed()
        sample(PocketSlot.Composer).performScrollTo().assertIsDisplayed()

        selectSample(PocketSlot.Settings)
        sample(PocketSlot.Settings).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.pocket_studio_sample_sheet)).performClick()
        sample(PocketSlot.Sheet).assertIsDisplayed()

        for (slot in listOf(PocketSlot.Results, PocketSlot.Sheet, PocketSlot.Empty, PocketSlot.Loading, PocketSlot.Error)) {
            selectSample(slot)
            sample(slot).assertIsDisplayed()
        }
        compose.onNodeWithText(label(R.string.common_retry)).performClick()
        sample(PocketSlot.Loading).assertIsDisplayed()
        selectSample(PocketSlot.Process)
        sample(PocketSlot.Process).assertIsDisplayed()
    }

    private fun traceGlass(test: (List<String>) -> Unit) {
        val previous = GlassProbe.testTrace
        val hits = mutableListOf<String>()
        GlassProbe.testTrace = GlassTrace { hits.add(it) }
        try {
            test(hits)
        } finally {
            GlassProbe.testTrace = previous
        }
    }

    private fun openChat() {
        selectSample(PocketSlot.Chat)
    }

    private fun selectSample(slot: PocketSlot) {
        compose.onNodeWithTag("studio-sample-picker").performScrollTo().performClick()
        compose.onNodeWithTag("studio-select-${slot.wire}").performScrollTo().performClick()
    }

    private fun sample(slot: PocketSlot) = compose.onNodeWithTag("studio-sample-${slot.wire}")

    private fun userWidthRatio(): Float {
        val user = compose.onNodeWithTag("studio-user").getUnclippedBoundsInRoot()
        val assistant = compose.onNodeWithTag("studio-assistant").getUnclippedBoundsInRoot()
        return (user.right - user.left) / (assistant.right - assistant.left)
    }

    private fun assertBubblePaint(expected: Color) = assertPaint("studio-user", expected)

    private fun assertPaint(tag: String, expected: Color) {
        val actual = samplePaint(tag)
        assertTrue("$tag should show $expected, sampled $actual", colorDistance(actual, expected) < 0.04f)
    }

    private fun samplePaint(tag: String): Color {
        val pixels = compose.onNodeWithTag(tag).performScrollTo().captureToImage().toPixelMap()
        // Center horizontally and above the first line of text, clear of the rounded corners.
        val y = with(compose.density) { 5.dp.roundToPx() }.coerceAtMost(pixels.height - 1)
        return pixels[pixels.width / 2, y]
    }

    private fun colorDistance(a: Color, b: Color) =
        maxOf(abs(a.red - b.red), abs(a.green - b.green), abs(a.blue - b.blue))

    private fun appearancePack(
        baseSkin: String,
        material: String,
        bubble: String,
        nativeDefaults: Boolean = true,
        namedRecipe: Boolean = false
    ): PocketPack = editedPack(baseSkin, editTokens = {
        put("material", material)
        put("nativeDefaults", nativeDefaults)
        getJSONObject("light").put("panelSurface", "#FAD9E9")
        if (namedRecipe) bindSampleFills(PocketSlot.Message to "#DCEBFF")
    }) {
        getJSONObject("chat").put("bubbleStyle", bubble)
    }

    private fun JSONObject.bindSampleFills(vararg fills: Pair<PocketSlot, String>) {
        val materials = JSONObject()
        val surfaces = JSONObject()
        for ((slot, color) in fills) {
            materials.put(slot.wire, JSONObject("""{"base":"flat","layers":[{"type":"fill","color":"$color"}]}"""))
            surfaces.put(slot.wire, slot.wire)
        }
        put("materials", materials)
        put("surfaces", surfaces)
    }

    private fun editedPack(
        baseSkin: String,
        editTokens: JSONObject.() -> Unit,
        editLayouts: JSONObject.() -> Unit
    ): PocketPack {
        val library = AndroidPocketPackLibrary(InstrumentationRegistry.getInstrumentation().targetContext)
        val original = library.builtins().single { it.identity.baseSkin == baseSkin }
        val draft = PocketStudioDraft.copyOf(original, "Studio appearance probe").copy(
            tokens = JSONObject(original.tokens.toString()).apply(editTokens).toString(),
            layouts = JSONObject(original.layouts.toString()).apply(editLayouts).toString()
        )
        return library.inspect(draft.archive())
    }

    @Composable
    private fun Preview(pack: PocketPack, width: Int) {
        val viewport = Configuration(LocalConfiguration.current).apply {
            screenWidthDp = width
            screenHeightDp = 760
        }
        MaterialTheme {
            CompositionLocalProvider(
                LocalConfiguration provides viewport,
                LocalPocketRenderer provides DefaultPocketSurfaceRenderer
            ) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    PocketStudioPreview(pack, night = false, palette = "mint", tokens = rememberAdaptiveSheetTokens(false, "mint"))
                }
            }
        }
    }

    private fun dragMessage(tag: String) {
        compose.onNodeWithTag(tag).performTouchInput {
            val y = height * 0.20f
            swipe(Offset(width * 0.22f, y), Offset(width * 0.72f, y), durationMillis = 220)
        }
    }

    private fun label(id: Int) = InstrumentationRegistry.getInstrumentation().targetContext.getString(id)
}

internal fun studioPreviewFixture(
    invalidIndex: Boolean = false,
    staticHome: String = "cards",
    staticProcess: String = "sheet"
): PocketPack {
    // layout returns width > 480, or the invalid index 2; gesture requests action 1 on UP.
    val layout = if (invalidIndex) listOf(0, 0x41, 2, 0x0b)
        else listOf(0, 0x20, 0, 0x41, 0xe0, 0x03, 0x4a, 0x0b)
    val gesture = listOf(0, 0x20, 2, 0x41, 1, 0x46, 0x41, 16, 0x74, 0x0b)
    fun section(id: Int, bytes: List<Int>) = listOf(id, bytes.size) + bytes
    fun export(name: String, index: Int) = listOf(name.length) + name.map(Char::code) + listOf(0, index)
    val bytes = listOf(0, 97, 115, 109, 1, 0, 0, 0) +
        section(1, listOf(1, 0x60, 4, 0x7f, 0x7f, 0x7f, 0x7f, 1, 0x7f)) +
        section(3, listOf(2, 0, 0)) +
        section(7, listOf(2) + export("layout", 0) + export("gesture", 1)) +
        section(10, listOf(2, layout.size) + layout + listOf(gesture.size) + gesture)
    return PocketPack(
        PackIdentity("studio-probe", "Studio probe", "1.0.0", "liquid_glass"),
        "studio-$invalidIndex-$staticHome-$staticProcess", PackOrigin.Personal, JSONObject(),
        JSONObject(
            """{"material":"matte","nativeDefaults":true,"materials":{"sample":{"base":"flat","wasm":true,"layers":[]}},"surfaces":{"message":"sample"}}"""
        ),
        JSONObject("""{"home":{"presentation":"$staticHome"},"process":{"presentation":"$staticProcess"}}"""),
        emptyMap(), ScalarWasm.load(bytes.map(Int::toByte).toByteArray()), ByteArray(0)
    )
}
