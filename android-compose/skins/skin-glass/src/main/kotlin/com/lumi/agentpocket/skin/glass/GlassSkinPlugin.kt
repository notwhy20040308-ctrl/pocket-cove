package com.lumi.agentpocket.skin.glass

import android.os.Build
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberCombinedBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.capsule.ContinuousRoundedRectangle
import com.lumi.agentpocket.skin.glass.backdrop.DreamyStaticSkyBackdrop
import com.lumi.agentpocket.skin.glass.backdrop.ProgressiveScrollEdgeBottom
import com.lumi.agentpocket.skin.glass.backdrop.ProgressiveScrollEdgeTop
import com.lumi.agentpocket.skin.glass.backdrop.SilkBackdropBitmapCache
import com.lumi.agentpocket.skin.glass.backdrop.chromeEdgeContentFadeMask
import com.lumi.agentpocket.skin.glass.backdrop.shouldUseOffscreenChromeContentFade
import com.lumi.agentpocket.skin.glass.river.RiverCurrentOverlay
import com.lumi.agentpocket.skin.glass.river.RiverStaticSky
import com.lumi.agentpocket.skin.glass.river.rememberRiverScene
import com.lumi.agentpocket.skin.glass.snowglobe.SNOWGLOBE_PALETTE_ID
import com.lumi.agentpocket.skin.glass.snowglobe.SnowglobeParticleOverlay
import com.lumi.agentpocket.skin.glass.snowglobe.isSnowglobeSeasonalBackdrop
import com.lumi.agentpocket.skin.glass.snowglobe.snowglobeFrozenGlassFinish
import com.lumi.agentpocket.skin.glass.surface.AppliedGlassWindowBlur
import com.lumi.agentpocket.skin.glass.surface.GlassChromeIndication
import com.lumi.agentpocket.skin.glass.surface.GlassHazeSourceBackingMode
import com.lumi.agentpocket.skin.glass.surface.GlassScrollMotionGate
import com.lumi.agentpocket.skin.glass.surface.GlassShellBackdropCapture
import com.lumi.agentpocket.skin.glass.surface.HAZE_SCROLL_SETTLE_RESUME_MS
import com.lumi.agentpocket.skin.glass.surface.HazeScrollBlurStateMachine
import com.lumi.agentpocket.skin.glass.surface.HazeScrollTransitionAction
import com.lumi.agentpocket.skin.glass.surface.LocalAppliedGlassWindowBlur
import com.lumi.agentpocket.skin.glass.surface.LocalGlassShellBackdrop
import com.lumi.agentpocket.skin.glass.surface.LocalInsideGlassHazeSource
import com.lumi.agentpocket.skin.glass.surface.LocalKyantBackdrop
import com.lumi.agentpocket.skin.glass.surface.LocalKyantBgBackdrop
import com.lumi.agentpocket.skin.glass.surface.LocalPocketHazeState
import com.lumi.agentpocket.skin.glass.surface.UnifiedGlassLevel
import com.lumi.agentpocket.skin.glass.surface.chatBubbleGlass
import com.lumi.agentpocket.skin.glass.surface.composerSubtleTopRim
import com.lumi.agentpocket.skin.glass.surface.composerTopSpecularRim
import com.lumi.agentpocket.skin.glass.surface.dialogGlassSheetSurface
import com.lumi.agentpocket.skin.glass.surface.glassCurvedEdgeOverlay
import com.lumi.agentpocket.skin.glass.surface.liquidGlassSheetOverlay
import com.lumi.agentpocket.skin.glass.surface.resolveComposerOrbCore
import com.lumi.agentpocket.skin.glass.surface.resolveComposerToolbarIconCore
import com.lumi.agentpocket.skin.glass.surface.resolveFastGlassShape
import com.lumi.agentpocket.skin.glass.surface.resolveGlassHazeSourceBacking
import com.lumi.agentpocket.skin.glass.surface.resolveGlassSheetOpticalSpec
import com.lumi.agentpocket.skin.glass.surface.resolveShellBackdropReplayOffset
import com.lumi.agentpocket.skin.glass.surface.shouldEnableLiveHazeBackdrop
import com.lumi.agentpocket.skin.glass.surface.shouldObserveGlassScrollMotionGate
import com.lumi.agentpocket.skin.glass.surface.shouldSplitKyantStaticSkyAndContent
import com.lumi.agentpocket.skin.glass.surface.shouldSuspendLiveHazeDuringScroll
import com.lumi.agentpocket.skin.glass.surface.shouldUseKyantOpticalBackdrop
import com.lumi.agentpocket.skin.glass.surface.toGlassSheetPreset
import com.lumi.agentpocket.skin.glass.surface.unifiedGlassSurface
import com.lumi.agentpocket.ui.contract.host.LocalUiBackdropProvidedByShell
import com.lumi.agentpocket.ui.contract.host.LocalUiOverlayPortal
import com.lumi.agentpocket.ui.contract.host.LocalUiSkinDiagnosticHook
import com.lumi.agentpocket.ui.contract.host.UiOverlayPortalHost
import com.lumi.agentpocket.ui.contract.registry.UiSkinMeta
import com.lumi.agentpocket.ui.contract.registry.UiSkinPlugin
import com.lumi.agentpocket.ui.contract.render.LocalUiRenderPolicy
import com.lumi.agentpocket.ui.contract.render.UiSurfaceRoleId
import com.lumi.agentpocket.ui.contract.sheet.UiBottomSheetSpec
import com.lumi.agentpocket.ui.contract.sheet.UiSheetChromeSpec
import com.lumi.agentpocket.ui.contract.surface.UiBackdropRole
import com.lumi.agentpocket.ui.contract.surface.UiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private class GlassViewportScrollBlurHolder {
    val machine = HazeScrollBlurStateMachine()
    var resumeJob: Job? = null
    var gateHeld: Boolean = false
}

public object GlassUiSurfaceProvider : UiSurfaceProvider {
    override val skinId: String = GlassSkinManifest.SKIN_ID
    override val supportsLiveBackdrop: Boolean = true

    override fun resolveTokens(night: Boolean, palette: String): UiSkinTokens =
        resolveGlassUiSkinTokens(night = night, palette = palette)

    @Composable
    override fun ScreenBackdrop(
        tokens: UiSkinTokens,
        captureContent: Boolean,
        content: @Composable () -> Unit,
    ) {
        val insideHazeSource = LocalInsideGlassHazeSource.current
        val river = if (tokens.palette == GlassSkinManifest.RIVER) rememberRiverScene(tokens.night) else null
        val shellModifier = river?.observe(Modifier.fillMaxSize()) ?: Modifier.fillMaxSize()
        val renderPolicy = LocalUiRenderPolicy.current
        val isTablet = LocalConfiguration.current.smallestScreenWidthDp >= 600
        val liveBackdropEnabled = shouldEnableLiveHazeBackdrop(
            captureContent = true,
            floatingChrome = tokens.capabilities.floatingChrome,
            supportsLiveBackdrop = tokens.capabilities.supportsLiveBackdrop,
            renderPolicy = renderPolicy,
        )
        val useBgKyantOptical = shouldUseKyantOpticalBackdrop(
            liveBackdropEnabled = liveBackdropEnabled,
            isTablet = isTablet,
        )
        val bgKyantBackdrop = if (useBgKyantOptical) rememberLayerBackdrop() else null
        val recordForShellReuse = !insideHazeSource && liveBackdropEnabled
        val liveRev = GlassLiveOverrides.composeRevision
        val liveMode = remember(tokens.night, tokens.palette, liveRev) {
            GlassLiveOverrides.modeFor(palette = tokens.palette, night = tokens.night)
        }
        val showSnowglobeParticles = river == null && isSnowglobeSeasonalBackdrop(
            nightMode = tokens.night,
            palette = tokens.palette,
            liveMode = liveMode,
        )
        if (!recordForShellReuse) {
            Box(modifier = shellModifier) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .then(if (bgKyantBackdrop != null) Modifier.layerBackdrop(bgKyantBackdrop) else Modifier),
                ) {
                    if (river != null) {
                        RiverStaticSky(night = tokens.night, modifier = Modifier.fillMaxSize())
                    } else {
                        DreamyStaticSkyBackdrop(
                            nightMode = tokens.night,
                            palette = tokens.palette,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
                if (river != null) {
                    RiverCurrentOverlay(scene = river, modifier = Modifier.fillMaxSize())
                } else if (showSnowglobeParticles) {
                    SnowglobeParticleOverlay(
                        nightMode = tokens.night,
                        palette = tokens.palette,
                        liveMode = liveMode,
                        liveRevision = liveRev,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                if (bgKyantBackdrop != null) {
                    CompositionLocalProvider(LocalKyantBgBackdrop provides bgKyantBackdrop) {
                        content()
                    }
                } else {
                    content()
                }
            }
            return
        }

        val backdropLayer = rememberGraphicsLayer()
        var backdropRootOrigin by remember { mutableStateOf(Offset.Zero) }
        var backdropRecordedSize by remember { mutableStateOf(IntSize.Zero) }
        val shellCapture = remember(backdropLayer) {
            GlassShellBackdropCapture(
                layer = backdropLayer,
                readRootOrigin = { backdropRootOrigin },
                readRecordedSize = { backdropRecordedSize },
            )
        }
        Box(modifier = shellModifier) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .then(if (bgKyantBackdrop != null) Modifier.layerBackdrop(bgKyantBackdrop) else Modifier)
                    .onGloballyPositioned { backdropRootOrigin = it.positionInRoot() }
                    .onSizeChanged { backdropRecordedSize = it }
                    .drawWithContent {
                        // Observe SilkBackdropBitmapCache.revision so API < 33 async silk mesh
                        // completion re-records the shared shell GraphicsLayer once (ISS-379).
                        // Because Layer A1 (DreamyStaticSkyBackdrop) is static, this records ONCE
                        // on layout/theme change instead of 30 times/sec (P-40E).
                        val silkRev = SilkBackdropBitmapCache.revision
                        val activeLiveRev = GlassLiveOverrides.composeRevision
                        if (silkRev >= 0 && activeLiveRev.isNotEmpty() && size.width >= 1f && size.height >= 1f) {
                            backdropLayer.record {
                                this@drawWithContent.drawContent()
                            }
                            drawLayer(backdropLayer)
                        } else {
                            drawContent()
                        }
                    },
            ) {
                if (river != null) {
                    RiverStaticSky(night = tokens.night, modifier = Modifier.fillMaxSize())
                } else {
                    DreamyStaticSkyBackdrop(
                        nightMode = tokens.night,
                        palette = tokens.palette,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
            if (river != null) {
                RiverCurrentOverlay(scene = river, modifier = Modifier.fillMaxSize())
            } else if (showSnowglobeParticles) {
                SnowglobeParticleOverlay(
                    nightMode = tokens.night,
                    palette = tokens.palette,
                    liveMode = liveMode,
                    liveRevision = liveRev,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            CompositionLocalProvider(
                LocalGlassShellBackdrop provides shellCapture,
                LocalKyantBgBackdrop provides bgKyantBackdrop,
            ) {
                content()
            }
        }
    }

    @Composable
    override fun ViewportBackdropHost(
        tokens: UiSkinTokens,
        captureContent: Boolean,
        provideScreenBackdrop: Boolean,
        content: @Composable (onScrollInProgressChanged: ((Boolean) -> Unit)?) -> Unit,
        overlay: @Composable BoxScope.() -> Unit,
    ) {
        val renderPolicy = LocalUiRenderPolicy.current
        val backdropProvidedByShell = LocalUiBackdropProvidedByShell.current
        val isTablet = LocalConfiguration.current.smallestScreenWidthDp >= 600
        val hazeEnabled = shouldEnableLiveHazeBackdrop(
            captureContent = captureContent,
            floatingChrome = tokens.capabilities.floatingChrome,
            supportsLiveBackdrop = tokens.capabilities.supportsLiveBackdrop,
            renderPolicy = renderPolicy,
        )
        val useKyantOptical = shouldUseKyantOpticalBackdrop(
            liveBackdropEnabled = hazeEnabled,
            isTablet = isTablet,
        )
        val kyantBackdrop = if (useKyantOptical) rememberLayerBackdrop() else null
        val hazeState = if (hazeEnabled && !useKyantOptical) rememberHazeState() else null
        val suspendHazeOnScroll = hazeState != null && shouldSuspendLiveHazeDuringScroll(isTablet = isTablet)
        val suspendableHaze = if (suspendHazeOnScroll) hazeState else null
        val observeScrollMotion = shouldObserveGlassScrollMotionGate(
            suspendHazeOnScroll = suspendHazeOnScroll,
            useKyantOptical = kyantBackdrop != null,
        )
        val onScrollChanged: ((Boolean) -> Unit)? = if (observeScrollMotion) {
            val scrollScope = rememberCoroutineScope()
            val holderKey: Any = suspendableHaze ?: kyantBackdrop ?: Unit
            val holder = remember(holderKey) { GlassViewportScrollBlurHolder() }
            DisposableEffect(suspendableHaze, holder) {
                onDispose {
                    holder.resumeJob?.cancel()
                    holder.resumeJob = null
                    holder.machine.reset()
                    if (holder.gateHeld) {
                        holder.gateHeld = false
                        GlassScrollMotionGate.endScroll()
                    }
                    if (suspendableHaze != null && !suspendableHaze.blurEnabled) {
                        suspendableHaze.blurEnabled = true
                    }
                }
            }
            remember(suspendableHaze, scrollScope, holder) {
                { scrolling: Boolean ->
                    when (holder.machine.onScrollChanged(scrolling)) {
                        HazeScrollTransitionAction.SUSPEND_BLUR -> {
                            holder.resumeJob?.cancel()
                            holder.resumeJob = null
                            if (!holder.gateHeld) {
                                holder.gateHeld = true
                                GlassScrollMotionGate.beginScroll()
                            }
                            if (suspendableHaze != null && suspendableHaze.blurEnabled) {
                                suspendableHaze.blurEnabled = false
                            }
                        }
                        HazeScrollTransitionAction.SCHEDULE_RESUME_BLUR -> {
                            holder.resumeJob?.cancel()
                            holder.resumeJob = scrollScope.launch {
                                delay(HAZE_SCROLL_SETTLE_RESUME_MS)
                                if (holder.machine.onSettleTimerFired()) {
                                    if (holder.gateHeld) {
                                        holder.gateHeld = false
                                        GlassScrollMotionGate.endScroll()
                                    }
                                    if (suspendableHaze != null && !suspendableHaze.blurEnabled) {
                                        suspendableHaze.blurEnabled = true
                                    }
                                }
                            }
                        }
                        HazeScrollTransitionAction.NONE -> Unit
                    }
                }
            }
        } else {
            null
        }
        val shellBackdrop = LocalGlassShellBackdrop.current
        val backingMode = resolveGlassHazeSourceBacking(
            hazeEnabled = hazeEnabled,
            provideScreenBackdrop = provideScreenBackdrop,
            backdropProvidedByShell = backdropProvidedByShell,
            hasShellBackdropLayer = shellBackdrop != null,
        )
        val liveRev = GlassLiveOverrides.composeRevision
        val liveMode = remember(tokens.night, tokens.palette, liveRev) {
            GlassLiveOverrides.modeFor(palette = tokens.palette, night = tokens.night)
        }
        val showViewportSnowglobeParticles = provideScreenBackdrop &&
            tokens.palette != GlassSkinManifest.RIVER &&
            isSnowglobeSeasonalBackdrop(
                nightMode = tokens.night,
                palette = tokens.palette,
                liveMode = liveMode,
            )

        // API 33+ Phone zero-cascade split topology (ISS-445):
        // Layer A1 (static sky -> bgKyantBackdrop, 0fps) + Layer A2 (live snow/river OUTSIDE all captures)
        // + Layer B (transparent scrolling content -> contentKyantBackdrop, 0 idle invalidations)
        // + Layer C (floating CHROME/MODAL overlays sampling combinedChromeBackdrop = bg + content).
        if (shouldSplitKyantStaticSkyAndContent(useKyantOptical = kyantBackdrop != null, backingMode = backingMode)) {
            val river = if (tokens.palette == GlassSkinManifest.RIVER) rememberRiverScene(tokens.night) else null
            val bgKyantBackdrop = rememberLayerBackdrop()
            val contentKyantBackdrop = requireNotNull(kyantBackdrop)
            val combinedChromeBackdrop = rememberCombinedBackdrop(bgKyantBackdrop, contentKyantBackdrop)
            val hostModifier = river?.observe(Modifier.fillMaxSize()) ?: Modifier.fillMaxSize()
            Box(modifier = hostModifier) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .layerBackdrop(bgKyantBackdrop),
                ) {
                    if (river != null) {
                        RiverStaticSky(night = tokens.night, modifier = Modifier.fillMaxSize())
                    } else {
                        DreamyStaticSkyBackdrop(
                            nightMode = tokens.night,
                            palette = tokens.palette,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
                if (river != null) {
                    RiverCurrentOverlay(scene = river, modifier = Modifier.fillMaxSize())
                } else if (showViewportSnowglobeParticles) {
                    SnowglobeParticleOverlay(
                        nightMode = tokens.night,
                        palette = tokens.palette,
                        liveMode = liveMode,
                        liveRevision = liveRev,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .layerBackdrop(contentKyantBackdrop),
                ) {
                    CompositionLocalProvider(
                        LocalInsideGlassHazeSource provides true,
                        LocalPocketHazeState provides null,
                        LocalKyantBackdrop provides null,
                        LocalKyantBgBackdrop provides bgKyantBackdrop,
                        content = { content(onScrollChanged) },
                    )
                }
                CompositionLocalProvider(
                    LocalPocketHazeState provides null,
                    LocalKyantBackdrop provides combinedChromeBackdrop,
                    LocalKyantBgBackdrop provides bgKyantBackdrop,
                ) {
                    UiOverlayPortalHost(
                        modifier = Modifier.matchParentSize(),
                        content = overlay,
                    )
                }
            }
            return
        }

        val embedRiver = if (backingMode == GlassHazeSourceBackingMode.EMBED_SCREEN_BACKDROP &&
            tokens.palette == GlassSkinManifest.RIVER
        ) {
            rememberRiverScene(tokens.night)
        } else {
            null
        }
        val hostRootModifier = embedRiver?.observe(Modifier.fillMaxSize()) ?: Modifier.fillMaxSize()
        val hasCaptureLayer = kyantBackdrop != null || hazeState != null
        val hoistParticlesOutsideCapture = hasCaptureLayer &&
            (backingMode == GlassHazeSourceBackingMode.EMBED_SCREEN_BACKDROP ||
                backingMode == GlassHazeSourceBackingMode.REPLAY_SHELL_BACKDROP_LAYER) &&
            showViewportSnowglobeParticles

        Box(modifier = hostRootModifier) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .then(
                        when {
                            kyantBackdrop != null -> Modifier.layerBackdrop(kyantBackdrop)
                            hazeState != null -> Modifier.hazeSource(state = hazeState)
                            else -> Modifier
                        },
                    ),
            ) {
                when (backingMode) {
                    GlassHazeSourceBackingMode.EMBED_SCREEN_BACKDROP -> {
                        if (hasCaptureLayer) {
                            // Keep Haze/LayerBackdrop capture strictly free of 20-30fps snow invalidation (ISS-445).
                            Box(modifier = Modifier.fillMaxSize()) {
                                if (embedRiver != null) {
                                    RiverStaticSky(night = tokens.night, modifier = Modifier.fillMaxSize())
                                    RiverCurrentOverlay(scene = embedRiver, modifier = Modifier.fillMaxSize())
                                } else {
                                    DreamyStaticSkyBackdrop(
                                        nightMode = tokens.night,
                                        palette = tokens.palette,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                }
                                CompositionLocalProvider(
                                    LocalInsideGlassHazeSource provides true,
                                    LocalPocketHazeState provides null,
                                    LocalKyantBackdrop provides null,
                                    content = { content(onScrollChanged) },
                                )
                            }
                        } else {
                            CompositionLocalProvider(LocalInsideGlassHazeSource provides true) {
                                ScreenBackdrop(
                                    tokens = tokens,
                                    captureContent = false,
                                ) {
                                    CompositionLocalProvider(
                                        LocalPocketHazeState provides null,
                                        LocalKyantBackdrop provides null,
                                        content = { content(onScrollChanged) },
                                    )
                                }
                            }
                        }
                    }
                    GlassHazeSourceBackingMode.REPLAY_SHELL_BACKDROP_LAYER -> {
                        var hostRootOrigin by remember { mutableStateOf(Offset.Zero) }
                        val fallbackRecipe = remember(tokens.night, tokens.palette, liveRev) {
                            GlassMaterialSource.resolve(night = tokens.night, palette = tokens.palette)
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .onGloballyPositioned { hostRootOrigin = it.positionInRoot() }
                                .drawBehind {
                                    // Read liveRev, SilkBackdropBitmapCache.revision, shell recorded size,
                                    // and palette colors so cold-start async silk mesh completion & theme
                                    // swaps immediately refresh the HazeSource capture layer on Tablet panes.
                                    val silkRev = SilkBackdropBitmapCache.revision
                                    val shellSize = shellBackdrop?.readRecordedSize() ?: IntSize.Zero
                                    val fallbackTop = fallbackRecipe.backdropBaseTop
                                    val layer = shellBackdrop?.layer
                                    if (
                                        silkRev >= 0 &&
                                        shellSize.width >= 0 &&
                                        liveRev.isNotEmpty() &&
                                        layer != null &&
                                        !layer.isReleased &&
                                        layer.size.width > 0 &&
                                        layer.size.height > 0
                                    ) {
                                        val shift = resolveShellBackdropReplayOffset(
                                            shellRootOrigin = shellBackdrop.readRootOrigin(),
                                            hostRootOrigin = hostRootOrigin,
                                        )
                                        clipRect {
                                            translate(left = shift.x, top = shift.y) {
                                                drawLayer(layer)
                                            }
                                        }
                                    } else {
                                        drawRect(
                                            brush = Brush.verticalGradient(
                                                listOf(
                                                    fallbackTop,
                                                    fallbackRecipe.backdropBaseMid,
                                                    fallbackRecipe.backdropBaseBottom,
                                                ),
                                            ),
                                        )
                                    }
                                },
                        ) {
                            CompositionLocalProvider(
                                LocalPocketHazeState provides null,
                                LocalKyantBackdrop provides null,
                                content = { content(onScrollChanged) },
                            )
                        }
                    }
                    GlassHazeSourceBackingMode.FALLBACK_PALETTE_GRADIENT -> {
                        val fallbackRecipe = remember(tokens.night, tokens.palette, liveRev) {
                            GlassMaterialSource.resolve(night = tokens.night, palette = tokens.palette)
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .drawBehind {
                                    drawRect(
                                        brush = Brush.verticalGradient(
                                            listOf(
                                                fallbackRecipe.backdropBaseTop,
                                                fallbackRecipe.backdropBaseMid,
                                                fallbackRecipe.backdropBaseBottom,
                                            ),
                                        ),
                                    )
                                },
                        ) {
                            CompositionLocalProvider(
                                LocalPocketHazeState provides null,
                                LocalKyantBackdrop provides null,
                                content = { content(onScrollChanged) },
                            )
                        }
                    }
                    GlassHazeSourceBackingMode.NONE -> {
                        CompositionLocalProvider(
                            LocalPocketHazeState provides null,
                            LocalKyantBackdrop provides null,
                            content = { content(onScrollChanged) },
                        )
                    }
                }
            }

            if (hoistParticlesOutsideCapture) {
                SnowglobeParticleOverlay(
                    nightMode = tokens.night,
                    palette = tokens.palette,
                    liveMode = liveMode,
                    liveRevision = liveRev,
                    modifier = Modifier.fillMaxSize(),
                )
            }

            CompositionLocalProvider(
                LocalPocketHazeState provides hazeState,
                LocalKyantBackdrop provides kyantBackdrop,
            ) {
                UiOverlayPortalHost(
                    modifier = Modifier.matchParentSize(),
                    content = overlay,
                )
            }
        }
    }

    @Composable
    override fun TopScrollEdge(
        tokens: UiSkinTokens,
        statusTopDp: Dp,
        compact: Boolean,
        applyStatusFadeMask: Boolean,
    ) {
        if (!applyStatusFadeMask) return
        Box(modifier = Modifier.fillMaxSize()) {
            ProgressiveScrollEdgeTop(
                statusTopDp = statusTopDp,
                compact = compact,
                night = tokens.night,
                palette = tokens.palette,
                useLightweightFeather = !shouldUseOffscreenChromeContentFade(sdkInt = Build.VERSION.SDK_INT),
            )
        }
    }

    @Composable
    override fun BottomScrollEdge(
        tokens: UiSkinTokens,
        baseHeightDp: Dp,
        compact: Boolean,
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            ProgressiveScrollEdgeBottom(
                baseHeightDp = baseHeightDp,
                compact = compact,
                night = tokens.night,
                palette = tokens.palette,
            )
        }
    }

    override fun Modifier.chromeContentFadeMask(
        statusTopDp: Dp,
        topEnabled: Boolean,
        navBottomDp: Dp,
        bottomEnabled: Boolean,
        topChromeHeightPx: () -> Int,
        bottomChromeHeightPx: () -> Int,
    ): Modifier = if (shouldUseOffscreenChromeContentFade(sdkInt = Build.VERSION.SDK_INT) && (topEnabled || bottomEnabled)) {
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
    override fun Modifier.chromeBarSurface(
        tokens: UiSkinTokens,
        topBar: Boolean,
        focused: Boolean,
        edgeLevel: () -> Int,
    ): Modifier = if (topBar) {
        this.unifiedGlassSurface(
            level = UnifiedGlassLevel.CHROME,
            shape = tokens.shapes.island,
            night = tokens.night,
            palette = tokens.palette,
            fallbackCornerDp = 24.dp,
        )
    } else {
        this.unifiedGlassSurface(
            level = UnifiedGlassLevel.CHROME,
            shape = tokens.shapes.island,
            night = tokens.night,
            palette = tokens.palette,
            accent = tokens.colors.accent,
            emphasized = focused,
            fallbackCornerDp = 24.dp,
        )
    }

    @Composable
    override fun Modifier.floatingBarSurface(
        tokens: UiSkinTokens,
        focused: Boolean,
    ): Modifier = chromeBarSurface(
        tokens = tokens,
        topBar = !focused,
        focused = focused,
        edgeLevel = { 0 },
    )

    @Composable
    override fun Modifier.floatingIslandSurface(
        tokens: UiSkinTokens,
        focused: Boolean,
        backdropRole: UiBackdropRole,
    ): Modifier {
        if (backdropRole == UiBackdropRole.EXCLUDE) {
            val isTablet = LocalConfiguration.current.smallestScreenWidthDp >= 600
            val recipe = GlassMaterialSource.resolve(night = tokens.night, palette = tokens.palette)
            val denseBase = if (tokens.night) {
                recipe.bodyMid.copy(alpha = 0.96f)
            } else {
                recipe.bodyTop.copy(alpha = 0.94f)
            }
            val core = if (tokens.night) {
                denseBase
            } else {
                tokens.colors.accent.copy(alpha = 0.05f).compositeOver(denseBase)
            }
            return this
                .clip(tokens.shapes.island)
                .background(core)
                .glassCurvedEdgeOverlay(
                    shape = tokens.shapes.island,
                    night = tokens.night,
                    level = UnifiedGlassLevel.CHROME,
                    tint = tokens.colors.accent,
                    emphasized = focused,
                    rimColor = recipe.rimColor,
                    rimPeakAlpha = if (tokens.night) 0.48f else 0.58f,
                    sheenAlpha = if (tokens.night) 0.06f else 0.09f,
                    isTablet = isTablet,
                )
        }
        return floatingBarSurface(tokens = tokens, focused = focused)
    }

    @Composable
    override fun Modifier.floatingOverlaySurface(
        tokens: UiSkinTokens,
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
    override fun Modifier.cardSurface(
        tokens: UiSkinTokens,
        elevated: Boolean,
        accentEdge: Color?,
    ): Modifier = cardSurfaceWithNote(
        tokens = tokens,
        elevated = elevated,
        accentEdge = accentEdge,
        shape = tokens.shapes.card,
        note = false,
    )

    @Composable
    override fun Modifier.cardSurface(
        tokens: UiSkinTokens,
        elevated: Boolean,
        accentEdge: Color?,
        shape: Shape,
    ): Modifier = cardSurfaceWithNote(
        tokens = tokens,
        elevated = elevated,
        accentEdge = accentEdge,
        shape = shape,
        note = false,
    )

    @Composable
    override fun Modifier.cardSurfaceWithNote(
        tokens: UiSkinTokens,
        elevated: Boolean,
        accentEdge: Color?,
        shape: Shape,
        note: Boolean,
    ): Modifier = this.unifiedGlassSurface(
        level = UnifiedGlassLevel.SURFACE,
        shape = shape,
        night = tokens.night,
        palette = tokens.palette,
        accent = accentEdge ?: if (note) tokens.colors.accent else Color.Unspecified,
        emphasized = accentEdge != null || note,
        fallbackCornerDp = 20.dp,
        enableWallpaperLens = true,
    )

    @Composable
    override fun Modifier.chipSurface(
        tokens: UiSkinTokens,
        tint: Color,
        selected: Boolean,
    ): Modifier = this.unifiedGlassSurface(
        level = UnifiedGlassLevel.SURFACE,
        shape = tokens.shapes.chip,
        night = tokens.night,
        palette = tokens.palette,
        accent = tint,
        emphasized = selected,
        fallbackCornerDp = 16.dp,
    )

    @Composable
    override fun Modifier.chipSurfaceWithRadius(
        tokens: UiSkinTokens,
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
        tokens: UiSkinTokens,
        shape: Shape,
        isUser: Boolean,
        highlighted: Boolean,
    ): Modifier {
        val liveRev = GlassLiveOverrides.composeRevision
        val liveMode = GlassLiveOverrides.modeFor(palette = tokens.palette, night = tokens.night)
        val userAccent = GlassMaterialSource.resolve(night = tokens.night, palette = tokens.palette).userBubbleAccent
        val bgBackdrop = LocalKyantBgBackdrop.current
        val bubble = this.chatBubbleGlass(
            shape = shape,
            night = tokens.night,
            isUser = isUser,
            accent = userAccent,
            highlighted = highlighted,
            palette = tokens.palette,
            bgBackdrop = bgBackdrop,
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
                surfaceRole = UiSurfaceRoleId.BUBBLE,
            )
        } else {
            bubble
        }
    }

    @Composable
    override fun Modifier.toolbarButtonSurface(
        tokens: UiSkinTokens,
        active: Boolean,
        danger: Boolean,
    ): Modifier = if (active || danger) {
        this
            .background(
                color = resolveComposerOrbCore(
                    night = tokens.night,
                    palette = tokens.palette,
                    active = active,
                    danger = danger,
                ),
                shape = tokens.shapes.control,
            )
            .composerTopSpecularRim(
                shape = tokens.shapes.control,
                night = tokens.night,
                accent = if (danger) tokens.colors.danger else tokens.colors.accent,
                emphasized = true,
            )
    } else {
        this
            .background(
                color = resolveComposerToolbarIconCore(
                    night = tokens.night,
                    palette = tokens.palette,
                    active = false,
                ),
                shape = tokens.shapes.control,
            )
            .composerSubtleTopRim(
                shape = tokens.shapes.control,
                night = tokens.night,
            )
    }

    @Composable
    override fun ChromeDivider(tokens: UiSkinTokens) {
        HorizontalDivider(
            thickness = 0.5.dp,
            color = tokens.colors.divider.copy(alpha = if (tokens.night) 0.24f else 0.45f),
        )
    }

    @Composable
    override fun Modifier.sheetBackdropSurface(
        tokens: UiSkinTokens,
        shape: Shape,
        hasWindowBlur: Boolean,
    ): Modifier = this.unifiedGlassSurface(
        level = UnifiedGlassLevel.MODAL,
        shape = shape,
        night = tokens.night,
        palette = tokens.palette,
        windowBlur = LocalAppliedGlassWindowBlur.current,
        fallbackCornerDp = tokens.shapes.sheetTopCorner,
    )

    @Composable
    override fun Modifier.groupedContainerSurface(
        tokens: UiSkinTokens,
        cornerDp: Dp,
    ): Modifier {
        val shape = if (cornerDp != Dp.Unspecified) {
            RoundedCornerShape(cornerDp)
        } else {
            tokens.shapes.card
        }
        return this.unifiedGlassSurface(
            level = UnifiedGlassLevel.SURFACE,
            shape = shape,
            night = tokens.night,
            palette = tokens.palette,
            fallbackCornerDp = if (cornerDp != Dp.Unspecified) cornerDp else 20.dp,
            enableWallpaperLens = true,
        )
    }

    @Composable
    override fun Modifier.menuOverlaySurface(
        tokens: UiSkinTokens,
        shape: Shape,
    ): Modifier {
        val inPortal = LocalUiOverlayPortal.current != null
        val policy = LocalUiRenderPolicy.current
        val appliedBlur = AppliedGlassWindowBlur.rememberApplied(
            enabled = !inPortal && (policy.allowWindowBlur || policy.allowDownsampledOpticalBackdrop),
            radiusPx = with(LocalDensity.current) { 20.dp.roundToPx() },
            popup = true,
        )
        return this.unifiedGlassSurface(
            level = UnifiedGlassLevel.MODAL,
            shape = shape,
            night = tokens.night,
            palette = tokens.palette,
            windowBlur = appliedBlur,
            fallbackCornerDp = 20.dp,
        )
    }

    @Composable
    override fun Modifier.controlPillSurface(
        tokens: UiSkinTokens,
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

    override fun resolveSheetChromeSpec(
        tokens: UiSkinTokens,
        spec: UiBottomSheetSpec,
    ): UiSheetChromeSpec {
        val opticalSpec = resolveGlassSheetOpticalSpec(
            preset = spec.preset.toGlassSheetPreset(),
            night = tokens.night,
            palette = tokens.palette,
        )
        return UiSheetChromeSpec(
            scrimColor = Color.Black,
            maxScrimAlpha = opticalSpec.scrimMaxAlpha,
            defaultTopCorner = tokens.shapes.sheetTopCorner,
            supportsPadFloatingCard = true,
            preferOverlayPortal = true,
            topInsetPadding = 12.dp,
        )
    }

    override fun resolveSheetShape(
        tokens: UiSkinTokens,
        spec: UiBottomSheetSpec,
        cornerRadius: Dp,
        isPadFloatingCard: Boolean,
    ): Shape = if (isPadFloatingCard) {
        resolveFastGlassShape(
            shape = ContinuousRoundedRectangle(cornerRadius),
            fallbackCornerDp = cornerRadius,
        )
    } else if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
        RoundedCornerShape(topStart = cornerRadius, topEnd = cornerRadius, bottomStart = 0.dp, bottomEnd = 0.dp)
    } else {
        ContinuousRoundedRectangle(
            topStart = cornerRadius,
            topEnd = cornerRadius,
            bottomStart = 0.dp,
            bottomEnd = 0.dp,
        )
    }

    @Composable
    override fun canUseSheetOverlayPortal(
        tokens: UiSkinTokens,
        spec: UiBottomSheetSpec,
    ): Boolean = LocalKyantBackdrop.current != null || LocalPocketHazeState.current != null

    @Composable
    override fun ProvideSheetWindowHostEffects(
        tokens: UiSkinTokens,
        spec: UiBottomSheetSpec,
        content: @Composable () -> Unit,
    ) {
        val policy = LocalUiRenderPolicy.current
        val allowWindowBlur = spec.windowBlur &&
            (policy.allowWindowBlur || policy.allowDownsampledOpticalBackdrop)
        val liveRev = GlassLiveOverrides.composeRevision
        val opticalSpec = remember(spec.preset, tokens.night, tokens.palette, liveRev) {
            resolveGlassSheetOpticalSpec(
                preset = spec.preset.toGlassSheetPreset(),
                night = tokens.night,
                palette = tokens.palette,
            )
        }
        val blurPx = with(LocalDensity.current) { opticalSpec.dialogBlurBehindDp.dp.roundToPx() }
        val dialogWindow = (LocalView.current.parent as? DialogWindowProvider)?.window
        val appliedBlur = AppliedGlassWindowBlur.rememberApplied(
            enabled = allowWindowBlur,
            radiusPx = blurPx,
            dialog = dialogWindow,
        )
        CompositionLocalProvider(
            LocalAppliedGlassWindowBlur provides appliedBlur,
            content = content,
        )
    }

    @Composable
    override fun Modifier.sheetSurface(
        tokens: UiSkinTokens,
        spec: UiBottomSheetSpec,
        shape: Shape,
        restingRootPosition: (() -> Offset?)?,
    ): Modifier {
        LocalUiSkinDiagnosticHook.current.onSkinRenderHit("StableGlassBottomSheet")
        val liveRev = GlassLiveOverrides.composeRevision
        val opticalSpec = remember(spec.preset, tokens.night, tokens.palette, liveRev) {
            resolveGlassSheetOpticalSpec(
                preset = spec.preset.toGlassSheetPreset(),
                night = tokens.night,
                palette = tokens.palette,
            )
        }
        val accent = GlassMaterialSource.resolve(night = tokens.night, palette = tokens.palette).accent
        val effectiveCornerRadius = if (spec.cornerRadius != Dp.Unspecified) {
            spec.cornerRadius
        } else {
            tokens.shapes.sheetTopCorner
        }
        val isTablet = LocalConfiguration.current.smallestScreenWidthDp >= 600
        val recipe = remember(tokens.night, tokens.palette, liveRev) {
            GlassMaterialSource.resolve(night = tokens.night, palette = tokens.palette)
        }
        val hasLiveBackdrop = LocalKyantBackdrop.current != null || LocalPocketHazeState.current != null
        val useDownsampledFrost = hasLiveBackdrop && LocalUiOverlayPortal.current != null
        val view = LocalView.current
        val appliedBlur = LocalAppliedGlassWindowBlur.current?.takeIf { it.appliesTo(view) }
        val baseSurface = when {
            spec.containerColor != Color.Unspecified -> this
                .clip(shape)
                .background(spec.containerColor)
                .liquidGlassSheetOverlay(
                    cornerRadius = effectiveCornerRadius,
                    night = tokens.night,
                    accent = accent,
                    shape = shape,
                    topSheenAlpha = opticalSpec.topSheenAlpha,
                    rimHighlightAlpha = opticalSpec.rimHighlightAlpha,
                )
            useDownsampledFrost -> this.unifiedGlassSurface(
                level = UnifiedGlassLevel.MODAL,
                shape = shape,
                night = tokens.night,
                palette = tokens.palette,
                accent = accent,
                fallbackCornerDp = effectiveCornerRadius,
                restingRootPositionOverride = restingRootPosition,
            )
            else -> {
                val dialogBase = this
                    .clip(shape)
                    .dialogGlassSheetSurface(
                        night = tokens.night,
                        accent = accent,
                        spec = opticalSpec,
                        windowBlur = appliedBlur,
                    )
                    .glassCurvedEdgeOverlay(
                        shape = shape,
                        night = tokens.night,
                        level = UnifiedGlassLevel.MODAL,
                        tint = accent,
                        emphasized = false,
                        rimColor = recipe.rimColor,
                        rimPeakAlpha = opticalSpec.rimHighlightAlpha,
                        sheenAlpha = opticalSpec.topSheenAlpha,
                        isTablet = isTablet,
                    )
                val liveMode = remember(tokens.night, tokens.palette, liveRev) {
                    GlassLiveOverrides.modeFor(palette = tokens.palette, night = tokens.night)
                }
                if (tokens.palette == SNOWGLOBE_PALETTE_ID || liveMode?.hasSurfaceOverlay == true) {
                    dialogBase.snowglobeFrozenGlassFinish(
                        night = tokens.night,
                        palette = tokens.palette,
                        shape = shape,
                        intensity = liveMode?.frostIntensityModal ?: 0.62f,
                        cornerRadiusDp = effectiveCornerRadius.value,
                        snowLip = false,
                        liveMode = liveMode,
                        liveRevision = liveRev,
                        surfaceRole = UiSurfaceRoleId.MODAL,
                    )
                } else {
                    dialogBase
                }
            }
        }
        return baseSurface
    }

    @Composable
    override fun SheetHeaderDecoration(
        tokens: UiSkinTokens,
        spec: UiBottomSheetSpec,
        isPadFloatingCard: Boolean,
        handleModifier: Modifier,
    ) {
        if (isPadFloatingCard) {
            Spacer(Modifier.height(16.dp))
        } else {
            val handleInk = if (spec.contentColor != Color.Unspecified) {
                spec.contentColor
            } else {
                tokens.colors.inkPrimary
            }
            Box(
                modifier = handleModifier
                    .fillMaxWidth()
                    .height(26.dp),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .width(38.dp)
                        .height(4.dp)
                        .clip(CircleShape)
                        .background(handleInk.copy(alpha = if (tokens.night) 0.30f else 0.22f)),
                )
            }
        }
    }

    @Composable
    override fun SheetCloseButton(
        tokens: UiSkinTokens,
        contentDescription: String,
        onClick: () -> Unit,
    ) {
        LocalUiSkinDiagnosticHook.current.onSkinRenderHit("SheetCloseButton")
        val glassRecipe = GlassMaterialSource.resolve(night = tokens.night)
        val glassEdge = glassRecipe.borderColor
        Box(
            modifier = Modifier
                .size(32.dp)
                .clip(CircleShape)
                .background(glassRecipe.pillIdleBg)
                .border(0.85.dp, glassEdge, CircleShape)
                .semantics { this.contentDescription = contentDescription }
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = null,
                tint = tokens.colors.inkPrimary,
                modifier = Modifier.size(16.dp),
            )
        }
    }

    @Composable
    override fun ProvideSkinIndication(
        tokens: UiSkinTokens,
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

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    override fun SheetContainer(
        onDismiss: () -> Unit,
        tokens: UiSkinTokens,
        content: @Composable ColumnScope.() -> Unit,
    ) {
        val sheetShape = RoundedCornerShape(
            topStart = tokens.shapes.sheetTopCorner,
            topEnd = tokens.shapes.sheetTopCorner,
        )
        ModalBottomSheet(
            onDismissRequest = onDismiss,
            shape = sheetShape,
            containerColor = glassSheetColor(night = tokens.night, palette = tokens.palette),
            contentColor = tokens.colors.inkPrimary,
            content = content,
        )
    }
}

public object GlassSkinPlugin : UiSkinPlugin {
    override val meta: UiSkinMeta
        get() = GlassSkinManifest.resolvedMeta()
    override val surfaceProvider: UiSurfaceProvider = GlassUiSurfaceProvider
}
