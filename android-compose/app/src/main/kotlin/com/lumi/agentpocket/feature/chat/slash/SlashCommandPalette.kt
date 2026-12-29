package com.lumi.agentpocket

import androidx.compose.animation.*
import androidx.compose.animation.core.spring
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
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
import com.lumi.agentpocket.R
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

internal fun slashMaterial(tokens: UiSkinTokens) =
    AdaptiveMenuTokens.resolve(tokens).let { spec ->
        spec.copy(
            containerTopColor = spec.containerTopColor.copy(alpha = 1f),
            containerBottomColor = spec.containerBottomColor.copy(alpha = 1f),
            accentColor = lerp(spec.textPrimary, spec.accentColor, if (tokens.night) .22f else .34f),
        )
    }

internal fun slashMaterial(paper: Boolean, night: Boolean, palette: String) =
    slashMaterial(
        BuiltInSkinsBootstrap.resolveSkinTokens(
            editorialSurface = paper,
            night = night,
            palette = palette,
        )
    )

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
    val provider = LocalUiSurfaceProvider.current
    val skinTokens = LocalUiSkinTokens.current
    val spring = spring<androidx.compose.ui.unit.IntSize>(
        dampingRatio = 0.90f,
        stiffness = 640f
    )
    AnimatedVisibility(
        visible,
        enter = expandVertically(spring, expandFrom = Alignment.Bottom),
        exit = shrinkVertically(spring, shrinkTowards = Alignment.Bottom)
    ) {
        val shape = skinTokens.shapes.dialog
        val surface = with(provider) {
            Modifier.menuOverlaySurface(tokens = skinTokens, shape = shape)
        }
        val list = rememberLazyListState()
        LaunchedEffect(selected, token, activeCategory, hasCachedCommands) {
            if (rows.isNotEmpty()) list.scrollToItem(selected.coerceIn(rows.indices))
        }
        val showCategories = token.isEmpty() && categories.isNotEmpty()
        Column(Modifier.fillMaxWidth().padding(bottom = 6.dp).then(surface)) {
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
                val headerText = when (skinTokens.capabilities.showEditorialDoubleRules) {
                    true -> stringResource(R.string.chat_slash_paper_index_prefix, section)
                    false -> section
                }
                Text(
                    text = headerText,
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
                        .background(skinTokens.colors.insetBg, skinTokens.shapes.badge)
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
                            .clip(skinTokens.shapes.badge)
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
                        val chipShape = skinTokens.shapes.chip
                        val chipMod = with(provider) {
                            Modifier.controlPillSurface(
                                tokens = skinTokens,
                                shape = chipShape,
                                active = isSelected,
                                tint = spec.accentColor
                            )
                        }
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .height(26.dp)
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
                                        val badgeShape = skinTokens.shapes.badge
                                        Text(
                                            text = badge,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = if (enabled) spec.accentColor else spec.textSecondary,
                                            maxLines = 1,
                                            softWrap = false,
                                            modifier = with(provider) {
                                                Modifier.tintedBadgeSurface(
                                                    tokens = skinTokens,
                                                    tone = if (enabled) spec.accentColor else skinTokens.colors.inkSecondary,
                                                    selected = false,
                                                    shape = badgeShape,
                                                )
                                            }.padding(horizontal = 5.dp, vertical = 1.dp)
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
                        val retryShape = skinTokens.shapes.control
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = with(provider) {
                                Modifier
                                    .size(26.dp)
                                    .controlPillSurface(
                                        tokens = skinTokens,
                                        shape = retryShape,
                                        active = false,
                                        tint = spec.accentColor
                                    )
                            }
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
    compactAnchor: String? = null,
    leadingAction: Boolean = false
) {
    val provider = LocalUiSurfaceProvider.current
    val skinTokens = LocalUiSkinTokens.current
    val stripMod = with(provider) {
        Modifier.floatingOverlaySurface(
            tokens = skinTokens,
            tint = Color.Unspecified,
            shape = skinTokens.shapes.card,
        )
    }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(bottom = 4.dp)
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
        if (compactAnchor != null) {
            RuntimeIndicator(spec.accentColor, true, compacting = true)
            Spacer(Modifier.width(6.dp))
            Column(Modifier.weight(1f).padding(vertical = 7.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(text, color = spec.textPrimary, fontSize = 12.sp, modifier = Modifier.weight(1f))
                    CompactElapsed(compactAnchor)
                }
                RuntimeTrack(spec.accentColor, null, false, Modifier.fillMaxWidth(), converging = true)
            }
        } else Text(text, color = spec.textPrimary, fontSize = 12.sp, modifier = Modifier.weight(1f).padding(vertical = 7.dp))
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
 * Skin-driven visual token resolver for [GoalModeStatusStrip] (P-1OD):
 * - Floating skins: restrained translucent surface + warm amber-gold beacon.
 * - Flat/stationery skins: warm note card + seal accent target dot, strictly 0 GlassProbe hits.
 */
internal fun resolveGoalModeStripVisualSpec(
    tokens: UiSkinTokens
): GoalModeStripVisualSpec {
    val beacon = if (tokens.capabilities.floatingChrome) tokens.colors.warn else tokens.colors.sealAccent
    return GoalModeStripVisualSpec(
        containerColor = tokens.colors.cardBg,
        borderColor = tokens.colors.divider,
        beaconColor = beacon,
        beaconHaloColor = if (tokens.capabilities.supportsLiveBackdrop) tokens.colors.softTint(beacon, strong = true) else Color.Transparent,
        titleColor = tokens.colors.inkPrimary,
        hintColor = tokens.colors.inkSecondary,
        hideActionColor = tokens.colors.inkSecondary,
        hideActionBg = tokens.colors.insetBg,
    )
}

internal fun resolveGoalModeStripVisualSpec(
    paper: Boolean,
    night: Boolean,
    palette: String
): GoalModeStripVisualSpec = resolveGoalModeStripVisualSpec(
    tokens = BuiltInSkinsBootstrap.resolveSkinTokens(
        editorialSurface = paper,
        night = night,
        palette = palette,
    )
)

@Suppress("UNUSED_PARAMETER")
@Composable
internal fun GoalModeStatusStrip(
    spec: AdaptiveMenuSpec,
    submitting: Boolean,
    dismissible: Boolean,
    night: Boolean,
    palette: String,
    onDismiss: () -> Unit
) {
    val provider = LocalUiSurfaceProvider.current
    val activeTokens = LocalUiSkinTokens.current
    val skinTokens = if (activeTokens.night == night && activeTokens.palette == palette) {
        activeTokens
    } else {
        remember(provider, night, palette) {
            provider.resolveTokens(night = night, palette = palette)
        }
    }
    val visual = remember(skinTokens) {
        resolveGoalModeStripVisualSpec(tokens = skinTokens)
    }
    val surfaceMod = with(provider) {
        Modifier.floatingOverlaySurface(
            tokens = skinTokens,
            tint = visual.beaconColor,
            shape = skinTokens.shapes.card,
        )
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
            .then(surfaceMod)
            .padding(horizontal = 11.dp, vertical = 6.dp)
    ) {
        Canvas(modifier = Modifier.size(14.dp)) {
            val pulsePhase = 0.92f
            val center = Offset(size.width * 0.5f, size.height * 0.5f)
            if (visual.beaconHaloColor.alpha > 0f) {
                drawCircle(
                    color = visual.beaconHaloColor.copy(alpha = visual.beaconHaloColor.alpha * pulsePhase),
                    radius = size.minDimension * 0.50f,
                    center = center
                )
            }
            drawCircle(
                color = visual.beaconColor.copy(alpha = 0.75f * pulsePhase),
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
                fontFamily = skinTokens.typography.titleFont,
                fontWeight = FontWeight.Bold,
                color = visual.titleColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = hintText,
                fontSize = 11.sp,
                lineHeight = 14.sp,
                fontFamily = skinTokens.typography.metaFont,
                color = visual.hintColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        if (dismissible) {
            val hideShape = skinTokens.shapes.badge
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
