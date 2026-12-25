package com.lumi.agentpocket

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import java.util.Locale
import kotlinx.coroutines.delay

/**
 * Adaptive Liquid Glass Bento Platform & Quota Widget:
 * - Multi-pool platforms (e.g. Antigravity: Gemini + Claude) span full width with side-by-side
 *   Concentric Dual-Ring gauges (Outer = 5h, Inner = 7d) + exact % and independent reset countdowns
 * - Single-pool / activity platforms (e.g. Codex and extension platforms) pair cleanly into equal-height 2-column tiles
 * - Zero truncation of platform names or reset times, zero compact/detail toggle needed
 */
@Composable
internal fun PlatformQuotaGridTile(
    platform: String,
    sessions: List<SessionProjection>,
    accounts: List<WorkbenchModels.AccountQuotaOverview>,
    night: Boolean,
    palette: String,
    wideMode: Boolean = false,
    online: Boolean = true,
    loading: Boolean = false,
    sessionCountOverride: Int? = null,
    onOpen: () -> Unit,
    onQuick: () -> Unit,
    onHold: () -> Unit,
    onMove: (Offset) -> Unit,
    onRelease: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
    compactHeroMode: Boolean = !wideMode,
) {
    val tokens = rememberUiSkinTokens(night, palette)
    val skinTokens = tokens
    val surfaceProvider = LocalUiSurfaceProvider.current
    val inkMain = skinTokens.colors.inkPrimary
    val inkSub = skinTokens.colors.inkSecondary
    val accent = skinTokens.colors.accent
    val glassEdge = skinTokens.colors.divider
    val runningAccent = skinTokens.colors.runningAccent
    val latest = sessions.firstOrNull()
    val displaySessionCount = maxOf(sessions.size, sessionCountOverride ?: 0)
    val primary = accounts.firstOrNull()
    val activeCount = remember(sessions) { sessions.count { it.status in activeStates } }
    val hasActive = activeCount > 0
    val stale = primary?.status == WorkbenchModels.ObservationStatus.STALE
    val badgeLabel = localizedQuotaAccountBadge(primary)
    val poolGauges = remember(primary) { extractPlatformPoolGauges(primary) }
    val heroBars = remember(poolGauges) { extractHeroQuotaBars(poolGauges) }
    val billing = primary?.billing
    val hasQuotaReading = poolGauges.isNotEmpty() || billing?.amount != null
    val descriptor = LocalPlatformDescriptors.current[platform]
    val emptyStatus = remember(primary, hasQuotaReading, descriptor, sessions, online, loading) {
        AccountQuotaCache.resolveHomeQuotaEmptyStatus(
            primary = primary,
            hasQuotaReading = hasQuotaReading,
            descriptor = descriptor,
            sessions = sessions,
            online = online,
            loading = loading,
        )
    }
    val emptyStatusText = localizedHomeQuotaEmptyStatus(emptyStatus)
    val platformTint = platformDisplayAccent(platform, skinTokens)

    // Keep reset countdowns fresh once per minute while Home is visible
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(primary?.observedAt) {
        nowMs = System.currentTimeMillis()
        while (true) {
            delay(60_000L)
            nowMs = System.currentTimeMillis()
        }
    }

    var coordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var pressed by remember { mutableStateOf(false) }
    val pressedColor by animateColorAsState(
        if (pressed) accent.copy(alpha = if (night) 0.16f else 0.10f) else Color.Transparent,
        label = "platformTilePress"
    )
    val open by rememberUpdatedState(onOpen)
    val hold by rememberUpdatedState(onHold)
    val move by rememberUpdatedState(onMove)
    val release by rememberUpdatedState(onRelease)
    val cancel by rememberUpdatedState(onCancel)

    val openPlatformAction = stringResource(R.string.home_card_action_open_platform)
    val quickSessionAction = stringResource(R.string.home_card_action_quick_session)
    val quickGesture = if (latest == null) Modifier.clickable(onClick = onOpen) else Modifier
        .onGloballyPositioned { coordinates = it }
        .pointerInput(platform) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                pressed = true
                try {
                    val tapped = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                        var result: Boolean? = null
                        while (result == null) {
                            val event = awaitPointerEvent()
                            val pointer = event.changes.firstOrNull { it.id == down.id }
                            result = when {
                                pointer == null || pointer.isConsumed || event.changes.count { it.pressed } > 1 -> false
                                (pointer.position - down.position).getDistance() > viewConfiguration.touchSlop -> false
                                !pointer.pressed -> { pointer.consume(); true }
                                else -> null
                            }
                        }
                        result
                    }
                    if (tapped == true) open()
                    if (tapped != null) return@awaitEachGesture
                    hold()
                    var dragged = false
                    while (true) {
                        val event = awaitPointerEvent()
                        val pointer = event.changes.firstOrNull { it.id == down.id }
                        if (pointer == null || event.changes.count { it.pressed } > 1) {
                            cancel()
                            break
                        }
                        pointer.consume()
                        if (dragged || (pointer.position - down.position).getDistance() > viewConfiguration.touchSlop) {
                            dragged = true
                            coordinates?.takeIf { it.isAttached }?.let { move(it.localToRoot(pointer.position)) }
                        }
                        if (!pointer.pressed) {
                            release()
                            break
                        }
                    }
                } finally {
                    pressed = false
                }
            }
        }
        .semantics(mergeDescendants = true) {
            role = Role.Button
            onClick(openPlatformAction) { onOpen(); true }
            onLongClick(quickSessionAction) { onQuick(); true }
        }

    val sessionUpdated = remember(latest?.updatedAt) { latest?.updatedAt?.let { PocketModels.shortTime(it) }.orEmpty() }
    val quotaObserved = remember(primary?.observedAt, hasQuotaReading) {
        AccountQuotaCache.resolveQuotaObservedAt(primary, hasQuotaReading)
            .takeIf { it.isNotEmpty() }
            ?.let { PocketModels.shortTime(it) }
            .orEmpty()
    }
    val footerText = when {
        activeCount > 0 && stale && hasQuotaReading && quotaObserved.isNotEmpty() ->
            stringResource(R.string.home_card_quota_snapshot_running, activeCount, quotaObserved)
        activeCount > 0 -> stringResource(R.string.home_card_active_running_count, activeCount)
        stale && hasQuotaReading -> if (quotaObserved.isNotEmpty()) {
            stringResource(R.string.home_card_quota_snapshot_at, quotaObserved)
        } else {
            stringResource(R.string.home_card_quota_snapshot)
        }
        poolGauges.isNotEmpty() && badgeLabel.isNotEmpty() && billing?.amount == null -> {
            val displayTime = quotaObserved.ifEmpty { sessionUpdated }
            if (displayTime.isNotEmpty()) "$badgeLabel · $displayTime" else badgeLabel
        }
        poolGauges.isNotEmpty() && quotaObserved.isNotEmpty() ->
            stringResource(R.string.home_card_quota_updated_at, quotaObserved)
        sessionUpdated.isNotEmpty() -> stringResource(R.string.home_card_last_updated, sessionUpdated)
        else -> stringResource(R.string.home_card_tap_to_open)
    }

    val allowLumen = !LocalReduceMotion.current
    val cardMod = modifier
        .then(if (wideMode) Modifier.fillMaxWidth() else Modifier.heightIn(min = 128.dp))
        .let { mod ->
            with(surfaceProvider) {
                mod.cardSurface(
                    tokens = skinTokens,
                    elevated = false,
                    accentEdge = if (hasActive) platformTint else null,
                )
            }
        }
        .then(
            if (skinTokens.capabilities.floatingChrome) {
                Modifier.glassTouchLumen(
                    shape = skinTokens.shapes.card,
                    night = night,
                    accent = platformTint,
                    enabled = allowLumen,
                )
            } else {
                Modifier
            }
        )
    Box(modifier = cardMod) {
        Column(
            modifier = Modifier
                .then(if (wideMode) Modifier.fillMaxWidth() else Modifier.fillMaxSize().heightIn(min = 128.dp))
                .background(pressedColor)
                .then(quickGesture)
                .padding(horizontal = 12.dp, vertical = 11.dp),
            verticalArrangement = if (wideMode) Arrangement.spacedBy(9.dp) else Arrangement.SpaceBetween
        ) {
            // Top Row: Platform Icon + Full Untruncated Name + Active Badge or Session Count
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Box {
                    PocketRoleTile(platform, if (compactHeroMode) 22.dp else 26.dp, night)
                    if (hasActive) {
                        Box(
                            Modifier
                                .align(Alignment.BottomEnd)
                                .size(6.5.dp)
                                .clip(CircleShape)
                                .background(runningAccent)
                                .border(1.1.dp, skinTokens.colors.cardBg, CircleShape)
                        )
                    }
                }
                Text(
                    text = localizedPlatformName(platform),
                    fontSize = 13.5.sp,
                    fontFamily = skinTokens.typography.titleFont,
                    fontWeight = FontWeight.Bold,
                    color = inkMain,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = if (wideMode) Modifier else Modifier.weight(1f)
                )
                if (wideMode) {
                    val wideBadge = when {
                        activeCount > 0 -> stringResource(R.string.home_card_wide_running_count, activeCount)
                        stale && hasQuotaReading && quotaObserved.isNotEmpty() ->
                            stringResource(R.string.home_card_quota_snapshot_at, quotaObserved)
                        stale && hasQuotaReading -> stringResource(R.string.home_quota_snapshot)
                        badgeLabel.isNotEmpty() -> badgeLabel
                        else -> ""
                    }
                    if (wideBadge.isNotEmpty()) {
                        val badgeTone = when {
                            activeCount > 0 -> runningAccent
                            stale -> skinTokens.colors.warn
                            else -> accent
                        }
                        Box(
                            modifier = with(surfaceProvider) {
                                Modifier.tintedBadgeSurface(
                                    tokens = skinTokens,
                                    tone = badgeTone,
                                    selected = false,
                                    shape = skinTokens.shapes.badge,
                                )
                            }
                        ) {
                            Text(
                                text = wideBadge,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = badgeTone,
                                maxLines = 1,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 1.5.dp)
                            )
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    Text(
                        text = if (displaySessionCount == 1) {
                            stringResource(R.string.home_card_sessions_count_one)
                        } else {
                            stringResource(R.string.home_card_sessions_count, displaySessionCount)
                        },
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        color = inkSub,
                        maxLines = 1,
                        softWrap = false
                    )
                    Chevron(inkSub)
                } else if (compactHeroMode && hasActive) {
                    Box(
                        modifier = with(surfaceProvider) {
                            Modifier.tintedBadgeSurface(
                                tokens = skinTokens,
                                tone = runningAccent,
                                selected = false,
                                shape = skinTokens.shapes.chip,
                            )
                        },
                    ) {
                        Text(
                            text = stringResource(R.string.home_platform_active_badge, activeCount),
                            fontSize = 10.sp,
                            fontFamily = skinTokens.typography.metaFont,
                            fontWeight = FontWeight.Bold,
                            color = runningAccent,
                            style = TabularNumStyle,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                } else {
                    Text(
                        text = "$displaySessionCount",
                        fontSize = 12.sp,
                        fontFamily = skinTokens.typography.metaFont,
                        fontWeight = FontWeight.SemiBold,
                        color = inkSub,
                        style = TabularNumStyle,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }

            // Center Hero Body
            if (compactHeroMode && heroBars.isNotEmpty()) {
                HeroQuotaBarsContent(
                    bars = heroBars,
                    stale = stale,
                    night = night,
                    inkMain = inkMain,
                    inkSub = inkSub,
                    modifier = Modifier.padding(vertical = 6.dp),
                )
            } else if (wideMode && poolGauges.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    poolGauges.chunked(2).forEach { pair ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(IntrinsicSize.Max),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            pair.forEach { gauge ->
                                PoolDualGaugeTile(
                                    gauge = gauge,
                                    showPoolHeader = poolGauges.size > 1 && gauge.displayName.isNotBlank(),
                                    stale = stale,
                                    night = night,
                                    nowMs = nowMs,
                                    inkMain = inkMain,
                                    inkSub = inkSub,
                                    glassEdge = glassEdge,
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxHeight()
                                )
                            }
                            if (pair.size == 1) {
                                Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                }
            } else if (poolGauges.size == 1) {
                val gauge = poolGauges[0]
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 6.dp),
                    contentAlignment = Alignment.CenterStart
                ) {
                    DualWindowGaugeContent(
                        gauge = gauge,
                        stale = stale,
                        night = night,
                        nowMs = nowMs,
                        inkMain = inkMain,
                        inkSub = inkSub,
                        ringDiameter = if (gauge.secondary != null) {
                            HomeQuotaRingMetrics.COMPACT_DUAL_RING_DIAMETER_DP.dp
                        } else {
                            HomeQuotaRingMetrics.COMPACT_SINGLE_RING_DIAMETER_DP.dp
                        }
                    )
                }
            } else if (billing?.amount != null) {
                val amtText = WorkbenchModels.formatNumberClean(billing.amount)
                val cur = localizedBillingUnit(billing.currency.orEmpty())
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.Bottom,
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Text(
                            text = amtText,
                            fontSize = 22.sp,
                            fontWeight = FontWeight.Bold,
                            color = inkMain,
                            maxLines = 1
                        )
                        if (cur.isNotEmpty()) {
                            Text(
                                text = cur,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                color = inkSub,
                                modifier = Modifier.padding(bottom = 3.dp)
                            )
                        }
                    }
                    val planHint = localizedQuotaPlanType(primary.plan?.type?.takeIf { it.isNotBlank() }.orEmpty())
                    val sub = if (planHint.isNotEmpty()) {
                        stringResource(R.string.home_card_today_activity_plan, planHint)
                    } else {
                        stringResource(R.string.home_card_today_activity)
                    }
                    Text(
                        text = sub,
                        fontSize = 10.5.sp,
                        color = inkSub,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = if (displaySessionCount == 1) {
                            stringResource(R.string.home_card_sessions_hero_one)
                        } else {
                            stringResource(R.string.home_card_sessions_hero, displaySessionCount)
                        },
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = inkMain,
                        maxLines = 1
                    )
                    if (emptyStatusText.isNotEmpty()) {
                        val statusColor = when (emptyStatus) {
                            HomeQuotaEmptyStatus.SIGNED_OUT,
                            HomeQuotaEmptyStatus.OFFLINE_NO_CACHE -> skinTokens.colors.warn
                            else -> inkSub
                        }
                        Text(
                            text = emptyStatusText,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = statusColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    } else if (descriptor?.browserBridgeSupported == true) {
                        val bridgeConnected = descriptor.browserBridgeConnected
                        val bridgeLabel = stringResource(
                            when {
                                bridgeConnected -> R.string.home_browser_bridge_connected
                                descriptor.browserBridgeConfigured -> R.string.home_browser_bridge_disconnected
                                else -> R.string.home_browser_bridge_not_configured
                            }
                        )
                        val bridgeColor = if (bridgeConnected) skinTokens.colors.connectedAccent else skinTokens.colors.warn
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Box(
                                Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(bridgeColor)
                            )
                            Text(
                                text = bridgeLabel,
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.Medium,
                                color = bridgeColor,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    } else if (badgeLabel.isNotEmpty()) {
                        Text(
                            text = badgeLabel,
                            fontSize = 10.5.sp,
                            color = inkSub,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            // Bottom Calm Footer (shown on compact tiles; wide tiles carry status in header)
            if (compactHeroMode && !wideMode) {
                val earliestResetMs = remember(heroBars, nowMs) {
                    resolveEarliestHeroResetAtMs(heroBars, nowMs)
                }
                val compactCountdown = remember(earliestResetMs, nowMs) {
                    formatCompactQuotaResetCountdown(earliestResetMs, nowMs)
                }
                val resetText = compactCountdown?.let {
                    stringResource(R.string.home_platform_reset_compact, it)
                }.orEmpty()
                val sessionsLabel = if (displaySessionCount == 1) {
                    stringResource(R.string.home_card_sessions_count_one)
                } else {
                    stringResource(R.string.home_card_sessions_count, displaySessionCount)
                }
                val leftFooter = when {
                    stale && hasQuotaReading -> stringResource(R.string.home_quota_snapshot)
                    resetText.isNotEmpty() -> resetText
                    hasActive -> sessionsLabel
                    badgeLabel.isNotEmpty() -> badgeLabel
                    else -> ""
                }
                val rightFooter = when {
                    badgeLabel.isNotEmpty() && badgeLabel != leftFooter && !hasActive -> badgeLabel
                    hasActive && leftFooter != sessionsLabel -> sessionsLabel
                    else -> ""
                }
                val leftColor = when {
                    stale && hasQuotaReading -> skinTokens.colors.warn
                    else -> inkSub.copy(alpha = 0.84f)
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = leftFooter,
                        fontSize = 10.5.sp,
                        fontFamily = skinTokens.typography.metaFont,
                        fontWeight = if (stale && hasQuotaReading) FontWeight.SemiBold else FontWeight.Normal,
                        color = leftColor,
                        style = TabularNumStyle,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (rightFooter.isNotEmpty()) {
                        Text(
                            text = rightFooter,
                            fontSize = 10.5.sp,
                            fontFamily = skinTokens.typography.metaFont,
                            fontWeight = FontWeight.Medium,
                            color = inkSub.copy(alpha = 0.84f),
                            style = TabularNumStyle,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                    Chevron(inkSub.copy(alpha = 0.65f))
                }
            } else if (!wideMode) {
                val footerColor = when {
                    activeCount > 0 -> runningAccent
                    stale && hasQuotaReading -> skinTokens.colors.warn
                    else -> inkSub.copy(alpha = 0.82f)
                }
                Text(
                    text = footerText,
                    fontSize = 10.5.sp,
                    fontWeight = if (activeCount > 0 || (stale && hasQuotaReading)) FontWeight.SemiBold else FontWeight.Normal,
                    color = footerColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

internal enum class NormalizedQuotaPlanKind {
    UNLIMITED,
    AI_PLAN
}

internal fun normalizeQuotaPlanKind(raw: String): NormalizedQuotaPlanKind? {
    val compact = raw.trim().replace(" ", "")
    return when (compact) {
        "不限", "不限次", "无限" -> NormalizedQuotaPlanKind.UNLIMITED
        "AI套餐", "AI订阅" -> NormalizedQuotaPlanKind.AI_PLAN
        else -> null
    }
}

@Composable
internal fun localizedQuotaPlanType(raw: String): String = when (normalizeQuotaPlanKind(raw)) {
    NormalizedQuotaPlanKind.UNLIMITED -> stringResource(R.string.home_card_plan_unlimited)
    NormalizedQuotaPlanKind.AI_PLAN -> stringResource(R.string.home_card_plan_ai)
    null -> raw.trim()
}

@Composable
internal fun localizedBillingUnit(raw: String): String = when (raw.trim()) {
    "条" -> stringResource(R.string.home_card_unit_msgs)
    "次" -> stringResource(R.string.home_card_unit_calls)
    else -> raw.trim()
}

@Composable
internal fun localizedBillingPeriod(raw: String): String = when (raw.trim()) {
    "今日", "今天" -> stringResource(R.string.home_card_today_usage)
    "本月" -> stringResource(R.string.home_card_month_usage)
    else -> raw.trim()
}

@Composable
internal fun localizedHomeQuotaEmptyStatus(status: HomeQuotaEmptyStatus): String = when (status) {
    HomeQuotaEmptyStatus.NONE -> ""
    HomeQuotaEmptyStatus.SIGNED_OUT -> stringResource(R.string.home_card_quota_status_signed_out)
    HomeQuotaEmptyStatus.UNSUPPORTED -> stringResource(R.string.home_card_quota_status_unsupported)
    HomeQuotaEmptyStatus.OFFLINE_NO_CACHE -> stringResource(R.string.home_card_quota_status_offline_no_cache)
    HomeQuotaEmptyStatus.SYNCING -> stringResource(R.string.home_card_quota_status_syncing)
    HomeQuotaEmptyStatus.NO_READING_YET -> stringResource(R.string.home_card_quota_status_no_reading)
}

@Composable
internal fun localizedQuotaAccountBadge(account: WorkbenchModels.AccountQuotaOverview?): String {
    if (account == null) return ""
    if (account.isSignedOut ||
        account.status == WorkbenchModels.ObservationStatus.UNAVAILABLE ||
        account.status == WorkbenchModels.ObservationStatus.UNSUPPORTED
    ) return ""
    account.billing?.amount?.let { amt ->
        val amtText = WorkbenchModels.formatNumberClean(amt)
        val rawCur = account.billing.currency?.trim().orEmpty()
        return if (rawCur.isEmpty() || rawCur == "条") {
            stringResource(R.string.home_card_today_billing_count, amtText)
        } else {
            stringResource(R.string.home_card_today_billing_currency, amtText, localizedBillingUnit(rawCur))
        }
    }
    val plan = account.plan?.type?.trim().orEmpty()
    if (plan.isNotEmpty()) {
        return when (plan.lowercase(Locale.ROOT)) {
            "prolite" -> "Pro Lite"
            "pro" -> "Pro"
            "plus" -> "Plus"
            else -> localizedQuotaPlanType(plan)
        }
    }
    return if (account.status == WorkbenchModels.ObservationStatus.STALE) {
        stringResource(R.string.home_quota_snapshot)
    } else {
        ""
    }
}
