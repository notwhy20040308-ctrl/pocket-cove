package com.lumi.agentpocket

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.annotation.StringRes
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.lumi.agentpocket.R
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.backdrop.Backdrop
import com.kyant.capsule.ContinuousCapsule
import com.kyant.capsule.ContinuousRoundedRectangle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.json.JSONObject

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
internal fun HistoryEmptyOverlay(
    loadingHistory: Boolean,
    loadingHistoryHint: String,
    hasOlder: Boolean,
    nightMode: Boolean,
    onLoadOlder: () -> Unit,
    modifier: Modifier = Modifier,
    isSecondarySession: Boolean = false,
    sessionRunning: Boolean = false,
    liveProgressTitle: String = "",
    liveProgressDetail: String = "",
    onOpenSubagents: (() -> Unit)? = null
) {
    val tokens = rememberAdaptiveSheetTokens(night = nightMode, palette = LocalThemePalette.current)
    val paper = tokens.paper
    val inkMain = tokens.inkMain
    val inkSub = tokens.inkSub
    val showSubagentCard = isSecondarySession && !loadingHistory && !hasOlder
    val boxMod = if (paper) {
        modifier
            .padding(horizontal = if (showSubagentCard) 24.dp else 28.dp)
            .journalCard(night = nightMode, cornerRadius = 8.dp)
    } else if (showSubagentCard) {
        modifier
            .padding(horizontal = 24.dp)
            .liquidGlassTier(
                tier = GlassMaterialTier.FLOATING_GEM,
                shape = ContinuousRoundedRectangle(22.dp),
                night = nightMode,
                elevation = 4.dp
            )
    } else {
        modifier
            .padding(horizontal = 28.dp)
            .liquidGlass(
                shape = ContinuousRoundedRectangle(22.dp),
                night = nightMode,
                style = LiquidGlassStyle.CARD
            )
    }
    Box(modifier = boxMod) {
        if (showSubagentCard) {
            val cardSpec = resolveSubagentEmptyCardSpec(
                sessionRunning = sessionRunning,
                liveProgressTitle = liveProgressTitle,
                liveProgressDetail = liveProgressDetail,
                hasAction = onOpenSubagents != null
            )
            val iconTint = when {
                paper && sessionRunning -> JournalPaper.pine(nightMode)
                paper -> inkSub
                sessionRunning && nightMode -> SubagentRatioDisplay.GLASS_ACTIVE_NIGHT_INK
                sessionRunning -> SubagentRatioDisplay.GLASS_ACTIVE_DAY_INK
                else -> inkMain.copy(alpha = 0.68f)
            }
            val buttonFill = when {
                paper && sessionRunning -> if (nightMode) SubagentRatioDisplay.PAPER_ACTIVE_NIGHT_FILL else SubagentRatioDisplay.PAPER_ACTIVE_DAY_FILL
                paper -> tokens.insetBg
                sessionRunning -> if (nightMode) SubagentRatioDisplay.GLASS_ACTIVE_NIGHT_FILL else SubagentRatioDisplay.GLASS_ACTIVE_DAY_FILL
                nightMode -> Color.White.copy(alpha = 0.09f)
                else -> inkMain.copy(alpha = 0.055f)
            }
            val buttonBorder = when {
                paper && sessionRunning -> if (nightMode) SubagentRatioDisplay.PAPER_ACTIVE_NIGHT_BORDER else SubagentRatioDisplay.PAPER_ACTIVE_DAY_BORDER
                paper -> tokens.edge
                sessionRunning -> if (nightMode) SubagentRatioDisplay.GLASS_ACTIVE_NIGHT_BORDER else SubagentRatioDisplay.GLASS_ACTIVE_DAY_BORDER
                nightMode -> Color.White.copy(alpha = 0.16f)
                else -> inkMain.copy(alpha = 0.11f)
            }
            val buttonInk = when {
                paper && sessionRunning -> JournalPaper.pine(nightMode)
                paper -> inkMain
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
                    paper = paper,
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
                    val btnShape = if (paper) RoundedCornerShape(6.dp) else ContinuousCapsule
                    val actionLabel = stringResource(cardSpec.actionLabelRes)
                    Spacer(Modifier.height(2.dp))
                    Box(
                        modifier = Modifier
                            .clip(btnShape)
                            .background(buttonFill)
                            .border(if (paper) 0.75.dp else 0.65.dp, buttonBorder, btnShape)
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
        } else {
            val loadOlderDesc = stringResource(R.string.chat_load_older_desc)
            Column(
                modifier = Modifier.padding(horizontal = 22.dp, vertical = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                if (loadingHistory) {
                    CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.2.dp, color = MaterialTheme.colorScheme.primary)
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
                        shape = ContinuousCapsule,
                        modifier = Modifier.semantics { contentDescription = loadOlderDesc }
                    ) {
                        Text(stringResource(R.string.chat_continue_search_older), fontWeight = FontWeight.SemiBold)
                    }
                } else {
                    Text(stringResource(R.string.chat_no_visible_messages), fontSize = 13.sp, color = inkMain.copy(alpha = 0.80f))
                }
            }
        }
    }
}

@Composable
internal fun PaperBookmarkJumpTab(
    listState: androidx.compose.foundation.lazy.LazyListState,
    reversedTurns: List<PocketModels.TurnNode>,
    hasHiddenUpdates: Boolean,
    suppressBottomOffsetPill: Boolean = false,
    nightMode: Boolean,
    palette: String,
    bottomPadding: Dp,
    onOpenOutline: () -> Unit,
    onJumpPrevUser: (Int) -> Unit,
    onJumpLatest: () -> Unit,
    modifier: Modifier = Modifier
) {
    val showPill by remember(listState, hasHiddenUpdates, suppressBottomOffsetPill) {
        derivedStateOf {
            ReverseStreamExpandCompensation.shouldShowJumpPill(
                hasHiddenUpdates = hasHiddenUpdates,
                firstVisibleItemIndex = listState.firstVisibleItemIndex,
                firstVisibleItemScrollOffsetPx = listState.firstVisibleItemScrollOffset,
                suppressBottomOffsetOnly = suppressBottomOffsetPill
            )
        }
    }
    val hierarchy = remember(reversedTurns) {
        TurnHierarchy.build(reversedTurns.asReversed().map { it.toHierarchyMessage() })
    }
    val prevUserRevIdx by remember(listState, hierarchy) {
        derivedStateOf {
            val topVisibleIdx = listState.layoutInfo.visibleItemsInfo
                .lastOrNull()?.index ?: listState.firstVisibleItemIndex
            hierarchy.previousMainReverseIndex(topVisibleIdx)
                ?: hierarchy.previousMainReverseIndex(listState.firstVisibleItemIndex)
        }
    }
    val ink = JournalPaper.ink(nightMode)
    val noteEdge = JournalPaper.noteEdge(nightMode)
    val rule = JournalPaper.rule(nightMode)
    val reduceMotion = LocalReduceMotion.current

    AnimatedVisibility(
        visible = showPill,
        enter = if (reduceMotion) fadeIn(tween(90)) else fadeIn(tween(160)) + slideInVertically(tween(180)) { it / 2 },
        exit = if (reduceMotion) fadeOut(tween(80)) else fadeOut(tween(130)) + slideOutVertically(tween(150)) { it / 2 },
        modifier = modifier.padding(end = 12.dp, bottom = bottomPadding)
    ) {
        Box(
            modifier = Modifier
                .journalCard(night = nightMode, cornerRadius = 8.dp, note = true)
                .border(0.8.dp, noteEdge, RoundedCornerShape(8.dp))
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
            ) {
                JumpPrevTurnAction(
                    enabled = prevUserRevIdx != null,
                    tint = ink,
                    disabledTint = JournalPaper.inkMuted(nightMode).copy(alpha = 0.42f),
                    onClick = { prevUserRevIdx?.let(onJumpPrevUser) }
                )
                Box(modifier = Modifier.width(0.6.dp).height(13.dp).background(rule))
                JumpOutlineAction(ink, onOpenOutline)
                Box(modifier = Modifier.width(0.6.dp).height(13.dp).background(rule))
                JumpLatestAction(
                    hasHiddenUpdates = hasHiddenUpdates,
                    tint = ink,
                    badgeColor = JournalPaper.margin(nightMode),
                    onClick = onJumpLatest
                )
            }
        }
    }
}

@Composable
internal fun FloatingJumpPill(
    listState: androidx.compose.foundation.lazy.LazyListState,
    reversedTurns: List<PocketModels.TurnNode>,
    hasHiddenUpdates: Boolean,
    suppressBottomOffsetPill: Boolean = false,
    nightMode: Boolean,
    palette: String = LocalThemePalette.current,
    accent: Color,
    inkMain: Color,
    inkSub: Color,
    bottomPadding: Dp,
    backdrop: Backdrop? = null,
    onOpenOutline: () -> Unit,
    onJumpPrevUser: (Int) -> Unit,
    onJumpLatest: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (TRACE_GLASS) GlassProbe.hit("FloatingJumpPill")
    val showPill by remember(listState, hasHiddenUpdates, suppressBottomOffsetPill) {
        derivedStateOf {
            ReverseStreamExpandCompensation.shouldShowJumpPill(
                hasHiddenUpdates = hasHiddenUpdates,
                firstVisibleItemIndex = listState.firstVisibleItemIndex,
                firstVisibleItemScrollOffsetPx = listState.firstVisibleItemScrollOffset,
                suppressBottomOffsetOnly = suppressBottomOffsetPill
            )
        }
    }
    val hierarchy = remember(reversedTurns) {
        TurnHierarchy.build(reversedTurns.asReversed().map { it.toHierarchyMessage() })
    }
    val prevUserRevIdx by remember(listState, hierarchy) {
        derivedStateOf {
            val topVisibleIdx = listState.layoutInfo.visibleItemsInfo
                .lastOrNull()?.index ?: listState.firstVisibleItemIndex
            hierarchy.previousMainReverseIndex(topVisibleIdx)
                ?: hierarchy.previousMainReverseIndex(listState.firstVisibleItemIndex)
        }
    }
    val jumpSpec = remember(nightMode, palette) {
        resolveFloatingJumpPillGlassSpec(night = nightMode, palette = palette)
    }
    val reduceMotion = LocalReduceMotion.current

    AnimatedVisibility(
        visible = showPill,
        enter = if (reduceMotion) fadeIn(tween(90)) else fadeIn(tween(160)) + slideInVertically(tween(180)) { it / 2 },
        exit = if (reduceMotion) fadeOut(tween(80)) else fadeOut(tween(130)) + slideOutVertically(tween(150)) { it / 2 },
        modifier = modifier.padding(end = 12.dp, bottom = bottomPadding)
    ) {
        Box(
            modifier = Modifier
                .liquidGlassTier(
                    tier = jumpSpec.tier,
                    shape = ContinuousCapsule,
                    night = nightMode,
                    palette = palette,
                    tint = accent,
                    backdrop = backdrop,
                    surfaceCore = jumpSpec.surfaceCore,
                    elevation = jumpSpec.elevationDp.dp
                )
                .composerTopSpecularRim(
                    shape = ContinuousCapsule,
                    night = nightMode,
                    accent = accent
                )
                .glassTouchLumen(
                    shape = ContinuousCapsule,
                    night = nightMode,
                    accent = accent
                )
        ) {
            CompositionLocalProvider(LocalIndication provides GlassChromeIndication(if (nightMode) Color.Black else Color.White)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(
                        horizontal = jumpSpec.horizontalPaddingDp.dp,
                        vertical = jumpSpec.verticalPaddingDp.dp
                    )
                ) {
                    JumpPrevTurnAction(
                        enabled = prevUserRevIdx != null,
                        tint = inkMain,
                        disabledTint = inkSub.copy(alpha = 0.36f),
                        onClick = { prevUserRevIdx?.let(onJumpPrevUser) }
                    )
                    Box(
                        modifier = Modifier
                            .width(jumpSpec.dividerWidthDp.dp)
                            .height(jumpSpec.dividerHeightDp.dp)
                            .background(inkSub.copy(alpha = jumpSpec.dividerAlpha))
                    )
                    JumpOutlineAction(ink = inkMain, onOpenOutline = onOpenOutline)
                    Box(
                        modifier = Modifier
                            .width(jumpSpec.dividerWidthDp.dp)
                            .height(jumpSpec.dividerHeightDp.dp)
                            .background(inkSub.copy(alpha = jumpSpec.dividerAlpha))
                    )
                    JumpLatestAction(
                        hasHiddenUpdates = hasHiddenUpdates,
                        tint = inkMain,
                        badgeColor = DreamColors.Live,
                        onClick = onJumpLatest
                    )
                }
            }
        }
    }
}

internal data class FloatingJumpPillGlassSpec(
    val tier: GlassMaterialTier,
    val elevationDp: Float,
    val usesOpaquePanelCore: Boolean,
    val surfaceCore: Color,
    val horizontalPaddingDp: Float,
    val verticalPaddingDp: Float,
    val dividerWidthDp: Float,
    val dividerHeightDp: Float,
    val dividerAlpha: Float,
    val palette: String,
    val accentTint: Color,
)

internal fun resolveFloatingJumpPillGlassSpec(
    night: Boolean,
    palette: String,
): FloatingJumpPillGlassSpec = FloatingJumpPillGlassSpec(
    tier = GlassMaterialTier.FLOATING_ISLAND,
    elevationDp = if (night) 10f else 12f,
    usesOpaquePanelCore = false,
    surfaceCore = Color.Unspecified,
    horizontalPaddingDp = 5f,
    verticalPaddingDp = 3f,
    dividerWidthDp = 0.5f,
    dividerHeightDp = 13f,
    dividerAlpha = if (night) 0.14f else 0.12f,
    palette = palette,
    accentTint = DreamColors.themeAccent(palette, night),
)

internal data class AttachmentBubbleVisualSpec(
    val paper: Boolean,
    val glassTier: GlassMaterialTier?,
    val containerFill: Color,
    val borderColor: Color,
    val borderWidthDp: Float,
    val imageCornerRadiusDp: Float,
    val fileCornerRadiusDp: Float,
    val iconTint: Color,
    val accentTint: Color,
    val primaryInk: Color,
    val secondaryInk: Color,
    val loaderTrackColor: Color,
)

/**
 * Pure dual-skin visual token resolver for chat attachment placeholders & file chips (ISS-212).
 * - Liquid Glass: neutral [GlassMaterialTier.INLAY_CONTROL] translucent inlay with hairline pearlescent rim.
 * - Paper Journal: warm [JournalPaper.note] stationery stock with [JournalPaper.noteEdge] rule and `8.dp` corners
 *   (strictly 0 [GlassProbe] hits).
 */
internal fun resolveAttachmentBubbleVisualSpec(
    paper: Boolean,
    night: Boolean,
    palette: String,
    onAccentSurface: Boolean = false,
): AttachmentBubbleVisualSpec {
    if (paper) {
        return AttachmentBubbleVisualSpec(
            paper = true,
            glassTier = null,
            containerFill = JournalPaper.note(night),
            borderColor = JournalPaper.noteEdge(night),
            borderWidthDp = 0.75f,
            imageCornerRadiusDp = 8f,
            fileCornerRadiusDp = 8f,
            iconTint = JournalPaper.stamp(palette, night),
            accentTint = JournalPaper.margin(night),
            primaryInk = JournalPaper.ink(night),
            secondaryInk = JournalPaper.inkMuted(night),
            loaderTrackColor = JournalPaper.rule(night),
        )
    }
    if (onAccentSurface) {
        return AttachmentBubbleVisualSpec(
            paper = false,
            glassTier = GlassMaterialTier.INLAY_CONTROL,
            containerFill = Color.White.copy(alpha = if (night) 0.14f else 0.18f),
            borderColor = Color.White.copy(alpha = if (night) 0.28f else 0.36f),
            borderWidthDp = 0.65f,
            imageCornerRadiusDp = 14f,
            fileCornerRadiusDp = 11f,
            iconTint = Color.White.copy(alpha = 0.94f),
            accentTint = Color.White.copy(alpha = 0.86f),
            primaryInk = Color.White.copy(alpha = 0.94f),
            secondaryInk = Color.White.copy(alpha = 0.76f),
            loaderTrackColor = Color.White.copy(alpha = 0.22f),
        )
    }
    val inlaySpec = resolveGlassMaterialSpec(
        tier = GlassMaterialTier.INLAY_CONTROL,
        night = night,
        palette = palette,
    )
    val inkMain = DreamColors.inkPrimary(night, palette)
    val inkSub = DreamColors.inkSecondary(night, palette)
    val containerFill = if (night) {
        Color.White.copy(alpha = 0.085f)
    } else {
        lerp(Color.White, inlaySpec.inlayFill, 0.36f).copy(alpha = 0.56f)
    }
    val borderColor = if (night) {
        Color.White.copy(alpha = 0.16f)
    } else {
        lerp(inkMain, Color.White, 0.70f).copy(alpha = 0.34f)
    }
    return AttachmentBubbleVisualSpec(
        paper = false,
        glassTier = GlassMaterialTier.INLAY_CONTROL,
        containerFill = containerFill,
        borderColor = borderColor,
        borderWidthDp = 0.65f,
        imageCornerRadiusDp = 14f,
        fileCornerRadiusDp = 11f,
        iconTint = inlaySpec.accentTint,
        accentTint = inlaySpec.accentTint,
        primaryInk = inkMain.copy(alpha = 0.90f),
        secondaryInk = inkSub.copy(alpha = 0.80f),
        loaderTrackColor = inkMain.copy(alpha = if (night) 0.16f else 0.11f),
    )
}

private fun Modifier.paperAttachmentContainer(
    spec: AttachmentBubbleVisualSpec,
    cornerRadius: Dp,
): Modifier {
    val shape = RoundedCornerShape(cornerRadius)
    return this
        .clip(shape)
        .background(spec.containerFill)
        .border(spec.borderWidthDp.dp, spec.borderColor, shape)
}

@Composable
private fun Modifier.liquidGlassAttachmentContainer(
    spec: AttachmentBubbleVisualSpec,
    nightMode: Boolean,
    palette: String,
    cornerRadius: Dp,
): Modifier {
    val shape = ContinuousRoundedRectangle(cornerRadius)
    return this
        .liquidGlassTier(
            tier = GlassMaterialTier.INLAY_CONTROL,
            shape = shape,
            night = nightMode,
            palette = palette,
            surfaceCore = spec.containerFill,
        )
        .border(spec.borderWidthDp.dp, spec.borderColor, shape)
}

@Composable
internal fun AttachmentBubbleItem(
    att: JSONObject,
    resources: ChatResources,
    onImageTap: (SharedAttachment) -> Unit,
    nightMode: Boolean = false,
    palette: String = LocalThemePalette.current,
    onAccentSurface: Boolean = false,
) {
    val paper = LocalChatSurfaces.current.isPaperSurface
    val spec = remember(paper, nightMode, palette, onAccentSurface) {
        resolveAttachmentBubbleVisualSpec(
            paper = paper,
            night = nightMode,
            palette = palette,
            onAccentSurface = onAccentSurface,
        )
    }
    val attId = att.displayField("id")
    val name = att.displayField("name").ifBlank { stringResource(R.string.chat_attachment_fallback_name) }
    val viewOriginalDesc = stringResource(R.string.chat_attachment_view_original_desc)
    val viewOriginalNamedDesc = stringResource(R.string.chat_attachment_view_original_named_desc, name)
    val viewAttachmentNamedDesc = stringResource(R.string.chat_attachment_view_file_named_desc, name)
    val mediaType = att.displayField("mediaType")
    val kind = att.displayField("kind").ifBlank { if (mediaType.startsWith("image/")) "image" else "file" }
    val url = att.displayField("url").ifBlank { if (attId.isNotEmpty()) "/api/attachments/$attId" else "" }
    val thumbUrl = att.displayField("thumbUrl").ifBlank { url }
    if (kind == "image" && thumbUrl.isNotEmpty()) {
        var bmp by remember(thumbUrl) { mutableStateOf<Bitmap?>(null) }
        var loading by remember(thumbUrl) { mutableStateOf(true) }
        var failed by remember(thumbUrl) { mutableStateOf(false) }
        var retryKey by remember(thumbUrl) { mutableIntStateOf(0) }
        LaunchedEffect(thumbUrl, retryKey) {
            loading = true
            failed = false
            val loaded = withContext(Dispatchers.IO) { runCatching { resources.thumbnail(thumbUrl) }.getOrNull() }
            bmp = loaded
            failed = loaded == null
            loading = false
        }
        val imageContainer = if (paper) {
            Modifier.paperAttachmentContainer(spec, spec.imageCornerRadiusDp.dp)
        } else {
            Modifier.liquidGlassAttachmentContainer(spec, nightMode, palette, spec.imageCornerRadiusDp.dp)
        }
        Box(
            modifier = Modifier
                .size(width = 200.dp, height = 136.dp)
                .then(imageContainer)
                .semantics { contentDescription = viewOriginalDesc }
                .clickable {
                    if (failed) retryKey++
                    if (url.isNotEmpty()) onImageTap(SharedAttachment(name, url, mediaType.ifBlank { "image/jpeg" }))
                },
            contentAlignment = Alignment.Center,
        ) {
            when {
                bmp != null -> Image(
                    bitmap = bmp!!.asImageBitmap(),
                    contentDescription = viewOriginalNamedDesc,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
                loading -> AttachmentImageLoadingPlaceholder(spec = spec)
                else -> Column(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    AttachmentImageFrameIcon(
                        tint = spec.iconTint,
                        accentTint = spec.accentTint,
                        modifier = Modifier.size(24.dp),
                    )
                    Text(
                        text = name,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = spec.primaryInk,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                    )
                    Text(
                        text = stringResource(R.string.chat_attachment_load_failed_retry),
                        fontSize = 10.5.sp,
                        color = spec.secondaryInk,
                        maxLines = 1,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    } else {
        val fileContainer = if (paper) {
            Modifier.paperAttachmentContainer(spec, spec.fileCornerRadiusDp.dp)
        } else {
            Modifier.liquidGlassAttachmentContainer(spec, nightMode, palette, spec.fileCornerRadiusDp.dp)
        }
        Row(
            modifier = Modifier
                .then(fileContainer)
                .semantics { contentDescription = viewAttachmentNamedDesc }
                .clickable(enabled = url.isNotEmpty()) {
                    onImageTap(SharedAttachment(name, url, mediaType))
                }
                .padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            AttachmentDocumentFoldIcon(
                tint = spec.iconTint,
                accentTint = spec.accentTint,
                modifier = Modifier.size(15.dp),
            )
            Text(
                text = name,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = spec.primaryInk,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun AttachmentImageLoadingPlaceholder(
    spec: AttachmentBubbleVisualSpec,
) {
    val reduceMotion = LocalReduceMotion.current
    val pulseAlpha = if (!reduceMotion) {
        val transition = rememberInfiniteTransition(label = "attachmentImagePulse")
        val a by transition.animateFloat(
            initialValue = 0.44f,
            targetValue = 0.84f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1050, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "attachmentFrameBreath",
        )
        a
    } else {
        0.68f
    }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            AttachmentImageFrameIcon(
                tint = spec.iconTint.copy(alpha = spec.iconTint.alpha * pulseAlpha),
                accentTint = spec.accentTint.copy(alpha = spec.accentTint.alpha * pulseAlpha),
                modifier = Modifier.size(22.dp),
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            AttachmentSoftLoadingIndicator(
                tint = spec.iconTint,
                trackColor = spec.loaderTrackColor,
                modifier = Modifier.size(13.dp),
            )
            Text(
                text = stringResource(R.string.chat_attachment_loading_image),
                fontSize = 10.5.sp,
                color = spec.secondaryInk,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun AttachmentSoftLoadingIndicator(
    tint: Color,
    trackColor: Color,
    modifier: Modifier = Modifier,
) {
    val reduceMotion = LocalReduceMotion.current
    val staticAngle = remember { mutableFloatStateOf(-45f) }
    val angleState: State<Float> = if (!reduceMotion) {
        val transition = rememberInfiniteTransition(label = "attachmentSoftSpin")
        transition.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 980, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "attachmentSoftSpinAngle",
        )
    } else {
        staticAngle
    }
    Canvas(modifier = modifier) {
        val angle = angleState.value
        val strokeWidth = 1.45.dp.toPx()
        val inset = strokeWidth * 0.5f
        val arcSize = Size(size.width - strokeWidth, size.height - strokeWidth)
        val topLeft = Offset(inset, inset)
        drawArc(
            color = trackColor,
            startAngle = 0f,
            sweepAngle = 360f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = Stroke(width = strokeWidth, cap = StrokeCap.Round),
        )
        drawArc(
            color = tint.copy(alpha = tint.alpha * 0.86f),
            startAngle = angle,
            sweepAngle = 108f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = Stroke(width = strokeWidth, cap = StrokeCap.Round),
        )
    }
}

@Composable
private fun AttachmentImageFrameIcon(
    tint: Color,
    accentTint: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val sw = 1.4.dp.toPx()
        val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val pad = sw * 0.7f
        drawRoundRect(
            color = tint,
            topLeft = Offset(pad, pad + h * 0.06f),
            size = Size(w - pad * 2f, h - pad * 2f - h * 0.12f),
            cornerRadius = CornerRadius(2.6.dp.toPx(), 2.6.dp.toPx()),
            style = stroke,
        )
        // Subtle sun dot
        drawCircle(
            color = accentTint,
            radius = w * 0.085f,
            center = Offset(w * 0.69f, h * 0.34f),
        )
        // Crisp mountain ridge silhouette
        val ridge = Path().apply {
            moveTo(w * 0.16f, h * 0.74f)
            lineTo(w * 0.38f, h * 0.48f)
            lineTo(w * 0.56f, h * 0.66f)
            lineTo(w * 0.68f, h * 0.54f)
            lineTo(w * 0.84f, h * 0.74f)
        }
        drawPath(path = ridge, color = tint, style = stroke)
    }
}

@Composable
private fun AttachmentDocumentFoldIcon(
    tint: Color,
    accentTint: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val sw = 1.35.dp.toPx()
        val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val left = w * 0.18f
        val right = w * 0.82f
        val top = h * 0.10f
        val bottom = h * 0.90f
        val fold = w * 0.24f

        val page = Path().apply {
            moveTo(left, top)
            lineTo(right - fold, top)
            lineTo(right, top + fold)
            lineTo(right, bottom)
            lineTo(left, bottom)
            close()
        }
        drawPath(path = page, color = tint, style = stroke)

        val corner = Path().apply {
            moveTo(right - fold, top)
            lineTo(right - fold, top + fold)
            lineTo(right, top + fold)
        }
        drawPath(path = corner, color = accentTint, style = stroke)

        drawLine(
            color = tint.copy(alpha = tint.alpha * 0.82f),
            start = Offset(w * 0.32f, h * 0.56f),
            end = Offset(w * 0.68f, h * 0.56f),
            strokeWidth = sw * 0.9f,
            cap = StrokeCap.Round,
        )
        drawLine(
            color = tint.copy(alpha = tint.alpha * 0.68f),
            start = Offset(w * 0.32f, h * 0.72f),
            end = Offset(w * 0.58f, h * 0.72f),
            strokeWidth = sw * 0.9f,
            cap = StrokeCap.Round,
        )
    }
}

/**
 * Isolated recomposition scope for smooth frame-paced streaming text reveal.
 * Runs a 60Hz `withFrameNanos` pacer ONLY while this single bubble is actively streaming or
 * draining its remaining buffer, so sibling bubbles and the parent LazyColumn never recompose.
 */
@Composable
internal fun PacedStreamingMessageBody(
    sessionId: String,
    messageId: String,
    fullText: String,
    status: String,
    isUser: Boolean,
    canStreamLive: Boolean = true,
    pacePreset: StreamingRenderPacer.PacePreset,
    freezeDisplay: Boolean,
    nightMode: Boolean,
    palette: String = "mint",
    xmlTagRules: List<XmlTagRule> = RichTagParser.DEFAULT_RULES,
    accent: Color,
    inkSub: Color,
    richRefs: List<PocketModels.RichMediaRef> = emptyList(),
    onOpenExternalLink: ((String) -> Unit)? = null,
    isSecondarySession: Boolean = false
) {
    // Only pace genuinely live incoming deltas AFTER this bubble mounts on an ACTIVE chat's bottom tail.
    // Never replay typewriter animation on already-generated text, completed ("final") replies, or idle sessions.
    val isCurrentlyStreaming = canStreamLive && status == "streaming"
    var observedStreaming by remember(messageId) { mutableStateOf(isCurrentlyStreaming) }
    if (isCurrentlyStreaming && !observedStreaming) {
        observedStreaming = true
    }

    val shouldPace = StreamingRenderPacer.shouldPaceMessage(
        isUser = isUser,
        status = if (isCurrentlyStreaming) "streaming" else "final",
        preset = pacePreset,
        wasObservedStreaming = observedStreaming && isCurrentlyStreaming
    )

    // Always start revealedCount at the text length ALREADY present when the bubble mounts,
    // and snap immediately if an empty placeholder jumps directly to a large pre-generated block (> 80 chars).
    var revealedCount by remember(messageId) { mutableIntStateOf(fullText.length) }
    if (!isCurrentlyStreaming && !freezeDisplay && revealedCount != fullText.length) {
        revealedCount = fullText.length
    } else if (revealedCount == 0 && fullText.length > 80) {
        revealedCount = fullText.length
    }
    var frozenRawLimit by remember(messageId) { mutableIntStateOf(-1) }
    if (freezeDisplay && !shouldPace && isCurrentlyStreaming) {
        if (frozenRawLimit < 0) frozenRawLimit = fullText.length
    } else if (!freezeDisplay && frozenRawLimit >= 0) {
        frozenRawLimit = -1
    }

    // Keep latest inputs accessible inside the frame loop without restarting the coroutine on every chunk
    val latestFullText by rememberUpdatedState(fullText)
    val latestIsStreaming by rememberUpdatedState(isCurrentlyStreaming)
    val latestPreset by rememberUpdatedState(pacePreset)
    val latestFreezeDisplay by rememberUpdatedState(freezeDisplay)

    LaunchedEffect(messageId, shouldPace, pacePreset) {
        if (!shouldPace) {
            revealedCount = latestFullText.length
            return@LaunchedEffect
        }
        if (revealedCount > latestFullText.length) {
            revealedCount = latestFullText.length
        }
        var lastFrameNs = 0L
        var carry = 0.0
        while (true) {
            val target = latestFullText
            val targetLen = target.length
            if (!latestIsStreaming) {
                // Once the server marks the message final, show the full completed reply immediately.
                revealedCount = targetLen
                break
            }
            if (revealedCount > targetLen) {
                revealedCount = targetLen
                carry = 0.0
            }
            val backlog = targetLen - revealedCount
            if (latestFreezeDisplay || backlog <= 0) {
                lastFrameNs = 0L
                val displayedLen = revealedCount
                snapshotFlow {
                    Triple(latestFullText.length, latestFreezeDisplay, latestIsStreaming)
                }.first { (len, isFrozen, isStreaming) ->
                    !isStreaming || (!isFrozen && len != displayedLen)
                }
                continue
            }
            val frameNs = withFrameNanos { it }
            val dtMs = if (lastFrameNs == 0L) 16L else ((frameNs - lastFrameNs) / 1_000_000L).coerceIn(4L, 120L)
            lastFrameNs = frameNs
            val (step, nextCarry) = StreamingRenderPacer.computeFrameAdvance(
                preset = latestPreset,
                backlogChars = backlog,
                dtMs = dtMs,
                isFinal = false,
                fractionalCarry = carry
            )
            carry = nextCarry
            if (step > 0 && !latestFreezeDisplay) {
                revealedCount = StreamingRenderPacer.advanceSafeIndex(target, revealedCount, step)
            }
        }
    }

    val effectiveCount = when {
        !shouldPace && freezeDisplay && frozenRawLimit >= 0 -> frozenRawLimit.coerceIn(0, fullText.length)
        !shouldPace -> fullText.length
        else -> revealedCount.coerceIn(0, fullText.length)
    }
    val shownText = if (effectiveCount >= fullText.length) fullText else fullText.substring(0, effectiveCount)
    val activelyStreaming = shouldPace && !freezeDisplay && (status == "streaming" || effectiveCount < fullText.length)

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (shownText.isNotEmpty()) {
            if (!isUser) {
                RichParsedMarkdownBody(
                    text = shownText,
                    rules = xmlTagRules,
                    nightMode = nightMode,
                    palette = palette,
                    accent = accent,
                    onAccentSurface = false,
                    stableKey = messageId,
                    isStreaming = activelyStreaming,
                    richRefs = if (!activelyStreaming && shownText.length == fullText.length) richRefs else emptyList(),
                    onOpenExternalLink = onOpenExternalLink
                )
            } else {
                CollapsibleUserMessage(
                    messageKey = "$sessionId:$messageId",
                    text = shownText,
                    isSecondarySession = isSecondarySession
                ) {
                    ChatMarkdown(
                        content = shownText,
                        nightMode = nightMode,
                        accent = accent,
                        onAccentSurface = !LocalChatSurfaces.current.isPaperSurface,
                        stableKey = messageId,
                        isStreaming = activelyStreaming,
                        onOpenExternalLink = onOpenExternalLink
                    )
                }
            }
        }
        if (activelyStreaming) {
            val remaining = (fullText.length - effectiveCount).coerceAtLeast(0)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.padding(top = 2.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(5.5.dp)
                        .clip(CircleShape)
                        .background(accent.copy(alpha = 0.82f))
                )
                Text(
                    text = if (remaining > 40) stringResource(R.string.chat_streaming_smooth_pace, pacePreset.label) else stringResource(R.string.chat_streaming_outputting),
                    fontSize = 10.sp,
                    color = inkSub.copy(alpha = 0.78f)
                )
                if (remaining > 60) {
                    Text(
                        text = stringResource(R.string.chat_streaming_expand_now),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = accent,
                        modifier = Modifier.clickable { revealedCount = fullText.length }
                    )
                }
            }
        }
    }
}

@Composable
internal fun PlatformMetaBadgePill(
    badge: MessageMetaBadge,
    nightMode: Boolean,
    accent: Color,
    inkSub: Color
) {
    if (TRACE_GLASS) GlassProbe.hit("PlatformMetaBadgePill")
    val col = when (badge.tone) {
        MessageMetaBadge.BadgeTone.ACCENT -> accent
        MessageMetaBadge.BadgeTone.WARN -> DreamColors.Warn
        MessageMetaBadge.BadgeTone.LIVE -> DreamColors.Live
        MessageMetaBadge.BadgeTone.DANGER -> DreamColors.Danger
        MessageMetaBadge.BadgeTone.NEUTRAL -> inkSub
    }
    Box(
        modifier = Modifier
            .clip(ContinuousCapsule)
            .background(col.copy(alpha = if (nightMode) 0.18f else 0.11f))
            .border(0.65.dp, col.copy(alpha = if (nightMode) 0.34f else 0.24f), ContinuousCapsule)
            .padding(horizontal = 6.5.dp, vertical = 1.5.dp)
    ) {
        Text(
            text = badge.localizedLabel(),
            fontSize = 9.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = col,
            maxLines = 1
        )
    }
}

private fun JSONObject.displayField(key: String) = if (isNull(key)) "" else optString(key, "")
