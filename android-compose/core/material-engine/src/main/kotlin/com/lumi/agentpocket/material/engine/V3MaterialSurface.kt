package com.lumi.agentpocket.material.engine

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp

public val LocalMaterialThemeV3: ProvidableCompositionLocal<V3MaterialTheme> =
    compositionLocalOf { V3MaterialTheme.BUILTIN_DEFAULT }

/**
 * Full-screen cross-version (Android 12 API 31+ AND Android 13+) GPU shader backdrop.
 * Renders [V3MaterialTheme.backdropFrag] on GPU via [Gles3HardwareBufferRenderer] into a
 * zero-copy `HardwareBuffer` `ImageBitmap` and falls back cleanly to `tokens.canvasBg`.
 */
@Composable
public fun V3MaterialBackdrop(
    night: Boolean,
    modifier: Modifier = Modifier,
    theme: V3MaterialTheme = LocalMaterialThemeV3.current,
    tiltX: Float = 0f,
    tiltY: Float = 0f,
    content: @Composable BoxScope.() -> Unit = {},
) {
    val tokens = theme.tokensFor(night)
    val density = LocalDensity.current.density
    var sizePx by remember { mutableStateOf(IntSize.Zero) }
    var bakedBitmap by remember { mutableStateOf<ImageBitmap?>(null) }

    val frag = theme.backdropFrag
    LaunchedEffect(frag, theme.sourceSha256, night, sizePx, tiltX, tiltY) {
        if (frag.isNullOrBlank() || sizePx.width <= 0 || sizePx.height <= 0 || !Gles3HardwareBufferRenderer.isSupported()) {
            bakedBitmap = null
            return@LaunchedEffect
        }
        // Downsample full-screen backdrop to max 720px long edge for crisp, <0.4ms GPU bake
        val scale = minOf(1f, 720f / maxOf(sizePx.width, sizePx.height).toFloat())
        val req = Gles3ShaderRenderRequest(
            fragSource = frag,
            widthPx = (sizePx.width * scale).toInt().coerceAtLeast(32),
            heightPx = (sizePx.height * scale).toInt().coerceAtLeast(32),
            viewportWidthPx = sizePx.width.toFloat(),
            viewportHeightPx = sizePx.height.toFloat(),
            tiltX = tiltX,
            tiltY = tiltY,
            baseColor = tokens.canvasBg,
            accentColor = tokens.accent,
            isNight = night,
            params = tokens.material,
            density = density,
        )
        Gles3HardwareBufferRenderer.renderAsync(req) { bmp ->
            bakedBitmap = bmp
        }
    }

    Box(
        modifier = modifier
            .background(tokens.canvasBg)
            .onSizeChanged { sizePx = it }
            .drawBehind {
                val bmp = bakedBitmap ?: return@drawBehind
                drawImage(
                    image = bmp,
                    dstOffset = IntOffset.Zero,
                    dstSize = IntSize(size.width.toInt().coerceAtLeast(1), size.height.toInt().coerceAtLeast(1)),
                )
            },
        content = content,
    )
}

/**
 * Cross-version GPU shader surface modifier for cards, pills, and recessed wells.
 * Works identically on Android 12 (API 31 MatePad 11) and Android 13+ phones via GLES 3.0 `.frag`.
 */
public fun Modifier.v3MaterialSurface(
    night: Boolean,
    recessed: Boolean = false,
    accentEdge: Color? = null,
    shape: Shape? = null,
    tiltX: Float = 0f,
    tiltY: Float = 0f,
): Modifier = composed {
    val theme = LocalMaterialThemeV3.current
    val tokens = theme.tokensFor(night)
    val density = LocalDensity.current.density
    val effectiveShape = shape ?: RoundedCornerShape(tokens.cornerRadiusDp.dp)
    val baseFill = if (recessed) tokens.insetBg else tokens.surfaceBg
    var sizePx by remember { mutableStateOf(IntSize.Zero) }
    var bakedBitmap by remember { mutableStateOf<ImageBitmap?>(null) }

    val frag = theme.surfaceFrag
    LaunchedEffect(frag, theme.sourceSha256, night, recessed, accentEdge, sizePx, tiltX, tiltY) {
        if (frag.isNullOrBlank() || sizePx.width <= 0 || sizePx.height <= 0 || !Gles3HardwareBufferRenderer.isSupported()) {
            bakedBitmap = null
            return@LaunchedEffect
        }
        val radiusPx = tokens.cornerRadiusDp * density
        val req = Gles3ShaderRenderRequest(
            fragSource = frag,
            widthPx = sizePx.width.coerceAtMost(960),
            heightPx = sizePx.height.coerceAtMost(960),
            viewportWidthPx = sizePx.width.toFloat(),
            viewportHeightPx = sizePx.height.toFloat(),
            tiltX = tiltX,
            tiltY = tiltY,
            radiiPx = floatArrayOf(radiusPx, radiusPx, radiusPx, radiusPx),
            baseColor = baseFill,
            accentColor = accentEdge ?: tokens.accent,
            isNight = night,
            isRecessed = recessed,
            hasAccentEdge = accentEdge != null,
            params = tokens.material,
            density = density,
        )
        Gles3HardwareBufferRenderer.renderAsync(req) { bmp ->
            bakedBitmap = bmp
        }
    }

    this
        .clip(effectiveShape)
        .background(baseFill, effectiveShape)
        .onSizeChanged { sizePx = it }
        .drawBehind {
            val bmp = bakedBitmap ?: return@drawBehind
            drawImage(
                image = bmp,
                dstOffset = IntOffset.Zero,
                dstSize = IntSize(size.width.toInt().coerceAtLeast(1), size.height.toInt().coerceAtLeast(1)),
            )
        }
        .border(0.75.dp, accentEdge ?: tokens.divider, effectiveShape)
}
