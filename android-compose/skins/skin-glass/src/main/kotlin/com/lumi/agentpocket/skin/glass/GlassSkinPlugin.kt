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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import com.kyant.capsule.ContinuousRoundedRectangle
import com.lumi.agentpocket.skin.glass.backdrop.DreamyStaticBackdrop
import com.lumi.agentpocket.skin.glass.backdrop.ProgressiveScrollEdgeBottom
import com.lumi.agentpocket.skin.glass.backdrop.ProgressiveScrollEdgeTop
import com.lumi.agentpocket.skin.glass.backdrop.chromeEdgeContentFadeMask
import com.lumi.agentpocket.skin.glass.snowglobe.SNOWGLOBE_PALETTE_ID
import com.lumi.agentpocket.skin.glass.river.rememberRiverScene
import com.lumi.agentpocket.skin.glass.river.RiverBackdrop
import com.lumi.agentpocket.skin.glass.snowglobe.snowglobeFrozenGlassFinish
import com.lumi.agentpocket.skin.glass.surface.AppliedGlassWindowBlur
import com.lumi.agentpocket.skin.glass.surface.GlassChromeIndication
import com.lumi.agentpocket.skin.glass.surface.LocalAppliedGlassWindowBlur
import com.lumi.agentpocket.skin.glass.surface.LocalPocketHazeState
import com.lumi.agentpocket.skin.glass.surface.UnifiedGlassLevel
import com.lumi.agentpocket.skin.glass.surface.chatBubbleGlass
import com.lumi.agentpocket.skin.glass.surface.composerSubtleTopRim
import com.lumi.agentpocket.skin.glass.surface.composerTopSpecularRim
import com.lumi.agentpocket.skin.glass.surface.dialogGlassSheetSurface
import com.lumi.agentpocket.skin.glass.surface.liquidGlassSheetOverlay
import com.lumi.agentpocket.skin.glass.surface.resolveComposerOrbCore
import com.lumi.agentpocket.skin.glass.surface.resolveComposerToolbarIconCore
import com.lumi.agentpocket.skin.glass.surface.resolveFastGlassShape
import com.lumi.agentpocket.skin.glass.surface.resolveGlassSheetOpticalSpec
import com.lumi.agentpocket.skin.glass.surface.toGlassSheetPreset
import com.lumi.agentpocket.skin.glass.surface.unifiedGlassSurface
import com.lumi.agentpocket.ui.contract.host.LocalUiBackdropProvidedByShell
import com.lumi.agentpocket.ui.contract.host.LocalUiOverlayPortal
import com.lumi.agentpocket.ui.contract.host.LocalUiSkinDiagnosticHook
import com.lumi.agentpocket.ui.contract.host.UiOverlayPortalHost
import com.lumi.agentpocket.ui.contract.registry.UiSkinMeta
import com.lumi.agentpocket.ui.contract.registry.UiSkinPlugin
import com.lumi.agentpocket.ui.contract.render.LocalUiRenderPolicy
import com.lumi.agentpocket.ui.contract.sheet.UiBottomSheetSpec
import com.lumi.agentpocket.ui.contract.sheet.UiSheetChromeSpec
import com.lumi.agentpocket.ui.contract.surface.UiBackdropRole
import com.lumi.agentpocket.ui.contract.surface.UiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState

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
        val river = if (tokens.palette == GlassSkinManifest.RIVER) rememberRiverScene(tokens.night) else null
        val shellModifier = river?.observe(Modifier.fillMaxSize()) ?: Modifier.fillMaxSize()
        Box(modifier = shellModifier) {
            if (river != null) RiverBackdrop(river) else DreamyStaticBackdrop(
                nightMode = tokens.night,
                palette = tokens.palette,
                modifier = Modifier.fillMaxSize(),
            )
            content()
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
        val hazeEnabled = captureContent &&
            tokens.capabilities.floatingChrome &&
            tokens.capabilities.supportsLiveBackdrop &&
            renderPolicy.backdropCaptureEnabled &&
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
                        tokens = tokens,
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
                useLightweightFeather = Build.VERSION.SDK_INT < Build.VERSION_CODES.S,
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
            val recipe = GlassMaterialSource.resolve(night = tokens.night, palette = tokens.palette)
            val denseBase = if (tokens.night) {
                recipe.bodyMid.copy(alpha = 0.98f)
            } else {
                recipe.bodyTop.copy(alpha = 0.98f)
            }
            val core = if (tokens.night) {
                denseBase
            } else {
                tokens.colors.accent.copy(alpha = 0.05f).compositeOver(denseBase)
            }
            return this
                .clip(tokens.shapes.island)
                .background(core)
                .border(
                    width = if (focused) 1.25.dp else 0.75.dp,
                    brush = if (focused) {
                        Brush.verticalGradient(
                            listOf(
                                tokens.colors.accent.copy(alpha = 0.80f),
                                tokens.colors.accent.copy(alpha = 0.36f),
                            ),
                        )
                    } else {
                        glassSpecularBorder(night = tokens.night)
                    },
                    shape = tokens.shapes.island,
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
    ): Boolean = LocalPocketHazeState.current != null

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
        val activeHazeState = LocalPocketHazeState.current
        val useDownsampledFrost = activeHazeState != null && LocalUiOverlayPortal.current != null
        val view = LocalView.current
        val appliedBlur = LocalAppliedGlassWindowBlur.current?.takeIf { it.appliesTo(view) }
        val baseSurface = when {
            spec.containerColor != Color.Unspecified -> this.clip(shape).background(spec.containerColor)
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
                val dialogBase = this.clip(shape).dialogGlassSheetSurface(
                    night = tokens.night,
                    accent = accent,
                    spec = opticalSpec,
                    windowBlur = appliedBlur,
                )
                val liveRev = GlassLiveOverrides.composeRevision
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
                    )
                } else {
                    dialogBase
                }
            }
        }
        return baseSurface.liquidGlassSheetOverlay(
            cornerRadius = effectiveCornerRadius,
            night = tokens.night,
            accent = accent,
            shape = shape,
            topSheenAlpha = opticalSpec.topSheenAlpha,
            rimHighlightAlpha = opticalSpec.rimHighlightAlpha,
        )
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

    private fun glassSpecularBorder(night: Boolean): Brush {
        val rim = GlassMaterialSource.resolve(night = night).rimColor
        return Brush.verticalGradient(
            listOf(
                rim.copy(alpha = if (night) 0.28f else 0.92f),
                rim.copy(alpha = if (night) 0.10f else 0.42f),
            ),
        )
    }
}

public object GlassSkinPlugin : UiSkinPlugin {
    override val meta: UiSkinMeta
        get() = GlassSkinManifest.resolvedMeta()
    override val surfaceProvider: UiSurfaceProvider = GlassUiSurfaceProvider
}
