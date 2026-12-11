package com.lumi.agentpocket

import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.remember
import com.lumi.agentpocket.R
import com.lumi.agentpocket.core.port.HomeHeadlessPresenter
import com.lumi.agentpocket.core.port.HomeRecentGroupingKind
import java.util.Locale
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

internal val activeStates: Set<String> = HomeHeadlessPresenter.ACTIVE_SESSION_STATES

/**
 * Shared layout tokens & latency formatter for the Workbench top bar.
 * Preserves the commanding asymmetric hierarchy (40dp brand masthead vs 33dp orb buttons)
 * while keeping a fixed 44dp tabular latency slot to prevent horizontal jitter as RTT values fluctuate.
 */
internal object HomeHeaderMetrics {
    const val MASTHEAD_HEIGHT_DP = 40
    const val ORB_BUTTON_SIZE_DP = 33
    const val HEADER_STATUS_SLOT_WIDTH_DP = 44
    const val HEADER_TOP_PADDING_DP = 6
    const val HEADER_BOTTOM_PADDING_DP = 8
    const val HEADER_HORIZONTAL_PADDING_DP = 12

    const val HIGH_LATENCY_THRESHOLD_MS = 1_500L

    val mastheadHeight: Dp = MASTHEAD_HEIGHT_DP.dp
    val orbButtonSize: Dp = ORB_BUTTON_SIZE_DP.dp
    val statusSlotWidth: Dp = HEADER_STATUS_SLOT_WIDTH_DP.dp

    fun formatTinyStatus(
        fixtureScenario: WorkbenchModels.FixtureScenario,
        offline: Boolean,
        rttMs: Long,
        offlineDemoMode: Boolean = false
    ): String = when {
        offlineDemoMode || fixtureScenario != WorkbenchModels.FixtureScenario.LIVE -> "示例"
        offline -> "离线"
        rttMs <= 0L -> ""
        rttMs < 1_000L -> "${rttMs}ms"
        rttMs < 10_000L -> String.format(Locale.US, "%.1fs", rttMs / 1000.0)
        rttMs < 100_000L -> "${rttMs / 1000L}s"
        else -> "99+s"
    }

    @Composable
    fun localizedTinyStatus(
        fixtureScenario: WorkbenchModels.FixtureScenario,
        offline: Boolean,
        rttMs: Long,
        offlineDemoMode: Boolean = false
    ): String = when {
        offlineDemoMode || fixtureScenario != WorkbenchModels.FixtureScenario.LIVE -> stringResource(R.string.home_status_demo)
        offline -> stringResource(R.string.status_offline)
        rttMs <= 0L -> ""
        else -> formatTinyStatus(fixtureScenario, offline = false, rttMs = rttMs)
    }
}

internal enum class RecentGrouping(val description: String, @StringRes val labelRes: Int) {
    TIME("时间", R.string.home_group_time),
    PLATFORM("平台", R.string.home_group_platform),
    PROJECT("项目", R.string.home_group_project);

    fun toGroupingKind(): HomeRecentGroupingKind = when (this) {
        TIME -> HomeRecentGroupingKind.TIME
        PLATFORM -> HomeRecentGroupingKind.PLATFORM
        PROJECT -> HomeRecentGroupingKind.PROJECT
    }
}

@Suppress("UNUSED_PARAMETER")
@Composable
internal fun WorkbenchHomeHeader(
    fixtureScenario: WorkbenchModels.FixtureScenario,
    offline: Boolean,
    rttMs: Long,
    hasAvailableUpdate: Boolean,
    night: Boolean,
    palette: String,
    notificationsReady: Boolean = false,
    onOpenTelemetry: () -> Unit,
    onOpenCreateSession: () -> Unit,
    onToggleNotifications: () -> Unit = {},
    onToggleNight: () -> Unit,
    onOpenSettings: () -> Unit,
    onToggleSearch: () -> Unit = {},
    searchActive: Boolean = false,
    tokens: UiSkinTokens = rememberUiSkinTokens(night, palette),
    offlineDemoMode: Boolean = false
) {
    val provider = LocalUiSurfaceProvider.current
    val skinTokens = tokens
    val flatChrome = !skinTokens.capabilities.floatingChrome
    val inkMain = tokens.colors.inkPrimary
    val inkSub = tokens.colors.inkSecondary
    val accent = tokens.colors.accent
    val dotCol = when {
        offlineDemoMode || fixtureScenario != WorkbenchModels.FixtureScenario.LIVE -> accent
        offline -> skinTokens.colors.warn
        rttMs >= HomeHeaderMetrics.HIGH_LATENCY_THRESHOLD_MS -> skinTokens.colors.warn
        else -> skinTokens.colors.live
    }
    val tinyStatus = HomeHeaderMetrics.localizedTinyStatus(fixtureScenario, offline, rttMs, offlineDemoMode)
    val linkStatusDesc = stringResource(R.string.home_cd_link_status)
    val hostHub = LocalHostHubController.current
    val haptic = LocalHapticFeedback.current
    val activeHost = hostHub.index.activeEntry()
    val showHostSlot = hostHub.wired && (hostHub.index.hosts.size > 1 || activeHost.shortLabel.isNotBlank())
    val slotBadgeText = activeHost.displayShortBadge()
    val otherAttention = if (hostHub.wired) hostHub.index.otherHostsAttentionCount() else 0
    val otherPending = if (hostHub.wired) hostHub.index.otherHostsPendingCount() else 0
    val onMastheadClick: () -> Unit = {
        if (hostHub.wired) hostHub.onOpenDeviceHub() else onOpenTelemetry()
    }
    val onMastheadLongClick: (() -> Unit)? = if (hostHub.wired && hostHub.index.hosts.size >= 2) {
        {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            hostHub.onQuickSwitchHost()
        }
    } else null

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                start = HomeHeaderMetrics.HEADER_HORIZONTAL_PADDING_DP.dp,
                end = HomeHeaderMetrics.HEADER_HORIZONTAL_PADDING_DP.dp,
                top = HomeHeaderMetrics.HEADER_TOP_PADDING_DP.dp,
                bottom = HomeHeaderMetrics.HEADER_BOTTOM_PADDING_DP.dp
            ),
        verticalAlignment = Alignment.CenterVertically
    ) {
        MastheadIdentityWithHost(night, palette, Modifier.weight(1f)) {
            @OptIn(ExperimentalFoundationApi::class)
            val mastheadMod = with(provider) {
                Modifier
                    .height(HomeHeaderMetrics.mastheadHeight)
                    .floatingOverlaySurface(
                        tokens = skinTokens,
                        tint = Color.Unspecified,
                        shape = skinTokens.shapes.chip
                    )
            }
                .clip(skinTokens.shapes.chip)
                .semantics { contentDescription = linkStatusDesc }
                .combinedClickable(onClick = onMastheadClick, onLongClick = onMastheadLongClick)
            Box(modifier = mastheadMod, contentAlignment = Alignment.CenterStart) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 11.dp)
                ) {
                    Box(Modifier.size(7.5.dp).clip(CircleShape).background(dotCol))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = if (skinTokens.capabilities.showEditorialDoubleRules) {
                            PocketBrand.formatWithAppName(R.string.home_brand_paper)
                        } else {
                            PocketBrand.appName()
                        },
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = (-0.2).sp,
                        color = inkMain,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (showHostSlot) {
                        Spacer(Modifier.width(6.dp))
                        val slotShape = skinTokens.shapes.badge
                        Box(
                            modifier = Modifier
                                .clip(slotShape)
                                .background(accent.copy(alpha = if (night) 0.24f else 0.14f))
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = slotBadgeText,
                                style = TextStyle(
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    fontFeatureSettings = "tnum",
                                    color = accent
                                ),
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                    if (otherAttention > 0) {
                        Spacer(Modifier.width(4.dp))
                        val alertCol = if (otherPending > 0) skinTokens.colors.warn else accent
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(alertCol)
                        )
                    }
                    // When the host slot badge is visible, keep the top capsule airy so the brand name never truncates:
                    // the status dot already conveys live/slow/offline health (exact RTT lives inside Device Hub).
                    val showCompactTinyStatus = tinyStatus.isNotEmpty() && (
                        !showHostSlot || offlineDemoMode
                        )
                    if (showCompactTinyStatus) {
                        val isDegraded = offline || rttMs >= HomeHeaderMetrics.HIGH_LATENCY_THRESHOLD_MS
                        val warnInk = skinTokens.colors.warn
                        val statusInk = when {
                            isDegraded -> warnInk
                            offlineDemoMode || fixtureScenario != WorkbenchModels.FixtureScenario.LIVE -> accent
                            else -> inkSub
                        }
                        Spacer(Modifier.width(5.dp))
                        Box(
                            modifier = Modifier
                                .clip(skinTokens.shapes.badge)
                                .background(statusInk.copy(alpha = if (night) 0.20f else 0.12f))
                                .padding(horizontal = 5.5.dp, vertical = 2.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = tinyStatus,
                                style = TextStyle(
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    fontFeatureSettings = "tnum",
                                    color = statusInk,
                                    textAlign = TextAlign.Center
                                ),
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }
            }
        }
        Spacer(Modifier.width(6.dp))
        WorkbenchOrbButton(desc = stringResource(R.string.home_cd_search_sessions), night = night, paper = flatChrome, onClick = onToggleSearch) {
            Icon(Icons.Rounded.Search, null, tint = if (searchActive) accent else inkMain, modifier = Modifier.size(16.dp))
        }
        Spacer(Modifier.width(4.dp))
        WorkbenchOrbButton(desc = stringResource(R.string.home_cd_new_session), night = night, paper = flatChrome, onClick = onOpenCreateSession) {
            Icon(Icons.Rounded.Add, null, tint = accent, modifier = Modifier.size(17.dp))
        }
        Spacer(Modifier.width(4.dp))
        WorkbenchOrbButton(desc = stringResource(R.string.home_cd_toggle_theme), night = night, paper = flatChrome, onClick = onToggleNight) {
            DayNightLineIcon(nightMode = night, tint = inkMain, size = 15.5.dp)
        }
        Spacer(Modifier.width(4.dp))
        Box {
            WorkbenchOrbButton(desc = stringResource(R.string.common_settings), night = night, paper = flatChrome, onClick = onOpenSettings) {
                Icon(Icons.Rounded.Settings, null, tint = inkSub, modifier = Modifier.size(15.5.dp))
            }
            if (hasAvailableUpdate) {
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .offset(x = (-1).dp, y = 1.dp)
                        .size(7.5.dp)
                        .clip(CircleShape)
                        .background(skinTokens.colors.live)
                        .border(1.2.dp, if (night) Color(0xFF0B0D14) else Color.White, CircleShape)
                )
            }
        }
    }
}

@Suppress("UNUSED_PARAMETER")
@Composable
internal fun WorkbenchOrbButton(
    desc: String,
    night: Boolean,
    paper: Boolean,
    onClick: () -> Unit,
    content: @Composable BoxScope.() -> Unit
) {
    val provider = LocalUiSurfaceProvider.current
    val activeTokens = LocalUiSkinTokens.current
    val skinTokens = if (activeTokens.night == night) {
        activeTokens
    } else {
        remember(provider, night, activeTokens.palette) {
            provider.resolveTokens(night = night, palette = activeTokens.palette)
        }
    }
    val btnMod = with(provider) {
        Modifier
            .size(HomeHeaderMetrics.orbButtonSize)
            .clip(skinTokens.shapes.control)
            .toolbarButtonSurface(tokens = skinTokens, active = false)
    }
        .semantics { contentDescription = desc }
        .clickable(onClick = onClick)
    Box(
        contentAlignment = Alignment.Center,
        modifier = btnMod,
        content = content
    )
}

@Composable
internal fun WorkbenchViewIcon(grouping: RecentGrouping, tint: Color, iconSize: Dp = 18.dp) {
    if (grouping == RecentGrouping.TIME) {
        RecentClockIcon(tint, iconSize)
        return
    }
    Canvas(Modifier.size(iconSize)) {
        val stroke = Stroke(1.55.dp.toPx(), cap = StrokeCap.Round)
        val width = size.width
        val height = size.height
        if (grouping == RecentGrouping.PLATFORM) {
            for (row in 0..1) for (column in 0..1) {
                drawRoundRect(
                    tint, topLeft = Offset(width * (.10f + column * .46f), height * (.10f + row * .46f)),
                    size = Size(width * .34f, height * .34f),
                    cornerRadius = CornerRadius(width * .09f), style = stroke
                )
            }
        } else {
            val folder = Path().apply {
                moveTo(width * .10f, height * .80f)
                lineTo(width * .10f, height * .25f)
                quadraticTo(width * .10f, height * .18f, width * .20f, height * .18f)
                lineTo(width * .43f, height * .18f)
                lineTo(width * .56f, height * .32f)
                lineTo(width * .82f, height * .32f)
                quadraticTo(width * .90f, height * .32f, width * .90f, height * .41f)
                lineTo(width * .90f, height * .80f)
                quadraticTo(width * .90f, height * .86f, width * .83f, height * .86f)
                lineTo(width * .17f, height * .86f)
                quadraticTo(width * .10f, height * .86f, width * .10f, height * .80f)
                close()
            }
            drawPath(folder, tint, style = stroke)
        }
    }
}

@Suppress("UNUSED_PARAMETER")
@Composable
internal fun GlassPrismEmblem(tint: Color, night: Boolean, paper: Boolean) {
    val floating = LocalUiSkinTokens.current.capabilities.floatingChrome
    val emblemBgMod = if (!floating) {
        Modifier.background(tint.copy(alpha = if (night) 0.22f else 0.12f))
    } else {
        Modifier.background(
            Brush.linearGradient(
                colors = listOf(
                    Color.White.copy(alpha = if (night) 0.24f else 0.62f),
                    tint.copy(alpha = if (night) 0.26f else 0.18f)
                )
            )
        )
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .padding(start = 4.dp)
            .size(22.dp)
            .clip(CircleShape)
            .then(emblemBgMod)
            .border(
                width = 0.75.dp,
                color = if (!floating) tint.copy(alpha = 0.35f) else Color.White.copy(alpha = if (night) 0.28f else 0.72f),
                shape = CircleShape
            )
    ) {
        Canvas(modifier = Modifier.size(12.dp)) {
            val w = size.width
            val h = size.height
            val cx = w * 0.5f
            val cy = h * 0.5f
            val star = Path().apply {
                addSculptedStarburst(cx = cx, cy = cy, rx = w * 0.5f, ry = h * 0.5f)
            }
            drawPath(
                path = star,
                brush = Brush.verticalGradient(
                    colors = listOf(
                        if (night) Color.White.copy(alpha = 0.94f) else tint,
                        tint.copy(alpha = if (night) 0.78f else 0.65f)
                    )
                )
            )
        }
    }
}

@Composable
private fun RecentClockIcon(tint: Color, size: Dp = 18.dp) {
    Canvas(Modifier.size(size)) {
        val stroke = 1.6.dp.toPx()
        drawCircle(tint, radius = this.size.minDimension * .42f, style = Stroke(stroke))
        drawLine(tint, center, Offset(center.x, this.size.height * .26f), stroke, cap = StrokeCap.Round)
        drawLine(tint, center, Offset(this.size.width * .68f, center.y), stroke, cap = StrokeCap.Round)
    }
}

internal fun platformName(id: String): String = HomeHeadlessPresenter.platformDisplayName(id)

@Composable
internal fun localizedPlatformName(id: String): String =
    LocalPlatformDescriptors.current[id]?.label ?: platformName(id)

internal fun directoryAccounts(
    state: DirectoryProjection,
    platform: String,
    sessions: List<SessionProjection>
): List<WorkbenchModels.AccountQuotaOverview> = HomeHeadlessPresenter.resolveDirectoryAccounts(
    directoryAccounts = state.directoryAccounts,
    fixtureScenario = state.fixtureScenario,
    platform = platform,
    platformSessions = sessions
)

@Composable
internal fun localizedRecentGroups(
    sessions: List<SessionProjection>,
    grouping: RecentGrouping,
    projects: Map<String, String>
): Map<String, List<SessionProjection>> {
    val pinnedLabel = stringResource(R.string.home_group_pinned)
    val unassignedLabel = stringResource(R.string.home_group_unassigned)
    val earlierLabel = stringResource(R.string.home_group_earlier)
    val todayLabel = stringResource(R.string.home_group_today)
    val descriptors = LocalPlatformDescriptors.current
    return recentGroups(
        sessions = sessions,
        grouping = grouping,
        projects = projects,
        pinnedLabel = pinnedLabel,
        unassignedLabel = unassignedLabel,
        earlierLabel = earlierLabel,
        todayLabel = todayLabel,
        platformLabelOf = { id -> descriptors[id]?.label ?: platformName(id) }
    )
}

internal fun recentGroups(
    sessions: List<SessionProjection>,
    grouping: RecentGrouping,
    projects: Map<String, String>,
    pinnedLabel: String = "置顶",
    unassignedLabel: String = "未归类",
    earlierLabel: String = "更早",
    todayLabel: String = "今天",
    platformLabelOf: (String) -> String = ::platformName
): Map<String, List<SessionProjection>> = HomeHeadlessPresenter.groupRecentSessions(
    sessions = sessions,
    grouping = grouping.toGroupingKind(),
    projectNames = projects,
    pinnedLabel = pinnedLabel,
    unassignedLabel = unassignedLabel,
    earlierLabel = earlierLabel,
    todayLabel = todayLabel,
    platformLabelOf = platformLabelOf
)
