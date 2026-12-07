package com.lumi.agentpocket

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lumi.agentpocket.ui.contract.surface.UiSurfaceRole

@Stable
internal interface PocketSurfaceProvider {
    val skinId: String
    val isPaper: Boolean
    val supportsLiveBackdrop: Boolean
        get() = !isPaper

    fun resolveTokens(night: Boolean, palette: String): PocketSkinTokens

    @Composable
    fun ScreenBackdrop(
        night: Boolean,
        palette: String,
        captureContent: Boolean,
        content: @Composable () -> Unit,
    )

    /**
     * Skin-owned backdrop stage separating captured viewport content from floating chrome/overlays.
     * UI shells & screens (`PadWorkbenchShell`, `UnifiedChatScreen`, `UnifiedHomeScreen`) call ONLY
     * this contract and never import or manage `Backdrop` / `captureDownsampledBackdrop` directly.
     */
    @Composable
    fun ViewportBackdropHost(
        tokens: PocketSkinTokens,
        captureContent: Boolean = true,
        provideScreenBackdrop: Boolean = false,
        content: @Composable (onScrollInProgressChanged: ((Boolean) -> Unit)?) -> Unit,
        overlay: @Composable BoxScope.() -> Unit,
    ) {
        PocketOverlayPortalHost {
            if (provideScreenBackdrop) {
                ScreenBackdrop(
                    night = tokens.night,
                    palette = tokens.palette,
                    captureContent = false,
                ) {
                    content(null)
                }
            } else {
                content(null)
            }
            overlay()
        }
    }

    @Composable
    fun TopScrollEdge(
        statusTopDp: Dp,
        compact: Boolean,
        night: Boolean,
        palette: String,
        applyStatusFadeMask: Boolean,
    )

    @Composable
    fun BottomScrollEdge(
        baseHeightDp: Dp,
        compact: Boolean,
        night: Boolean,
        palette: String,
    )

    fun Modifier.statusFadeMask(statusTopDp: Dp, enabled: Boolean): Modifier

    fun Modifier.chromeContentFadeMask(
        statusTopDp: Dp,
        topEnabled: Boolean,
        navBottomDp: Dp = 0.dp,
        bottomEnabled: Boolean = false,
        topChromeHeightPx: () -> Int = { 0 },
        bottomChromeHeightPx: () -> Int = { 0 },
    ): Modifier = statusFadeMask(statusTopDp = statusTopDp, enabled = topEnabled)

    @Composable
    fun Modifier.topChromeSurface(
        tokens: PocketSkinTokens,
        edgeLevel: () -> Int,
    ): Modifier

    @Composable
    fun Modifier.composerChromeSurface(
        tokens: PocketSkinTokens,
        focused: Boolean,
        edgeLevel: () -> Int,
    ): Modifier

    @Composable
    fun Modifier.composerInputSurface(
        tokens: PocketSkinTokens,
        focused: Boolean,
    ): Modifier

    @Composable
    fun ChromeDivider(tokens: PocketSkinTokens)

    @Composable
    fun Modifier.toolbarIconSurface(
        tokens: PocketSkinTokens,
        active: Boolean,
        danger: Boolean,
    ): Modifier

    @Composable
    fun Modifier.toolbarIconSurface(
        tokens: PocketSkinTokens,
        active: Boolean,
    ): Modifier = toolbarIconSurface(
        tokens = tokens,
        active = active,
        danger = false,
    )

    @Composable
    fun Modifier.cardSurface(
        tokens: PocketSkinTokens,
        note: Boolean,
        accentEdge: Color?,
        stackedShadow: Boolean,
    ): Modifier

    @Composable
    fun Modifier.cardSurface(
        tokens: PocketSkinTokens,
        note: Boolean = false,
        accentEdge: Color? = null,
        stackedShadow: Boolean = false,
        shape: Shape,
    ): Modifier = if (shape == tokens.cardShape) {
        cardSurface(
            tokens = tokens,
            note = note,
            accentEdge = accentEdge,
            stackedShadow = stackedShadow,
        )
    } else {
        this.clip(shape).cardSurface(
            tokens = tokens,
            note = note,
            accentEdge = accentEdge,
            stackedShadow = stackedShadow,
        )
    }

    @Composable
    fun Modifier.cardSurface(
        tokens: PocketSkinTokens,
    ): Modifier = cardSurface(
        tokens = tokens,
        note = false,
        accentEdge = null,
        stackedShadow = false,
        shape = tokens.cardShape,
    )

    @Composable
    fun Modifier.chipSurface(
        tokens: PocketSkinTokens,
        tint: Color,
        selected: Boolean,
    ): Modifier

    @Composable
    fun Modifier.messageSurface(
        tokens: PocketSkinTokens,
        shape: Shape,
        isUser: Boolean,
        highlighted: Boolean,
        bubbleStyle: ChatPackBubbleStyle?,
        packInk: Color?,
    ): Modifier

    @Composable
    fun Modifier.messageSurface(
        tokens: PocketSkinTokens,
        shape: Shape,
        isUser: Boolean,
        highlighted: Boolean,
    ): Modifier = messageSurface(
        tokens = tokens,
        shape = shape,
        isUser = isUser,
        highlighted = highlighted,
        bubbleStyle = null,
        packInk = null,
    )

    @Composable
    fun Modifier.floatingOverlaySurface(
        tokens: PocketSkinTokens,
        tint: Color,
    ): Modifier

    @Composable
    fun Modifier.floatingOverlaySurface(
        tokens: PocketSkinTokens,
        tint: Color,
        shape: Shape,
    ): Modifier = floatingOverlaySurface(tokens = tokens, tint = tint)

    /**
     * Full sheet backdrop shell surface (used by Settings, Project Hub, Fridge, and bottom sheets)
     * so every skin plugin owns modal backdrop material, veil, sheen/grain, and rim uniformly.
     */
    @Composable
    fun Modifier.sheetBackdropSurface(
        tokens: PocketSkinTokens,
        shape: Shape,
        hasWindowBlur: Boolean = false,
    ): Modifier = this.cardSurface(tokens = tokens)

    /**
     * Centered floating modal dialog backdrop surface owned by the active skin.
     */
    @Composable
    fun Modifier.dialogBackdropSurface(
        tokens: PocketSkinTokens,
        shape: Shape = tokens.dialogShape,
        hasWindowBlur: Boolean = false,
    ): Modifier = this.sheetBackdropSurface(
        tokens = tokens,
        shape = shape,
        hasWindowBlur = hasWindowBlur,
    )

    /**
     * Grouped section/list container surface (used by AdaptiveSurfaceCards across Settings, Hub,
     * Permissions, Quota, and Fridge) delegating 100% of container material to the active skin.
     */
    @Composable
    fun Modifier.groupedContainerSurface(
        tokens: PocketSkinTokens,
        cornerDp: Dp = Dp.Unspecified,
    ): Modifier = this.cardSurface(tokens = tokens, note = false, accentEdge = null, stackedShadow = true)

    /**
     * Floating dropdown / overflow menu popover surface owned by the active skin.
     */
    @Composable
    fun Modifier.menuOverlaySurface(
        tokens: PocketSkinTokens,
        shape: Shape = tokens.dialogShape,
    ): Modifier = this.floatingOverlaySurface(tokens = tokens, tint = tokens.accent, shape = shape)

    /**
     * Interactive pill / back button / filter control surface owned by the active skin.
     */
    @Composable
    fun Modifier.controlPillSurface(
        tokens: PocketSkinTokens,
        shape: Shape = tokens.chipShape,
        active: Boolean = false,
        tint: Color = tokens.accent,
    ): Modifier = this.chipSurface(tokens = tokens, tint = tint, selected = active)

    /**
     * Recessed code / diff / quote block container surface owned by the active skin.
     */
    @Composable
    fun Modifier.codeBlockSurface(
        tokens: PocketSkinTokens,
        shape: Shape = tokens.cardShape,
    ): Modifier = this
        .clip(shape)
        .background(tokens.insetBg)
        .border(0.75.dp, tokens.divider, shape)

    /**
     * Four-tier unified surface entry (`CHROME` / `CARD` / `INSET` / `MODAL`) (P-2ON).
     * Feature widgets select only a semantic [UiSurfaceRole]; all glass blur, curved bevels,
     * paper texture, elevation, and tinting remain encapsulated inside the active skin plugin.
     */
    @Composable
    fun Modifier.surfaceRole(
        role: UiSurfaceRole,
        tokens: PocketSkinTokens,
        shape: Shape? = null,
        tint: Color = Color.Unspecified,
        active: Boolean = false,
    ): Modifier = when (role) {
        UiSurfaceRole.CHROME -> this.floatingOverlaySurface(
            tokens = tokens,
            tint = tint,
            shape = shape ?: tokens.islandShape,
        )
        UiSurfaceRole.CARD -> this.cardSurface(
            tokens = tokens,
            note = false,
            accentEdge = if (active && tint != Color.Unspecified) tint else null,
            stackedShadow = active,
            shape = shape ?: tokens.cardShape,
        )
        UiSurfaceRole.INSET -> if (tint != Color.Unspecified) {
            this.tintedBadgeSurface(
                tokens = tokens,
                tone = tint,
                selected = active,
                shape = shape ?: tokens.inputShape,
            )
        } else {
            this.codeBlockSurface(
                tokens = tokens,
                shape = shape ?: tokens.inputShape,
            )
        }
        UiSurfaceRole.MODAL -> this.sheetBackdropSurface(
            tokens = tokens,
            shape = shape ?: tokens.dialogShape,
            hasWindowBlur = false,
        )
    }

    /**
     * Semantic status/category badge surface using skin-owned soft tint without hardcoded Color.copy alphas.
     */
    @Composable
    fun Modifier.tintedBadgeSurface(
        tokens: PocketSkinTokens,
        tone: Color = tokens.accent,
        selected: Boolean = false,
        shape: Shape = tokens.badgeShape,
    ): Modifier = this
        .clip(shape)
        .background(tokens.softTint(tone, strong = selected))
        .border(
            width = if (selected) 1.dp else 0.75.dp,
            color = tone.copy(alpha = if (selected) 0.45f else 0.24f),
            shape = shape,
        )

    @Composable
    fun BottomSheet(
        onDismiss: () -> Unit,
        tokens: PocketSkinTokens,
        preset: GlassSheetPreset,
        fullBleedTop: Boolean,
        content: @Composable ColumnScope.() -> Unit,
    )

    @Composable
    fun BottomSheet(
        onDismiss: () -> Unit,
        tokens: PocketSkinTokens,
        content: @Composable ColumnScope.() -> Unit,
    ) = BottomSheet(
        onDismiss = onDismiss,
        tokens = tokens,
        preset = GlassSheetPreset.DENSE_READER,
        fullBleedTop = false,
        content = content,
    )

    @Composable
    fun AdaptiveBottomSheet(
        onDismiss: () -> Unit,
        tokens: PocketSkinTokens,
        cornerRadius: Dp = tokens.sheetTopCorner,
        contentColor: Color = tokens.inkPrimary,
        peekFraction: Float? = null,
        fullBleedTop: Boolean = false,
        interceptBackPress: Boolean = false,
        onBackPress: (() -> Unit)? = null,
        animateEntrance: Boolean = true,
        preset: GlassSheetPreset = GlassSheetPreset.DENSE_READER,
        containerColor: Color = Color.Unspecified,
        entranceTravel: Dp? = null,
        windowBlur: Boolean = true,
        content: @Composable ColumnScope.() -> Unit,
    ) {
        BottomSheet(
            onDismiss = onDismiss,
            tokens = tokens,
            preset = preset,
            fullBleedTop = fullBleedTop,
            content = content,
        )
    }

    @Composable
    fun SheetCloseButton(
        tokens: PocketSkinTokens,
        onClick: () -> Unit,
    ) {
        SheetCloseButton(night = tokens.night, inkMain = tokens.inkPrimary, onClick = onClick)
    }

    @Composable
    fun LocalIndicationOverride(
        tokens: PocketSkinTokens,
        content: @Composable () -> Unit,
    ) {
        content()
    }
}

internal val LocalPocketSurfaceProvider = staticCompositionLocalOf<PocketSurfaceProvider> {
    GlassSurfaceProvider
}

/**
 * Set to `true` by multi-pane shells (such as [PadWorkbenchShell]) that already mount a
 * full-window [PocketSurfaceProvider.ScreenBackdrop], so nested screens like
 * [UnifiedChatScreen] avoid painting a redundant second backdrop and vertical color seam.
 */
internal val LocalBackdropProvidedByShell = staticCompositionLocalOf { false }

/**
 * Set to `true` when an enclosing shell (such as [PadWorkbenchShell] or medium-width
 * [AdaptiveWorkbenchShell]) has already applied top status-bar / safe-drawing inset padding,
 * so nested screens like [UnifiedChatScreen] treat `statusTopDp` as `0.dp` and never draw a
 * second status-bar feather/scrim over the FPS badge or top chat line.
 */
internal val LocalTopStatusInsetConsumed = staticCompositionLocalOf { false }

/**
 * Skin-agnostic signal invoked by text inputs on keystrokes / focus changes so active live-blur
 * skins can pause offscreen backdrop re-recording during typing without exposing skin internals
 * to composer UI components.
 */
internal val LocalTypingActivitySignal = staticCompositionLocalOf<(() -> Unit)?> { null }

internal enum class ViewportContentKind {
    USER_BUBBLE,
    ASSISTANT_PROSE,
    TOOL_CARD,
    CODE_BLOCK,
    MEDIA_CARD,
    SURFACE_CARD,
}

@androidx.compose.runtime.Immutable
internal data class ViewportContentRegion(
    val leftFraction: Float,
    val rightFraction: Float,
    val topInRootPx: Float,
    val bottomInRootPx: Float,
    val kind: ViewportContentKind,
    val lineCountHint: Int = 1,
    val densityHint: Float = 0.5f,
    val accentMix: Float = 0f,
)

internal fun interface ViewportSurfaceObserver {
    fun onViewportRegionsChanged(
        paneKey: String,
        viewportLeftInRootPx: Float,
        viewportTopInRootPx: Float,
        viewportWidthPx: Float,
        viewportHeightPx: Float,
        regions: List<ViewportContentRegion>,
    )
}

/**
 * Skin-agnostic observer populated by scroll viewports so active surface skins can mirror coarse
 * visible layout blocks without re-recording Compose content trees.
 */
internal val LocalViewportSurfaceObserver = staticCompositionLocalOf<ViewportSurfaceObserver?> { null }
