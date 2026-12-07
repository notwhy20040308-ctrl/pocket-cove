package com.lumi.agentpocket

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ChatMessagePackPaintTest {
    @Test
    fun namedMessagePaintWinsInBothSkinsDespiteNativeDefaultsAndBubbleStyle() = traceGlass { hits ->
        for ((skin, surfaces) in listOf("liquid_glass" to GlassChatSurfaces, "paper_journal" to JournalChatSurfaces)) {
            val pack = pack(skin, messageTokens())
            val style = style(pack)
            assertEquals(ChatPackBubbleStyle.GlassIsland, style)
            for (dark in listOf(false, true)) {
                assertTrue(shouldPaintPackMessage(pack, renderer, dark))
                assertNull(pack.materialRecipe(PocketSlot.Chat, dark))

                val recipe = requireNotNull(pack.materialRecipe(PocketSlot.Message, dark))
                val fill = (recipe.layers.single() as PocketMaterialLayer.Fill).color
                val panel = resolveMaterialColor("panelSurface", pack.palette(dark))!!
                val preferred = resolveMaterialColor("ink", pack.palette(dark))!!
                val nativeInk = if (surfaces.isPaperSurface) JournalPaper.ink(dark) else DreamColors.inkPrimary(dark, "mint")
                val reading = resolveMaterialReading(recipe, panel, nativeInk, preferred, preferred, dark)
                assertEquals(preferred, reading.ink)
                assertTrue(ContrastGuard.contrastRatio(reading.ink.toArgb(), reading.veil.compositeOver(fill).toArgb()) >= 7.0)

                for (user in listOf(false, true)) {
                    assertSame(Modifier, style.messageSurface(
                        surfaces, shape, dark, user, Color.Green, highlighted = false, packInk = reading.ink
                    ))
                }
            }
        }
        assertTrue(hits.isEmpty())
    }

    @Test
    fun globalPaintWinsOnlyWhenTheHostActuallyResolvesMessagePaint() = traceGlass { hits ->
        val implicit = pack("liquid_glass", JSONObject("""{"material":"flat"}"""))
        assertTrue(shouldPaintPackMessage(implicit, renderer, dark = false))
        assertEquals(PocketMaterialBase.Flat, implicit.materialRecipe(PocketSlot.Message, false)?.base)
        assertFalse(shouldPaintPackMessage(implicit, null, dark = false))
        assertFalse(shouldPaintPackMessage(null, renderer, dark = false))

        val otherSlot = messageTokens().put("surfaces", JSONObject().put("composer", "solid"))
        val inherited = pack("paper_journal", otherSlot)
        assertFalse(shouldPaintPackMessage(inherited, renderer, dark = true))
        assertFalse(shouldPaintPackMessage(pack("liquid_glass", JSONObject(), PackOrigin.Builtin), renderer, dark = false))

        val nativeStyle = style(inherited)
        assertNotSame(Modifier, nativeStyle.messageSurface(
            JournalChatSurfaces, shape, night = false, user = true, accent = Color.Green, highlighted = false
        ))
        assertTrue(hits.isEmpty())
        assertNotSame(Modifier, nativeStyle.messageSurface(
            GlassChatSurfaces, shape, night = false, user = true, accent = Color.Green, highlighted = false
        ))
        assertTrue(hits.single().contains("chatBubbleGlass"))
    }

    private fun traceGlass(test: (List<String>) -> Unit) {
        val hits = mutableListOf<String>()
        val previous = GlassProbe.testTrace
        try {
            GlassProbe.testTrace = GlassTrace { hits.add(it) }
            test(hits)
        } finally {
            GlassProbe.testTrace = previous
        }
    }

    private fun style(pack: PocketPack) =
        ChatPackBubbleStyle.fromWire(pack.layout(PocketSlot.Chat)?.optString("bubbleStyle"))

    private fun messageTokens() = JSONObject("""
        {
          "nativeDefaults": true,
          "light": { "ink": "#143A2D", "panelSurface": "#C9EFDA" },
          "dark": { "ink": "#E5FFF0", "panelSurface": "#193D34" },
          "surfaces": { "message": "solid" },
          "materials": {
            "solid": { "base": "flat", "layers": [{ "type": "fill", "color": "panelSurface" }] }
          }
        }
    """.trimIndent())

    private fun pack(skin: String, tokens: JSONObject, origin: PackOrigin = PackOrigin.Personal) = PocketPack(
        PackIdentity("chat-paint-check", "Chat paint", "1.0.0", skin),
        digest = "chat-paint-check",
        origin = origin,
        manifest = JSONObject(),
        tokens = tokens,
        layouts = JSONObject("""{"chat":{"bubbleStyle":"glass_island"}}"""),
        assets = emptyMap(),
        module = null,
        archive = byteArrayOf()
    )

    private val shape = RoundedCornerShape(8.dp)
    private val renderer = object : PocketSurfaceRenderer {
        @Composable
        override fun Surface(
            pack: PocketPack,
            projection: PackSlotProjection,
            dark: Boolean,
            modifier: Modifier,
            dispatch: (PackIntent) -> Boolean,
            content: @Composable () -> Unit
        ) {
            content()
        }
    }
}
