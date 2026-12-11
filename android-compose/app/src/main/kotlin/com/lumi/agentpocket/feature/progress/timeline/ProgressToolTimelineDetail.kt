package com.lumi.agentpocket

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

@Composable
internal fun ToolActivityRowHeader(
    row: LiveToolActivity,
    title: String,
    badgeText: String,
    badgeColor: Color,
    available: Boolean,
    open: Boolean,
    ink: Color,
    muted: Color,
    onToggle: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = available, onClick = onToggle)
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            ToolOriginBadge(row, ink)
            Text(
                text = title,
                color = ink,
                fontSize = 12.5.sp,
                lineHeight = 16.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.padding(top = 1.dp)
        ) {
            if (badgeText.isNotEmpty()) {
                Text(
                    text = badgeText,
                    color = badgeColor,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Medium,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                    maxLines = 1,
                    softWrap = false
                )
            }
            if (available) {
                Text(
                    text = if (open) "\u25BE" else "\u25B8",
                    color = muted,
                    fontSize = 11.sp
                )
            }
        }
    }
}

@Composable
internal fun ToolActivityDetailContent(
    row: LiveToolActivity,
    sessionId: String,
    open: Boolean,
    error: Boolean,
    content: ToolActivityDetail?,
    resources: ChatResources?,
    ink: Color,
    muted: Color,
    night: Boolean,
    palette: String,
    @Suppress("UNUSED_PARAMETER") paper: Boolean,
    onRetry: () -> Unit,
    onOpenImage: (OpenedRichMediaImage) -> Unit,
    onOpenFileDiff: ((String, ToolActivityChild) -> Unit)?,
    selectedStream: String? = null,
    streamBuffers: Map<String, ToolExecutionStreamBuffer> = emptyMap(),
    streamErrors: Map<String, Boolean> = emptyMap(),
    outputUpgradeError: Boolean = false,
    loadingExecutionPage: Boolean = false,
    onSelectStream: ((String) -> Unit)? = null,
    onLoadEarlierOutput: ((String, Long) -> Unit)? = null,
    onLoadNextOutput: ((String, Long) -> Unit)? = null,
    onRetryStream: ((String) -> Unit)? = null,
    onRetryOutputUpgrade: (() -> Unit)? = null,
) {
    val activeTokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val skinTokens = if (activeTokens.night == night && activeTokens.palette == palette) {
        activeTokens
    } else {
        remember(surfaceProvider, night, palette) {
            surfaceProvider.resolveTokens(night = night, palette = palette)
        }
    }
    when {
        error -> Text(
            stringResource(if (open) R.string.chat_tool_detail_load_failed else R.string.chat_tool_preview_load_failed),
            Modifier.clickable(onClick = onRetry).padding(vertical = 5.dp),
            color = skinTokens.colors.danger,
            fontSize = 12.sp
        )
        content == null -> {
            if (open) Text(stringResource(R.string.chat_tool_detail_loading), color = muted, fontSize = 12.sp, lineHeight = 17.sp)
            else LinearProgressIndicator(Modifier.width(92.dp).height(2.dp), color = muted)
        }
        else -> {
            if (resources != null) {
                RichMediaImageGallery(sessionId, row.id, content.images, resources, night, palette, onOpenImage)
            }
            if (open) {
                if (outputUpgradeError) {
                    Text(
                        text = stringResource(R.string.chat_tool_detail_load_failed),
                        modifier = Modifier
                            .clickable(enabled = onRetryOutputUpgrade != null, role = Role.Button) {
                                onRetryOutputUpgrade?.invoke()
                            }
                            .padding(vertical = 5.dp),
                        color = skinTokens.colors.danger,
                        fontSize = 12.sp,
                    )
                }
                val execution = content.execution
                if (execution != null) {
                    ToolExecutionSection(
                        execution = execution,
                        selectedStream = selectedStream,
                        streamBuffers = streamBuffers,
                        streamErrors = streamErrors,
                        loadingPage = loadingExecutionPage,
                        onSelectStream = onSelectStream,
                        onLoadEarlier = onLoadEarlierOutput,
                        onLoadNext = onLoadNextOutput,
                        onRetryStream = onRetryStream,
                    )
                }
                val showLegacyText = content.text.isNotBlank() &&
                    (content.children.isEmpty() || content.text != row.detailSummary) &&
                    (execution == null || (execution.command.isNullOrBlank() && execution.parameters.isNullOrBlank() && execution.streams.isEmpty()))
                if (showLegacyText) {
                    Text(content.text, color = muted, fontSize = 12.sp, lineHeight = 17.sp)
                }
                if (content.children.isNotEmpty()) {
                    Column(
                        Modifier.fillMaxWidth().padding(start = 8.dp, bottom = 3.dp),
                        verticalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        content.children.forEach { child ->
                            key(child.id) {
                                ToolActivityChildRow(
                                    rowId = row.id,
                                    child = child,
                                    ink = ink,
                                    muted = muted,
                                    skinTokens = skinTokens,
                                    onOpenFileDiff = onOpenFileDiff
                                )
                            }
                        }
                        if (content.childrenTruncated) {
                            Text(stringResource(R.string.chat_tool_children_more), color = muted, fontSize = 11.sp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun localizedExecutionStreamLabel(name: String): String = when (name) {
    "combined" -> stringResource(R.string.chat_tool_exec_stream_combined)
    "stdout" -> stringResource(R.string.chat_tool_exec_stream_stdout)
    "stderr" -> stringResource(R.string.chat_tool_exec_stream_stderr)
    "result" -> stringResource(R.string.chat_tool_exec_stream_result)
    else -> name
}

@Composable
private fun ToolExecutionSection(
    execution: ToolExecutionDetail,
    selectedStream: String?,
    streamBuffers: Map<String, ToolExecutionStreamBuffer>,
    streamErrors: Map<String, Boolean>,
    loadingPage: Boolean,
    onSelectStream: ((String) -> Unit)?,
    onLoadEarlier: ((String, Long) -> Unit)?,
    onLoadNext: ((String, Long) -> Unit)?,
    onRetryStream: ((String) -> Unit)?,
) {
    val tokens = LocalUiSkinTokens.current
    val boxShape = RoundedCornerShape(8.dp)
    val chipShape = tokens.shapes.chip
    val boxBg = tokens.colors.insetBg
    val boxBorder = tokens.colors.divider.copy(alpha = 0.72f)
    val ink = tokens.colors.inkPrimary
    val muted = tokens.colors.inkSecondary
    val accent = tokens.colors.accent

    Column(
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (!execution.command.isNullOrBlank() || execution.exitCode != null) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(boxShape)
                    .background(boxBg, boxShape)
                    .border(0.65.dp, boxBorder, boxShape)
                    .padding(horizontal = 9.dp, vertical = 7.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = stringResource(R.string.chat_tool_exec_command),
                        color = muted,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.weight(1f))
                    if (execution.inputTruncated) {
                        Text(
                            text = stringResource(R.string.chat_tool_exec_input_truncated),
                            color = tokens.colors.warn,
                            fontSize = 10.sp,
                        )
                    }
                    if (execution.inputRedacted) {
                        Text(
                            text = stringResource(R.string.chat_tool_exec_input_redacted),
                            color = tokens.colors.warn,
                            fontSize = 10.sp,
                        )
                    }
                    execution.exitCode?.let { code ->
                        val exitColor = if (code == 0) tokens.colors.live else tokens.colors.danger
                        Text(
                            text = stringResource(R.string.chat_tool_child_exit_code, code),
                            color = exitColor,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            style = TextStyle(fontFeatureSettings = "tnum"),
                        )
                    }
                }
                execution.command?.takeIf(String::isNotBlank)?.let { cmd ->
                    SelectionContainer {
                        Text(
                            text = cmd,
                            color = ink,
                            fontSize = 11.5.sp,
                            lineHeight = 16.sp,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                }
            }
        }

        if (!execution.parameters.isNullOrBlank() && execution.parameters != execution.command) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(boxShape)
                    .background(boxBg, boxShape)
                    .border(0.65.dp, boxBorder, boxShape)
                    .padding(horizontal = 9.dp, vertical = 7.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = stringResource(R.string.chat_tool_exec_parameters),
                    color = muted,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                SelectionContainer {
                    Text(
                        text = execution.parameters,
                        color = ink.copy(alpha = 0.90f),
                        fontSize = 11.sp,
                        lineHeight = 15.5.sp,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }
        }

        if (execution.streams.isEmpty()) {
            Text(
                text = stringResource(
                    if (execution.isActive) R.string.chat_tool_exec_empty_running
                    else R.string.chat_tool_exec_empty_completed
                ),
                color = muted,
                fontSize = 11.5.sp,
                lineHeight = 16.sp,
            )
            return
        }

        val activeStreamName = selectedStream
            ?.takeIf { candidate -> execution.streams.any { it.name == candidate } }
            ?: execution.page?.stream?.takeIf { candidate -> execution.streams.any { it.name == candidate } }
            ?: execution.streams.first().name

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            execution.streams.forEach { stream ->
                val isSelected = stream.name == activeStreamName
                val hasStreamError = streamErrors[stream.name] == true
                val pillBg = if (isSelected) accent.copy(alpha = if (tokens.night) 0.22f else 0.14f) else boxBg
                val pillBorder = if (isSelected) accent.copy(alpha = 0.65f) else boxBorder
                Row(
                    modifier = Modifier
                        .clip(chipShape)
                        .background(pillBg, chipShape)
                        .border(0.7.dp, pillBorder, chipShape)
                        .clickable(enabled = (!isSelected || hasStreamError) && onSelectStream != null, role = Role.Tab) {
                            onSelectStream?.invoke(stream.name)
                        }
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = localizedExecutionStreamLabel(stream.name),
                        color = if (isSelected) accent else ink,
                        fontSize = 11.sp,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                        maxLines = 1,
                    )
                    Text(
                        text = formatExecutionByteCount(stream.totalBytes),
                        color = muted,
                        fontSize = 10.sp,
                        style = TextStyle(fontFeatureSettings = "tnum"),
                        maxLines = 1,
                    )
                }
            }
            if (execution.isActive) {
                Text(
                    text = stringResource(R.string.chat_tool_exec_live_following),
                    color = accent,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                )
            }
        }

        val activeBuffer = streamBuffers[activeStreamName]
            ?: execution.page?.takeIf { it.stream == activeStreamName }?.let { mergeExecutionPage(null, it) }
        val activeStreamHasError = streamErrors[activeStreamName] == true

        if (activeBuffer == null) {
            if (activeStreamHasError) {
                Text(
                    text = stringResource(R.string.chat_tool_detail_load_failed),
                    color = tokens.colors.danger,
                    fontSize = 11.5.sp,
                    modifier = Modifier
                        .clickable(enabled = onRetryStream != null, role = Role.Button) {
                            onRetryStream?.invoke(activeStreamName)
                        }
                        .padding(vertical = 4.dp),
                )
            } else {
                Text(
                    text = stringResource(R.string.chat_tool_exec_loading_page),
                    color = muted,
                    fontSize = 11.5.sp,
                )
            }
            return
        }

        if (activeStreamHasError) {
            Text(
                text = stringResource(R.string.chat_tool_detail_load_failed),
                color = tokens.colors.danger,
                fontSize = 11.sp,
                modifier = Modifier
                    .clickable(enabled = onRetryStream != null, role = Role.Button) {
                        onRetryStream?.invoke(activeStreamName)
                    }
                    .padding(vertical = 2.dp),
            )
        }

        if (activeBuffer.totalBytes == 0L && activeBuffer.text.isEmpty()) {
            Text(
                text = stringResource(
                    if (execution.isActive) R.string.chat_tool_exec_empty_running
                    else R.string.chat_tool_exec_empty_completed
                ),
                color = muted,
                fontSize = 11.5.sp,
                lineHeight = 16.sp,
            )
            return
        }

        val prevOffset = activeBuffer.previousOffset
        val nextOffset = activeBuffer.nextOffset
        val showRangeMeta = prevOffset != null || nextOffset != null || activeBuffer.redacted || execution.truncated
        if (showRangeMeta) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (prevOffset != null && onLoadEarlier != null) {
                    Text(
                        text = stringResource(
                            if (loadingPage) R.string.chat_tool_exec_loading_page
                            else R.string.chat_tool_exec_load_earlier
                        ),
                        color = accent,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clip(chipShape)
                            .background(accent.copy(alpha = if (tokens.night) 0.16f else 0.10f), chipShape)
                            .clickable(enabled = !loadingPage, role = Role.Button) {
                                onLoadEarlier(activeStreamName, prevOffset)
                            }
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
                Spacer(Modifier.weight(1f))
                if (activeBuffer.redacted) {
                    Text(
                        text = stringResource(R.string.chat_tool_exec_redacted),
                        color = tokens.colors.warn,
                        fontSize = 10.sp,
                    )
                }
                if (execution.truncated) {
                    Text(
                        text = stringResource(R.string.chat_tool_exec_truncated),
                        color = tokens.colors.warn,
                        fontSize = 10.sp,
                    )
                }
                Text(
                    text = "${formatExecutionByteCount(activeBuffer.startOffset)}\u2013${formatExecutionByteCount(activeBuffer.endOffset)} / ${formatExecutionByteCount(activeBuffer.totalBytes)}",
                    color = muted,
                    fontSize = 10.sp,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                    maxLines = 1,
                )
            }
        }

        val renderedText = remember(activeBuffer) { formatExecutionOutputText(activeBuffer) }
        val outputScroll = rememberScrollState()
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 300.dp)
                .clip(boxShape)
                .background(boxBg, boxShape)
                .border(0.65.dp, boxBorder, boxShape)
                .verticalScroll(outputScroll)
                .padding(horizontal = 9.dp, vertical = 7.dp),
        ) {
            SelectionContainer {
                Text(
                    text = renderedText,
                    color = ink.copy(alpha = 0.94f),
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp,
                    fontFamily = FontFamily.Monospace,
                )
            }
        }

        if (nextOffset != null && onLoadNext != null) {
            Text(
                text = stringResource(
                    if (loadingPage) R.string.chat_tool_exec_loading_page
                    else R.string.chat_tool_exec_load_next
                ),
                color = accent,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .clip(chipShape)
                    .background(accent.copy(alpha = if (tokens.night) 0.16f else 0.10f), chipShape)
                    .clickable(enabled = !loadingPage, role = Role.Button) {
                        onLoadNext(activeStreamName, nextOffset)
                    }
                    .padding(horizontal = 8.dp, vertical = 3.dp),
            )
        }
    }
}

@Composable
private fun ToolActivityChildRow(
    rowId: String,
    child: ToolActivityChild,
    ink: Color,
    muted: Color,
    skinTokens: UiSkinTokens,
    onOpenFileDiff: ((String, ToolActivityChild) -> Unit)?,
) {
    val editorial = !skinTokens.capabilities.floatingChrome
    val childLabel = formatToolActivityChildLabel(child)
    val childStatus = formatToolActivityChildStatus(child)
    val childFailColor = skinTokens.colors.danger
    val canOpenDiff = onOpenFileDiff != null && child.isDiffInspectable()
    val openDiffDesc = if (canOpenDiff) {
        stringResource(
            R.string.chat_reader_open_diff_desc,
            extractFileBasename(child.target.orEmpty().ifBlank { childLabel })
        )
    } else {
        null
    }
    val diffRowBg = if (editorial) {
        skinTokens.colors.insetBg
    } else {
        resolveGlassMaterialSpec(
            tier = GlassMaterialTier.INLAY_CONTROL,
            night = skinTokens.night,
            palette = skinTokens.palette
        ).inlayFill
    }
    val diffRowBorder = skinTokens.colors.divider.copy(alpha = if (editorial) 0.72f else 0.65f)
    val diffRowShape = RoundedCornerShape(if (editorial) 5.dp else 8.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (canOpenDiff) {
                    Modifier
                        .heightIn(min = 40.dp)
                        .clip(diffRowShape)
                        .background(diffRowBg, diffRowShape)
                        .border(0.7.dp, diffRowBorder, diffRowShape)
                        .semantics {
                            if (openDiffDesc != null) contentDescription = openDiffDesc
                        }
                        .clickable(role = Role.Button) {
                            onOpenFileDiff.invoke(rowId, child)
                        }
                        .padding(horizontal = 8.dp, vertical = 6.dp)
                } else {
                    Modifier
                }
            ),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            childLabel,
            Modifier.weight(1f),
            color = ink,
            fontSize = 12.sp,
            lineHeight = 16.sp
        )
        Text(
            childStatus,
            color = if (child.failed) childFailColor else muted,
            fontSize = 11.sp,
            lineHeight = 16.sp,
            style = TextStyle(fontFeatureSettings = "tnum")
        )
        if (canOpenDiff) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = muted.copy(alpha = 0.72f),
                modifier = Modifier.size(15.dp)
            )
        }
    }
}

@Composable
private fun formatToolActivityChildLabel(child: ToolActivityChild): String = when (child.kind) {
    ToolActivityChildKind.Command -> {
        val command = child.command ?: stringResource(R.string.chat_tool_child_command_fallback)
        listOfNotNull(command, child.target).joinToString(" \u00B7 ")
    }
    ToolActivityChildKind.File -> {
        val name = child.target ?: stringResource(R.string.chat_tool_child_file_fallback)
        when (child.fileOp) {
            ToolActivityChildFileOp.Add -> stringResource(R.string.chat_tool_child_file_add, name)
            ToolActivityChildFileOp.Write -> stringResource(R.string.chat_tool_child_file_write, name)
            ToolActivityChildFileOp.Update -> stringResource(R.string.chat_tool_child_file_update, name)
            ToolActivityChildFileOp.Delete -> stringResource(R.string.chat_tool_child_file_delete, name)
            ToolActivityChildFileOp.Move -> {
                val movedTo = child.movedTo
                if (!movedTo.isNullOrBlank()) stringResource(R.string.chat_tool_child_file_move_to, name, movedTo)
                else stringResource(R.string.chat_tool_child_file_move, name)
            }
            ToolActivityChildFileOp.Unknown -> name
        }
    }
}

@Composable
private fun formatToolActivityChildStatus(child: ToolActivityChild): String = when (child.statusKind) {
    ToolActivityChildStatusKind.ExitCode -> stringResource(R.string.chat_tool_child_exit_code, child.exitCode ?: 0)
    ToolActivityChildStatusKind.FailedUnknownExitCode -> stringResource(R.string.chat_tool_child_failed_unknown_exit)
    ToolActivityChildStatusKind.Running -> stringResource(R.string.chat_tool_child_running)
    ToolActivityChildStatusKind.Declined -> stringResource(R.string.chat_tool_child_declined)
    ToolActivityChildStatusKind.UnknownExitCode -> stringResource(R.string.chat_tool_child_unknown_exit)
    ToolActivityChildStatusKind.FileDiffCounts -> "+${child.added ?: 0} / \u2212${child.removed ?: 0}"
    ToolActivityChildStatusKind.FileDiffUnknown -> stringResource(R.string.chat_tool_child_file_diff_unknown)
    ToolActivityChildStatusKind.FileResultUnknown -> stringResource(R.string.chat_tool_child_file_result_unknown)
}
