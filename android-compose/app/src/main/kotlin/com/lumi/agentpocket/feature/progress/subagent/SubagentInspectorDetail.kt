package com.lumi.agentpocket

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

internal data class SubagentDetailLoadState(
    val loading: Boolean,
    val refreshing: Boolean,
    val error: String?,
    val detail: SubagentInspectorModels.SubagentDetailView?,
    val onRefresh: () -> Unit,
)

@Composable
internal fun rememberSubagentDetailLoadState(
    subId: String,
    resources: ChatResources,
): SubagentDetailLoadState {
    val ctx = LocalContext.current
    val cachedDetail = remember(subId) { SubagentInspectorCache.getDetail(subId) }
    var refreshNonce by remember(subId) { mutableIntStateOf(0) }
    var loading by remember(subId) { mutableStateOf(cachedDetail == null) }
    var refreshing by remember(subId) { mutableStateOf(true) }
    var error by remember(subId) { mutableStateOf<String?>(null) }
    var detail by remember(subId) { mutableStateOf(cachedDetail?.detail) }

    LaunchedEffect(subId, refreshNonce) {
        refreshing = true
        if (detail == null) loading = true
        error = null
        val res = withContext(Dispatchers.IO) {
            runCatching { resources.childDetail(subId) }
        }
        res.onSuccess { fetched ->
            SubagentInspectorCache.putDetail(subId, fetched)
            detail = fetched
        }.onFailure { err ->
            if (detail == null) {
                error = err.message ?: ctx.getString(R.string.dialog_subagent_load_detail_failed)
            }
        }
        loading = false
        refreshing = false
    }

    return SubagentDetailLoadState(
        loading = loading,
        refreshing = refreshing,
        error = error,
        detail = detail,
        onRefresh = { refreshNonce++ }
    )
}

@Composable
internal fun SubagentConclusionCard(
    subId: String,
    finalConclusion: String?,
    isRunning: Boolean,
    night: Boolean,
    tokens: UiSkinTokens,
    onToast: (String) -> Unit,
) {
    val ctx = LocalContext.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    Box(
        modifier = with(surfaceProvider) {
            Modifier
                .fillMaxWidth()
                .cardSurface(
                    tokens = tokens,
                    elevated = false,
                    accentEdge = if (isRunning) tokens.colors.live else tokens.colors.accent,
                )
        }
            .padding(14.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = stringResource(
                        if (isRunning) R.string.dialog_subagent_latest_output
                        else R.string.dialog_subagent_final_conclusion
                    ),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (isRunning) tokens.colors.live else tokens.colors.accent,
                    modifier = Modifier.weight(1f)
                )
                if (!finalConclusion.isNullOrBlank()) {
                    Text(
                        text = stringResource(R.string.dialog_subagent_copy_conclusion),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = tokens.colors.accent,
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(tokens.colors.accent.copy(alpha = if (night) 0.18f else 0.10f))
                            .clickable {
                                val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cm.setPrimaryClip(ClipData.newPlainText("subagent-conclusion", finalConclusion))
                                onToast(ctx.getString(R.string.dialog_subagent_copied_conclusion))
                            }
                            .padding(horizontal = 9.dp, vertical = 3.dp)
                    )
                }
            }
            if (finalConclusion.isNullOrBlank()) {
                Text(
                    text = stringResource(
                        if (isRunning) R.string.dialog_subagent_running_placeholder
                        else R.string.dialog_subagent_empty_conclusion
                    ),
                    fontSize = 12.5.sp,
                    color = tokens.colors.inkSecondary,
                    lineHeight = 18.sp
                )
            } else {
                CompositionLocalProvider(LocalContentColor provides tokens.colors.inkPrimary) {
                    ChatMarkdown(
                        content = finalConclusion,
                        nightMode = night,
                        accent = tokens.colors.accent,
                        stableKey = "sub-final-$subId",
                        isStreaming = false
                    )
                }
            }
        }
    }
}

@Composable
internal fun SubagentTaskBriefCard(
    brief: String,
    briefExpanded: Boolean,
    onToggleExpanded: () -> Unit,
    onExpand: () -> Unit,
    @Suppress("UNUSED_PARAMETER") paper: Boolean,
    night: Boolean,
    tokens: UiSkinTokens,
    onToast: (String) -> Unit,
    expandedContent: @Composable () -> Unit,
) {
    val ctx = LocalContext.current
    val floating = tokens.capabilities.floatingChrome
    val briefCardShape = if (floating) RoundedCornerShape(16.dp) else RoundedCornerShape(8.dp)
    val briefCountLabel = SubagentInspectorModels.formatCompactCharCountLocalized(brief)
    val briefSummary = remember(brief) { SubagentInspectorModels.cleanBriefSummary(brief) }
    val actionPillShape = if (floating) CircleShape else RoundedCornerShape(6.dp)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(briefCardShape)
            .background(tokens.colors.insetBg)
            .border(0.75.dp, tokens.colors.divider, briefCardShape)
            .padding(13.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggleExpanded)
            ) {
                Text(
                    text = stringResource(R.string.dialog_subagent_task_brief),
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = tokens.colors.inkSecondary,
                    maxLines = 1,
                    softWrap = false
                )
                if (briefCountLabel.isNotEmpty()) {
                    Text(
                        text = "· $briefCountLabel",
                        fontSize = 10.5.sp,
                        color = tokens.colors.inkSecondary.copy(alpha = 0.72f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                } else {
                    Spacer(Modifier.weight(1f))
                }
                if (briefExpanded) {
                    Text(
                        text = stringResource(R.string.common_copy),
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = tokens.colors.accent,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier
                            .clip(actionPillShape)
                            .background(tokens.colors.accent.copy(alpha = if (night) 0.18f else 0.10f))
                            .clickable {
                                val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cm.setPrimaryClip(ClipData.newPlainText("subagent-brief", brief))
                                onToast(ctx.getString(R.string.dialog_subagent_copied_brief))
                            }
                            .padding(horizontal = 8.dp, vertical = 2.5.dp)
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    modifier = Modifier
                        .clip(actionPillShape)
                        .background(tokens.colors.accent.copy(alpha = if (night) 0.14f else 0.08f))
                        .padding(horizontal = 7.dp, vertical = 2.5.dp)
                ) {
                    Text(
                        text = stringResource(
                            if (briefExpanded) R.string.common_collapse else R.string.common_expand
                        ),
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = tokens.colors.accent,
                        maxLines = 1,
                        softWrap = false
                    )
                    Icon(
                        imageVector = Icons.Rounded.KeyboardArrowDown,
                        contentDescription = null,
                        tint = tokens.colors.accent,
                        modifier = Modifier
                            .size(13.dp)
                            .graphicsLayer { rotationZ = if (briefExpanded) 180f else 0f }
                    )
                }
            }
            if (briefExpanded) {
                HorizontalDivider(thickness = 0.6.dp, color = tokens.colors.divider.copy(alpha = 0.45f))
                expandedContent()
            } else {
                Text(
                    text = briefSummary,
                    fontSize = 12.sp,
                    color = tokens.colors.inkPrimary.copy(alpha = 0.90f),
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    lineHeight = 17.5.sp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClick = onExpand)
                )
            }
        }
    }
}

@Composable
internal fun SubagentProcessStepsCard(
    steps: List<SubagentInspectorModels.ProcessStep>,
    stepsExpanded: Boolean,
    onToggleExpanded: () -> Unit,
    @Suppress("UNUSED_PARAMETER") paper: Boolean,
    tokens: UiSkinTokens,
) {
    val stepsShape = if (tokens.capabilities.floatingChrome) RoundedCornerShape(16.dp) else RoundedCornerShape(8.dp)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(stepsShape)
            .background(tokens.colors.insetBg)
            .border(0.75.dp, tokens.colors.divider, stepsShape)
            .padding(13.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().clickable(onClick = onToggleExpanded)
            ) {
                Text(
                    text = stringResource(R.string.dialog_subagent_process_steps, steps.size),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = tokens.colors.inkPrimary,
                    modifier = Modifier.weight(1f)
                )
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowDown,
                    contentDescription = null,
                    tint = tokens.colors.inkSecondary,
                    modifier = Modifier
                        .size(18.dp)
                        .graphicsLayer { rotationZ = if (stepsExpanded) 180f else 0f }
                )
            }
            AnimatedVisibility(visible = stepsExpanded) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    steps.forEachIndexed { idx, step ->
                        HorizontalDivider(thickness = 0.6.dp, color = tokens.colors.divider.copy(alpha = 0.45f))
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(
                                text = stringResource(
                                    R.string.dialog_subagent_step_header,
                                    idx + 1,
                                    stringResource(
                                        if (step.role == "user") R.string.dialog_subagent_step_user
                                        else R.string.dialog_subagent_step_output
                                    )
                                ),
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = tokens.colors.accent
                            )
                            Text(
                                text = step.text,
                                fontSize = 12.sp,
                                color = tokens.colors.inkSecondary,
                                lineHeight = 17.sp
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun SubagentDetailBottomBar(
    @Suppress("UNUSED_PARAMETER") paper: Boolean,
    night: Boolean,
    palette: String,
    inkSub: Color,
    onOpenAsChat: () -> Unit,
) {
    val openFullChatDesc = stringResource(R.string.dialog_subagent_open_chat_desc)
    val activeTokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val skinTokens = if (activeTokens.night == night && activeTokens.palette == palette) {
        activeTokens
    } else {
        remember(surfaceProvider, night, palette) {
            surfaceProvider.resolveTokens(night = night, palette = palette)
        }
    }
    val barSpec = remember(skinTokens) {
        resolveSubagentInspectorBottomBarSpec(tokens = skinTokens)
    }
    val ctaShape = CircleShape
    Column(modifier = Modifier.fillMaxWidth()) {
        HorizontalDivider(thickness = 0.6.dp, color = barSpec.dividerColor)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                SubagentReadOnlyEyeIcon(
                    tint = inkSub.copy(alpha = 0.78f),
                    modifier = Modifier.size(13.dp)
                )
                Text(
                    text = stringResource(barSpec.readOnlyLabelRes),
                    fontSize = 11.5.sp,
                    color = inkSub.copy(alpha = 0.84f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Box(
                modifier = Modifier
                    .clip(ctaShape)
                    .background(
                        brush = Brush.horizontalGradient(
                            listOf(barSpec.ctaBgStart, barSpec.ctaBgEnd)
                        ),
                        shape = ctaShape
                    )
                    .border(barSpec.ctaBorderWidthDp.dp, barSpec.ctaBorder, ctaShape)
                    .semantics { contentDescription = openFullChatDesc }
                    .clickable(role = Role.Button, onClick = onOpenAsChat)
                    .padding(horizontal = 15.dp, vertical = 8.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Text(
                        text = stringResource(barSpec.ctaLabelRes),
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = barSpec.ctaInk,
                        maxLines = 1,
                        softWrap = false
                    )
                    SubagentEnterArrowIcon(
                        tint = barSpec.ctaInk,
                        modifier = Modifier.size(13.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun SubagentReadOnlyEyeIcon(
    tint: Color,
    modifier: Modifier = Modifier.size(13.dp)
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val stroke = Stroke(width = 1.25.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        val lid = Path().apply {
            moveTo(w * 0.10f, h * 0.50f)
            cubicTo(w * 0.28f, h * 0.18f, w * 0.72f, h * 0.18f, w * 0.90f, h * 0.50f)
            cubicTo(w * 0.72f, h * 0.82f, w * 0.28f, h * 0.82f, w * 0.10f, h * 0.50f)
            close()
        }
        drawPath(path = lid, color = tint, style = stroke)
        drawCircle(color = tint, radius = minOf(w, h) * 0.16f, center = Offset(w * 0.50f, h * 0.50f))
    }
}

@Composable
private fun SubagentEnterArrowIcon(
    tint: Color,
    modifier: Modifier = Modifier.size(13.dp)
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val stroke = Stroke(width = 1.55.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawLine(
            color = tint,
            start = Offset(w * 0.16f, h * 0.50f),
            end = Offset(w * 0.80f, h * 0.50f),
            strokeWidth = stroke.width,
            cap = StrokeCap.Round
        )
        val head = Path().apply {
            moveTo(w * 0.54f, h * 0.22f)
            lineTo(w * 0.84f, h * 0.50f)
            lineTo(w * 0.54f, h * 0.78f)
        }
        drawPath(path = head, color = tint, style = stroke)
    }
}
