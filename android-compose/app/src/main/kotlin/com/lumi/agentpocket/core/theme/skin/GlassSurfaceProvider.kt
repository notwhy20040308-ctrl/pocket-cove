package com.lumi.agentpocket

import android.os.Build
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import com.lumi.agentpocket.core.designsystem.glass.v2.GlassRendererV2State
import com.lumi.agentpocket.core.designsystem.glass.v2.LocalGlassRendererV2
import com.lumi.agentpocket.core.designsystem.glass.v2.LocalRootGlassRendererV2
import com.lumi.agentpocket.core.designsystem.glass.v2.captureGlassV2Backdrop
import com.lumi.agentpocket.core.designsystem.glass.v2.rememberGlassRendererV2State
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.graphics.toArgb
import java.util.concurrent.atomic.AtomicInteger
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberCombinedBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.lumi.agentpocket.skin.glass.GlassMaterialSource

private val nextV2CaptureOwnerSeq = AtomicInteger(0)

internal object GlassSurfaceProvider : PocketSurfaceProvider {
    override val skinId: String = "liquid_glass"
    override val isPaper: Boolean = false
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
        val bgBackdrop = if (captureContent && canCaptureGlassBackdrop()) rememberLayerBackdrop() else null
        Box(modifier = Modifier.fillMaxSize()) {
            DreamyStaticBackdrop(
                nightMode = night,
                palette = palette,
                modifier = Modifier
                    .fillMaxSize()
                    .then(if (bgBackdrop != null) Modifier.layerBackdrop(bgBackdrop) else Modifier),
            )
            CompositionLocalProvider(
                LocalBgBackdrop provides bgBackdrop,
                LocalContentBackdrop provides null,
                LocalGlassRendererV2 provides if (captureContent) LocalGlassRendererV2.current else null,
                content = content,
            )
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
        val captureKyant = captureContent && tokens.floatingChrome && tokens.supportsLiveBackdrop && canCaptureGlassBackdrop()
        val shellBackdrop = if (backdropProvidedByShell && captureKyant) LocalBgBackdrop.current else null
        val shellCaptureDemand = LocalShellChatBackdropDemand.current
        if (shellCaptureDemand != null && !provideScreenBackdrop) {
            SideEffect { shellCaptureDemand.value = captureKyant }
        }
        val captureViewportKyant = captureKyant && (provideScreenBackdrop || !backdropProvidedByShell || shellBackdrop != null)
        val contentBackdrop = if (captureViewportKyant) {
            (if (provideScreenBackdrop) LocalHomeBackdropTarget.current else null) ?: rememberLayerBackdrop()
        } else null
        val effectiveContentBackdrop = when {
            contentBackdrop == null -> null
            shellBackdrop != null -> rememberCombinedBackdrop(shellBackdrop, contentBackdrop)
            else -> contentBackdrop
        }

        val canDownsample = tokens.floatingChrome && tokens.supportsLiveBackdrop &&
            canCaptureDownsampledBackdrop() && perfProfile.backdropCapture.enabled
        val wantsGlassV2 = canDownsample &&
            perfProfile.backdropCapture.useGlassRendererV2 &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
        val glassV2Pair = if (wantsGlassV2) rememberGlassRendererV2State() else null
        val glassV2State = glassV2Pair?.first
        val isGlassV2RootHost = glassV2Pair?.second == true
        val wantsLiveV2Capture = captureContent && (provideScreenBackdrop || !backdropProvidedByShell)
        val captureOwnerId = remember { nextV2CaptureOwnerSeq.incrementAndGet() }
        DisposableEffect(glassV2State, wantsGlassV2, wantsLiveV2Capture, captureOwnerId) {
            if (glassV2State != null && wantsGlassV2 && wantsLiveV2Capture) {
                glassV2State.claimCaptureOwner(captureOwnerId)
            }
            onDispose {
                glassV2State?.releaseCaptureOwner(captureOwnerId)
            }
        }
        val activeCaptureOwnerId = glassV2State?.activeCaptureOwnerId ?: GlassRendererV2State.NO_CAPTURE_OWNER
        val ownsLiveV2Capture = glassV2State != null &&
            wantsGlassV2 &&
            !glassV2State.engineDegraded &&
            wantsLiveV2Capture &&
            activeCaptureOwnerId == captureOwnerId
        val awaitingInitialOwnership = glassV2State != null &&
            wantsGlassV2 &&
            !glassV2State.engineDegraded &&
            wantsLiveV2Capture &&
            !glassV2State.isCaptureOwnerRegistered(captureOwnerId)
        // In split-screen or nested overlays, the top-of-stack host owns zero-copy GLES 3.0 live OES
        // capture while any simultaneous secondary pane falls back cleanly to Api31DownsampledBackdrop.
        val glassV2Active = wantsGlassV2 &&
            glassV2State != null &&
            !glassV2State.engineDegraded &&
            (!wantsLiveV2Capture || ownsLiveV2Capture || awaitingInitialOwnership)

        val supportsDownsampled = canDownsample && !glassV2Active
        val downsampledBackdrop = if (supportsDownsampled) {
            rememberDownsampledBackdropState(scale = perfProfile.backdropCapture.scale)
        } else null
        val captureDownsampledNow = downsampledBackdrop != null && captureContent
        LaunchedEffect(downsampledBackdrop, captureDownsampledNow) {
            if (!captureDownsampledNow) {
                downsampledBackdrop?.resetRecordedFrame()
            }
        }
        val glowScale = LocalUiConfig.current.nightGlowScale
        val configuration = LocalConfiguration.current
        val densityPx = LocalDensity.current.density
        val isLandscape = configuration.screenWidthDp >= configuration.screenHeightDp
        val baseColorsForDownsampled = if (captureDownsampledNow) {
            remember(tokens.palette, tokens.night, glowScale) {
                DreamColors.backdropSpec(palette = tokens.palette, nightMode = tokens.night, nightGlowScale = glowScale).baseGradient
            }
        } else null
        val needsBaseBitmap = captureDownsampledNow || (glassV2Active && (isGlassV2RootHost || ownsLiveV2Capture))
        val silkCacheRev = SilkBackdropBitmapCache.revision
        val agslSpecForBase = if (needsBaseBitmap) {
            remember(tokens.palette, tokens.night, glowScale) {
                DreamColors.agslSpec(palette = tokens.palette, nightMode = tokens.night, nightGlowScale = glowScale)
            }
        } else null
        val baseBitmapForDownsampled = if (agslSpecForBase != null) {
            // Subscribe to SilkBackdropBitmapCache.revision so async API 31/32 bitmap bake
            // immediately refreshes the backdrop once ready (P-2LV P2).
            remember(agslSpecForBase, isLandscape, silkCacheRev) {
                SilkBackdropBitmapCache.get(agslSpecForBase, isLandscape)
            }
        } else null
        val baseAndroidBitmapForV2 = remember(baseBitmapForDownsampled, glassV2Active) {
            if (glassV2Active) baseBitmapForDownsampled?.asAndroidBitmap() else null
        }
        val fallbackBgArgbForV2 = agslSpecForBase?.baseColor?.toArgb()
            ?: if (tokens.night) 0xFF0A1224.toInt() else 0xFFDCEBFF.toInt()
        SideEffect {
            if (glassV2State != null) {
                glassV2State.updateEnvironment(
                    isRootHost = isGlassV2RootHost,
                    enabled = wantsGlassV2,
                    pauseDuringScroll = perfProfile.backdropCapture.pauseDuringScroll,
                    density = densityPx,
                    night = tokens.night,
                    palette = tokens.palette,
                    accent = tokens.accent,
                    baseBitmap = baseAndroidBitmapForV2,
                    baseRevision = silkCacheRev,
                )
            }
        }
        val onScrollChanged: ((Boolean) -> Unit)? = remember(downsampledBackdrop, glassV2State, glassV2Active, captureOwnerId) {
            when {
                glassV2Active -> { scrolling: Boolean -> glassV2State.updateScrollInProgress(scrolling, captureOwnerId) }
                downsampledBackdrop != null -> { scrolling: Boolean -> downsampledBackdrop.updateScrollInProgress(scrolling) }
                else -> null
            }
        }
        val typingSignal: (() -> Unit)? = remember(downsampledBackdrop, glassV2State, glassV2Active) {
            when {
                glassV2Active -> { { glassV2State.markTypingActivity() } }
                downsampledBackdrop != null -> { { downsampledBackdrop.markTypingActivity() } }
                else -> null
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .then(
                    if (glassV2Active && isGlassV2RootHost) {
                        Modifier.onPlaced { coords ->
                            val pos = coords.positionInRoot()
                            glassV2State.updateRootBounds(
                                leftPx = pos.x,
                                topPx = pos.y,
                                widthPx = coords.size.width.toFloat(),
                                heightPx = coords.size.height.toFloat(),
                            )
                        }
                    } else Modifier
                ),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .then(if (contentBackdrop != null) Modifier.layerBackdrop(contentBackdrop) else Modifier)
                    .then(
                        if (glassV2Active && ownsLiveV2Capture && glassV2State != null) {
                            Modifier.captureGlassV2Backdrop(
                                state = glassV2State,
                                captureOwnerId = captureOwnerId,
                                enabled = captureContent,
                                night = tokens.night,
                                baseBackdropBitmap = baseAndroidBitmapForV2,
                                fallbackBgArgb = fallbackBgArgbForV2,
                                budget = perfProfile.backdropCapture,
                            )
                        } else Modifier
                    )
                    .then(
                        if (downsampledBackdrop != null) {
                            Modifier.captureDownsampledBackdrop(
                                state = downsampledBackdrop,
                                night = tokens.night,
                                enabled = captureDownsampledNow,
                                baseBackdropColors = baseColorsForDownsampled,
                                baseBackdropBitmap = baseBitmapForDownsampled,
                                budget = perfProfile.backdropCapture,
                                includeForegroundContent = true,
                            )
                        } else Modifier
                    ),
            ) {
                val contentObserver = when {
                    glassV2Active && captureContent -> glassV2State
                    downsampledBackdrop != null && captureContent -> downsampledBackdrop
                    else -> LocalViewportSurfaceObserver.current
                }
                val sharedV2Root = if (glassV2Active) glassV2State else null
                val isolateContentLayer = (glassV2Active && ownsLiveV2Capture && glassV2State != null) || captureDownsampledNow
                val contentWrapperModifier = if (isolateContentLayer) {
                    Modifier.fillMaxSize().graphicsLayer {}
                } else {
                    Modifier.fillMaxSize()
                }
                Box(modifier = contentWrapperModifier) {
                    if (provideScreenBackdrop && !backdropProvidedByShell) {
                        ScreenBackdrop(
                            night = tokens.night,
                            palette = tokens.palette,
                            captureContent = captureKyant,
                        ) {
                            CompositionLocalProvider(
                                LocalDownsampledBackdrop provides null,
                                LocalGlassRendererV2 provides null,
                                LocalRootGlassRendererV2 provides sharedV2Root,
                                LocalViewportSurfaceObserver provides contentObserver,
                                content = { content(onScrollChanged) },
                            )
                        }
                    } else {
                        CompositionLocalProvider(
                            LocalBgBackdrop provides shellBackdrop,
                            LocalContentBackdrop provides null,
                            LocalDownsampledBackdrop provides null,
                            LocalGlassRendererV2 provides null,
                            LocalRootGlassRendererV2 provides sharedV2Root,
                            LocalViewportSurfaceObserver provides contentObserver,
                            content = { content(onScrollChanged) },
                        )
                    }
                }
            }

            CompositionLocalProvider(
                LocalBgBackdrop provides shellBackdrop,
                LocalContentBackdrop provides effectiveContentBackdrop,
                LocalDownsampledBackdrop provides downsampledBackdrop?.takeIf { captureDownsampledNow },
                LocalRootGlassRendererV2 provides (if (glassV2Active) glassV2State else null),
                LocalGlassRendererV2 provides (if (glassV2Active && captureContent) glassV2State else null),
                LocalViewportSurfaceObserver provides null,
                LocalTypingActivitySignal provides (typingSignal ?: LocalTypingActivitySignal.current),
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
                accent = if (danger) DreamColors.Danger else tokens.accent,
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
    override fun Modifier.messageSurface(
        tokens: PocketSkinTokens,
        shape: Shape,
        isUser: Boolean,
        highlighted: Boolean,
        bubbleStyle: ChatPackBubbleStyle?,
        packInk: Color?,
    ): Modifier {
        val userAccent = GlassMaterialSource.resolve(night = tokens.night, palette = tokens.palette).userBubbleAccent
        if (bubbleStyle == null && packInk == null) {
            return this.chatBubbleGlass(
                shape = shape,
                night = tokens.night,
                isUser = isUser,
                accent = userAccent,
                highlighted = highlighted,
                palette = tokens.palette,
            )
        }
        return this.then(
            bubbleStyle.messageSurface(
                native = GlassChatSurfaces,
                shape = shape,
                night = tokens.night,
                user = isUser,
                accent = userAccent,
                highlighted = highlighted,
                packInk = packInk,
            )
        )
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
            frostedBackdrop = LocalContentBackdrop.current ?: LocalBgBackdrop.current,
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
            frostedBackdrop = LocalContentBackdrop.current ?: LocalBgBackdrop.current,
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
