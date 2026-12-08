package com.lumi.agentpocket.material.engine

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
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
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

public val LocalMaterialThemeV3: ProvidableCompositionLocal<V3MaterialTheme> =
    compositionLocalOf { V3MaterialTheme.BUILTIN_DEFAULT }

internal fun extractShapeCornerRadiiPx(
    shape: Shape,
    widthPx: Float,
    heightPx: Float,
    layoutDirection: LayoutDirection,
    density: Density,
    fallbackRadiusPx: Float,
): FloatArray {
    if (widthPx <= 0f || heightPx <= 0f) {
        return floatArrayOf(fallbackRadiusPx, fallbackRadiusPx, fallbackRadiusPx, fallbackRadiusPx)
    }
    val maxR = minOf(widthPx, heightPx) * 0.5f
    return when (val outline = shape.createOutline(Size(widthPx, heightPx), layoutDirection, density)) {
        is Outline.Rounded -> {
            val rr = outline.roundRect
            floatArrayOf(
                maxOf(rr.topLeftCornerRadius.x, rr.topLeftCornerRadius.y).coerceIn(0f, maxR),
                maxOf(rr.topRightCornerRadius.x, rr.topRightCornerRadius.y).coerceIn(0f, maxR),
                maxOf(rr.bottomRightCornerRadius.x, rr.bottomRightCornerRadius.y).coerceIn(0f, maxR),
                maxOf(rr.bottomLeftCornerRadius.x, rr.bottomLeftCornerRadius.y).coerceIn(0f, maxR),
            )
        }
        is Outline.Rectangle -> floatArrayOf(0f, 0f, 0f, 0f)
        is Outline.Generic -> floatArrayOf(fallbackRadiusPx.coerceIn(0f, maxR), fallbackRadiusPx.coerceIn(0f, maxR), fallbackRadiusPx.coerceIn(0f, maxR), fallbackRadiusPx.coerceIn(0f, maxR))
    }
}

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
 * Cross-version GPU shader surface modifier for cards, floating bars, pills, and recessed wells.
 * Works identically on Android 12 (API 31 MatePad 11) and Android 13+ phones via GLES 3.0 `.frag`:
 * - Extracts true per-corner radii from [shape] so circular buttons, capsules, cards, and inputs align 1:1.
 * - Applies soft 3D floating elevation shadow when [shadowElevationDp] > 0 (and 0 for recessed wells).
 * - Animates focus rim smoothly over 220ms instead of drawing an opaque black wireframe border.
 */
public fun Modifier.v3MaterialSurface(
    night: Boolean,
    recessed: Boolean = false,
    accentEdge: Color? = null,
    shape: Shape? = null,
    tiltX: Float = 0f,
    tiltY: Float = 0f,
    baseColorOverride: Color? = null,
    shadowElevationDp: Float = if (recessed) 0f else (if (night) 5f else 2.5f),
    focused: Boolean = false,
): Modifier = composed {
    val theme = LocalMaterialThemeV3.current
    val tokens = theme.tokensFor(night)
    val densityObj = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val effectiveShape = shape ?: RoundedCornerShape(tokens.cornerRadiusDp.dp)
    val baseFill = baseColorOverride ?: if (recessed) tokens.insetBg else tokens.surfaceBg
    var sizePx by remember { mutableStateOf(IntSize.Zero) }
    var originBucket by remember { mutableStateOf(IntOffset.Zero) }
    var bakedBitmap by remember { mutableStateOf<ImageBitmap?>(null) }

    val focusProgress by animateFloatAsState(
        targetValue = if (focused) 1f else 0f,
        animationSpec = tween(durationMillis = 220),
        label = "v3_surface_focus_rim",
    )

    val frag = theme.surfaceFrag
    LaunchedEffect(frag, theme.sourceSha256, night, recessed, baseFill, accentEdge, sizePx, originBucket, tiltX, tiltY) {
        if (frag.isNullOrBlank() || sizePx.width <= 0 || sizePx.height <= 0 || !Gles3HardwareBufferRenderer.isSupported()) {
            bakedBitmap = null
            return@LaunchedEffect
        }
        val renderW = sizePx.width.coerceAtMost(960)
        val renderH = sizePx.height.coerceAtMost(960)
        val scaleX = renderW.toFloat() / sizePx.width.coerceAtLeast(1).toFloat()
        val scaleY = renderH.toFloat() / sizePx.height.coerceAtLeast(1).toFloat()
        val rawRadii = extractShapeCornerRadiiPx(
            shape = effectiveShape,
            widthPx = sizePx.width.toFloat(),
            heightPx = sizePx.height.toFloat(),
            layoutDirection = layoutDirection,
            density = densityObj,
            fallbackRadiusPx = tokens.cornerRadiusDp * densityObj.density,
        )
        val scaledRadii = floatArrayOf(
            rawRadii[0] * minOf(scaleX, scaleY),
            rawRadii[1] * minOf(scaleX, scaleY),
            rawRadii[2] * minOf(scaleX, scaleY),
            rawRadii[3] * minOf(scaleX, scaleY),
        )
        val req = Gles3ShaderRenderRequest(
            fragSource = frag,
            widthPx = renderW,
            heightPx = renderH,
            originXPx = originBucket.x.toFloat(),
            originYPx = originBucket.y.toFloat(),
            viewportWidthPx = maxOf(sizePx.width.toFloat(), 1080f),
            viewportHeightPx = maxOf(sizePx.height.toFloat(), 2400f),
            tiltX = tiltX,
            tiltY = tiltY,
            radiiPx = scaledRadii,
            baseColor = baseFill,
            accentColor = accentEdge ?: tokens.accent,
            isNight = night,
            isRecessed = recessed,
            hasAccentEdge = accentEdge != null,
            params = tokens.material,
            density = densityObj.density * minOf(scaleX, scaleY),
        )
        Gles3HardwareBufferRenderer.renderAsync(req) { bmp ->
            bakedBitmap = bmp
        }
    }

    val effectiveElevation = if (recessed) 0f else shadowElevationDp.coerceAtLeast(0f)
    val shadowTone = tokens.scrim.copy(alpha = if (night) 0.65f else 0.18f)
    val spotShadowTone = tokens.scrim.copy(alpha = if (night) 0.80f else 0.26f)
    val hasShader = !frag.isNullOrBlank() && Gles3HardwareBufferRenderer.isSupported()
    val focusRimColor = (accentEdge ?: tokens.accent).copy(
        alpha = focusProgress * if (night) 0.44f else 0.34f,
    )
    val staticBorderColor = when {
        focusProgress > 0.01f -> focusRimColor
        accentEdge != null && !hasShader -> accentEdge.copy(alpha = 0.42f)
        !hasShader -> tokens.divider
        else -> Color.Transparent
    }

    this
        .onGloballyPositioned { coords ->
            val pos = coords.positionInWindow()
            val bx = ((pos.x.toInt()) / 24) * 24
            val by = ((pos.y.toInt()) / 24) * 24
            if (originBucket.x != bx || originBucket.y != by) {
                originBucket = IntOffset(bx, by)
            }
        }
        .graphicsLayer {
            this.shadowElevation = effectiveElevation.dp.toPx()
            this.shape = effectiveShape
            this.clip = false
            this.ambientShadowColor = shadowTone
            this.spotShadowColor = spotShadowTone
        }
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
        .then(
            if (staticBorderColor != Color.Transparent) {
                Modifier.border(if (focusProgress > 0.01f) 0.9.dp else 0.65.dp, staticBorderColor, effectiveShape)
            } else {
                Modifier
            },
        )
}
