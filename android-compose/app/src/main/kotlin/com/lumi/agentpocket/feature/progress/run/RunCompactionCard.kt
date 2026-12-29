package com.lumi.agentpocket

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

internal fun RunProgressModels.RunProgressSnapshot.compactionAnchor() =
    compaction?.startedAt?.takeIf { isCompacting && it.isNotBlank() } ?: turnStartedAt

@Composable
internal fun compactTitle(event: RunProgressModels.CompactionState): String =
    stringResource(if (event.isAuto) R.string.compact_auto_title else R.string.compact_title)

@Composable
internal fun CompactElapsed(anchor: String) {
    if (PocketModels.parseIsoMs(anchor) <= 0L) return
    val now by produceState(System.currentTimeMillis(), anchor) {
        while (true) {
            delay(1000)
            value = System.currentTimeMillis()
        }
    }
    Text(RunProgressModels.formatElapsedMmSs(anchor, now), color = LocalUiSkinTokens.current.colors.inkSecondary,
        fontSize = 11.sp, style = TextStyle(fontFeatureSettings = "tnum"))
}

@Composable
internal fun RunCompactionCard(event: RunProgressModels.CompactionState, turnStart: String?) {
    val tokens = LocalUiSkinTokens.current
    val ink = tokens.colors.inkPrimary
    val tint = if (event.isFailed) tokens.colors.warn else tokens.colors.live
    val surface = with(LocalUiSurfaceProvider.current) {
        Modifier.fillMaxWidth().floatingOverlaySurface(tokens = tokens, tint = tint, shape = tokens.shapes.card)
    }
    Column(surface.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            RuntimeIndicator(tint, event.isActive, compacting = event.isActive)
            Text(when {
                event.isActive -> compactTitle(event)
                event.isFailed -> stringResource(R.string.compact_failed)
                else -> stringResource(R.string.compact_done)
            }, color = ink, fontSize = 13.sp)
            if (event.isActive) {
                val source = when {
                    event.isManual -> stringResource(R.string.compact_manual)
                    event.isAuto -> stringResource(R.string.compact_auto)
                    else -> event.source.substringBefore('.')
                }
                if (source.isNotBlank()) Text(source, color = tint, fontSize = 10.sp,
                    modifier = with(LocalUiSurfaceProvider.current) {
                        Modifier.floatingOverlaySurface(tokens = tokens, tint = tint, shape = tokens.shapes.chip)
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    })
                Spacer(Modifier.weight(1f))
                CompactElapsed(event.startedAt.ifBlank { turnStart.orEmpty() })
            } else {
                val delta = event.formatReductionDelta()
                if (delta.isNotEmpty()) Text(delta, color = ink, fontSize = 11.sp)
            }
        }
        if (event.isActive) {
            val before = event.beforePercent?.let { String.format(java.util.Locale.getDefault(), "%.1f%%", it) }
                ?: event.beforeTokens?.let { WorkbenchModels.formatTokensCompact(it) }
            if (before != null) Text(stringResource(R.string.compact_before) + " · " + before, color = ink, fontSize = 11.sp)
            RuntimeTrack(tint, null, false, Modifier.fillMaxWidth(), converging = true)
            Text(stringResource(R.string.compact_hint), color = tokens.colors.inkSecondary, fontSize = 11.sp)
        }
    }
}

@Composable
internal fun RegisterCompactBar(sessionId: String, compacting: Boolean) {
    val controller = LocalSlashController.current ?: return
    if (!compacting || sessionId.isBlank()) return
    DisposableEffect(controller, sessionId) {
        val key = Any()
        controller.visibleCompactBars[key] = sessionId
        onDispose { controller.visibleCompactBars.remove(key) }
    }
}

@Composable
internal fun CompactSettlement(
    sessionId: String,
    event: RunProgressModels.CompactionState?,
    receipts: Collection<List<SlashReceipt>>,
) {
    val key = event?.eventKey(sessionId).orEmpty()
    var lastKey by rememberSaveable(sessionId) { mutableStateOf("") }
    var visible by remember(sessionId) { mutableStateOf(false) }
    val terminal = event != null && !event.isActive && key.isNotBlank()
    LaunchedEffect(sessionId, key, terminal) {
        visible = false
        if (!terminal || lastKey == key) return@LaunchedEffect
        lastKey = key
        if (receipts.any { group -> group.any { it.isCompact && it.intent.sid == sessionId &&
                it.mode in setOf(SlashReceipt.Mode.ACCEPTED, SlashReceipt.Mode.COMPLETED, SlashReceipt.Mode.FINISHED)
            } }) return@LaunchedEffect
        visible = true
        delay(SLASH_COMPACT_COMPLETED_DISMISS_MS)
        visible = false
    }
    if (visible && terminal && key == lastKey && event != null) RunCompactionCard(event, null)
}
