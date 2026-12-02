@file:JvmName("PaperStationerySheetKt")
@file:JvmMultifileClass

package com.lumi.agentpocket

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.R

/**
 * Dedicated Paper Journal Turn Process Folio (zero Liquid Glass calls).
 */
@Composable
internal fun PaperTurnProcessPage(
    state: TurnProcessProjection,
    onToast: (String) -> Unit = {},
    onClose: () -> Unit
) {
    val night = state.night
    val palette = state.palette
    val ink = JournalPaper.ink(night)
    val inkMuted = JournalPaper.inkMuted(night)
    val rule = JournalPaper.rule(night)
    val margin = JournalPaper.margin(night)
    val stamp = JournalPaper.stamp(palette, night)
    var readerRequest by remember(state.sessionId) { mutableStateOf<ReaderSheetRequest?>(null) }

    JournalBottomSheet(onDismissRequest = onClose, night = night, palette = palette) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp)
                .padding(bottom = 26.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "PROCESS LOG",
                        fontSize = 9.5.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.2.sp,
                        color = stamp
                    )
                    Text(
                        text = stringResource(R.string.chat_paper_turn_process_title),
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = ink
                    )
                }
                JournalCloseButton(night = night, onClick = onClose)
            }
            HorizontalDivider(thickness = 1.dp, color = rule)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .journalCard(night, cornerRadius = 6.dp, note = false)
                    .drawBehind {
                        drawLine(
                            color = margin.copy(alpha = 0.65f),
                            start = Offset(10.dp.toPx(), 10.dp.toPx()),
                            end = Offset(10.dp.toPx(), size.height - 10.dp.toPx()),
                            strokeWidth = 2.dp.toPx()
                        )
                    }
                    .padding(start = 20.dp, end = 14.dp, top = 12.dp, bottom = 14.dp)
            ) {
                TurnProcessContent(
                    state = state,
                    ink = ink,
                    muted = inkMuted,
                    loading = stringResource(R.string.chat_paper_turn_process_loading),
                    paper = true,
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
    }
    readerRequest?.let { req ->
        FileAndDiffReaderSheet(
            request = req,
            paper = true,
            night = night,
            palette = palette,
            onToast = onToast,
            onDismiss = { readerRequest = null }
        )
    }
}
