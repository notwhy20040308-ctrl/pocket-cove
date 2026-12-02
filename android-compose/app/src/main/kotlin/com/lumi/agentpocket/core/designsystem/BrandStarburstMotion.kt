package com.lumi.agentpocket

import android.provider.Settings
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.capsule.ContinuousRoundedRectangle
import kotlin.math.PI
import kotlin.math.sin

/**
 * Brand starburst motion & editorial state surface primitives (ISS-225):
 * - Reuses the global golden 42% four-pointed starburst Bézier geometry ([addSculptedStarburst]).
 * - Enforces the zero-scale-jitter iron law (`scale == 1f` for every star across every phase):
 *   vitality comes purely from a serene 120-degree luminance ripple across three staggered stars.
 * - Supports both Liquid Glass and Paper Journal via explicit `paper: Boolean` surface dispatch
 *   with zero implicit skin ambient reads and strictly 0 `GlassProbe` hits on Paper paths.
 * - Respects `reduceMotion` by disabling infinite transitions and falling back to poised static luminance.
 */
internal const val BRAND_STARBURST_PERIOD_MS = 2200
internal const val BRAND_STARBURST_PHASE_STEP_RADIANS = (2.0 * PI / 3.0).toFloat()

internal data class BrandStarburstNodePhase(
    val alpha: Float,
    val scale: Float = 1f
)

internal data class BrandStarburstPhaseState(
    val left: BrandStarburstNodePhase,
    val center: BrandStarburstNodePhase,
    val right: BrandStarburstNodePhase,
    val haloAlpha: Float,
    val animated: Boolean
)

internal data class BrandStarburstStarSpec(
    val cx: Float,
    val cy: Float,
    val rx: Float,
    val ry: Float
)

internal data class BrandStarburstClusterGeometry(
    val viewBoxWidth: Float,
    val viewBoxHeight: Float,
    val leftSatellite: BrandStarburstStarSpec,
    val centerPrimary: BrandStarburstStarSpec,
    val rightSatellite: BrandStarburstStarSpec
)

internal data class BrandStarburstSurfaceSpec(
    val paper: Boolean,
    val primaryStar: Color,
    val leftSatellite: Color,
    val rightSatellite: Color,
    val auraColor: Color,
    val badgeFill: Color,
    val badgeBorder: Color,
    val titleInk: Color,
    val subtitleInk: Color,
    val hairlineColor: Color
)

internal enum class HomeSessionsSurfacePhase {
    LOADING,
    EMPTY,
    CONTENT
}

internal fun resolveBrandStarburstClusterGeometry(): BrandStarburstClusterGeometry =
    BrandStarburstClusterGeometry(
        viewBoxWidth = 64f,
        viewBoxHeight = 38f,
        leftSatellite = BrandStarburstStarSpec(cx = 12.2f, cy = 12.6f, rx = 5.0f, ry = 5.0f),
        centerPrimary = BrandStarburstStarSpec(cx = 32.0f, cy = 19.4f, rx = 11.6f, ry = 11.6f),
        rightSatellite = BrandStarburstStarSpec(cx = 51.8f, cy = 24.4f, rx = 5.8f, ry = 5.8f)
    )

/**
 * Pure deterministic phase resolver for the three-star brand light-flow ripple.
 * Strict invariants:
 * - Every node's `scale` is ALWAYS `1f` (zero scale jitter).
 * - When `reduceMotion == false`, the three stars carry a smooth 120-degree phase-shifted
 *   sinusoidal luminance wave (`left`, `center`, `right`).
 * - When `reduceMotion == true`, returns a steady, poised static luminance hierarchy regardless of `phaseRadians`.
 */
internal fun resolveBrandStarburstPhase(
    phaseRadians: Float,
    reduceMotion: Boolean
): BrandStarburstPhaseState {
    if (reduceMotion) {
        return BrandStarburstPhaseState(
            left = BrandStarburstNodePhase(alpha = 0.54f, scale = 1f),
            center = BrandStarburstNodePhase(alpha = 0.94f, scale = 1f),
            right = BrandStarburstNodePhase(alpha = 0.54f, scale = 1f),
            haloAlpha = 0.22f,
            animated = false
        )
    }
    val step = 2.0 * PI / 3.0
    val theta = phaseRadians.toDouble()
    val wLeft = (0.5 + 0.5 * sin(theta)).toFloat()
    val wCenter = (0.5 + 0.5 * sin(theta - step)).toFloat()
    val wRight = (0.5 + 0.5 * sin(theta - 2.0 * step)).toFloat()
    return BrandStarburstPhaseState(
        left = BrandStarburstNodePhase(alpha = 0.34f + 0.56f * wLeft, scale = 1f),
        center = BrandStarburstNodePhase(alpha = 0.48f + 0.52f * wCenter, scale = 1f),
        right = BrandStarburstNodePhase(alpha = 0.34f + 0.56f * wRight, scale = 1f),
        haloAlpha = 0.14f + 0.14f * wCenter,
        animated = true
    )
}

internal fun resolveHomeSessionsSurfacePhase(
    sessionCount: Int,
    loading: Boolean
): HomeSessionsSurfacePhase = when {
    sessionCount > 0 -> HomeSessionsSurfacePhase.CONTENT
    loading -> HomeSessionsSurfacePhase.LOADING
    else -> HomeSessionsSurfacePhase.EMPTY
}

internal fun resolveBrandStarburstTransitionMillis(
    paper: Boolean,
    reduceMotion: Boolean
): Pair<Int, Int> = when {
    reduceMotion -> 0 to 0
    paper -> 180 to 120
    else -> 240 to 160
}

internal fun brandStarburstSurfaceTransition(
    paper: Boolean,
    reduceMotion: Boolean
): ContentTransform {
    if (reduceMotion) {
        return ContentTransform(
            targetContentEnter = EnterTransition.None,
            initialContentExit = ExitTransition.None,
            sizeTransform = SizeTransform(clip = false)
        )
    }
    val (enterMs, exitMs) = resolveBrandStarburstTransitionMillis(paper = paper, reduceMotion = false)
    val enter = fadeIn(animationSpec = tween(durationMillis = enterMs, easing = FastOutSlowInEasing)) +
        slideInVertically(animationSpec = tween(durationMillis = enterMs, easing = FastOutSlowInEasing)) { height ->
            (height / 24).coerceIn(4, 16)
        }
    val exit = fadeOut(animationSpec = tween(durationMillis = exitMs, easing = FastOutSlowInEasing)) +
        slideOutVertically(animationSpec = tween(durationMillis = exitMs, easing = FastOutSlowInEasing)) { height ->
            -(height / 36).coerceIn(2, 10)
        }
    return ContentTransform(
        targetContentEnter = enter,
        initialContentExit = exit,
        sizeTransform = SizeTransform(clip = false)
    )
}

internal fun resolveBrandStarburstSurfaceSpec(
    night: Boolean,
    palette: String,
    paper: Boolean
): BrandStarburstSurfaceSpec {
    if (paper) {
        val stamp = JournalPaper.stamp(palette, night)
        val leftInk = if (palette == "cream") JournalPaper.pine(night) else JournalPaper.margin(night)
        val rightInk = if (palette == "sky") JournalPaper.pine(night) else JournalPaper.blue(night)
        return BrandStarburstSurfaceSpec(
            paper = true,
            primaryStar = stamp,
            leftSatellite = leftInk,
            rightSatellite = rightInk,
            auraColor = stamp,
            badgeFill = JournalPaper.note(night),
            badgeBorder = stamp.copy(alpha = if (night) 0.44f else 0.34f),
            titleInk = JournalPaper.ink(night),
            subtitleInk = JournalPaper.inkMuted(night),
            hairlineColor = JournalPaper.rule(night)
        )
    }
    val accent = DreamColors.themeAccent(palette, night)
    val leftStar = when {
        night -> Color(0xFF38BDF8)
        palette == "sky" -> Color(0xFF0EA5E9)
        palette == "cream" -> Color(0xFFEA7A47)
        else -> Color(0xFF0EA5E9)
    }
    val rightStar = when {
        night -> Color(0xFF6EE7B7)
        palette == "sky" -> Color(0xFF6366F1)
        palette == "cream" -> Color(0xFFD66884)
        else -> Color(0xFF34D399)
    }
    return BrandStarburstSurfaceSpec(
        paper = false,
        primaryStar = if (night) Color(0xFF93C5FD) else accent,
        leftSatellite = leftStar,
        rightSatellite = rightStar,
        auraColor = accent,
        badgeFill = if (night) Color(0xFF0E1729).copy(alpha = 0.56f) else Color.White.copy(alpha = 0.56f),
        badgeBorder = if (night) Color.White.copy(alpha = 0.24f) else Color.White.copy(alpha = 0.88f),
        titleInk = DreamColors.inkPrimary(night, palette),
        subtitleInk = DreamColors.inkSecondary(night, palette),
        hairlineColor = DreamColors.glassBorder(night).copy(alpha = if (night) 0.24f else 0.46f)
    )
}

/**
 * Reads Android's system animator scale safely so callers automatically honor "Remove animations".
 */
@Composable
internal fun rememberSystemReduceMotion(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        runCatching {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f
            ) == 0f
        }.getOrDefault(false)
    }
}

@Composable
private fun rememberBrandStarburstPhase(reduceMotion: Boolean): BrandStarburstPhaseState {
    val phaseRadians = if (reduceMotion) {
        0f
    } else {
        val transition = rememberInfiniteTransition(label = "brandStarburstLightFlow")
        val animated by transition.animateFloat(
            initialValue = 0f,
            targetValue = (2.0 * PI).toFloat(),
            animationSpec = infiniteRepeatable(
                animation = tween(
                    durationMillis = BRAND_STARBURST_PERIOD_MS,
                    easing = LinearEasing
                ),
                repeatMode = RepeatMode.Restart
            ),
            label = "brandStarburstPhaseRadians"
        )
        animated
    }
    return resolveBrandStarburstPhase(phaseRadians = phaseRadians, reduceMotion = reduceMotion)
}

/**
 * Pure Compose vector canvas drawing the three staggered golden 42% starbursts.
 * Strictly zero LiquidGlass / GlassProbe dependencies so Paper Journal stays 100% isolated.
 */
@Composable
private fun BrandStarburstClusterCanvas(
    spec: BrandStarburstSurfaceSpec,
    phase: BrandStarburstPhaseState,
    night: Boolean,
    width: Dp,
    height: Dp,
    modifier: Modifier = Modifier
) {
    val geometry = remember { resolveBrandStarburstClusterGeometry() }
    Canvas(modifier = modifier.size(width = width, height = height)) {
        val unitScale = minOf(size.width / geometry.viewBoxWidth, size.height / geometry.viewBoxHeight)
        val offsetX = (size.width - geometry.viewBoxWidth * unitScale) * 0.5f
        val offsetY = (size.height - geometry.viewBoxHeight * unitScale) * 0.5f

        fun starPath(star: BrandStarburstStarSpec, nodePhase: BrandStarburstNodePhase): Path = Path().apply {
            addSculptedStarburst(
                cx = offsetX + star.cx * unitScale,
                cy = offsetY + star.cy * unitScale,
                rx = star.rx * unitScale * nodePhase.scale,
                ry = star.ry * unitScale * nodePhase.scale
            )
        }

        val centerCx = offsetX + geometry.centerPrimary.cx * unitScale
        val centerCy = offsetY + geometry.centerPrimary.cy * unitScale
        val haloRadius = geometry.centerPrimary.rx * unitScale * 1.68f
        if (!spec.paper && haloRadius > 0f) {
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        spec.auraColor.copy(alpha = phase.haloAlpha * if (night) 1.15f else 0.90f),
                        Color.Transparent
                    ),
                    center = Offset(centerCx, centerCy),
                    radius = haloRadius
                ),
                radius = haloRadius,
                center = Offset(centerCx, centerCy)
            )
        }

        val leftPath = starPath(geometry.leftSatellite, phase.left)
        val rightPath = starPath(geometry.rightSatellite, phase.right)
        val centerPath = starPath(geometry.centerPrimary, phase.center)

        drawPath(
            path = leftPath,
            color = spec.leftSatellite.copy(alpha = phase.left.alpha)
        )
        drawPath(
            path = rightPath,
            color = spec.rightSatellite.copy(alpha = phase.right.alpha)
        )
        if (spec.paper) {
            drawPath(
                path = centerPath,
                color = spec.primaryStar.copy(alpha = phase.center.alpha)
            )
        } else {
            val topColor = if (night) {
                Color.White.copy(alpha = (phase.center.alpha * 0.96f).coerceIn(0f, 1f))
            } else {
                spec.primaryStar.copy(alpha = phase.center.alpha)
            }
            val bottomColor = spec.primaryStar.copy(alpha = (phase.center.alpha * 0.80f).coerceIn(0f, 1f))
            drawPath(
                path = centerPath,
                brush = Brush.verticalGradient(
                    colors = listOf(topColor, bottomColor),
                    startY = centerCy - geometry.centerPrimary.ry * unitScale,
                    endY = centerCy + geometry.centerPrimary.ry * unitScale
                )
            )
        }
    }
}

/**
 * Restrained high-craft brand starburst loader for first-load / syncing states.
 * Dispatches cleanly to separate Glass / Paper surface composables (0 GlassProbe hits in Paper).
 */
@Composable
internal fun BrandStarburstLoader(
    label: String,
    night: Boolean,
    palette: String,
    paper: Boolean,
    reduceMotion: Boolean = false,
    modifier: Modifier = Modifier
) {
    if (paper) {
        PaperBrandStarburstLoader(
            label = label,
            night = night,
            palette = palette,
            reduceMotion = reduceMotion,
            modifier = modifier
        )
    } else {
        GlassBrandStarburstLoader(
            label = label,
            night = night,
            palette = palette,
            reduceMotion = reduceMotion,
            modifier = modifier
        )
    }
}

/**
 * Restrained high-craft brand starburst empty state for empty session lists & filter zero-results.
 * Dispatches cleanly to separate Glass / Paper surface composables (0 GlassProbe hits in Paper).
 */
@Composable
internal fun BrandStarburstEmptyState(
    title: String,
    subtitle: String,
    night: Boolean,
    palette: String,
    paper: Boolean,
    reduceMotion: Boolean = false,
    modifier: Modifier = Modifier
) {
    if (paper) {
        PaperBrandStarburstEmptyState(
            title = title,
            subtitle = subtitle,
            night = night,
            palette = palette,
            reduceMotion = reduceMotion,
            modifier = modifier
        )
    } else {
        GlassBrandStarburstEmptyState(
            title = title,
            subtitle = subtitle,
            night = night,
            palette = palette,
            reduceMotion = reduceMotion,
            modifier = modifier
        )
    }
}

@Composable
private fun GlassBrandStarburstLoader(
    label: String,
    night: Boolean,
    palette: String,
    reduceMotion: Boolean,
    modifier: Modifier = Modifier
) {
    val spec = remember(night, palette) {
        resolveBrandStarburstSurfaceSpec(night = night, palette = palette, paper = false)
    }
    val phase = rememberBrandStarburstPhase(reduceMotion = reduceMotion)
    val shape = ContinuousRoundedRectangle(22.dp)

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 148.dp)
            .liquidGlassTier(
                tier = GlassMaterialTier.CONTENT_CARD,
                shape = shape,
                night = night,
                palette = palette
            )
            .semantics { contentDescription = label }
            .padding(horizontal = 24.dp, vertical = 28.dp)
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            BrandStarburstClusterCanvas(
                spec = spec,
                phase = phase,
                night = night,
                width = 64.dp,
                height = 38.dp
            )
            Spacer(Modifier.height(12.dp))
            Text(
                text = label,
                fontSize = 12.5.sp,
                lineHeight = 18.sp,
                fontWeight = FontWeight.Medium,
                letterSpacing = 0.2.sp,
                color = spec.subtitleInk,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
private fun PaperBrandStarburstLoader(
    label: String,
    night: Boolean,
    palette: String,
    reduceMotion: Boolean,
    modifier: Modifier = Modifier
) {
    val spec = remember(night, palette) {
        resolveBrandStarburstSurfaceSpec(night = night, palette = palette, paper = true)
    }
    val phase = rememberBrandStarburstPhase(reduceMotion = reduceMotion)

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 148.dp)
            .journalCard(night = night, cornerRadius = 5.dp)
            .semantics { contentDescription = label }
            .padding(horizontal = 24.dp, vertical = 28.dp)
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Box(contentAlignment = Alignment.Center) {
                PaperSealMedallionBackdrop(
                    spec = spec,
                    haloAlpha = phase.haloAlpha,
                    diameter = 56.dp
                )
                BrandStarburstClusterCanvas(
                    spec = spec,
                    phase = phase,
                    night = night,
                    width = 56.dp,
                    height = 34.dp
                )
            }
            Spacer(Modifier.height(12.dp))
            Text(
                text = label,
                fontSize = 12.5.sp,
                lineHeight = 18.sp,
                fontFamily = FontFamily.Serif,
                fontWeight = FontWeight.Medium,
                letterSpacing = 0.3.sp,
                color = spec.subtitleInk,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
private fun GlassBrandStarburstEmptyState(
    title: String,
    subtitle: String,
    night: Boolean,
    palette: String,
    reduceMotion: Boolean,
    modifier: Modifier = Modifier
) {
    val spec = remember(night, palette) {
        resolveBrandStarburstSurfaceSpec(night = night, palette = palette, paper = false)
    }
    val phase = rememberBrandStarburstPhase(reduceMotion = reduceMotion)
    val shape = ContinuousRoundedRectangle(22.dp)
    val badgeBorderBrush = remember(spec.badgeBorder, spec.auraColor, night) {
        Brush.verticalGradient(
            colors = listOf(
                spec.badgeBorder,
                spec.auraColor.copy(alpha = if (night) 0.34f else 0.24f)
            )
        )
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 176.dp)
            .liquidGlassTier(
                tier = GlassMaterialTier.CONTENT_CARD,
                shape = shape,
                night = night,
                palette = palette
            )
            .semantics {
                contentDescription = if (subtitle.isNotBlank()) "$title，$subtitle" else title
            }
            .padding(horizontal = 24.dp, vertical = 30.dp)
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.size(68.dp)
            ) {
                Canvas(modifier = Modifier.size(68.dp)) {
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                spec.auraColor.copy(alpha = phase.haloAlpha * if (night) 1.35f else 1.05f),
                                Color.Transparent
                            )
                        )
                    )
                }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(56.dp)
                        .clip(CircleShape)
                        .background(spec.badgeFill)
                        .border(width = 0.85.dp, brush = badgeBorderBrush, shape = CircleShape)
                ) {
                    BrandStarburstClusterCanvas(
                        spec = spec,
                        phase = phase,
                        night = night,
                        width = 48.dp,
                        height = 29.dp
                    )
                }
            }
            Spacer(Modifier.height(14.dp))
            Text(
                text = title,
                fontSize = 14.5.sp,
                lineHeight = 20.sp,
                fontWeight = FontWeight.SemiBold,
                color = spec.titleInk,
                textAlign = TextAlign.Center
            )
            if (subtitle.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = subtitle,
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    color = spec.subtitleInk,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.widthIn(max = 264.dp)
                )
            }
        }
    }
}

@Composable
private fun PaperBrandStarburstEmptyState(
    title: String,
    subtitle: String,
    night: Boolean,
    palette: String,
    reduceMotion: Boolean,
    modifier: Modifier = Modifier
) {
    val spec = remember(night, palette) {
        resolveBrandStarburstSurfaceSpec(night = night, palette = palette, paper = true)
    }
    val phase = rememberBrandStarburstPhase(reduceMotion = reduceMotion)

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 176.dp)
            .journalCard(night = night, cornerRadius = 5.dp)
            .semantics {
                contentDescription = if (subtitle.isNotBlank()) "$title，$subtitle" else title
            }
            .padding(horizontal = 24.dp, vertical = 30.dp)
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.size(62.dp)
            ) {
                PaperSealMedallionBackdrop(
                    spec = spec,
                    haloAlpha = phase.haloAlpha,
                    diameter = 62.dp
                )
                BrandStarburstClusterCanvas(
                    spec = spec,
                    phase = phase,
                    night = night,
                    width = 48.dp,
                    height = 29.dp
                )
            }
            Spacer(Modifier.height(14.dp))
            Text(
                text = title,
                fontSize = 15.sp,
                lineHeight = 21.sp,
                fontFamily = FontFamily.Serif,
                fontWeight = FontWeight.Bold,
                color = spec.titleInk,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(7.dp))
            Box(
                modifier = Modifier
                    .width(26.dp)
                    .height(0.85.dp)
                    .background(spec.hairlineColor)
            )
            if (subtitle.isNotBlank()) {
                Spacer(Modifier.height(7.dp))
                Text(
                    text = subtitle,
                    fontSize = 12.sp,
                    lineHeight = 18.5.sp,
                    color = spec.subtitleInk,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.widthIn(max = 264.dp)
                )
            }
        }
    }
}

/**
 * Pure stationery circular seal wash & double hairline stamp ring for Paper Journal (0 GlassProbe hits).
 */
@Composable
private fun PaperSealMedallionBackdrop(
    spec: BrandStarburstSurfaceSpec,
    haloAlpha: Float,
    diameter: Dp
) {
    Canvas(modifier = Modifier.size(diameter)) {
        val radius = size.minDimension * 0.5f
        val outerStroke = 1.dp.toPx()
        val innerStroke = 0.6.dp.toPx()
        drawCircle(color = spec.badgeFill, radius = radius)
        drawCircle(
            color = spec.auraColor.copy(alpha = (haloAlpha * 0.42f).coerceIn(0.05f, 0.16f)),
            radius = (radius - 2.dp.toPx()).coerceAtLeast(0f)
        )
        drawCircle(
            color = spec.badgeBorder,
            radius = (radius - outerStroke * 0.5f).coerceAtLeast(0f),
            style = Stroke(width = outerStroke)
        )
        drawCircle(
            color = spec.badgeBorder.copy(alpha = spec.badgeBorder.alpha * 0.58f),
            radius = (radius - 3.6.dp.toPx()).coerceAtLeast(0f),
            style = Stroke(width = innerStroke)
        )
    }
}
