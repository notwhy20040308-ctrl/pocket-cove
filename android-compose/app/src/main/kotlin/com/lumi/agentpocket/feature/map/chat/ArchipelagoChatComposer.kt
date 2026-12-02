package com.lumi.agentpocket

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material3.*
import androidx.compose.ui.focus.focusRequester
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.lumi.agentpocket.R
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.capsule.ContinuousCapsule
import com.kyant.capsule.ContinuousRoundedRectangle

/**
 * Pure optical core token for the unified iOS 26 floating Liquid Glass chat islands (ISS-164 / P-U7).
 * Delegates directly to [resolveChatFloatingIslandCore] so top bar and bottom wide composer card
 * share 100% identical glass core, optical refraction, top sheen, and border across all 4 themes.
 */
internal fun resolveComposerCapsuleCore(night: Boolean, palette: String, focused: Boolean): Color =
    resolveChatFloatingIslandCore(night = night, palette = palette)

internal fun resolveComposerOrbCore(
    night: Boolean,
    palette: String,
    active: Boolean,
    danger: Boolean = false
): Color {
    val accent = DreamColors.themeAccent(palette, night)
    return when {
        danger -> lerp(DreamColors.Danger, Color(0xFF1A070A), if (night) 0.26f else 0.32f)
            .copy(alpha = if (night) 0.86f else 0.90f)
        active -> lerp(accent, Color(0xFF080E18), if (night) 0.32f else 0.35f)
            .copy(alpha = if (night) 0.86f else 0.90f)
        night -> lerp(Color(0xFF0B1324), accent, 0.15f).copy(alpha = 0.74f)
        else -> lerp(Color.White, accent, 0.055f).copy(alpha = 0.70f)
    }
}

internal fun resolveComposerFloatingSurfaceCore(
    night: Boolean,
    palette: String,
    tint: Color? = null
): Color {
    val accent = tint ?: DreamColors.themeAccent(palette, night)
    return if (night) {
        lerp(Color(0xFF09101E), accent, 0.14f).copy(alpha = 0.78f)
    } else {
        lerp(Color.White, accent, 0.065f).copy(alpha = 0.74f)
    }
}

/**
 * Embedded single-layer translucent fill for 34dp toolbar icon circles inside the unified Liquid Glass card
 * (strictly zero nested blur / zero dull flat gray block).
 */
internal fun resolveComposerToolbarIconCore(
    night: Boolean,
    palette: String,
    active: Boolean = false
): Color {
    val accent = DreamColors.themeAccent(palette, night)
    val inkMain = DreamColors.inkPrimary(night, palette)
    return when {
        active -> resolveComposerOrbCore(night = night, palette = palette, active = true)
        night -> Color.White.copy(alpha = 0.085f)
        else -> lerp(Color.White, inkMain, 0.06f).copy(alpha = 0.42f)
    }
}

/**
 * Delicate 0.5dp top-rim micro-shimmer for circular icon controls embedded inside the unified glass card.
 */
internal fun Modifier.composerSubtleTopRim(
    shape: Shape,
    night: Boolean,
    accent: Color = Color.Unspecified,
    emphasized: Boolean = false
): Modifier = drawWithCache {
    val outline = shape.createOutline(size, layoutDirection, this)
    val rimBrush = Brush.verticalGradient(
        0.00f to Color.White.copy(alpha = if (night) (if (emphasized) 0.56f else 0.28f) else (if (emphasized) 0.92f else 0.78f)),
        0.48f to if (emphasized && accent != Color.Unspecified) accent.copy(alpha = if (night) 0.28f else 0.24f) else Color.Transparent,
        1.00f to Color.White.copy(alpha = if (night) 0.06f else 0.18f)
    )
    val stroke = Stroke(width = if (emphasized) 0.75.dp.toPx() else 0.5.dp.toPx())
    onDrawWithContent {
        drawContent()
        drawOutline(outline = outline, brush = rimBrush, style = stroke)
    }
}

/**
 * Delicate 0.85dp top-rim specular catchlight arc for independent floating Liquid Glass pills & orbs.
 */
internal fun Modifier.composerTopSpecularRim(
    shape: Shape,
    night: Boolean,
    accent: Color,
    emphasized: Boolean = false
): Modifier = drawWithCache {
    val outline = shape.createOutline(size, layoutDirection, this)
    val rimBrush = Brush.verticalGradient(
        0.00f to Color.White.copy(alpha = if (night) (if (emphasized) 0.62f else 0.44f) else (if (emphasized) 0.96f else 0.86f)),
        0.38f to accent.copy(alpha = if (emphasized) (if (night) 0.42f else 0.34f) else (if (night) 0.14f else 0.12f)),
        0.78f to Color.Transparent,
        1.00f to Color.White.copy(alpha = if (night) 0.12f else 0.26f)
    )
    val stroke = Stroke(width = 0.85.dp.toPx())
    onDrawWithContent {
        drawContent()
        drawOutline(outline = outline, brush = rimBrush, style = stroke)
    }
}

/**
 * Pure vector icon for "Pause current turn and re-edit previous prompt" (rewind arc + edit pen).
 * Shared by Liquid Glass and Paper Journal composers (zero text labels, zero GlassProbe hits).
 */
@Composable
internal fun ComposerPauseEditIcon(
    tint: Color,
    modifier: Modifier = Modifier.size(13.5.dp)
) {
    Canvas(modifier) {
        val sw = 1.45.dp.toPx()
        val w = size.width
        val h = size.height
        // Diagonal edit pencil body (bottom-left to upper-right)
        val pen = Path().apply {
            moveTo(w * 0.22f, h * 0.78f)
            lineTo(w * 0.26f, h * 0.60f)
            lineTo(w * 0.68f, h * 0.18f)
            lineTo(w * 0.84f, h * 0.34f)
            lineTo(w * 0.42f, h * 0.76f)
            close()
        }
        drawPath(pen, tint, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
        // Small upper-left recall arrow cue
        val recall = Path().apply {
            moveTo(w * 0.42f, h * 0.18f)
            lineTo(w * 0.18f, h * 0.18f)
            lineTo(w * 0.18f, h * 0.40f)
        }
        drawPath(recall, tint, style = Stroke(sw * 0.92f, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
internal fun BoxScope.ArchipelagoChatComposer(
    state: ChatProjection,
    continuity: ChatContinuity,
    onStop: () -> Unit,
    onRetryAttachment: (String) -> Unit,
    onRemoveAttachment: (String) -> Unit,
    onDraftEditor: (Boolean) -> Unit,
    onSlashModel: () -> Unit,
    onUpdateDraft: (String) -> Unit,
    onClearSteerConflict: () -> Unit,
    onRefreshSession: () -> Unit,
    onPromoteQueued: (QueuedOperationItem) -> Unit = {},
    onCancelQueuedOnly: (QueuedOperationItem) -> Unit = {},
    onPauseAndEditLastInput: (String?, String, (String) -> Unit) -> Unit,
    onPollReceipt: (String) -> Unit,
    session: SessionProjection,
    paper: Boolean,
    surfaces: ChatSurfaces,
    pureReadingMode: Boolean,
    onHeightChange: (Int) -> Unit,
    canInPlaceEdit: Boolean,
    sendMode: WorkbenchModels.SendActionKind,
    selectSendMode: (WorkbenchModels.SendActionKind) -> Unit,
    submitDraft: (String, WorkbenchModels.SendActionKind) -> Boolean,
    allowsAttachments: Boolean,
    inputText: String,
    activeBanner: ComposerBanner?,
    chromeTuck: ImmersiveChromeBarBinding? = null,
    subagents: SubagentCounts = SubagentCounts(active = 0, total = 0),
    onInputFocusChange: (Boolean) -> Unit = {},
    onToast: (String) -> Unit = {},
) {
    val night = state.nightMode
    val palette = state.themePalette
    val inkMain = DreamColors.inkPrimary(night, palette)
    val inkSub = if (paper) DreamColors.inkSecondary(night, palette) else DreamColors.chatSecondary(night, palette)
    val accent = DreamColors.themeAccent(palette, night)
    val controls = state.sendControls
    var showAttachSheet by continuity.showAttachSheet
    var showRunProgressSheet by continuity.showRunProgressSheet
    var composerBanner by continuity.composerBanner
    val sessionSending = state.sending

    // Capability-driven action state (computed before progress bar so running pause-edit lives cleanly in StreamingProgressBar)
    val canWrite = controls.canQueue || controls.canSteer
    val anyUploading = state.pendingAttachments.any { it.state == "uploading" }
    val hasReadyAtt = state.pendingAttachments.any { it.state == "ready" }
    val canSubmitNow = !sessionSending && !anyUploading && (inputText.isNotBlank() || hasReadyAtt)
    val isReplaying = activeBanner?.kind == ComposerBannerKind.INPLACE_EDIT
    val modeReady = controls.canSend(sendMode, state.pendingAttachments.isNotEmpty())
    val showSteerHint = WorkbenchModels.shouldShowComposerSteerHint(
        sendMode = sendMode,
        controls = controls,
        online = state.connMeta.online
    )
    val latestUserNode = remember(state.mapData.turns) {
        state.mapData.turns.lastOrNull { it.role == "user" && it.fullText.isNotBlank() }
    }
    val canPauseRunningNow = session.writable && state.connMeta.online &&
        SessionCapabilities.resolveStopAction(session.capabilities, state.chatStatus) == SessionCapabilities.StopAction.INTERRUPT_TURN
    val hasDraftOrAtt = inputText.isNotBlank() || hasReadyAtt
    val showMorphStop = canPauseRunningNow && !hasDraftOrAtt && !isReplaying

    val triggerPauseAndEdit: () -> Unit = {
        onPauseAndEditLastInput(null, latestUserNode?.fullText.orEmpty()) { restoredText ->
            composerBanner = ComposerBanner(
                sessionId = session.id,
                kind = ComposerBannerKind.RE_EDIT,
                turn = PocketModels.TurnNode().apply {
                    role = "user"
                    fullText = restoredText
                    status = "cancelled"
                }
            )
        }
    }

    // Flagship Full-Width Dual-Zone Unified Liquid Glass Composer (hidden in Pure Reading Mode)
    AnimatedVisibility(
        visible = !pureReadingMode,
        enter = fadeIn() + slideInVertically { it / 2 },
        exit = fadeOut() + slideOutVertically { it / 2 },
        modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth()
    ) {
        val composerContent: @Composable () -> Unit = {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .then(if (paper) Modifier.background(JournalPaper.page(night)) else Modifier)
                .navigationBarsPadding()
                .imePadding()
                .onSizeChanged { onHeightChange(it.height) }
                .padding(horizontal = if (paper) 5.dp else 12.dp, vertical = if (paper) 2.dp else 8.dp)
                .then(if (paper) surfaces.bar(night, accent, composer = true) else Modifier)
                .then(if (paper) Modifier.padding(horizontal = 8.dp, vertical = 7.dp) else Modifier)
        ) {
            // Independent floating accessories directly above the wide composer card (0px when idle; 6.dp breathing gap when active)
            LocalHandoffDraftSlot.current(session.id)
            ComposerDraftBanner(
                continuity = continuity,
                canInPlaceEdit = canInPlaceEdit,
                activeBanner = activeBanner,
                night = night,
                palette = palette,
                inkMain = inkMain,
                accent = accent,
            )
            ComposerAttachments(
                attachments = state.pendingAttachments,
                onRetryAttachment = onRetryAttachment,
                onRemoveAttachment = onRemoveAttachment,
                night = night,
                palette = palette,
                inkMain = inkMain,
                inkSub = inkSub,
                accent = accent,
            )

            PendingInteractionChatDock(
                sessionId = session.id,
                night = night,
                palette = palette,
                paper = paper,
                onToast = onToast
            )

            val slashReceipts = LocalSlashController.current?.receipts?.values.orEmpty()
            val goalCardState = resolveGoalTaskCardState(
                sessionId = session.id,
                chatStatus = state.chatStatus,
                sessionStatus = state.activeSession?.status,
                streamCursorNotice = state.streamCursorNotice,
                runProgress = state.runProgress,
                planSteps = state.planSteps,
                receiptGroups = slashReceipts,
                sessionSubagentCounts = subagents,
                sessionGoal = state.sessionGoal
            )
            if (goalCardState.active) {
                GoalTaskStatusCard(
                    sessionId = session.id,
                    cardState = goalCardState,
                    turnStartedAt = state.sessionGoal?.startedAt?.ifBlank { null } ?: state.runProgress?.turnStartedAt,
                    paper = paper,
                    night = night,
                    palette = palette,
                    onOpenFullProgress = { showRunProgressSheet = true },
                    onOpenSubagents = { continuity.showSubagentsSheet.value = true },
                    canStopAndEdit = canPauseRunningNow,
                    onStopAndEdit = if (canPauseRunningNow) triggerPauseAndEdit else null,
                    onStopTurn = if (canPauseRunningNow) onStop else null,
                    expandRequestNonce = continuity.goalCardExpandNonce.intValue
                )
            }
            if (!goalCardState.suppressStreamingProgressBar) {
                StreamingProgressBar(
                    platform = session.agent,
                    chatStatus = state.chatStatus,
                    streamCursorStatus = state.streamCursorStatus,
                    runProgress = state.runProgress,
                    liveTools = state.liveTools,
                    planSteps = state.planSteps,
                    night = night,
                    palette = palette,
                    onOpenFullSheet = { showRunProgressSheet = true },
                    onPauseAndEdit = if (canPauseRunningNow) triggerPauseAndEdit else null,
                    onStopTurn = if (canPauseRunningNow && hasDraftOrAtt) onStop else null,
                    streamCursorNotice = state.streamCursorNotice
                )
            }

            // Explicit turn-conflict banner for Steer/Insert (independent floating glass capsule in glass skin)
            AnimatedVisibility(visible = !state.steerConflict.isNullOrBlank()) {
                state.steerConflict?.let { conflictMsg ->
                    val conflictShape = if (paper) RoundedCornerShape(6.dp) else ContinuousRoundedRectangle(16.dp)
                    val conflictMod = if (paper) {
                        Modifier
                            .fillMaxWidth()
                            .padding(bottom = 6.dp)
                            .clip(conflictShape)
                            .background(DreamColors.Warn.copy(alpha = if (night) 0.20f else 0.12f))
                            .border(0.85.dp, DreamColors.Warn.copy(alpha = 0.36f), conflictShape)
                    } else {
                        Modifier
                            .fillMaxWidth()
                            .padding(bottom = 6.dp)
                            .liquidGlassTier(
                                tier = GlassMaterialTier.FLOATING_ISLAND,
                                shape = conflictShape,
                                night = night,
                                palette = palette,
                                tint = DreamColors.Warn,
                                surfaceCore = resolveComposerFloatingSurfaceCore(night, palette, DreamColors.Warn),
                                elevation = if (night) 6.dp else 5.dp
                            )
                            .composerTopSpecularRim(conflictShape, night, DreamColors.Warn)
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = conflictMod.padding(horizontal = 11.dp, vertical = 7.dp)
                    ) {
                        Text(
                            text = conflictMsg,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = DreamColors.Warn,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.chat_refresh_status),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = accent,
                            modifier = Modifier
                                .clip(ContinuousCapsule)
                                .clickable {
                                    onClearSteerConflict()
                                    onRefreshSession()
                                }
                                .padding(horizontal = 6.dp, vertical = 3.dp)
                        )
                    }
                }
            }

            if (state.queuedOperations.isNotEmpty()) {
                QueuedMessagesTray(
                    items = state.queuedOperations,
                    canCancelQueued = controls.canCancelQueued,
                    supportsSteer = controls.steerDeclared,
                    busyOperations = state.busyQueuedOperations,
                    writable = session.writable,
                    online = state.connMeta.online,
                    night = night,
                    palette = palette,
                    onPromoteQueued = onPromoteQueued,
                    onEditQueued = { item ->
                        onPauseAndEditLastInput(item.operationId, item.text) { restoredText ->
                            composerBanner = ComposerBanner(
                                sessionId = session.id,
                                kind = ComposerBannerKind.RE_EDIT,
                                turn = PocketModels.TurnNode().apply {
                                    role = "user"
                                    fullText = restoredText
                                    status = "cancelled"
                                }
                            )
                        }
                    },
                    onCancelQueuedOnly = onCancelQueuedOnly,
                    onPollReceipt = { opId -> onPollReceipt(opId) }
                )
            }

            // Smooth hint when Steer is selected while idle (floats cleanly above card; 0px when hidden)
            AnimatedVisibility(
                visible = showSteerHint,
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically()
            ) {
                val hintMod = if (paper) {
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 4.dp, end = 4.dp, bottom = 6.dp)
                } else {
                    Modifier
                        .padding(bottom = 6.dp)
                        .liquidGlassTier(
                            tier = GlassMaterialTier.FLOATING_GEM,
                            shape = ContinuousCapsule,
                            night = night,
                            palette = palette,
                            tint = DreamColors.Warn,
                            surfaceCore = resolveComposerFloatingSurfaceCore(night, palette, DreamColors.Warn),
                            elevation = 3.dp
                        )
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = hintMod
                ) {
                    Box(
                        modifier = Modifier
                            .size(5.5.dp)
                            .clip(CircleShape)
                            .background(DreamColors.Warn.copy(alpha = 0.90f))
                    )
                    Text(
                        text = controls.steerReason,
                        fontSize = 11.sp,
                        color = inkSub,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            val messageEnabled = canSubmitNow && if (isReplaying) {
                session.writable && state.connMeta.online && inputText.isNotBlank()
            } else modeReady

            val slash = SlashComposerSlot(state, session, continuity, paper, onUpdateDraft, onSlashModel,
                { submitDraft(inputText, sendMode) }, messageEnabled)
            val sendEnabled = messageEnabled || slash.handlesSubmit
            val paperStamp = JournalPaper.stamp(palette, night)
            val paperRule = JournalPaper.rule(night)

            var fieldFocused by remember { mutableStateOf(false) }
            val editorValue = continuity.editorValue(state.activeDraft)
            val inputFieldDesc = stringResource(R.string.chat_composer_input_desc)
            val attachDesc = stringResource(R.string.chat_composer_attach_desc)
            val slashDesc = stringResource(R.string.chat_composer_slash_desc)
            val expandEditorDesc = stringResource(R.string.chat_composer_expand_editor_desc)
            val interruptTurnDesc = stringResource(R.string.chat_composer_interrupt_turn_desc)
            val sendBtnDesc = when {
                isReplaying -> stringResource(R.string.chat_composer_replay_inplace_desc)
                sendMode == WorkbenchModels.SendActionKind.STEER -> stringResource(R.string.chat_composer_send_steer_desc)
                else -> stringResource(R.string.chat_composer_send_queue_desc)
            }
            val readOnlyOrOfflinePlaceholder = stringResource(
                if (!state.connMeta.online) R.string.chat_composer_offline_draft else R.string.chat_composer_readonly_session
            )

            if (paper) {
                // Paper stationery fallback (zero liquidGlass / zero GlassProbe)
                Column(modifier = Modifier.fillMaxWidth()) {
                    val paperInputShape = RoundedCornerShape(8.dp)
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(paperInputShape)
                            .background(JournalPaper.card(night))
                            .border(
                                width = if (fieldFocused) 1.4.dp else 0.9.dp,
                                color = if (fieldFocused) paperStamp else paperRule,
                                shape = paperInputShape
                            )
                    ) {
                        BasicTextField(
                            value = editorValue,
                            onValueChange = { continuity.edit(it, state.activeDraft, onUpdateDraft) },
                            keyboardOptions = slash.options,
                            keyboardActions = slash.actions,
                            minLines = 1,
                            maxLines = 5,
                            textStyle = TextStyle(
                                color = JournalPaper.ink(night),
                                fontSize = 15.sp,
                                lineHeight = 21.sp
                            ),
                            cursorBrush = SolidColor(paperStamp),
                            modifier = Modifier
                                .focusRequester(continuity.composerFocus)
                                .fillMaxWidth()
                                .semantics { contentDescription = inputFieldDesc }
                                .then(slash.keyModifier)
                                .onFocusChanged {
                                    fieldFocused = it.isFocused
                                    onInputFocusChange(it.isFocused)
                                },
                            decorationBox = { innerTextField ->
                                Box(
                                    contentAlignment = Alignment.CenterStart,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 11.dp)
                                        .heightIn(min = 24.dp)
                                ) {
                                    if (editorValue.text.isEmpty() && !canWrite) {
                                        Text(
                                            readOnlyOrOfflinePlaceholder,
                                            fontSize = 13.5.sp,
                                            color = JournalPaper.inkMuted(night).copy(alpha = 0.75f)
                                        )
                                    }
                                    innerTextField()
                                }
                            }
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(
                                horizontal = 4.dp,
                                vertical = ComposerToolbarMetrics.TOOLBAR_VERTICAL_PADDING_DP.dp
                            )
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(ComposerToolbarMetrics.LEFT_GROUP_SPACING_DP.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            if (allowsAttachments) {
                                ComposerMicroTooltipAnchor(
                                    tooltipText = stringResource(ComposerMicroTooltipSpec.labelResFor(ComposerActionHint.ATTACH)),
                                    paper = true,
                                    night = night,
                                    palette = palette,
                                    clickEnabled = controls.canQueue,
                                    onClick = { showAttachSheet = true },
                                    modifier = Modifier
                                        .size(ComposerToolbarMetrics.ICON_BUTTON_SIZE_DP.dp)
                                        .clip(RoundedCornerShape(7.dp))
                                        .journalIconButton(night = night, cornerRadius = 7.dp)
                                        .semantics { contentDescription = attachDesc }
                                ) { _ ->
                                    Icon(
                                        Icons.Rounded.Add,
                                        contentDescription = null,
                                        tint = if (controls.canQueue) JournalPaper.ink(night) else inkSub.copy(alpha = 0.40f),
                                        modifier = Modifier.size(ComposerToolbarMetrics.ADD_ICON_SIZE_DP.dp)
                                    )
                                }
                            }
                            ComposerMicroTooltipAnchor(
                                tooltipText = stringResource(ComposerMicroTooltipSpec.labelResFor(ComposerActionHint.SLASH)),
                                paper = true,
                                night = night,
                                palette = palette,
                                clickEnabled = slash.triggerEnabled,
                                onClick = slash.onTriggerSlash,
                                modifier = Modifier
                                    .size(ComposerToolbarMetrics.ICON_BUTTON_SIZE_DP.dp)
                                    .clip(RoundedCornerShape(7.dp))
                                    .then(
                                        if (slash.paletteVisible) Modifier.journalStamp(night = night, tint = paperStamp, selected = true, cornerRadius = 7.dp)
                                        else Modifier.journalIconButton(night = night, cornerRadius = 7.dp)
                                    )
                                    .semantics { contentDescription = slashDesc }
                            ) { _ ->
                                Text(
                                    text = "/",
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 17.sp,
                                    lineHeight = 18.sp,
                                    color = when {
                                        slash.paletteVisible -> paperStamp
                                        !slash.triggerEnabled -> inkSub.copy(alpha = 0.38f)
                                        else -> JournalPaper.ink(night)
                                    }
                                )
                            }
                            ComposerMicroTooltipAnchor(
                                tooltipText = stringResource(ComposerMicroTooltipSpec.labelResFor(ComposerActionHint.EXPAND_EDITOR)),
                                paper = true,
                                night = night,
                                palette = palette,
                                clickEnabled = true,
                                onClick = { onDraftEditor(true) },
                                modifier = Modifier
                                    .size(ComposerToolbarMetrics.ICON_BUTTON_SIZE_DP.dp)
                                    .clip(RoundedCornerShape(7.dp))
                                    .journalIconButton(night = night, cornerRadius = 7.dp)
                                    .semantics { contentDescription = expandEditorDesc }
                            ) { _ ->
                                ComposerExpandIcon(
                                    tint = JournalPaper.ink(night),
                                    modifier = Modifier.size(ComposerToolbarMetrics.EXPAND_ICON_SIZE_DP.dp)
                                )
                            }
                        }
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(ComposerToolbarMetrics.RIGHT_GROUP_SPACING_DP.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            SendModeChoices(
                                controls = controls,
                                selected = sendMode,
                                hasAttachments = state.pendingAttachments.isNotEmpty(),
                                night = night,
                                accent = accent,
                                palette = palette,
                                floating = false,
                                onSelect = selectSendMode
                            )
                            if (showMorphStop) {
                                val paperSeal = JournalPaper.margin(night)
                                ComposerMicroTooltipAnchor(
                                    tooltipText = stringResource(ComposerMicroTooltipSpec.labelResFor(ComposerActionHint.STOP_TURN)),
                                    paper = true,
                                    night = night,
                                    palette = palette,
                                    clickEnabled = true,
                                    onClick = onStop,
                                    modifier = Modifier
                                        .size(ComposerToolbarMetrics.ICON_BUTTON_SIZE_DP.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(paperSeal)
                                        .border(1.dp, paperSeal, RoundedCornerShape(8.dp))
                                        .semantics { contentDescription = interruptTurnDesc }
                                ) { _ ->
                                    Box(
                                        modifier = Modifier
                                            .size(ComposerToolbarMetrics.STOP_GLYPH_SIZE_DP.dp)
                                            .clip(RoundedCornerShape(2.5.dp))
                                            .background(JournalPaper.onSeal(night))
                                    )
                                }
                            } else {
                                ComposerMicroTooltipAnchor(
                                    tooltipText = stringResource(ComposerMicroTooltipSpec.labelResFor(ComposerActionHint.SEND_MESSAGE)),
                                    paper = true,
                                    night = night,
                                    palette = palette,
                                    clickEnabled = sendEnabled,
                                    onClick = {
                                        if (slash.handlesSubmit) slash.submit() else submitDraft(inputText, sendMode)
                                    },
                                    modifier = Modifier
                                        .size(ComposerToolbarMetrics.ICON_BUTTON_SIZE_DP.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(if (sendEnabled) paperStamp else JournalPaper.inset(night))
                                        .border(1.dp, if (sendEnabled) paperStamp else paperRule, RoundedCornerShape(8.dp))
                                        .semantics { contentDescription = sendBtnDesc }
                                ) { _ ->
                                    Icon(
                                        Icons.AutoMirrored.Rounded.Send,
                                        contentDescription = null,
                                        tint = if (sendEnabled) JournalPaper.onSeal(night) else inkSub.copy(alpha = 0.46f),
                                        modifier = Modifier.size(ComposerToolbarMetrics.SEND_ICON_SIZE_DP.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            } else {
                // Flagship Full-Width Dual-Zone Unified Liquid Glass Card (100% identical FLOATING_ISLAND spec as top bar)
                val cardShape = ContinuousRoundedRectangle(24.dp)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .chatFloatingIslandGlass(
                            night = night,
                            palette = palette,
                            tint = accent,
                            shape = cardShape,
                            focusedRim = fieldFocused
                        )
                ) {
                    // Upper Zone: 100% full-width direct writing on clear glass (zero wasted right column)
                    BasicTextField(
                        value = editorValue,
                        onValueChange = { continuity.edit(it, state.activeDraft, onUpdateDraft) },
                        keyboardOptions = slash.options,
                        keyboardActions = slash.actions,
                        minLines = 1,
                        maxLines = 5,
                        textStyle = TextStyle(
                            color = inkMain,
                            fontSize = 15.sp,
                            lineHeight = 21.sp
                        ),
                        cursorBrush = SolidColor(accent),
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics { contentDescription = inputFieldDesc }
                            .then(slash.keyModifier)
                            .onFocusChanged {
                                fieldFocused = it.isFocused
                                onInputFocusChange(it.isFocused)
                            },
                        decorationBox = { innerTextField ->
                            Box(
                                contentAlignment = Alignment.CenterStart,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 16.dp, end = 16.dp, top = 13.dp, bottom = 6.dp)
                                    .heightIn(min = 36.dp)
                            ) {
                                if (editorValue.text.isEmpty() && !canWrite) {
                                    Text(
                                        text = readOnlyOrOfflinePlaceholder,
                                        fontSize = 14.sp,
                                        color = inkSub
                                    )
                                }
                                innerTextField()
                            }
                        }
                    )

                    // Lower Zone: Spacious 38dp single-row toolbar (`+`, `/`, `⤢` ... `[⏳|⚡]` `[➤]`)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(
                                horizontal = ComposerToolbarMetrics.TOOLBAR_HORIZONTAL_PADDING_DP.dp,
                                vertical = ComposerToolbarMetrics.TOOLBAR_VERTICAL_PADDING_DP.dp
                            )
                    ) {
                        val toolCore = remember(night, palette) {
                            resolveComposerToolbarIconCore(night = night, palette = palette, active = false)
                        }
                        val slashActiveCore = remember(night, palette) {
                            resolveComposerToolbarIconCore(night = night, palette = palette, active = true)
                        }

                        // Left group: [+] [/] [⤢] (clean & airy; permission shield lives in Header Row 2)
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(ComposerToolbarMetrics.LEFT_GROUP_SPACING_DP.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            if (allowsAttachments) {
                                ComposerMicroTooltipAnchor(
                                    tooltipText = stringResource(ComposerMicroTooltipSpec.labelResFor(ComposerActionHint.ATTACH)),
                                    paper = false,
                                    night = night,
                                    palette = palette,
                                    clickEnabled = controls.canQueue,
                                    onClick = { showAttachSheet = true },
                                    modifier = Modifier
                                        .size(ComposerToolbarMetrics.ICON_BUTTON_SIZE_DP.dp)
                                        .clip(CircleShape)
                                        .background(toolCore)
                                        .composerSubtleTopRim(CircleShape, night, accent)
                                        .semantics { contentDescription = attachDesc }
                                ) { _ ->
                                    Icon(
                                        Icons.Rounded.Add,
                                        contentDescription = null,
                                        tint = if (controls.canQueue) inkMain else inkSub.copy(alpha = 0.42f),
                                        modifier = Modifier.size(ComposerToolbarMetrics.ADD_ICON_SIZE_DP.dp)
                                    )
                                }
                            }

                            ComposerMicroTooltipAnchor(
                                tooltipText = stringResource(ComposerMicroTooltipSpec.labelResFor(ComposerActionHint.SLASH)),
                                paper = false,
                                night = night,
                                palette = palette,
                                clickEnabled = slash.triggerEnabled,
                                onClick = slash.onTriggerSlash,
                                modifier = Modifier
                                    .size(ComposerToolbarMetrics.ICON_BUTTON_SIZE_DP.dp)
                                    .clip(CircleShape)
                                    .background(if (slash.paletteVisible) slashActiveCore else toolCore)
                                    .composerSubtleTopRim(CircleShape, night, accent, emphasized = slash.paletteVisible)
                                    .semantics { contentDescription = slashDesc }
                            ) { _ ->
                                Text(
                                    text = "/",
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 17.sp,
                                    lineHeight = 18.sp,
                                    color = when {
                                        slash.paletteVisible -> Color.White
                                        !slash.triggerEnabled -> inkSub.copy(alpha = 0.40f)
                                        else -> inkMain
                                    }
                                )
                            }

                            ComposerMicroTooltipAnchor(
                                tooltipText = stringResource(ComposerMicroTooltipSpec.labelResFor(ComposerActionHint.EXPAND_EDITOR)),
                                paper = false,
                                night = night,
                                palette = palette,
                                clickEnabled = true,
                                onClick = { onDraftEditor(true) },
                                modifier = Modifier
                                    .size(ComposerToolbarMetrics.ICON_BUTTON_SIZE_DP.dp)
                                    .clip(CircleShape)
                                    .background(toolCore)
                                    .composerSubtleTopRim(CircleShape, night, accent)
                                    .semantics { contentDescription = expandEditorDesc }
                            ) { _ ->
                                ComposerExpandIcon(
                                    tint = inkMain,
                                    modifier = Modifier.size(ComposerToolbarMetrics.EXPAND_ICON_SIZE_DP.dp)
                                )
                            }
                        }

                        // Right action group: [⏳ | ⚡] 38dp asymmetric mode pill + 38dp Send/Stop orb
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(ComposerToolbarMetrics.RIGHT_GROUP_SPACING_DP.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            SendModeChoices(
                                controls = controls,
                                selected = sendMode,
                                hasAttachments = state.pendingAttachments.isNotEmpty(),
                                night = night,
                                accent = accent,
                                palette = palette,
                                floating = false,
                                onSelect = selectSendMode
                            )

                            if (showMorphStop) {
                                val stopCore = resolveComposerOrbCore(
                                    night = night,
                                    palette = palette,
                                    active = true,
                                    danger = true
                                )
                                ComposerMicroTooltipAnchor(
                                    tooltipText = stringResource(ComposerMicroTooltipSpec.labelResFor(ComposerActionHint.STOP_TURN)),
                                    paper = false,
                                    night = night,
                                    palette = palette,
                                    clickEnabled = true,
                                    onClick = onStop,
                                    modifier = Modifier
                                        .size(ComposerToolbarMetrics.ICON_BUTTON_SIZE_DP.dp)
                                        .clip(CircleShape)
                                        .background(stopCore)
                                        .composerTopSpecularRim(CircleShape, night, DreamColors.Danger, emphasized = true)
                                        .semantics { contentDescription = interruptTurnDesc }
                                ) { _ ->
                                    Box(
                                        modifier = Modifier
                                            .size(ComposerToolbarMetrics.STOP_GLYPH_SIZE_DP.dp)
                                            .clip(RoundedCornerShape(3.dp))
                                            .background(Color.White)
                                    )
                                }
                            } else {
                                val sendCore = if (sendEnabled) {
                                    resolveComposerOrbCore(night = night, palette = palette, active = true)
                                } else {
                                    toolCore
                                }
                                ComposerMicroTooltipAnchor(
                                    tooltipText = stringResource(ComposerMicroTooltipSpec.labelResFor(ComposerActionHint.SEND_MESSAGE)),
                                    paper = false,
                                    night = night,
                                    palette = palette,
                                    clickEnabled = sendEnabled,
                                    onClick = {
                                        if (slash.handlesSubmit) slash.submit() else submitDraft(inputText, sendMode)
                                    },
                                    modifier = Modifier
                                        .size(ComposerToolbarMetrics.ICON_BUTTON_SIZE_DP.dp)
                                        .clip(CircleShape)
                                        .background(sendCore)
                                        .then(
                                            if (sendEnabled) {
                                                Modifier.composerTopSpecularRim(CircleShape, night, accent, emphasized = true)
                                            } else {
                                                Modifier.composerSubtleTopRim(CircleShape, night, accent)
                                            }
                                        )
                                        .semantics { contentDescription = sendBtnDesc }
                                ) { _ ->
                                    Icon(
                                        Icons.AutoMirrored.Rounded.Send,
                                        contentDescription = null,
                                        tint = if (sendEnabled) Color.White else inkMain.copy(alpha = 0.40f),
                                        modifier = Modifier.size(ComposerToolbarMetrics.SEND_ICON_SIZE_DP.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        }
        if (chromeTuck != null) {
            ImmersiveTuckableChromeBar(binding = chromeTuck, content = composerContent)
        } else {
            composerContent()
        }
    }
}

/**
 * Clean diagonal double-arrow expand vector (OpenInFull) shared by Liquid Glass and Paper composers.
 */
@Composable
internal fun ComposerExpandIcon(
    tint: Color,
    modifier: Modifier = Modifier.size(ComposerToolbarMetrics.EXPAND_ICON_SIZE_DP.dp)
) {
    Canvas(modifier) {
        val sw = 1.6.dp.toPx()
        val p = size.width * 0.16f
        val q = size.width * 0.84f
        val arm = size.width * 0.30f
        drawLine(tint, Offset(q - arm, p), Offset(q, p), sw, cap = StrokeCap.Round)
        drawLine(tint, Offset(q, p), Offset(q, p + arm), sw, cap = StrokeCap.Round)
        drawLine(tint, Offset(size.width * 0.54f, size.height * 0.46f), Offset(q, p), sw, cap = StrokeCap.Round)
        drawLine(tint, Offset(p, q - arm), Offset(p, q), sw, cap = StrokeCap.Round)
        drawLine(tint, Offset(p, q), Offset(p + arm, q), sw, cap = StrokeCap.Round)
        drawLine(tint, Offset(size.width * 0.46f, size.height * 0.54f), Offset(p, q), sw, cap = StrokeCap.Round)
    }
}
