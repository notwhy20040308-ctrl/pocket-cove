package com.lumi.agentpocket

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.R
import kotlinx.coroutines.delay
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.surface.UiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

@Composable
internal fun JournalPlatformLedgerSection(
    platforms: List<String>,
    byPlatform: Map<String, List<SessionProjection>>,
    accountsByPlatform: Map<String, List<WorkbenchModels.AccountQuotaOverview>>,
    night: Boolean,
    palette: String,
    onOpenPlatform: (String) -> Unit,
    onQuick: (String) -> Unit,
    onHold: (String) -> Unit,
    onMove: (Offset) -> Unit,
    onRelease: () -> Unit,
    onCancel: () -> Unit,
    onOpenHeatmap: () -> Unit,
    online: Boolean = true,
    loading: Boolean = false,
    platformCounts: Map<String, Int> = emptyMap(),
    sectionTitle: String? = null,
    heatmapLabel: String? = null,
    tokens: UiSkinTokens = LocalUiSkinTokens.current,
    provider: UiSurfaceProvider = LocalUiSurfaceProvider.current,
) {
    val activeTokens = remember(tokens, provider, night, palette) {
        if (tokens.night == night && tokens.palette == palette) {
            tokens
        } else {
            provider.resolveTokens(night = night, palette = palette)
        }
    }
    val ink = activeTokens.colors.inkPrimary
    val inkMuted = activeTokens.colors.inkSecondary
    val rule = activeTokens.colors.divider

    // Keep reset countdowns fresh once per minute while Home ledger is visible
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(accountsByPlatform) {
        nowMs = System.currentTimeMillis()
        while (true) {
            delay(60_000L)
            nowMs = System.currentTimeMillis()
        }
    }

    val cardModifier = with(provider) {
        Modifier
            .fillMaxWidth()
            .cardSurface(tokens = activeTokens)
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Bottom,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "QUOTA LEDGER",
                    fontSize = 9.5.sp,
                    fontFamily = activeTokens.typography.metaFont,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.1.sp,
                    color = inkMuted,
                )
                Text(
                    text = sectionTitle ?: stringResource(R.string.home_section_platforms_quota),
                    fontSize = 17.sp,
                    fontFamily = activeTokens.typography.titleFont,
                    fontWeight = FontWeight.Bold,
                    color = ink,
                )
            }
            Box(
                modifier = with(provider) {
                    Modifier
                        .clip(activeTokens.shapes.chip)
                        .chipSurface(tokens = activeTokens, tint = activeTokens.colors.accent, selected = false)
                        .clickable(onClick = onOpenHeatmap)
                        .padding(horizontal = 9.dp, vertical = 4.dp)
                },
            ) {
                Text(
                    text = heatmapLabel ?: stringResource(R.string.home_heatmap_28d),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = activeTokens.colors.accent,
                )
            }
        }
        Column(modifier = cardModifier) {
            platforms.forEachIndexed { idx, p ->
                if (idx > 0) {
                    HorizontalDivider(
                        thickness = 0.75.dp,
                        color = rule,
                        modifier = Modifier.padding(horizontal = 12.dp)
                    )
                }
                val list = byPlatform[p].orEmpty()
                val accounts = accountsByPlatform[p].orEmpty()
                val primaryAccount = accounts.firstOrNull()
                val descriptor = LocalPlatformDescriptors.current[p]
                val runningCount = remember(list) { list.count { it.status in activeStates } }
                val displaySessionCount = maxOf(list.size, platformCounts[p] ?: 0)
                val sessionsCountText = stringResource(R.string.home_ledger_sessions_count, displaySessionCount)
                val snapshotLabelText = stringResource(R.string.home_quota_snapshot)
                val rowModel = remember(p, displaySessionCount, runningCount, accounts, nowMs, sessionsCountText, snapshotLabelText) {
                    JournalPlatformLedgerModels.buildPlatformRow(
                        platform = p,
                        sessionCount = displaySessionCount,
                        runningCount = runningCount,
                        account = primaryAccount,
                        nowMs = nowMs,
                        sessionsLabel = sessionsCountText,
                        snapshotLabel = snapshotLabelText
                    )
                }
                val hasQuotaReading = rowModel.pools.isNotEmpty() || primaryAccount?.billing?.amount != null
                val emptyStatus = remember(primaryAccount, hasQuotaReading, descriptor, list, online, loading) {
                    AccountQuotaCache.resolveHomeQuotaEmptyStatus(
                        primary = primaryAccount,
                        hasQuotaReading = hasQuotaReading,
                        descriptor = descriptor,
                        sessions = list,
                        online = online,
                        loading = loading,
                    )
                }
                val emptyStatusText = localizedHomeQuotaEmptyStatus(emptyStatus)
                val quotaObserved = remember(primaryAccount?.observedAt, hasQuotaReading) {
                    AccountQuotaCache.resolveQuotaObservedAt(primaryAccount, hasQuotaReading)
                        .takeIf { it.isNotEmpty() }
                        ?.let { PocketModels.shortTime(it) }
                        .orEmpty()
                }
                val pColor = platformDisplayAccent(p, activeTokens)
                var origin by remember { mutableStateOf(Offset.Zero) }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .onGloballyPositioned { origin = it.boundsInRoot().topLeft }
                        .pointerInput(p, list.size) {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                var held = false
                                var moved = false
                                val longPressMs = viewConfiguration.longPressTimeoutMillis
                                val startTime = System.currentTimeMillis()
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                    if (!change.pressed) {
                                        if (held) onRelease() else if (!moved) onOpenPlatform(p)
                                        break
                                    }
                                    val dist = (change.position - down.position).getDistance()
                                    if (!held && dist > viewConfiguration.touchSlop) {
                                        moved = true
                                        break
                                    }
                                    if (!held && System.currentTimeMillis() - startTime >= longPressMs) {
                                        held = true
                                        onHold(p)
                                    }
                                    if (held) {
                                        onMove(origin + change.position)
                                    }
                                }
                                if (held) onCancel()
                            }
                        }
                        .padding(horizontal = 13.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(9.dp)
                ) {
                    JournalPlatformHeaderRow(
                        model = rowModel,
                        nowMs = nowMs,
                        pColor = pColor,
                        runningTint = activeTokens.colors.sealAccent,
                        ink = ink,
                        inkMuted = inkMuted,
                        night = night,
                        quotaObserved = quotaObserved,
                        emptyStatusText = emptyStatusText,
                    )

                    when (rowModel.layoutMode) {
                        JournalLedgerLayoutMode.NO_QUOTA -> Unit
                        JournalLedgerLayoutMode.SINGLE_POOL_SINGLE_WINDOW -> {
                            JournalSinglePoolSingleWindowBody(
                                pool = rowModel.pools.first(),
                                nowMs = nowMs,
                                tokens = activeTokens,
                                ink = ink,
                                inkMuted = inkMuted,
                                night = night
                            )
                        }
                        JournalLedgerLayoutMode.SINGLE_POOL_DUAL_WINDOW -> {
                            JournalSinglePoolDualWindowBody(
                                pool = rowModel.pools.first(),
                                nowMs = nowMs,
                                tokens = activeTokens,
                                ink = ink,
                                inkMuted = inkMuted,
                                night = night
                            )
                        }
                        JournalLedgerLayoutMode.MULTI_POOL_GRID -> {
                            JournalMultiPoolLedgerGrid(
                                pools = rowModel.pools,
                                nowMs = nowMs,
                                tokens = activeTokens,
                                ink = ink,
                                inkMuted = inkMuted,
                                rule = rule,
                                night = night
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun JournalPlatformHeaderRow(
    model: JournalPlatformLedgerRowModel,
    nowMs: Long,
    pColor: Color,
    runningTint: Color,
    ink: Color,
    inkMuted: Color,
    night: Boolean,
    quotaObserved: String = "",
    emptyStatusText: String = "",
) {
    val tabularMono = remember { TextStyle(fontFamily = FontFamily.Monospace, fontFeatureSettings = "tnum") }
    val snapshotLabel = stringResource(R.string.home_quota_snapshot)
    val rawLocalizedBadge = if (model.account != null) {
        localizedCompactAccountBadge(model.account)
    } else {
        model.accountBadge
    }
    val subtitleBadge = when {
        model.layoutMode == JournalLedgerLayoutMode.NO_QUOTA && emptyStatusText.isNotBlank() -> emptyStatusText
        else -> rawLocalizedBadge.takeIf {
            it.isNotBlank() && !(model.stale && (it == snapshotLabel || it == "快照") && model.layoutMode == JournalLedgerLayoutMode.MULTI_POOL_GRID)
        }
    }
    val sessionsCountLabel = stringResource(R.string.home_ledger_sessions_count, model.sessionCount)
    val localizedSubtitle = if (subtitleBadge != null) {
        "$sessionsCountLabel · $subtitleBadge"
    } else {
        sessionsCountLabel
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(9.dp)
    ) {
        PocketRoleTile(model.platform, 24.dp, night)
        Column(modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = localizedPlatformName(model.platform),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    color = ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (model.runningCount > 0) {
                    Text(
                        text = stringResource(R.string.home_ledger_running_count, model.runningCount),
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = runningTint,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
            Text(
                text = localizedSubtitle,
                fontSize = 11.sp,
                color = inkMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        when (model.layoutMode) {
            JournalLedgerLayoutMode.SINGLE_POOL_SINGLE_WINDOW -> {
                val primary = model.pools.first().primary
                val pctColor = if (primary.severity == JournalQuotaSeverity.NORMAL) {
                    pColor
                } else {
                    JournalPlatformLedgerModels.windowColor(primary, night = night)
                }
                val countdownVerbose = localizedQuotaResetHint(primary.resetsAtSec, primary.remainingPct, nowMs, verbose = true)
                val rightSub = when {
                    model.stale && quotaObserved.isNotEmpty() ->
                        stringResource(R.string.home_quota_label_snapshot_at, primary.label, quotaObserved)
                    model.stale -> stringResource(R.string.home_quota_label_snapshot, primary.label)
                    countdownVerbose.isNotEmpty() -> "${primary.label} · $countdownVerbose"
                    else -> stringResource(R.string.home_quota_remaining_label, primary.label)
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = "${primary.roundedPct}%",
                        style = tabularMono,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        color = pctColor,
                        maxLines = 1,
                        softWrap = false
                    )
                    Text(
                        text = rightSub,
                        style = tabularMono,
                        fontSize = 9.5.sp,
                        color = if (model.stale) {
                            JournalPlatformLedgerModels.railColor(JournalQuotaSeverity.STALE, isSecondary = false, night = night)
                        } else {
                            inkMuted
                        },
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            JournalLedgerLayoutMode.SINGLE_POOL_DUAL_WINDOW -> {
                val pool = model.pools.first()
                val primary = pool.primary
                val secondary = pool.secondary
                val pctColor = if (primary.severity == JournalQuotaSeverity.NORMAL) {
                    pColor
                } else {
                    JournalPlatformLedgerModels.windowColor(primary, night = night)
                }
                val sub = when {
                    model.stale && quotaObserved.isNotEmpty() ->
                        stringResource(R.string.home_quota_label_snapshot_at, primary.label, quotaObserved)
                    model.stale -> stringResource(R.string.home_quota_label_snapshot, primary.label)
                    secondary != null -> "${primary.label} · ${secondary.label} ${secondary.roundedPct}%"
                    else -> stringResource(R.string.home_quota_remaining_label, primary.label)
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = "${primary.roundedPct}%",
                        style = tabularMono,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        color = pctColor,
                        maxLines = 1,
                        softWrap = false
                    )
                    Text(
                        text = sub,
                        style = tabularMono,
                        fontSize = 9.5.sp,
                        color = if (model.stale) {
                            JournalPlatformLedgerModels.railColor(JournalQuotaSeverity.STALE, isSecondary = false, night = night)
                        } else {
                            inkMuted
                        },
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            JournalLedgerLayoutMode.MULTI_POOL_GRID -> {
                if (model.hasStaleTrailingBadge) {
                    val staleColor = JournalPlatformLedgerModels.railColor(
                        JournalQuotaSeverity.STALE,
                        isSecondary = false,
                        night = night
                    )
                    Text(
                        text = if (quotaObserved.isNotEmpty()) "$snapshotLabel $quotaObserved ›" else "$snapshotLabel ›",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = staleColor,
                        maxLines = 1,
                        softWrap = false
                    )
                } else {
                    Text(
                        text = stringResource(R.string.home_ledger_browse),
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = inkMuted,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
            JournalLedgerLayoutMode.NO_QUOTA -> {
                Text(
                    text = stringResource(R.string.home_ledger_browse),
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = inkMuted,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
    }
}

@Composable
private fun JournalSinglePoolSingleWindowBody(
    pool: JournalPoolProjection,
    nowMs: Long,
    tokens: UiSkinTokens,
    ink: Color,
    inkMuted: Color,
    night: Boolean
) {
    val primary = pool.primary
    val primaryColor = JournalPlatformLedgerModels.windowColor(primary, night = night)
    val tabularMono = remember { TextStyle(fontFamily = FontFamily.Monospace, fontFeatureSettings = "tnum") }
    val countdownVerbose = localizedQuotaResetHint(primary.resetsAtSec, primary.remainingPct, nowMs, verbose = true)

    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
        JournalDualRailProgressBar(
            primaryFraction = primary.fillFraction,
            primaryColor = primaryColor,
            secondaryFraction = null,
            secondaryColor = null,
            night = night,
            tokens = tokens,
            modifier = Modifier.fillMaxWidth()
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(JournalQuotaBarSpec.LEGEND_DOT_DP.dp)
                    .clip(CircleShape)
                    .background(primaryColor)
            )
            Text(
                text = stringResource(R.string.home_quota_remaining_pct, primary.label, primary.roundedPct),
                style = tabularMono,
                fontSize = 10.sp,
                fontWeight = FontWeight.Medium,
                color = ink,
                maxLines = 1,
                softWrap = false
            )
            if (countdownVerbose.isNotEmpty()) {
                Text(
                    text = countdownVerbose,
                    style = tabularMono,
                    fontSize = 9.5.sp,
                    color = inkMuted,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.End,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun JournalSinglePoolDualWindowBody(
    pool: JournalPoolProjection,
    nowMs: Long,
    tokens: UiSkinTokens,
    ink: Color,
    inkMuted: Color,
    night: Boolean
) {
    val primary = pool.primary
    val secondary = pool.secondary ?: return
    val primaryColor = JournalPlatformLedgerModels.windowColor(primary, night = night)
    val secondaryColor = JournalPlatformLedgerModels.windowColor(secondary, night = night)
    val tabularMono = remember { TextStyle(fontFamily = FontFamily.Monospace, fontFeatureSettings = "tnum") }
    val primaryCountdown = localizedQuotaResetHint(primary.resetsAtSec, primary.remainingPct, nowMs, verbose = false)
    val secondaryCountdown = localizedQuotaResetHint(secondary.resetsAtSec, secondary.remainingPct, nowMs, verbose = false)

    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
        JournalDualRailProgressBar(
            primaryFraction = primary.fillFraction,
            primaryColor = primaryColor,
            secondaryFraction = secondary.fillFraction,
            secondaryColor = secondaryColor,
            night = night,
            tokens = tokens,
            modifier = Modifier.fillMaxWidth()
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(JournalQuotaBarSpec.LEGEND_DOT_DP.dp)
                        .clip(CircleShape)
                        .background(primaryColor)
                )
                Text(
                    text = stringResource(R.string.home_quota_remaining_pct, primary.label, primary.roundedPct),
                    style = tabularMono,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    color = ink,
                    maxLines = 1,
                    softWrap = false
                )
                if (primaryCountdown.isNotEmpty()) {
                    Text(
                        text = "· $primaryCountdown",
                        style = tabularMono,
                        fontSize = 9.5.sp,
                        color = inkMuted,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(JournalQuotaBarSpec.LEGEND_DOT_DP.dp)
                        .clip(CircleShape)
                        .background(secondaryColor)
                )
                Text(
                    text = stringResource(R.string.home_quota_remaining_pct, secondary.label, secondary.roundedPct),
                    style = tabularMono,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    color = ink,
                    maxLines = 1,
                    softWrap = false
                )
                if (secondaryCountdown.isNotEmpty()) {
                    Text(
                        text = "· $secondaryCountdown",
                        style = tabularMono,
                        fontSize = 9.5.sp,
                        color = inkMuted,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun JournalMultiPoolLedgerGrid(
    pools: List<JournalPoolProjection>,
    nowMs: Long,
    tokens: UiSkinTokens,
    ink: Color,
    inkMuted: Color,
    rule: Color,
    night: Boolean
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        pools.chunked(2).forEachIndexed { rowIdx, pair ->
            if (rowIdx > 0) {
                HorizontalDivider(
                    thickness = 0.6.dp,
                    color = rule.copy(alpha = 0.72f)
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Max),
                verticalAlignment = Alignment.Top
            ) {
                JournalPoolLedgerCell(
                    pool = pair[0],
                    nowMs = nowMs,
                    tokens = tokens,
                    ink = ink,
                    inkMuted = inkMuted,
                    night = night,
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 9.dp)
                )
                Box(
                    modifier = Modifier
                        .width(0.75.dp)
                        .fillMaxHeight()
                        .background(rule)
                )
                if (pair.size > 1) {
                    JournalPoolLedgerCell(
                        pool = pair[1],
                        nowMs = nowMs,
                        tokens = tokens,
                        ink = ink,
                        inkMuted = inkMuted,
                        night = night,
                        modifier = Modifier
                            .weight(1f)
                            .padding(start = 9.dp)
                    )
                } else {
                    Spacer(
                        modifier = Modifier
                            .weight(1f)
                            .padding(start = 9.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun JournalPoolLedgerCell(
    pool: JournalPoolProjection,
    nowMs: Long,
    tokens: UiSkinTokens,
    ink: Color,
    inkMuted: Color,
    night: Boolean,
    modifier: Modifier = Modifier
) {
    val primaryColor = JournalPlatformLedgerModels.windowColor(pool.primary, night = night)
    val secondaryColor = pool.secondary?.let {
        JournalPlatformLedgerModels.windowColor(it, night = night)
    }

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(6.5.dp)
    ) {
        if (pool.title.isNotBlank()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = pool.title,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = stringResource(R.string.home_quota_remaining_caption),
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Medium,
                    color = inkMuted,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
        JournalDualRailProgressBar(
            primaryFraction = pool.primary.fillFraction,
            primaryColor = primaryColor,
            secondaryFraction = pool.secondary?.fillFraction,
            secondaryColor = secondaryColor,
            night = night,
            tokens = tokens,
            modifier = Modifier.fillMaxWidth()
        )
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            JournalPoolLegendLine(
                window = pool.primary,
                nowMs = nowMs,
                dotColor = primaryColor,
                ink = ink,
                inkMuted = inkMuted,
                night = night
            )
            pool.secondary?.let { sec ->
                if (secondaryColor != null) {
                    JournalPoolLegendLine(
                        window = sec,
                        nowMs = nowMs,
                        dotColor = secondaryColor,
                        ink = ink,
                        inkMuted = inkMuted,
                        night = night
                    )
                }
            }
        }
    }
}

@Composable
private fun JournalPoolLegendLine(
    window: JournalWindowProjection,
    nowMs: Long,
    dotColor: Color,
    ink: Color,
    inkMuted: Color,
    night: Boolean
) {
    val tabularMono = remember { TextStyle(fontFamily = FontFamily.Monospace, fontFeatureSettings = "tnum") }
    val pctColor = if (window.severity == JournalQuotaSeverity.NORMAL) {
        ink
    } else {
        JournalPlatformLedgerModels.windowColor(window, night = night)
    }
    val countdownCompact = localizedQuotaResetHint(window.resetsAtSec, window.remainingPct, nowMs, verbose = false)

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Box(
            modifier = Modifier
                .size(JournalQuotaBarSpec.GRID_LEGEND_DOT_DP.dp)
                .clip(CircleShape)
                .background(dotColor)
        )
        Text(
            text = window.label,
            style = tabularMono,
            fontSize = 10.sp,
            fontWeight = FontWeight.Medium,
            color = inkMuted,
            maxLines = 1,
            softWrap = false
        )
        Text(
            text = stringResource(R.string.home_quota_remaining_short, window.roundedPct),
            style = tabularMono,
            fontSize = 10.5.sp,
            fontWeight = FontWeight.Bold,
            color = pctColor,
            maxLines = 1,
            softWrap = false
        )
        if (countdownCompact.isNotEmpty()) {
            Spacer(Modifier.weight(1f))
            Text(
                text = countdownCompact,
                style = tabularMono,
                fontSize = 9.5.sp,
                color = inkMuted,
                maxLines = 1,
                softWrap = false,
                textAlign = TextAlign.End
            )
        }
    }
}

/**
 * Paper Journal Tactile Dual-Rail Progress Bar:
 * - Dual-window (`5h` + `7d`): splits a substantial `12.dp` rounded slot (`4.dp` radius) into two
 *   balanced independent rails (top `5.dp` fresh light grass green = 5h, bottom `5.dp` crisp cobalt blue = 7d,
 *   both hot-configurable via [UiRemoteConfig]) separated by a crisp `2.dp` paper-tone hairline so the
 *   two colors read clearly without visual bleeding.
 * - Single-window: renders a solid `9.dp` archival scale bar (`4.dp` radius) with no empty second rail.
 */
@Composable
private fun JournalDualRailProgressBar(
    primaryFraction: Float,
    primaryColor: Color,
    secondaryFraction: Float?,
    secondaryColor: Color?,
    night: Boolean,
    tokens: UiSkinTokens,
    modifier: Modifier = Modifier
) {
    val dual = secondaryFraction != null && secondaryColor != null
    val track = if (night) tokens.colors.insetBg else Color(0xFFE4D8C1)
    val border = tokens.colors.divider.copy(alpha = if (night) 0.55f else 0.45f)
    val separator = tokens.colors.cardBg
    val shape = RoundedCornerShape(JournalQuotaBarSpec.CORNER_RADIUS_DP.dp)
    val totalHeight = if (dual) {
        JournalQuotaBarSpec.DUAL_TOTAL_HEIGHT_DP.dp
    } else {
        JournalQuotaBarSpec.SINGLE_TOTAL_HEIGHT_DP.dp
    }

    Box(
        modifier = modifier
            .height(totalHeight)
            .clip(shape)
            .background(track)
            .border(JournalQuotaBarSpec.BORDER_WIDTH_DP.dp, border, shape)
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val innerW = size.width.coerceAtLeast(0f)
            val innerH = size.height.coerceAtLeast(0f)
            val minVisibleW = 3.dp.toPx().coerceAtMost(innerW)

            if (secondaryFraction == null || secondaryColor == null) {
                val p = primaryFraction.coerceIn(0f, 1f)
                if (p > 0f && innerW > 0f) {
                    val w = (innerW * p).coerceAtLeast(minVisibleW)
                    drawRect(
                        color = primaryColor,
                        topLeft = Offset.Zero,
                        size = Size(w, innerH)
                    )
                }
            } else {
                val sepH = JournalQuotaBarSpec.DUAL_GAP_DP.dp.toPx().coerceAtMost(innerH * 0.25f)
                val usableH = (innerH - sepH).coerceAtLeast(2f)
                val topWeight = JournalQuotaBarSpec.DUAL_TOP_RAIL_DP /
                    (JournalQuotaBarSpec.DUAL_TOP_RAIL_DP + JournalQuotaBarSpec.DUAL_BOTTOM_RAIL_DP)
                val topH = usableH * topWeight
                val botH = usableH - topH

                val p = primaryFraction.coerceIn(0f, 1f)
                if (p > 0f && innerW > 0f) {
                    val w = (innerW * p).coerceAtLeast(minVisibleW)
                    drawRect(
                        color = primaryColor,
                        topLeft = Offset.Zero,
                        size = Size(w, topH)
                    )
                }

                // Crisp 2dp paper-surface divider separating the 5h and 7d rails
                drawRect(
                    color = separator,
                    topLeft = Offset(0f, topH),
                    size = Size(innerW, sepH)
                )

                val s = secondaryFraction.coerceIn(0f, 1f)
                if (s > 0f && innerW > 0f) {
                    val w = (innerW * s).coerceAtLeast(minVisibleW)
                    drawRect(
                        color = secondaryColor,
                        topLeft = Offset(0f, topH + sepH),
                        size = Size(w, botH)
                    )
                }
            }
        }
    }
}
