package com.lumi.agentpocket

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun UnifiedAttachmentPicker(
    onDismiss: () -> Unit,
    onPickImage: () -> Unit,
    onPickFile: () -> Unit,
) {
    val tokens = LocalPocketSkinTokens.current
    val provider = LocalPocketSurfaceProvider.current
    provider.BottomSheet(
        onDismiss = onDismiss,
        tokens = tokens,
        preset = GlassSheetPreset.LIGHT_ACTION,
        fullBleedTop = false,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp)
                .padding(bottom = 26.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = stringResource(
                        if (tokens.showEditorialDoubleRules) R.string.chat_paper_attach_sheet_title
                        else R.string.chat_attach_sheet_title
                    ),
                    fontSize = 17.sp,
                    fontFamily = tokens.titleFont,
                    fontWeight = FontWeight.Bold,
                    color = tokens.inkPrimary,
                    modifier = Modifier.weight(1f),
                )
                UnifiedSheetCloseButton(
                    tokens = tokens,
                    provider = provider,
                    onClick = onDismiss,
                )
            }
            UnifiedAttachmentActionRow(
                isImage = true,
                label = stringResource(R.string.chat_attach_pick_image),
                tokens = tokens,
                provider = provider,
                onClick = onPickImage,
            )
            UnifiedAttachmentActionRow(
                isImage = false,
                label = stringResource(R.string.chat_attach_pick_file),
                tokens = tokens,
                provider = provider,
                onClick = onPickFile,
            )
        }
    }
}

@Composable
private fun UnifiedAttachmentActionRow(
    isImage: Boolean,
    label: String,
    tokens: PocketSkinTokens,
    provider: PocketSurfaceProvider,
    onClick: () -> Unit,
) {
    val accent = tokens.accent
    with(provider) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .clip(tokens.cardShape)
                .cardSurface(tokens = tokens)
                .clickable(role = Role.Button, onClick = onClick)
                .padding(horizontal = 14.dp, vertical = 14.dp),
        ) {
            Canvas(modifier = Modifier.size(20.dp)) {
                val sw = 1.65.dp.toPx()
                val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
                val w = size.width
                val h = size.height
                if (isImage) {
                    drawRoundRect(
                        color = accent,
                        topLeft = Offset(w * 0.12f, h * 0.16f),
                        size = Size(w * 0.76f, h * 0.68f),
                        cornerRadius = CornerRadius(3.dp.toPx()),
                        style = stroke,
                    )
                    drawCircle(
                        color = accent,
                        radius = 1.4.dp.toPx(),
                        center = Offset(w * 0.34f, h * 0.36f),
                    )
                    val mountain = Path().apply {
                        moveTo(w * 0.18f, h * 0.72f)
                        lineTo(w * 0.44f, h * 0.48f)
                        lineTo(w * 0.60f, h * 0.63f)
                        lineTo(w * 0.72f, h * 0.52f)
                        lineTo(w * 0.84f, h * 0.72f)
                    }
                    drawPath(mountain, color = accent, style = stroke)
                } else {
                    val doc = Path().apply {
                        moveTo(w * 0.24f, h * 0.12f)
                        lineTo(w * 0.58f, h * 0.12f)
                        lineTo(w * 0.78f, h * 0.32f)
                        lineTo(w * 0.78f, h * 0.88f)
                        lineTo(w * 0.24f, h * 0.88f)
                        close()
                    }
                    drawPath(doc, color = accent, style = stroke)
                    val fold = Path().apply {
                        moveTo(w * 0.58f, h * 0.12f)
                        lineTo(w * 0.58f, h * 0.32f)
                        lineTo(w * 0.78f, h * 0.32f)
                    }
                    drawPath(fold, color = accent, style = stroke)
                }
            }
            Text(
                text = label,
                fontSize = 15.sp,
                fontFamily = tokens.bodyFont,
                fontWeight = FontWeight.Medium,
                color = tokens.inkPrimary,
                modifier = Modifier.weight(1f),
            )
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = tokens.inkSecondary.copy(alpha = 0.72f),
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
internal fun UnifiedOutlineContent(
    state: ChatProjection,
    continuity: ChatContinuity,
    onJump: (String?) -> Unit,
    onJumpToUnloadedAnchor: (String, (Boolean) -> Unit) -> Unit,
    onLoadOlder: () -> Unit,
    onToggleMapMode: (() -> Unit)? = null,
    onDismiss: () -> Unit = {},
    readingId: String? = remember(continuity) { continuity.captureOutlinePosition() },
    embeddedInDock: Boolean = false,
) {
    val tokens = LocalPocketSkinTokens.current
    val resolvedAccent = if (tokens.floatingChrome) {
        lerp(tokens.accent, tokens.inkPrimary, 0.42f)
    } else {
        tokens.accent
    }
    OutlineContents(
        state = state,
        continuity = continuity,
        readingId = readingId,
        paper = !tokens.floatingChrome,
        ink = tokens.inkPrimary,
        secondary = tokens.inkSecondary,
        accent = resolvedAccent,
        onDismiss = onDismiss,
        onLoadOlder = onLoadOlder,
        onJumpToUnloadedAnchor = onJumpToUnloadedAnchor,
        onJump = { id ->
            if (state.useMapMode) onToggleMapMode?.invoke()
            onJump(id)
        },
        docked = embeddedInDock,
    )
}

@Composable
internal fun UnifiedOutlineSheet(
    state: ChatProjection,
    continuity: ChatContinuity,
    onJump: (String?) -> Unit,
    onJumpToUnloadedAnchor: (String, (Boolean) -> Unit) -> Unit,
    onLoadOlder: () -> Unit,
    onToggleMapMode: (() -> Unit)? = null,
    embeddedInDock: Boolean = false,
) {
    if (!embeddedInDock && !continuity.showOutlineSheet.value) return
    val tokens = LocalPocketSkinTokens.current
    val provider = LocalPocketSurfaceProvider.current
    val readingId = remember(continuity) { continuity.captureOutlinePosition() }
    val dismiss = {
        continuity.outlineQuery.value = ""
        continuity.showOutlineSheet.value = false
    }
    if (embeddedInDock) {
        UnifiedOutlineContent(
            state = state,
            continuity = continuity,
            onJump = onJump,
            onJumpToUnloadedAnchor = onJumpToUnloadedAnchor,
            onLoadOlder = onLoadOlder,
            onToggleMapMode = onToggleMapMode,
            onDismiss = {},
            readingId = readingId,
            embeddedInDock = true,
        )
        return
    }
    val dock = LocalShellAuxiliaryDock.current
    val body = rememberAuxiliaryContent(docked = dock != null) {
        UnifiedOutlineContent(
            state = state,
            continuity = continuity,
            onJump = onJump,
            onJumpToUnloadedAnchor = onJumpToUnloadedAnchor,
            onLoadOlder = onLoadOlder,
            onToggleMapMode = onToggleMapMode,
            onDismiss = dismiss,
            readingId = readingId,
            embeddedInDock = dock != null,
        )
    }
    if (dock != null) {
        dock.Present(ShellAuxiliaryKind.Outline, dismiss, body)
    } else {
        provider.BottomSheet(
            onDismiss = dismiss,
            tokens = tokens,
            preset = GlassSheetPreset.DENSE_READER,
            fullBleedTop = false,
        ) {
            body()
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun UnifiedTurnInspectContent(
    ui: TurnInspectorUi,
    showClose: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalPocketSkinTokens.current
    val provider = LocalPocketSurfaceProvider.current
    val node = ui.node
    val isUser = ui.isUser
    val isTucked = ui.isTucked
    val displayRef = ui.displayRef
    val metaText = formatTurnInspectorMeta(node.status, displayRef)
    val roleTint = if (isUser) tokens.sealAccent else tokens.accent
    val dangerTint = tokens.danger

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Tier 0: Header — role identity + metadata on left, tuck & optional close controls on right
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            with(provider) {
                Box(
                    modifier = Modifier
                        .clip(tokens.badgeShape)
                        .chipSurface(tokens = tokens, tint = roleTint, selected = true)
                        .padding(horizontal = 9.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = stringResource(
                            if (tokens.showEditorialDoubleRules) {
                                if (isUser) R.string.chat_paper_turn_badge_user else R.string.chat_paper_turn_badge_ai
                            } else {
                                if (isUser) R.string.chat_turn_badge_user else R.string.chat_turn_badge_ai
                            },
                            node.turnIndex + 1,
                        ),
                        fontSize = 11.5.sp,
                        fontFamily = tokens.titleFont,
                        fontWeight = FontWeight.Bold,
                        color = roleTint,
                    )
                }
            }
            if (metaText.isNotEmpty()) {
                Spacer(Modifier.width(8.dp))
                Text(
                    text = metaText,
                    fontSize = 11.5.sp,
                    fontFamily = tokens.metaFont,
                    color = tokens.inkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
            }
            Spacer(Modifier.weight(1f))
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (ui.canTuck) {
                    val tuckDesc = stringResource(
                        if (isTucked) R.string.chat_turn_action_untuck else R.string.chat_turn_action_tuck
                    )
                    with(provider) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(if (tokens.floatingChrome) 32.dp else 30.dp)
                                .clip(tokens.controlShape)
                                .toolbarIconSurface(tokens = tokens, active = isTucked)
                                .semantics { contentDescription = tuckDesc }
                                .clickable(role = Role.Button) { ui.dispatch(TurnInspectorAction.TOGGLE_TUCK) },
                        ) {
                            MessageSideTuckActionIcon(
                                tint = if (isTucked) tokens.accent else tokens.inkPrimary,
                                isTucked = isTucked,
                            )
                        }
                    }
                }
                if (showClose) {
                    UnifiedSheetCloseButton(
                        tokens = tokens,
                        provider = provider,
                        onClick = ui.dismiss,
                    )
                }
            }
        }

        if (ui.canRecall) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                with(provider) {
                    Row(
                        modifier = Modifier
                            .heightIn(min = 34.dp)
                            .clip(tokens.chipShape)
                            .chipSurface(tokens = tokens, tint = dangerTint, selected = false)
                            .clickable(role = Role.Button) { ui.dispatch(TurnInspectorAction.RECALL_AND_EDIT) }
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(R.string.chat_turn_recall_and_edit, displayRef),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = dangerTint,
                        )
                    }
                    Row(
                        modifier = Modifier
                            .heightIn(min = 34.dp)
                            .clip(tokens.chipShape)
                            .chipSurface(tokens = tokens, tint = tokens.inkSecondary, selected = false)
                            .clickable(role = Role.Button) { ui.dispatch(TurnInspectorAction.CHECK_RECEIPT) }
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(R.string.chat_turn_check_receipt),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = tokens.inkPrimary,
                        )
                    }
                }
            }
        }

        val dockItems = turnInspectorDockItems(
            ui = ui,
            paper = !tokens.floatingChrome,
            ink = tokens.inkPrimary,
            processTint = tokens.accent,
            editTint = tokens.sealAccent,
        )
        if (dockItems.isNotEmpty()) {
            with(provider) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(tokens.cardShape)
                        .cardSurface(tokens = tokens),
                ) {
                    TurnInspectorDockRow(items = dockItems, dividerColor = tokens.divider)
                }
            }
        }

        ui.gatewayActions?.invoke(!tokens.floatingChrome)

        if (ui.remoteActions.isNotEmpty()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                ui.remoteActions.forEach { action ->
                    val tint = when (action) {
                        RemoteTurnAction.RERUN -> tokens.accent
                        RemoteTurnAction.EDIT -> tokens.inkPrimary
                        RemoteTurnAction.DELETE -> dangerTint
                    }
                    val selected = action == RemoteTurnAction.RERUN
                    with(provider) {
                        Row(
                            modifier = Modifier
                                .heightIn(min = 34.dp)
                                .clip(tokens.chipShape)
                                .chipSurface(tokens = tokens, tint = tint, selected = selected)
                                .clickable(role = Role.Button) { ui.selectRemoteAction(action) }
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            when (action) {
                                RemoteTurnAction.RERUN -> TurnRetryIcon(tint)
                                RemoteTurnAction.EDIT -> TurnEditIcon(tint)
                                RemoteTurnAction.DELETE -> Unit
                            }
                            Text(
                                text = stringResource(action.label),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = tint,
                            )
                        }
                    }
                }
            }
        }

        HorizontalDivider(
            color = tokens.divider,
            thickness = if (tokens.floatingChrome) 0.6.dp else 0.8.dp,
        )

        if (ui.uncertainReceipt) {
            with(provider) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(tokens.cardShape)
                        .cardSurface(
                            tokens = tokens,
                            note = true,
                            accentEdge = tokens.warn,
                            stackedShadow = false,
                        )
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(R.string.chat_turn_uncertain_notice),
                        fontSize = 12.5.sp,
                        color = tokens.warn,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { ui.dispatch(TurnInspectorAction.CHECK_RECEIPT) }) {
                            Text(
                                text = stringResource(R.string.chat_turn_query_receipt),
                                color = tokens.accent,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        TextButton(onClick = { ui.dispatch(TurnInspectorAction.DISMISS_UNCERTAIN) }) {
                            Text(
                                text = stringResource(R.string.chat_turn_dismiss_uncertain),
                                color = tokens.inkSecondary,
                            )
                        }
                    }
                }
            }
        }

        if (ui.failedLocalSend) {
            with(provider) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(tokens.cardShape)
                        .cardSurface(
                            tokens = tokens,
                            note = true,
                            accentEdge = dangerTint,
                            stackedShadow = false,
                        )
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(R.string.chat_turn_failed_notice),
                        fontSize = 12.5.sp,
                        color = dangerTint,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { ui.dispatch(TurnInspectorAction.RETRY_FAILED_SEND) }) {
                            Text(
                                text = stringResource(R.string.chat_send_failed_retry),
                                color = tokens.accent,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        TextButton(onClick = { ui.dispatch(TurnInspectorAction.DISMISS_FAILED_SEND) }) {
                            Text(
                                text = stringResource(R.string.chat_send_failed_clear),
                                color = dangerTint,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun UnifiedTurnInspectSheet(
    ui: TurnInspectorUi,
    showClose: Boolean = true,
    embeddedInDock: Boolean = false,
    bodyContent: @Composable ColumnScope.() -> Unit = {},
) {
    val tokens = LocalPocketSkinTokens.current
    val provider = LocalPocketSurfaceProvider.current
    val content: @Composable ColumnScope.() -> Unit = {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp)
                .padding(top = if (embeddedInDock) 12.dp else 0.dp, bottom = 26.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            UnifiedTurnInspectContent(
                ui = ui,
                showClose = showClose && !embeddedInDock,
            )
            bodyContent()
        }
    }
    if (embeddedInDock) {
        Column(
            modifier = Modifier.fillMaxSize(),
            content = content,
        )
    } else {
        provider.BottomSheet(
            onDismiss = ui.dismiss,
            tokens = tokens,
            preset = GlassSheetPreset.DENSE_READER,
            fullBleedTop = false,
            content = content,
        )
    }
}

@Composable
private fun UnifiedSheetCloseButton(
    tokens: PocketSkinTokens,
    provider: PocketSurfaceProvider,
    onClick: () -> Unit,
) {
    val closeDesc = stringResource(R.string.common_close)
    with(provider) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(44.dp)
                .semantics { contentDescription = closeDesc }
                .clickable(role = Role.Button, onClick = onClick),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(if (tokens.floatingChrome) 32.dp else 30.dp)
                    .clip(tokens.controlShape)
                    .toolbarIconSurface(tokens = tokens, active = false),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = null,
                    tint = tokens.inkPrimary,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}
