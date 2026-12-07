package com.lumi.agentpocket

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.R

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun JournalMessageBubble(
    node: PocketModels.TurnNode,
    older: PocketModels.TurnNode?,
    sessionId: String,
    agent: String,
    platformRenderer: PlatformRenderer,
    resources: ChatResources,
    markers: ParagraphMarkers,
    isHighlighted: Boolean,
    isBottomTail: Boolean,
    userScrolledAway: Boolean,
    chatActive: Boolean,
    pureReadingMode: Boolean,
    isSecondarySession: Boolean,
    nightMode: Boolean,
    palette: String,
    streamPacePreset: StreamingRenderPacer.PacePreset,
    xmlTagRules: List<XmlTagRule>,
    displayedProjection: TurnStreamProjection,
    turnProcessUiState: TurnProcessUiState,
    printedReply: MutableState<String?>,
    quoteJumpHandler: (String) -> Unit,
    onTurnTap: (PocketModels.TurnNode) -> Unit,
    onReEditTurn: (PocketModels.TurnNode) -> Unit,
    onQuoteTurn: (PocketModels.TurnNode) -> Unit,
    onViewProcess: (PocketModels.TurnNode) -> Unit,
    onImageTap: (SharedAttachment) -> Unit,
    onRichMediaTap: (OpenedRichMediaImage) -> Unit,
    onOpenExternalLink: ((String) -> Unit)?,
    onOpenMarkdownDoc: ((ReaderSheetRequest.MessageMarkdownDoc) -> Unit)?
) {
    val bubbleStyle = currentChatPackBubbleStyle()
    val haptic = LocalHapticFeedback.current
    val ink = JournalPaper.ink(nightMode)
    val inkMuted = JournalPaper.inkMuted(nightMode)
    val rule = JournalPaper.rule(nightMode)
    val stamp = JournalPaper.stamp(palette, nightMode)
    val seal = JournalPaper.margin(nightMode)
    val content = rememberStreamMessage(node, platformRenderer)
    val isUser = content.isUser
    val policy = currentStreamPolicy()
    val row = StreamRowPresentation(policy, isUser, pureReadingMode, node.canViewProcess(), requiredMetadata = node.hostNotice() != null)
    val presentation = content.platform
    val metaLabel = streamMessageMetadata(node)
    val date = remember(node.timestampMs, older?.timestampMs) {
        val day = journalDay(node.timestampMs)
        day?.takeIf { it != older?.let { turn -> journalDay(turn.timestampMs) } }
    }

    val paintMessage = LocalChatMessagePackPaint.current
    val packInk = if (paintMessage) LocalContentColor.current else null
    val messageInk = packInk ?: ink
    val messageInkMuted = packInk ?: inkMuted
    // Editorial centered date divider stamp
    if (date != null) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 6.dp, bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            HorizontalDivider(modifier = Modifier.weight(1f), thickness = 0.7.dp, color = rule)
            Text(
                text = "${date.year} · ${date.monthValue.toString().padStart(2, '0')} · ${date.dayOfMonth.toString().padStart(2, '0')}",
                fontSize = 10.5.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 1.2.sp,
                color = messageInkMuted
            )
            HorizontalDivider(modifier = Modifier.weight(1f), thickness = 0.7.dp, color = rule)
        }
    }

    val qaRecord = content.questionAnswer
    val questionAnswer = qaRecord?.takeIf { isUser }
    val nativeMetadata = if (questionAnswer != null) StreamRowEdge.Bottom else StreamRowEdge.Top
    val metadataInsideNote = isUser && questionAnswer == null &&
        row.form == StreamPolicy.Form.NATIVE && policy.metadata == StreamPolicy.Metadata.NATIVE
    val hasMetadata = questionAnswer == null || metaLabel.isNotEmpty() || presentation.badges.isNotEmpty()
    val metadata: @Composable () -> Unit = {
        StreamRowMetadataLine(
            modifier = when {
                metadataInsideNote -> Modifier
                questionAnswer != null -> Modifier.padding(top = 4.dp, end = 2.dp)
                isUser -> Modifier.padding(vertical = 4.dp)
                else -> Modifier.fillMaxWidth().padding(bottom = 7.dp)
            },
            wrap = policy.metadata != StreamPolicy.Metadata.NATIVE || row.menuEdge != null,
            gap = 6.dp,
            paperRule = rule.copy(alpha = 0.7f).takeIf { !isUser && row.form == StreamPolicy.Form.NATIVE },
        ) {
            if (isUser && questionAnswer == null) {
                Text(
                    text = stringResource(R.string.chat_paper_user_note_header),
                    fontSize = 9.5.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.8.sp,
                    color = packInk ?: seal,
                )
            }
            if (!isUser && agent.isNotBlank()) {
                val finalStamp = if (isBottomTail && !userScrolledAway) {
                    Modifier.paperStateInk(sessionId to node.id, node.status, stamp) { before, after ->
                        val firstFinal = printsFinalReply(before, after) && printedReply.value != node.id
                        if (firstFinal) printedReply.value = node.id
                        firstFinal
                    }
                } else Modifier
                Box(modifier = finalStamp) {
                    PocketRoleTile(agent, 18.dp, nightMode)
                }
                Text(
                    text = DreamColors.agentLabel(agent),
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.Bold,
                    color = messageInk,
                    maxLines = 1,
                )
            }
            val badges: @Composable () -> Unit = {
                presentation.badges.forEach { badge ->
                    JournalMetaStamp(badge, nightMode, stamp, messageInkMuted)
                }
            }
            if (questionAnswer != null) badges()
            if (metaLabel.isNotEmpty()) {
                Text(
                    text = metaLabel,
                    fontSize = if (isUser) 9.5.sp else 10.sp,
                    fontFamily = FontFamily.Monospace,
                    color = if (node.status == "uncertain") JournalPaper.warn(nightMode) else messageInkMuted,
                    maxLines = if (isUser) Int.MAX_VALUE else 1,
                )
            }
            if (questionAnswer == null) badges()
        }
    }
    val process: @Composable () -> Unit = {
        Box(
            modifier = Modifier
                .padding(top = if (row.processEdge(nativeDetail = true) == StreamRowEdge.Top) 0.dp else 8.dp)
                .clip(RoundedCornerShape(4.dp))
                .journalStamp(night = nightMode, tint = seal, selected = false, cornerRadius = 4.dp)
                .testTag("stream-process-$sessionId:${node.id}")
                .clickable(role = Role.Button) { onViewProcess(node) }
                .padding(horizontal = 8.dp, vertical = 3.5.dp)
        ) {
            Text(
                text = stringResource(R.string.chat_paper_process_chevron),
                fontSize = 10.5.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold,
                color = seal,
            )
        }
    }
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = row.alignment(if (isUser) Alignment.End else Alignment.Start),
    ) {
        if (!isUser) {
            remember(node.raw) { node.raw?.let { SubagentLink.fromActivity(it) } }?.let { link ->
                SubagentLinkRow(link, ink, inkMuted, true, nightMode, palette)
            }
        }
        StreamRowChrome(
            edge = StreamRowEdge.Top, row = row, nativeMetadata = nativeMetadata, nativeDetail = !isUser,
            modifier = row.width(Modifier), hasMetadata = hasMetadata && !metadataInsideNote, ink = ink,
            onMenu = { onTurnTap(node) }, process = process, metadata = metadata,
        )
        if (questionAnswer != null) {
            QuestionAnswerHistoryCard(
                record = questionAnswer,
                night = nightMode,
                palette = palette,
                paper = true,
                highlighted = isHighlighted,
                onClick = { onTurnTap(node) },
                onLongClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onTurnTap(node)
                },
                modifier = row.width(Modifier.widthIn(min = 212.dp, max = 318.dp)),
            )
        } else {
            val shape = if (row.isConversation) {
                if (isUser) RoundedCornerShape(18.dp, 18.dp, 6.dp, 18.dp)
                else RoundedCornerShape(6.dp, 18.dp, 18.dp, 18.dp)
            } else RoundedCornerShape(18.dp)
            val nativeWidth = if (isUser) Modifier.widthIn(min = 128.dp, max = 312.dp) else Modifier.fillMaxWidth()
            val nativePadding = if (isUser) PaddingValues(start = 13.dp, end = 14.dp, top = 10.dp, bottom = 10.dp)
            else PaddingValues(2.dp)
            Box(
                modifier = row.width(nativeWidth)
                    .then(
                        row.shapedSurface(
                            JournalChatSurfaces, bubbleStyle, shape, nightMode, seal, ink, isHighlighted, packInk,
                            skinTokens = LocalPocketSkinTokens.current,
                        )
                    )
                    .combinedClickable(
                        onClick = { onTurnTap(node) },
                        onLongClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            if (isUser) onReEditTurn(node) else onQuoteTurn(node)
                        }
                    )
                    .padding(row.padding(nativePadding))
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(if (isUser) 5.dp else 6.dp)) {
                    if (metadataInsideNote && (!pureReadingMode || row.requiredMetadata)) metadata()
                    if (!isUser && !row.detailReplacesToggle) {
                        val processCount = remember(displayedProjection, node.id) {
                            displayedProjection.processEntries(node.id).size
                        }
                        if (processCount > 0) {
                            TurnProcessToggleBar(
                                processCount = processCount,
                                mainId = displayedProjection.hierarchy.ownerOf(node.id) ?: node.id,
                                uiState = turnProcessUiState,
                                night = nightMode,
                                palette = palette,
                            )
                        }
                    }
                    node.attachments.forEach { att ->
                        AttachmentBubbleItem(
                            att = att,
                            resources = resources,
                            onImageTap = onImageTap,
                            nightMode = nightMode,
                            palette = palette,
                            onAccentSurface = false,
                        )
                    }
                    if (!isUser) {
                        StreamProcessContent(
                            node, presentation, policy, sessionId, resources, nightMode, palette,
                            detailReachable = !pureReadingMode && node.canViewProcess(), onDetail = { onViewProcess(node) }
                        )
                    }
                    if (node.fullText.isNotBlank()) {
                        CompositionLocalProvider(
                            LocalParagraphMarkers provides markers,
                            LocalContentColor provides messageInk,
                            LocalQuoteBlockJump provides (if (isUser) quoteJumpHandler else LocalQuoteBlockJump.current),
                        ) {
                            val handleLink: ((String) -> Unit)? = remember(
                                sessionId, node.id, node.fullText, node.documentRefs, node.hasServerDocumentRefs,
                                onOpenMarkdownDoc, onOpenExternalLink,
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
                                                hasServerDocumentRefs = node.hasServerDocumentRefs,
                                            )
                                        } else null
                                        if (docReq != null) {
                                            onOpenMarkdownDoc?.invoke(docReq)
                                        } else if (!isLocalMarkdownHref(href)) {
                                            onOpenExternalLink?.invoke(href)
                                        }
                                    }
                                }
                            }
                            StreamRowTypography(row.form) {
                                PacedStreamingMessageBody(
                                    sessionId = sessionId,
                                    messageId = node.id,
                                    fullText = node.fullText,
                                    status = node.status,
                                    isUser = isUser,
                                    onAccentSurface = paintMessage,
                                    canStreamLive = chatActive && isBottomTail,
                                    pacePreset = streamPacePreset,
                                    freezeDisplay = !isUser && userScrolledAway && isBottomTail,
                                    nightMode = nightMode,
                                    palette = palette,
                                    xmlTagRules = xmlTagRules,
                                    accent = packInk ?: if (isUser) seal else stamp,
                                    inkSub = messageInkMuted,
                                    richRefs = node.richRefs,
                                    onOpenExternalLink = handleLink,
                                    isSecondarySession = isSecondarySession,
                                    rhythm = policy.rhythm,
                                    paper = true,
                                )
                            }
                        }
                    }
                    if (!isUser) {
                        val richImages = remember(node.id, node.richRefs) { resolveRichImageRefs(node) }
                        if (richImages.isNotEmpty()) {
                            RichMediaImageGallery(
                                sessionId = sessionId,
                                messageId = node.id,
                                refs = richImages,
                                resources = resources,
                                nightMode = nightMode,
                                palette = palette,
                                onOpenLightbox = onRichMediaTap,
                            )
                        }
                    }
                }
            }
        }
        StreamRowChrome(
            edge = StreamRowEdge.Bottom, row = row, nativeMetadata = nativeMetadata, nativeDetail = !isUser,
            modifier = row.width(Modifier), hasMetadata = hasMetadata && !metadataInsideNote, ink = ink,
            onMenu = { onTurnTap(node) }, process = process, metadata = metadata,
        )
    }
}

@Composable
internal fun JournalMetaStamp(
    badge: MessageMetaBadge,
    night: Boolean,
    stamp: Color,
    inkMuted: Color
) {
    val col = when (badge.tone) {
        MessageMetaBadge.BadgeTone.ACCENT -> stamp
        MessageMetaBadge.BadgeTone.WARN -> JournalPaper.warn(night)
        MessageMetaBadge.BadgeTone.LIVE -> JournalPaper.pine(night)
        MessageMetaBadge.BadgeTone.DANGER -> JournalPaper.margin(night)
        MessageMetaBadge.BadgeTone.NEUTRAL -> inkMuted
    }
    val fill = col.copy(alpha = if (night) 0.07f else 0.045f)
        .compositeOver(JournalPaper.card(night).copy(alpha = 0.90f))
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(3.dp))
            .background(fill)
            .border(0.65.dp, col.copy(alpha = 0.55f), RoundedCornerShape(3.dp))
            .padding(horizontal = 5.dp, vertical = 1.dp)
    ) {
        Text(badge.localizedLabel(), fontSize = 9.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, color = ContrastGuard.badgeInk(col, fill, night), maxLines = 1)
    }
}
