package com.lumi.agentpocket

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.components.scroll.PocketLazyListFastScroller

@Composable
internal fun TurnProcessStepListPane(
    state: TurnProcessProjection,
    entries: List<PocketModels.TurnNode>,
    indexedSteps: List<IndexedActivityStep>,
    showThoughts: Boolean,
    showRetry: Boolean,
    showSummary: Boolean,
    stepOffset: Int,
    totalRows: Int,
    listState: LazyListState,
    showRail: Boolean,
    twoPane: Boolean,
    selectedStepId: String?,
    onSelectStep: (String) -> Unit,
    paper: Boolean,
    ink: Color,
    muted: Color,
    accent: Color,
    processTitle: String,
    policy: StreamPolicy,
    toolSummary: @Composable () -> Unit,
    onOpenFileDiff: ((String, ToolActivityChild) -> Unit)?,
    onToast: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val listModifier = if (twoPane) Modifier.fillMaxSize() else Modifier.fillMaxWidth()
    val listContentPadding = if (twoPane) {
        PaddingValues(end = if (showRail) 14.dp else 0.dp, bottom = 8.dp)
    } else {
        PaddingValues(end = if (showRail) 12.dp else 0.dp)
    }
    val itemSpacing = when {
        twoPane -> 4.dp
        policy.grouping == StreamPolicy.Grouping.SEPARATE -> 8.dp
        else -> 0.dp
    }

    Box(modifier = modifier) {
        LazyColumn(
            state = listState,
            modifier = listModifier,
            contentPadding = listContentPadding,
            verticalArrangement = Arrangement.spacedBy(itemSpacing),
        ) {
            items(entries, key = { "process:${it.streamRowKey()}" }) { node ->
                TurnProcessLocalEntry(state, node, paper, ink, muted, accent, onToast)
            }
            if (showThoughts) item("thoughts") {
                ModelThoughtsCard(
                    state.thoughts,
                    false,
                    state.night,
                    state.palette,
                    defaultExpanded = true,
                    messageKey = "${state.sessionId}:${state.contentId}:detail",
                )
            }
            if (showRetry) item("summary") { toolSummary() }
            if (indexedSteps.isNotEmpty()) {
                val hasAbsoluteOrdinals = indexedSteps.all { it.absoluteOrdinal != null }
                item(key = "chronological_header") {
                    ChronologicalProcessHeader(
                        totalSteps = indexedSteps.size,
                        muted = muted,
                        modifier = Modifier.padding(bottom = if (twoPane) 4.dp else 8.dp),
                        knownTotalSteps = if (hasAbsoluteOrdinals) indexedSteps.size else null,
                        hasAbsoluteOrdinals = hasAbsoluteOrdinals,
                    )
                }
            }
            if (twoPane) {
                items(
                    items = indexedSteps,
                    key = { step -> "pad:${state.sessionId}:${step.activity.id}" },
                ) { step ->
                    TurnProcessMasterStepItem(
                        step = step,
                        selected = step.activity.id == selectedStepId,
                        ink = ink,
                        muted = muted,
                        accent = accent,
                        night = state.night,
                        palette = state.palette,
                        paper = paper,
                        onSelect = { onSelectStep(step.activity.id) },
                    )
                }
            } else {
                items(
                    items = indexedSteps,
                    key = { step -> "${state.sessionId}:${step.activity.id}" },
                ) { step ->
                    ToolActivityRow(
                        row = step.activity,
                        sessionId = state.sessionId,
                        ink = ink,
                        muted = muted,
                        night = state.night,
                        palette = state.palette,
                        historical = true,
                        stepNumber = step.absoluteOrdinal,
                        showTimelineRail = true,
                        isFirst = step.isFirst,
                        isLast = step.isLast,
                        paper = paper,
                        onOpenFileDiff = onOpenFileDiff,
                    )
                }
            }
            if (showSummary && !showRetry) item("summary") { toolSummary() }
        }
        if (showRail && totalRows > 0) {
            PocketLazyListFastScroller(
                rowCount = totalRows,
                description = stringResource(R.string.common_fast_scroll_named, processTitle),
                previewAt = { idx ->
                    buildTurnProcessFastScrollPreview(
                        index = idx,
                        totalRows = totalRows,
                        entries = entries,
                        indexedSteps = indexedSteps,
                        stepOffset = stepOffset,
                        processTitle = processTitle,
                        preferDetailSummary = twoPane,
                    )
                },
                listState = listState,
                hasHeaderRow = false,
                modifier = Modifier.matchParentSize(),
            )
        }
    }
}

@Composable
private fun TurnProcessMasterStepItem(
    step: IndexedActivityStep,
    selected: Boolean,
    ink: Color,
    muted: Color,
    accent: Color,
    night: Boolean,
    palette: String,
    paper: Boolean,
    onSelect: () -> Unit,
) {
    val row = step.activity
    val visualState = remember(row.state, row.exitCode) {
        resolveTimelineStepVisualState(row.state, row.exitCode, historical = true)
    }
    val nodeColors = remember(visualState, ink, muted, night, palette, paper) {
        resolveTimelineNodeColors(visualState, ink, muted, night, palette, paper)
    }
    val status = localizedToolActivityStatus(row, historical = true)
    val duration = RunProgressModels.formatDurationCompact(row.durationMs)
    val badgeColor = when (visualState) {
        TimelineStepVisualState.FAILED, TimelineStepVisualState.RUNNING -> nodeColors.statusBadgeColor
        TimelineStepVisualState.COMPLETED -> if (row.exitCode == 0) nodeColors.statusBadgeColor else muted
        TimelineStepVisualState.PENDING -> muted
    }
    val title = row.detailSummary.ifBlank { row.name }
    val itemShape = RoundedCornerShape(12.dp)
    val bgColor = if (selected) accent.copy(alpha = if (night) 0.16f else 0.11f) else Color.Transparent
    val borderColor = if (selected) accent.copy(alpha = if (night) 0.42f else 0.34f) else Color.Transparent

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(itemShape)
            .background(bgColor)
            .border(if (selected) 0.75.dp else 0.dp, borderColor, itemShape)
            .clickable(onClick = onSelect)
            .padding(horizontal = 8.dp, vertical = 7.dp),
    ) {
        TimelineStepBadge(step.absoluteOrdinal?.toString() ?: "\u2022", visualState, nodeColors)
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(
                text = title,
                color = if (selected) ink else ink.copy(alpha = 0.90f),
                fontSize = 12.5.sp,
                lineHeight = 16.5.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (duration.isNotBlank() || status.isNotBlank()) {
                Text(
                    text = listOf(status, duration).filter(String::isNotBlank).joinToString(" · "),
                    color = badgeColor,
                    fontSize = 10.5.sp,
                    lineHeight = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TurnProcessLocalEntry(
    state: TurnProcessProjection,
    node: PocketModels.TurnNode,
    paper: Boolean,
    ink: Color,
    muted: Color,
    accent: Color,
    onToast: (String) -> Unit,
) {
    val reading = LocalProcessReading.current
    val context = LocalContext.current
    val message = rememberStreamMessage(node, state.renderer)
    val platform = message.platform
    val openLink: (String) -> Unit = remember(state.sessionId, node, reading, context, onToast) {
        { href ->
            val document = resolveTurnProcessDocument(state.sessionId, node, href)
            if (document != null) reading?.reader = document
            else if (!isInAppMarkdownHref(href)) SafeExternalLink.openExternalHttpsLink(context, href, onToast)
        }
    }
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (message.isUser) {
            Text(
                stringResource(R.string.chat_outline_kind_interruption),
                color = muted,
                style = MaterialTheme.typography.labelMedium,
            )
        }
        if (platform.badges.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                for (badge in platform.badges) {
                    if (paper) JournalMetaStamp(badge, state.night, accent, muted)
                    else PlatformMetaBadgePill(badge, state.night, accent, muted)
                }
            }
        }
        if (platform.thoughts.isNotBlank()) {
            ModelThoughtsCard(
                platform.thoughts,
                platform.thoughtsStreaming,
                state.night,
                state.palette,
                defaultExpanded = true,
                messageKey = "${state.sessionId}:${node.id}:detail",
            )
        }
        val processResources = state.resources
        val processMediaLayout = remember(node.id, message.isUser, node.fullText, node.richRefs, processResources) {
            if (!message.isUser && processResources != null && node.richRefs.isNotEmpty() && !node.fullText.isNullOrBlank()) {
                splitChatMessageRichMediaBlocks(node.fullText, node.richRefs)
            } else {
                null
            }
        }
        val useInlineProcessMedia = processResources != null && processMediaLayout?.hasInlineImages == true
        if (!node.fullText.isNullOrBlank()) {
            SelectionContainer {
                CompositionLocalProvider(LocalContentColor provides ink) {
                    if (useInlineProcessMedia && processMediaLayout != null) {
                        ChatRichMediaBlocksColumn(
                            blocks = processMediaLayout.blocks,
                            gallery = processMediaLayout.allGalleryRefs,
                            sessionId = state.sessionId,
                            messageId = node.id,
                            stableKeyPrefix = "${state.sessionId}:${node.id}:detail",
                            resources = processResources,
                            xmlTagRules = state.xmlTagRules,
                            nightMode = state.night,
                            palette = state.palette,
                            accent = accent,
                            onAccentSurface = false,
                            onOpenLightbox = { reading?.richMedia = it },
                            onOpenExternalLink = openLink,
                        )
                    } else {
                        RichParsedMarkdownBody(
                            text = node.fullText,
                            rules = state.xmlTagRules,
                            nightMode = state.night,
                            palette = state.palette,
                            accent = accent,
                            onAccentSurface = false,
                            stableKey = "${state.sessionId}:${node.id}:detail",
                            isStreaming = false,
                            richRefs = node.richRefs,
                            onOpenExternalLink = openLink,
                        )
                    }
                }
            }
        }
        if (node.documentRefs.isNotEmpty() && reading != null) {
            DocumentRefChipsRow(
                sessionId = state.sessionId,
                messageId = node.id,
                documentRefs = node.documentRefs,
                nightMode = state.night,
                onAccentSurface = false,
                onOpenMarkdownDoc = { reading.reader = it },
            )
        }
        state.resources?.let { resources ->
            for (attachment in node.attachments) {
                AttachmentBubbleItem(attachment, resources, { reading?.attachment = it }, state.night, state.palette)
            }
            val media = remember(node, useInlineProcessMedia, processMediaLayout) {
                if (useInlineProcessMedia && processMediaLayout != null) {
                    processMediaLayout.remainingMediaRefs
                } else {
                    node.richRefs.filter { it.isFetchableImage() || it.isPlayableClip() }
                }
            }
            val gallery = if (useInlineProcessMedia && processMediaLayout != null) {
                processMediaLayout.allGalleryRefs
            } else {
                media
            }
            if (media.isNotEmpty()) {
                RichMediaImageGallery(
                    state.sessionId,
                    node.id,
                    media,
                    resources,
                    state.night,
                    state.palette,
                    onOpenLightbox = { reading?.richMedia = it },
                    lightboxGallery = gallery,
                )
            }
        }
    }
}
