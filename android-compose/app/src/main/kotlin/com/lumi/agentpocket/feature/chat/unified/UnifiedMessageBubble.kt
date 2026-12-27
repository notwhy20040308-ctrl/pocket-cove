package com.lumi.agentpocket

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.surface.UiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun UnifiedMessageBubble(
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
    isBottomTail: Boolean,
    userScrolledAway: Boolean,
    pureReadingMode: Boolean,
    streamPacePreset: StreamingRenderPacer.PacePreset,
    xmlTagRules: List<XmlTagRule>,
    fusedProcessCount: Int,
    processMainId: String,
    turnProcessUiState: TurnProcessUiState,
    printedReply: MutableState<String?>,
    quoteJumpHandler: (String) -> Unit,
    onTurnTap: (PocketModels.TurnNode) -> Unit,
    onReEditTurn: (PocketModels.TurnNode) -> Unit,
    onQuoteTurn: (PocketModels.TurnNode) -> Unit,
    onViewProcess: (PocketModels.TurnNode) -> Unit,
    onImageTap: (SharedAttachment) -> Unit,
    onRichMediaTap: (OpenedRichMediaImage) -> Unit = {},
    onOpenExternalLink: ((String) -> Unit)? = null,
    onOpenMarkdownDoc: ((ReaderSheetRequest.MessageMarkdownDoc) -> Unit)? = null,
    onRetryFailedSend: ((String) -> Unit)? = null,
    onDismissFailedSend: ((String) -> Unit)? = null,
    isSecondarySession: Boolean = false,
    isFoldedProcessChild: Boolean = false,
) {
    val tokens = LocalUiSkinTokens.current
    val provider = LocalUiSurfaceProvider.current
    val night = tokens.night
    val palette = tokens.palette
    val haptic = LocalHapticFeedback.current
    val inkMain = tokens.colors.inkPrimary
    val inkSub = tokens.colors.inkSecondary
    val accent = tokens.colors.accent
    val seal = tokens.colors.sealAccent

    val content = rememberStreamMessage(node, platformRenderer)
    val isUser = content.isUser
    val policy = currentStreamPolicy()
    val padBridge = LocalPadWorkbenchBridge.current
    // Folded mid-turn commentary bubbles share the concluding reply's whole-turn process timeline;
    // keep a single process trigger on the concluding reply (+ sticky pill) instead of repeating
    // identical heartbeat icons beside every expanded commentary bubble (P-2FI).
    val canViewProcess = node.canViewProcess() && !isFoldedProcessChild
    val processInMetadata = padBridge?.isLandscapePad == true && canViewProcess && !pureReadingMode
    val showFusedProcess = fusedProcessCount > 0 &&
        !(policy.process == StreamPolicy.Process.DETAIL && canViewProcess) && (tokens.capabilities.floatingChrome || !isUser)
    val row = StreamRowPresentation(
        policy = policy,
        isUser = isUser,
        reading = pureReadingMode,
        canViewProcess = canViewProcess && !processInMetadata,
        requiredMetadata = node.hostNotice() != null,
    )
    val nativeForm = row.form == StreamPolicy.Form.NATIVE
    val onAccentSurface = isUser && tokens.capabilities.floatingChrome && (nativeForm || row.isConversation)
    val messageInk = if (onAccentSurface) glassUserMessageInk(night) else inkMain
    val qaRecord = content.questionAnswer
    val presentation = content.platform
    val metaLabel = streamMessageMetadata(node)

    val unboxedAi = tokens.capabilities.unboxedAssistantMessages
    val nativeMetadata = when {
        qaRecord != null -> StreamRowEdge.Bottom
        tokens.capabilities.userMetadataInsideCard -> StreamRowEdge.Top
        isUser -> StreamRowEdge.Bottom
        else -> StreamRowEdge.Top
    }
    val metadataInsideCard = tokens.capabilities.userMetadataInsideCard &&
        isUser &&
        qaRecord == null &&
        nativeForm &&
        policy.metadata == StreamPolicy.Metadata.NATIVE
    val marginWidth = LocalReplyMarginWidth.current
    val showPlatformBadgeInMargin = marginWidth > 0.dp && !isUser && agent.isNotBlank()
    val showAgentAttribution = !isUser && agent.isNotBlank() && padBridge?.isLandscapePad != true
    val hasMetadata = if (processInMetadata || showPlatformBadgeInMargin || (marginWidth > 0.dp && !isUser && showFusedProcess)) {
        true
    } else if (tokens.capabilities.userMetadataInsideCard) {
        qaRecord == null || metaLabel.isNotEmpty() || presentation.badges.isNotEmpty()
    } else {
        metaLabel.isNotEmpty() || presentation.badges.isNotEmpty() || showAgentAttribution
    }

    val bubbleShape = remember(isUser, tokens.capabilities.floatingChrome, row.isConversation) {
        if (!tokens.capabilities.floatingChrome) {
            if (row.isConversation) {
                if (isUser) RoundedCornerShape(18.dp, 18.dp, 6.dp, 18.dp)
                else RoundedCornerShape(6.dp, 18.dp, 18.dp, 18.dp)
            } else {
                RoundedCornerShape(18.dp)
            }
        } else if (isUser) {
            RoundedCornerShape(20.dp, 20.dp, 6.dp, 20.dp)
        } else {
            RoundedCornerShape(6.dp, 20.dp, 20.dp, 20.dp)
        }
    }

    val inMargin = marginWidth > 0.dp && !isUser && !pureReadingMode && hasMetadata &&
        nativeForm && policy.metadata == StreamPolicy.Metadata.NATIVE && qaRecord == null

    val processTriggerIcon: @Composable () -> Unit = {
        val processLabel = stringResource(R.string.chat_paper_turn_process_title)
        ComposerMicroTooltipAnchor(
            tooltipText = processLabel,
            paper = !tokens.capabilities.floatingChrome,
            night = night,
            palette = palette,
            clickEnabled = true,
            onClick = { onViewProcess(node) },
            modifier = Modifier
                .testTag("stream-process-$sessionId:${node.id}")
                .clip(CircleShape)
                .background(
                    if (tokens.capabilities.floatingChrome) inkMain.copy(alpha = if (night) 0.10f else 0.06f)
                    else seal.copy(alpha = 0.10f)
                )
                .padding(horizontal = 6.dp, vertical = 4.dp),
        ) {
            PadInspectorTabGlyph(
                tab = PadInspectorTab.PROGRESS,
                tint = if (tokens.capabilities.floatingChrome) inkMain.copy(alpha = 0.85f) else seal,
                size = 13.dp,
            )
        }
    }

    val metadata: @Composable () -> Unit = {
        if (inMargin) {
            Column(
                modifier = Modifier.padding(top = 2.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp),
                horizontalAlignment = Alignment.Start,
            ) {
                if (showPlatformBadgeInMargin || processInMetadata) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (showPlatformBadgeInMargin) {
                            PocketRoleTile(agent, 18.dp, night)
                        }
                        if (processInMetadata) {
                            processTriggerIcon()
                        }
                    }
                }
                if (metaLabel.isNotEmpty()) {
                    Text(
                        text = metaLabel,
                        fontSize = if (tokens.capabilities.userMetadataInsideCard) 10.sp else 10.5.sp,
                        fontFamily = tokens.typography.metaFont,
                        color = when {
                            node.status == "failed" -> tokens.colors.danger
                            node.status == "uncertain" -> tokens.colors.warn
                            tokens.capabilities.floatingChrome -> inkSub.copy(alpha = 0.75f)
                            else -> inkSub
                        },
                        maxLines = 1,
                    )
                }
                if (showFusedProcess) {
                    TurnProcessToggleBar(
                        processCount = fusedProcessCount,
                        mainId = processMainId,
                        uiState = turnProcessUiState,
                        night = night,
                        palette = palette,
                        compact = true,
                    )
                }
                presentation.badges.forEach { badge ->
                    if (badge.labelRes == R.string.platform_badge_commentary) return@forEach
                    UnifiedMetaBadge(badge = badge, tokens = tokens, inkSub = inkSub)
                }
            }
        } else {
        StreamRowMetadataLine(
            modifier = when {
                metadataInsideCard -> Modifier
                qaRecord != null -> Modifier.padding(top = 4.dp, end = 2.dp)
                tokens.capabilities.userMetadataInsideCard && isUser -> Modifier.padding(vertical = 4.dp)
                tokens.capabilities.userMetadataInsideCard && !isUser -> Modifier.fillMaxWidth().padding(bottom = 7.dp)
                isUser -> Modifier.padding(top = 3.5.dp, end = 4.dp)
                else -> Modifier.padding(start = 4.dp, bottom = 5.dp)
            },
            wrap = processInMetadata || policy.metadata != StreamPolicy.Metadata.NATIVE || row.menuEdge != null,
            gap = if (isUser && !tokens.capabilities.userMetadataInsideCard) 5.dp else 6.dp,
            paperRule = tokens.colors.divider.copy(alpha = 0.7f)
                .takeIf { tokens.capabilities.showEditorialDoubleRules && !isUser && nativeForm },
        ) {
            if (tokens.capabilities.userMetadataInsideCard && isUser && qaRecord == null) {
                Text(
                    text = stringResource(R.string.chat_paper_user_note_header),
                    fontSize = 9.5.sp,
                    fontFamily = tokens.typography.metaFont,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.8.sp,
                    color = seal,
                )
            }
            if (showAgentAttribution) {
                val arrivalStamp = if (tokens.capabilities.showEditorialDoubleRules && isBottomTail && !userScrolledAway) {
                    Modifier.paperStateInk(sessionId to node.id, node.status, accent) { before, after ->
                        val firstFinal = printsFinalReply(before, after) && printedReply.value != node.id
                        if (firstFinal) printedReply.value = node.id
                        firstFinal
                    }
                } else {
                    Modifier
                }
                Box(modifier = arrivalStamp) {
                    PocketRoleTile(agent, if (tokens.capabilities.floatingChrome) 17.dp else 18.dp, night)
                }
                val normalizedAgent = agent.trim().lowercase()
                val agentDisplayLabel = when {
                    normalizedAgent == "apm" -> "APM"
                    normalizedAgent.isEmpty() -> stringResource(R.string.chat_role_assistant)
                    else -> localizedPlatformName(normalizedAgent)
                }
                Text(
                    text = agentDisplayLabel,
                    fontSize = if (tokens.capabilities.floatingChrome) 11.5.sp else 12.sp,
                    fontFamily = tokens.typography.titleFont,
                    fontWeight = if (tokens.capabilities.floatingChrome) FontWeight.SemiBold else FontWeight.Bold,
                    color = if (tokens.capabilities.floatingChrome) inkMain.copy(alpha = 0.78f) else inkMain,
                    maxLines = 1,
                )
            }
            val badges: @Composable () -> Unit = {
                presentation.badges.forEach { badge ->
                    UnifiedMetaBadge(badge = badge, tokens = tokens, inkSub = inkSub)
                }
            }
            val badgesBeforeTime = if (tokens.capabilities.userMetadataInsideCard) qaRecord != null else isUser
            if (badgesBeforeTime) badges()
            if (metaLabel.isNotEmpty()) {
                Text(
                    text = metaLabel,
                    fontSize = when {
                        tokens.capabilities.userMetadataInsideCard && isUser -> 9.5.sp
                        isUser -> 10.sp
                        tokens.capabilities.userMetadataInsideCard -> 10.sp
                        else -> 10.5.sp
                    },
                    fontFamily = tokens.typography.metaFont,
                    color = when {
                        node.status == "failed" -> tokens.colors.danger
                        node.status == "uncertain" -> tokens.colors.warn
                        tokens.capabilities.floatingChrome -> inkSub.copy(alpha = if (isUser) 0.72f else 0.75f)
                        else -> inkSub
                    },
                    maxLines = if (isUser) Int.MAX_VALUE else 1,
                )
            }
            if (!badgesBeforeTime) badges()
            if (processInMetadata) {
                processTriggerIcon()
                if (showFusedProcess) {
                    TurnProcessToggleBar(
                        processCount = fusedProcessCount,
                        mainId = processMainId,
                        uiState = turnProcessUiState,
                        night = night,
                        palette = palette,
                        compact = true,
                    )
                }
            }
        }
        }
    }

    val nativeDetail = !tokens.capabilities.floatingChrome && !isUser
    val process: @Composable () -> Unit = {
        if (!tokens.capabilities.floatingChrome) {
            Box(
                modifier = Modifier
                    .padding(top = if (row.processEdge(nativeDetail = nativeDetail) == StreamRowEdge.Top) 0.dp else 8.dp)
                    .clip(tokens.shapes.badge)
                    .then(with(provider) { Modifier.chipSurface(tokens = tokens, tint = seal, selected = false) })
                    .testTag("stream-process-$sessionId:${node.id}")
                    .clickable(role = Role.Button) { onViewProcess(node) }
                    .padding(horizontal = 8.dp, vertical = 3.5.dp),
            ) {
                Text(
                    text = stringResource(R.string.chat_paper_process_chevron),
                    fontSize = 10.5.sp,
                    fontFamily = tokens.typography.metaFont,
                    fontWeight = FontWeight.SemiBold,
                    color = seal,
                )
            }
        } else {
            TextButton(
                onClick = { onViewProcess(node) },
                modifier = Modifier.testTag("stream-process-$sessionId:${node.id}"),
            ) {
                Text(
                    text = stringResource(R.string.chat_turn_process_chevron),
                    color = inkMain,
                    fontSize = 12.sp,
                )
            }
        }
    }

    val screenWidthDp = LocalConfiguration.current.screenWidthDp
    val responsiveUserMaxWidth = if (padBridge?.isLandscapePad == true) {
        if (padBridge.isSplitActive) {
            ((screenWidthDp * 0.5f) * 0.74f).coerceIn(260f, 440f).dp
        } else {
            (screenWidthDp * 0.56f).coerceIn(360f, 600f).dp
        }
    } else {
        null
    }

    ReplyWithMargin(
        width = marginWidth,
        marginalNote = metadata.takeIf { inMargin },
        alignment = row.alignment(if (isUser) Alignment.End else Alignment.Start),
    ) {
            if (tokens.capabilities.showEditorialDateDividers) {
                val date = remember(node.timestampMs, older?.timestampMs) {
                    val day = journalDay(node.timestampMs)
                    day?.takeIf { it != older?.let { turn -> journalDay(turn.timestampMs) } }
                }
                if (date != null) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 6.dp, bottom = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        HorizontalDivider(modifier = Modifier.weight(1f), thickness = 0.7.dp, color = tokens.colors.divider)
                        Text(
                            text = "${date.year} · ${date.monthValue.toString().padStart(2, '0')} · ${date.dayOfMonth.toString().padStart(2, '0')}",
                            fontSize = 10.5.sp,
                            fontFamily = tokens.typography.metaFont,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 1.2.sp,
                            color = inkSub,
                        )
                        HorizontalDivider(modifier = Modifier.weight(1f), thickness = 0.7.dp, color = tokens.colors.divider)
                    }
                }
            }

            val subagentLink = remember(node.raw) { node.raw?.let { SubagentLink.fromActivity(it) } }
            if (!tokens.capabilities.floatingChrome && !isUser && subagentLink != null) {
                SubagentLinkRow(subagentLink, inkMain, inkSub, true, night, palette)
            }

            StreamRowChrome(
                edge = StreamRowEdge.Top,
                row = row,
                nativeMetadata = nativeMetadata,
                nativeDetail = nativeDetail,
                modifier = row.width(Modifier),
                hasMetadata = hasMetadata && !metadataInsideCard && !inMargin,
                ink = inkMain,
                onMenu = { onTurnTap(node) },
                process = process,
                metadata = metadata,
            )

            if (qaRecord != null) {
                QuestionAnswerHistoryCard(
                    record = qaRecord,
                    night = night,
                    palette = palette,
                    paper = !tokens.capabilities.floatingChrome,
                    highlighted = isHighlighted,
                    onClick = { onTurnTap(node) },
                    onLongClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onTurnTap(node)
                    },
                    modifier = row.width(
                        if (isUser) Modifier.widthIn(min = 212.dp, max = responsiveUserMaxWidth ?: if (tokens.capabilities.floatingChrome) 316.dp else 318.dp)
                        else Modifier.fillMaxWidth(),
                    ),
                )
            } else {
                val surfaceModifier = resolveUnifiedBubbleSurface(
                    provider = provider,
                    tokens = tokens,
                    form = row.form,
                    shape = bubbleShape,
                    isUser = isUser,
                    highlighted = isHighlighted,
                )
                // Keep floating-chrome ContinuousRoundedRectangle outlines on a decorative layer so tall bubbles
                // never clip descendant hit tests (ISS-250).
                val separateSurface = tokens.capabilities.floatingChrome
                val lumenAccent = if (onAccentSurface) {
                    remember(night, accent) { resolveGlassUserBubbleMaterial(night, accent).bottom }
                } else {
                    accent
                }
                val allowBubbleLumen = !LocalReduceMotion.current
                val lumen = rememberGlassTouchLumenLayers(
                    shape = bubbleShape,
                    night = night,
                    accent = lumenAccent,
                    enabled = allowBubbleLumen && tokens.capabilities.supportsLiveBackdrop && (row.isConversation || nativeForm),
                    paper = !tokens.capabilities.floatingChrome,
                    bodyGlowScale = if (onAccentSurface) GLASS_USER_NIGHT_TOUCH_SCALE else 1f,
                )
                val bubbleInteraction = remember { MutableInteractionSource() }
                val nativeWidth = when {
                    isUser && !tokens.capabilities.floatingChrome -> Modifier.widthIn(min = 128.dp, max = responsiveUserMaxWidth ?: 312.dp)
                    isUser -> Modifier.widthIn(max = responsiveUserMaxWidth ?: 296.dp)
                    else -> Modifier.fillMaxWidth()
                }
            val nativePadding = when {
                isUser && !tokens.capabilities.floatingChrome -> PaddingValues(start = 13.dp, end = 14.dp, top = 10.dp, bottom = 10.dp)
                isUser -> PaddingValues(horizontal = 14.dp, vertical = 10.dp)
                unboxedAi -> PaddingValues(2.dp)
                else -> PaddingValues(horizontal = 15.dp, vertical = 12.dp)
            }
            Box(
                modifier = Modifier
                    .then(row.width(nativeWidth))
                    .then(if (separateSurface) Modifier else surfaceModifier)
                    .then(lumen.input)
                    .then(if (onAccentSurface) Modifier else lumen.light)
                    .combinedClickable(
                        interactionSource = bubbleInteraction,
                        indication = if (!tokens.capabilities.floatingChrome) LocalIndication.current else null,
                        onClick = { onTurnTap(node) },
                        onLongClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            if (isUser) onReEditTurn(node) else onQuoteTurn(node)
                        },
                    ),
            ) {
                if (separateSurface) {
                    val light = if (onAccentSurface) lumen.light else Modifier
                    Box(Modifier.matchParentSize().then(surfaceModifier).then(light))
                }
                Column(
                    modifier = Modifier.padding(row.padding(nativePadding)),
                    verticalArrangement = if (!tokens.capabilities.floatingChrome) Arrangement.spacedBy(if (isUser) 5.dp else 6.dp) else Arrangement.Top,
                ) {
                    if (metadataInsideCard && (!pureReadingMode || row.requiredMetadata)) {
                        metadata()
                    }
                    if ((tokens.capabilities.floatingChrome || isUser) && subagentLink != null) {
                        SubagentLinkRow(subagentLink, inkMain, inkSub, !tokens.capabilities.floatingChrome, night, palette)
                    }
                    if (showFusedProcess && !processInMetadata && !inMargin) {
                        TurnProcessToggleBar(
                            processCount = fusedProcessCount,
                            mainId = processMainId,
                            uiState = turnProcessUiState,
                            night = night,
                            palette = palette,
                            compact = false,
                        )
                        if (tokens.capabilities.floatingChrome) Spacer(Modifier.height(6.dp))
                    }
                    node.attachments.forEach { att ->
                        AttachmentBubbleItem(
                            att = att,
                            resources = resources,
                            onImageTap = onImageTap,
                            nightMode = night,
                            palette = palette,
                            onAccentSurface = onAccentSurface && night,
                        )
                        if (tokens.capabilities.floatingChrome) Spacer(Modifier.height(6.dp))
                    }
                    StreamProcessContent(
                        node = node,
                        presentation = presentation,
                        policy = policy,
                        sessionId = sessionId,
                        resources = resources,
                        night = night,
                        palette = palette,
                        detailReachable = !pureReadingMode && canViewProcess,
                        onDetail = { onViewProcess(node) },
                        toolCapsuleInMetadata = processInMetadata,
                    )
                    val richImages = remember(node.id, node.richRefs) { resolveRichImageRefs(node) }
                    val richAudios = remember(node.id, node.richRefs) { resolveRichAudioRefs(node) }
                    val richMediaLayout = remember(node.id, isUser, node.status, node.fullText, node.richRefs) {
                        if (!isUser && node.status != "streaming" && node.richRefs.isNotEmpty() && node.fullText.isNotBlank()) {
                            splitChatMessageRichMediaBlocks(node.fullText, node.richRefs)
                        } else {
                            null
                        }
                    }
                    val useInlineRichMedia = richMediaLayout?.hasInlineImages == true
                    if (node.fullText.isNotBlank()) {
                        CompositionLocalProvider(
                            LocalParagraphMarkers provides markers,
                            LocalContentColor provides messageInk,
                            LocalQuoteBlockJump provides quoteJumpHandler,
                        ) {
                            val handleMessageLink: ((String) -> Unit)? = remember(
                                sessionId,
                                node.id,
                                node.fullText,
                                node.documentRefs,
                                node.hasServerDocumentRefs,
                                onOpenMarkdownDoc,
                                onOpenExternalLink,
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
                                        } else {
                                            null
                                        }
                                        if (docReq != null) {
                                            onOpenMarkdownDoc?.invoke(docReq)
                                        } else if (!isInAppMarkdownHref(href)) {
                                            onOpenExternalLink?.invoke(href)
                                        }
                                    }
                                }
                            }
                            StreamRowTypography(row.form) {
                                if (useInlineRichMedia && richMediaLayout != null) {
                                    ChatRichMediaBlocksColumn(
                                        blocks = richMediaLayout.blocks,
                                        gallery = richMediaLayout.allGalleryRefs,
                                        sessionId = sessionId,
                                        messageId = node.id,
                                        stableKeyPrefix = node.id,
                                        resources = resources,
                                        xmlTagRules = xmlTagRules,
                                        nightMode = night,
                                        palette = palette,
                                        accent = accent,
                                        onAccentSurface = onAccentSurface,
                                        onOpenLightbox = onRichMediaTap,
                                        onOpenExternalLink = handleMessageLink,
                                    )
                                } else {
                                    PacedStreamingMessageBody(
                                        sessionId = sessionId,
                                        messageId = node.id,
                                        fullText = node.fullText,
                                        status = node.status,
                                        isUser = isUser,
                                        onAccentSurface = onAccentSurface,
                                        canStreamLive = canStreamLive,
                                        pacePreset = streamPacePreset,
                                        freezeDisplay = !isUser && freezeDisplay,
                                        nightMode = night,
                                        palette = palette,
                                        xmlTagRules = xmlTagRules,
                                        accent = if (isUser) seal else accent,
                                        inkSub = inkSub,
                                        richRefs = node.richRefs,
                                        onOpenExternalLink = handleMessageLink,
                                        isSecondarySession = isSecondarySession,
                                        rhythm = policy.rhythm,
                                        paper = !tokens.capabilities.floatingChrome,
                                    )
                                }
                            }
                        }
                    }
                    val trailingRichMedia = if (useInlineRichMedia && richMediaLayout != null) {
                        richMediaLayout.remainingMediaRefs
                    } else {
                        richImages
                    }
                    val lightboxGallery = if (useInlineRichMedia && richMediaLayout != null) {
                        richMediaLayout.allGalleryRefs
                    } else {
                        richImages
                    }
                    if (trailingRichMedia.isNotEmpty() && (tokens.capabilities.floatingChrome || !isUser)) {
                        if (tokens.capabilities.floatingChrome && node.fullText.isNotBlank()) Spacer(Modifier.height(8.dp))
                        RichMediaImageGallery(
                            sessionId = sessionId,
                            messageId = node.id,
                            refs = trailingRichMedia,
                            resources = resources,
                            nightMode = night,
                            palette = palette,
                            onOpenLightbox = onRichMediaTap,
                            lightboxGallery = lightboxGallery,
                        )
                    }
                    if (richAudios.isNotEmpty()) {
                        if (node.fullText.isNotBlank() || trailingRichMedia.isNotEmpty()) {
                            Spacer(Modifier.height(8.dp))
                        }
                        RichMediaAudioList(
                            sessionId = sessionId,
                            messageId = node.id,
                            refs = richAudios,
                            resources = resources,
                            nightMode = night,
                            palette = palette,
                        )
                    }
                    if (node.documentRefs.isNotEmpty() && onOpenMarkdownDoc != null) {
                        if (tokens.capabilities.floatingChrome && (node.fullText.isNotBlank() || richImages.isNotEmpty())) {
                            Spacer(Modifier.height(8.dp))
                        }
                        DocumentRefChipsRow(
                            sessionId = sessionId,
                            messageId = node.id,
                            documentRefs = node.documentRefs,
                            nightMode = night,
                            onAccentSurface = onAccentSurface,
                            onOpenMarkdownDoc = onOpenMarkdownDoc,
                        )
                    }
                }
            }
        }

        StreamRowChrome(
            edge = StreamRowEdge.Bottom,
            row = row,
            nativeMetadata = nativeMetadata,
            nativeDetail = nativeDetail,
            modifier = row.width(Modifier),
            hasMetadata = hasMetadata && !metadataInsideCard && !inMargin,
            ink = inkMain,
            onMenu = { onTurnTap(node) },
            process = process,
            metadata = metadata,
        )

        if (isUser && node.status == "failed" && node.operationId.isNotBlank() &&
            (onRetryFailedSend != null || onDismissFailedSend != null)
        ) {
            Row(
                modifier = Modifier.padding(top = 6.dp, end = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (onRetryFailedSend != null) {
                    with(provider) {
                        Box(
                            modifier = Modifier
                                .clip(tokens.shapes.chip)
                                .chipSurface(tokens = tokens, tint = tokens.colors.accent, selected = true)
                                .clickable(role = Role.Button) { onRetryFailedSend(node.operationId) }
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.chat_send_failed_retry),
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = tokens.colors.accent,
                            )
                        }
                    }
                }
                if (onDismissFailedSend != null) {
                    with(provider) {
                        Box(
                            modifier = Modifier
                                .clip(tokens.shapes.chip)
                                .chipSurface(tokens = tokens, tint = tokens.colors.danger, selected = false)
                                .clickable(role = Role.Button) { onDismissFailedSend(node.operationId) }
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.chat_send_failed_clear),
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Medium,
                                color = tokens.colors.danger,
                            )
                        }
                    }
                }
            }
        }
    }
}

internal fun computeStickyMarginOffsetPx(
    containerTopInRootPx: Float,
    containerHeightPx: Int,
    railHeightPx: Int,
    viewportTopInRootPx: Float,
    stickyTopInsetPx: Float,
): Float {
    if (!containerTopInRootPx.isFinite() || !viewportTopInRootPx.isFinite()) return 0f
    val maxOffsetPx = (containerHeightPx - railHeightPx).coerceAtLeast(0).toFloat()
    if (maxOffsetPx <= 0f) return 0f
    val desiredCeilingInRootPx = viewportTopInRootPx + stickyTopInsetPx.coerceAtLeast(0f)
    return (desiredCeilingInRootPx - containerTopInRootPx).coerceIn(0f, maxOffsetPx)
}

private class StickyMarginGeometryHolder {
    var containerTopInRootPx: Float = Float.NaN
    var containerHeightPx: Int = 0
    var railHeightPx: Int = 0
}

@Composable
private fun ReplyWithMargin(
    width: Dp,
    marginalNote: (@Composable () -> Unit)?,
    alignment: Alignment.Horizontal,
    content: @Composable ColumnScope.() -> Unit,
) {
    val stickyAnchor = LocalStreamStickyMarginAnchor.current
    val geometry = remember { StickyMarginGeometryHolder() }
    var stickyOffsetPx by remember { mutableIntStateOf(0) }
    val recomputeOffset = {
        val anchor = stickyAnchor
        val next = if (anchor != null) {
            computeStickyMarginOffsetPx(
                containerTopInRootPx = geometry.containerTopInRootPx,
                containerHeightPx = geometry.containerHeightPx,
                railHeightPx = geometry.railHeightPx,
                viewportTopInRootPx = anchor.viewportTopInRootPx,
                stickyTopInsetPx = anchor.stickyTopInsetPx,
            ).roundToInt()
        } else {
            0
        }
        if (next != stickyOffsetPx) {
            stickyOffsetPx = next
        }
    }
    val rootMod = if (marginalNote != null && stickyAnchor != null) {
        Modifier
            .fillMaxWidth()
            .onPlaced { coords ->
                geometry.containerTopInRootPx = coords.positionInRoot().y
                geometry.containerHeightPx = coords.size.height
                recomputeOffset()
            }
    } else {
        Modifier.fillMaxWidth()
    }
    Box(rootMod) {
        val inset = if (marginalNote == null) Modifier.padding(horizontal = width / 2)
            else Modifier.padding(start = width)
        Column(inset.fillMaxWidth(), horizontalAlignment = alignment, content = content)
        if (marginalNote != null) {
            Box(
                Modifier
                    .align(Alignment.TopStart)
                    .width(width)
                    .padding(end = 8.dp)
                    .onSizeChanged {
                        if (geometry.railHeightPx != it.height) {
                            geometry.railHeightPx = it.height
                            recomputeOffset()
                        }
                    }
                    .offset { IntOffset(0, stickyOffsetPx) },
            ) {
                marginalNote()
            }
        }
    }
}

@Composable
private fun resolveUnifiedBubbleSurface(
    provider: UiSurfaceProvider,
    tokens: UiSkinTokens,
    form: StreamPolicy.Form,
    shape: Shape,
    isUser: Boolean,
    highlighted: Boolean,
): Modifier {
    val accent = tokens.colors.sealAccent
    val rule = if (tokens.capabilities.showEditorialDoubleRules) tokens.colors.divider else tokens.colors.inkPrimary.copy(alpha = 0.19f)
    val glow = if (tokens.capabilities.showEditorialDoubleRules) tokens.colors.insetBg else accent.copy(alpha = 0.13f)
    val focus = if (highlighted) {
        Modifier.border(0.75.dp, accent.copy(alpha = 0.7f), shape)
    } else {
        Modifier
    }
    return when (form) {
        StreamPolicy.Form.NATIVE -> with(provider) {
            Modifier.messageSurface(
                tokens = tokens,
                shape = shape,
                isUser = isUser,
                highlighted = highlighted,
            )
        }
        StreamPolicy.Form.BUBBLES -> when {
            !tokens.capabilities.floatingChrome -> Modifier
                .background(if (isUser) tokens.colors.insetBg else tokens.colors.cardBg, shape)
                .border(0.5.dp, rule, shape)
                .then(focus)
            else -> with(provider) {
                Modifier.messageSurface(
                    tokens = tokens,
                    shape = shape,
                    isUser = isUser,
                    highlighted = highlighted,
                )
            }
        }
        StreamPolicy.Form.TERMINAL -> {
            val terminalShape = RoundedCornerShape(4.dp)
            val stock = if (tokens.capabilities.showEditorialDoubleRules) tokens.colors.insetBg else tokens.colors.inkPrimary.copy(alpha = 0.055f)
            Modifier.background(stock, terminalShape)
                .border(0.5.dp, if (highlighted) accent else rule, terminalShape)
        }
        StreamPolicy.Form.JOURNAL -> (if (highlighted) Modifier.background(glow) else Modifier)
            .drawBehind {
                val stroke = (if (isUser) 1.5.dp else 0.75.dp).toPx()
                val x = if (layoutDirection == LayoutDirection.Ltr) {
                    stroke / 2
                } else {
                    size.width - stroke / 2
                }
                drawLine(
                    color = if (isUser || highlighted) accent else rule,
                    start = Offset(x, 0f),
                    end = Offset(x, size.height),
                    strokeWidth = stroke,
                )
            }
        StreamPolicy.Form.READER -> (if (highlighted) Modifier.background(glow, shape) else Modifier)
            .then(focus)
    }
}

@Composable
private fun UnifiedMetaBadge(
    badge: MessageMetaBadge,
    tokens: UiSkinTokens,
    inkSub: Color,
) {
    val col = when (badge.tone) {
        MessageMetaBadge.BadgeTone.ACCENT -> tokens.colors.accent
        MessageMetaBadge.BadgeTone.WARN -> tokens.colors.warn
        MessageMetaBadge.BadgeTone.LIVE -> tokens.colors.live
        MessageMetaBadge.BadgeTone.DANGER -> tokens.colors.danger
        MessageMetaBadge.BadgeTone.NEUTRAL -> inkSub
    }
    val fill = if (tokens.capabilities.floatingChrome) {
        col.copy(alpha = if (tokens.night) 0.085f else 0.075f)
            .compositeOver(tokens.colors.cardBg.copy(alpha = if (tokens.night) 0.84f else 0.76f))
    } else {
        col.copy(alpha = if (tokens.night) 0.07f else 0.045f)
            .compositeOver(tokens.colors.cardBg.copy(alpha = 0.90f))
    }
    val borderAlpha = if (tokens.capabilities.showEditorialDoubleRules) 0.55f else if (tokens.night) 0.34f else 0.24f
    Box(
        modifier = Modifier
            .clip(tokens.shapes.badge)
            .background(fill)
            .border(0.65.dp, col.copy(alpha = borderAlpha), tokens.shapes.badge)
            .padding(
                horizontal = if (tokens.capabilities.showEditorialDoubleRules) 5.dp else 6.5.dp,
                vertical = if (tokens.capabilities.showEditorialDoubleRules) 1.dp else 1.5.dp,
            ),
    ) {
        Text(
            text = badge.localizedLabel(),
            fontSize = if (tokens.capabilities.showEditorialDoubleRules) 9.sp else 9.5.sp,
            fontFamily = tokens.typography.metaFont,
            fontWeight = if (tokens.capabilities.showEditorialDoubleRules) FontWeight.Bold else FontWeight.SemiBold,
            color = ContrastGuard.badgeInk(col, fill, tokens.night),
            maxLines = 1,
        )
    }
}
