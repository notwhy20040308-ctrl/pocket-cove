package com.lumi.agentpocket

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.toArgb
import com.lumi.pocket.theme.ScalarWasm
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.Base64

class PocketMaterialRecipeTest {
    @Test
    fun namedLayersFollowSlotAndDayNightPaletteWithRgbaAlpha() {
        val tokens = JSONObject(
            """
            {
              "material":"glass", "radiusDp":12, "motion":"crisp_snap",
              "light":{"accent":"#33669980"},
              "dark":{"accent":"#AADDFF"},
              "surfaces":{"home":"cover"},
              "materials":{"cover":{"base":"flat","wasm":true,"layers":[
                {"type":"fill","color":"accent","opacity":0.5},
                {"type":"gradient","from":"#ABCDEF","to":"accent"},
                {"type":"grain","color":"accent","opacity":0.3},
                {"type":"rim","color":"#010203"},
                {"type":"texture","asset":"assets/paper.webp","opacity":0.4},
                {"type":"future"},{"type":"fill","color":"missing"},
                {"type":"texture","asset":"assets/missing.webp"}
              ]}}
            }
            """.trimIndent()
        )
        val pack = pack(tokens, module = probeModule())
        val day = pack.materialRecipe(PocketSlot.Home, dark = false)!!
        val night = pack.materialRecipe(PocketSlot.Home, dark = true)!!
        assertEquals(PocketMaterialBase.Flat, day.base)
        assertEquals(12f, day.radiusDp!!, 0f)
        assertTrue(day.snapMotion)
        assertTrue(day.wasm)
        assertEquals(5, day.layers.size)
        assertEquals(0x40336699, (day.layers[0] as PocketMaterialLayer.Fill).color.toArgb())
        assertEquals(0x80AADDFF.toInt(), (night.layers[0] as PocketMaterialLayer.Fill).color.toArgb())
        assertEquals(0xFFABCDEF.toInt(), (day.layers[1] as PocketMaterialLayer.Gradient).from.toArgb())
        assertEquals(0.3f, (day.layers[2] as PocketMaterialLayer.Grain).opacity, 0f)
        assertEquals(0xFF010203.toInt(), (day.layers[3] as PocketMaterialLayer.Rim).color.toArgb())
        assertEquals(PocketMaterialLayer.Texture("assets/paper.webp", 0.4f), day.layers[4])
        val composer = pack.materialRecipe(PocketSlot.Composer, dark = false)!!
        assertEquals(PocketMaterialBase.Glass, composer.base)
        assertFalse(composer.wasm)
        assertTrue(composer.layers.isEmpty())
    }

    @Test
    fun builtinFallbackAndPaperGlassIsolationUseNativeBases() {
        val tokens = JSONObject("""{"material":"glass","surfaces":{"sheet":"unknown"}}""")
        assertNull(pack(tokens, PackOrigin.Builtin).materialRecipe(PocketSlot.Sheet, true))
        val inherited = JSONObject(tokens.toString()).put("nativeDefaults", true)
        assertNull(pack(inherited).materialRecipe(PocketSlot.Sheet, true))
        assertEquals(PocketMaterialBase.Glass, pack(tokens).materialRecipe(PocketSlot.Sheet, true)?.base)
        val paper = pack(tokens, skin = "paper_journal")
        assertEquals(PocketMaterialBase.Paper, paper.materialRecipe(PocketSlot.Sheet, true)?.base)
        val named = JSONObject("""{"base":"glass","wasm":"true"}""")
        tokens.put("materials", JSONObject().put("unknown", named))
        assertEquals(PocketMaterialBase.Paper, paper.materialRecipe(PocketSlot.Sheet, true)?.base)
        assertFalse(pack(tokens, module = probeModule()).materialRecipe(PocketSlot.Sheet, true)!!.wasm)
    }

    @Test
    fun layersAndDecodedTextureReferencesAreBounded() {
        val layers = JSONArray()
        val assets = (0..5).associate { "assets/$it.png" to byteArrayOf(1) }
        assets.keys.forEach { layers.put(JSONObject().put("type", "texture").put("asset", it)) }
        repeat(8) { layers.put(JSONObject().put("type", "fill").put("color", "#FFFFFF")) }
        val tokens = JSONObject("""{"radiusDp":100,"surfaces":{"message":"bounded"}}""")
        tokens.put("materials", JSONObject().put("bounded", JSONObject().put("layers", layers)))
        val recipe = pack(tokens, assets = assets).materialRecipe(PocketSlot.Message, false)!!
        assertEquals(32f, recipe.radiusDp!!, 0f)
        assertEquals(4, recipe.layers.filterIsInstance<PocketMaterialLayer.Texture>().size)
        assertEquals(6, recipe.layers.filterIsInstance<PocketMaterialLayer.Fill>().size)
    }

    @Test
    fun readingVeilProtectsTextOverTheWorstGradientOrTexturePixels() {
        for (dark in listOf(false, true)) {
            val ink = if (dark) Color(0xFFF0E6D6) else Color(0xFF211912)
            val muted = if (dark) Color(0xFFCFC5B5) else Color(0xFF504840)
            val surface = if (dark) Color(0xFF191511) else Color(0xFFF7F3E8)
            val base = PocketMaterialRecipe(PocketMaterialBase.Paper, null, false, emptyList(), false)
            assertEquals(0f, resolveMaterialReading(base, surface, ink, ink, muted, dark).veil.alpha, 0f)
            val arbitrary = listOf(
                PocketMaterialLayer.Gradient(Color.Black, Color.White),
                PocketMaterialLayer.Texture("assets/paper.webp", 1f)
            )
            for (layer in arbitrary) {
                val recipe = base.copy(layers = listOf(layer), wasm = true)
                val safe = resolveMaterialReading(recipe, surface, ink, ink, muted, dark)
                assertTrue(safe.veil.alpha in 0.001f..0.999f)
                for (pixel in listOf(Color.Black, Color.White)) {
                    val underText = safe.veil.compositeOver(pixel).toArgb()
                    assertTrue(ContrastGuard.contrastRatio(safe.ink.toArgb(), underText) >= 7.0)
                    assertTrue(ContrastGuard.contrastRatio(safe.muted.toArgb(), underText) >= 4.5)
                }
            }
        }
    }

    private fun pack(
        tokens: JSONObject,
        origin: PackOrigin = PackOrigin.Personal,
        skin: String = "liquid_glass",
        assets: Map<String, ByteArray> = mapOf("assets/paper.webp" to byteArrayOf(1)),
        module: ScalarWasm? = null
    ) = PocketPack(
        PackIdentity("fixture", "Fixture", "1.0.0", skin), "fixture", origin,
        JSONObject(), tokens, JSONObject(), assets, module, byteArrayOf()
    )

    private fun probeModule() = ScalarWasm.load(Base64.getDecoder().decode(PROBE))

    private companion object {
        const val PROBE = "AGFzbQEAAAABCQFgBH9/f38BfwMDAgAABxUCB3N1cmZhY2UAAAdnZXN0dXJlAAEKIQIWACAAQQdsIANqQT9xQRB0QYDh0XpyCwgAQf8BIABrCw=="
    }
}
