package com.lumi.agentpocket

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.*
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.capsule.ContinuousRoundedRectangle
import com.lumi.agentpocket.R

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ArchipelagoMessageBubble(
    node: PocketModels.TurnNode,
    older: PocketModels.TurnNode?,
    sessionId: String,
    agent: String,
    platformRenderer: PlatformRenderer,
    resources: ChatResources,
    markers: ParagraphMarkers,
    isHighlighted: Boolean,
    canStreamLive: Boolean,
    freezeDisplay: Boolean,
    pureReadingMode: Boolean,
    nightMode: Boolean,
    palette: String,
    streamPacePreset: StreamingRenderPacer.PacePreset,
    xmlTagRules: List<XmlTagRule>,
    fusedProcessCount: Int,
    processMainId: String,
    turnProcessUiState: TurnProcessUiState,
    onTurnTap: (PocketModels.TurnNode) -> Unit,
    onReEditTurn: (PocketModels.TurnNode) -> Unit,
    onQuoteTurn: (PocketModels.TurnNode) -> Unit,
    onViewProcess: (PocketModels.TurnNode) -> Unit,
    onImageTap: (SharedAttachment) -> Unit,
    onRichMediaTap: (OpenedRichMediaImage) -> Unit = {},
    onOpenExternalLink: ((String) -> Unit)? = null,
    onOpenMarkdownDoc: ((ReaderSheetRequest.MessageMarkdownDoc) -> Unit)? = null,
    isSecondarySession: Boolean = false,
) {
    val chatSurfaces = LocalChatSurfaces.current
    val paper = chatSurfaces.isPaperSurface
    val haptic = LocalHapticFeedback.current
    val inkMain = DreamColors.inkPrimary(nightMode, palette)
    val inkSub = DreamColors.inkSecondary(nightMode, palette)
    val accent = DreamColors.themeAccent(palette, nightMode)
    val isUser = node.role == "user"
    val qaRecord = remember(node.id, node.kind, node.meta, node.raw) {
        parseQuestionAnswerRecord(node)
    }
    val presentation = remember(platformRenderer.platformId, node.id, node.status, node.meta, node.raw) {
        platformRenderer.inspectMessage(node, isUser)
    }
    val bubbleShape = remember(isUser) {
        if (isUser) {
            ContinuousRoundedRectangle(
                topStart = 20.dp,
                topEnd = 20.dp,
                bottomStart = 20.dp,
                bottomEnd = 6.dp
            )
        } else {
            ContinuousRoundedRectangle(
                topStart = 6.dp,
                topEnd = 20.dp,
                bottomStart = 20.dp,
                bottomEnd = 20.dp
            )
        }
    }
    val metaLabel = remember(node.createdAt, node.status, node.reference, node.operationId) {
        val displayRef = WorkbenchModels.formatDisplayRef(node.reference, node.operationId)
        buildString {
            append(PocketModels.shortTime(node.createdAt))
            if (node.status != "final" && node.status.isNotEmpty()) append(" · ").append(DreamColors.statusLabel(node.status))
            if (displayRef.isNotEmpty() && node.status != "final") append(" · ").append(displayRef)
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = if (isUser && !paper) Alignment.End else Alignment.Start
    ) {
        if (paper) {
            val date = remember(node.timestampMs, older?.timestampMs) {
                val day = journalDay(node.timestampMs)
                day?.takeIf { it != older?.let { turn -> journalDay(turn.timestampMs) } }
            }
            if (date != null) {
                Text(stringResource(R.string.chat_paper_date_header, date.year, date.monthValue, date.dayOfMonth),
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 10.dp),
                    fontSize = 15.sp, color = JournalPaper.margin(nightMode))
            }
        }
        if (paper && isUser && !pureReadingMode) {
            Text(stringResource(R.string.chat_paper_my_annotation), color = JournalPaper.margin(nightMode), fontSize = 12.sp,
                modifier = Modifier.padding(start = 12.dp, bottom = 4.dp))
        }
        // Quiet Agent Identity Anchor flush above the assistant card's top-left corner
        if (!isUser && !pureReadingMode) {
            Row(
                modifier = Modifier.padding(start = 4.dp, bottom = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (agent.isNotBlank()) {
                    PocketRoleTile(agent, 17.dp, nightMode)
                    Text(
                        text = DreamColors.agentLabel(agent),
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = inkMain.copy(alpha = 0.78f),
                        maxLines = 1
                    )
                }
                if (metaLabel.isNotEmpty()) {
                    Text(
                        text = metaLabel,
                        fontSize = 10.5.sp,
                        color = if (node.status == "uncertain") DreamColors.Warn else inkSub.copy(alpha = 0.75f),
                        maxLines = 1
                    )
                }
                presentation.badges.forEach { badge ->
                    PlatformMetaBadgePill(badge = badge, nightMode = nightMode, accent = accent, inkSub = inkSub)
                }
            }
        }

        if (qaRecord != null) {
            QuestionAnswerHistoryCard(
                record = qaRecord,
                night = nightMode,
                palette = palette,
                paper = paper,
                highlighted = isHighlighted,
                onClick = { onTurnTap(node) },
                onLongClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onTurnTap(node)
                },
                modifier = if (paper && isUser) {
                    Modifier.fillMaxWidth().padding(start = 12.dp)
                } else if (isUser) {
                    Modifier.widthIn(min = 212.dp, max = 316.dp)
                } else {
                    Modifier.fillMaxWidth()
                }
            )
        } else {
        // Sculpted Bubble Surface (tap bubble to reveal Copy / Quote / Re-edit / Process sheet)
        // Always separate the Liquid Glass surface onto a decorative matchParentSize layer for BOTH
        // user and assistant bubbles: tall ContinuousRoundedRectangle (Outline.Generic) clips drop
        // descendant hit tests past a few thousand pixels (breaking lower tables, links, and buttons; ISS-250).
        val surface = chatSurfaces.message(bubbleShape, nightMode, isUser, accent, isHighlighted)
        val separateSurface = !paper
        val bubbleInteraction = remember { MutableInteractionSource() }
        Box(
            modifier = Modifier
                .then(
                    if (paper && isUser) Modifier.fillMaxWidth().padding(start = 12.dp)
                    else if (isUser) Modifier.widthIn(max = 296.dp) else Modifier.fillMaxWidth()
                )
                .then(if (separateSurface) Modifier else surface)
                .glassTouchLumen(
                    shape = bubbleShape,
                    night = nightMode,
                    accent = accent,
                    enabled = !paper,
                    paper = paper
                )
                .combinedClickable(
                    interactionSource = bubbleInteraction,
                    indication = if (paper) LocalIndication.current else null,
                    onClick = { onTurnTap(node) },
                    onLongClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        if (isUser) onReEditTurn(node) else onQuoteTurn(node)
                    }
                )
        ) {
            // Keep the tall glass outline on the decorative layer so it cannot clip descendant hit tests.
            if (separateSurface) Box(Modifier.matchParentSize().then(surface))
            Column(
                Modifier.padding(
                    horizontal = if (paper && !isUser) 5.dp else if (isUser) 14.dp else 15.dp,
                    vertical = if (isUser) 10.dp else 12.dp
                )
            ) {
                if (fusedProcessCount > 0) {
                    TurnProcessToggleBar(
                        processCount = fusedProcessCount,
                        mainId = processMainId,
                        uiState = turnProcessUiState,
                        night = nightMode,
                        palette = palette
                    )
                    Spacer(Modifier.height(8.dp))
                }
                node.attachments.forEach { att ->
                    AttachmentBubbleItem(
                        att = att,
                        resources = resources,
                        onImageTap = onImageTap,
                        nightMode = nightMode,
                        palette = palette,
                        onAccentSurface = isUser && !paper,
                    )
                    Spacer(Modifier.height(6.dp))
                }
                val turnMeta = remember(node.id, node.meta, node.raw) {
                    if (isUser) null else parseTurnMeta(node.meta ?: node.raw?.optJSONObject("meta"))
                }
                if (turnMeta != null && (turnMeta.hasThoughts || turnMeta.thoughtsStreaming)) {
                    ModelThoughtsCard(
                        thoughts = turnMeta.thoughts,
                        streaming = turnMeta.thoughtsStreaming || (node.status == "streaming" && node.fullText.isBlank()),
                        night = nightMode,
                        palette = palette,
                        messageKey = "$sessionId:${node.id}"
                    )
                    if (node.fullText.isNotBlank()) {
                        Spacer(Modifier.height(8.dp))
                    }
                }
                if (node.fullText.isNotBlank()) {
                    CompositionLocalProvider(
                        LocalParagraphMarkers provides markers,
                        LocalContentColor provides if (paper) JournalPaper.ink(nightMode) else if (isUser) Color.White else inkMain
                    ) {
                        val handleMessageLink: ((String) -> Unit)? = remember(
                            sessionId,
                            node.id,
                            node.fullText,
                            node.documentRefs,
                            node.hasServerDocumentRefs,
                            onOpenMarkdownDoc,
                            onOpenExternalLink
                        ) {
                            if (onOpenMarkdownDoc == null && onOpenExternalLink == null) {
                                null
                            } else {
                                { href ->
                                    val docReq = if (onOpenMarkdownDoc != null) {
                                        resolveMarkdownDocRequest(
                                            sessionId = sessionId,
                                            messageId = node.id,
                                            messageText = node.fullText,
                                            tappedHref = href,
                                            documentRefs = node.documentRefs,
                                            hasServerDocumentRefs = node.hasServerDocumentRefs
                                        )
                                    } else {
                                        null
                                    }
                                    if (docReq != null) {
                                        onOpenMarkdownDoc?.invoke(docReq)
                                    } else if (!isLocalMarkdownHref(href)) {
                                        onOpenExternalLink?.invoke(href)
                                    }
                                }
                            }
                        }
                        PacedStreamingMessageBody(
                            sessionId = sessionId,
                            messageId = node.id,
                            fullText = node.fullText,
                            status = node.status,
                            isUser = isUser,
                            canStreamLive = canStreamLive,
                            pacePreset = streamPacePreset,
                            freezeDisplay = freezeDisplay,
                            nightMode = nightMode,
                            palette = palette,
                            xmlTagRules = xmlTagRules,
                            accent = accent,
                            inkSub = inkSub,
                            richRefs = node.richRefs,
                            onOpenExternalLink = handleMessageLink,
                            isSecondarySession = isSecondarySession
                        )
                    }
                }
                val richImages = remember(node.id, node.richRefs) { resolveRichImageRefs(node) }
                if (richImages.isNotEmpty()) {
                    if (node.fullText.isNotBlank()) Spacer(Modifier.height(8.dp))
                    RichMediaImageGallery(
                        sessionId = sessionId,
                        messageId = node.id,
                        refs = richImages,
                        resources = resources,
                        nightMode = nightMode,
                        palette = palette,
                        onOpenLightbox = onRichMediaTap
                    )
                }
            }
        }
        }

        if (paper && node.canViewProcess() && !pureReadingMode) {
            TextButton(onClick = { onViewProcess(node) }) {
                Text(stringResource(R.string.chat_turn_process_chevron), color = JournalPaper.margin(nightMode), fontSize = 12.sp)
            }
        }
        // Quiet timestamp & optional user-side channel badge
        if (isUser && !pureReadingMode && (metaLabel.isNotEmpty() || presentation.badges.isNotEmpty())) {
            Row(
                modifier = Modifier.padding(top = 3.5.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                presentation.badges.forEach { badge ->
                    PlatformMetaBadgePill(badge = badge, nightMode = nightMode, accent = accent, inkSub = inkSub)
                }
                if (metaLabel.isNotEmpty()) {
                    Text(
                        text = metaLabel,
                        fontSize = 10.sp,
                        color = if (node.status == "uncertain") DreamColors.Warn else inkSub.copy(alpha = 0.72f)
                    )
                }
            }
        }
    }
}
