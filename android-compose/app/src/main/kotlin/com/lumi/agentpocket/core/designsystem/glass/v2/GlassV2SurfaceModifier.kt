package com.lumi.agentpocket.core.designsystem.glass.v2

import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.lumi.agentpocket.DreamColors
import com.lumi.agentpocket.LocalUiConfig
import com.lumi.agentpocket.UnifiedGlassLevel
import com.lumi.agentpocket.dayGlassSurface
import com.lumi.agentpocket.exteriorDropShadow
import com.lumi.agentpocket.nightCurvedGlassSurface
import com.lumi.agentpocket.resolveFastGlassShape
import com.lumi.agentpocket.resolveGlassChromeOpticalPreset
import com.lumi.agentpocket.skin.glass.GlassMaterialSource
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

private val nextIslandSeq = AtomicLong(0L)

private class V2IslandPlacementHolder {
    var rootLeftPx: Float = 0f
    var rootTopPx: Float = 0f
}

/**
 * Draws an optical glass surface from the GLES 3.0 HardwareBuffer Atlas (for CHROME) or one-shot
 * PixelCopy blurred backdrop (for MODAL), then applies the EXACT SAME surface optical finish as
 * Phone Path A (`dayGlassSurface` Beer-Lambert meniscus in Day, unified luminous crystal in Night)
 * so Phone and Pad read as one single glass material language.
 */
@Composable
internal fun Modifier.unifiedGlassSurfaceV2(
    state: GlassRendererV2State,
    level: UnifiedGlassLevel,
    shape: Shape,
    night: Boolean,
    palette: String,
    accent: Color,
    emphasized: Boolean = false,
    fallbackCornerDp: Dp,
    restingRootPositionOverride: (() -> Offset?)? = null,
    overTextOverlay: Boolean = false,
): Modifier {
    val islandId = remember { "isl-${nextIslandSeq.incrementAndGet()}" }
    val fastShape = remember(shape, fallbackCornerDp) { resolveFastGlassShape(shape, fallbackCornerDp) }
    val densityObj = LocalDensity.current
    val isTablet = LocalConfiguration.current.smallestScreenWidthDp >= 600
    val hostView = LocalView.current
    val placementHolder = remember { V2IslandPlacementHolder() }

    val recipe = remember(night, palette) {
        GlassMaterialSource.resolve(night = night, palette = palette)
    }
    val hasExplicitAccent = accent != Color.Unspecified && accent.alpha > 0.01f
    val effectiveAccent = remember(hasExplicitAccent, accent, night, palette) {
        if (hasExplicitAccent) accent else DreamColors.agslSpec(palette = palette, nightMode = night).anchorPrimary
    }
    val styleSpec = remember(level, night, palette, effectiveAccent) {
        GlassProxyPaletteResolver.resolveIslandStyle(
            level = level,
            night = night,
            palette = palette,
            accent = effectiveAccent,
        )
    }
    val atlasPaint = remember {
        Paint().apply {
            isAntiAlias = true
            filterQuality = FilterQuality.Low
        }
    }

    DisposableEffect(state, islandId, level) {
        onDispose {
            state.unregisterIsland(islandId)
            if (level == UnifiedGlassLevel.MODAL) {
                state.releaseModalBackdrop(islandId)
            }
        }
    }

    if (level == UnifiedGlassLevel.MODAL) {
        DisposableEffect(state, islandId, hostView, night, palette, effectiveAccent) {
            state.requestModalBackdrop(
                modalKey = islandId,
                hostView = hostView,
                night = night,
                palette = palette,
                accent = effectiveAccent,
            )
            onDispose {}
        }
    }

    val onPositioned: (LayoutCoordinates) -> Unit = { coords ->
        if (coords.isAttached) {
            val pos = coords.positionInRoot()
            placementHolder.rootLeftPx = pos.x
            placementHolder.rootTopPx = pos.y
            if (level != UnifiedGlassLevel.MODAL) {
                val w = coords.size.width.toFloat()
                val h = coords.size.height.toFloat()
                val cPx = if (fastShape is CornerBasedShape) {
                    fastShape.topStart.toPx(Size(w, h), densityObj)
                } else {
                    with(densityObj) { fallbackCornerDp.toPx() }
                }
                state.registerOrUpdateIsland(
                    GlassRegisteredIsland(
                        id = islandId,
                        level = level,
                        rootLeftPx = pos.x,
                        rootTopPx = pos.y,
                        rootWidthPx = w,
                        rootHeightPx = h,
                        cornerRadiusPx = cPx,
                        cornerExponent = 2.0f,
                        style = styleSpec,
                        night = night,
                    ),
                )
            }
        }
    }

    val trackMod = if (level == UnifiedGlassLevel.MODAL) {
        Modifier.onGloballyPositioned(onPositioned)
    } else {
        Modifier.onPlaced(onPositioned)
    }

    val fallbackTop = remember(styleSpec, level, night) {
        Color(styleSpec.bodyTopArgb).copy(
            alpha = when {
                level == UnifiedGlassLevel.MODAL -> 1.00f
                night -> 0.94f
                else -> 0.96f
            },
        )
    }
    val fallbackBot = remember(styleSpec, level, night) {
        Color(styleSpec.bodyBottomArgb).copy(
            alpha = when {
                level == UnifiedGlassLevel.MODAL -> 0.99f
                night -> 0.92f
                else -> 0.94f
            },
        )
    }
    val fallbackColors = remember(fallbackTop, fallbackBot) {
        listOf(fallbackTop, fallbackBot)
    }

    val baseWithBackdrop = this
        .then(trackMod)
        .then(
            if (level == UnifiedGlassLevel.MODAL) {
                Modifier.exteriorDropShadow(
                    shape = fastShape,
                    blurDp = if (night) 18.dp else 14.dp,
                    offsetYDp = 6.dp,
                    color = if (night) Color.Black.copy(alpha = 0.42f) else Color(0xFF0A244D).copy(alpha = 0.14f),
                )
            } else {
                Modifier
            },
        )
        .drawWithCache {
            // Cache Outline, modal clip Path, and fallback Brush per (size, shape, night, palette)
            // instead of allocating every draw frame.
            val outline = fastShape.createOutline(size, layoutDirection, this)
            val modalClipPath = if (level == UnifiedGlassLevel.MODAL) {
                Path().apply { addOutline(outline) }
            } else {
                null
            }
            val fallbackBrush = Brush.verticalGradient(
                colors = fallbackColors,
                startY = 0f,
                endY = size.height.coerceAtLeast(1f),
            )
            val dstW = size.width.roundToInt().coerceAtLeast(1)
            val dstH = size.height.roundToInt().coerceAtLeast(1)

            onDrawBehind {
                if (level != UnifiedGlassLevel.MODAL) {
                    val snap = state.atlasSnapshot
                    val slot = snap?.layout?.slotsById?.get(islandId)
                    if (slot != null) {
                        drawIntoCanvas { canvas ->
                            state.drawAtlasSlice(canvas, snap, slot, size.width, size.height, atlasPaint)
                        }
                        return@onDrawBehind
                    }
                    drawOutline(outline = outline, brush = fallbackBrush)
                    return@onDrawBehind
                }

                val mSnap = state.modalSnapshot
                val vw = state.viewportWidthPx
                val vh = state.viewportHeightPx
                if (mSnap != null && vw > 1f && vh > 1f && modalClipPath != null) {
                    val overridePos = restingRootPositionOverride?.invoke()
                    val relX = overridePos?.x ?: placementHolder.rootLeftPx
                    val relY = overridePos?.y ?: placementHolder.rootTopPx
                    val bw = mSnap.bitmap.width
                    val bh = mSnap.bitmap.height
                    val srcL = ((relX / vw) * bw).roundToInt().coerceIn(0, bw - 2)
                    val srcT = ((relY / vh) * bh).roundToInt().coerceIn(0, bh - 2)
                    val srcR = (((relX + size.width) / vw) * bw).roundToInt().coerceIn(srcL + 1, bw)
                    val srcB = (((relY + size.height) / vh) * bh).roundToInt().coerceIn(srcT + 1, bh)

                    drawIntoCanvas { canvas ->
                        canvas.save()
                        canvas.clipPath(modalClipPath)
                        canvas.drawImageRect(
                            image = mSnap.bitmap,
                            srcOffset = IntOffset(srcL, srcT),
                            srcSize = IntSize(srcR - srcL, srcB - srcT),
                            dstOffset = IntOffset.Zero,
                            dstSize = IntSize(dstW, dstH),
                            paint = atlasPaint,
                        )
                        canvas.restore()
                    }
                } else {
                    drawOutline(outline = outline, brush = fallbackBrush)
                }
            }
        }
        .clip(fastShape)

    // Unified Phone-identical optical surface finish (hot-reloaded live via LocalUiConfig):
    // - Day: exact same Beer-Lambert meniscus + sky-harmonized crystal veil + 45°/225° specular glint.
    // - Night: exact same deep smoked-sapphire vertical glaze + subtle top sheen + razor 45°/225° silver-ice rim.
    val uiConfig = LocalUiConfig.current
    val opticalPreset = remember(level, night, overTextOverlay, uiConfig) {
        resolveGlassChromeOpticalPreset(
            level = level,
            night = night,
            overTextOverlay = overTextOverlay,
            uiConfig = uiConfig,
        )
    }
    if (!night) {
        val meniscusTint = if (hasExplicitAccent) {
            accent
        } else if (isTablet) {
            Color.Unspecified
        } else {
            recipe.accent
        }
        val maxVeil = if (level == UnifiedGlassLevel.MODAL) 0.56f else opticalPreset.dayMaxVeilAlpha
        val bevelDp = when {
            isTablet && level == UnifiedGlassLevel.MODAL -> 5.4.dp
            isTablet -> 4.2.dp
            level == UnifiedGlassLevel.MODAL -> 4.6.dp
            else -> 4.0.dp
        }
        val liveSurfaceCore = when {
            level == UnifiedGlassLevel.MODAL -> lerp(Color.White, recipe.backdropBaseMid, opticalPreset.dayCoreBackdropMix).copy(alpha = 0.44f)
            else -> lerp(Color.White, recipe.backdropBaseMid, opticalPreset.dayCoreBackdropMix).copy(alpha = opticalPreset.dayCoreAlpha.coerceAtMost(maxVeil))
        }
        return baseWithBackdrop.dayGlassSurface(
            shape = fastShape,
            tint = meniscusTint,
            active = emphasized,
            surfaceCore = liveSurfaceCore,
            bevel = bevelDp,
            maxLiveVeilAlpha = maxVeil,
            reducedBevelBands = true,
            rimPeakAlpha = opticalPreset.rimPeakAlpha,
            sheenAlpha = opticalPreset.sheenAlpha,
        )
    }

    val (topA, midA, botA) = Triple(
        opticalPreset.nightTopAlpha,
        opticalPreset.nightMidAlpha,
        opticalPreset.nightBotAlpha,
    )
    val accentMix = if (hasExplicitAccent && emphasized) 0.14f else 0f
    val topBase = if (accentMix > 0f) lerp(recipe.bodyTop, accent, accentMix) else recipe.bodyTop
    val midBase = if (accentMix > 0f) lerp(recipe.bodyMid, accent, accentMix * 0.8f) else recipe.bodyMid
    val botBase = if (accentMix > 0f) lerp(recipe.bodyBottom, accent, accentMix) else recipe.bodyBottom
    val rimColor = if (hasExplicitAccent && emphasized) lerp(recipe.rimColor, accent, 0.30f) else recipe.rimColor
    val sheenAlpha = opticalPreset.sheenAlpha
    val rimPeakAlpha = if (uiConfig.rimPeakAlpha != null) {
        opticalPreset.rimPeakAlpha
    } else {
        (opticalPreset.rimPeakAlpha * 0.85f).coerceIn(0.32f, 0.62f)
    }
    val bevelDp = when {
        isTablet && level == UnifiedGlassLevel.MODAL -> 7.4.dp
        isTablet -> 5.8.dp
        level == UnifiedGlassLevel.MODAL -> 4.6.dp
        else -> 4.0.dp
    }

    return baseWithBackdrop.nightCurvedGlassSurface(
        shape = fastShape,
        topBase = topBase,
        midBase = midBase,
        botBase = botBase,
        topAlpha = topA,
        midAlpha = midA,
        botAlpha = botA,
        rimColor = rimColor,
        bevel = bevelDp,
        sheenAlpha = sheenAlpha,
        rimPeakAlpha = rimPeakAlpha,
        drawBody = true,
    )
}
