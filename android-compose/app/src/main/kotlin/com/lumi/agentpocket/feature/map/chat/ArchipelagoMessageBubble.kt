package com.lumi.agentpocket

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.*
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
    val provider = LocalPocketSurfaceProvider.current
    val activeSkinTokens = LocalPocketSkinTokens.current
    val skinTokens = if (
        activeSkinTokens.night == nightMode &&
        activeSkinTokens.palette == palette
    ) {
        activeSkinTokens
    } else {
        remember(provider, nightMode, palette) {
            provider.resolveTokens(night = nightMode, palette = palette)
        }
    }
    val editorialSurface = !skinTokens.floatingChrome
    val haptic = LocalHapticFeedback.current
    val paintMessage = LocalChatMessagePackPaint.current
    val packInk = if (paintMessage) LocalContentColor.current else null
    val inkMain = packInk ?: skinTokens.inkPrimary
    val inkSub = packInk ?: skinTokens.inkSecondary
    val accent = skinTokens.accent
    val sealAccent = skinTokens.sealAccent
    val content = rememberStreamMessage(node, platformRenderer)
    val isUser = content.isUser
    val policy = currentStreamPolicy()
    val row = StreamRowPresentation(policy, isUser, pureReadingMode, node.canViewProcess(), requiredMetadata = node.hostNotice() != null)
    val bubbleStyle = currentChatPackBubbleStyle()
    val nativeForm = row.form == StreamPolicy.Form.NATIVE
    val onAccentSurface = !paintMessage && isUser &&
        ((nativeForm && bubbleStyle.userUsesAccentSurface(editorialSurface)) || (row.isConversation && !editorialSurface))
    val messageInk = packInk ?: if (onAccentSurface && skinTokens.night) {
        skinTokens.onAccent
    } else {
        inkMain
    }
    val qaRecord = content.questionAnswer
    val presentation = content.platform
    val bubbleShape = remember(isUser) {
        if (isUser) {
            RoundedCornerShape(
                topStart = 20.dp,
                topEnd = 20.dp,
                bottomStart = 20.dp,
                bottomEnd = 6.dp
            )
        } else {
            RoundedCornerShape(
                topStart = 6.dp,
                topEnd = 20.dp,
                bottomStart = 20.dp,
                bottomEnd = 20.dp
            )
        }
    }
    val metaLabel = streamMessageMetadata(node)

    val nativeMetadata = if (isUser) StreamRowEdge.Bottom else StreamRowEdge.Top
    val hasMetadata = metaLabel.isNotEmpty() || presentation.badges.isNotEmpty() ||
        (!isUser && agent.isNotBlank()) || (isUser && editorialSurface && policy.metadata != StreamPolicy.Metadata.NATIVE)
    val metadata: @Composable () -> Unit = {
        if (editorialSurface && isUser && policy.metadata != StreamPolicy.Metadata.NATIVE) {
            Text(
                stringResource(R.string.chat_paper_my_annotation),
                color = sealAccent, fontSize = 12.sp,
                modifier = Modifier.padding(start = 12.dp, bottom = 4.dp),
            )
        }
        StreamRowMetadataLine(
            modifier = if (isUser) Modifier.padding(top = 3.5.dp, end = 4.dp)
            else Modifier.padding(start = 4.dp, bottom = 5.dp),
            wrap = policy.metadata != StreamPolicy.Metadata.NATIVE || row.menuEdge != null,
            gap = if (isUser) 5.dp else 6.dp,
        ) {
            if (!isUser && agent.isNotBlank()) {
                PocketRoleTile(agent, 17.dp, nightMode)
                Text(
                    text = archipelagoAgentLabel(agent),
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = inkMain.copy(alpha = 0.78f),
                    maxLines = 1,
                )
            }
            val badges: @Composable () -> Unit = {
                presentation.badges.forEach { badge ->
                    if (editorialSurface) JournalMetaStamp(badge, nightMode, accent, inkSub)
                    else PlatformMetaBadgePill(badge, nightMode, accent, inkSub)
                }
            }
            if (isUser) badges()
            if (metaLabel.isNotEmpty()) {
                Text(
                    text = metaLabel,
                    fontSize = if (isUser) 10.sp else 10.5.sp,
                    color = if (node.status == "uncertain") {
                        skinTokens.warn
                    } else inkSub.copy(alpha = if (isUser) 0.72f else 0.75f),
                    maxLines = if (isUser) Int.MAX_VALUE else 1,
                )
            }
            if (!isUser) badges()
        }
    }
    val process: @Composable () -> Unit = {
        TextButton(onClick = { onViewProcess(node) }, modifier = Modifier.testTag("stream-process-$sessionId:${node.id}")) {
            Text(
                stringResource(R.string.chat_turn_process_chevron),
                color = if (editorialSurface) sealAccent else inkMain,
                fontSize = 12.sp,
            )
        }
    }
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = row.alignment(if (isUser && !editorialSurface) Alignment.End else Alignment.Start),
    ) {
        if (skinTokens.showEditorialDateDividers) {
            val date = remember(node.timestampMs, older?.timestampMs) {
                val day = journalDay(node.timestampMs)
                day?.takeIf { it != older?.let { turn -> journalDay(turn.timestampMs) } }
            }
            if (date != null) {
                Text(stringResource(R.string.chat_paper_date_header, date.year, date.monthValue, date.dayOfMonth),
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 10.dp),
                    fontSize = 15.sp, color = sealAccent)
            }
        }
        if (editorialSurface && isUser && !pureReadingMode && policy.metadata == StreamPolicy.Metadata.NATIVE) {
            Text(stringResource(R.string.chat_paper_my_annotation), color = sealAccent, fontSize = 12.sp,
                modifier = Modifier.padding(start = 12.dp, bottom = 4.dp))
        }
        StreamRowChrome(
            edge = StreamRowEdge.Top, row = row, nativeMetadata = nativeMetadata, nativeDetail = editorialSurface,
            modifier = row.width(Modifier), hasMetadata = hasMetadata, ink = inkMain,
            onMenu = { onTurnTap(node) }, process = process, metadata = metadata,
        )

        if (qaRecord != null) {
            QuestionAnswerHistoryCard(
                record = qaRecord,
                night = nightMode,
                palette = palette,
                paper = editorialSurface,
                highlighted = isHighlighted,
                onClick = { onTurnTap(node) },
                onLongClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onTurnTap(node)
                },
                modifier = row.width(
                    if (editorialSurface && isUser) Modifier.fillMaxWidth().padding(start = 12.dp)
                    else if (isUser) Modifier.widthIn(min = 212.dp, max = 316.dp)
                    else Modifier.fillMaxWidth()
                )
            )
        } else {
            // Sculpted Bubble Surface (tap bubble to reveal Copy / Quote / Re-edit / Process sheet)
            // Always separate the Liquid Glass surface onto a decorative matchParentSize layer for BOTH
            // user and assistant bubbles so tall clips never interfere with descendant hit tests (ISS-250).
            val surface = row.shapedSurface(
                chatSurfaces, bubbleStyle, bubbleShape, nightMode, accent, inkMain, isHighlighted, packInk,
                skinTokens = LocalPocketSkinTokens.current,
            )
            val separateSurface = !editorialSurface
            val lumenAccent = accent
            val lumen = rememberGlassTouchLumenLayers(
                shape = bubbleShape,
                night = nightMode,
                accent = lumenAccent,
                enabled = !paintMessage && !editorialSurface && (row.isConversation ||
                    (nativeForm && (bubbleStyle == null || bubbleStyle == ChatPackBubbleStyle.GlassIsland))),
                paper = editorialSurface,
                bodyGlowScale = if (onAccentSurface) GLASS_USER_NIGHT_TOUCH_SCALE else 1f
            )
            val bubbleInteraction = remember { MutableInteractionSource() }
            Box(
                modifier = Modifier
                    .then(
                        row.width(
                            if (editorialSurface && isUser) Modifier.fillMaxWidth().padding(start = 12.dp)
                            else if (isUser) Modifier.widthIn(max = 296.dp) else Modifier.fillMaxWidth()
                        )
                    )
                    .then(if (separateSurface) Modifier else surface)
                    .then(lumen.input)
                    .then(if (onAccentSurface) Modifier else lumen.light)
                    .combinedClickable(
                        interactionSource = bubbleInteraction,
                        indication = if (editorialSurface || paintMessage) LocalIndication.current else null,
                        onClick = { onTurnTap(node) },
                        onLongClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            if (isUser) onReEditTurn(node) else onQuoteTurn(node)
                        }
                    )
            ) {
                // Keep the tall glass outline on the decorative layer so it cannot clip descendant hit tests.
                if (separateSurface) {
                    val light = if (onAccentSurface) lumen.light else Modifier
                    Box(Modifier.matchParentSize().then(surface).then(light))
                }
                Column(
                    Modifier.padding(
                        row.padding(PaddingValues(
                            horizontal = if (editorialSurface && !isUser) 5.dp else if (isUser) 14.dp else 15.dp,
                            vertical = if (isUser) 10.dp else 12.dp,
                        ))
                    )
                ) {
                    remember(node.raw) { node.raw?.let { SubagentLink.fromActivity(it) } }?.let { link ->
                        SubagentLinkRow(link, inkMain, inkSub, editorialSurface, nightMode, palette)
                    }
                    if (fusedProcessCount > 0 && !row.detailReplacesToggle) {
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
                            onAccentSurface = onAccentSurface && nightMode,
                        )
                        Spacer(Modifier.height(6.dp))
                    }
                    StreamProcessContent(
                        node, presentation, policy, sessionId, resources, nightMode, palette,
                        detailReachable = !pureReadingMode && node.canViewProcess(), onDetail = { onViewProcess(node) }
                    )
                    if (node.fullText.isNotBlank()) {
                        CompositionLocalProvider(
                            LocalParagraphMarkers provides markers,
                            LocalContentColor provides messageInk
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
                            StreamRowTypography(row.form) {
                                PacedStreamingMessageBody(
                                    sessionId = sessionId,
                                    messageId = node.id,
                                    fullText = node.fullText,
                                    status = node.status,
                                    isUser = isUser,
                                    onAccentSurface = paintMessage || onAccentSurface,
                                    canStreamLive = canStreamLive,
                                    pacePreset = streamPacePreset,
                                    freezeDisplay = !isUser && freezeDisplay,
                                    nightMode = nightMode,
                                    palette = palette,
                                    xmlTagRules = xmlTagRules,
                                    accent = packInk ?: accent,
                                    inkSub = inkSub,
                                    richRefs = node.richRefs,
                                    onOpenExternalLink = handleMessageLink,
                                    isSecondarySession = isSecondarySession,
                                    rhythm = policy.rhythm,
                                    paper = editorialSurface,
                                )
                            }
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
        StreamRowChrome(
            edge = StreamRowEdge.Bottom, row = row, nativeMetadata = nativeMetadata, nativeDetail = editorialSurface,
            modifier = row.width(Modifier), hasMetadata = hasMetadata, ink = inkMain,
            onMenu = { onTurnTap(node) }, process = process, metadata = metadata,
        )
    }
}

private fun archipelagoAgentLabel(agent: String): String = when (agent.trim().lowercase()) {
    "antigravity" -> "Antigravity"
    "aistudio" -> "AI Studio"
    "lumi" -> "露米"
    "apm" -> "APM"
    "codex" -> "Codex"
    else -> agent.trim().ifEmpty { "Agent" }
}
