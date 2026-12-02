package com.lumi.agentpocket

import androidx.compose.animation.*
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.capsule.ContinuousCapsule
import com.kyant.capsule.ContinuousRoundedRectangle
import com.lumi.agentpocket.R

internal fun slashMaterial(paper: Boolean, night: Boolean, palette: String) =
    AdaptiveMenuTokens.resolve(paper, night, palette).let { spec ->
        spec.copy(
            containerTopColor = spec.containerTopColor.copy(alpha = 1f),
            containerBottomColor = spec.containerBottomColor.copy(alpha = 1f),
            accentColor = lerp(spec.textPrimary, spec.accentColor, if (night) .22f else .34f),
            pressHighlightColor = if (night && !paper) Color.White.copy(alpha = .045f) else spec.pressHighlightColor
        )
    }

internal fun slashPaletteMaxHeightDp(screenHeightDp: Float, keyboardHeightDp: Float): Float {
    val viewport = (screenHeightDp - keyboardHeightDp).coerceAtLeast(0f)
    return ((viewport - 140f) * 0.58f).coerceIn(132f, 340f)
}

internal fun slashSyncNoticeText(status: SlashSyncStatus, hasCachedCommands: Boolean = false): String? = when (status.state) {
    SlashSyncState.LOADING -> "正在同步平台命令…"
    SlashSyncState.ROUTE_UNSUPPORTED -> status.detail + "未开放命令目录" +
        if (hasCachedCommands) " · 显示上次同步" else ""
    SlashSyncState.ERROR -> listOf("平台命令同步失败", status.detail).filter { it.isNotBlank() }.joinToString(" · ")
    SlashSyncState.IDLE, SlashSyncState.READY -> null
}

@Composable
private fun localizedSlashCategoryLabel(category: SlashCategory): String = when (category) {
    SlashCategory.ALL -> stringResource(R.string.common_all)
    SlashCategory.FREQUENT -> stringResource(R.string.slash_cat_frequent)
    SlashCategory.PLATFORM -> stringResource(R.string.slash_cat_platform)
    SlashCategory.LOCAL -> stringResource(R.string.slash_cat_local)
    SlashCategory.SKILL -> stringResource(R.string.slash_cat_skill)
    SlashCategory.WORKFLOW -> stringResource(R.string.slash_cat_workflow)
    SlashCategory.PROMPT -> stringResource(R.string.slash_cat_prompt)
}

@Composable
private fun localizedSlashCommandBadge(cmd: SlashCommand): String = when {
    cmd.local -> stringResource(R.string.chat_slash_section_local)
    cmd.source == "workflow" -> stringResource(R.string.chat_slash_section_workflow)
    cmd.source == "prompt" -> stringResource(R.string.chat_slash_section_prompt)
    cmd.source == "skill" -> stringResource(R.string.chat_slash_section_skill)
    else -> stringResource(R.string.chat_slash_section_platform)
}

@Composable
private fun localizedSlashSyncNoticeText(status: SlashSyncStatus, hasCachedCommands: Boolean): String? = when (status.state) {
    SlashSyncState.LOADING -> stringResource(R.string.chat_slash_sync_loading)
    SlashSyncState.ROUTE_UNSUPPORTED -> if (hasCachedCommands) {
        stringResource(R.string.chat_slash_sync_unsupported_cached, status.detail)
    } else {
        stringResource(R.string.chat_slash_sync_unsupported, status.detail)
    }
    SlashSyncState.ERROR -> {
        val base = stringResource(R.string.chat_slash_sync_failed)
        if (status.detail.isNotBlank()) "$base · ${status.detail}" else base
    }
    SlashSyncState.IDLE, SlashSyncState.READY -> null
}

private fun slashHighlight(label: String, token: String, spec: AdaptiveMenuSpec) = buildAnnotatedString {
    append(label)
    val start = label.indexOf(token, ignoreCase = true)
    if (token.isNotEmpty() && start >= 0) addStyle(
        SpanStyle(
            color = spec.accentColor,
            background = spec.accentColor.copy(alpha = .10f)
        ),
        start,
        start + token.length
    )
}

@Composable
internal fun SlashCommandPalette(
    visible: Boolean,
    spec: AdaptiveMenuSpec,
    rows: List<SlashCommand>,
    totalCount: Int,
    token: String,
    selected: Int,
    categories: List<SlashCategory>,
    activeCategory: SlashCategory,
    onSelectCategory: (SlashCategory) -> Unit,
    syncStatus: SlashSyncStatus,
    hasCachedCommands: Boolean,
    onRetrySync: () -> Unit,
    available: (SlashCommand) -> Boolean,
    choose: (SlashCommand) -> Unit,
    canSendLiteral: Boolean,
    literal: () -> Unit
) {
    val spring = spring<androidx.compose.ui.unit.IntSize>(dampingRatio = if (spec.paper) .95f else .86f, stiffness = 640f)
    AnimatedVisibility(
        visible,
        enter = expandVertically(spring, expandFrom = Alignment.Bottom),
        exit = shrinkVertically(spring, shrinkTowards = Alignment.Bottom)
    ) {
        val shape = if (spec.paper) RoundedCornerShape(8.dp) else ContinuousRoundedRectangle(20.dp)
        val surface = if (spec.paper) {
            Modifier.journalCard(spec.night, cornerRadius = 8.dp, stackedShadow = false)
                .border(.5.dp, spec.dividerColor, shape)
        } else {
            Modifier.background(Brush.verticalGradient(listOf(spec.containerTopColor, spec.containerBottomColor)))
                .border(.85.dp, Brush.verticalGradient(listOf(spec.borderTopColor, spec.borderMidColor, spec.borderBottomColor)), shape)
        }
        val list = rememberLazyListState()
        LaunchedEffect(selected, token, activeCategory, hasCachedCommands) {
            if (rows.isNotEmpty()) list.scrollToItem(selected.coerceIn(rows.indices))
        }
        val showCategories = token.isEmpty() && categories.isNotEmpty()
        Column(Modifier.fillMaxWidth().padding(bottom = 6.dp).clip(shape).then(surface)) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                val section = when {
                    token.isNotEmpty() -> stringResource(R.string.chat_slash_section_matching)
                    showCategories -> if (activeCategory == SlashCategory.ALL) {
                        stringResource(R.string.chat_slash_section_all)
                    } else {
                        localizedSlashCategoryLabel(activeCategory)
                    }
                    else -> when (rows.getOrNull(list.firstVisibleItemIndex)?.let { if (it.local) "local" else it.source }) {
                        "local" -> stringResource(R.string.chat_slash_section_local)
                        "workflow" -> stringResource(R.string.chat_slash_section_workflow)
                        "prompt" -> stringResource(R.string.chat_slash_section_prompt)
                        "skill" -> stringResource(R.string.chat_slash_section_skill)
                        else -> stringResource(R.string.chat_slash_section_platform)
                    }
                }
                Text(
                    text = if (spec.paper) stringResource(R.string.chat_slash_paper_index_prefix, section) else section,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = spec.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val countLabel = if (rows.size == totalCount || totalCount <= 0) "${rows.size}" else "${rows.size}/$totalCount"
                Text(
                    text = countLabel,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = spec.textSecondary,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                    modifier = Modifier
                        .background(
                            if (spec.paper) JournalPaper.inset(spec.night)
                            else spec.textPrimary.copy(alpha = if (spec.night) 0.08f else 0.055f),
                            if (spec.paper) RoundedCornerShape(3.dp) else ContinuousCapsule
                        )
                        .padding(horizontal = 5.dp, vertical = 1.dp)
                )
                Spacer(Modifier.weight(1f))
                if (canSendLiteral) {
                    Text(
                        text = stringResource(R.string.chat_slash_send_literal),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        color = spec.textSecondary,
                        modifier = Modifier
                            .clip(if (spec.paper) RoundedCornerShape(4.dp) else ContinuousCapsule)
                            .clickable(enabled = visible, onClick = literal)
                            .padding(horizontal = 4.dp, vertical = 2.dp)
                    )
                }
            }

            if (showCategories) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(start = 12.dp, end = 12.dp, bottom = 7.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    categories.forEach { category ->
                        val isSelected = category == activeCategory
                        val chipShape = if (spec.paper) RoundedCornerShape(4.dp) else ContinuousCapsule
                        val chipMod = if (spec.paper) {
                            if (isSelected) {
                                Modifier.journalStamp(spec.night, spec.accentColor, selected = true, cornerRadius = 4.dp)
                            } else {
                                Modifier.background(JournalPaper.card(spec.night), chipShape)
                                    .border(0.6.dp, spec.dividerColor, chipShape)
                            }
                        } else {
                            Modifier.background(
                                if (isSelected) spec.accentColor.copy(alpha = 0.10f)
                                else spec.textPrimary.copy(alpha = if (spec.night) 0.06f else 0.045f),
                                chipShape
                            )
                        }
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .height(26.dp)
                                .clip(chipShape)
                                .then(chipMod)
                                .clickable(enabled = visible) { onSelectCategory(category) }
                                .padding(horizontal = 10.dp)
                        ) {
                            Text(
                                text = localizedSlashCategoryLabel(category),
                                fontSize = 11.5.sp,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                color = if (isSelected) spec.accentColor else spec.textSecondary,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }
            }

            if (rows.isEmpty()) {
                Text(
                    text = stringResource(R.string.chat_slash_no_matches),
                    color = spec.textSecondary,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                )
            } else {
                val density = androidx.compose.ui.platform.LocalDensity.current
                val keyboardDp = with(density) { WindowInsets.ime.getBottom(this).toDp().value }
                val screenHeightDp = LocalConfiguration.current.screenHeightDp.toFloat()
                val maxHeight = slashPaletteMaxHeightDp(screenHeightDp, keyboardDp).dp
                val canScrollDown by remember { derivedStateOf { list.canScrollForward } }
                Box(Modifier.fillMaxWidth()) {
                    LazyColumn(state = list, modifier = Modifier.fillMaxWidth().heightIn(max = maxHeight)) {
                        itemsIndexed(rows, key = { _, row -> row.id }) { index, row ->
                            val enabled = available(row)
                            Column(
                                Modifier
                                    .fillMaxWidth()
                                    .background(if (index == selected) spec.pressHighlightColor else Color.Transparent)
                                    .clickable(enabled = visible && enabled) { choose(row) }
                            ) {
                                Box(Modifier.fillMaxWidth().height(.5.dp).background(spec.dividerColor))
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 50.dp)
                                        .padding(horizontal = 12.dp, vertical = 7.dp),
                                    verticalArrangement = Arrangement.Center
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = slashHighlight("/" + row.name, token, spec),
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 14.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            color = if (enabled) spec.textPrimary else spec.textSecondary,
                                            modifier = Modifier.weight(1f)
                                        )
                                        val rawBadge = localizedSlashCommandBadge(row)
                                        val badge = if (enabled) rawBadge else stringResource(R.string.chat_slash_badge_view_only, rawBadge)
                                        val badgeShape = if (spec.paper) RoundedCornerShape(3.dp) else ContinuousCapsule
                                        Text(
                                            text = badge,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = if (enabled) spec.accentColor else spec.textSecondary,
                                            maxLines = 1,
                                            softWrap = false,
                                            modifier = Modifier
                                                .then(
                                                    if (spec.paper) {
                                                        Modifier.border(.5.dp, spec.accentColor.copy(alpha = .32f), badgeShape)
                                                    } else {
                                                        Modifier.background(spec.accentColor.copy(alpha = .08f), badgeShape)
                                                    }
                                                )
                                                .padding(horizontal = 5.dp, vertical = 1.dp)
                                        )
                                    }
                                    if (row.description.isNotBlank()) {
                                        Spacer(Modifier.height(2.dp))
                                        Text(
                                            text = slashHighlight(row.description, token, spec),
                                            fontSize = 12.sp,
                                            lineHeight = 16.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            color = spec.textSecondary,
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                    }
                                }
                            }
                        }
                    }
                    if (canScrollDown) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth()
                                .height(22.dp)
                                .background(
                                    Brush.verticalGradient(
                                        listOf(Color.Transparent, spec.containerBottomColor.copy(alpha = 0.94f))
                                    )
                                )
                        )
                    }
                }
            }

            val syncNotice = localizedSlashSyncNoticeText(syncStatus, hasCachedCommands)
            if (syncNotice != null) {
                val retrySyncDesc = stringResource(R.string.chat_slash_retry_sync_desc)
                Box(Modifier.fillMaxWidth().height(.5.dp).background(spec.dividerColor))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (syncStatus.state == SlashSyncState.LOADING) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(12.dp),
                            strokeWidth = 1.6.dp,
                            color = spec.accentColor
                        )
                    }
                    Text(
                        text = syncNotice,
                        fontSize = 11.5.sp,
                        color = spec.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    if (syncStatus.state == SlashSyncState.ROUTE_UNSUPPORTED || syncStatus.state == SlashSyncState.ERROR) {
                        val retryShape = if (spec.paper) RoundedCornerShape(4.dp) else ContinuousCapsule
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(26.dp)
                                .clip(retryShape)
                                .then(
                                    if (spec.paper) Modifier.journalIconButton(spec.night, cornerRadius = 4.dp)
                                    else Modifier.background(spec.accentColor.copy(alpha = 0.09f), retryShape)
                                )
                                .semantics { contentDescription = retrySyncDesc }
                                .clickable(enabled = visible, onClick = onRetrySync)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = null,
                                tint = spec.accentColor,
                                modifier = Modifier.size(14.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun SlashActionStrip(
    spec: AdaptiveMenuSpec,
    text: String,
    action: String?,
    click: () -> Unit,
    cancel: (() -> Unit)? = null,
    leadingAction: Boolean = false
) {
    val shape = if (spec.paper) RoundedCornerShape(6.dp) else ContinuousRoundedRectangle(16.dp)
    val stripMod = if (spec.paper) {
        Modifier.journalCard(spec.night, cornerRadius = 6.dp, stackedShadow = false)
            .border(.5.dp, spec.dividerColor, shape)
    } else {
        Modifier.background(spec.containerBottomColor, shape)
            .border(.5.dp, spec.dividerColor, shape)
    }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(bottom = 4.dp)
            .clip(shape)
            .then(stripMod)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        val actionButton: @Composable () -> Unit = {
            if (action != null) Text(
                action,
                color = spec.accentColor,
                fontWeight = FontWeight.Bold,
                fontSize = 13.sp,
                modifier = Modifier.clickable(onClick = click).padding(8.dp)
            )
        }
        if (leadingAction) actionButton()
        Text(text, color = spec.textPrimary, fontSize = 12.sp, modifier = Modifier.weight(1f).padding(vertical = 7.dp))
        if (cancel != null) Text(
            stringResource(R.string.common_cancel),
            color = spec.textSecondary,
            fontSize = 12.sp,
            modifier = Modifier.clickable(onClick = cancel).padding(8.dp)
        )
        if (!leadingAction) actionButton()
    }
}

internal fun isGoalModeActiveReceipt(receipt: SlashReceipt): Boolean =
    receipt.intent.name.equals("goal", ignoreCase = true) &&
        (receipt.mode == SlashReceipt.Mode.ACCEPTED || receipt.mode == SlashReceipt.Mode.BUSY)

internal data class GoalModeStripVisualSpec(
    val containerColor: Color,
    val borderColor: Color,
    val beaconColor: Color,
    val beaconHaloColor: Color,
    val titleColor: Color,
    val hintColor: Color,
    val hideActionColor: Color,
    val hideActionBg: Color
)

/**
 * Pure dual-skin visual token resolver for [GoalModeStatusStrip] (P-1OD):
 * - Liquid Glass: restrained translucent surface + warm amber-gold beacon.
 * - Paper Journal: warm [JournalPaper.note] stationery card + [JournalPaper.margin] vermilion seal
 *   target dot, strictly 0 GlassProbe hits, 0 surfaceVariant, 0 emoji.
 */
internal fun resolveGoalModeStripVisualSpec(
    paper: Boolean,
    night: Boolean,
    palette: String
): GoalModeStripVisualSpec {
    if (paper) {
        val seal = JournalPaper.margin(night)
        return GoalModeStripVisualSpec(
            containerColor = JournalPaper.note(night),
            borderColor = JournalPaper.noteEdge(night),
            beaconColor = seal,
            beaconHaloColor = Color.Transparent,
            titleColor = JournalPaper.ink(night),
            hintColor = JournalPaper.inkMuted(night),
            hideActionColor = JournalPaper.inkMuted(night),
            hideActionBg = JournalPaper.inset(night)
        )
    }
    val amber = if (night) Color(0xFFFFC46B) else Color(0xFFE88B2B)
    val glassBase = resolveEdgeArcGlassCore(night = night, palette = palette)
    val inkMain = DreamColors.inkPrimary(night, palette)
    val inkSub = DreamColors.chatSecondary(night, palette)
    return GoalModeStripVisualSpec(
        containerColor = lerp(glassBase, amber, if (night) 0.08f else 0.06f).copy(alpha = if (night) 0.88f else 0.86f),
        borderColor = amber.copy(alpha = if (night) 0.34f else 0.28f),
        beaconColor = amber,
        beaconHaloColor = amber.copy(alpha = if (night) 0.30f else 0.22f),
        titleColor = inkMain,
        hintColor = inkSub,
        hideActionColor = inkSub,
        hideActionBg = inkMain.copy(alpha = if (night) 0.08f else 0.055f)
    )
}

@Composable
internal fun GoalModeStatusStrip(
    spec: AdaptiveMenuSpec,
    submitting: Boolean,
    dismissible: Boolean,
    night: Boolean,
    palette: String,
    onDismiss: () -> Unit
) {
    val visual = remember(spec.paper, night, palette) {
        resolveGoalModeStripVisualSpec(paper = spec.paper, night = night, palette = palette)
    }
    val reduceMotion = LocalReduceMotion.current
    val staticPulseState = remember { mutableFloatStateOf(0.92f) }
    val pulsePhaseState: State<Float> = if (!spec.paper && !reduceMotion) {
        val transition = rememberInfiniteTransition(label = "goalModeBeaconPulse")
        transition.animateFloat(
            initialValue = 0.55f,
            targetValue = 1.0f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1900, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "goalModeBeaconAlpha"
        )
    } else {
        staticPulseState
    }

    val shape = if (spec.paper) RoundedCornerShape(6.dp) else ContinuousRoundedRectangle(16.dp)
    val surfaceMod = if (spec.paper) {
        Modifier
            .background(visual.containerColor, shape)
            .border(0.85.dp, visual.borderColor, shape)
    } else {
        Modifier
            .background(visual.containerColor, shape)
            .border(0.75.dp, visual.borderColor, shape)
            .composerTopSpecularRim(shape, night, visual.beaconColor)
    }
    val titleText = stringResource(
        if (submitting) R.string.chat_goal_mode_submitting_title else R.string.chat_goal_mode_active_title
    )
    val hintText = stringResource(R.string.chat_goal_mode_hint)
    val hideText = stringResource(R.string.chat_goal_mode_hide)

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(9.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 5.dp)
            .clip(shape)
            .then(surfaceMod)
            .padding(horizontal = 11.dp, vertical = 6.dp)
    ) {
        Canvas(modifier = Modifier.size(14.dp)) {
            val pulsePhase = pulsePhaseState.value
            val center = Offset(size.width * 0.5f, size.height * 0.5f)
            if (!spec.paper && visual.beaconHaloColor.alpha > 0f) {
                drawCircle(
                    color = visual.beaconHaloColor.copy(alpha = visual.beaconHaloColor.alpha * pulsePhase),
                    radius = size.minDimension * 0.50f,
                    center = center
                )
            }
            drawCircle(
                color = visual.beaconColor.copy(alpha = if (spec.paper) 0.72f else 0.78f * pulsePhase),
                radius = size.minDimension * 0.34f,
                center = center,
                style = Stroke(width = 1.15.dp.toPx())
            )
            drawCircle(
                color = visual.beaconColor,
                radius = size.minDimension * 0.16f,
                center = center
            )
        }

        Column(
            verticalArrangement = Arrangement.spacedBy(1.dp),
            modifier = Modifier.weight(1f)
        ) {
            Text(
                text = titleText,
                fontSize = 12.5.sp,
                lineHeight = 16.sp,
                fontFamily = if (spec.paper) FontFamily.Serif else FontFamily.Default,
                fontWeight = FontWeight.Bold,
                color = visual.titleColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = hintText,
                fontSize = 11.sp,
                lineHeight = 14.sp,
                fontFamily = if (spec.paper) FontFamily.Monospace else FontFamily.Default,
                color = visual.hintColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        if (dismissible) {
            val hideShape = if (spec.paper) RoundedCornerShape(4.dp) else ContinuousCapsule
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .heightIn(min = 34.dp)
                    .clip(hideShape)
                    .background(visual.hideActionBg, hideShape)
                    .clickable(role = Role.Button, onClick = onDismiss)
                    .padding(horizontal = 10.dp, vertical = 6.dp)
            ) {
                Text(
                    text = hideText,
                    fontSize = 11.5.sp,
                    lineHeight = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = visual.hideActionColor,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
    }
}
