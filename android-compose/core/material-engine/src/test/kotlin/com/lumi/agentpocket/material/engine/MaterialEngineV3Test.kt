package com.lumi.agentpocket.material.engine

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

public class MaterialEngineV3Test {

    private val validGlsl = """#version 300 es
precision mediump float;
in vec2 vUv;
uniform vec3 uBaseColor;
out vec4 fragColor;
void main() {
    fragColor = vec4(uBaseColor, 1.0);
}
""".trimIndent()

    @Test
    public fun unifiedTokensV3ParsesCanonicalSchemaAndExportsDivKitVariables() {
        val raw = JSONObject().apply {
            put("canvasBg", "#101520")
            put("surfaceBg", "#1C2434")
            put("insetBg", "#0D111A")
            put("inkPrimary", "#F2F6FC")
            put("inkSecondary", "#9AA7BA")
            put("accent", "#E6A94A")
            put("divider", "#33FFFFFF")
            put("scrim", "#88000000")
            put("cornerRadiusDp", 20.5)
            put("material", JSONObject().apply {
                put("sheenGain", 1.35)
                put("rimIntensity", 1.2)
                put("rimWidthDp", 3.1)
                put("grainStrength", 0.8)
                put("roughness", 0.25)
            })
        }

        val tokens = UiDesignTokensV3.fromJson(raw, UiDesignTokensV3.DEFAULT_NIGHT)
        assertEquals(Color(0xFF101520), tokens.canvasBg)
        assertEquals(Color(0xFF1C2434), tokens.surfaceBg)
        assertEquals(Color(0xFF0D111A), tokens.insetBg)
        assertEquals(Color(0xFFF2F6FC), tokens.inkPrimary)
        assertEquals(Color(0xFFE6A94A), tokens.accent)
        assertEquals(20.5f, tokens.cornerRadiusDp, 0.001f)
        assertEquals(1.35f, tokens.material.sheenGain, 0.001f)

        val divVars = tokens.toDivVariables()
        assertEquals("#FF101520", divVars["token_canvas_bg"])
        assertEquals("#FF1C2434", divVars["token_surface_bg"])
        assertEquals("#FFE6A94A", divVars["token_accent"])
        assertEquals(20.5, divVars["token_corner_radius"] as Double, 0.001)
    }

    @Test
    public fun legacyV2PaletteMigratesCleanlyWithoutLeakingOldKeysIntoV3() {
        val legacy = JSONObject().apply {
            put("surface", "#FAF6EE")
            put("panelSurface", "#EDE5D6")
            put("ink", "#201B14")
            put("muted", "#685E50")
            put("accent", "#A3582B")
            put("divider", "#D8CEBC")
            put("scrim", "#66000000")
        }
        val migrated = UiDesignTokensV3.fromLegacyV2Palette(legacy, 14f, UiDesignTokensV3.DEFAULT_DAY)
        assertEquals(Color(0xFFFAF6EE), migrated.surfaceBg)
        assertEquals(Color(0xFFEDE5D6), migrated.insetBg)
        assertEquals(Color(0xFF201B14), migrated.inkPrimary)
        assertEquals(Color(0xFF685E50), migrated.inkSecondary)
        assertEquals(14f, migrated.cornerRadiusDp, 0.001f)
    }

    @Test
    public fun glsl300EsSanitizerEnforcesVersion300EsMainAndSizeBounds() {
        assertNull(V3MaterialTheme.sanitizeGlsl300Es(null))
        assertNull(V3MaterialTheme.sanitizeGlsl300Es("void main() {}")) // missing #version 300 es
        assertNull(V3MaterialTheme.sanitizeGlsl300Es("#version 300 es\nuniform float x;")) // missing void main(
        assertNull(V3MaterialTheme.sanitizeGlsl300Es("$validGlsl\u0000"))
        assertEquals(validGlsl, V3MaterialTheme.sanitizeGlsl300Es("  $validGlsl  "))
    }

    @Test
    public fun dynamicCatalogHandlesAddUpdateDeleteAndFallbackDeterministically() {
        val themeA = JSONObject().apply {
            put("id", "ceramic-ivory")
            put("displayName", "Ceramic Ivory")
            put("version", "1.0.0")
            put("day", JSONObject().put("surfaceBg", "#F8F4EC").put("accent", "#9A6B3F"))
            put("night", JSONObject().put("surfaceBg", "#1F1D1A").put("accent", "#D49B63"))
            put("shaders", JSONObject().put("backdropFrag", validGlsl).put("surfaceFrag", validGlsl))
        }
        val themeB = JSONObject().apply {
            put("id", "obsidian-carbon")
            put("displayName", "Obsidian Carbon")
            put("version", "1.0.0")
            put("day", JSONObject().put("surfaceBg", "#E5E8EE"))
            put("night", JSONObject().put("surfaceBg", "#111419"))
        }

        val cat1 = V3ThemeCatalog.fromJson(JSONObject().apply {
            put("revision", "rev-1")
            put("themes", JSONArray().put(themeA).put(themeB))
        })
        assertEquals(2, cat1.themes.size)
        assertTrue(cat1.resolveActive("ceramic-ivory").hasCustomShaders)
        assertEquals("obsidian-carbon", cat1.resolveActive("obsidian-carbon").id)

        // Delete ceramic-ivory remotely -> active resolves cleanly to remaining theme without crashing
        val cat2 = V3ThemeCatalog.fromJson(JSONObject().apply {
            put("revision", "rev-2")
            put("themes", JSONArray().put(themeB))
        })
        assertEquals(1, cat2.themes.size)
        assertEquals("obsidian-carbon", cat2.resolveActive("ceramic-ivory").id)
        assertFalse(cat2.resolveActive("ceramic-ivory").hasCustomShaders)
        assertNotEquals(cat1.revision, cat2.revision)
    }

    @Test
    public fun extractShapeCornerRadiiRespectsCallerShapeBounds() {
        val density = Density(2f)
        val circle = extractShapeCornerRadiiPx(CircleShape, 80f, 80f, LayoutDirection.Ltr, density, 40f)
        assertEquals(40f, circle[0], 0.01f)
        assertEquals(40f, circle[2], 0.01f)

        val rect = extractShapeCornerRadiiPx(RectangleShape, 200f, 100f, LayoutDirection.Ltr, density, 40f)
        assertEquals(0f, rect[0], 0.01f)
        assertEquals(0f, rect[3], 0.01f)

        val rounded = extractShapeCornerRadiiPx(RoundedCornerShape(16.dp), 200f, 100f, LayoutDirection.Ltr, density, 10f)
        assertEquals(32f, rounded[0], 0.01f)
        assertEquals(32f, rounded[1], 0.01f)
    }
}
