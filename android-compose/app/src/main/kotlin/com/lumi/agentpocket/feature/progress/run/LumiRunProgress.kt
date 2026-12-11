package com.lumi.agentpocket

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun LumiProgressInlineBlock(
    lumi: RunProgressModels.LumiProgressMeta,
    nowMs: Long,
    night: Boolean,
    palette: String,
    onClick: () -> Unit
) {
    val sheet = rememberUiSkinTokens(night, palette)
    val skin = sheet
    val editorial = !skin.capabilities.floatingChrome
    val inkMain = sheet.colors.inkPrimary
    val inkSub = sheet.colors.inkSecondary
    val accent = sheet.colors.accent
    val glassEdge = sheet.colors.divider
    val stageShape = if (editorial) RoundedCornerShape(6.dp) else CircleShape
    val timerShape = RoundedCornerShape(if (editorial) 6.dp else 9.dp)
    val liveInk = skin.colors.live
    val dangerInk = skin.colors.danger

    Column(
        verticalArrangement = Arrangement.spacedBy(5.dp),
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick)
    ) {
        if (lumi.pipeline.isNotEmpty()) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                items(lumi.pipeline, key = { it.id }) { stage ->
                    val col = when {
                        stage.isDone -> liveInk
                        stage.isInProgress -> accent
                        stage.isFailed -> dangerInk
                        else -> inkSub
                    }
                    val dur = RunProgressModels.formatDurationCompact(stage.durationMs)
                    val glyph = when {
                        stage.isDone -> "✓"
                        stage.isInProgress -> "●"
                        stage.isFailed -> "✕"
                        else -> "○"
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier
                            .clip(stageShape)
                            .background(col.copy(alpha = if (night) 0.18f else 0.10f))
                            .padding(horizontal = 7.dp, vertical = 2.5.dp)
                    ) {
                        Text(glyph, fontSize = 9.5.sp, fontWeight = FontWeight.Bold, color = col)
                        Text(stage.label, fontSize = 10.5.sp, fontWeight = FontWeight.Medium, color = inkMain, maxLines = 1)
                        if (dur.isNotEmpty()) {
                            Text(dur, fontSize = 9.5.sp, color = inkSub, maxLines = 1)
                        }
                    }
                }
            }
        }
        val nextTimer = lumi.upcomingTimers.firstOrNull()
        if (nextTimer != null) {
            val countdown = localizedCountdown(nextTimer.dueAt, nowMs)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(timerShape)
                    .background(sheet.colors.cardBg)
                    .border(0.65.dp, glassEdge, timerShape)
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            ) {
                Text(stringResource(R.string.progress_lumi_plan_badge), fontSize = 10.sp, fontWeight = FontWeight.Bold, color = accent)
                Text(
                    text = nextTimer.title,
                    fontSize = 10.5.sp,
                    color = inkMain,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (countdown.isNotEmpty()) {
                    Text(countdown, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = inkSub, maxLines = 1)
                }
            }
        }
    }
}

@Composable
internal fun LumiProgressDetailBlock(
    lumi: RunProgressModels.LumiProgressMeta,
    nowMs: Long,
    night: Boolean,
    inkMain: Color,
    inkSub: Color,
    accent: Color,
    glassEdge: Color,
    palette: String = "mint"
) {
    val sheet = rememberUiSkinTokens(night, palette)
    val skin = sheet
    val editorial = !skin.capabilities.floatingChrome
    val cardShape = RoundedCornerShape(if (editorial) 8.dp else 18.dp)
    val pillShape = if (editorial) RoundedCornerShape(6.dp) else CircleShape
    val cardBg = sheet.colors.cardBg
    val liveInk = skin.colors.live
    val dangerInk = skin.colors.danger

    if (lumi.pipeline.isEmpty() && lumi.upcomingTimers.isEmpty()) return

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (lumi.pipeline.isNotEmpty()) {
            Surface(
                shape = cardShape,
                color = cardBg,
                modifier = Modifier.fillMaxWidth().border(0.85.dp, glassEdge, cardShape)
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.progress_lumi_pipeline_title), fontSize = 13.5.sp, fontWeight = FontWeight.Bold, color = inkMain)
                    lumi.pipeline.forEach { stage ->
                        val col = when {
                            stage.isDone -> liveInk
                            stage.isInProgress -> accent
                            stage.isFailed -> dangerInk
                            else -> inkSub
                        }
                        val glyph = when {
                            stage.isDone -> "✓"
                            stage.isInProgress -> "●"
                            stage.isFailed -> "✕"
                            else -> "○"
                        }
                        val dur = RunProgressModels.formatDurationCompact(stage.durationMs)
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Text(glyph, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = col)
                            Spacer(Modifier.width(8.dp))
                            Text(stage.label, fontSize = 12.5.sp, fontWeight = if (stage.isInProgress) FontWeight.SemiBold else FontWeight.Normal, color = inkMain, modifier = Modifier.weight(1f))
                            if (dur.isNotEmpty()) {
                                Text(dur, fontSize = 11.sp, color = inkSub)
                            }
                        }
                    }
                }
            }
        }
        if (lumi.upcomingTimers.isNotEmpty()) {
            Surface(
                shape = cardShape,
                color = cardBg,
                modifier = Modifier.fillMaxWidth().border(0.85.dp, glassEdge, cardShape)
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.progress_lumi_upcoming_title), fontSize = 13.5.sp, fontWeight = FontWeight.Bold, color = inkMain)
                    lumi.upcomingTimers.forEach { timer ->
                        val countdown = localizedCountdown(timer.dueAt, nowMs)
                        Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            Text(timer.title, fontSize = 12.sp, color = inkMain, lineHeight = 17.sp, modifier = Modifier.weight(1f))
                            if (countdown.isNotEmpty()) {
                                Box(
                                    modifier = Modifier
                                        .clip(pillShape)
                                        .background(accent.copy(alpha = if (night) 0.18f else 0.11f))
                                        .padding(horizontal = 7.dp, vertical = 2.dp)
                                ) {
                                    Text(countdown, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = accent)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
