package com.lumi.agentpocket

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import com.lumi.agentpocket.core.theme.ProvideAppLanguageLocals
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.window.PopupProperties
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.surface.UiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

/**
 * Pure deterministic visual specification for [AdaptiveDropdownMenu] across all four skin × lighting states:
 * - Liquid Glass Day / Night (`tokens.dialogShape`, luminous crystal gradient, Fresnel specular rim)
 * - Paper Journal Day / Night (`RoundedCornerShape(8.dp)`, archival cotton paper + seamless fiber grain + warm paper shadow,
 *   strictly zero Liquid Glass / `GlassProbe` dependency)
 */
internal data class AdaptiveMenuSpec(
    val paper: Boolean,
    val night: Boolean,
    val palette: String,
    val cornerRadiusDp: Float,
    val itemCornerRadiusDp: Float,
    val minWidthDp: Float,
    val maxWidthDp: Float,
    val itemMinHeightDp: Float,
    val containerTopColor: Color,
    val containerMidColor: Color,
    val containerBottomColor: Color,
    val representativeSurfaceColor: Color,
    val borderTopColor: Color,
    val borderMidColor: Color,
    val borderBottomColor: Color,
    val borderWidthDp: Float,
    val innerCatchlightColor: Color,
    val paperTopBindingColor: Color,
    val shadowColor: Color,
    val shadowElevationDp: Float,
    val textPrimary: Color,
    val textSecondary: Color,
    val accentColor: Color,
    val dangerColor: Color,
    val iconDefaultTint: Color,
    val pressHighlightColor: Color,
    val dividerColor: Color,
    val usesPaperTexture: Boolean,
    val usesContinuousSquircle: Boolean,
    val usesFresnelHighlight: Boolean
)

/**
 * Authoritative dual-skin token resolver for floating overflow / context menus (ISS-115).
 */
internal object AdaptiveMenuTokens {
    const val GLASS_CORNER_DP = 20f
    const val GLASS_ITEM_CORNER_DP = 12f
    const val PAPER_CORNER_DP = 8f
    const val PAPER_ITEM_CORNER_DP = 5f
    const val DEFAULT_MIN_WIDTH_DP = 216f
    const val DEFAULT_MAX_WIDTH_DP = 272f
    const val ITEM_MIN_HEIGHT_DP = 40f

    internal fun resolveProviderForCompat(useEditorialSkin: Boolean): UiSurfaceProvider {
        val targetSkinId = if (useEditorialSkin) "paper_journal" else "liquid_glass"
        return BuiltInSkinsBootstrap.resolveProvider(targetSkinId)
    }

    fun resolve(
        paper: Boolean,
        night: Boolean,
        palette: String = "mint",
        accentOverride: Color? = null
    ): AdaptiveMenuSpec {
        val provider = resolveProviderForCompat(useEditorialSkin = paper)
        return resolve(
            tokens = provider.resolveTokens(night = night, palette = palette),
            accentOverride = accentOverride,
        )
    }

    fun resolve(
        tokens: UiSkinTokens,
        accentOverride: Color? = null
    ): AdaptiveMenuSpec {
        val night = tokens.night
        val palette = tokens.palette
        val editorialSurface = !tokens.capabilities.floatingChrome
        val accent = accentOverride ?: tokens.colors.accent
        val surface = tokens.colors.modalBg.copy(alpha = tokens.colors.modalBg.alpha.coerceAtLeast(0.95f))
        val surfaceLum = surface.luminance()
        val dangerLum = tokens.colors.danger.luminance()
        val dangerContrast = (maxOf(surfaceLum, dangerLum) + 0.05f) / (minOf(surfaceLum, dangerLum) + 0.05f)
        val resolvedDanger = if (dangerContrast >= 5.2f) {
            tokens.colors.danger
        } else {
            lerp(tokens.colors.danger, tokens.colors.inkPrimary, 0.38f)
        }
        val pressHighlight = tokens.colors.softTint(accent).copy(alpha = 0.09f)
        val shadowAlpha = if (night) 0.55f else 0.14f

        return AdaptiveMenuSpec(
            paper = editorialSurface,
            night = night,
            palette = palette,
            cornerRadiusDp = if (tokens.capabilities.floatingChrome) GLASS_CORNER_DP else PAPER_CORNER_DP,
            itemCornerRadiusDp = if (tokens.capabilities.floatingChrome) GLASS_ITEM_CORNER_DP else PAPER_ITEM_CORNER_DP,
            minWidthDp = DEFAULT_MIN_WIDTH_DP,
            maxWidthDp = DEFAULT_MAX_WIDTH_DP,
            itemMinHeightDp = ITEM_MIN_HEIGHT_DP,
            containerTopColor = surface,
            containerMidColor = surface,
            containerBottomColor = surface,
            representativeSurfaceColor = surface,
            borderTopColor = tokens.colors.divider,
            borderMidColor = tokens.colors.divider,
            borderBottomColor = tokens.colors.divider,
            borderWidthDp = 1.0f,
            innerCatchlightColor = tokens.colors.divider,
            paperTopBindingColor = Color.Transparent,
            shadowColor = tokens.colors.scrimColor.copy(alpha = shadowAlpha),
            shadowElevationDp = if (night) 12f else 8f,
            textPrimary = tokens.colors.inkPrimary,
            textSecondary = tokens.colors.inkSecondary,
            accentColor = accent,
            dangerColor = resolvedDanger,
            iconDefaultTint = tokens.colors.inkSecondary,
            pressHighlightColor = pressHighlight,
            dividerColor = tokens.colors.divider,
            usesPaperTexture = editorialSurface,
            usesContinuousSquircle = tokens.capabilities.floatingChrome,
            usesFresnelHighlight = tokens.capabilities.floatingChrome,
        )
    }
}

private val LocalAdaptiveMenuSpec = staticCompositionLocalOf {
    AdaptiveMenuTokens.resolve(paper = false, night = false, palette = "mint")
}

/**
 * Unified Dual-Skin Floating Menu container replacing raw Material 3 [DropdownMenu] across AgentPocket.
 *
 * Strips Material 3's default opaque surface, tonal tint, and stiff gray elevation by hosting the
 * sculpted skin surface inside a transparent [DropdownMenu] popup window (preserving native
 * anchor alignment, screen-edge clamping, outside-tap & back-press dismissal, and corner-origin animation):
 * - **Liquid Glass (Day / Night)**: `tokens.dialogShape` high-clarity tinted crystal
 *   gradient, top dome specular gloss, subtle theme aura, inner catchlight, diagonal Fresnel rim,
 *   and soft cool diffusion shadow — safe in separate Popup windows with zero cross-window backdrop glitches.
 * - **Paper Journal (Day / Night)**: `RoundedCornerShape(8.dp)` tactile editorial index-note card
 *   rendered with skin card tokens, seamless cotton fiber grain, crisp ink
 *   border, top archival double-line binding detail, and warm stacked-paper shadow (**0 GlassProbe hits**).
 */
@Composable
internal fun AdaptiveDropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    night: Boolean,
    palette: String = "mint",
    paper: Boolean = !LocalUiSkinTokens.current.capabilities.floatingChrome,
    modifier: Modifier = Modifier,
    minWidth: Dp = AdaptiveMenuTokens.DEFAULT_MIN_WIDTH_DP.dp,
    maxWidth: Dp = AdaptiveMenuTokens.DEFAULT_MAX_WIDTH_DP.dp,
    offset: DpOffset = DpOffset(x = 8.dp, y = (-4).dp),
    accentOverride: Color? = null,
    properties: PopupProperties = PopupProperties(focusable = true),
    content: @Composable ColumnScope.() -> Unit
) {
    val activeProvider = LocalUiSurfaceProvider.current
    val activeTokens = LocalUiSkinTokens.current
    val requestedEditorial = paper
    val resolvedProvider = if (requestedEditorial == !activeTokens.capabilities.floatingChrome) {
        activeProvider
    } else {
        AdaptiveMenuTokens.resolveProviderForCompat(useEditorialSkin = requestedEditorial)
    }
    val skinTokens = if (
        activeTokens.skinId == resolvedProvider.skinId &&
        activeTokens.night == night &&
        activeTokens.palette == palette
    ) {
        activeTokens
    } else {
        remember(resolvedProvider, night, palette) {
            resolvedProvider.resolveTokens(night = night, palette = palette)
        }
    }
    if (skinTokens.capabilities.supportsLiveBackdrop && expanded && TRACE_GLASS) {
        GlassProbe.hit("AdaptiveDropdownMenu")
    }
    val spec = remember(skinTokens, accentOverride) {
        AdaptiveMenuTokens.resolve(
            tokens = skinTokens,
            accentOverride = accentOverride
        )
    }

    val menuBody: @Composable () -> Unit = {
        ProvideAppLanguageLocals {
            CompositionLocalProvider(
                LocalUiSurfaceProvider provides resolvedProvider,
                LocalUiSkinTokens provides skinTokens,
                LocalAdaptiveMenuSpec provides spec,
                LocalContentColor provides spec.textPrimary
            ) {
                // Transparent breathing room so soft diffusion glow / warm stacked shadow never clips
                Box(
                    modifier = Modifier.padding(
                        start = 10.dp,
                        end = 8.dp,
                        top = 2.dp,
                        bottom = 12.dp
                    )
                ) {
                    val menuShape: Shape = skinTokens.shapes.dialog
                    val menuTokens = remember(skinTokens, spec) {
                        skinTokens.copy(
                            colors = skinTokens.colors.copy(
                                accent = spec.accentColor,
                                modalBg = spec.representativeSurfaceColor,
                            ),
                        )
                    }
                    val surfaceModifier = with(resolvedProvider) {
                        Modifier.menuOverlaySurface(
                            tokens = menuTokens,
                            shape = menuShape,
                        )
                    }
                    val maxMenuHeight = (androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp - 148)
                        .coerceAtLeast(300).dp
                    Column(
                        modifier = modifier
                            .widthIn(min = minWidth, max = maxWidth)
                            .heightIn(max = maxMenuHeight)
                            .then(surfaceModifier)
                            .verticalScroll(rememberScrollState())
                            .padding(
                                start = 6.dp,
                                end = 6.dp,
                                top = 6.dp,
                                bottom = 8.dp
                            ),
                        verticalArrangement = Arrangement.spacedBy(1.dp),
                        content = content
                    )
                }
            }
        }
    }

    val portal = LocalPocketOverlayPortal.current
    if (portal != null) {
        var anchorBoundsInRoot by remember { mutableStateOf<Rect?>(null) }
        val portalId = remember { "adaptive-menu-${System.identityHashCode(Any())}" }
        Box(
            modifier = Modifier.onGloballyPositioned { coords ->
                val anchor = coords.parentLayoutCoordinates ?: coords
                anchorBoundsInRoot = Rect(anchor.positionInRoot(), anchor.size.toSize())
            },
        )
        val entry = remember(portalId) {
            PocketOverlayPortalEntry(
                id = portalId,
                anchorBoundsInRoot = anchorBoundsInRoot,
                offset = offset,
                onDismiss = onDismissRequest,
                fullscreenModal = false,
                content = menuBody,
            )
        }
        entry.anchorBoundsInRoot = anchorBoundsInRoot
        entry.offset = offset
        entry.onDismiss = onDismissRequest
        entry.content = menuBody
        DisposableEffect(portal, portalId, expanded) {
            if (expanded) {
                portal.upsert(entry)
            } else {
                portal.remove(portalId)
            }
            onDispose {
                portal.remove(portalId)
            }
        }
        return
    }

    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        offset = offset,
        properties = properties,
        shape = RectangleShape,
        containerColor = Color.Transparent,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
        border = null
    ) {
        menuBody()
    }
}

/**
 * Refined dual-skin menu item with custom rounded press tint (zero harsh Material 3 gray rectangle ripple),
 * optional `17.dp` leading monoline icon slot, and optional trailing badge/swatch slot.
 */
@Composable
internal fun AdaptiveDropdownMenuItem(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    emphasized: Boolean = false,
    destructive: Boolean = false,
    tint: Color? = null,
    leadingIcon: (@Composable (Color) -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null
) {
    val spec = LocalAdaptiveMenuSpec.current
    val skinTokens = LocalUiSkinTokens.current
    val textColor = when {
        tint != null -> tint
        destructive -> spec.dangerColor
        emphasized -> spec.accentColor
        else -> spec.textPrimary
    }.let { if (enabled) it else it.copy(alpha = 0.45f) }

    val iconColor = when {
        tint != null -> tint
        destructive -> spec.dangerColor
        emphasized -> spec.accentColor
        else -> spec.iconDefaultTint
    }.let { if (enabled) it else it.copy(alpha = 0.45f) }

    AdaptiveDropdownMenuItem(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        iconTint = iconColor,
        leadingIcon = leadingIcon,
        trailing = trailing
    ) {
        Text(
            text = label,
            fontSize = 13.5.sp,
            lineHeight = 18.sp,
            fontFamily = if (emphasized) skinTokens.typography.titleFont else skinTokens.typography.bodyFont,
            fontWeight = when {
                emphasized || destructive -> FontWeight.SemiBold
                else -> FontWeight.Medium
            },
            color = textColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false)
        )
    }
}

/**
 * Custom-content overload for rich menu rows such as [SubagentRatioText] or draft badges,
 * inheriting the exact same dual-skin item height, spacing, icon slot, and rounded press feedback.
 */
@Composable
internal fun AdaptiveDropdownMenuItem(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    iconTint: Color? = null,
    leadingIcon: (@Composable (Color) -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable RowScope.() -> Unit
) {
    val spec = LocalAdaptiveMenuSpec.current
    val itemShape: Shape = RoundedCornerShape(spec.itemCornerRadiusDp.dp)
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val pressBg by animateColorAsState(
        targetValue = if (pressed && enabled) spec.pressHighlightColor else Color.Transparent,
        animationSpec = tween(durationMillis = if (pressed) 55 else 140),
        label = "adaptiveMenuItemPressBg"
    )
    val resolvedIconTint = (iconTint ?: spec.iconDefaultTint).let {
        if (enabled) it else it.copy(alpha = 0.45f)
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = spec.itemMinHeightDp.dp)
            .clip(itemShape)
            .background(pressBg)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = enabled,
                onClick = onClick
            )
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (leadingIcon != null) {
            Box(
                modifier = Modifier.size(18.dp),
                contentAlignment = Alignment.Center
            ) {
                leadingIcon(resolvedIconTint)
            }
        }
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            content = content
        )
        if (trailing != null) {
            trailing()
        }
    }
}

/**
 * Delicate horizontal logical-group separator tuned for both Liquid Glass hairlines and Paper Journal ink rules.
 */
@Composable
internal fun AdaptiveDropdownMenuDivider(
    modifier: Modifier = Modifier,
    horizontalInset: Dp = 10.dp
) {
    val skinTokens = LocalUiSkinTokens.current
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalInset, vertical = 3.5.dp)
            .height(0.75.dp)
            .background(skinTokens.colors.divider)
    )
}

/**
 * Small color swatch dot used as a subtle trailing indicator for palette / theme cycling menu rows.
 */
@Composable
internal fun AdaptiveMenuSwatchDot(
    color: Color,
    size: Dp = 8.5.dp
) {
    val skinTokens = LocalUiSkinTokens.current
    val animatedColor by animateColorAsState(
        targetValue = color,
        animationSpec = tween(durationMillis = 160),
        label = "adaptiveMenuSwatchDotColor"
    )
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(animatedColor)
            .border(0.8.dp, skinTokens.colors.divider, CircleShape)
    )
}

/**
 * Cohesive `16.5-17.dp` monoline vector icon set (`1.55.dp` rounded stroke) crafted for
 * AgentPocket's dual-skin floating menus — zero dependency on `material-icons-extended`.
 */
internal object AdaptiveMenuIcons {
    private val ICON_SIZE = 16.5.dp

    @Composable
    fun Update(tint: Color, size: Dp = ICON_SIZE) {
        Canvas(Modifier.size(size)) {
            val w = this.size.width
            val h = this.size.height
            val sw = 1.5.dp.toPx()
            val st = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
            drawCircle(tint.copy(alpha = 0.14f), radius = w * 0.42f, center = Offset(w * 0.5f, h * 0.5f))
            drawCircle(tint, radius = w * 0.42f, center = Offset(w * 0.5f, h * 0.5f), style = st)
            drawLine(tint, Offset(w * 0.5f, h * 0.70f), Offset(w * 0.5f, h * 0.32f), sw, StrokeCap.Round)
            val head = Path().apply {
                moveTo(w * 0.34f, h * 0.46f)
                lineTo(w * 0.50f, h * 0.30f)
                lineTo(w * 0.66f, h * 0.46f)
            }
            drawPath(head, tint, style = st)
        }
    }

    @Composable
    fun Outline(tint: Color, size: Dp = ICON_SIZE) {
        Canvas(Modifier.size(size)) {
            val w = this.size.width
            val h = this.size.height
            val sw = 1.5.dp.toPx()
            val r = 1.15.dp.toPx()
            val ys = floatArrayOf(0.26f, 0.50f, 0.74f)
            val ends = floatArrayOf(0.86f, 0.76f, 0.64f)
            for (i in ys.indices) {
                val y = h * ys[i]
                drawCircle(tint, r, Offset(w * 0.18f, y))
                drawLine(tint, Offset(w * 0.35f, y), Offset(w * ends[i], y), sw, StrokeCap.Round)
            }
        }
    }

    @Composable
    fun Sliders(tint: Color, size: Dp = ICON_SIZE) {
        Canvas(Modifier.size(size)) {
            val w = this.size.width
            val h = this.size.height
            val sw = 1.5.dp.toPx()
            val st = Stroke(sw, cap = StrokeCap.Round)
            val y1 = h * 0.32f
            val y2 = h * 0.68f
            val knobR = w * 0.12f
            drawLine(tint, Offset(w * 0.14f, y1), Offset(w * 0.86f, y1), sw, StrokeCap.Round)
            drawCircle(tint.copy(alpha = 0.18f), knobR, Offset(w * 0.38f, y1))
            drawCircle(tint, knobR, Offset(w * 0.38f, y1), style = st)

            drawLine(tint, Offset(w * 0.14f, y2), Offset(w * 0.86f, y2), sw, StrokeCap.Round)
            drawCircle(tint.copy(alpha = 0.18f), knobR, Offset(w * 0.64f, y2))
            drawCircle(tint, knobR, Offset(w * 0.64f, y2), style = st)
        }
    }

    @Composable
    fun XmlTags(tint: Color, size: Dp = ICON_SIZE) {
        Canvas(Modifier.size(size)) {
            val w = this.size.width
            val h = this.size.height
            val sw = 1.5.dp.toPx()
            val st = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
            val left = Path().apply {
                moveTo(w * 0.34f, h * 0.28f)
                lineTo(w * 0.14f, h * 0.50f)
                lineTo(w * 0.34f, h * 0.72f)
            }
            val right = Path().apply {
                moveTo(w * 0.66f, h * 0.28f)
                lineTo(w * 0.86f, h * 0.50f)
                lineTo(w * 0.66f, h * 0.72f)
            }
            drawPath(left, tint, style = st)
            drawPath(right, tint, style = st)
            drawLine(tint, Offset(w * 0.56f, h * 0.22f), Offset(w * 0.44f, h * 0.78f), sw, StrokeCap.Round)
        }
    }

    @Composable
    fun Subagents(
        tint: Color,
        size: Dp = ICON_SIZE,
        hierarchy: SubagentIconHierarchy = SubagentIconHierarchy.PRIMARY,
        active: Boolean = false,
        night: Boolean = false,
        paper: Boolean = !LocalUiSkinTokens.current.capabilities.floatingChrome
    ) {
        val aspect = SubagentRatioDisplay.CLUSTER_VIEWBOX_HEIGHT / SubagentRatioDisplay.CLUSTER_VIEWBOX_WIDTH
        SubagentClusterIcon(
            tint = tint,
            active = active,
            hierarchy = hierarchy,
            night = night,
            paper = paper,
            modifier = Modifier.size(width = size, height = size * aspect)
        )
    }

    @Composable
    fun MapView(tint: Color, size: Dp = ICON_SIZE) {
        Canvas(Modifier.size(size)) {
            val w = this.size.width
            val h = this.size.height
            val sw = 1.45.dp.toPx()
            val st = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
            val map = Path().apply {
                moveTo(w * 0.14f, h * 0.26f)
                lineTo(w * 0.38f, h * 0.18f)
                lineTo(w * 0.62f, h * 0.28f)
                lineTo(w * 0.86f, h * 0.20f)
                lineTo(w * 0.86f, h * 0.74f)
                lineTo(w * 0.62f, h * 0.82f)
                lineTo(w * 0.38f, h * 0.72f)
                lineTo(w * 0.14f, h * 0.80f)
                close()
            }
            drawPath(map, tint, style = st)
            drawLine(tint.copy(alpha = 0.75f), Offset(w * 0.38f, h * 0.18f), Offset(w * 0.38f, h * 0.72f), sw * 0.85f, StrokeCap.Round)
            drawLine(tint.copy(alpha = 0.75f), Offset(w * 0.62f, h * 0.28f), Offset(w * 0.62f, h * 0.82f), sw * 0.85f, StrokeCap.Round)
        }
    }

    @Composable
    fun ChatView(tint: Color, size: Dp = ICON_SIZE) {
        Canvas(Modifier.size(size)) {
            val w = this.size.width
            val h = this.size.height
            val sw = 1.45.dp.toPx()
            val st = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
            val bubble = Path().apply {
                moveTo(w * 0.22f, h * 0.20f)
                lineTo(w * 0.78f, h * 0.20f)
                quadraticTo(w * 0.88f, h * 0.20f, w * 0.88f, h * 0.30f)
                lineTo(w * 0.88f, h * 0.62f)
                quadraticTo(w * 0.88f, h * 0.72f, w * 0.78f, h * 0.72f)
                lineTo(w * 0.42f, h * 0.72f)
                lineTo(w * 0.22f, h * 0.84f)
                lineTo(w * 0.26f, h * 0.72f)
                lineTo(w * 0.22f, h * 0.72f)
                quadraticTo(w * 0.12f, h * 0.72f, w * 0.12f, h * 0.62f)
                lineTo(w * 0.12f, h * 0.30f)
                quadraticTo(w * 0.12f, h * 0.20f, w * 0.22f, h * 0.20f)
                close()
            }
            drawPath(bubble, tint, style = st)
            drawLine(tint, Offset(w * 0.32f, h * 0.42f), Offset(w * 0.68f, h * 0.42f), sw * 0.9f, StrokeCap.Round)
            drawLine(tint, Offset(w * 0.32f, h * 0.56f), Offset(w * 0.56f, h * 0.56f), sw * 0.9f, StrokeCap.Round)
        }
    }

    @Composable
    fun Palette(tint: Color, size: Dp = ICON_SIZE) {
        PaletteDropIcon(tint = tint, size = size)
    }

    @Composable
    fun StreamPace(tint: Color, size: Dp = ICON_SIZE) {
        Canvas(Modifier.size(size)) {
            val w = this.size.width
            val h = this.size.height
            val sw = 1.5.dp.toPx()
            val st = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
            val wave = Path().apply {
                moveTo(w * 0.12f, h * 0.54f)
                cubicTo(w * 0.26f, h * 0.22f, w * 0.42f, h * 0.22f, w * 0.50f, h * 0.50f)
                cubicTo(w * 0.58f, h * 0.78f, w * 0.74f, h * 0.78f, w * 0.88f, h * 0.46f)
            }
            drawPath(wave, tint, style = st)
        }
    }

    @Composable
    fun EdgeHandleSide(tint: Color, leftSide: Boolean, size: Dp = ICON_SIZE) {
        Canvas(Modifier.size(size)) {
            val w = this.size.width
            val h = this.size.height
            val sw = 1.4.dp.toPx()
            val frameLeft = w * 0.18f
            val frameTop = h * 0.14f
            val frameW = w * 0.64f
            val frameH = h * 0.72f
            drawRoundRect(
                color = tint.copy(alpha = 0.72f),
                topLeft = Offset(frameLeft, frameTop),
                size = Size(frameW, frameH),
                cornerRadius = CornerRadius(w * 0.14f, h * 0.14f),
                style = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
            )
            val earW = 2.4.dp.toPx()
            val earH = frameH * 0.42f
            val earTop = frameTop + (frameH - earH) * 0.5f
            val earLeft = if (leftSide) frameLeft else (frameLeft + frameW - earW)
            drawRoundRect(
                color = tint,
                topLeft = Offset(earLeft, earTop),
                size = Size(earW, earH),
                cornerRadius = CornerRadius(earW * 0.5f, earW * 0.5f)
            )
        }
    }

    @Composable
    fun Rename(tint: Color, size: Dp = ICON_SIZE) {
        Canvas(Modifier.size(size)) {
            val w = this.size.width
            val h = this.size.height
            val sw = 1.45.dp.toPx()
            val st = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
            val pen = Path().apply {
                moveTo(w * 0.20f, h * 0.80f)
                lineTo(w * 0.26f, h * 0.58f)
                lineTo(w * 0.66f, h * 0.18f)
                lineTo(w * 0.82f, h * 0.34f)
                lineTo(w * 0.42f, h * 0.74f)
                close()
            }
            drawPath(pen, tint, style = st)
            drawLine(tint, Offset(w * 0.56f, h * 0.28f), Offset(w * 0.72f, h * 0.44f), sw * 0.85f, StrokeCap.Round)
            drawLine(tint.copy(alpha = 0.72f), Offset(w * 0.54f, h * 0.82f), Offset(w * 0.84f, h * 0.82f), sw * 0.9f, StrokeCap.Round)
        }
    }

    @Composable
    fun Settings(tint: Color, size: Dp = ICON_SIZE) {
        Canvas(Modifier.size(size)) {
            val w = this.size.width
            val h = this.size.height
            val cx = w * 0.5f
            val cy = h * 0.5f
            val sw = 1.45.dp.toPx()
            val st = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
            drawCircle(tint.copy(alpha = 0.14f), radius = w * 0.17f, center = Offset(cx, cy))
            drawCircle(tint, radius = w * 0.17f, center = Offset(cx, cy), style = st)
            val hex = Path().apply {
                for (i in 0 until 6) {
                    val a = (i * Math.PI / 3.0) - Math.PI / 6.0
                    val px = cx + (kotlin.math.cos(a) * w * 0.40f).toFloat()
                    val py = cy + (kotlin.math.sin(a) * h * 0.40f).toFloat()
                    if (i == 0) moveTo(px, py) else lineTo(px, py)
                }
                close()
            }
            drawPath(hex, tint, style = st)
        }
    }

    @Composable
    fun IssueFlag(tint: Color, size: Dp = ICON_SIZE) {
        Canvas(Modifier.size(size)) {
            val w = this.size.width
            val h = this.size.height
            val sw = 1.5.dp.toPx()
            val st = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
            drawCircle(tint.copy(alpha = 0.12f), radius = w * 0.40f, center = Offset(w * 0.5f, h * 0.5f))
            drawCircle(tint, radius = w * 0.40f, center = Offset(w * 0.5f, h * 0.5f), style = st)
            drawLine(tint, Offset(w * 0.5f, h * 0.30f), Offset(w * 0.5f, h * 0.54f), sw, StrokeCap.Round)
            drawCircle(tint, radius = 1.05.dp.toPx(), center = Offset(w * 0.5f, h * 0.68f))
        }
    }

    @Composable
    fun IdeaSpark(tint: Color, size: Dp = ICON_SIZE) {
        Canvas(Modifier.size(size)) {
            val w = this.size.width
            val h = this.size.height
            val cx = w * 0.5f
            val cy = h * 0.5f
            val r = w * 0.38f
            val sw = 1.45.dp.toPx()
            val st = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
            val spark = Path().apply {
                addSculptedStarburst(cx = cx, cy = cy, rx = r, ry = r)
            }
            drawPath(spark, tint.copy(alpha = 0.16f))
            drawPath(spark, tint, style = st)
        }
    }

    @Composable
    fun Archive(tint: Color, size: Dp = ICON_SIZE) {
        Canvas(Modifier.size(size)) {
            val w = this.size.width
            val h = this.size.height
            val sw = 1.45.dp.toPx()
            val st = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
            drawRoundRect(
                color = tint,
                topLeft = Offset(w * 0.14f, h * 0.18f),
                size = Size(w * 0.72f, h * 0.22f),
                cornerRadius = CornerRadius(w * 0.08f, h * 0.08f),
                style = st
            )
            drawRoundRect(
                color = tint,
                topLeft = Offset(w * 0.20f, h * 0.40f),
                size = Size(w * 0.60f, h * 0.42f),
                cornerRadius = CornerRadius(w * 0.08f, h * 0.08f),
                style = st
            )
            drawLine(tint, Offset(w * 0.40f, h * 0.58f), Offset(w * 0.60f, h * 0.58f), sw, StrokeCap.Round)
        }
    }
}
