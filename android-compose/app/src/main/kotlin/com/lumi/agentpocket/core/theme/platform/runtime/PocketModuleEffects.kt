package com.lumi.agentpocket

import com.lumi.pocket.theme.ScalarWasm
import kotlin.math.abs
import kotlin.math.roundToInt

internal object PocketModuleEffects {
    const val Down = 0
    const val Up = 1
    const val Move = 2
    const val Cancel = 3

    private const val OpenProcess = "openProcess"
    private const val DynamicInstructionBudget = 4_096
    private const val CellSizeDp = 12

    data class Effect(
        val surface: ScalarWasm.Function?,
        val gesture: ScalarWasm.Function?,
        val slot: PocketSlot,
        val paper: Boolean
    )

    data class DrawPlan(
        val columns: Int,
        val rows: Int,
        val alphaLimit: Int,
        val animate: Boolean,
        val drag: Boolean
    )

    fun resolve(pack: PocketPack, slot: PocketSlot): Effect? {
        val module = pack.module ?: return null
        val recipeId = pack.tokens.optJSONObject("surfaces")?.opt(slot.wire) as? String ?: return null
        val recipe = pack.tokens.optJSONObject("materials")?.optJSONObject(recipeId) ?: return null
        if (recipe.opt("wasm") != true) return null
        val surface = module.functionOrNull("surface")
        val gesture = module.functionOrNull("gesture")
        if (surface == null && gesture == null) return null
        return Effect(surface, gesture, slot, recipe.opt("base") == "paper")
    }

    fun plan(effect: Effect, widthDp: Int, heightDp: Int, dark: Boolean): DrawPlan? {
        if (widthDp < CellSizeDp || heightDp < CellSizeDp) return null
        val columns = (widthDp / CellSizeDp).coerceIn(1, 16)
        val rows = (heightDp / CellSizeDp).coerceIn(1, 4)
        val withinDynamicBudget = columns * rows * (effect.surface?.instructionCount() ?: 0) <= DynamicInstructionBudget
        val backdrop = effect.slot == PocketSlot.Home || effect.slot == PocketSlot.Empty ||
            effect.slot == PocketSlot.Loading
        val alphaLimit = when {
            effect.paper -> if (dark) 4 else 5
            backdrop -> if (dark) 17 else 22
            else -> if (dark) 6 else 8
        }
        val animate = withinDynamicBudget && backdrop && !effect.paper && effect.surface?.usesParameter(2) == true
        val dragSurface = when (effect.slot) {
            PocketSlot.Home, PocketSlot.Chat, PocketSlot.Message, PocketSlot.Process, PocketSlot.Empty -> true
            else -> false
        }
        val drag = effect.gesture != null && dragSurface && widthDp >= 48 && heightDp >= 48 &&
            (withinDynamicBudget || effect.surface?.usesParameter(3) != true)
        return DrawPlan(columns, rows, alphaLimit, animate, drag)
    }

    fun cellColor(argb: Int, alphaLimit: Int): Int {
        val alpha = ((argb ushr 24) * alphaLimit + 127) / 255
        return (alpha shl 24) or (argb and 0xffffff)
    }

    fun normalized(position: Float, extent: Int): Int =
        (position / extent * 255f).coerceIn(0f, 255f).roundToInt()

    fun isHorizontalDrag(dx: Float, dy: Float, slop: Float): Boolean =
        abs(dx) > slop && abs(dx) > abs(dy) * 1.5f

    fun state(result: Int): Int = result and 0xffff

    fun releaseIntent(
        result: Int,
        owner: PackSlotProjection,
        current: PackSlotProjection
    ): PackIntent? {
        if (((result ushr 16) and 0xff) != 1) return null
        if (owner.slot != PocketSlot.Chat && owner.slot != PocketSlot.Message) return null
        if (owner.slot != current.slot || owner.contentId != current.contentId) return null
        if (current.contentId.isBlank() || OpenProcess !in current.actions || OpenProcess !in owner.actions) return null
        return PackIntent(OpenProcess, current.contentId)
    }
}

internal fun pocketModulePreset(
    pack: PocketPack,
    widthDp: Int,
    heightDp: Int,
    count: Int,
    state: Int = 0
): Int? {
    if (widthDp <= 0 || heightDp <= 0 || count <= 0) return null
    val layout = pack.module?.functionOrNull("layout") ?: return null
    return layout.call(widthDp, heightDp, count, state).takeIf { it in 0 until count }
}
