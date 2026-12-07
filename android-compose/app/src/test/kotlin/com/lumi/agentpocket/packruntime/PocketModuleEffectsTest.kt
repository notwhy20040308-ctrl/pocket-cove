package com.lumi.agentpocket

import com.lumi.pocket.theme.ScalarWasm
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PocketModuleEffectsTest {
    @Test
    fun namedRecipeMustOptInWithABooleanAndProvideASurfaceExport() {
        val surface = module("surface" to local(0))
        val pack = pack(surface)
        assertNotNull(PocketModuleEffects.resolve(pack, PocketSlot.Home))
        assertNull(PocketModuleEffects.resolve(pack, PocketSlot.Chat))
        assertNull(PocketModuleEffects.resolve(pack(surface, wasm = "true"), PocketSlot.Home))
        assertNull(PocketModuleEffects.resolve(pack(null), PocketSlot.Home))
        assertNull(PocketModuleEffects.resolve(pack(module("layout" to local(3))), PocketSlot.Home))
        val tokens = pack.tokens
        tokens.getJSONObject("surfaces").put("home", "missing")
        assertNull(PocketModuleEffects.resolve(pack, PocketSlot.Home))
    }

    @Test
    fun boundsGridAndFallsBackBySurfaceSizeMaterialAndInstructionBudget() {
        val dynamic = module("surface" to (local(2) + local(3) + 0x6a), "gesture" to local(0))
        fun plan(module: ScalarWasm, slot: PocketSlot, base: String = "glass", width: Int = 400) =
            PocketModuleEffects.plan(
                PocketModuleEffects.resolve(pack(module, slot, base), slot)!!,
                width, 500, dark = true
            )
        val home = plan(dynamic, PocketSlot.Home)!!
        assertEquals(16, home.columns)
        assertEquals(4, home.rows)
        assertTrue(home.animate)
        assertTrue(home.drag)
        assertFalse(plan(dynamic, PocketSlot.Home, width = 32)!!.drag)
        assertNull(plan(dynamic, PocketSlot.Home, width = 11))
        val paper = plan(dynamic, PocketSlot.Home, "paper")!!
        assertFalse(paper.animate)
        assertEquals(4, paper.alphaLimit)
        val message = plan(dynamic, PocketSlot.Message)!!
        assertFalse(message.animate)
        assertTrue(message.drag)
        assertEquals(6, message.alphaLimit)
        val composer = plan(dynamic, PocketSlot.Composer)!!
        assertFalse(composer.animate)
        assertFalse(composer.drag)
        assertFalse(plan(module("surface" to local(3)), PocketSlot.Home)!!.animate)
        val heavy = module(
            "surface" to (local(2) + local(3) + 0x6a + List(40) { listOf(0x41, 0, 0x6a) }.flatten()),
            "gesture" to local(0)
        )
        val fallback = plan(heavy, PocketSlot.Home)!!
        assertFalse(fallback.animate)
        assertFalse(fallback.drag)
        assertTrue(plan(heavy, PocketSlot.Home, width = 72)!!.animate)
        assertEquals(0x06ffffff, PocketModuleEffects.cellColor(-1, message.alphaLimit))
        assertEquals(0x03123456, PocketModuleEffects.cellColor(0x80123456.toInt(), message.alphaLimit))
        assertEquals(0x00123456, PocketModuleEffects.cellColor(0x00123456, message.alphaLimit))
    }

    @Test
    fun onlyAStillEligibleProcessTargetReceivesTheRelease() {
        val turn = PackSlotProjection(PocketSlot.Message, "turn-1", actions = setOf("openProcess"))
        val release = 0xff010042.toInt()
        assertEquals(0x42, PocketModuleEffects.state(release))
        assertEquals(PackIntent("openProcess", "turn-1"), PocketModuleEffects.releaseIntent(release, turn, turn))
        assertNull(PocketModuleEffects.releaseIntent(0x00020042, turn, turn))
        assertNull(PocketModuleEffects.releaseIntent(release, turn, turn.copy(contentId = "turn-2")))
        assertNull(PocketModuleEffects.releaseIntent(release, turn, turn.copy(slot = PocketSlot.Chat)))
        assertNull(PocketModuleEffects.releaseIntent(release, turn, turn.copy(actions = emptySet())))
        assertNull(PocketModuleEffects.releaseIntent(release, turn.copy(actions = emptySet()), turn))
        val home = turn.copy(slot = PocketSlot.Home)
        assertNull(PocketModuleEffects.releaseIntent(release, home, home))
        val missing = turn.copy(contentId = "")
        assertNull(PocketModuleEffects.releaseIntent(release, missing, missing))
        assertFalse(PocketModuleEffects.isHorizontalDrag(7f, 0f, 8f))
        assertFalse(PocketModuleEffects.isHorizontalDrag(12f, 20f, 8f))
        assertTrue(PocketModuleEffects.isHorizontalDrag(-12f, 5f, 8f))
        assertEquals(128, PocketModuleEffects.normalized(50f, 100))
        assertEquals(0, PocketModuleEffects.normalized(-1f, 100))
        assertEquals(255, PocketModuleEffects.normalized(150f, 100))
    }

    @Test
    fun layoutCallsTheOptionalExportAndRejectsIndicesOutsideTheCallerPresets() {
        val sum = local(0) + local(1) + 0x6a + local(2) + 0x6b + local(3) + 0x6a
        val pack = pack(module("layout" to sum))
        assertEquals(1, pocketModulePreset(pack, 2, 2, 4, state = 1))
        assertEquals(0, pocketModulePreset(pack, 2, 2, 4))
        assertNull(pocketModulePreset(pack, 2, 2, 4, state = -1))
        assertNull(pocketModulePreset(pack, 2, 2, 4, state = 4))
        assertNull(pocketModulePreset(pack, 2, 2, 0))
        assertNull(pocketModulePreset(pack, 0, 2, 4))
        assertNull(pocketModulePreset(pack(module("surface" to local(0))), 2, 2, 4))
    }

    private fun pack(module: ScalarWasm?, slot: PocketSlot = PocketSlot.Home, base: String = "glass", wasm: Any = true) =
        PocketPack(
            PackIdentity("test", "Test", "1", "liquid_glass"), "test", PackOrigin.Personal, JSONObject(),
            JSONObject()
                .put("surfaces", JSONObject().put(slot.wire, "named"))
                .put("materials", JSONObject().put("named", JSONObject().put("base", base).put("wasm", wasm))),
            JSONObject(), emptyMap(), module, byteArrayOf()
        )

    private fun local(index: Int) = listOf(0x20, index)

    private fun module(vararg functions: Pair<String, List<Int>>): ScalarWasm {
        fun field(bytes: List<Int>): List<Int> {
            val n = bytes.size
            val length = if (n < 128) listOf(n) else listOf((n and 0x7f) or 0x80, n ushr 7)
            return length + bytes
        }
        fun section(id: Int, bytes: List<Int>) = listOf(id) + field(bytes)
        val type = listOf(1, 0x60, 4, 0x7f, 0x7f, 0x7f, 0x7f, 1, 0x7f)
        val definitions = listOf(functions.size) + List(functions.size) { 0 }
        val exports = listOf(functions.size) + functions.flatMapIndexed { index, (name, _) ->
            field(name.map { it.code }) + listOf(0, index)
        }
        val bodies = listOf(functions.size) + functions.flatMap { (_, instructions) ->
            field(listOf(0) + instructions + 0x0b)
        }
        val binary = listOf(0, 97, 115, 109, 1, 0, 0, 0) +
            section(1, type) + section(3, definitions) + section(7, exports) + section(10, bodies)
        return ScalarWasm.load(binary.map { it.toByte() }.toByteArray())
    }
}
