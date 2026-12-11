package com.lumi.agentpocket

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

@Composable
internal fun DeckSessionRow(
    row: SessionProjection,
    facts: DeckMember?,
    tagBadge: String?,
    indent: Boolean,
    lead: Boolean,
    night: Boolean,
    palette: String,
    tokens: UiSkinTokens,
    colors: HomeSessionsTabBarColors,
    open: (SessionProjection) -> Unit,
    archiveSession: (SessionProjection) -> Unit,
) {
    val skinTokens = tokens
    val floatingChrome = skinTokens.capabilities.floatingChrome
    val displayStatus = SessionDisplayStatusResolver.resolve(
        status = row.status,
        activeSubagentCount = maxOf(row.activeSubagentCount, facts?.children ?: 0),
        backgroundActive = row.backgroundActive
    )
    val isRunning = displayStatus.kind == SessionDisplayKind.RUNNING || facts?.active == true
    val statusAccent = SessionDisplayStatusResolver.accentColor(displayStatus, night, tokens.colors.inkSecondary)
    val liveInk = if (floatingChrome) colors.liveCountInk else skinTokens.colors.live
    val sub = remember(row.runHeadline, row.summary, row.preview, facts, isRunning) {
        val factProgress = facts?.progress.orEmpty()
        val factPreview = facts?.preview.orEmpty()
        when {
            facts?.pending == true && facts.pendingTitle.isNotBlank() -> facts.pendingTitle
            isRunning && row.runHeadline.isNotBlank() -> row.runHeadline
            factProgress.isNotBlank() -> factProgress
            row.summary.isNotBlank() -> row.summary.trim()
            row.preview.isNotBlank() -> row.preview.trim()
            factPreview.isNotBlank() -> factPreview
            else -> ""
        }
    }
    val rightTimeText = remember(row.updatedAt, facts?.updatedAt) {
        PocketModels.shortTime(row.updatedAt.ifBlank { facts?.updatedAt.orEmpty() })
    }
    val edgeColor = when {
        isRunning -> liveInk
        facts?.pending == true || displayStatus.kind == SessionDisplayKind.WAITING -> skinTokens.colors.warn
        else -> skinTokens.colors.platformAccent(row.agent).copy(alpha = 0.65f)
    }

    val rowModifier = Modifier
        .then(
            if (!floatingChrome && !indent) {
                Modifier.drawBehind {
                    drawRect(
                        color = edgeColor,
                        topLeft = Offset(0f, 8.dp.toPx()),
                        size = Size(2.5.dp.toPx(), (size.height - 16.dp.toPx()).coerceAtLeast(8.dp.toPx()))
                    )
                }
            } else Modifier
        )
        .then(
            if (indent) {
                Modifier.padding(start = 18.dp).drawBehind {
                    drawLine(tokens.colors.divider, Offset(0f, 0f), Offset(0f, size.height * .55f), 1f)
                    drawLine(tokens.colors.divider, Offset(0f, size.height * .55f), Offset(8.dp.toPx(), size.height * .55f), 1f)
                }
            } else Modifier
        )
        .padding(start = if (indent) 10.dp else 13.dp, end = 13.dp, top = 7.5.dp, bottom = 7.5.dp)

    SessionPinRow(
        session = row,
        night = night,
        palette = palette,
        onOpen = { open(row) },
        onArchive = archiveSession,
        modifier = rowModifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box {
            PocketRoleTile(row.agent, if (floatingChrome) 25.dp else 24.dp, night)
            if (isRunning || displayStatus.hasActiveIndicator) {
                Box(
                    Modifier
                        .align(Alignment.BottomEnd)
                        .size(6.5.dp)
                        .clip(CircleShape)
                        .background(if (isRunning) liveInk else statusAccent)
                        .border(1.dp, if (!floatingChrome) skinTokens.colors.cardBg else if (night) Color(0xFF141822) else Color.White, CircleShape)
                )
            }
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                if (lead) {
                    Text(
                        text = stringResource(R.string.deck_lead),
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = tokens.colors.accent,
                        modifier = Modifier
                            .clip(RoundedCornerShape(3.dp))
                            .background(tokens.colors.accent.copy(alpha = if (night) 0.20f else 0.12f))
                            .padding(horizontal = 5.dp, vertical = 1.dp),
                        maxLines = 1,
                        softWrap = false
                    )
                }
                Text(
                    text = row.displayTitle,
                    fontSize = 13.5.sp,
                    fontWeight = if (lead) FontWeight.Bold else FontWeight.SemiBold,
                    color = tokens.colors.inkPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (facts?.pinned == true || row.pinned) {
                    SessionPinIcon(tokens.colors.inkSecondary.copy(alpha = 0.62f), description = null, size = 11.dp)
                }
                if (!tagBadge.isNullOrBlank()) {
                    Text(
                        text = tagBadge,
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = tokens.colors.inkSecondary,
                        modifier = Modifier
                            .clip(skinTokens.shapes.badge)
                            .background(if (floatingChrome) tokens.colors.pillIdleBg else tokens.colors.insetBg)
                            .widthIn(max = 84.dp)
                            .padding(horizontal = 5.5.dp, vertical = 1.dp),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                } else if (facts?.pending == true) {
                    Text(
                        text = stringResource(R.string.deck_pending),
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = skinTokens.colors.warn,
                        modifier = Modifier
                            .clip(RoundedCornerShape(3.dp))
                            .background(skinTokens.colors.warn.copy(alpha = if (night) 0.20f else 0.12f))
                            .padding(horizontal = 5.dp, vertical = 1.dp),
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = if (sub.isNotBlank()) rememberPreviewMarkdown(sub, night, tokens.colors.inkPrimary)
                    else AnnotatedString(localizedPlatformName(row.agent)),
                    fontSize = 11.sp,
                    color = if (isRunning) liveInk else tokens.colors.inkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (rightTimeText.isNotEmpty()) {
                    Text(
                        text = rightTimeText,
                        fontSize = 10.sp,
                        fontFamily = skinTokens.typography.metaFont,
                        color = tokens.colors.inkSecondary.copy(alpha = 0.78f),
                        style = TabularNumStyle,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }
    }
}
