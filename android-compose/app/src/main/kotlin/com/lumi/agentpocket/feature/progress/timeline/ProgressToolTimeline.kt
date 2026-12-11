package com.lumi.agentpocket

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

/**
 * LazyColumn-native timeline emitter so large expanded groups in [RunProgressDetailSheet]
 * compose only visible rows rather than eagerly laying out every activity inside a Column.
 */
internal fun LazyListScope.progressToolTimelineItems(
    groups: List<ChronologicalActivityGroup>,
    totalSteps: Int,
    expandedGroupKeys: Set<String>,
    onToggleGroup: (String) -> Unit,
    sessionId: String,
    ink: Color,
    muted: Color,
    cardBg: Color,
    borderColor: Color,
    night: Boolean,
    palette: String,
    paper: Boolean,
    onOpenFileDiff: ((String, ToolActivityChild) -> Unit)?,
    knownTotalSteps: Int? = totalSteps,
    hasAbsoluteOrdinals: Boolean = true,
    loadingFullTurn: Boolean = false,
    partialHint: Boolean = false
) = progressToolTimelineItems(
    groups = groups,
    totalSteps = totalSteps,
    expandedGroupKeys = expandedGroupKeys,
    onToggleGroup = onToggleGroup,
    sessionId = sessionId,
    ink = ink,
    muted = muted,
    cardBg = cardBg,
    borderColor = borderColor,
    tokens = BuiltInSkinsBootstrap.resolveSkinTokens(
        editorialSurface = paper,
        night = night,
        palette = palette
    ),
    onOpenFileDiff = onOpenFileDiff,
    knownTotalSteps = knownTotalSteps,
    hasAbsoluteOrdinals = hasAbsoluteOrdinals,
    loadingFullTurn = loadingFullTurn,
    partialHint = partialHint
)

internal fun LazyListScope.progressToolTimelineItems(
    groups: List<ChronologicalActivityGroup>,
    totalSteps: Int,
    expandedGroupKeys: Set<String>,
    onToggleGroup: (String) -> Unit,
    sessionId: String,
    ink: Color,
    muted: Color,
    cardBg: Color,
    borderColor: Color,
    tokens: UiSkinTokens,
    onOpenFileDiff: ((String, ToolActivityChild) -> Unit)?,
    knownTotalSteps: Int? = totalSteps,
    hasAbsoluteOrdinals: Boolean = true,
    loadingFullTurn: Boolean = false,
    partialHint: Boolean = false
) {
    val night = tokens.night
    val palette = tokens.palette
    val editorial = !tokens.capabilities.floatingChrome
    val cornerRadius = if (editorial) 6.dp else 18.dp
    val topShape = RoundedCornerShape(topStart = cornerRadius, topEnd = cornerRadius)
    val bottomShape = RoundedCornerShape(bottomStart = cornerRadius, bottomEnd = cornerRadius)
    val dividerColor = if (editorial) tokens.colors.divider.copy(alpha = 0.72f) else borderColor.copy(alpha = 0.65f)

    item(key = "timeline_section_header") {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(topShape)
                .background(cardBg)
                .drawBehind {
                    val stroke = 0.85.dp.toPx()
                    val half = stroke / 2f
                    val r = cornerRadius.toPx().coerceAtMost(minOf(size.width / 2f, size.height))
                    val p = Path().apply {
                        moveTo(half, size.height)
                        lineTo(half, r + half)
                        arcTo(Rect(half, half, half + 2f * r, half + 2f * r), 180f, 90f, false)
                        lineTo(size.width - r - half, half)
                        arcTo(Rect(size.width - half - 2f * r, half, size.width - half, half + 2f * r), 270f, 90f, false)
                        lineTo(size.width - half, size.height)
                    }
                    drawPath(p, color = borderColor, style = Stroke(width = stroke))
                }
                .padding(start = 15.dp, end = 15.dp, top = 13.dp, bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            TimelineSectionHeaderContent(
                totalSteps = totalSteps,
                ink = ink,
                muted = muted,
                dividerColor = dividerColor,
                night = night,
                paper = editorial,
                knownTotalSteps = knownTotalSteps,
                hasAbsoluteOrdinals = hasAbsoluteOrdinals,
                loadingFullTurn = loadingFullTurn,
                partialHint = partialHint
            )
        }
    }

    groups.forEach { group ->
        val groupKey = "${sessionId}:grp:${group.rows.first().id}"
        val isOpen = group.rows.size == 1 || groupKey in expandedGroupKeys
        if (group.rows.size > 1) {
            item(key = groupKey) {
                Box(modifier = Modifier.timelineCardSideBorders(cardBg, borderColor)) {
                    TimelineGroupSummaryRow(group, isOpen, ink, muted, night, palette, editorial) { onToggleGroup(groupKey) }
                }
            }
        }
        if (isOpen) {
            group.rows.forEachIndexed { localIdx, row ->
                val stepNumber = if (group.hasAbsoluteOrdinals) {
                    row.activityOrdinal ?: (group.startStep + localIdx)
                } else null
                val rowIsFirst = group.rows.size == 1 && group.isFirst
                val rowIsLast = group.isLast && localIdx == group.rows.lastIndex
                item(key = "${sessionId}:act:${row.id}") {
                    Box(modifier = Modifier.timelineCardSideBorders(cardBg, borderColor)) {
                        ToolActivityRow(
                            row = row,
                            sessionId = sessionId,
                            ink = ink,
                            muted = muted,
                            night = night,
                            palette = palette,
                            historical = false,
                            stepNumber = stepNumber,
                            showTimelineRail = true,
                            isFirst = rowIsFirst,
                            isLast = rowIsLast,
                            paper = editorial,
                            onOpenFileDiff = onOpenFileDiff
                        )
                    }
                }
            }
        }
    }

    item(key = "timeline_section_footer") {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(if (editorial) 10.dp else 18.dp)
                .clip(bottomShape)
                .background(cardBg)
                .drawBehind {
                    val stroke = 0.85.dp.toPx()
                    val half = stroke / 2f
                    val r = cornerRadius.toPx().coerceAtMost(minOf(size.width / 2f, size.height - half))
                    val p = Path().apply {
                        moveTo(half, 0f)
                        lineTo(half, size.height - r - half)
                        arcTo(Rect(half, size.height - half - 2f * r, half + 2f * r, size.height - half), 180f, -90f, false)
                        lineTo(size.width - r - half, size.height - half)
                        arcTo(Rect(size.width - half - 2f * r, size.height - half - 2f * r, size.width - half, size.height - half), 90f, -90f, false)
                        lineTo(size.width - half, 0f)
                    }
                    drawPath(p, color = borderColor, style = Stroke(width = stroke))
                }
        )
    }
}

@Composable
internal fun ProgressToolTimeline(
    activities: List<LiveToolActivity>,
    sessionId: String,
    turnId: String,
    ink: Color,
    muted: Color,
    divider: Color,
    night: Boolean,
    palette: String,
    paper: Boolean = false,
    onOpenFileDiff: ((String, ToolActivityChild) -> Unit)? = null,
    observedActivityCount: Int? = null,
    hasCompleteTurnSource: Boolean = false
) {
    val windowMeta = remember(activities, observedActivityCount, hasCompleteTurnSource) {
        resolveActivityWindowMeta(activities, observedActivityCount, hasCompleteTurnSource)
    }
    val groups = remember(activities, hasCompleteTurnSource) {
        buildChronologicalActivityGroups(activities, allowImplicitOrdinals = hasCompleteTurnSource)
    }
    key(sessionId, turnId) {
        Column(modifier = Modifier.fillMaxWidth()) {
            ChronologicalProcessHeader(
                totalSteps = activities.size,
                muted = muted,
                modifier = Modifier.padding(bottom = 8.dp),
                knownTotalSteps = windowMeta.knownTotalCount,
                hasAbsoluteOrdinals = windowMeta.hasAbsoluteOrdinals
            )
            groups.forEach { group ->
                key(group.rows.first().id, group.rows.size > 1) {
                    var open by remember { mutableStateOf(false) }
                    if (group.rows.size > 1) {
                        TimelineGroupSummaryRow(group, open, ink, muted, night, palette, paper) { open = !open }
                    }
                    if (open || group.rows.size == 1) {
                        group.rows.forEachIndexed { localIdx, row ->
                            val stepNumber = if (group.hasAbsoluteOrdinals) {
                                row.activityOrdinal ?: (group.startStep + localIdx)
                            } else null
                            val rowIsFirst = group.rows.size == 1 && group.isFirst
                            val rowIsLast = group.isLast && localIdx == group.rows.lastIndex
                            key(row.id) {
                                ToolActivityRow(
                                    row = row,
                                    sessionId = sessionId,
                                    ink = ink,
                                    muted = muted,
                                    night = night,
                                    palette = palette,
                                    historical = false,
                                    stepNumber = stepNumber,
                                    showTimelineRail = true,
                                    isFirst = rowIsFirst,
                                    isLast = rowIsLast,
                                    paper = paper,
                                    onOpenFileDiff = onOpenFileDiff
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun SubagentLinkRow(
    link: SubagentLink,
    ink: Color,
    muted: Color,
    @Suppress("UNUSED_PARAMETER") paper: Boolean,
    night: Boolean,
    palette: String
) {
    val open = LocalOpenSessionReference.current ?: return
    val activeTokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val skinTokens = if (activeTokens.night == night && activeTokens.palette == palette) {
        activeTokens
    } else {
        remember(surfaceProvider, night, palette) {
            surfaceProvider.resolveTokens(night = night, palette = palette)
        }
    }
    val label = when {
        link.direction == "inbound" -> R.string.tool_link_from
        link.actionKind == "spawn" -> R.string.tool_link_dispatch
        link.actionKind == "message" -> R.string.tool_link_to
        link.actionKind == "wait" -> R.string.tool_link_wait
        link.actionKind == "close" -> R.string.tool_link_close
        else -> R.string.tool_link_session
    }
    Row(
        Modifier.fillMaxWidth().subagentLinkSurface(skinTokens)
            .clickable(role = Role.Button, onClickLabel = stringResource(R.string.tool_link_open)) {
                open(link.targetSessionId)
            }
            .padding(horizontal = 10.dp, vertical = 5.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                stringResource(label, link.targetTitle),
                color = ink,
                fontWeight = FontWeight.SemiBold,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (link.summary.isNotBlank()) {
                Text(
                    link.summary,
                    color = muted,
                    fontSize = 11.sp,
                    lineHeight = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, Modifier.size(16.dp), tint = ink)
    }
}

@Composable
internal fun ToolActivityRow(
    row: LiveToolActivity,
    sessionId: String,
    ink: Color,
    muted: Color,
    night: Boolean,
    palette: String,
    historical: Boolean = false,
    stepNumber: Int? = null,
    showTimelineRail: Boolean = stepNumber != null,
    isFirst: Boolean = true,
    isLast: Boolean = true,
    paper: Boolean = false,
    onOpenFileDiff: ((String, ToolActivityChild) -> Unit)? = null
) {
    val context = LocalContext.current.applicationContext
    var open by remember { mutableStateOf(false) }
    val sessionResources = LocalToolChatResources.current?.takeIf { it.parentSessionId == sessionId }
    val resources = remember(sessionId, row.id, sessionResources) {
        sessionResources?.let { ActivityImageResources(it) { fetchActivityDetail(context, sessionId, row.id) } }
    }
    var opened by remember(sessionId, row.id) { mutableStateOf<OpenedRichMediaImage?>(null) }
    val available = row.detailAvailable && row.id.isNotBlank() && sessionId.isNotBlank()
    val preview = historical && resources != null && row.hasImagePreviewHint()
    val controller = rememberToolActivityExecutionController(
        context = context,
        sessionId = sessionId,
        row = row,
        open = open,
        preview = preview,
        available = available,
    )
    val detail = controller.detail
    val error = controller.error
    val reduceMotion = LocalReduceMotion.current
    val activeTokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val skinTokens = if (activeTokens.night == night && activeTokens.palette == palette) {
        activeTokens
    } else {
        remember(surfaceProvider, night, palette) {
            surfaceProvider.resolveTokens(night = night, palette = palette)
        }
    }
    val visualState = remember(row.state, row.exitCode, historical) {
        resolveTimelineStepVisualState(row.state, row.exitCode, historical)
    }
    val nodeColors = remember(visualState, ink, muted, skinTokens) {
        resolveTimelineNodeColors(visualState, ink, muted, skinTokens)
    }
    val status = localizedToolActivityStatus(row, historical)
    val badgeColor = when (visualState) {
        TimelineStepVisualState.FAILED, TimelineStepVisualState.RUNNING -> nodeColors.statusBadgeColor
        TimelineStepVisualState.COMPLETED -> if (row.exitCode == 0) nodeColors.statusBadgeColor else muted
        TimelineStepVisualState.PENDING -> muted
    }
    val title = row.detailSummary.ifBlank { row.name }
    val filteredSubtitle = remember(row.summary, row.state, row.exitCode, title) {
        filterRedundantToolSubtitle(row.summary, row.state, row.exitCode)?.takeIf { it != title }
    }
    val duration = RunProgressModels.formatDurationCompact(row.durationMs)
    val badgeText = listOf(status, duration).filter(String::isNotBlank).joinToString(" \u00B7 ")

    val bodyContent: @Composable ColumnScope.() -> Unit = {
        ToolActivityRowHeader(row, title, badgeText, badgeColor, available, open, ink, muted) { open = !open }
        (detail?.subagentLink ?: row.subagentLink)?.let { link ->
            SubagentLinkRow(link, ink, muted, paper, night, palette)
        }
        if (!open && filteredSubtitle != null) {
            Text(
                text = filteredSubtitle,
                color = muted,
                fontSize = 11.5.sp,
                lineHeight = 15.5.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (!open && available && preview) {
            ToolActivityDetailContent(
                row = row,
                sessionId = sessionId,
                open = false,
                error = error,
                content = detail,
                resources = resources,
                ink = ink,
                muted = muted,
                night = night,
                palette = palette,
                paper = paper,
                onRetry = controller::retry,
                onOpenImage = { opened = it },
                onOpenFileDiff = onOpenFileDiff,
            )
        }
        if (available) {
            AnimatedVisibility(
                visible = open,
                enter = if (reduceMotion) fadeIn(tween(1)) else expandVertically(tween(200, easing = FastOutSlowInEasing)) + fadeIn(tween(180)),
                exit = if (reduceMotion) fadeOut(tween(1)) else shrinkVertically(tween(180, easing = FastOutSlowInEasing)) + fadeOut(tween(140)),
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    ToolActivityDetailContent(
                        row = row,
                        sessionId = sessionId,
                        open = true,
                        error = error,
                        content = detail,
                        resources = resources,
                        ink = ink,
                        muted = muted,
                        night = night,
                        palette = palette,
                        paper = paper,
                        onRetry = controller::retry,
                        onOpenImage = { opened = it },
                        onOpenFileDiff = onOpenFileDiff,
                        selectedStream = controller.selectedStream,
                        streamBuffers = controller.streamBuffers,
                        streamErrors = controller.streamErrors,
                        outputUpgradeError = controller.outputUpgradeError,
                        loadingExecutionPage = controller.loadingPage,
                        onSelectStream = controller::selectStream,
                        onLoadEarlierOutput = controller::loadEarlier,
                        onLoadNextOutput = controller::loadNext,
                        onRetryStream = controller::retryStream,
                        onRetryOutputUpgrade = controller::retryOutputUpgrade,
                    )
                }
            }
        }
    }

    if (showTimelineRail) {
        Row(
            verticalAlignment = Alignment.Top,
            modifier = Modifier
                .fillMaxWidth()
                .timelineVerticalRail(nodeColors.railColor, isFirst, isLast, nodeCenterY = 17.dp)
                .padding(top = 5.dp, bottom = if (isLast) 2.dp else 8.dp)
        ) {
            TimelineStepBadge(stepNumber?.toString() ?: "\u2022", visualState, nodeColors)
            Spacer(Modifier.width(10.dp))
            Column(
                modifier = Modifier.weight(1f).padding(top = 2.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
                content = bodyContent
            )
        }
    } else {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(2.dp),
            content = bodyContent
        )
    }
    if (resources != null) opened?.let { RichMediaLightboxDialog(it, resources) { opened = null } }
}
