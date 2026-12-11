package com.lumi.agentpocket

import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

/**
 * Pure geometry, scrim, drag-dismiss, and X/Y navigation state machine for the unified
 * Settings Bottom Sheet (ISS-200 / P-1G3 / P-1G7 Option A).
 *
 * Semantic contract (100% aligned with [ProjectHubSheet]):
 * - X-axis (in-sheet navigation): entering/leaving subpages slides horizontally inside a
 *   height-stable bottom drawer. Subpage `< 设置` pill and system Back only pop 1 level
 *   back to [SettingsDestination.Overview].
 * - Y-axis (1-step dismiss to Home): top-right `✕`, tapping the exposed top home scrim
 *   (~13% of screen height), or dragging down the handle/top bar past threshold ALWAYS
 *   dismisses the entire Settings drawer in 1 step from Overview or any subpage.
 */
internal object SettingsSheetSpec {
    const val SHEET_HEIGHT_FRACTION: Float = 0.87f
    const val TOP_EXPOSED_FRACTION: Float = 1f - SHEET_HEIGHT_FRACTION
    const val GLASS_TOP_CORNER_DP: Float = 28f
    const val PAPER_TOP_CORNER_DP: Float = 14f
    const val BOTTOM_CORNER_DP: Float = 0f

    const val DRAG_DISMISS_DISTANCE_FRACTION: Float = 0.24f
    const val DRAG_DISMISS_VELOCITY_PX_PER_SEC: Float = 1200f
    const val DRAG_SNAP_BACK_VELOCITY_PX_PER_SEC: Float = -900f

    fun topCornerDp(tokens: UiSkinTokens): Float = tokens.shapes.sheetTopCorner.value

    fun topCornerDp(paper: Boolean): Float =
        topCornerDp(BuiltInSkinsBootstrap.resolveSkinTokens(editorialSurface = paper, night = false))

    fun maxScrimAlpha(tokens: UiSkinTokens): Float = when {
        !tokens.capabilities.floatingChrome && tokens.night -> 0.60f
        !tokens.capabilities.floatingChrome -> 0.34f
        tokens.night -> 0.54f
        else -> 0.28f
    }

    fun maxScrimAlpha(night: Boolean, paper: Boolean): Float =
        maxScrimAlpha(BuiltInSkinsBootstrap.resolveSkinTokens(editorialSurface = paper, night = night))

    fun scrimAlpha(
        tokens: UiSkinTokens,
        offsetPx: Float,
        sheetHeightPx: Float,
        entered: Boolean
    ): Float {
        val fraction = when {
            sheetHeightPx > 1f && !offsetPx.isNaN() -> (1f - offsetPx / sheetHeightPx).coerceIn(0f, 1f)
            entered -> 1f
            else -> 0f
        }
        return maxScrimAlpha(tokens) * fraction
    }

    fun scrimAlpha(
        night: Boolean,
        paper: Boolean,
        offsetPx: Float,
        sheetHeightPx: Float,
        entered: Boolean
    ): Float = scrimAlpha(
        tokens = BuiltInSkinsBootstrap.resolveSkinTokens(editorialSurface = paper, night = night),
        offsetPx = offsetPx,
        sheetHeightPx = sheetHeightPx,
        entered = entered
    )

    fun shouldDismissOnDragRelease(
        offsetPx: Float,
        sheetHeightPx: Float,
        velocityYPxPerSec: Float
    ): Boolean {
        if (sheetHeightPx <= 1f || offsetPx.isNaN()) return false
        val clampedOffset = offsetPx.coerceIn(0f, sheetHeightPx)
        if (velocityYPxPerSec < DRAG_SNAP_BACK_VELOCITY_PX_PER_SEC) return false
        if (velocityYPxPerSec > DRAG_DISMISS_VELOCITY_PX_PER_SEC) return true
        return clampedOffset > sheetHeightPx * DRAG_DISMISS_DISTANCE_FRACTION
    }
}

internal enum class SettingsSheetNavDirection {
    Forward,
    Backward,
    Reset
}

internal enum class SettingsSheetDismissTrigger {
    CloseButton,
    TopScrimTap,
    DragHandleSwipe,
    SystemBackAtOverview
}

internal sealed interface SettingsSheetNavEvent {
    data class NavigateTo(val destination: SettingsDestination) : SettingsSheetNavEvent
    data object BackPillTap : SettingsSheetNavEvent
    data object SystemBack : SettingsSheetNavEvent
    data object CloseButtonTap : SettingsSheetNavEvent
    data object TopScrimTap : SettingsSheetNavEvent
    data class DragReleased(
        val offsetPx: Float,
        val sheetHeightPx: Float,
        val velocityYPxPerSec: Float
    ) : SettingsSheetNavEvent
}

internal sealed interface SettingsSheetNavOutcome {
    data class Stay(
        val nextDestination: SettingsDestination,
        val direction: SettingsSheetNavDirection
    ) : SettingsSheetNavOutcome

    data class DismissAll(
        val trigger: SettingsSheetDismissTrigger,
        val initialVelocityPxPerSec: Float = 0f
    ) : SettingsSheetNavOutcome
}

internal fun reduceSettingsSheetNavigation(
    current: SettingsDestination,
    event: SettingsSheetNavEvent
): SettingsSheetNavOutcome = when (event) {
    is SettingsSheetNavEvent.NavigateTo -> when {
        event.destination == current -> SettingsSheetNavOutcome.Stay(current, SettingsSheetNavDirection.Reset)
        event.destination == SettingsDestination.Overview ->
            SettingsSheetNavOutcome.Stay(SettingsDestination.Overview, SettingsSheetNavDirection.Backward)
        else -> SettingsSheetNavOutcome.Stay(event.destination, SettingsSheetNavDirection.Forward)
    }

    SettingsSheetNavEvent.BackPillTap -> {
        if (current == SettingsDestination.Overview) {
            SettingsSheetNavOutcome.Stay(SettingsDestination.Overview, SettingsSheetNavDirection.Reset)
        } else {
            SettingsSheetNavOutcome.Stay(SettingsDestination.Overview, SettingsSheetNavDirection.Backward)
        }
    }

    SettingsSheetNavEvent.SystemBack -> {
        if (current == SettingsDestination.Overview) {
            SettingsSheetNavOutcome.DismissAll(SettingsSheetDismissTrigger.SystemBackAtOverview)
        } else {
            SettingsSheetNavOutcome.Stay(SettingsDestination.Overview, SettingsSheetNavDirection.Backward)
        }
    }

    SettingsSheetNavEvent.CloseButtonTap ->
        SettingsSheetNavOutcome.DismissAll(SettingsSheetDismissTrigger.CloseButton)

    SettingsSheetNavEvent.TopScrimTap ->
        SettingsSheetNavOutcome.DismissAll(SettingsSheetDismissTrigger.TopScrimTap)

    is SettingsSheetNavEvent.DragReleased -> {
        if (SettingsSheetSpec.shouldDismissOnDragRelease(event.offsetPx, event.sheetHeightPx, event.velocityYPxPerSec)) {
            SettingsSheetNavOutcome.DismissAll(
                trigger = SettingsSheetDismissTrigger.DragHandleSwipe,
                initialVelocityPxPerSec = event.velocityYPxPerSec.coerceAtLeast(0f)
            )
        } else {
            SettingsSheetNavOutcome.Stay(current, SettingsSheetNavDirection.Reset)
        }
    }
}

/**
 * Stateless visual chrome state key for the settings sheet backdrop crossfade (ISS-189 / ISS-207).
 * Kept strictly separated from [SettingsDestination] page content so toggling skin, dark mode,
 * or palette never mounts duplicate [SaveableStateProvider] subtrees.
 */
internal data class SettingsChromeKey(
    val paper: Boolean,
    val night: Boolean,
    val palette: String,
    val skinId: String = ""
)

/**
 * Authoritative SaveableStateHolder ownership contract for the Settings Bottom Sheet (ISS-207).
 *
 * - Theme/skin transitions only crossfade the stateless backdrop shell keyed by [SettingsChromeKey].
 * - Page content lives in a single persistent [AnimatedContent] outside the theme [Crossfade],
 *   backed by one [SaveableStateHolder] whose keys are strictly [pageStateKey].
 * - As a result, rapid Glass <-> Paper / Day <-> Night / Palette switching can never register
 *   the same `"overview"` (or subpage) key twice, and always preserves the active destination.
 */
internal object SettingsSheetStateOwnership {
    fun pageStateKey(destination: SettingsDestination): String =
        "settings:${destination.name.lowercase()}"

    fun activePageStateKeys(
        visibleDestinations: Collection<SettingsDestination>,
        @Suppress("UNUSED_PARAMETER") activeChromeFrames: Collection<SettingsChromeKey>
    ): List<String> = visibleDestinations.distinct().map(::pageStateKey)

    fun destinationAfterSkinOrThemeSwitch(
        sheetOpen: Boolean,
        currentDestination: SettingsDestination
    ): SettingsDestination = if (sheetOpen) currentDestination else SettingsDestination.Overview
}
