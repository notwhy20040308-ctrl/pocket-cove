package com.lumi.agentpocket.core.designsystem.glass.v2

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import com.lumi.agentpocket.DreamColors
import com.lumi.agentpocket.UnifiedGlassLevel
import com.lumi.agentpocket.ViewportContentKind
import com.lumi.agentpocket.ViewportContentRegion
import kotlin.math.max
import kotlin.math.min

@Immutable
internal data class GlassIslandStyleSpec(
    val bodyTopArgb: Int,
    val bodyBottomArgb: Int,
    val rimTopArgb: Int,
    val rimBottomArgb: Int,
    val shadowArgb: Int,
    val shadowAlpha: Float,
    val refractionStrength: Float,
    val vibrancy: Float,
    val highlightKnee: Float,
    val meniscusBoost: Float,
    val chromaticDispersion: Float,
)

@Immutable
internal data class GlassRegisteredIsland(
    val id: String,
    val level: UnifiedGlassLevel,
    val rootLeftPx: Float,
    val rootTopPx: Float,
    val rootWidthPx: Float,
    val rootHeightPx: Float,
    val cornerRadiusPx: Float,
    val cornerExponent: Float,
    val style: GlassIslandStyleSpec,
    val night: Boolean,
)

internal data class GlassProxyPaletteColors(
    val userBubbleArgb: Int,
    val proseBandArgb: Int,
    val codeCardArgb: Int,
    val toolCardArgb: Int,
    val mediaCardArgb: Int,
    val surfaceCardArgb: Int,
)

@Immutable
internal data class PaneViewportRegions(
    val viewportLeftPx: Float,
    val viewportWidthPx: Float,
    val regions: List<ViewportContentRegion>,
)

internal data class ProxyDrawRect(
    val leftPx: Float,
    val topPx: Float,
    val rightPx: Float,
    val bottomPx: Float,
    val cornerRadiusPx: Float,
    val colorArgb: Int,
    val edgeSoftnessPx: Float,
)

internal data class CaptureClipBand(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
)

/**
 * Resolves palette colors and converts scrolled viewport content regions into low-frequency
 * rounded color blocks culled strictly to active CHROME overlap bands + blur kernel margin.
 */
internal object GlassSceneProxyMath {
    const val MAX_PROXY_RECTS = 48
    const val BASE_LONG_SIDE = 384
    const val BASE_SHORT_SIDE = 240
    const val LIVE_CAPTURE_LONG_SIDE = 512
    const val LIVE_CAPTURE_SHORT_SIDE = 320
    const val BLUR_MARGIN_DP = 44f

    fun proxyResolution(viewportWidthPx: Float, viewportHeightPx: Float): Pair<Int, Int> {
        return if (viewportWidthPx >= viewportHeightPx) {
            BASE_LONG_SIDE to BASE_SHORT_SIDE
        } else {
            BASE_SHORT_SIDE to BASE_LONG_SIDE
        }
    }

    fun liveCaptureResolution(viewportWidthPx: Float, viewportHeightPx: Float): Pair<Int, Int> {
        if (viewportWidthPx <= 1f || viewportHeightPx <= 1f) {
            return LIVE_CAPTURE_LONG_SIDE to LIVE_CAPTURE_SHORT_SIDE
        }
        val aspect = viewportWidthPx / viewportHeightPx
        return if (aspect >= 1f) {
            val w = LIVE_CAPTURE_LONG_SIDE
            val h = (w / aspect).toInt().coerceIn(200, LIVE_CAPTURE_LONG_SIDE)
            w to h
        } else {
            val h = LIVE_CAPTURE_LONG_SIDE
            val w = (h * aspect).toInt().coerceIn(200, LIVE_CAPTURE_LONG_SIDE)
            w to h
        }
    }

    fun resolveBlurMarginPx(density: Float, level: UnifiedGlassLevel): Float {
        val clamped = density.coerceIn(0.75f, 5.0f)
        return when (level) {
            UnifiedGlassLevel.MODAL -> BLUR_MARGIN_DP * 1.4f * clamped
            else -> BLUR_MARGIN_DP * clamped
        }
    }

    /**
     * Computes merged vertical clip bands in capture buffer coordinates covering ONLY active CHROME
     * islands plus Dual-Kawase blur margin (`52dp`). Returns an empty list when bands cover > 72%
     * of the capture height (or when no CHROME islands exist) so callers fall back to a single
     * unclipped pass; otherwise Skia/HWUI `quickReject` skips ~70% of mid-screen chat content.
     */
    fun computeLiveCaptureClipBands(
        islands: Collection<GlassRegisteredIsland>,
        captureLeftPx: Float,
        captureTopPx: Float,
        captureWidthPx: Float,
        captureHeightPx: Float,
        bufWidth: Int,
        bufHeight: Int,
        density: Float,
    ): List<CaptureClipBand> {
        if (captureWidthPx <= 1f || captureHeightPx <= 1f || bufWidth <= 4 || bufHeight <= 4) {
            return emptyList()
        }
        val marginPx = 52f * density.coerceIn(0.75f, 5.0f)
        val sy = bufHeight.toFloat() / captureHeightPx
        val rawBands = ArrayList<Pair<Int, Int>>(4)
        for (isl in islands) {
            if (isl.level == UnifiedGlassLevel.MODAL) continue
            if (isl.rootWidthPx < 2f || isl.rootHeightPx < 2f) continue
            val relTop = (isl.rootTopPx - marginPx - captureTopPx).coerceIn(0f, captureHeightPx)
            val relBot = (isl.rootTopPx + isl.rootHeightPx + marginPx - captureTopPx).coerceIn(0f, captureHeightPx)
            if (relBot <= relTop + 1f) continue
            val topBuf = kotlin.math.floor(relTop * sy).toInt().coerceIn(0, bufHeight)
            val botBuf = kotlin.math.ceil(relBot * sy).toInt().coerceIn(topBuf, bufHeight)
            if (botBuf > topBuf) {
                rawBands.add(topBuf to botBuf)
            }
        }
        if (rawBands.isEmpty()) return emptyList()
        rawBands.sortBy { it.first }
        val merged = ArrayList<CaptureClipBand>(rawBands.size)
        var curTop = rawBands[0].first
        var curBot = rawBands[0].second
        for (i in 1 until rawBands.size) {
            val (t, b) = rawBands[i]
            if (t <= curBot + 4) {
                if (b > curBot) curBot = b
            } else {
                merged.add(CaptureClipBand(0, curTop, bufWidth, curBot))
                curTop = t
                curBot = b
            }
        }
        merged.add(CaptureClipBand(0, curTop, bufWidth, curBot))
        var coveredHeight = 0
        for (band in merged) {
            coveredHeight += (band.bottom - band.top)
        }
        if (coveredHeight >= (bufHeight * 0.72f).toInt()) {
            return emptyList()
        }
        return merged
    }

    /**
     * Returns true when at least one [ViewportContentRegion] intersects the blur halo of any
     * registered CHROME island, avoiding wasted idle captures for mid-screen streaming updates.
     */
    fun anyRegionIntersectsChromeIslands(
        islands: Collection<GlassRegisteredIsland>,
        paneLeftPx: Float,
        paneWidthPx: Float,
        regions: List<ViewportContentRegion>,
        density: Float,
    ): Boolean {
        if (islands.isEmpty() || regions.isEmpty() || paneWidthPx <= 1f) return false
        val marginPx = resolveBlurMarginPx(density, UnifiedGlassLevel.CHROME)
        for (isl in islands) {
            if (isl.level == UnifiedGlassLevel.MODAL) continue
            if (isl.rootWidthPx < 2f || isl.rootHeightPx < 2f) continue
            val cLeft = isl.rootLeftPx - marginPx
            val cTop = isl.rootTopPx - marginPx
            val cRight = isl.rootLeftPx + isl.rootWidthPx + marginPx
            val cBottom = isl.rootTopPx + isl.rootHeightPx + marginPx
            for (r in regions) {
                if (r.bottomInRootPx <= r.topInRootPx) continue
                val rLeft = paneLeftPx + paneWidthPx * r.leftFraction.coerceIn(0f, 1f)
                val rRight = paneLeftPx + paneWidthPx * r.rightFraction.coerceIn(0f, 1f)
                if (r.bottomInRootPx >= cTop && r.topInRootPx <= cBottom && rRight >= cLeft && rLeft <= cRight) {
                    return true
                }
            }
        }
        return false
    }

    fun buildCulledProxyRects(
        islands: List<GlassRegisteredIsland>,
        panesRegions: List<PaneViewportRegions>,
        density: Float,
        paletteColors: GlassProxyPaletteColors,
    ): List<ProxyDrawRect> {
        if (islands.isEmpty() || panesRegions.isEmpty()) {
            return emptyList()
        }
        val blurMargin = resolveBlurMarginPx(density, UnifiedGlassLevel.CHROME)
        val clampedDensity = density.coerceIn(0.75f, 5.0f)

        val cullTop = FloatArray(islands.size)
        val cullBottom = FloatArray(islands.size)
        val cullLeft = FloatArray(islands.size)
        val cullRight = FloatArray(islands.size)
        for (i in islands.indices) {
            val isl = islands[i]
            cullLeft[i] = isl.rootLeftPx - blurMargin
            cullTop[i] = isl.rootTopPx - blurMargin
            cullRight[i] = isl.rootLeftPx + isl.rootWidthPx + blurMargin
            cullBottom[i] = isl.rootTopPx + isl.rootHeightPx + blurMargin
        }

        val out = ArrayList<ProxyDrawRect>(min(MAX_PROXY_RECTS, 24))
        for (pane in panesRegions) {
            val paneLeft = pane.viewportLeftPx
            val paneWidth = pane.viewportWidthPx
            if (paneWidth <= 1f) continue
            for (region in pane.regions) {
                if (out.size >= MAX_PROXY_RECTS) break
                if (region.bottomInRootPx <= region.topInRootPx) continue

                val regionLeft = paneLeft + paneWidth * region.leftFraction.coerceIn(0f, 1f)
                val regionRight = paneLeft + paneWidth * region.rightFraction.coerceIn(0f, 1f)
                if (regionRight <= regionLeft + 2f) continue

                var intersectsAnyChrome = false
                for (i in islands.indices) {
                    if (
                        region.bottomInRootPx >= cullTop[i] &&
                        region.topInRootPx <= cullBottom[i] &&
                        regionRight >= cullLeft[i] &&
                        regionLeft <= cullRight[i]
                    ) {
                        intersectsAnyChrome = true
                        break
                    }
                }
                if (!intersectsAnyChrome) continue

                when (region.kind) {
                    ViewportContentKind.USER_BUBBLE -> {
                        val color = blendColor(
                            base = paletteColors.userBubbleArgb,
                            alphaMultiplier = (0.78f + region.accentMix * 0.16f).coerceIn(0.55f, 0.94f),
                        )
                        out.add(
                            ProxyDrawRect(
                                leftPx = regionLeft,
                                topPx = region.topInRootPx,
                                rightPx = regionRight,
                                bottomPx = region.bottomInRootPx,
                                cornerRadiusPx = 18f * clampedDensity,
                                colorArgb = color,
                                edgeSoftnessPx = 8f * clampedDensity,
                            ),
                        )
                    }

                    ViewportContentKind.ASSISTANT_PROSE -> {
                        // Decompose tall prose items into soft, feathered horizontal clouds so white
                        // text dissolves into creamy light fields instead of crisp ghost strokes.
                        val bandCount = region.lineCountHint.coerceIn(1, 3)
                        val totalH = region.bottomInRootPx - region.topInRootPx
                        val bandH = max(14f * clampedDensity, totalH / bandCount)
                        val widthSpan = regionRight - regionLeft
                        for (b in 0 until bandCount) {
                            if (out.size >= MAX_PROXY_RECTS) break
                            val top = region.topInRootPx + b * (totalH / bandCount)
                            val bottom = min(region.bottomInRootPx, top + bandH * 0.84f)
                            if (bottom <= top + 2f) continue
                            val rightShrink = if (b == bandCount - 1) 0.72f else (0.94f - b * 0.06f)
                            val bandAlpha = (0.24f + region.densityHint * 0.14f).coerceIn(0.18f, 0.40f)
                            out.add(
                                ProxyDrawRect(
                                    leftPx = regionLeft,
                                    topPx = top,
                                    rightPx = regionLeft + widthSpan * rightShrink,
                                    bottomPx = bottom,
                                    cornerRadiusPx = 10f * clampedDensity,
                                    colorArgb = blendColor(paletteColors.proseBandArgb, bandAlpha),
                                    edgeSoftnessPx = 14f * clampedDensity,
                                ),
                            )
                        }
                    }

                    ViewportContentKind.CODE_BLOCK -> out.add(
                        ProxyDrawRect(
                            leftPx = regionLeft,
                            topPx = region.topInRootPx,
                            rightPx = regionRight,
                            bottomPx = region.bottomInRootPx,
                            cornerRadiusPx = 14f * clampedDensity,
                            colorArgb = blendColor(paletteColors.codeCardArgb, 0.68f),
                            edgeSoftnessPx = 10f * clampedDensity,
                        ),
                    )

                    ViewportContentKind.TOOL_CARD -> out.add(
                        ProxyDrawRect(
                            leftPx = regionLeft,
                            topPx = region.topInRootPx,
                            rightPx = regionRight,
                            bottomPx = region.bottomInRootPx,
                            cornerRadiusPx = 14f * clampedDensity,
                            colorArgb = blendColor(paletteColors.toolCardArgb, 0.62f),
                            edgeSoftnessPx = 10f * clampedDensity,
                        ),
                    )

                    ViewportContentKind.MEDIA_CARD -> out.add(
                        ProxyDrawRect(
                            leftPx = regionLeft,
                            topPx = region.topInRootPx,
                            rightPx = regionRight,
                            bottomPx = region.bottomInRootPx,
                            cornerRadiusPx = 16f * clampedDensity,
                            colorArgb = blendColor(paletteColors.mediaCardArgb, 0.74f),
                            edgeSoftnessPx = 10f * clampedDensity,
                        ),
                    )

                    ViewportContentKind.SURFACE_CARD -> out.add(
                        ProxyDrawRect(
                            leftPx = regionLeft,
                            topPx = region.topInRootPx,
                            rightPx = regionRight,
                            bottomPx = region.bottomInRootPx,
                            cornerRadiusPx = 16f * clampedDensity,
                            colorArgb = blendColor(paletteColors.surfaceCardArgb, 0.56f),
                            edgeSoftnessPx = 11f * clampedDensity,
                        ),
                    )
                }
            }
            if (out.size >= MAX_PROXY_RECTS) break
        }
        return out
    }

    internal fun blendColor(base: Int, alphaMultiplier: Float): Int {
        val baseA = (base ushr 24) and 0xFF
        val outA = (baseA * alphaMultiplier.coerceIn(0f, 1f)).toInt().coerceIn(0, 255)
        return (outA shl 24) or (base and 0x00FFFFFF)
    }
}

internal object GlassProxyPaletteResolver {
    fun resolveProxyPalette(
        night: Boolean,
        palette: String,
        accent: Color,
    ): GlassProxyPaletteColors {
        val agslSpec = DreamColors.agslSpec(palette = palette, nightMode = night)
        val primary = agslSpec.anchorPrimary
        val bloom = agslSpec.anchorWarmAccent
        val userBubble = if (night) {
            lerp(accent, primary, 0.35f).copy(alpha = 0.88f)
        } else {
            lerp(accent, bloom, 0.25f).copy(alpha = 0.84f)
        }
        val proseBand = if (night) {
            lerp(DreamColors.inkPrimary(true, palette), primary, 0.18f).copy(alpha = 0.85f)
        } else {
            lerp(DreamColors.inkPrimary(false, palette), primary, 0.14f).copy(alpha = 0.78f)
        }
        val codeCard = if (night) {
            Color(0xFF1A2232)
        } else {
            lerp(Color(0xFFE5EAF3), primary, 0.12f)
        }
        val toolCard = if (night) {
            lerp(Color(0xFF1F2A3E), accent, 0.24f)
        } else {
            lerp(Color(0xFFEEF3FB), accent, 0.16f)
        }
        val mediaCard = lerp(primary, bloom, 0.5f)
        val surfaceCard = DreamColors.glassCard(night)
        return GlassProxyPaletteColors(
            userBubbleArgb = userBubble.toArgb(),
            proseBandArgb = proseBand.toArgb(),
            codeCardArgb = codeCard.toArgb(),
            toolCardArgb = toolCard.toArgb(),
            mediaCardArgb = mediaCard.toArgb(),
            surfaceCardArgb = surfaceCard.toArgb(),
        )
    }

    fun resolveIslandStyle(
        level: UnifiedGlassLevel,
        night: Boolean,
        palette: String,
        accent: Color,
    ): GlassIslandStyleSpec {
        val baseTop = DreamColors.frostedSheetTop(night, palette)
        val baseBot = DreamColors.frostedSheetBottom(night, palette)
        val rim = DreamColors.glassBorder(night)

        // With 48dp Dual-Kawase blur melting foreground white text cleanly into cream clouds,
        // dark/day veils can stay genuinely translucent (avoiding dark gray/opaque plastic!).
        val topAlpha: Float
        val botAlpha: Float
        val shadowAlpha: Float
        val refraction: Float
        val meniscus: Float
        val dispersion: Float
        when (level) {
            UnifiedGlassLevel.CHROME -> {
                topAlpha = if (night) 0.24f else 0.26f
                botAlpha = if (night) 0.16f else 0.18f
                shadowAlpha = if (night) 0.25f else 0.068f
                refraction = if (night) 0.052f else 0.046f
                meniscus = if (night) 0.55f else 0.85f
                dispersion = if (night) 0.14f else 0.12f
            }

            UnifiedGlassLevel.MODAL -> {
                topAlpha = if (night) 0.44f else 0.56f
                botAlpha = if (night) 0.34f else 0.48f
                shadowAlpha = if (night) 0.34f else 0.105f
                refraction = 0.030f
                meniscus = if (night) 0.50f else 0.85f
                dispersion = 0.07f
            }

            UnifiedGlassLevel.SURFACE -> {
                topAlpha = if (night) 0.26f else 0.36f
                botAlpha = if (night) 0.18f else 0.28f
                shadowAlpha = if (night) 0.18f else 0.052f
                refraction = 0.026f
                meniscus = if (night) 0.45f else 0.75f
                dispersion = 0.06f
            }
        }

        val topTint = lerp(baseTop, accent, if (night) 0.05f else 0.03f).copy(alpha = topAlpha)
        val botTint = lerp(baseBot, accent, if (night) 0.04f else 0.02f).copy(alpha = botAlpha)
        val rimTop = lerp(rim, Color.White, if (night) 0.38f else 0.52f).copy(
            alpha = if (night) 0.58f else 0.88f,
        )
        val rimBot = lerp(rim, accent, 0.22f).copy(
            alpha = if (night) 0.18f else 0.30f,
        )

        return GlassIslandStyleSpec(
            bodyTopArgb = topTint.toArgb(),
            bodyBottomArgb = botTint.toArgb(),
            rimTopArgb = rimTop.toArgb(),
            rimBottomArgb = rimBot.toArgb(),
            shadowArgb = (if (night) Color(0xFF04060C) else Color(0xFF2B466B)).toArgb(),
            shadowAlpha = shadowAlpha,
            refractionStrength = refraction,
            vibrancy = if (night) 1.34f else 1.24f,
            highlightKnee = if (night) 0.72f else 0.84f,
            meniscusBoost = meniscus,
            chromaticDispersion = dispersion,
        )
    }
}
