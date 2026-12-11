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
import com.lumi.agentpocket.skin.glass.GlassMaterialSource
import com.lumi.agentpocket.skin.glass.surface.LocalPocketHazeState
import com.lumi.agentpocket.skin.glass.surface.PocketHazeDefaults
import com.lumi.agentpocket.skin.glass.surface.PocketHazeDefaults.pocketHazeEffect
import com.lumi.agentpocket.skin.glass.surface.exteriorDropShadow
import com.lumi.agentpocket.skin.paper.PaperMaterialSource
import com.lumi.agentpocket.skin.paper.PaperSkinManifest
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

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
        val hazeState = LocalPocketHazeState.current
        val edge = GlassMaterialSource.resolve(night = night).borderColor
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
        if (hazeState == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            return shadow.clip(shape).background(style.surface.copy(alpha = .97f)).border(.5.dp, edge, shape)
        }
        val hazeStyle = remember(night, style.surface) {
            PocketHazeDefaults.resolveStyle(
                night = night,
                backgroundColor = Color.Transparent,
                tintColor = style.surface.copy(alpha = if (night) 0.52f else 0.36f),
                blurRadiusDp = 24.dp,
            )
        }
        return shadow
            .clip(shape)
            .pocketHazeEffect(state = hazeState, style = hazeStyle)
            .background(
                Brush.verticalGradient(
                    listOf(Color.White.copy(alpha = if (night) .045f else .14f), Color.Transparent),
                )
            )
            .border(.5.dp, edge, shape)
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

internal fun resolveSidebarSurface(night: Boolean, palette: String, skin: UiSkinTokens): B0Surface {
    val paper = skin.skinId == PaperSkinManifest.SKIN_ID || !skin.capabilities.floatingChrome
    val base = if (paper) skin.colors.cardBg else GlassMaterialSource.resolve(night = night, palette = palette).sheetTop
    val surface = base.copy(alpha = if (paper) 1f else .82f)
    val contrastSurface = sidebarContrastSurface(surface, night)
    val ink = sidebarReadableColor(skin.colors.inkPrimary, contrastSurface, minRatio = 7.0)
    val muted = sidebarReadableColor(skin.colors.inkSecondary, contrastSurface, minRatio = 4.8)
    val accent = sidebarReadableColor(skin.colors.accent, contrastSurface, minRatio = 4.8)
    return B0Surface(surface.toArgb(), ink.toArgb(), muted.toArgb(), accent.toArgb(),
        skin.colors.divider.toArgb(), if (paper) "paper" else "glass")
}

@Composable
internal fun sidebarMaterial(night: Boolean, palette: String): SidebarMaterial {
    val skin = rememberUiSkinTokens(night, palette)
    val paper = skin.skinId == PaperSkinManifest.SKIN_ID || !skin.capabilities.floatingChrome
    val type = MaterialTheme.typography
    val resolved = remember(night, palette, skin) { resolveSidebarSurface(night, palette, skin) }
    val resolvedSurface = Color(resolved.backgroundArgb)
    val resolvedInk = Color(resolved.inkArgb)
    val resolvedMuted = Color(resolved.mutedInkArgb)
    val resolvedAccent = Color(resolved.accentArgb)
    val resolvedDivider = Color(resolved.borderArgb)

    val titleSize = type.titleMedium.fontSize
    val bodySize = type.bodyMedium.fontSize
    val inset = 12.dp
    val gap = 8.dp
    val radius = if (paper) 8.dp else 22.dp
    val layered = true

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
    val onAccent = sidebarReadableColor(if (paper) PaperMaterialSource.resolve(night).onSeal else Color.White, resolvedAccent)
    return SidebarMaterial(
        night, palette, paper, style,
        type.titleMedium.copy(fontSize = titleSize),
        type.bodyMedium.copy(fontSize = bodySize),
        type.labelMedium, type.labelLarge, onAccent
    )
}
