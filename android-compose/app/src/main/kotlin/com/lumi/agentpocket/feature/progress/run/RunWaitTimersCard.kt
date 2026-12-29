package com.lumi.agentpocket

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.RunProgressModels.WaitTimerItem
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import kotlinx.coroutines.delay

internal data class RuntimeCountdown(val compact: String, val badge: String, val fraction: Float?)

internal fun WaitTimerItem.countdown(nowMs: Long, prefix: String, remaining: String, due: String): RuntimeCountdown? {
    if (!isActive || kind == "cron") return null
    if (RunProgressModels.isTimerDueNow(dueAt, nowMs)) return RuntimeCountdown(due, due, 0f)
    val time = RunProgressModels.formatRemainingMmSs(dueAt, nowMs).ifEmpty { return null }
    val upperBound = cancellable && kind in setOf("wait_agent", "wait_command")
    return RuntimeCountdown(
        if (upperBound) "≤ $time" else "$prefix $time",
        if (upperBound) "≤ $time" else "$remaining $time",
        RunProgressModels.remainingProgressFraction(startedAt, dueAt, nowMs, durationMs)
    )
}

internal fun RunProgressModels.RunProgressSnapshot?.staleDuringRun(nowMs: Long): Boolean =
    !(this?.compaction?.isActive == true && PocketModels.parseIsoMs(compaction.startedAt).let {
        it > 0 && nowMs - it in 0L until 180_000L
    }) && RunProgressModels.isStaleWait(this?.lastEventAt, nowMs) &&
        this?.activeWaitTimers.orEmpty().none {
            it.kind != "cron" && PocketModels.parseIsoMs(it.dueAt) > nowMs
        }

@Composable
internal fun rememberWaitTime(timers: List<WaitTimerItem>): Long {
    val latestDue = remember(timers) {
        timers.filter { it.isActive && it.kind != "cron" }.maxOfOrNull { PocketModels.parseIsoMs(it.dueAt) } ?: 0L
    }
    if (latestDue <= 0L) return 0L
    return produceState(System.currentTimeMillis(), latestDue) {
        while (true) {
            value = System.currentTimeMillis()
            if (value >= latestDue) break
            delay(1000L)
        }
    }.value
}

@Composable
internal fun WaitTimerItem?.runtimeCountdown(nowMs: Long): RuntimeCountdown? {
    if (this == null) return null
    val prefix = when (kind) {
        "sleep" -> R.string.chat_wait_sleep
        "timer" -> R.string.chat_wait_timer
        else -> R.string.chat_wait_left
    }
    return countdown(nowMs, stringResource(prefix), stringResource(R.string.chat_wait_left), stringResource(R.string.chat_wait_due))
}

@Composable
internal fun RunWaitTimersCard(timers: List<WaitTimerItem>, nowMs: Long) {
    val tokens = LocalUiSkinTokens.current
    val colors = tokens.colors
    val surface = LocalUiSurfaceProvider.current
    val shape = tokens.shapes.chip
    val panel = with(surface) {
        Modifier.fillMaxWidth().floatingOverlaySurface(tokens = tokens, tint = colors.live, shape = tokens.shapes.card)
    }
    Column(panel.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        timers.forEach { timer ->
            val countdown = timer.runtimeCountdown(nowMs)
            val source = when (timer.source) {
                "codex.sleep" -> "Codex · sleep"
                "codex.wait" -> "Codex · wait"
                "codex.wait_agent" -> "Codex · wait_agent"
                "antigravity.schedule" -> "Antigravity · schedule"
                else -> timer.source
            }
            Text(timer.label, color = colors.inkPrimary, fontSize = 12.sp)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val chip = Modifier.background(colors.badgeBacking, shape).padding(horizontal = 6.dp, vertical = 2.dp)
                Text(source, chip, color = colors.inkSecondary, fontSize = 10.sp)
                if (timer.cancellable) Text(stringResource(R.string.chat_wait_early), chip, color = colors.inkPrimary, fontSize = 10.sp)
            }
            timer.cronExpression?.let { Text(it, color = colors.inkPrimary, fontFamily = tokens.typography.metaFont) }
            if (countdown != null) {
                val duration = timer.durationMs ?: (PocketModels.parseIsoMs(timer.dueAt) - PocketModels.parseIsoMs(timer.startedAt))
                    .takeIf { it > 0 && PocketModels.parseIsoMs(timer.startedAt) > 0 }
                val total = duration?.let { " / " + RunProgressModels.formatDurationCompact(it) }.orEmpty()
                Text(countdown.badge + total, color = colors.inkPrimary, fontSize = 12.sp, style = TabularNumStyle)
                RuntimeTrack(colors.live, countdown.fraction, false, Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
internal fun CountdownBadge(countdown: RuntimeCountdown) {
    val tokens = LocalUiSkinTokens.current
    Text(
        countdown.badge,
        Modifier.padding(start = 4.dp).background(tokens.colors.badgeBacking, tokens.shapes.chip)
            .padding(horizontal = 5.dp, vertical = 2.dp),
        color = tokens.colors.inkPrimary, fontSize = 10.5.sp, maxLines = 1,
        style = TabularNumStyle
    )
}
