package com.lumi.agentpocket

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.AbsoluteRoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.*
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.highlight.Highlight

internal data class PanelStyle(
    val surface: Color, val ink: Color, val muted: Color, val accent: Color, val divider: Color,
    val titleSize: TextUnit, val bodySize: TextUnit, val inset: Dp, val gap: Dp, val radius: Dp, val layered: Boolean
)

internal class SidebarMaterial(
    val night: Boolean, val palette: String, val paper: Boolean, val style: PanelStyle,
    val title: TextStyle, val body: TextStyle, val caption: TextStyle, val action: TextStyle,
    val onAccent: Color
) {
    val readableSurface = sidebarContrastSurface(style.surface, night)

    @Composable
    fun panelSurface(floating: Boolean, left: Boolean): Modifier {
        val inside = 24.dp
        val shape = if (!floating) RoundedCornerShape(style.radius) else if (left) {
            AbsoluteRoundedCornerShape(topRight = inside, bottomRight = inside)
        } else {
            AbsoluteRoundedCornerShape(topLeft = inside, bottomLeft = inside)
        }
        if (paper) {
            return Modifier.clip(shape).background(style.surface)
                .journalPaperGrain(night, .45f).border(.5.dp, style.divider, shape)
        }
        val useFullOptical = canCaptureGlassBackdrop()
        val backdrop = if (useFullOptical) LocalContentBackdrop.current ?: LocalBgBackdrop.current else null
        val edge = DreamColors.glassBorder(night)
        val shadow = if (floating && LocalRenderPolicy.current.allowLargeShadow) {
            Modifier.exteriorDropShadow(
                shape = shape,
                blurDp = if (night) 14.dp else 11.dp,
                offsetYDp = 4.dp,
                color = if (night) Color.Black.copy(alpha = 0.42f) else Color(0xFF0A244D).copy(alpha = 0.14f),
            )
        } else {
            Modifier
        }
        if (!useFullOptical || backdrop == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            return shadow.clip(shape).background(style.surface.copy(alpha = .97f)).border(.5.dp, edge, shape)
        }
        return shadow.drawBackdrop(
            backdrop = backdrop,
            shape = { shape },
            effects = { blur(SidebarBackdropBlur.toPx()) },
            highlight = { Highlight(width = .75.dp, alpha = if (night) .42f else .62f) },
            onDrawSurface = {
                drawRect(style.surface)
                drawRect(Brush.verticalGradient(
                    listOf(Color.White.copy(alpha = if (night) .045f else .12f), Color.Transparent),
                    endY = size.height * .5f
                ))
            }
        ).clip(shape).border(.5.dp, edge, shape)
    }

    fun tabSurface(left: Boolean = false, active: Boolean = false): Modifier {
        val spec = resolveEdgeHandleVisualSpec(night = night, palette = palette, paper = paper, active = active)
        val shape = edgeHandleEarShape(left = left, cornerRadius = spec.cornerRadiusDp.dp)
        return Modifier.clip(shape).background(spec.surfaceCore, shape).border(0.85.dp, spec.borderColor, shape)
    }
}

internal val SidebarBackdropBlur = 32.dp

internal fun sidebarContrastSurface(surface: Color, night: Boolean): Color =
    surface.compositeOver(if (night) Color.White else Color.Black)

internal fun sidebarReadableColor(preferred: Color, surface: Color, minRatio: Double = 4.5): Color {
    val base = preferred.compositeOver(surface)
    val background = surface.toArgb()
    val readable = Color(ContrastGuard.ensureReadableInk(
        base.toArgb(), background, minRatio,
        fallbackLightArgb = Color.White.toArgb(), fallbackDarkArgb = Color.Black.toArgb()
    ))
    if (readable == base) return base
    val targetRatio = minOf(minRatio, ContrastGuard.contrastRatio(readable.toArgb(), background))
    // Keep the palette hue by mixing in only enough light or dark ink to meet the target.
    var low = 0f
    var high = 1f
    repeat(8) {
        val mix = (low + high) / 2f
        val ink = readable.copy(alpha = mix).compositeOver(base)
        if (ContrastGuard.contrastRatio(ink.toArgb(), background) >= targetRatio) high = mix else low = mix
    }
    return readable.copy(alpha = high).compositeOver(base)
}

internal fun resolveSidebarSurface(night: Boolean, palette: String, skin: AdaptiveSheetTokens, tokens: ThemeTokens?): B0Surface {
    val base = if (skin.paper) skin.cardBg else DreamColors.frostedSheetTop(night, palette)
    val colors = if (night) tokens?.dark else tokens?.light
    val surface = (colors?.surface?.let(::Color) ?: base).copy(alpha = if (skin.paper) 1f else .82f)
    val contrastSurface = sidebarContrastSurface(surface, night)
    val ink = sidebarReadableColor(colors?.ink?.let(::Color) ?: skin.inkMain, contrastSurface, minRatio = 7.0)
    val muted = sidebarReadableColor(colors?.muted?.let(::Color) ?: skin.inkSub, contrastSurface, minRatio = 4.8)
    val accent = sidebarReadableColor(colors?.accent?.let(::Color) ?: skin.accent, contrastSurface, minRatio = 4.8)
    return B0Surface(surface.toArgb(), ink.toArgb(), muted.toArgb(), accent.toArgb(),
        colors?.divider ?: skin.edge.toArgb(), if (skin.paper) "paper" else "glass")
}

@Composable
internal fun sidebarMaterial(night: Boolean, palette: String): SidebarMaterial {
    val skin = rememberAdaptiveSheetTokens(night, palette)
    val tokens = LocalThemeDocument.current?.tokens
    val type = MaterialTheme.typography
    val resolved = remember(night, palette, skin, tokens) { resolveSidebarSurface(night, palette, skin, tokens) }
    val resolvedSurface = Color(resolved.backgroundArgb)
    val resolvedInk = Color(resolved.inkArgb)
    val resolvedMuted = Color(resolved.mutedInkArgb)
    val resolvedAccent = Color(resolved.accentArgb)
    val resolvedDivider = Color(resolved.borderArgb)

    val titleSize = tokens?.titleSp?.sp ?: type.titleMedium.fontSize
    val bodySize = tokens?.bodySp?.sp ?: type.bodyMedium.fontSize
    val inset = tokens?.insetDp?.dp ?: 12.dp
    val gap = tokens?.gapDp?.dp ?: 8.dp
    val radius = tokens?.radiusDp?.dp ?: if (skin.paper) 8.dp else 22.dp
    val layered = tokens?.treatment != ThemeTreatment.Plain

    val style = PanelStyle(
        surface = resolvedSurface,
        ink = resolvedInk,
        muted = resolvedMuted,
        accent = resolvedAccent,
        divider = resolvedDivider,
        titleSize = titleSize,
        bodySize = bodySize,
        inset = inset,
        gap = gap,
        radius = radius,
        layered = layered
    )
    val onAccent = sidebarReadableColor(if (skin.paper) JournalPaper.onSeal(night) else Color.White, resolvedAccent)
    return SidebarMaterial(
        night, palette, skin.paper, style,
        type.titleMedium.copy(fontSize = titleSize),
        type.bodyMedium.copy(fontSize = bodySize),
        type.labelMedium, type.labelLarge, onAccent
    )
}
