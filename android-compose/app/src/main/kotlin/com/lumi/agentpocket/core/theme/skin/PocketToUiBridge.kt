package com.lumi.agentpocket

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lumi.agentpocket.ui.contract.registry.UiSkinPlugin
import com.lumi.agentpocket.ui.contract.render.UiBackdropMode
import com.lumi.agentpocket.ui.contract.render.UiRenderPolicy
import com.lumi.agentpocket.ui.contract.render.UiRenderTier
import com.lumi.agentpocket.ui.contract.surface.UiBackdropRole
import com.lumi.agentpocket.ui.contract.surface.UiSurfaceProvider
import com.lumi.agentpocket.ui.contract.surface.UiSurfaceRole
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.QuotaLayoutMode
import com.lumi.agentpocket.ui.contract.tokens.UiColorTokens
import com.lumi.agentpocket.ui.contract.tokens.UiMetricsTokens
import com.lumi.agentpocket.ui.contract.tokens.UiShapeTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinCapabilities
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiTypographyTokens

/**
 * Single-direction bridge connecting `:core:ui-contract` authoritative tokens/policies/surfaces
 * with `:app`'s legacy `PocketSkinTokens` / `PocketSurfaceProvider` host during migration.
 */
internal fun PocketSkinTokens.toUiSkinTokens(): UiSkinTokens = UiSkinTokens(
    skinId = skinId,
    night = night,
    palette = palette,
    colors = UiColorTokens(
        inkPrimary = inkPrimary,
        inkSecondary = inkSecondary,
        accent = accent,
        sealAccent = sealAccent,
        warn = warn,
        live = live,
        danger = danger,
        runningAccent = runningAccent,
        divider = divider,
        cardBg = cardBg,
        insetBg = insetBg,
        badgeBacking = badgeBacking,
        pillIdleBg = pillIdleBg,
        canvasBg = canvasBg,
        modalBg = modalBg,
        onAccent = onAccent,
        connectedAccent = connectedAccent,
        platforms = platforms,
    ),
    shapes = UiShapeTokens(
        island = islandShape,
        card = cardShape,
        dialog = dialogShape,
        sheetTopCorner = sheetTopCorner,
        control = controlShape,
        chip = chipShape,
        badge = badgeShape,
        input = inputShape,
    ),
    typography = UiTypographyTokens(
        titleFont = titleFont,
        metaFont = metaFont,
        bodyFont = bodyFont,
        topBarTitleSp = topBarTitleSp,
    ),
    metrics = UiMetricsTokens(
        chromeHorizontalMargin = chromeHorizontalMargin,
        streamGutter = streamGutter,
        streamPureReadingGutter = streamPureReadingGutter,
        streamItemSpacing = streamItemSpacing,
        homeSectionSpacing = homeSectionSpacing,
        userBubbleMaxWidthFraction = userBubbleMaxWidthFraction,
        sheetTopPadding = sheetTopPaddingDp,
    ),
    capabilities = UiSkinCapabilities(
        floatingChrome = floatingChrome,
        supportsLiveBackdrop = supportsLiveBackdrop,
        alignTucksByRole = alignTucksByRole,
        unboxedAssistantMessages = userBubbleUnboxedAi,
        userMetadataInsideCard = userMetadataInsideCard,
        showEditorialDateDividers = showEditorialDateDividers,
        showEditorialDoubleRules = showEditorialDoubleRules,
        quotaLayout = when (quotaLayout) {
            QuotaPresentation.BENTO_RINGS -> QuotaLayoutMode.BENTO_RINGS
            QuotaPresentation.EDITORIAL_LEDGER -> QuotaLayoutMode.EDITORIAL_LEDGER
        },
    ),
)

internal fun UiSkinTokens.toPocketSkinTokens(): PocketSkinTokens = PocketSkinTokens(
    skinId = skinId,
    isPaper = skinId == "paper_journal" || !capabilities.floatingChrome,
    night = night,
    palette = palette,
    inkPrimary = colors.inkPrimary,
    inkSecondary = colors.inkSecondary,
    accent = colors.accent,
    sealAccent = colors.sealAccent,
    warn = colors.warn,
    live = colors.live,
    danger = colors.danger,
    runningAccent = colors.runningAccent,
    divider = colors.divider,
    cardBg = colors.cardBg,
    insetBg = colors.insetBg,
    badgeBacking = colors.badgeBacking,
    pillIdleBg = colors.pillIdleBg,
    canvasBg = colors.canvasBg,
    modalBg = colors.modalBg,
    onAccent = colors.onAccent,
    titleFont = typography.titleFont,
    metaFont = typography.metaFont,
    bodyFont = typography.bodyFont,
    topBarTitleSp = typography.topBarTitleSp,
    islandShape = shapes.island,
    cardShape = shapes.card,
    dialogShape = shapes.dialog,
    sheetTopCorner = shapes.sheetTopCorner,
    controlShape = shapes.control,
    chipShape = shapes.chip,
    badgeShape = shapes.badge,
    inputShape = shapes.input,
    floatingChrome = capabilities.floatingChrome,
    supportsLiveBackdrop = capabilities.supportsLiveBackdrop,
    chromeHorizontalMargin = metrics.chromeHorizontalMargin,
    streamGutter = metrics.streamGutter,
    streamPureReadingGutter = metrics.streamPureReadingGutter,
    streamItemSpacing = metrics.streamItemSpacing,
    homeSectionSpacing = metrics.homeSectionSpacing,
    userBubbleMaxWidthFraction = metrics.userBubbleMaxWidthFraction,
    sheetTopPaddingDp = metrics.sheetTopPadding,
    alignTucksByRole = capabilities.alignTucksByRole,
    userBubbleUnboxedAi = capabilities.unboxedAssistantMessages,
    userMetadataInsideCard = capabilities.userMetadataInsideCard,
    showEditorialDateDividers = capabilities.showEditorialDateDividers,
    showEditorialDoubleRules = capabilities.showEditorialDoubleRules,
    quotaLayout = when (capabilities.quotaLayout) {
        QuotaLayoutMode.BENTO_RINGS -> QuotaPresentation.BENTO_RINGS
        QuotaLayoutMode.EDITORIAL_LEDGER -> QuotaPresentation.EDITORIAL_LEDGER
    },
    connectedAccentOverride = colors.connectedAccent,
    platforms = colors.platforms,
)

internal fun PocketRenderPolicy.toUiRenderPolicy(): UiRenderPolicy = UiRenderPolicy(
    tier = when (tier) {
        RenderPerformanceTier.SMOOTH_FIRST -> UiRenderTier.SMOOTH_FIRST
        RenderPerformanceTier.BALANCED -> UiRenderTier.BALANCED
        RenderPerformanceTier.QUALITY_FIRST -> UiRenderTier.QUALITY_FIRST
        RenderPerformanceTier.BATTERY_SAVER -> UiRenderTier.BATTERY_SAVER
    },
    backdropMode = when (glassRenderMode) {
        PocketGlassRenderMode.FULL_OPTICAL -> UiBackdropMode.FULL_OPTICAL
        PocketGlassRenderMode.LIGHTWEIGHT_FROST -> UiBackdropMode.LIGHTWEIGHT_FROST
        PocketGlassRenderMode.ZERO_GLASS -> UiBackdropMode.NONE
    },
    allowWindowBlur = allowWindowBlur,
    allowFullScreenBackdropCapture = allowFullScreenBackdropCapture,
    markdownMaxUpdatesPerSec = markdownMaxUpdatesPerSec,
    allowDecorativeAnimations = allowDecorativeAnimations,
    prefer60Hz = prefer60Hz,
    highDetailStaticTexture = highDetailStaticTexture,
    tabletDownscaleOptical = tabletDownscaleOptical,
    allowDownsampledOpticalBackdrop = allowDownsampledOpticalBackdrop,
)

/**
 * `@Stable` adapter bridging the active `:app` [PocketSurfaceProvider] into `:core:ui-contract`'s
 * [UiSurfaceProvider], so shared `:core:ui-components` widgets render with the genuine active skin
 * rather than silently falling back to `FallbackUiSurfaceProvider`.
 */
@Stable
internal class PocketSurfaceToUiAdapter(
    private val delegate: PocketSurfaceProvider,
) : UiSurfaceProvider {
    override val skinId: String
        get() = delegate.skinId

    override val supportsLiveBackdrop: Boolean
        get() = delegate.supportsLiveBackdrop

    override fun resolveTokens(night: Boolean, palette: String): UiSkinTokens =
        delegate.resolveTokens(night = night, palette = palette).toUiSkinTokens()

    @Composable
    private fun resolvePocketTokens(tokens: UiSkinTokens): PocketSkinTokens {
        val current = LocalPocketSkinTokens.current
        if (current.skinId == tokens.skinId &&
            current.night == tokens.night &&
            current.palette == tokens.palette &&
            current.accent == tokens.colors.accent &&
            current.cardBg == tokens.colors.cardBg
        ) {
            return current
        }
        return remember(tokens) { tokens.toPocketSkinTokens() }
    }

    @Composable
    override fun Modifier.floatingBarSurface(
        tokens: UiSkinTokens,
        focused: Boolean,
    ): Modifier {
        val pocketTokens = resolvePocketTokens(tokens)
        return with(delegate) {
            if (focused) {
                composerChromeSurface(tokens = pocketTokens, focused = true, edgeLevel = { 0 })
            } else {
                topChromeSurface(tokens = pocketTokens, edgeLevel = { 0 })
            }
        }
    }

    @Composable
    override fun Modifier.floatingIslandSurface(
        tokens: UiSkinTokens,
        focused: Boolean,
        backdropRole: UiBackdropRole,
    ): Modifier = floatingBarSurface(tokens = tokens, focused = focused)

    @Composable
    override fun Modifier.floatingOverlaySurface(
        tokens: UiSkinTokens,
        tint: Color,
        shape: Shape,
    ): Modifier {
        val pocketTokens = resolvePocketTokens(tokens)
        return with(delegate) {
            floatingOverlaySurface(tokens = pocketTokens, tint = tint, shape = shape)
        }
    }

    @Composable
    override fun Modifier.cardSurface(
        tokens: UiSkinTokens,
        elevated: Boolean,
        accentEdge: Color?,
    ): Modifier = cardSurface(
        tokens = tokens,
        elevated = elevated,
        accentEdge = accentEdge,
        shape = tokens.shapes.card,
    )

    @Composable
    override fun Modifier.cardSurface(
        tokens: UiSkinTokens,
        elevated: Boolean,
        accentEdge: Color?,
        shape: Shape,
    ): Modifier {
        val pocketTokens = resolvePocketTokens(tokens)
        return with(delegate) {
            cardSurface(
                tokens = pocketTokens,
                note = false,
                accentEdge = accentEdge,
                stackedShadow = elevated,
                shape = shape,
            )
        }
    }

    @Composable
    override fun Modifier.chipSurface(
        tokens: UiSkinTokens,
        tint: Color,
        selected: Boolean,
    ): Modifier {
        val pocketTokens = resolvePocketTokens(tokens)
        return with(delegate) {
            chipSurface(tokens = pocketTokens, tint = tint, selected = selected)
        }
    }

    @Composable
    override fun Modifier.toolbarButtonSurface(
        tokens: UiSkinTokens,
        active: Boolean,
        danger: Boolean,
    ): Modifier {
        val pocketTokens = resolvePocketTokens(tokens)
        return with(delegate) {
            toolbarIconSurface(tokens = pocketTokens, active = active, danger = danger)
        }
    }

    @Composable
    override fun ChromeDivider(tokens: UiSkinTokens) {
        delegate.ChromeDivider(resolvePocketTokens(tokens))
    }

    @Composable
    override fun ScreenBackdrop(
        tokens: UiSkinTokens,
        captureContent: Boolean,
        content: @Composable () -> Unit,
    ) {
        delegate.ScreenBackdrop(
            night = tokens.night,
            palette = tokens.palette,
            captureContent = captureContent,
            content = content,
        )
    }

    @Composable
    override fun Modifier.sheetBackdropSurface(
        tokens: UiSkinTokens,
        shape: Shape,
        hasWindowBlur: Boolean,
    ): Modifier {
        val pocketTokens = resolvePocketTokens(tokens)
        return with(delegate) {
            sheetBackdropSurface(
                tokens = pocketTokens,
                shape = shape,
                hasWindowBlur = hasWindowBlur,
            )
        }
    }

    @Composable
    override fun Modifier.groupedContainerSurface(
        tokens: UiSkinTokens,
        cornerDp: Dp,
    ): Modifier {
        val pocketTokens = resolvePocketTokens(tokens)
        return with(delegate) {
            groupedContainerSurface(tokens = pocketTokens, cornerDp = cornerDp)
        }
    }

    @Composable
    override fun Modifier.menuOverlaySurface(
        tokens: UiSkinTokens,
        shape: Shape,
    ): Modifier {
        val pocketTokens = resolvePocketTokens(tokens)
        return with(delegate) {
            menuOverlaySurface(tokens = pocketTokens, shape = shape)
        }
    }

    @Composable
    override fun Modifier.inputFieldSurface(
        tokens: UiSkinTokens,
        focused: Boolean,
    ): Modifier {
        val pocketTokens = resolvePocketTokens(tokens)
        return with(delegate) {
            composerInputSurface(tokens = pocketTokens, focused = focused)
        }
    }

    @Composable
    override fun Modifier.controlPillSurface(
        tokens: UiSkinTokens,
        shape: Shape,
        active: Boolean,
        tint: Color,
    ): Modifier {
        val pocketTokens = resolvePocketTokens(tokens)
        return with(delegate) {
            controlPillSurface(
                tokens = pocketTokens,
                shape = shape,
                active = active,
                tint = tint,
            )
        }
    }

    @Composable
    override fun Modifier.dialogBackdropSurface(
        tokens: UiSkinTokens,
        shape: Shape,
        hasWindowBlur: Boolean,
    ): Modifier {
        val pocketTokens = resolvePocketTokens(tokens)
        return with(delegate) {
            dialogBackdropSurface(
                tokens = pocketTokens,
                shape = shape,
                hasWindowBlur = hasWindowBlur,
            )
        }
    }

    @Composable
    override fun SheetContainer(
        onDismiss: () -> Unit,
        tokens: UiSkinTokens,
        content: @Composable ColumnScope.() -> Unit,
    ) {
        delegate.BottomSheet(
            onDismiss = onDismiss,
            tokens = resolvePocketTokens(tokens),
            content = content,
        )
    }

    override fun equals(other: Any?): Boolean =
        other is PocketSurfaceToUiAdapter && other.delegate === delegate

    override fun hashCode(): Int = delegate.hashCode()
}

/**
 * `@Stable` adapter bridging any `:core:ui-contract` [UiSkinPlugin] registered in [UiSkinRegistry]
 * into `:app`'s [PocketSurfaceProvider] host surface contract so third-party skins render natively
 * across every legacy and unified screen without falling back to `GlassSurfaceProvider`.
 */
@Stable
internal class UiSurfaceToPocketAdapter(
    internal val plugin: UiSkinPlugin,
) : PocketSurfaceProvider {
    private val delegate: UiSurfaceProvider
        get() = plugin.surfaceProvider

    override val skinId: String
        get() = plugin.id

    override val supportsLiveBackdrop: Boolean
        get() = delegate.supportsLiveBackdrop

    override val isPaper: Boolean
        get() = plugin.id == "paper_journal" ||
            !delegate.resolveTokens(night = false, palette = "mint").capabilities.floatingChrome

    override fun resolveTokens(night: Boolean, palette: String): PocketSkinTokens =
        delegate.resolveTokens(night = night, palette = palette).toPocketSkinTokens()

    @Composable
    private fun resolveUiTokens(tokens: PocketSkinTokens): UiSkinTokens {
        val current = LocalUiSkinTokens.current
        if (current.skinId == tokens.skinId &&
            current.night == tokens.night &&
            current.palette == tokens.palette &&
            current.colors.accent == tokens.accent &&
            current.colors.cardBg == tokens.cardBg
        ) {
            return current
        }
        return remember(tokens) { tokens.toUiSkinTokens() }
    }

    @Composable
    override fun ScreenBackdrop(
        night: Boolean,
        palette: String,
        captureContent: Boolean,
        content: @Composable () -> Unit,
    ) {
        val activeUiTokens = LocalUiSkinTokens.current
        val uiTokens = if (
            activeUiTokens.skinId == plugin.id &&
            activeUiTokens.night == night &&
            activeUiTokens.palette == palette
        ) {
            activeUiTokens
        } else {
            remember(delegate, night, palette) {
                delegate.resolveTokens(night = night, palette = palette)
            }
        }
        delegate.ScreenBackdrop(
            tokens = uiTokens,
            captureContent = captureContent && delegate.supportsLiveBackdrop,
            content = content,
        )
    }

    @Composable
    override fun ViewportBackdropHost(
        tokens: PocketSkinTokens,
        captureContent: Boolean,
        provideScreenBackdrop: Boolean,
        content: @Composable (onScrollInProgressChanged: ((Boolean) -> Unit)?) -> Unit,
        overlay: @Composable BoxScope.() -> Unit,
    ) {
        PocketOverlayPortalHost {
            if (provideScreenBackdrop) {
                ScreenBackdrop(
                    night = tokens.night,
                    palette = tokens.palette,
                    captureContent = captureContent && supportsLiveBackdrop,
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
    override fun TopScrollEdge(
        statusTopDp: Dp,
        compact: Boolean,
        night: Boolean,
        palette: String,
        applyStatusFadeMask: Boolean,
    ) {
        if (!applyStatusFadeMask) return
        val activeUiTokens = LocalUiSkinTokens.current
        val canvas = if (
            activeUiTokens.skinId == plugin.id &&
            activeUiTokens.night == night &&
            activeUiTokens.palette == palette
        ) {
            activeUiTokens.colors.canvasBg
        } else {
            remember(delegate, night, palette) {
                delegate.resolveTokens(night = night, palette = palette).colors.canvasBg
            }
        }
        val feather = remember(canvas) {
            Brush.verticalGradient(
                0.00f to canvas,
                0.72f to canvas,
                0.88f to canvas.copy(alpha = 0.65f),
                1.00f to Color.Transparent,
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(statusTopDp + if (compact) 18.dp else 26.dp)
                .background(feather),
        )
    }

    @Composable
    override fun BottomScrollEdge(
        baseHeightDp: Dp,
        compact: Boolean,
        night: Boolean,
        palette: String,
    ) = Unit

    override fun Modifier.statusFadeMask(statusTopDp: Dp, enabled: Boolean): Modifier = this

    @Composable
    override fun Modifier.topChromeSurface(
        tokens: PocketSkinTokens,
        edgeLevel: () -> Int,
    ): Modifier {
        val uiTokens = resolveUiTokens(tokens)
        return with(delegate) { floatingBarSurface(tokens = uiTokens, focused = false) }
    }

    @Composable
    override fun Modifier.composerChromeSurface(
        tokens: PocketSkinTokens,
        focused: Boolean,
        edgeLevel: () -> Int,
    ): Modifier {
        val uiTokens = resolveUiTokens(tokens)
        return with(delegate) { floatingBarSurface(tokens = uiTokens, focused = focused) }
    }

    @Composable
    override fun Modifier.composerInputSurface(
        tokens: PocketSkinTokens,
        focused: Boolean,
    ): Modifier {
        val uiTokens = resolveUiTokens(tokens)
        return with(delegate) { inputFieldSurface(tokens = uiTokens, focused = focused) }
    }

    @Composable
    override fun ChromeDivider(tokens: PocketSkinTokens) {
        delegate.ChromeDivider(resolveUiTokens(tokens))
    }

    @Composable
    override fun Modifier.toolbarIconSurface(
        tokens: PocketSkinTokens,
        active: Boolean,
        danger: Boolean,
    ): Modifier {
        val uiTokens = resolveUiTokens(tokens)
        return with(delegate) { toolbarButtonSurface(tokens = uiTokens, active = active, danger = danger) }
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
    ): Modifier {
        val uiTokens = resolveUiTokens(tokens)
        return with(delegate) {
            cardSurface(
                tokens = uiTokens,
                elevated = stackedShadow,
                accentEdge = accentEdge ?: if (note) uiTokens.colors.accent else null,
                shape = shape,
            )
        }
    }

    @Composable
    override fun Modifier.chipSurface(
        tokens: PocketSkinTokens,
        tint: Color,
        selected: Boolean,
    ): Modifier {
        val uiTokens = resolveUiTokens(tokens)
        val resolvedTint = if (tint != Color.Unspecified) tint else uiTokens.colors.accent
        return with(delegate) { chipSurface(tokens = uiTokens, tint = resolvedTint, selected = selected) }
    }

    @Composable
    override fun Modifier.messageSurface(
        tokens: PocketSkinTokens,
        shape: Shape,
        isUser: Boolean,
        highlighted: Boolean,
        bubbleStyle: ChatPackBubbleStyle?,
        packInk: Color?,
    ): Modifier {
        val uiTokens = resolveUiTokens(tokens)
        val resolvedTint = packInk ?: uiTokens.colors.accent
        return with(delegate) {
            when {
                isUser -> surfaceRole(
                    role = UiSurfaceRole.INSET,
                    tokens = uiTokens,
                    shape = shape,
                    tint = resolvedTint,
                    active = true,
                )
                highlighted -> surfaceRole(
                    role = UiSurfaceRole.CARD,
                    tokens = uiTokens,
                    shape = shape,
                    tint = resolvedTint,
                    active = true,
                )
                else -> surfaceRole(
                    role = UiSurfaceRole.CARD,
                    tokens = uiTokens,
                    shape = shape,
                    tint = packInk ?: Color.Unspecified,
                    active = false,
                )
            }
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
    ): Modifier {
        val uiTokens = resolveUiTokens(tokens)
        val resolvedTint = if (tint != Color.Unspecified) tint else uiTokens.colors.accent
        return with(delegate) {
            floatingOverlaySurface(tokens = uiTokens, tint = resolvedTint, shape = shape)
        }
    }

    @Composable
    override fun Modifier.sheetBackdropSurface(
        tokens: PocketSkinTokens,
        shape: Shape,
        hasWindowBlur: Boolean,
    ): Modifier {
        val uiTokens = resolveUiTokens(tokens)
        return with(delegate) {
            sheetBackdropSurface(
                tokens = uiTokens,
                shape = shape,
                hasWindowBlur = hasWindowBlur && delegate.supportsLiveBackdrop,
            )
        }
    }

    @Composable
    override fun Modifier.dialogBackdropSurface(
        tokens: PocketSkinTokens,
        shape: Shape,
        hasWindowBlur: Boolean,
    ): Modifier {
        val uiTokens = resolveUiTokens(tokens)
        return with(delegate) {
            dialogBackdropSurface(
                tokens = uiTokens,
                shape = shape,
                hasWindowBlur = hasWindowBlur && delegate.supportsLiveBackdrop,
            )
        }
    }

    @Composable
    override fun Modifier.groupedContainerSurface(
        tokens: PocketSkinTokens,
        cornerDp: Dp,
    ): Modifier {
        val uiTokens = resolveUiTokens(tokens)
        return with(delegate) { groupedContainerSurface(tokens = uiTokens, cornerDp = cornerDp) }
    }

    @Composable
    override fun Modifier.menuOverlaySurface(
        tokens: PocketSkinTokens,
        shape: Shape,
    ): Modifier {
        val uiTokens = resolveUiTokens(tokens)
        return with(delegate) { menuOverlaySurface(tokens = uiTokens, shape = shape) }
    }

    @Composable
    override fun Modifier.controlPillSurface(
        tokens: PocketSkinTokens,
        shape: Shape,
        active: Boolean,
        tint: Color,
    ): Modifier {
        val uiTokens = resolveUiTokens(tokens)
        val resolvedTint = if (tint != Color.Unspecified) tint else uiTokens.colors.accent
        return with(delegate) {
            controlPillSurface(tokens = uiTokens, shape = shape, active = active, tint = resolvedTint)
        }
    }

    @Composable
    override fun Modifier.codeBlockSurface(
        tokens: PocketSkinTokens,
        shape: Shape,
    ): Modifier {
        val uiTokens = resolveUiTokens(tokens)
        return with(delegate) { codeBlockSurface(tokens = uiTokens, shape = shape) }
    }

    @Composable
    override fun Modifier.tintedBadgeSurface(
        tokens: PocketSkinTokens,
        tone: Color,
        selected: Boolean,
        shape: Shape,
    ): Modifier {
        val uiTokens = resolveUiTokens(tokens)
        val resolvedTone = if (tone != Color.Unspecified) tone else uiTokens.colors.accent
        return with(delegate) {
            tintedBadgeSurface(tokens = uiTokens, tone = resolvedTone, selected = selected, shape = shape)
        }
    }

    @Composable
    override fun Modifier.surfaceRole(
        role: UiSurfaceRole,
        tokens: PocketSkinTokens,
        shape: Shape?,
        tint: Color,
        active: Boolean,
    ): Modifier {
        val uiTokens = resolveUiTokens(tokens)
        return with(delegate) {
            surfaceRole(role = role, tokens = uiTokens, shape = shape, tint = tint, active = active)
        }
    }

    @Composable
    override fun BottomSheet(
        onDismiss: () -> Unit,
        tokens: PocketSkinTokens,
        preset: GlassSheetPreset,
        fullBleedTop: Boolean,
        content: @Composable ColumnScope.() -> Unit,
    ) {
        delegate.SheetContainer(
            onDismiss = onDismiss,
            tokens = resolveUiTokens(tokens),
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
        delegate.SheetContainer(
            onDismiss = onDismiss,
            tokens = resolveUiTokens(tokens),
        ) {
            if (onBackPress != null) {
                DialogBackPressInterceptor(
                    enabled = interceptBackPress,
                    onBack = onBackPress,
                )
            }
            content()
        }
    }

    @Composable
    override fun SheetCloseButton(
        tokens: PocketSkinTokens,
        onClick: () -> Unit,
    ) {
        SheetCloseButton(night = tokens.night, inkMain = tokens.inkPrimary, onClick = onClick)
    }

    override fun equals(other: Any?): Boolean =
        other is UiSurfaceToPocketAdapter && other.plugin === plugin

    override fun hashCode(): Int = plugin.hashCode()
}

@Composable
internal fun rememberUiSurfaceProviderAdapter(delegate: PocketSurfaceProvider): UiSurfaceProvider =
    remember(delegate) {
        if (delegate is UiSurfaceToPocketAdapter) delegate.plugin.surfaceProvider
        else PocketSurfaceToUiAdapter(delegate)
    }
