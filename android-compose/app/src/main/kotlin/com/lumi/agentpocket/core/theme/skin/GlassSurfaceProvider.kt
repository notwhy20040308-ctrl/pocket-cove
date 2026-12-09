package com.lumi.agentpocket

import android.os.Build
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lumi.agentpocket.skin.glass.GlassLiveOverrides
import com.lumi.agentpocket.skin.glass.GlassMaterialSource
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState

internal object GlassSurfaceProvider : PocketSurfaceProvider {
    override val skinId: String = "liquid_glass"
    override val supportsLiveBackdrop: Boolean = true

    override fun resolveTokens(night: Boolean, palette: String): PocketSkinTokens =
        resolveGlassSkinTokens(night = night, palette = palette)

    @Composable
    override fun ScreenBackdrop(
        night: Boolean,
        palette: String,
        captureContent: Boolean,
        content: @Composable () -> Unit,
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            DreamyStaticBackdrop(
                nightMode = night,
                palette = palette,
                modifier = Modifier.fillMaxSize(),
            )
            content()
        }
    }

    @Composable
    override fun ViewportBackdropHost(
        tokens: PocketSkinTokens,
        captureContent: Boolean,
        provideScreenBackdrop: Boolean,
        content: @Composable (onScrollInProgressChanged: ((Boolean) -> Unit)?) -> Unit,
        overlay: @Composable BoxScope.() -> Unit,
    ) {
        val perfProfile = LocalPocketPerformanceProfile.current
        val backdropProvidedByShell = LocalBackdropProvidedByShell.current
        val hazeEnabled = captureContent &&
            tokens.floatingChrome &&
            tokens.supportsLiveBackdrop &&
            perfProfile.backdropCapture.enabled &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
        val hazeState = if (hazeEnabled) rememberHazeState() else null

        Box(modifier = Modifier.fillMaxSize()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .then(if (hazeState != null) Modifier.hazeSource(state = hazeState) else Modifier),
            ) {
                if (provideScreenBackdrop && !backdropProvidedByShell) {
                    ScreenBackdrop(
                        night = tokens.night,
                        palette = tokens.palette,
                        captureContent = false,
                    ) {
                        CompositionLocalProvider(
                            LocalPocketHazeState provides null,
                            content = { content(null) },
                        )
                    }
                } else {
                    CompositionLocalProvider(
                        LocalPocketHazeState provides null,
                        content = { content(null) },
                    )
                }
            }

            CompositionLocalProvider(
                LocalPocketHazeState provides hazeState,
            ) {
                PocketOverlayPortalHost(
                    modifier = Modifier.matchParentSize(),
                    content = overlay,
                )
            }
        }
    }

    @Composable
    override fun TopScrollEdge(
        statusTopDp: Dp,
        compact: Boolean,
        night: Boolean,
        palette: String,
        applyStatusFadeMask: Boolean,
    ) {
        if (!applyStatusFadeMask) return
        Box(modifier = Modifier.fillMaxSize()) {
            ProgressiveScrollEdgeTop(
                statusTopDp = statusTopDp,
                compact = compact,
                night = night,
                palette = palette,
                useLightweightFeather = Build.VERSION.SDK_INT < Build.VERSION_CODES.S,
            )
        }
    }

    @Composable
    override fun BottomScrollEdge(
        baseHeightDp: Dp,
        compact: Boolean,
        night: Boolean,
        palette: String,
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            ProgressiveScrollEdgeBottom(
                baseHeightDp = baseHeightDp,
                compact = compact,
                night = night,
                palette = palette,
            )
        }
    }

    override fun Modifier.statusFadeMask(statusTopDp: Dp, enabled: Boolean): Modifier =
        if (enabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            this.statusBarContentFadeMask(statusTopDp)
        } else {
            this
        }

    override fun Modifier.chromeContentFadeMask(
        statusTopDp: Dp,
        topEnabled: Boolean,
        navBottomDp: Dp,
        bottomEnabled: Boolean,
        topChromeHeightPx: () -> Int,
        bottomChromeHeightPx: () -> Int,
    ): Modifier = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && (topEnabled || bottomEnabled)) {
        this.chromeEdgeContentFadeMask(
            statusTopDp = statusTopDp,
            topEnabled = topEnabled,
            navBottomDp = navBottomDp,
            bottomEnabled = bottomEnabled,
            topChromeHeightPx = topChromeHeightPx,
            bottomChromeHeightPx = bottomChromeHeightPx,
        )
    } else {
        this
    }

    @Composable
    override fun Modifier.topChromeSurface(
        tokens: PocketSkinTokens,
        edgeLevel: () -> Int,
    ): Modifier = this.unifiedGlassSurface(
        level = UnifiedGlassLevel.CHROME,
        shape = tokens.islandShape,
        night = tokens.night,
        palette = tokens.palette,
        fallbackCornerDp = 24.dp,
    )

    @Composable
    override fun Modifier.composerChromeSurface(
        tokens: PocketSkinTokens,
        focused: Boolean,
        edgeLevel: () -> Int,
    ): Modifier = this.unifiedGlassSurface(
        level = UnifiedGlassLevel.CHROME,
        shape = tokens.islandShape,
        night = tokens.night,
        palette = tokens.palette,
        accent = tokens.accent,
        emphasized = focused,
        fallbackCornerDp = 24.dp,
    )

    @Composable
    override fun Modifier.composerInputSurface(
        tokens: PocketSkinTokens,
        focused: Boolean,
    ): Modifier = this

    @Composable
    override fun ChromeDivider(tokens: PocketSkinTokens) {
        HorizontalDivider(
            thickness = 0.5.dp,
            color = tokens.divider.copy(alpha = if (tokens.night) 0.24f else 0.45f),
        )
    }

    @Composable
    override fun Modifier.toolbarIconSurface(
        tokens: PocketSkinTokens,
        active: Boolean,
        danger: Boolean,
    ): Modifier = if (active || danger) {
        this
            .background(
                resolveComposerOrbCore(
                    night = tokens.night,
                    palette = tokens.palette,
                    active = active,
                    danger = danger,
                ),
            )
            .composerTopSpecularRim(
                shape = tokens.controlShape,
                night = tokens.night,
                accent = if (danger) tokens.danger else tokens.accent,
                emphasized = true,
            )
    } else {
        this
            .background(
                resolveComposerToolbarIconCore(
                    night = tokens.night,
                    palette = tokens.palette,
                    active = false,
                ),
            )
            .composerSubtleTopRim(
                shape = tokens.controlShape,
                night = tokens.night,
            )
    }

    @Composable
    override fun Modifier.cardSurface(
        tokens: PocketSkinTokens,
        note: Boolean,
        accentEdge: Color?,
        stackedShadow: Boolean,
    ): Modifier = cardSurface(
        tokens = tokens,
        note = note,
        accentEdge = accentEdge,
        stackedShadow = stackedShadow,
        shape = tokens.cardShape,
    )

    @Composable
    override fun Modifier.cardSurface(
        tokens: PocketSkinTokens,
        note: Boolean,
        accentEdge: Color?,
        stackedShadow: Boolean,
        shape: Shape,
    ): Modifier = this.unifiedGlassSurface(
        level = UnifiedGlassLevel.SURFACE,
        shape = shape,
        night = tokens.night,
        palette = tokens.palette,
        accent = accentEdge ?: if (note) tokens.accent else Color.Unspecified,
        emphasized = accentEdge != null || note,
        fallbackCornerDp = 20.dp,
    )

    @Composable
    override fun Modifier.chipSurface(
        tokens: PocketSkinTokens,
        tint: Color,
        selected: Boolean,
    ): Modifier = this.unifiedGlassSurface(
        level = UnifiedGlassLevel.SURFACE,
        shape = tokens.chipShape,
        night = tokens.night,
        palette = tokens.palette,
        accent = tint,
        emphasized = selected,
        fallbackCornerDp = 16.dp,
    )

    @Composable
    override fun Modifier.chipSurface(
        tokens: PocketSkinTokens,
        tint: Color,
        selected: Boolean,
        cornerRadius: Dp,
    ): Modifier = this.unifiedGlassSurface(
        level = UnifiedGlassLevel.SURFACE,
        shape = RoundedCornerShape(cornerRadius),
        night = tokens.night,
        palette = tokens.palette,
        accent = tint,
        emphasized = selected,
        fallbackCornerDp = cornerRadius,
    )

    @Composable
    override fun Modifier.messageSurface(
        tokens: PocketSkinTokens,
        shape: Shape,
        isUser: Boolean,
        highlighted: Boolean,
    ): Modifier {
        val liveRev = LocalGlassLiveRevision.current
        val liveMode = GlassLiveOverrides.modeFor(palette = tokens.palette, night = tokens.night)
        val userAccent = GlassMaterialSource.resolve(night = tokens.night, palette = tokens.palette).userBubbleAccent
        val bubble = this.chatBubbleGlass(
            shape = shape,
            night = tokens.night,
            isUser = isUser,
            accent = userAccent,
            highlighted = highlighted,
            palette = tokens.palette,
        )
        val showOverlay = tokens.palette == SNOWGLOBE_PALETTE_ID || liveMode?.hasSurfaceOverlay == true
        return if (showOverlay) {
            val intensity = if (isUser) {
                liveMode?.frostIntensityUserBubble ?: 0.45f
            } else {
                liveMode?.frostIntensityAssistantBubble ?: 0.72f
            }
            bubble.snowglobeFrozenGlassFinish(
                night = tokens.night,
                palette = tokens.palette,
                shape = shape,
                intensity = intensity,
                liveMode = liveMode,
                liveRevision = liveRev,
            )
        } else {
            bubble
        }
    }

    @Composable
    override fun Modifier.floatingOverlaySurface(
        tokens: PocketSkinTokens,
        tint: Color,
    ): Modifier = floatingOverlaySurface(tokens = tokens, tint = tint, shape = tokens.chipShape)

    @Composable
    override fun Modifier.floatingOverlaySurface(
        tokens: PocketSkinTokens,
        tint: Color,
        shape: Shape,
    ): Modifier = this.unifiedGlassSurface(
        level = UnifiedGlassLevel.CHROME,
        shape = shape,
        night = tokens.night,
        palette = tokens.palette,
        accent = tint,
        fallbackCornerDp = 20.dp,
        overTextOverlay = true,
    )

    @Composable
    override fun Modifier.sheetBackdropSurface(
        tokens: PocketSkinTokens,
        shape: Shape,
        hasWindowBlur: Boolean,
    ): Modifier = this.unifiedGlassSurface(
        level = UnifiedGlassLevel.MODAL,
        shape = shape,
        night = tokens.night,
        palette = tokens.palette,
        hasWindowBlurBehind = hasWindowBlur,
        fallbackCornerDp = tokens.sheetTopCorner,
    )

    @Composable
    override fun Modifier.groupedContainerSurface(
        tokens: PocketSkinTokens,
        cornerDp: Dp,
    ): Modifier {
        val shape = if (cornerDp != Dp.Unspecified) {
            RoundedCornerShape(cornerDp)
        } else {
            tokens.cardShape
        }
        return this.unifiedGlassSurface(
            level = UnifiedGlassLevel.SURFACE,
            shape = shape,
            night = tokens.night,
            palette = tokens.palette,
            fallbackCornerDp = if (cornerDp != Dp.Unspecified) cornerDp else 20.dp,
        )
    }

    @Composable
    override fun Modifier.menuOverlaySurface(
        tokens: PocketSkinTokens,
        shape: Shape,
    ): Modifier {
        val inPortal = LocalPocketOverlayPortal.current != null
        val policy = LocalRenderPolicy.current
        val hasPopupBlur = !inPortal && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            (policy.allowWindowBlur || policy.allowDownsampledOpticalBackdrop)
        if (hasPopupBlur) {
            ApplyGlassPopupWindowBlur(blurRadiusDp = 20.dp)
        }
        return this.unifiedGlassSurface(
            level = UnifiedGlassLevel.MODAL,
            shape = shape,
            night = tokens.night,
            palette = tokens.palette,
            hasWindowBlurBehind = hasPopupBlur,
            fallbackCornerDp = 20.dp,
        )
    }

    @Composable
    override fun Modifier.controlPillSurface(
        tokens: PocketSkinTokens,
        shape: Shape,
        active: Boolean,
        tint: Color,
    ): Modifier = this.unifiedGlassSurface(
        level = UnifiedGlassLevel.SURFACE,
        shape = shape,
        night = tokens.night,
        palette = tokens.palette,
        accent = tint,
        emphasized = active,
        fallbackCornerDp = 16.dp,
    )

    @Composable
    override fun BottomSheet(
        onDismiss: () -> Unit,
        tokens: PocketSkinTokens,
        preset: GlassSheetPreset,
        fullBleedTop: Boolean,
        content: @Composable ColumnScope.() -> Unit,
    ) {
        val policy = LocalRenderPolicy.current
        StableGlassBottomSheet(
            onDismissRequest = onDismiss,
            night = tokens.night,
            palette = tokens.palette,
            cornerRadius = tokens.sheetTopCorner,
            contentColor = tokens.inkPrimary,
            fullBleedTop = fullBleedTop,
            preset = preset,
            windowBlur = policy.allowWindowBlur || policy.allowDownsampledOpticalBackdrop,
            content = content,
        )
    }

    @Composable
    override fun AdaptiveBottomSheet(
        onDismiss: () -> Unit,
        tokens: PocketSkinTokens,
        cornerRadius: Dp,
        contentColor: Color,
        peekFraction: Float?,
        fullBleedTop: Boolean,
        interceptBackPress: Boolean,
        onBackPress: (() -> Unit)?,
        animateEntrance: Boolean,
        preset: GlassSheetPreset,
        containerColor: Color,
        entranceTravel: Dp?,
        windowBlur: Boolean,
        content: @Composable ColumnScope.() -> Unit,
    ) {
        val policy = LocalRenderPolicy.current
        StableGlassBottomSheet(
            onDismissRequest = onDismiss,
            night = tokens.night,
            palette = tokens.palette,
            cornerRadius = cornerRadius,
            contentColor = contentColor,
            peekFraction = peekFraction,
            fullBleedTop = fullBleedTop,
            animateEntrance = animateEntrance,
            entranceTravel = entranceTravel,
            preset = preset,
            windowBlur = windowBlur && (policy.allowWindowBlur || policy.allowDownsampledOpticalBackdrop),
            containerColor = containerColor,
            content = content,
        )
    }

    @Composable
    override fun SheetCloseButton(
        tokens: PocketSkinTokens,
        onClick: () -> Unit,
    ) {
        SheetCloseButton(night = tokens.night, inkMain = tokens.inkPrimary, onClick = onClick)
    }

    @Composable
    override fun LocalIndicationOverride(
        tokens: PocketSkinTokens,
        content: @Composable () -> Unit,
    ) {
        val indication = remember(tokens.night) {
            GlassChromeIndication(if (tokens.night) Color.Black else Color.White)
        }
        CompositionLocalProvider(
            LocalIndication provides indication,
            content = content,
        )
    }
}
