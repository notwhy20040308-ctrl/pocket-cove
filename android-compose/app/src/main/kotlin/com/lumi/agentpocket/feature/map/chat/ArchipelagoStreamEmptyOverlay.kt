package com.lumi.agentpocket

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

internal data class SubagentEmptyCardSpec(
    val statusTitle: String,
    val bodyText: String,
    val detailText: String,
    val actionLabel: String,
    val showAction: Boolean,
    val iconHierarchy: SubagentIconHierarchy,
    val iconActive: Boolean,
    val usesLiveProgress: Boolean,
    @StringRes val statusTitleRes: Int = R.string.chat_subagent_no_reply,
    @StringRes val fallbackBodyRes: Int = R.string.chat_subagent_empty_body,
    @StringRes val actionLabelRes: Int = R.string.chat_subagent_open_dashboard,
)

internal fun resolveSubagentEmptyCardSpec(
    sessionRunning: Boolean,
    liveProgressTitle: String,
    liveProgressDetail: String,
    hasAction: Boolean
): SubagentEmptyCardSpec {
    val cleanTitle = liveProgressTitle.trim()
    val cleanDetail = liveProgressDetail.trim()
    val usesLive = cleanTitle.isNotEmpty()
    return SubagentEmptyCardSpec(
        statusTitle = if (sessionRunning) "子代理正在执行任务" else "子代理暂无文字回复",
        bodyText = if (usesLive) cleanTitle else "子代理的中间步骤多为后台工具调用，完成后会回传摘要",
        detailText = cleanDetail,
        actionLabel = "查看执行看板",
        showAction = hasAction,
        iconHierarchy = SubagentIconHierarchy.SECONDARY,
        iconActive = sessionRunning,
        usesLiveProgress = usesLive,
        statusTitleRes = if (sessionRunning) R.string.chat_subagent_running else R.string.chat_subagent_no_reply,
        fallbackBodyRes = R.string.chat_subagent_empty_body,
        actionLabelRes = R.string.chat_subagent_open_dashboard
    )
}

internal fun resolveSubagentLiveProgressCardInfo(
    state: ChatProjection,
    sessionRunning: Boolean,
    nowMs: Long = System.currentTimeMillis()
): Pair<String, String> {
    val progress = state.runProgress ?: state.lastCompletedRunProgress
    val latestActivity = progress?.activities?.lastOrNull() ?: state.liveTools.lastOrNull()
    val title = listOfNotNull(
        progress?.pendingApproval?.title?.takeIf { it.isNotBlank() },
        progress?.focus?.takeIf { it.isNotBlank() },
        progress?.activeStep?.title?.takeIf { it.isNotBlank() },
        progress?.headline?.takeIf { it.isNotBlank() },
        latestActivity?.detailSummary?.takeIf { it.isNotBlank() },
        latestActivity?.summary?.takeIf { it.isNotBlank() },
        latestActivity?.name?.takeIf { it.isNotBlank() },
        progress?.goal?.title?.takeIf { it.isNotBlank() },
        state.activeSession?.runHeadline?.takeIf { it.isNotBlank() }
    ).firstOrNull().orEmpty().trim()

    val detailParts = buildList {
        RunProgressModels.phaseLabel(progress?.phase).takeIf { it.isNotBlank() }?.let { add(it) }
        val toolName = latestActivity?.name?.trim().orEmpty()
        if (toolName.isNotBlank() && toolName != title) {
            add(toolName)
        }
        val steps = progress?.steps.orEmpty()
        if (steps.isNotEmpty()) {
            add("步骤 ${progress!!.doneStepsCount}/${steps.size}")
        }
        if (sessionRunning) {
            val startedAt = progress?.turnStartedAt?.takeIf { it.isNotBlank() }
                ?: state.activeSession?.turnStartedAt
            val elapsed = RunProgressModels.formatElapsedCompact(startedAt, nowMs)
            if (elapsed.isNotBlank()) add("已运行 $elapsed")
        }
        val waitText = progress?.waitDetail?.takeIf { it.isNotBlank() && it != title }
            ?: RunProgressModels.waitReasonLabel(progress?.waitReason).takeIf { it.isNotBlank() && it != title }
        if (!waitText.isNullOrBlank()) add(waitText)
    }.distinct().take(3)

    return title to detailParts.joinToString(" · ")
}

@Composable
internal fun HistoryEmptyOverlayContent(
    showSubagentCard: Boolean,
    tokens: UiSkinTokens,
    nightMode: Boolean,
    loadingHistory: Boolean,
    loadingHistoryHint: String,
    hasOlder: Boolean,
    sessionRunning: Boolean,
    liveProgressTitle: String,
    liveProgressDetail: String,
    onLoadOlder: () -> Unit,
    onOpenSubagents: (() -> Unit)?
) {
    if (showSubagentCard) {
        SubagentEmptyCardContent(
            tokens = tokens,
            nightMode = nightMode,
            sessionRunning = sessionRunning,
            liveProgressTitle = liveProgressTitle,
            liveProgressDetail = liveProgressDetail,
            onOpenSubagents = onOpenSubagents
        )
    } else {
        HistoryEmptyFallbackContent(
            loadingHistory = loadingHistory,
            loadingHistoryHint = loadingHistoryHint,
            hasOlder = hasOlder,
            inkMain = tokens.colors.inkPrimary,
            onLoadOlder = onLoadOlder
        )
    }
}

@Composable
internal fun SubagentEmptyCardContent(
    tokens: UiSkinTokens,
    nightMode: Boolean,
    sessionRunning: Boolean,
    liveProgressTitle: String,
    liveProgressDetail: String,
    onOpenSubagents: (() -> Unit)?
) {
    val skinTokens = tokens
    val editorialMode = !skinTokens.capabilities.floatingChrome
    val inkMain = tokens.colors.inkPrimary
    val inkSub = tokens.colors.inkSecondary
    val cardSpec = resolveSubagentEmptyCardSpec(
        sessionRunning = sessionRunning,
        liveProgressTitle = liveProgressTitle,
        liveProgressDetail = liveProgressDetail,
        hasAction = onOpenSubagents != null
    )
    val iconTint = when {
        editorialMode && sessionRunning -> skinTokens.colors.live
        editorialMode -> inkSub
        sessionRunning && nightMode -> SubagentRatioDisplay.GLASS_ACTIVE_NIGHT_INK
        sessionRunning -> SubagentRatioDisplay.GLASS_ACTIVE_DAY_INK
        else -> inkMain.copy(alpha = 0.68f)
    }
    val buttonFill = when {
        editorialMode && sessionRunning -> if (nightMode) SubagentRatioDisplay.PAPER_ACTIVE_NIGHT_FILL else SubagentRatioDisplay.PAPER_ACTIVE_DAY_FILL
        editorialMode -> tokens.colors.insetBg
        sessionRunning -> if (nightMode) SubagentRatioDisplay.GLASS_ACTIVE_NIGHT_FILL else SubagentRatioDisplay.GLASS_ACTIVE_DAY_FILL
        nightMode -> Color.White.copy(alpha = 0.09f)
        else -> inkMain.copy(alpha = 0.055f)
    }
    val buttonBorder = when {
        editorialMode && sessionRunning -> if (nightMode) SubagentRatioDisplay.PAPER_ACTIVE_NIGHT_BORDER else SubagentRatioDisplay.PAPER_ACTIVE_DAY_BORDER
        editorialMode -> tokens.colors.divider
        sessionRunning -> if (nightMode) SubagentRatioDisplay.GLASS_ACTIVE_NIGHT_BORDER else SubagentRatioDisplay.GLASS_ACTIVE_DAY_BORDER
        nightMode -> Color.White.copy(alpha = 0.16f)
        else -> inkMain.copy(alpha = 0.11f)
    }
    val buttonInk = when {
        editorialMode && sessionRunning -> skinTokens.colors.live
        editorialMode -> inkMain
        sessionRunning && nightMode -> SubagentRatioDisplay.GLASS_ACTIVE_NIGHT_INK
        sessionRunning -> SubagentRatioDisplay.GLASS_ACTIVE_DAY_INK
        else -> inkMain.copy(alpha = 0.88f)
    }
    Column(
        modifier = Modifier
            .widthIn(max = 320.dp)
            .padding(horizontal = 22.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        SubagentClusterIcon(
            tint = iconTint,
            active = cardSpec.iconActive,
            hierarchy = cardSpec.iconHierarchy,
            night = nightMode,
            paper = editorialMode,
            modifier = Modifier.size(width = 30.dp, height = 24.dp)
        )
        Text(
            text = stringResource(cardSpec.statusTitleRes),
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
            color = inkMain,
            textAlign = TextAlign.Center
        )
        Text(
            text = if (cardSpec.usesLiveProgress) cardSpec.bodyText else stringResource(cardSpec.fallbackBodyRes),
            fontSize = if (cardSpec.usesLiveProgress) 13.sp else 12.5.sp,
            lineHeight = 19.sp,
            color = if (cardSpec.usesLiveProgress) inkMain.copy(alpha = 0.90f) else inkSub,
            textAlign = TextAlign.Center,
            maxLines = 4,
            overflow = TextOverflow.Ellipsis
        )
        if (cardSpec.detailText.isNotEmpty()) {
            Text(
                text = cardSpec.detailText,
                fontSize = 11.5.sp,
                lineHeight = 16.sp,
                color = inkSub,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (cardSpec.showAction && onOpenSubagents != null) {
            val btnShape = if (editorialMode) RoundedCornerShape(6.dp) else CircleShape
            val actionLabel = stringResource(cardSpec.actionLabelRes)
            Spacer(Modifier.height(2.dp))
            Box(
                modifier = Modifier
                    .clip(btnShape)
                    .background(buttonFill)
                    .border(if (editorialMode) 0.75.dp else 0.65.dp, buttonBorder, btnShape)
                    .semantics { contentDescription = actionLabel }
                    .clickable(onClick = onOpenSubagents)
                    .padding(horizontal = 14.dp, vertical = 7.dp)
            ) {
                Text(
                    text = actionLabel,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = buttonInk,
                    maxLines = 1
                )
            }
        }
    }
}

@Composable
internal fun HistoryEmptyFallbackContent(
    loadingHistory: Boolean,
    loadingHistoryHint: String,
    hasOlder: Boolean,
    inkMain: Color,
    onLoadOlder: () -> Unit
) {
    val loadOlderDesc = stringResource(R.string.chat_load_older_desc)
    Column(
        modifier = Modifier.padding(horizontal = 22.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        if (loadingHistory) {
            CircularProgressIndicator(
                modifier = Modifier.size(22.dp),
                strokeWidth = 2.2.dp,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.height(10.dp))
            Text(
                text = loadingHistoryHint.ifBlank { stringResource(R.string.chat_loading_latest_history) },
                fontSize = 13.sp,
                color = inkMain
            )
        } else if (hasOlder) {
            Text(
                text = stringResource(R.string.chat_recent_tools_only_hint),
                fontSize = 13.sp,
                color = inkMain
            )
            Spacer(Modifier.height(10.dp))
            FilledTonalButton(
                onClick = onLoadOlder,
                shape = CircleShape,
                modifier = Modifier.semantics { contentDescription = loadOlderDesc }
            ) {
                Text(stringResource(R.string.chat_continue_search_older), fontWeight = FontWeight.SemiBold)
            }
        } else {
            Text(
                text = stringResource(R.string.chat_no_visible_messages),
                fontSize = 13.sp,
                color = inkMain.copy(alpha = 0.80f)
            )
        }
    }
}
