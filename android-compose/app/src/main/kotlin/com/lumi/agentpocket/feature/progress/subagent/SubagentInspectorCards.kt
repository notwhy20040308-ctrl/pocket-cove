package com.lumi.agentpocket

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.R
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

@Composable
private fun SubagentRefreshButton(
    refreshing: Boolean,
    contentDesc: String,
    tokens: UiSkinTokens,
    onRefresh: () -> Unit,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(30.dp)
            .clip(CircleShape)
            .background(tokens.colors.pillIdleBg)
            .border(0.8.dp, tokens.colors.divider, CircleShape)
            .clickable(enabled = !refreshing, onClick = onRefresh)
    ) {
        if (refreshing) {
            CircularProgressIndicator(modifier = Modifier.size(13.dp), strokeWidth = 1.8.dp, color = tokens.colors.accent)
        } else {
            Icon(
                Icons.Rounded.Refresh,
                contentDesc,
                tint = tokens.colors.inkPrimary,
                modifier = Modifier.size(15.dp)
            )
        }
    }
}

@Composable
internal fun SubagentListHeader(
    subtitleText: String,
    runningCount: Int,
    refreshing: Boolean,
    onRefresh: () -> Unit,
    onDismiss: () -> Unit,
    night: Boolean,
    tokens: UiSkinTokens,
) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
            Text(
                text = stringResource(R.string.dialog_subagent_board_title),
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                color = tokens.colors.inkPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitleText,
                fontSize = 11.sp,
                color = if (runningCount > 0) tokens.colors.live else tokens.colors.inkSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        SubagentRefreshButton(
            refreshing = refreshing,
            contentDesc = stringResource(R.string.dialog_subagent_refresh_desc),
            tokens = tokens,
            onRefresh = onRefresh
        )
        Spacer(Modifier.width(6.dp))
        AdaptiveSheetCloseButton(night = night, inkMain = tokens.colors.inkPrimary, onClick = onDismiss)
    }
}

@Composable
internal fun SubagentDetailHeader(
    sub: PocketModels.SessionItem,
    roleBadge: String,
    isRunning: Boolean,
    refreshing: Boolean,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onDismiss: () -> Unit,
    night: Boolean,
    tokens: UiSkinTokens,
) {
    val backToListDesc = stringResource(R.string.dialog_subagent_back_desc)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(30.dp)
                .clip(CircleShape)
                .background(tokens.colors.pillIdleBg)
                .border(0.8.dp, tokens.colors.divider, CircleShape)
                .semantics { contentDescription = backToListDesc }
                .clickable(onClick = onBack)
        ) {
            Icon(Icons.AutoMirrored.Rounded.ArrowBack, null, tint = tokens.colors.inkPrimary, modifier = Modifier.size(16.dp))
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                roleBadge,
                fontSize = 16.5.sp,
                fontWeight = FontWeight.Bold,
                color = tokens.colors.inkPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = listOfNotNull(
                    if (isRunning) stringResource(R.string.status_running) else stringResource(subagentStatusLabelRes(sub.status)),
                    sub.modelId.takeIf { it.isNotBlank() },
                    stringResource(R.string.dialog_subagent_readonly_view)
                ).joinToString(" · "),
                fontSize = 11.sp,
                color = if (isRunning) tokens.colors.live else tokens.colors.inkSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        SubagentRefreshButton(
            refreshing = refreshing,
            contentDesc = stringResource(R.string.dialog_subagent_refresh_detail_desc),
            tokens = tokens,
            onRefresh = onRefresh
        )
        AdaptiveSheetCloseButton(night = night, inkMain = tokens.colors.inkPrimary, onClick = onDismiss)
    }
}

@Composable
internal fun SubagentFilterAndSearchBar(
    totalCount: Int,
    runningCount: Int,
    filterMode: String,
    onFilterChange: (String) -> Unit,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    tokens: UiSkinTokens,
) {
    val filterTabs = listOf(
        "all" to stringResource(R.string.dialog_subagent_filter_all, totalCount),
        "running" to stringResource(R.string.dialog_subagent_filter_running, runningCount)
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        filterTabs.forEach { (key, label) ->
            val active = filterMode == key
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(if (active) tokens.colors.accent else tokens.colors.insetBg)
                    .border(0.75.dp, if (active) Color.Transparent else tokens.colors.divider, CircleShape)
                    .clickable { onFilterChange(key) }
                    .padding(horizontal = 11.dp, vertical = 5.5.dp)
            ) {
                Text(
                    text = label,
                    fontSize = 11.5.sp,
                    fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                    color = if (active) Color.White else tokens.colors.inkPrimary,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
    }

    if (totalCount > 8) {
        OutlinedTextField(
            value = searchQuery,
            onValueChange = onSearchQueryChange,
            placeholder = {
                Text(
                    stringResource(R.string.dialog_subagent_search_placeholder, totalCount),
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            },
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
internal fun SubagentTaskCard(
    sub: PocketModels.SessionItem,
    denseMode: Boolean,
    fallbackSubagentName: String,
    night: Boolean,
    tokens: UiSkinTokens,
    onInspect: (PocketModels.SessionItem) -> Unit,
) {
    val row = remember(
        sub.id,
        sub.status,
        sub.preview,
        sub.subagentNickname,
        sub.subagentRole,
        sub.displayTitle,
        sub.timestampMs,
        sub.updatedAt,
        sub.modelId,
        fallbackSubagentName
    ) {
        val running = SubagentInspectorModels.isRunningStatus(sub.status)
        SubagentRowDisplay(
            isRunning = running,
            badgeTitle = SubagentInspectorModels.formatRoleBadge(sub, fallbackSubagentName),
            cleanedPreview = SubagentInspectorModels.prepareListPreview(sub.preview),
            compactTime = SessionDisplayFormatters.compactRelativeTime(sub.timestampMs)
                .ifEmpty { PocketModels.shortTime(sub.updatedAt) },
            shortModelId = sub.modelId.take(18),
        )
    }
    val railColor = if (row.isRunning) tokens.colors.live else tokens.colors.accent.copy(alpha = 0.55f)
    val modelPillBg = tokens.colors.insetBg

    val surfaceProvider = LocalUiSurfaceProvider.current
    Box(
        modifier = with(surfaceProvider) {
            Modifier
                .fillMaxWidth()
                .cardSurface(
                    tokens = tokens,
                    elevated = false,
                    accentEdge = if (row.isRunning) tokens.colors.live else null,
                )
        }
            .clickable { onInspect(sub) }
            .padding(horizontal = 12.dp, vertical = 11.dp)
            .drawBehind {
                val barW = 3.5.dp.toPx()
                val barPadY = 2.dp.toPx()
                val barH = (size.height - barPadY * 2f).coerceAtLeast(10.dp.toPx())
                drawRoundRect(
                    color = railColor,
                    topLeft = Offset(0f, barPadY),
                    size = Size(barW, barH),
                    cornerRadius = CornerRadius(barW * 0.5f),
                )
            }
            .padding(start = 13.5.dp)
    ) {
        Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(
                    Modifier
                        .size(6.5.dp)
                        .clip(CircleShape)
                        .background(if (row.isRunning) tokens.colors.live else tokens.colors.inkSecondary.copy(alpha = 0.45f))
                )
                Text(
                    text = row.badgeTitle,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = tokens.colors.inkPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (row.shortModelId.isNotBlank()) {
                    Text(
                        text = row.shortModelId,
                        fontSize = 9.5.sp,
                        fontFamily = FontFamily.Monospace,
                        color = tokens.colors.inkSecondary,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(modelPillBg)
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
                Text(
                    text = if (row.isRunning) {
                        stringResource(R.string.status_running)
                    } else {
                        row.compactTime.ifBlank { stringResource(subagentStatusLabelRes(sub.status)) }
                    },
                    fontSize = 10.5.sp,
                    fontWeight = if (row.isRunning) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (row.isRunning) tokens.colors.live else tokens.colors.inkSecondary,
                    maxLines = 1,
                    softWrap = false
                )
            }
            if (row.cleanedPreview.isNotBlank()) {
                Text(
                    text = rememberPreviewMarkdown(row.cleanedPreview, night, tokens.colors.inkPrimary),
                    fontSize = if (denseMode && !row.isRunning) 11.5.sp else 12.sp,
                    color = tokens.colors.inkSecondary,
                    maxLines = if (denseMode && !row.isRunning) 1 else 2,
                    overflow = TextOverflow.Ellipsis,
                    lineHeight = if (denseMode && !row.isRunning) 15.sp else 16.5.sp
                )
            } else {
                Text(
                    text = stringResource(R.string.dialog_subagent_card_cta),
                    fontSize = 11.5.sp,
                    color = tokens.colors.accent,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
internal fun SubagentListEmptyCard(
    filterMode: String,
    night: Boolean,
    tokens: UiSkinTokens,
) {
    val surfaceProvider = LocalUiSurfaceProvider.current
    Box(
        modifier = with(surfaceProvider) {
            Modifier
                .fillMaxWidth()
                .cardSurface(tokens = tokens)
        }
            .padding(18.dp)
    ) {
        Text(
            text = stringResource(
                if (filterMode == "running") R.string.dialog_subagent_empty_running
                else R.string.dialog_subagent_empty_all
            ),
            fontSize = 12.5.sp,
            color = tokens.colors.inkSecondary
        )
    }
}

@Composable
internal fun SubagentListSkeleton(
    night: Boolean,
    tokens: UiSkinTokens,
) {
    val barColor = if (!tokens.capabilities.floatingChrome) {
        tokens.colors.divider.copy(alpha = if (night) 0.48f else 0.55f)
    } else {
        tokens.colors.insetBg.copy(alpha = if (night) 0.85f else 0.92f)
    }
    val surfaceProvider = LocalUiSurfaceProvider.current
    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(9.dp)
    ) {
        repeat(5) { idx ->
            Box(
                modifier = with(surfaceProvider) {
                    Modifier
                        .fillMaxWidth()
                        .cardSurface(tokens = tokens)
                }
                    .padding(horizontal = 14.dp, vertical = 13.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .height(13.dp)
                                .fillMaxWidth(if (idx % 2 == 0) 0.46f else 0.38f)
                                .clip(CircleShape)
                                .background(barColor)
                        )
                        Spacer(Modifier.weight(1f))
                        Box(
                            modifier = Modifier
                                .width(42.dp)
                                .height(11.dp)
                                .clip(CircleShape)
                                .background(barColor.copy(alpha = barColor.alpha * 0.72f))
                        )
                    }
                    Box(
                        modifier = Modifier
                            .height(11.dp)
                            .fillMaxWidth(if (idx % 2 == 0) 0.86f else 0.74f)
                            .clip(CircleShape)
                            .background(barColor.copy(alpha = barColor.alpha * 0.65f))
                    )
                }
            }
        }
    }
}
