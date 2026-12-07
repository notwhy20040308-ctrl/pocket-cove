package com.lumi.agentpocket

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.R
import kotlin.math.roundToInt

internal object HomeQuotaRingMetrics {
    const val POOL_DUAL_RING_DIAMETER_DP = 40
    const val POOL_FALLBACK_RING_DIAMETER_DP = 40
    const val COMPACT_DUAL_RING_DIAMETER_DP = 40
    const val COMPACT_SINGLE_RING_DIAMETER_DP = 42
    const val DUAL_OUTER_STROKE_DP = 3.8f
    const val DUAL_INNER_STROKE_DP = 3.4f
    const val DUAL_RING_GAP_DP = 2.6f
    const val SINGLE_OUTER_STROKE_DP = 3.8f
}

@Composable
internal fun PoolDualGaugeTile(
    gauge: PoolDualGauge,
    showPoolHeader: Boolean,
    stale: Boolean,
    night: Boolean,
    nowMs: Long,
    inkMain: Color,
    inkSub: Color,
    glassEdge: Color,
    modifier: Modifier = Modifier
) {
    val skinTokens = LocalPocketSkinTokens.current
    Surface(
        modifier = modifier,
        shape = skinTokens.inputShape,
        color = skinTokens.insetBg,
        border = BorderStroke(0.75.dp, glassEdge)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 9.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (showPoolHeader && gauge.secondary != null) {
                val uiConfig = LocalUiConfig.current
                val outerColor = quotaWindowRingColor(
                    slice = gauge.primary,
                    stale = stale,
                    isSecondarySlot = false,
                    night = night,
                    uiConfig = uiConfig,
                    warnColor = skinTokens.warn,
                    dangerColor = skinTokens.danger,
                )
                val innerColor = quotaWindowRingColor(
                    slice = gauge.secondary,
                    stale = stale,
                    isSecondarySlot = true,
                    night = night,
                    uiConfig = uiConfig,
                    warnColor = skinTokens.warn,
                    dangerColor = skinTokens.danger,
                )
                val trackColor = inkSub.copy(alpha = if (night) 0.22f else 0.14f)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ConcentricDualQuotaRing(
                        outerRemainingPct = gauge.primary.remainingPct,
                        outerColor = outerColor,
                        innerRemainingPct = gauge.secondary.remainingPct,
                        innerColor = innerColor,
                        trackColor = trackColor,
                        inkMain = inkMain,
                        diameter = HomeQuotaRingMetrics.POOL_DUAL_RING_DIAMETER_DP.dp
                    )
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = gauge.displayName.ifBlank { gauge.poolName },
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = inkMain,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = stringResource(R.string.home_quota_remaining_caption),
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = inkSub.copy(alpha = 0.85f),
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    WindowLegendRow(
                        slice = gauge.primary,
                        dotColor = outerColor,
                        nowMs = nowMs,
                        inkMain = inkMain,
                        inkSub = inkSub
                    )
                    WindowLegendRow(
                        slice = gauge.secondary,
                        dotColor = innerColor,
                        nowMs = nowMs,
                        inkMain = inkMain,
                        inkSub = inkSub
                    )
                }
            } else {
                if (showPoolHeader) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = gauge.displayName.ifBlank { gauge.poolName },
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = inkMain,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = stringResource(R.string.home_quota_remaining_caption),
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = inkSub.copy(alpha = 0.85f),
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
                DualWindowGaugeContent(
                    gauge = gauge,
                    stale = stale,
                    night = night,
                    nowMs = nowMs,
                    inkMain = inkMain,
                    inkSub = inkSub,
                    ringDiameter = HomeQuotaRingMetrics.POOL_FALLBACK_RING_DIAMETER_DP.dp
                )
            }
        }
    }
}

@Composable
internal fun DualWindowGaugeContent(
    gauge: PoolDualGauge,
    stale: Boolean,
    night: Boolean,
    nowMs: Long,
    inkMain: Color,
    inkSub: Color,
    ringDiameter: Dp
) {
    val uiConfig = LocalUiConfig.current
    val skinTokens = LocalPocketSkinTokens.current
    val outerColor = quotaWindowRingColor(
        slice = gauge.primary,
        stale = stale,
        isSecondarySlot = false,
        night = night,
        uiConfig = uiConfig,
        warnColor = skinTokens.warn,
        dangerColor = skinTokens.danger,
    )
    val innerSlice = gauge.secondary
    val innerColor = innerSlice?.let {
        quotaWindowRingColor(
            slice = it,
            stale = stale,
            isSecondarySlot = true,
            night = night,
            uiConfig = uiConfig,
            warnColor = skinTokens.warn,
            dangerColor = skinTokens.danger,
        )
    }
    val trackColor = inkSub.copy(alpha = if (night) 0.22f else 0.14f)

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        ConcentricDualQuotaRing(
            outerRemainingPct = gauge.primary.remainingPct,
            outerColor = outerColor,
            innerRemainingPct = innerSlice?.remainingPct,
            innerColor = innerColor,
            trackColor = trackColor,
            inkMain = inkMain,
            diameter = ringDiameter
        )

        if (innerSlice != null && innerColor != null) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                WindowLegendRow(
                    slice = gauge.primary,
                    dotColor = outerColor,
                    nowMs = nowMs,
                    inkMain = inkMain,
                    inkSub = inkSub
                )
                WindowLegendRow(
                    slice = innerSlice,
                    dotColor = innerColor,
                    nowMs = nowMs,
                    inkMain = inkMain,
                    inkSub = inkSub
                )
            }
        } else {
            val resetHint = localizedQuotaResetHint(
                resetsAtSec = gauge.primary.resetsAtSec,
                remainingPct = gauge.primary.remainingPct,
                nowMs = nowMs,
                verbose = true
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(outerColor)
                    )
                    Text(
                        text = stringResource(R.string.home_quota_remaining_label, gauge.primary.label),
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = inkMain,
                        maxLines = 1
                    )
                }
                if (resetHint.isNotEmpty()) {
                    Text(
                        text = resetHint,
                        style = TextStyle(fontFeatureSettings = "tnum"),
                        fontSize = 10.sp,
                        color = inkSub,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun WindowLegendRow(
    slice: QuotaWindowSlice,
    dotColor: Color,
    nowMs: Long,
    inkMain: Color,
    inkSub: Color
) {
    val pct = slice.remainingPct.roundToInt().coerceIn(0, 100)
    val countdown = localizedQuotaResetHint(
        resetsAtSec = slice.resetsAtSec,
        remainingPct = slice.remainingPct,
        nowMs = nowMs,
        verbose = false
    )
    val tabular = TextStyle(fontFeatureSettings = "tnum")
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(dotColor)
        )
        Text(
            text = slice.label,
            style = tabular,
            fontSize = 9.5.sp,
            fontWeight = FontWeight.Medium,
            color = inkSub,
            maxLines = 1,
            softWrap = false
        )
        Text(
            text = stringResource(R.string.home_quota_remaining_short, pct),
            style = tabular,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            color = inkMain,
            maxLines = 1,
            softWrap = false
        )
        if (countdown.isNotEmpty()) {
            Spacer(Modifier.weight(1f))
            Text(
                text = countdown,
                style = tabular,
                fontSize = 9.5.sp,
                color = inkSub.copy(alpha = 0.88f),
                maxLines = 1,
                softWrap = false,
                textAlign = TextAlign.End
            )
        }
    }
}

/**
 * Apple Activity-style Concentric Dual-Ring Quota Gauge:
 * - Dual-window pools: Outer arc = 5h short window, Inner arc = 7d weekly window
 * - Single-window pools: Single full arc with remaining % centered inside
 */
@Composable
private fun ConcentricDualQuotaRing(
    outerRemainingPct: Double,
    outerColor: Color,
    innerRemainingPct: Double?,
    innerColor: Color?,
    trackColor: Color,
    inkMain: Color,
    diameter: Dp = 42.dp
) {
    val outerSweep = (outerRemainingPct.toFloat().coerceIn(0f, 100f) / 100f) * 360f
    val innerSweep = innerRemainingPct?.let { (it.toFloat().coerceIn(0f, 100f) / 100f) * 360f }

    Box(
        modifier = Modifier.size(diameter),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            // Outer track + arc (5h or single window)
            val outerStroke = (
                if (innerSweep != null) HomeQuotaRingMetrics.DUAL_OUTER_STROKE_DP.dp
                else HomeQuotaRingMetrics.SINGLE_OUTER_STROKE_DP.dp
                ).toPx()
            val outerInset = outerStroke * 0.5f
            val outerSize = Size(size.width - outerStroke, size.height - outerStroke)
            val outerTopLeft = Offset(outerInset, outerInset)

            drawArc(
                color = trackColor,
                startAngle = 0f,
                sweepAngle = 360f,
                useCenter = false,
                topLeft = outerTopLeft,
                size = outerSize,
                style = Stroke(width = outerStroke, cap = StrokeCap.Round)
            )
            if (outerRemainingPct > 0.0) {
                drawArc(
                    color = outerColor,
                    startAngle = -90f,
                    sweepAngle = outerSweep.coerceAtLeast(4f),
                    useCenter = false,
                    topLeft = outerTopLeft,
                    size = outerSize,
                    style = Stroke(width = outerStroke, cap = StrokeCap.Round)
                )
            }

            // Inner track + arc (7d weekly window)
            if (innerRemainingPct != null && innerSweep != null && innerColor != null) {
                val innerStroke = HomeQuotaRingMetrics.DUAL_INNER_STROKE_DP.dp.toPx()
                val gap = HomeQuotaRingMetrics.DUAL_RING_GAP_DP.dp.toPx()
                val innerInset = outerStroke + gap + innerStroke * 0.5f
                val innerDim = (size.width - innerInset * 2f).coerceAtLeast(4f)
                val innerSize = Size(innerDim, innerDim)
                val innerTopLeft = Offset(innerInset, innerInset)

                drawArc(
                    color = trackColor,
                    startAngle = 0f,
                    sweepAngle = 360f,
                    useCenter = false,
                    topLeft = innerTopLeft,
                    size = innerSize,
                    style = Stroke(width = innerStroke, cap = StrokeCap.Round)
                )
                if (innerRemainingPct > 0.0) {
                    drawArc(
                        color = innerColor,
                        startAngle = -90f,
                        sweepAngle = innerSweep.coerceAtLeast(4f),
                        useCenter = false,
                        topLeft = innerTopLeft,
                        size = innerSize,
                        style = Stroke(width = innerStroke, cap = StrokeCap.Round)
                    )
                }
            }
        }
        if (innerSweep == null) {
            val pct = outerRemainingPct.roundToInt().coerceIn(0, 100)
            Text(
                text = "$pct%",
                style = TextStyle(fontFeatureSettings = "tnum"),
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                color = inkMain,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}
