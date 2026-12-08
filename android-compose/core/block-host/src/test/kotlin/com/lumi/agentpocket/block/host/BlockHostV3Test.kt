package com.lumi.agentpocket.block.host

import com.lumi.agentpocket.material.engine.UiDesignTokensV3
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

public class BlockHostV3Test {

    private val sampleDivCard = JSONObject().apply {
        put("log_id", "home_v3_card")
        put("states", JSONArray().put(
            JSONObject().apply {
                put("state_id", 0)
                put("div", JSONObject().apply {
                    put("type", "container")
                    put("orientation", "vertical")
                    put("items", JSONArray().put(
                        JSONObject().apply {
                            put("type", "text")
                            put("text", "AgentPocket Building Block")
                            put("text_color", "@{token_ink_primary}")
                        }
                    ).put(
                        JSONObject().apply {
                            put("type", "custom")
                            put("custom_type", "native_chat_stream")
                        }
                    ))
                })
            }
        ))
    }

    @Test
    public fun divKitParserParsesRealCardAndExportsAllCanonicalTokenVariables() {
        val catalogJson = JSONObject().apply {
            put("revision", "v3-r1")
            put("themes", JSONArray().put(
                JSONObject().apply {
                    put("id", "ceramic-ivory")
                    put("displayName", "Ceramic Ivory")
                    put("version", "1.0.0")
                    put("day", JSONObject().put("surfaceBg", "#FAF6EE").put("accent", "#A3582B"))
                    put("night", JSONObject().put("surfaceBg", "#1E1B18").put("accent", "#D9925B"))
                }
            ))
            put("blocks", JSONArray().put(
                JSONObject().apply {
                    put("id", "home-main")
                    put("slot", "home")
                    put("version", "1.0.0")
                    put("card", sampleDivCard)
                }
            ))
        }

        val catalog = V3DynamicCatalog.fromJson(catalogJson)
        assertEquals("v3-r1", catalog.revision)
        assertEquals(1, catalog.themeCatalog.themes.size)
        val homeBlock = catalog.blockForSlot("home")
        assertNotNull(homeBlock)

        val parsed = V3DivBlockParser.parseOrNull(homeBlock!!)
        assertNotNull("Real Yandex DivKit parser must parse valid card JSON", parsed)
        assertEquals("home_v3_card", parsed!!.logId)
        assertEquals(1, parsed.states.size)

        val vars = V3DivBlockParser.toDivVariables(UiDesignTokensV3.DEFAULT_NIGHT)
        val names = vars.map { it.name }.toSet()
        assertEquals(
            setOf(
                "token_canvas_bg",
                "token_surface_bg",
                "token_inset_bg",
                "token_ink_primary",
                "token_ink_secondary",
                "token_accent",
                "token_divider",
                "token_scrim",
                "token_corner_radius",
                "token_sheen_gain",
                "token_rim_intensity",
                "token_rim_width_dp",
            ),
            names,
        )
    }

    @Test
    public fun malformedDivJsonReturnsNullInsteadOfCrashingHost() {
        val broken = V3BlockDescriptor(
            id = "broken-card",
            slot = "home",
            version = "1.0.0",
            divCardJson = "{not valid json",
        )
        assertNull(V3DivBlockParser.parseOrNull(broken))
    }
}
