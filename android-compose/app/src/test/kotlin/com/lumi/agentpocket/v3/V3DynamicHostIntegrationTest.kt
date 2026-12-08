package com.lumi.agentpocket.v3

import androidx.compose.ui.graphics.Color
import com.lumi.agentpocket.PocketSkinRegistry
import com.lumi.agentpocket.V3CatalogRuntime
import com.lumi.agentpocket.normalizeSkinPreference
import com.lumi.agentpocket.ui.contract.registry.UiSkinRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V3DynamicHostIntegrationTest {

    private val validFrag = """#version 300 es
precision mediump float;
out vec4 fragColor;
void main() { fragColor = vec4(0.9, 0.85, 0.8, 1.0); }
""".trimIndent()

    @After
    fun tearDown() {
        V3CatalogRuntime.resetForTest()
    }

    @Test
    fun dynamicV3CatalogRegistersEditsAndUnregistersSkinsAndDivBlocksLiveWithoutApkRebuild() {
        val skinId = V3CatalogRuntime.skinIdFor("ceramic-ivory")
        assertEquals("v3:ceramic-ivory", skinId)
        assertEquals("v3:ceramic-ivory", normalizeSkinPreference(skinId, null))
        assertFalse(UiSkinRegistry.isRegistered(skinId))

        // 1. Gateway pushes a brand new GLES 3.0 material theme + DivKit home block
        val catalog1 = JSONObject().apply {
            put("schemaVersion", 3)
            put("revision", "v3-rev1")
            put("themes", JSONArray().put(
                JSONObject().apply {
                    put("id", "ceramic-ivory")
                    put("displayName", "温润釉面陶瓷")
                    put("version", "3.0.0")
                    put("day", JSONObject().put("surfaceBg", "#F8F5EE").put("accent", "#9E5C32"))
                    put("night", JSONObject().put("surfaceBg", "#221F1B").put("accent", "#D89362"))
                    put("shaders", JSONObject().put("backdropFrag", validFrag))
                }
            ))
            put("blocks", JSONArray().put(
                JSONObject().apply {
                    put("id", "home-main")
                    put("slot", "home")
                    put("version", "3.0.0")
                    put("card", JSONObject().put("log_id", "home_v3").put("states", JSONArray()))
                }
            ))
        }
        val state1 = V3CatalogRuntime.applyIncomingCatalogJson(catalog1, persist = false)
        assertTrue("Dynamic v3 skin must register in UiSkinRegistry", UiSkinRegistry.isRegistered(skinId))
        assertTrue("Dynamic v3 skin must resolve via PocketSkinRegistry", PocketSkinRegistry.isRegistered(skinId))
        assertEquals(Color(0xFF9E5C32), UiSkinRegistry.resolveProvider(skinId).resolveTokens(night = false, palette = "mint").colors.accent)
        assertNotNull(state1.blockForSlot("home"))

        // 2. Live edit on PC updates accent color without touching APK
        val catalog2 = JSONObject(catalog1.toString()).apply {
            put("revision", "v3-rev2")
            getJSONArray("themes").getJSONObject(0).getJSONObject("day").put("accent", "#2277AA")
        }
        V3CatalogRuntime.applyIncomingCatalogJson(catalog2, persist = false)
        assertEquals(Color(0xFF2277AA), UiSkinRegistry.resolveProvider(skinId).resolveTokens(night = false, palette = "mint").colors.accent)

        // 3. Delete theme folder & DivKit block on PC -> cleanly unregistered from UiSkinRegistry
        val catalog3 = JSONObject().apply {
            put("schemaVersion", 3)
            put("revision", "v3-rev3")
            put("themes", JSONArray())
            put("blocks", JSONArray())
        }
        val state3 = V3CatalogRuntime.applyIncomingCatalogJson(catalog3, persist = false)
        assertFalse("Deleted v3 skin must unregister cleanly", UiSkinRegistry.isRegistered(skinId))
        assertFalse(
            "Empty gateway catalog must never register builtin-titanium placeholder skin",
            UiSkinRegistry.isRegistered(V3CatalogRuntime.skinIdFor("builtin-titanium")),
        )
        assertNull(state3.blockForSlot("home"))
    }
}
