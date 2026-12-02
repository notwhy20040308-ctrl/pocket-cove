package com.lumi.agentpocket

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.PopupProperties
import com.kyant.capsule.ContinuousRoundedRectangle

/**
 * Pure deterministic visual specification for [AdaptiveDropdownMenu] across all four skin × lighting states:
 * - Liquid Glass Day / Night (`ContinuousRoundedRectangle(20.dp)`, luminous crystal gradient, Fresnel specular rim)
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

    fun resolve(
        paper: Boolean,
        night: Boolean,
        palette: String = "mint",
        accentOverride: Color? = null
    ): AdaptiveMenuSpec {
        if (paper) {
            val card = JournalPaper.card(night)
            val ink = JournalPaper.ink(night)
            val inkMuted = JournalPaper.inkMuted(night)
            val rule = JournalPaper.rule(night)
            val stamp = accentOverride ?: JournalPaper.stamp(palette, night)
            val margin = JournalPaper.margin(night)
            return AdaptiveMenuSpec(
                paper = true,
                night = night,
                palette = palette,
                cornerRadiusDp = PAPER_CORNER_DP,
                itemCornerRadiusDp = PAPER_ITEM_CORNER_DP,
                minWidthDp = DEFAULT_MIN_WIDTH_DP,
                maxWidthDp = DEFAULT_MAX_WIDTH_DP,
                itemMinHeightDp = ITEM_MIN_HEIGHT_DP,
                containerTopColor = card,
                containerMidColor = card,
                containerBottomColor = card,
                representativeSurfaceColor = card,
                borderTopColor = rule,
                borderMidColor = rule,
                borderBottomColor = rule,
                borderWidthDp = 1.0f,
                innerCatchlightColor = if (night) {
                    Color(0xFFEFE7DA).copy(alpha = 0.06f)
                } else {
                    Color.White.copy(alpha = 0.55f)
                },
                paperTopBindingColor = JournalPaper.ruleStrong(night).copy(alpha = if (night) 0.42f else 0.58f),
                shadowColor = JournalPaper.shadow(night),
                shadowElevationDp = if (night) 7f else 5f,
                textPrimary = ink,
                textSecondary = inkMuted,
                accentColor = stamp,
                dangerColor = margin,
                iconDefaultTint = inkMuted,
                pressHighlightColor = JournalPaper.inset(night).copy(alpha = if (night) 0.85f else 0.78f),
                dividerColor = rule.copy(alpha = if (night) 0.85f else 0.78f),
                usesPaperTexture = true,
                usesContinuousSquircle = false,
                usesFresnelHighlight = false
            )
        }

        val inkMain = DreamColors.inkPrimary(night, palette)
        val inkSub = DreamColors.inkSecondary(night, palette)
        val accent = accentOverride ?: DreamColors.themeAccent(palette, night)

        val topColor: Color
        val midColor: Color
        val bottomColor: Color
        if (night) {
            topColor = Color(0xF5172133)
            midColor = Color(0xF3131C2C)
            bottomColor = Color(0xF2101827)
        } else {
            when (palette) {
                "cream" -> {
                    topColor = Color(0xE8FFF9F1)
                    midColor = Color(0xE3FCF4EA)
                    bottomColor = Color(0xDDFAF0E4)
                }
                "mint" -> {
                    topColor = Color(0xE8F3FBF8)
                    midColor = Color(0xE3EDF7F3)
                    bottomColor = Color(0xDDEAF5F0)
                }
                else -> {
                    topColor = Color(0xE8F6FAFF)
                    midColor = Color(0xE3F2F7FD)
                    bottomColor = Color(0xDDF0F6FC)
                }
            }
        }

        return AdaptiveMenuSpec(
            paper = false,
            night = night,
            palette = palette,
            cornerRadiusDp = GLASS_CORNER_DP,
            itemCornerRadiusDp = GLASS_ITEM_CORNER_DP,
            minWidthDp = DEFAULT_MIN_WIDTH_DP,
            maxWidthDp = DEFAULT_MAX_WIDTH_DP,
            itemMinHeightDp = ITEM_MIN_HEIGHT_DP,
            containerTopColor = topColor,
            containerMidColor = midColor,
            containerBottomColor = bottomColor,
            representativeSurfaceColor = bottomColor,
            borderTopColor = Color.White.copy(alpha = if (night) 0.50f else 0.96f),
            borderMidColor = if (night) {
                Color(0xFF7DD3FC).copy(alpha = 0.34f)
            } else {
                accent.copy(alpha = 0.28f)
            },
            borderBottomColor = if (night) {
                Color(0xFF93C5FD).copy(alpha = 0.18f)
            } else {
                Color.White.copy(alpha = 0.72f)
            },
            borderWidthDp = 1.0f,
            innerCatchlightColor = Color.White.copy(alpha = if (night) 0.28f else 0.88f),
            paperTopBindingColor = Color.Transparent,
            shadowColor = if (night) Color.Black.copy(alpha = 0.68f) else Color(0xFF0A192F).copy(alpha = 0.18f),
            shadowElevationDp = if (night) 16f else 14f,
            textPrimary = inkMain,
            textSecondary = inkSub,
            accentColor = accent,
            dangerColor = if (night) Color(0xFFFCA5A5) else Color(0xFFA81E2B),
            iconDefaultTint = inkMain.copy(alpha = if (night) 0.80f else 0.74f),
            pressHighlightColor = if (night) {
                Color.White.copy(alpha = 0.10f)
            } else {
                accent.copy(alpha = 0.095f)
            },
            dividerColor = if (night) {
                Color.White.copy(alpha = 0.10f)
            } else {
                inkMain.copy(alpha = 0.085f)
            },
            usesPaperTexture = false,
            usesContinuousSquircle = true,
            usesFresnelHighlight = true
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
 * sculpted dual-skin surface inside a transparent [DropdownMenu] popup window (preserving native
 * anchor alignment, screen-edge clamping, outside-tap & back-press dismissal, and corner-origin animation):
 * - **Liquid Glass (Day / Night)**: `ContinuousRoundedRectangle(20.dp)` high-clarity tinted crystal
 *   gradient, top dome specular gloss, subtle theme aura, inner catchlight, diagonal Fresnel rim,
 *   and soft cool diffusion shadow — safe in separate Popup windows with zero cross-window backdrop glitches.
 * - **Paper Journal (Day / Night)**: `RoundedCornerShape(8.dp)` tactile editorial index-note card
 *   rendered with `JournalPaper.card`, seamless `PaperTextureCache` cotton fiber grain, crisp ink
 *   border, top archival double-line binding detail, and warm stacked-paper shadow (**0 GlassProbe hits**).
 */
@Composable
internal fun AdaptiveDropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    night: Boolean,
    palette: String = "mint",
    paper: Boolean = LocalPaperJournal.current,
    modifier: Modifier = Modifier,
    minWidth: Dp = AdaptiveMenuTokens.DEFAULT_MIN_WIDTH_DP.dp,
    maxWidth: Dp = AdaptiveMenuTokens.DEFAULT_MAX_WIDTH_DP.dp,
    offset: DpOffset = DpOffset(x = 8.dp, y = (-4).dp),
    accentOverride: Color? = null,
    properties: PopupProperties = PopupProperties(focusable = true),
    content: @Composable ColumnScope.() -> Unit
) {
    if (!paper && expanded && TRACE_GLASS) {
        GlassProbe.hit("AdaptiveDropdownMenu")
    }
    val spec = remember(paper, night, palette, accentOverride) {
        AdaptiveMenuTokens.resolve(
            paper = paper,
            night = night,
            palette = palette,
            accentOverride = accentOverride
        )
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
        ProvideAppLanguageLocals {
        CompositionLocalProvider(
            LocalAdaptiveMenuSpec provides spec,
            LocalContentColor provides spec.textPrimary
        ) {
            // Transparent breathing room inside Popup window so soft diffusion glow / warm stacked shadow never clips
            Box(
                modifier = Modifier.padding(
                    start = 10.dp,
                    end = 8.dp,
                    top = 2.dp,
                    bottom = 12.dp
                )
            ) {
                val surfaceModifier = if (spec.paper) {
                    Modifier.paperJournalMenuSurface(spec)
                } else {
                    Modifier.liquidGlassMenuSurface(spec)
                }
                Column(
                    modifier = modifier
                        .widthIn(min = minWidth, max = maxWidth)
                        .then(surfaceModifier)
                        .padding(
                            start = 6.dp,
                            end = 6.dp,
                            top = if (spec.paper) 8.dp else 6.dp,
                            bottom = 6.dp
                        ),
                    verticalArrangement = Arrangement.spacedBy(1.dp),
                    content = content
                )
            }
        }
        }
    }
}

private fun Modifier.paperJournalMenuSurface(spec: AdaptiveMenuSpec): Modifier {
    val corner = spec.cornerRadiusDp.dp
    val shape: Shape = RoundedCornerShape(corner)
    val bg = spec.containerTopColor
    val borderCol = spec.borderTopColor
    val shadowCol = spec.shadowColor
    val topBinding = spec.paperTopBindingColor
    val innerLight = spec.innerCatchlightColor
    val night = spec.night

    return this
        .drawBehind {
            val r = corner.toPx()
            val offX = 2.5.dp.toPx()
            val offY = 3.2.dp.toPx()
            // Warm physical stacked-paper offset shadow (never cold gray Material elevation)
            drawRoundRect(
                color = shadowCol.copy(alpha = if (night) 0.72f else 0.88f),
                topLeft = Offset(offX, offY),
                size = size,
                cornerRadius = CornerRadius(r, r)
            )
            // Soft outer warm paper drop ambient
            drawRoundRect(
                color = shadowCol.copy(alpha = if (night) 0.34f else 0.36f),
                topLeft = Offset(offX * 1.6f, offY * 1.7f),
                size = size,
                cornerRadius = CornerRadius(r + 1.dp.toPx(), r + 1.dp.toPx())
            )
        }
        .shadow(
            elevation = spec.shadowElevationDp.dp,
            shape = shape,
            ambientColor = shadowCol,
            spotColor = shadowCol,
            clip = false
        )
        .clip(shape)
        .drawWithCache {
            val outline = shape.createOutline(size, layoutDirection, this)
            val strokePx = spec.borderWidthDp.dp.toPx()
            val innerPx = 0.65.dp.toPx()
            val bindingTopY = 3.5.dp.toPx()
            val bindingInsetX = 10.dp.toPx()
            val grain = PaperTextureCache.overlayBrush(night)

            onDrawWithContent {
                drawOutline(outline = outline, color = bg)
                if (grain != null) {
                    drawOutline(outline = outline, brush = grain)
                }
                // Delicate top archival binding accent double-hairline
                if (size.width > bindingInsetX * 2f + 12f) {
                    drawLine(
                        color = topBinding,
                        start = Offset(bindingInsetX, bindingTopY),
                        end = Offset(size.width - bindingInsetX, bindingTopY),
                        strokeWidth = 1.25.dp.toPx(),
                        cap = StrokeCap.Round
                    )
                    drawLine(
                        color = borderCol.copy(alpha = 0.55f),
                        start = Offset(bindingInsetX, bindingTopY + 2.2.dp.toPx()),
                        end = Offset(size.width - bindingInsetX, bindingTopY + 2.2.dp.toPx()),
                        strokeWidth = 0.55.dp.toPx(),
                        cap = StrokeCap.Round
                    )
                }
                drawContent()
                // Crisp warm inner paper highlight + 1dp archival ink frame
                drawOutline(outline = outline, color = innerLight, style = Stroke(width = innerPx))
                drawOutline(outline = outline, color = borderCol, style = Stroke(width = strokePx))
            }
        }
}

private fun Modifier.liquidGlassMenuSurface(spec: AdaptiveMenuSpec): Modifier {
    val shape: Shape = ContinuousRoundedRectangle(spec.cornerRadiusDp.dp)
    val night = spec.night
    val ambientShadow = spec.shadowColor
    val spotShadow = if (night) {
        Color.Black.copy(alpha = 0.80f)
    } else {
        spec.accentColor.copy(alpha = 0.22f)
    }

    return this
        .shadow(
            elevation = spec.shadowElevationDp.dp,
            shape = shape,
            ambientColor = ambientShadow,
            spotColor = spotShadow,
            clip = false
        )
        .clip(shape)
        .drawWithCache {
            val w = size.width.coerceAtLeast(1f)
            val h = size.height.coerceAtLeast(1f)
            val outline = shape.createOutline(size, layoutDirection, this)

            val bodyBrush = Brush.verticalGradient(
                0.00f to spec.containerTopColor,
                0.48f to spec.containerMidColor,
                1.00f to spec.containerBottomColor
            )
            // Upper-right theme aura optically tying the menu back to the top-right anchor island
            val anchorAuraBrush = Brush.radialGradient(
                colors = listOf(
                    spec.accentColor.copy(alpha = if (night) 0.14f else 0.085f),
                    Color.Transparent
                ),
                center = Offset(w * 0.86f, h * 0.06f),
                radius = maxOf(w, h) * 0.72f
            )
            // Curved convex skylight dome gloss + whisper bottom bounce
            val domeSheenBrush = Brush.verticalGradient(
                0.00f to Color.White.copy(alpha = if (night) 0.14f else 0.56f),
                0.20f to Color.White.copy(alpha = if (night) 0.03f else 0.14f),
                0.78f to Color.Transparent,
                1.00f to if (night) {
                    Color(0xFF7DD3FC).copy(alpha = 0.07f)
                } else {
                    spec.accentColor.copy(alpha = 0.06f)
                }
            )
            val innerCatchlightBrush = Brush.verticalGradient(
                0.00f to spec.innerCatchlightColor,
                0.22f to spec.innerCatchlightColor.copy(alpha = 0.16f),
                1.00f to Color.Transparent
            )
            val fresnelRimBrush = Brush.linearGradient(
                0.00f to spec.borderTopColor,
                0.42f to spec.borderMidColor,
                1.00f to spec.borderBottomColor,
                start = Offset(0f, 0f),
                end = Offset(w * 0.92f, h)
            )
            val strokePx = spec.borderWidthDp.dp.toPx()
            val catchlightPx = 0.65.dp.toPx()

            onDrawWithContent {
                drawOutline(outline = outline, brush = bodyBrush)
                drawOutline(outline = outline, brush = anchorAuraBrush)
                drawOutline(outline = outline, brush = domeSheenBrush)
                drawContent()
                drawOutline(outline = outline, brush = innerCatchlightBrush, style = Stroke(width = catchlightPx))
                drawOutline(outline = outline, brush = fresnelRimBrush, style = Stroke(width = strokePx))
            }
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
            fontFamily = if (spec.paper && emphasized) FontFamily.Serif else FontFamily.Default,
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
    val itemShape: Shape = if (spec.usesContinuousSquircle) {
        ContinuousRoundedRectangle(spec.itemCornerRadiusDp.dp)
    } else {
        RoundedCornerShape(spec.itemCornerRadiusDp.dp)
    }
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
    val spec = LocalAdaptiveMenuSpec.current
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalInset, vertical = 3.5.dp)
            .height(if (spec.paper) 0.75.dp else 0.6.dp)
            .background(spec.dividerColor)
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
    val spec = LocalAdaptiveMenuSpec.current
    val animatedColor by animateColorAsState(
        targetValue = color,
        animationSpec = tween(durationMillis = 160),
        label = "adaptiveMenuSwatchDotColor"
    )
    val ringColor = if (spec.paper) {
        JournalPaper.rule(spec.night)
    } else {
        Color.White.copy(alpha = if (spec.night) 0.28f else 0.85f)
    }
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(animatedColor)
            .border(0.8.dp, ringColor, CircleShape)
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
        paper: Boolean = LocalPaperJournal.current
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
