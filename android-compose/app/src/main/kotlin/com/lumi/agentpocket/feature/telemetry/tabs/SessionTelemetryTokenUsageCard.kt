package com.lumi.agentpocket

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import kotlin.math.roundToInt

internal data class TelemetryTokenColors(
    val cachedDot: Color,
    val cachedInk: Color,
    val uncachedDot: Color,
    val uncachedInk: Color,
    val totalInputDot: Color,
    val totalInputInk: Color,
    val outputDot: Color,
    val outputInk: Color,
    val secondaryBg: Color,
    val secondaryBorder: Color,
    val primaryBg: Color,
    val primaryBorder: Color,
    val labelInk: Color,
    val subInk: Color
)

/**
 * Resolves optical colors for the unified 4-token hierarchy across Liquid Glass & Paper Journal:
 * - Enforces WCAG AAA (>= 7.0:1) for primary numbers & semantic token values, and AA (>= 4.5:1) for labels.
 * - Uses flat stationery stock in Paper Journal mode with strictly 0 GlassProbe hits.
 */
internal fun resolveTelemetryTokenColors(
    tokens: PocketSkinTokens,
    accent: Color = tokens.accent,
    cardBg: Color = tokens.cardBg,
    insetBg: Color = tokens.insetBg,
    border: Color = tokens.divider,
    inkMain: Color = tokens.inkPrimary,
    inkSub: Color = tokens.inkSecondary
): TelemetryTokenColors {
    val night = tokens.night
    val floating = tokens.floatingChrome
    val cardSurface = cardBg.copy(alpha = 1f)
    val secondaryBg = insetBg
    val secondarySurface = secondaryBg.compositeOver(cardSurface)
    val primaryBg = when {
        !floating && night -> accent.copy(alpha = 0.11f).compositeOver(tokens.badgeBacking)
        !floating -> accent.copy(alpha = 0.055f).compositeOver(tokens.cardBg)
        night -> accent.copy(alpha = 0.11f).compositeOver(secondarySurface).copy(alpha = 0.92f)
        else -> accent.copy(alpha = 0.075f).compositeOver(Color.White).copy(alpha = 0.90f)
    }
    val primaryBorder = when {
        !floating -> accent.copy(alpha = if (night) 0.30f else 0.24f)
        night -> accent.copy(alpha = 0.28f)
        else -> accent.copy(alpha = 0.22f)
    }
    val cachedDot = tokens.live
    val uncachedDot = tokens.warn
    val outputDot = if (!floating) Color(0xFF6E5A9E) else Color(0xFF9B6EF3)
    return TelemetryTokenColors(
        cachedDot = cachedDot,
        cachedInk = telemetryMetricInk(cachedDot, secondarySurface, inkMain),
        uncachedDot = uncachedDot,
        uncachedInk = telemetryMetricInk(uncachedDot, secondarySurface, inkMain),
        totalInputDot = accent,
        totalInputInk = inkMain,
        outputDot = outputDot,
        outputInk = inkMain,
        secondaryBg = secondaryBg,
        secondaryBorder = border,
        primaryBg = primaryBg,
        primaryBorder = primaryBorder,
        labelInk = inkSub,
        subInk = inkSub.copy(alpha = if (!floating) 0.92f else 0.88f)
    )
}

internal fun resolveTelemetryTokenColors(
    night: Boolean,
    paper: Boolean,
    accent: Color,
    cardBg: Color,
    insetBg: Color,
    border: Color,
    inkMain: Color,
    inkSub: Color
): TelemetryTokenColors = resolveTelemetryTokenColors(
    tokens = PocketSkinRegistry.resolveLegacySkinTokens(editorialSurface = paper, night = night),
    accent = accent,
    cardBg = cardBg,
    insetBg = insetBg,
    border = border,
    inkMain = inkMain,
    inkSub = inkSub
)

/**
 * Shared 4-token visual hierarchy component reused by BOTH Overview (`SessionTelemetryTokenUsageCard`)
 * and Calls Tab (`CallRangeSummaryCard`) so global token order and semantic styling stay 100% unified:
 *
 * Canonical order (left-to-right, top-to-bottom):
 *   Row 1 (Secondary breakdown, lighter weight):  命中缓存   |   未命中缓存
 *   Row 2 (Primary throughput, strong emphasis):  输入总量   |   输出
 *
 * Visually reinforces `输入总量 = 命中缓存 + 未命中缓存` while keeping throughput totals scannable at a glance.
 */
@Composable
internal fun TelemetryTokenBreakdownGrid(
    tokens: TelemetryTokenBreakdown,
    night: Boolean,
    theme: AdaptiveSheetTokens,
    compact: Boolean = false,
    totalInputSubtitle: String = "",
    outputSubtitle: String = "",
    showProportionBar: Boolean = true,
    modifier: Modifier = Modifier
) {
    val borderCol = hubContainerBorderColor(night, theme)
    val skinTokens = theme.skinTokens
    val colors = remember(skinTokens, theme, borderCol) {
        resolveTelemetryTokenColors(
            tokens = skinTokens,
            accent = theme.accent,
            cardBg = theme.cardBg,
            insetBg = theme.insetBg,
            border = borderCol,
            inkMain = theme.inkMain,
            inkSub = theme.inkSub
        )
    }
    val barShape = if (skinTokens.floatingChrome) CircleShape else RoundedCornerShape(3.dp)
    val secondaryShape = RoundedCornerShape(if (skinTokens.floatingChrome) 10.dp else 5.dp)
    val primaryShape = RoundedCornerShape(if (skinTokens.floatingChrome) 12.dp else 6.dp)

    val cachedTok = tokens.cachedInputTokens
    val uncachedTok = tokens.uncachedInputTokens
    val totalInputTok = tokens.totalInputTokens
    val outputTok = tokens.outputTokens
    val showCacheSplit = tokens.hasCacheSplit

    Column(
        verticalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 8.dp),
        modifier = modifier.fillMaxWidth()
    ) {
        // Optional stacked proportion bar in exact same semantic order & palette: 命中缓存 | 未命中缓存 | 输出
        if (showProportionBar && showCacheSplit && totalInputTok != null && totalInputTok > 0L) {
            val cached = cachedTok ?: 0L
            val uncached = uncachedTok ?: 0L
            val output = outputTok ?: 0L
            val totalVol = (totalInputTok + output).coerceAtLeast(1L).toFloat()
            val cacheW = (cached.toFloat() / totalVol).coerceAtLeast(if (cached > 0L) 0.02f else 0f)
            val uncachedW = (uncached.toFloat() / totalVol).coerceAtLeast(if (uncached > 0L) 0.02f else 0f)
            val outW = (output.toFloat() / totalVol).coerceAtLeast(if (output > 0L) 0.02f else 0f)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(if (compact) 4.5.dp else 6.5.dp)
                    .clip(barShape)
                    .background(theme.inkSub.copy(alpha = 0.12f)),
                horizontalArrangement = Arrangement.spacedBy(1.5.dp)
            ) {
                if (cacheW > 0f) Box(Modifier.weight(cacheW).fillMaxHeight().background(colors.cachedDot))
                if (uncachedW > 0f) Box(Modifier.weight(uncachedW).fillMaxHeight().background(colors.uncachedDot))
                if (outW > 0f) Box(Modifier.weight(outW).fillMaxHeight().background(colors.outputDot))
            }
        }

        // Row 1 (Secondary breakdown — lighter weight): 1. 命中缓存  |  2. 未命中缓存
        if (showCacheSplit && cachedTok != null && uncachedTok != null) {
            val cachedPct = if (totalInputTok != null && totalInputTok > 0L) {
                (cachedTok.toDouble() / totalInputTok.toDouble()) * 100.0
            } else null
            val uncachedPct = cachedPct?.let { (100.0 - it).coerceIn(0.0, 100.0) }
            Row(
                horizontalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                SecondaryTokenSlot(
                    label = TelemetryTokenKind.CACHED_INPUT.localizedLabel(),
                    value = WorkbenchModels.formatTokensCompact(cachedTok),
                    shareHint = if (!compact && cachedPct != null) {
                        stringResource(R.string.telemetry_tok_share_of_input, String.format(Locale.US, "%.1f%%", cachedPct))
                    } else "",
                    dotColor = colors.cachedDot,
                    valueColor = colors.cachedInk,
                    colors = colors,
                    shape = secondaryShape,
                    compact = compact,
                    modifier = Modifier.weight(1f)
                )
                SecondaryTokenSlot(
                    label = TelemetryTokenKind.UNCACHED_INPUT.localizedLabel(),
                    value = WorkbenchModels.formatTokensCompact(uncachedTok),
                    shareHint = if (!compact && uncachedPct != null) {
                        stringResource(R.string.telemetry_tok_share_of_input, String.format(Locale.US, "%.1f%%", uncachedPct))
                    } else "",
                    dotColor = colors.uncachedDot,
                    valueColor = colors.uncachedInk,
                    colors = colors,
                    shape = secondaryShape,
                    compact = compact,
                    modifier = Modifier.weight(1f)
                )
            }
        }

        // Row 2 (Primary throughput — bold visual emphasis)
        if (totalInputTok != null || outputTok != null) {
            val resolvedInputSub = totalInputSubtitle.ifBlank {
                if (showCacheSplit) stringResource(R.string.telemetry_tok_hit_plus_miss) else ""
            }
            val resolvedOutputSub = outputSubtitle.ifBlank {
                tokens.thinkingTokens?.takeIf { it > 0L }?.let {
                    stringResource(R.string.telemetry_tok_incl_thinking, WorkbenchModels.formatTokensCompact(it))
                } ?: stringResource(if (compact) R.string.telemetry_tok_generated_short else R.string.telemetry_tok_generated_long)
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                PrimaryTokenTile(
                    label = TelemetryTokenKind.TOTAL_INPUT.localizedLabel(),
                    value = totalInputTok?.let { WorkbenchModels.formatTokensCompact(it) } ?: "—",
                    subtitle = if (totalInputTok != null) resolvedInputSub else "",
                    dotColor = colors.totalInputDot,
                    valueColor = if (totalInputTok != null) colors.totalInputInk else colors.labelInk,
                    colors = colors,
                    shape = primaryShape,
                    compact = compact,
                    modifier = Modifier.weight(1f)
                )
                PrimaryTokenTile(
                    label = TelemetryTokenKind.OUTPUT.localizedLabel(),
                    value = outputTok?.let { WorkbenchModels.formatTokensCompact(it) } ?: "—",
                    subtitle = if (outputTok != null) resolvedOutputSub else "",
                    dotColor = colors.outputDot,
                    valueColor = if (outputTok != null) colors.outputInk else colors.labelInk,
                    colors = colors,
                    shape = primaryShape,
                    compact = compact,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun SecondaryTokenSlot(
    label: String,
    value: String,
    shareHint: String,
    dotColor: Color,
    valueColor: Color,
    colors: TelemetryTokenColors,
    shape: androidx.compose.ui.graphics.Shape,
    compact: Boolean,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .clip(shape)
            .background(colors.secondaryBg)
            .border(0.6.dp, colors.secondaryBorder, shape)
            .padding(
                horizontal = if (compact) 9.dp else 11.dp,
                vertical = if (compact) 6.5.dp else 8.5.dp
            )
    ) {
        // ISS-198 (P-1G1): Vertical stack prevents long numbers (e.g. 1320.83M) from crushing labels ("命中缓存" -> "命...").
        Column(verticalArrangement = Arrangement.spacedBy(if (compact) 2.5.dp else 3.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(if (compact) 4.5.dp else 5.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Box(modifier = Modifier.size(if (compact) 5.5.dp else 6.dp).clip(CircleShape).background(dotColor))
                Text(
                    text = label,
                    fontSize = if (compact) 10.5.sp else 11.sp,
                    lineHeight = if (compact) 13.sp else 14.sp,
                    fontWeight = FontWeight.Medium,
                    color = colors.labelInk,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Text(
                text = value,
                fontSize = if (compact) 13.5.sp else 15.5.sp,
                lineHeight = if (compact) 16.sp else 19.sp,
                fontWeight = FontWeight.SemiBold,
                color = valueColor,
                style = TabularNumStyle,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
            if (!compact && shareHint.isNotBlank()) {
                Text(
                    text = shareHint,
                    fontSize = 10.sp,
                    lineHeight = 13.sp,
                    color = colors.subInk,
                    style = TabularNumStyle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun PrimaryTokenTile(
    label: String,
    value: String,
    subtitle: String,
    dotColor: Color,
    valueColor: Color,
    colors: TelemetryTokenColors,
    shape: androidx.compose.ui.graphics.Shape,
    compact: Boolean,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .clip(shape)
            .background(colors.primaryBg)
            .border(0.75.dp, colors.primaryBorder, shape)
            .padding(
                horizontal = if (compact) 10.dp else 11.dp,
                vertical = if (compact) 7.5.dp else 9.5.dp
            )
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(if (compact) 2.dp else 3.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Box(modifier = Modifier.size(6.5.dp).clip(CircleShape).background(dotColor))
                Text(
                    text = label,
                    fontSize = if (compact) 10.5.sp else 11.sp,
                    lineHeight = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.labelInk,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Text(
                text = value,
                fontSize = if (compact) 16.5.sp else 18.sp,
                lineHeight = if (compact) 20.sp else 22.sp,
                fontWeight = FontWeight.Bold,
                color = valueColor,
                style = TabularNumStyle,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
            if (subtitle.isNotBlank()) {
                Text(
                    text = subtitle,
                    fontSize = 9.5.sp,
                    lineHeight = 12.sp,
                    color = colors.subInk,
                    style = TabularNumStyle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
internal fun SessionTelemetryTokenUsageCard(
    activeCtx: WorkbenchModels.SessionContextSnapshot,
    night: Boolean,
    theme: AdaptiveSheetTokens,
    pillShape: androidx.compose.ui.graphics.Shape,
    dividerCol: Color
) {
    val inkMain = theme.inkMain
    val inkSub = theme.inkSub
    val accent = theme.accent
    val totals = activeCtx.totals
    val breakdown = remember(totals) { TelemetryTokenBreakdown.fromTotals(totals) }
    val cacheLatest = activeCtx.cache?.latestPct ?: activeCtx.effectiveCacheHitPct()
    val cacheSession = activeCtx.cache?.sessionPct
        ?: totals?.let { t ->
            val c = t.cached
            if (c != null && t.prompt > 0L) ((c.toDouble() / t.prompt.toDouble()) * 100.0).coerceIn(0.0, 100.0) else null
        }
    val primaryCachePct = cacheSession ?: cacheLatest
    if (breakdown != null || primaryCachePct != null) {
        HubGroupCard(night = night, theme = theme) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                        Text(
                            text = stringResource(R.string.telemetry_tok_card_title),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = inkMain
                        )
                        val cacheSub = when {
                            cacheSession != null && cacheLatest != null &&
                                kotlin.math.abs(cacheSession - cacheLatest) >= 1.0 ->
                                stringResource(
                                    R.string.telemetry_tok_cache_avg_latest,
                                    String.format(Locale.US, "%.1f%%", cacheSession),
                                    cacheLatest.roundToInt()
                                )
                            cacheSession != null -> stringResource(R.string.telemetry_tok_cache_session_rate)
                            cacheLatest != null -> stringResource(R.string.telemetry_tok_cache_latest_rate)
                            else -> ""
                        }
                        if (cacheSub.isNotEmpty()) {
                            Text(
                                text = cacheSub,
                                fontSize = 10.5.sp,
                                color = inkSub,
                                style = TabularNumStyle,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    if (primaryCachePct != null) {
                        Spacer(Modifier.width(8.dp))
                        val cTier = SessionTelemetryModels.classifyCacheTier(primaryCachePct)
                        val cCol = telemetryMetricInk(
                            tierColor(cTier, accent, inkMain, inkSub, live = theme.live, warn = theme.warn, danger = theme.danger),
                            theme.cardBg.copy(alpha = 1f),
                            inkMain
                        )
                        Surface(
                            shape = pillShape,
                            color = cCol.copy(alpha = if (night) 0.20f else 0.13f)
                        ) {
                            Text(
                                text = stringResource(R.string.telemetry_tok_hit_pill, String.format(Locale.US, "%.1f%%", primaryCachePct)),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = cCol,
                                style = TabularNumStyle,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.padding(horizontal = 8.5.dp, vertical = 3.5.dp)
                            )
                        }
                    }
                }

                if (breakdown != null) {
                    val callHint = activeCtx.calls?.total?.takeIf { it > 0 }?.let {
                        stringResource(R.string.telemetry_tok_across_calls, it)
                    } ?: stringResource(if (breakdown.hasCacheSplit) R.string.telemetry_tok_hit_plus_miss else R.string.telemetry_tok_cumulative_input)
                    TelemetryTokenBreakdownGrid(
                        tokens = breakdown,
                        night = night,
                        theme = theme,
                        compact = false,
                        totalInputSubtitle = callHint,
                        showProportionBar = true
                    )
                }

                // Optional cost line when provider/catalog reports USD estimate
                activeCtx.cost?.let { cost ->
                    val sessionStr = SessionTelemetryModels.formatCostUsd(cost.sessionUsd)
                    val latestStr = SessionTelemetryModels.formatCostUsd(cost.latestStepUsd)
                    if (sessionStr.isNotEmpty() || latestStr.isNotEmpty()) {
                        HorizontalDivider(color = dividerCol, thickness = 0.6.dp)
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            val basisLabel = localizedCostBasisLabel(cost.basis)
                                .ifBlank { stringResource(R.string.telemetry_tok_cost_estimate_fallback) }
                            Text(
                                text = stringResource(R.string.telemetry_tok_cost_title, basisLabel),
                                fontSize = 11.5.sp,
                                color = inkSub,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Column(horizontalAlignment = Alignment.End) {
                                Text(
                                    text = if (sessionStr.isNotEmpty()) {
                                        stringResource(R.string.telemetry_tok_cost_session, sessionStr)
                                    } else {
                                        stringResource(R.string.telemetry_perf_latest_turn_val, latestStr)
                                    },
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = inkMain,
                                    style = TabularNumStyle,
                                    maxLines = 1,
                                    softWrap = false
                                )
                                if (sessionStr.isNotEmpty() && latestStr.isNotEmpty()) {
                                    Text(
                                        text = stringResource(R.string.telemetry_perf_latest_turn_val, latestStr),
                                        fontSize = 10.sp,
                                        color = inkSub,
                                        style = TabularNumStyle,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
