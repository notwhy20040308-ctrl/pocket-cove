package com.lumi.agentpocket

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun TurnProcessStepDetailPane(
    step: IndexedActivityStep,
    sessionId: String,
    ink: Color,
    muted: Color,
    night: Boolean,
    palette: String,
    paper: Boolean,
    onOpenFileDiff: ((String, ToolActivityChild) -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val row = step.activity
    val context = LocalContext.current.applicationContext
    val sessionResources = LocalToolChatResources.current?.takeIf { it.parentSessionId == sessionId }
    val resources = remember(sessionId, row.id, sessionResources) {
        sessionResources?.let { ActivityImageResources(it) { fetchActivityDetail(context, sessionId, row.id) } }
    }
    var opened by remember(sessionId, row.id) { mutableStateOf<OpenedRichMediaImage?>(null) }
    val available = row.detailAvailable && row.id.isNotBlank() && sessionId.isNotBlank()
    val controller = rememberToolActivityExecutionController(
        context = context,
        sessionId = sessionId,
        row = row,
        open = available,
        preview = false,
        available = available,
    )
    val detail = controller.detail
    val error = controller.error

    val visualState = remember(row.state, row.exitCode) {
        resolveTimelineStepVisualState(row.state, row.exitCode, historical = true)
    }
    val nodeColors = remember(visualState, ink, muted, night, palette, paper) {
        resolveTimelineNodeColors(visualState, ink, muted, night, palette, paper)
    }
    val title = row.detailSummary.ifBlank { row.name }
    val status = localizedToolActivityStatus(row, historical = true)
    val duration = RunProgressModels.formatDurationCompact(row.durationMs)
    val panelShape = RoundedCornerShape(14.dp)
    val panelBg = ink.copy(alpha = if (night) 0.045f else 0.035f)
    val panelBorder = ink.copy(alpha = if (night) 0.10f else 0.08f)
    val scrollState = key(sessionId, row.id) { rememberScrollState() }

    Column(
        modifier = modifier
            .clip(panelShape)
            .background(panelBg)
            .border(0.65.dp, panelBorder, panelShape)
            .padding(horizontal = 14.dp, vertical = 12.dp)
            .verticalScroll(scrollState),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            TimelineStepBadge(step.stepNumber.toString(), visualState, nodeColors)
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = title,
                    color = ink,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = listOf(row.name.takeIf { it.isNotBlank() && it != title }, status, duration)
                        .filterNotNull()
                        .filter(String::isNotBlank)
                        .joinToString(" · "),
                    color = nodeColors.statusBadgeColor,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        HorizontalDivider(thickness = 0.65.dp, color = panelBorder)
        (detail?.subagentLink ?: row.subagentLink)?.let { link ->
            SubagentLinkRow(link, ink, muted, paper, night, palette)
        }
        if (available) {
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
        } else {
            val summaryText = row.summary.ifBlank { row.detailSummary }.ifBlank { title }
            SelectionContainer {
                Text(
                    text = summaryText,
                    color = muted,
                    fontSize = 12.5.sp,
                    lineHeight = 18.sp,
                )
            }
        }
    }
    if (resources != null) opened?.let { RichMediaLightboxDialog(it, resources) { opened = null } }
}
