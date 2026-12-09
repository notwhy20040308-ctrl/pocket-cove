package com.lumi.agentpocket

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.ui.graphics.Color
import com.lumi.agentpocket.ui.contract.tokens.UiVisualPolicy
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

internal const val CHAT_TOP_BAR_SECOND_ROW_PILL_HEIGHT_DP = 28

/**
 * Shared layout metrics for the chat top bar second-row embedded pill strip.
 * Keeps model selector, subagent inspector (idle/active), and context ring/status pills
 * strictly aligned to a uniform 28.dp height.
 */
internal object ChatTopBarMetrics {
    const val SECOND_ROW_PILL_HEIGHT_DP = CHAT_TOP_BAR_SECOND_ROW_PILL_HEIGHT_DP
    val secondRowPillHeight: Dp = SECOND_ROW_PILL_HEIGHT_DP.dp
    const val SECOND_ROW_GLASS_SPACING_DP = 2.5f
    const val SECOND_ROW_PAPER_SPACING_DP = 4f
    const val SECOND_ROW_PAPER_HORIZONTAL_PADDING_DP = 10f
    const val SECOND_ROW_PERMISSION_BUTTON_WIDTH_DP = 24f

    fun resolveSecondRowModelFontSizeSp(
        modelBadge: String,
        showPermissionShield: Boolean,
        showSubagentBadge: Boolean,
        ctxElevated: Boolean,
        ctxLabelLength: Int,
        activeSubagents: Int,
        goalModeActive: Boolean = false,
        hasScheduledTasksBadge: Boolean = false
    ): Float {
        val rightClusterCount = (if (showPermissionShield) 1 else 0) +
            (if (showSubagentBadge) 1 else 0) +
            (if (goalModeActive) 1 else 0) +
            (if (hasScheduledTasksBadge) 1 else 0)
        val heavilyCrowded = rightClusterCount >= 3 && modelBadge.length > 14
        val crowded = (rightClusterCount >= 2 &&
            (ctxElevated || ctxLabelLength >= 4 || activeSubagents > 0 || goalModeActive || hasScheduledTasksBadge) &&
            modelBadge.length > 14)
        return when {
            heavilyCrowded -> 10f
            crowded || ((showSubagentBadge || goalModeActive || hasScheduledTasksBadge) && modelBadge.length > 20) -> 10.5f
            else -> 11f
        }
    }

    /**
     * P1-6: Auto-compact top-bar Goal badge to a crisp pure-vector concentric target icon
     * (retaining full accessibility contentDescription) when the right cluster is crowded so
     * 360dp narrow screens keep English long model names legible.
     */
    fun shouldUseCompactGoalTopBadge(
        showPermissionShield: Boolean,
        showSubagentBadge: Boolean,
        ctxHasData: Boolean,
        modelBadgeLength: Int,
        hasScheduledTasksBadge: Boolean = false
    ): Boolean = hasScheduledTasksBadge ||
        (showPermissionShield && showSubagentBadge) ||
        ((showPermissionShield || showSubagentBadge) && ctxHasData && modelBadgeLength > 14)

    fun resolveGlassContextPillHorizontalPaddingDp(
        ctxElevated: Boolean,
        ctxHasData: Boolean
    ): Float = when {
        ctxElevated -> 5f
        ctxHasData -> 4f
        else -> 6f
    }

    // ISS-224 + ISS-261 + P-1MS Balanced compact first-row metrics with comfortable breathing room
    const val GLASS_ISLAND_HORIZONTAL_MARGIN_DP = 10
    const val GLASS_INNER_HORIZONTAL_PADDING_DP = 8
    const val PAPER_HORIZONTAL_PADDING_DP = 10
    const val TOP_BAR_BACK_BUTTON_SIZE_DP = 24
    const val TOP_BAR_BACK_VISUAL_WIDTH_DP = 24
    const val TOP_BAR_BACK_HIT_TARGET_WIDTH_DP = 44
    const val TOP_BAR_BACK_HIT_TARGET_HEIGHT_DP = 42
    const val TOP_BAR_AUX_BUTTON_COUNT = 2
    const val TOP_BAR_AUX_BUTTON_SIZE_DP = 30
    const val TOP_BAR_AUX_BUTTON_SPACING_DP = 4
    const val TOP_BAR_MAIN_ROW_SPACING_DP = 4
    const val GLASS_ROLE_TILE_SIZE_DP = 25
    const val PAPER_ROLE_TILE_SIZE_DP = 23
    const val TOP_BAR_TITLE_HORIZONTAL_PADDING_DP = 1
    const val TOP_BAR_TITLE_MAX_LINES = 2

    const val LEGACY_GLASS_NON_TITLE_WIDTH_DP = 223
    const val LEGACY_PAPER_NON_TITLE_WIDTH_DP = 201

    fun glassFirstRowNonTitleWidthDp(): Int =
        GLASS_ISLAND_HORIZONTAL_MARGIN_DP * 2 +
            GLASS_INNER_HORIZONTAL_PADDING_DP * 2 +
            TOP_BAR_MAIN_ROW_SPACING_DP * 3 +
            TOP_BAR_AUX_BUTTON_SPACING_DP * (TOP_BAR_AUX_BUTTON_COUNT - 1) +
            TOP_BAR_BACK_VISUAL_WIDTH_DP +
            GLASS_ROLE_TILE_SIZE_DP +
            TOP_BAR_TITLE_HORIZONTAL_PADDING_DP * 2 +
            TOP_BAR_AUX_BUTTON_SIZE_DP * TOP_BAR_AUX_BUTTON_COUNT

    fun paperFirstRowNonTitleWidthDp(): Int =
        PAPER_HORIZONTAL_PADDING_DP * 2 +
            TOP_BAR_MAIN_ROW_SPACING_DP * 3 +
            TOP_BAR_AUX_BUTTON_SPACING_DP * (TOP_BAR_AUX_BUTTON_COUNT - 1) +
            TOP_BAR_BACK_VISUAL_WIDTH_DP +
            PAPER_ROLE_TILE_SIZE_DP +
            TOP_BAR_TITLE_HORIZONTAL_PADDING_DP * 2 +
            TOP_BAR_AUX_BUTTON_SIZE_DP * TOP_BAR_AUX_BUTTON_COUNT

    fun glassTitleWidthReclaimedDp(): Int = LEGACY_GLASS_NON_TITLE_WIDTH_DP - glassFirstRowNonTitleWidthDp()
    fun paperTitleWidthReclaimedDp(): Int = LEGACY_PAPER_NON_TITLE_WIDTH_DP - paperFirstRowNonTitleWidthDp()
}

/**
 * Authoritative action taxonomy for the chat top bar overflow menu across Liquid Glass and Paper Journal (ISS-223 / ISS-261).
 * Cyclic in-place preview toggles keep the menu open so users can tap repeatedly to preview themes or pace presets,
 * while navigational or modal actions dismiss the menu immediately.
 */
internal enum class ChatTopBarMenuAction {
    APP_UPDATE,
    BACK_TO_HOME,
    SEARCH_CHAT,
    OUTLINE,
    AI_STUDIO_CONTROLS,
    CODEX_PERMISSIONS,
    ANTIGRAVITY_PERMISSIONS,
    XML_TAG_RULES,
    SUBAGENTS,
    TOGGLE_MAP_MODE,
    TOGGLE_NIGHT,
    CYCLE_PALETTE,
    CYCLE_STREAM_PACE,
    TOGGLE_EDGE_HANDLE_SIDE,
    OPEN_APPEARANCE_SETTINGS,
    RENAME_SESSION,
    OPEN_SETTINGS,
}

internal object ChatTopBarMenuPolicy {
    const val OVERFLOW_MENU_MIN_WIDTH_DP = 228f
    const val OVERFLOW_MENU_MAX_WIDTH_DP = 272f
    const val QUICK_TILE_MIN_HEIGHT_DP = 54f
    const val LIVE_CONTROL_ROW_MIN_HEIGHT_DP = 34f
    const val APPEARANCE_SETTINGS_LABEL = "外观与交互设置…"

    // Non-const getter required under AGP 9 non-final R.* fields (ISS-245).
    @get:StringRes
    val APPEARANCE_SETTINGS_LABEL_RES: Int
        get() = R.string.chat_menu_appearance_settings

    // Horizontal chrome inside AdaptiveDropdownMenuItem:
    // Column padding (6*2) + Item padding (10*2) + Leading icon (18) + Icon-to-content gap (10) = 60dp.
    const val ITEM_NON_CONTENT_WIDTH_DP = 60f

    fun edgeHandleSideLabel(edgeHandleLeft: Boolean): String =
        if (edgeHandleLeft) "侧边把手 · 左侧" else "侧边把手 · 右侧"

    @StringRes
    fun edgeHandleSideLabelRes(edgeHandleLeft: Boolean): Int =
        if (edgeHandleLeft) R.string.chat_menu_edge_handle_left else R.string.chat_menu_edge_handle_right

    @StringRes
    fun compactEdgeHandleSideLabelRes(edgeHandleLeft: Boolean): Int =
        if (edgeHandleLeft) R.string.chat_menu_pill_handle_left else R.string.chat_menu_pill_handle_right

    @StringRes
    fun paletteNameRes(palette: String): Int = when (palette) {
        "sky" -> R.string.settings_palette_sky
        "cream" -> R.string.settings_palette_cream
        SNOWGLOBE_PALETTE_ID -> R.string.settings_palette_snowglobe
        else -> R.string.settings_palette_mint
    }

    @StringRes
    fun streamPaceLabelRes(preset: StreamingRenderPacer.PacePreset): Int = when (preset) {
        StreamingRenderPacer.PacePreset.GENTLE -> R.string.settings_pace_gentle_label
        StreamingRenderPacer.PacePreset.BALANCED -> R.string.settings_pace_balanced_label
        StreamingRenderPacer.PacePreset.FAST -> R.string.settings_pace_fast_label
        StreamingRenderPacer.PacePreset.RAW -> R.string.settings_pace_raw_label
    }

    fun edgeHandleSideLabel(edgeHandleLeft: Boolean, context: Context): String =
        context.getString(edgeHandleSideLabelRes(edgeHandleLeft))

    fun shouldDismissOnSelect(action: ChatTopBarMenuAction): Boolean = when (action) {
        ChatTopBarMenuAction.TOGGLE_NIGHT,
        ChatTopBarMenuAction.CYCLE_PALETTE,
        ChatTopBarMenuAction.CYCLE_STREAM_PACE,
        ChatTopBarMenuAction.TOGGLE_EDGE_HANDLE_SIDE -> false
        ChatTopBarMenuAction.APP_UPDATE,
        ChatTopBarMenuAction.BACK_TO_HOME,
        ChatTopBarMenuAction.SEARCH_CHAT,
        ChatTopBarMenuAction.OUTLINE,
        ChatTopBarMenuAction.AI_STUDIO_CONTROLS,
        ChatTopBarMenuAction.CODEX_PERMISSIONS,
        ChatTopBarMenuAction.ANTIGRAVITY_PERMISSIONS,
        ChatTopBarMenuAction.XML_TAG_RULES,
        ChatTopBarMenuAction.SUBAGENTS,
        ChatTopBarMenuAction.TOGGLE_MAP_MODE,
        ChatTopBarMenuAction.OPEN_APPEARANCE_SETTINGS,
        ChatTopBarMenuAction.RENAME_SESSION,
        ChatTopBarMenuAction.OPEN_SETTINGS -> true
    }

    inline fun dispatchMenuAction(
        action: ChatTopBarMenuAction,
        onSessionMenu: (Boolean) -> Unit,
        perform: () -> Unit,
    ) {
        if (shouldDismissOnSelect(action)) {
            onSessionMenu(false)
        }
        perform()
    }

    fun availableContentWidthDp(menuWidthDp: Float = OVERFLOW_MENU_MAX_WIDTH_DP): Float =
        (menuWidthDp - ITEM_NON_CONTENT_WIDTH_DP).coerceAtLeast(0f)
}

internal const val CONTEXT_WARN_THRESHOLD_PCT = 80.0
internal const val CONTEXT_DANGER_THRESHOLD_PCT = 90.0

/**
 * Semantic color budget tier for the chat top bar context usage indicator (v3.1 Phase 2a):
 * Under default [UiVisualPolicy.contextNeutralOnly] = true, context occupancy is strictly
 * informational neutral monochrome ink with zero amber/red tint and zero elevated alarm capsule.
 */
internal enum class ContextBudgetTier {
    NEUTRAL,
    STALE_TEXT,
    WARN_TEXT,
    DANGER_ELEVATED,
}

internal data class ContextBudgetSpec(
    val tier: ContextBudgetTier,
    val elevatedFill: Boolean,
    val textColor: Color,
    val ringColor: Color,
)

internal fun resolveContextBudgetTier(
    pct: Double?,
    stale: Boolean,
    @Suppress("UNUSED_PARAMETER") hasAnyAlert: Boolean = false,
    visualPolicy: UiVisualPolicy = UiVisualPolicy.DEFAULT,
): ContextBudgetTier = when {
    stale -> ContextBudgetTier.STALE_TEXT
    visualPolicy.contextNeutralOnly -> ContextBudgetTier.NEUTRAL
    pct != null && pct >= CONTEXT_DANGER_THRESHOLD_PCT -> ContextBudgetTier.DANGER_ELEVATED
    pct != null && pct >= CONTEXT_WARN_THRESHOLD_PCT -> ContextBudgetTier.WARN_TEXT
    else -> ContextBudgetTier.NEUTRAL
}

internal fun resolveContextBudgetSpec(
    pct: Double?,
    stale: Boolean,
    hasAnyAlert: Boolean = false,
    tokens: PocketSkinTokens,
    visualPolicy: UiVisualPolicy = UiVisualPolicy.DEFAULT,
): ContextBudgetSpec {
    val tier = resolveContextBudgetTier(pct = pct, stale = stale, hasAnyAlert = hasAnyAlert, visualPolicy = visualPolicy)
    val neutralInk = if (tokens.floatingChrome) {
        tokens.inkPrimary.copy(alpha = 0.84f)
    } else {
        tokens.inkSecondary
    }
    return when (tier) {
        ContextBudgetTier.NEUTRAL,
        ContextBudgetTier.STALE_TEXT -> ContextBudgetSpec(
            tier = tier,
            elevatedFill = false,
            textColor = neutralInk,
            ringColor = neutralInk,
        )
        ContextBudgetTier.WARN_TEXT -> ContextBudgetSpec(
            tier = tier,
            elevatedFill = false,
            textColor = tokens.warn,
            ringColor = tokens.warn,
        )
        ContextBudgetTier.DANGER_ELEVATED -> ContextBudgetSpec(
            tier = tier,
            elevatedFill = true,
            textColor = tokens.danger,
            ringColor = tokens.danger,
        )
    }
}

internal fun resolveContextBudgetSpec(
    pct: Double?,
    stale: Boolean,
    hasAnyAlert: Boolean = false,
    night: Boolean,
    palette: String,
    paper: Boolean,
    visualPolicy: UiVisualPolicy = UiVisualPolicy.DEFAULT,
): ContextBudgetSpec = resolveContextBudgetSpec(
    pct = pct,
    stale = stale,
    hasAnyAlert = hasAnyAlert,
    tokens = resolveTopBarCompatSkinTokens(useEditorialSkin = paper, night = night, palette = palette),
    visualPolicy = visualPolicy,
)

/**
 * Pure surface specification for the de-boxed, lightweight chat top bar second row (ISS-196 / ISS-239).
 * Eliminates nested grey-on-glass pill boxes: model selector, subagent cluster, and calm/warn
 * context status sit directly on the floating top island separated by whisper hairline dividers,
 * while at most one colored-fill capsule lifts when context reaches >= 90% danger.
 */
internal data class ChatTopSummaryStripSurfaceSpec(
    val modelContainerFill: Color,
    val modelBorderWidthDp: Float,
    val contextContainerFill: Color,
    val contextBorderColor: Color,
    val contextBorderWidthDp: Float,
    val dividerColor: Color,
    val usesHairlineDividers: Boolean,
)

internal fun resolveChatTopSummaryStripSurfaceSpec(
    tokens: PocketSkinTokens,
    ctxElevated: Boolean,
    ctxColor: Color,
): ChatTopSummaryStripSurfaceSpec {
    val night = tokens.night
    val dividerColor = when {
        !tokens.floatingChrome -> tokens.divider
        night -> Color.White.copy(alpha = 0.14f)
        else -> tokens.inkPrimary.copy(alpha = 0.11f)
    }
    val contextFill = if (ctxElevated) {
        ctxColor.copy(alpha = if (night) 0.14f else 0.09f)
    } else {
        Color.Transparent
    }
    val showContextBorder = !tokens.floatingChrome && ctxElevated
    val contextBorderColor = if (showContextBorder) {
        ctxColor.copy(alpha = if (night) 0.30f else 0.24f)
    } else {
        Color.Transparent
    }
    return ChatTopSummaryStripSurfaceSpec(
        modelContainerFill = Color.Transparent,
        modelBorderWidthDp = 0f,
        contextContainerFill = contextFill,
        contextBorderColor = contextBorderColor,
        contextBorderWidthDp = if (showContextBorder) 0.65f else 0f,
        dividerColor = dividerColor,
        usesHairlineDividers = true,
    )
}

internal fun resolveChatTopSummaryStripSurfaceSpec(
    night: Boolean,
    palette: String,
    paper: Boolean,
    ctxElevated: Boolean,
    ctxColor: Color,
): ChatTopSummaryStripSurfaceSpec = resolveChatTopSummaryStripSurfaceSpec(
    tokens = resolveTopBarCompatSkinTokens(useEditorialSkin = paper, night = night, palette = palette),
    ctxElevated = ctxElevated,
    ctxColor = ctxColor,
)

private fun resolveTopBarCompatSkinTokens(
    useEditorialSkin: Boolean,
    night: Boolean,
    palette: String,
): PocketSkinTokens = PocketSkinRegistry
    .resolve(if (useEditorialSkin) "paper_journal" else "liquid_glass")
    .resolveTokens(night = night, palette = palette)
