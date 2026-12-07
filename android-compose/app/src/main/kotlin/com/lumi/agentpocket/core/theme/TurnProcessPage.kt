package com.lumi.agentpocket

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

internal data class TurnProcessProjection(val sessionId: String, val detail: TurnProcessDetail?, val night: Boolean, val palette: String)

@Composable
internal fun TurnProcessPage(
    state: TurnProcessProjection,
    onToast: (String) -> Unit = {},
    onClose: () -> Unit
) {
    val night = state.night
    val palette = state.palette
    val inkMain = DreamColors.inkPrimary(night, palette)
    var readerRequest by remember(state.sessionId) { mutableStateOf<ReaderSheetRequest?>(null) }
    StableGlassBottomSheet(
        onDismissRequest = onClose,
        night = night,
        palette = palette,
        contentColor = inkMain,
        highLegibility = true,
        preset = GlassSheetPreset.DENSE_READER
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 26.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = stringResource(R.string.chat_paper_turn_process_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = inkMain,
                    modifier = Modifier.weight(1f)
                )
                SheetCloseButton(night = night, inkMain = inkMain, onClick = onClose)
            }
            Spacer(Modifier.height(10.dp))
            TurnProcessContent(
                state = state,
                ink = inkMain,
                muted = DreamColors.inkSecondary(night, palette),
                loading = stringResource(R.string.chat_paper_turn_process_loading),
                modifier = Modifier.weight(1f, fill = false),
                paper = false,
                onOpenFileDiff = { activityId, child ->
                    readerRequest = ReaderSheetRequest.ToolChildDiff(
                        sessionId = state.sessionId,
                        activityId = activityId,
                        childId = child.id,
                        fileName = child.target.orEmpty().ifBlank { child.id },
                        op = child.fileOpWireValue(),
                        added = child.added,
                        removed = child.removed
                    )
                }
            )
        }
    }
    readerRequest?.let { req ->
        FileAndDiffReaderSheet(
            request = req,
            paper = false,
            night = night,
            palette = palette,
            onToast = onToast,
            onDismiss = { readerRequest = null }
        )
    }
}

@Composable
internal fun TurnProcessContent(
    state: TurnProcessProjection,
    ink: Color,
    muted: Color,
    loading: String,
    modifier: Modifier = Modifier,
    paper: Boolean = false,
    onOpenFileDiff: ((String, ToolActivityChild) -> Unit)? = null
) {
    val detail = state.detail
    val tools = detail?.tools.orEmpty()
    val allowImplicitOrdinals = detail?.availability != TurnToolAvailability.Partial
    val indexedSteps = remember(tools, allowImplicitOrdinals) {
        buildChronologicalSteps(tools, allowImplicitOrdinals = allowImplicitOrdinals)
    }
    val text = detail?.text ?: loading
    val listState = rememberLazyListState()
    val accent = if (paper) JournalPaper.stamp(state.palette, state.night) else DreamColors.themeAccent(state.palette, state.night)
    val processTitle = stringResource(R.string.chat_paper_turn_process_title)
    val totalRows = (if (indexedSteps.isNotEmpty()) 1 else 0) + indexedSteps.size + (if (text.isNotBlank()) 1 else 0)
    val showRail by remember(listState, totalRows) {
        derivedStateOf { listState.showOverflowFastScroller(totalRows, minItems = 3) }
    }
    Box(modifier = modifier.fillMaxWidth()) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(end = if (showRail) 12.dp else 0.dp),
            verticalArrangement = Arrangement.spacedBy(0.dp)
        ) {
            if (indexedSteps.isNotEmpty()) {
                val hasAbsoluteOrdinals = indexedSteps.all { it.absoluteOrdinal != null }
                item(key = "chronological_header") {
                    ChronologicalProcessHeader(
                        totalSteps = indexedSteps.size,
                        muted = muted,
                        modifier = Modifier.padding(bottom = 8.dp),
                        knownTotalSteps = if (hasAbsoluteOrdinals) indexedSteps.size else null,
                        hasAbsoluteOrdinals = hasAbsoluteOrdinals
                    )
                }
            }
            items(
                items = indexedSteps,
                key = { step -> "${state.sessionId}:${step.activity.id}" }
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
                    onOpenFileDiff = onOpenFileDiff
                )
            }
            if (text.isNotBlank()) item("summary") {
                SelectionContainer {
                    Text(
                        text = text,
                        style = MaterialTheme.typography.bodyMedium,
                        color = muted,
                        modifier = Modifier.padding(top = if (indexedSteps.isNotEmpty()) 8.dp else 0.dp)
                    )
                }
            }
        }
        if (showRail && totalRows > 0) {
            ListFastScroller(
                rowCount = totalRows,
                description = stringResource(R.string.common_fast_scroll_named, processTitle),
                previewAt = { idx ->
                    val stepOffset = if (indexedSteps.isNotEmpty()) 1 else 0
                    val step = indexedSteps.getOrNull(idx - stepOffset)
                    if (step != null) {
                        FastScrollPreview(
                            position = step.absoluteOrdinal?.let { "#$it" } ?: "\u2022",
                            title = step.activity.summary.ifBlank { step.activity.name.ifBlank { processTitle } }
                        )
                    } else {
                        FastScrollPreview("${idx + 1} / $totalRows", processTitle)
                    }
                },
                listState = listState,
                hasHeaderRow = false,
                paper = paper,
                night = state.night,
                palette = state.palette,
                ink = ink,
                secondary = muted,
                accent = accent,
                modifier = Modifier.matchParentSize()
            )
        }
    }
}
