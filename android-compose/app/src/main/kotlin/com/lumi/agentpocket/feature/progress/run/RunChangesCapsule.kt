@file:JvmName("WorkbenchRunProgressKt")
@file:JvmMultifileClass

package com.lumi.agentpocket

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Reusable Collapsible "本轮改动与产物" Capsule (used in both Full Progress Sheet and Session State Sheet).
 */
@Composable
internal fun RunChangesCapsule(
    changes: RunProgressModels.RunChanges?,
    night: Boolean,
    palette: String,
    defaultExpanded: Boolean = false,
    onCopyPath: (String, String) -> Unit
) {
    val theme = rememberUiSkinTokens(night, palette)
    val skin = theme
    val editorial = !skin.capabilities.floatingChrome
    if (skin.capabilities.floatingChrome && TRACE_GLASS) GlassProbe.hit("RunChangesCapsule")
    if (changes == null || changes.isEmpty) return
    var expanded by remember(changes) { mutableStateOf(defaultExpanded) }
    val inkMain = theme.colors.inkPrimary
    val inkSub = theme.colors.inkSecondary
    val accent = theme.colors.accent
    val glassEdge = theme.colors.divider
    val liveColor = skin.colors.live
    val dangerColor = skin.colors.danger
    val cardShape = RoundedCornerShape(if (editorial) 6.dp else 16.dp)
    val rowShape = RoundedCornerShape(8.dp)
    val badgeShape = CircleShape
    val summary = localizedChangesSummaryLabel(changes).ifBlank { stringResource(R.string.progress_changes_default_summary) }
    val toggleCd = stringResource(R.string.progress_changes_toggle_cd)
    val copyFileLabel = stringResource(R.string.progress_changes_copy_file)
    val copyCommitLabel = stringResource(R.string.progress_changes_copy_commit)
    val copyDocLabel = stringResource(R.string.progress_changes_copy_doc)

    Surface(
        shape = cardShape,
        color = theme.colors.cardBg,
        modifier = Modifier
            .fillMaxWidth()
            .border(0.85.dp, glassEdge, cardShape)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { contentDescription = toggleCd }
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 13.dp, vertical = 10.dp)
            ) {
                Text(summary, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = inkMain, modifier = Modifier.weight(1f))
                Text(stringResource(if (expanded) R.string.progress_changes_collapse else R.string.progress_changes_expand), fontSize = 11.sp, fontWeight = FontWeight.Medium, color = accent)
            }

            AnimatedVisibility(visible = expanded) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 13.dp, end = 13.dp, bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    HorizontalDivider(color = glassEdge.copy(alpha = 0.45f), thickness = 0.65.dp)

                    if (changes.files.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            changes.files.forEach { file ->
                                val opCol = when (file.op) {
                                    "write" -> liveColor
                                    "delete" -> dangerColor
                                    else -> accent
                                }
                                val opBadge = when (file.op) {
                                    "write" -> "+"
                                    "delete" -> "-"
                                    else -> "M"
                                }
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(rowShape)
                                        .clickable { onCopyPath(copyFileLabel, file.path) }
                                        .padding(vertical = 2.dp)
                                ) {
                                    Box(
                                        contentAlignment = Alignment.Center,
                                        modifier = Modifier
                                            .size(18.dp)
                                            .clip(CircleShape)
                                            .background(opCol.copy(alpha = if (night) 0.22f else 0.13f))
                                    ) {
                                        Text(opBadge, fontSize = 10.sp, fontWeight = FontWeight.Bold, color = opCol)
                                    }
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(file.basename, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = inkMain, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        if (file.path != file.basename) {
                                            Text(file.path, fontSize = 10.sp, color = inkSub, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                    }
                                    if (file.count > 1) {
                                        Text("×${file.count}", fontSize = 10.5.sp, color = inkSub)
                                    }
                                }
                            }
                        }
                    }

                    if (changes.commits.isNotEmpty()) {
                        if (changes.files.isNotEmpty()) {
                            HorizontalDivider(color = glassEdge.copy(alpha = 0.35f), thickness = 0.6.dp)
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            changes.commits.forEach { c ->
                                Row(
                                    verticalAlignment = Alignment.Top,
                                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { onCopyPath(copyCommitLabel, "${c.sha} ${c.summary}".trim()) }
                                        .padding(vertical = 1.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .clip(badgeShape)
                                            .background(liveColor.copy(alpha = if (night) 0.20f else 0.12f))
                                            .padding(horizontal = 6.dp, vertical = 1.5.dp)
                                    ) {
                                        Text(c.sha.take(7), fontSize = 10.sp, fontWeight = FontWeight.Bold, color = liveColor)
                                    }
                                    Text(
                                        text = c.summary.ifBlank { c.sha },
                                        fontSize = 11.5.sp,
                                        color = inkMain,
                                        lineHeight = 16.sp,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                        }
                    }

                    if (changes.docs.isNotEmpty()) {
                        if (changes.files.isNotEmpty() || changes.commits.isNotEmpty()) {
                            HorizontalDivider(color = glassEdge.copy(alpha = 0.35f), thickness = 0.6.dp)
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            changes.docs.forEach { d ->
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { onCopyPath(copyDocLabel, d.path) }
                                        .padding(vertical = 1.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .clip(badgeShape)
                                            .background(accent.copy(alpha = if (night) 0.18f else 0.11f))
                                            .padding(horizontal = 6.dp, vertical = 1.5.dp)
                                    ) {
                                        Text(stringResource(R.string.progress_changes_doc_badge), fontSize = 10.sp, fontWeight = FontWeight.Bold, color = accent)
                                    }
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(d.title, fontSize = 11.5.sp, fontWeight = FontWeight.Medium, color = inkMain, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(d.path, fontSize = 10.sp, color = inkSub, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun localizedChangesSummaryLabel(changes: RunProgressModels.RunChanges): String {
    val files = if (changes.files.isNotEmpty()) stringResource(R.string.progress_changes_files_count, changes.files.size) else null
    val commits = if (changes.commits.isNotEmpty()) stringResource(R.string.progress_changes_commits_count, changes.commits.size) else null
    val docs = if (changes.docs.isNotEmpty()) stringResource(R.string.progress_changes_docs_count, changes.docs.size) else null
    return listOfNotNull(files, commits, docs).joinToString(" · ")
}

@Composable
internal fun localizedRunPhaseLabel(phase: String?): String = when (phase?.trim()?.lowercase(java.util.Locale.ROOT)) {
    "planning", "plan" -> stringResource(R.string.progress_phase_planning)
    "execution", "executing", "coding" -> stringResource(R.string.progress_phase_execution)
    "verification", "verifying", "testing" -> stringResource(R.string.progress_phase_verification)
    "review", "reviewing" -> stringResource(R.string.progress_phase_review)
    else -> ""
}

@Composable
internal fun localizedGoalStatusLabel(status: String?): String = when (status?.trim()?.lowercase(java.util.Locale.ROOT)) {
    "completed", "done" -> stringResource(R.string.progress_goal_completed)
    "paused" -> stringResource(R.string.progress_goal_paused)
    "blocked" -> stringResource(R.string.progress_goal_blocked)
    else -> stringResource(R.string.progress_goal_in_progress)
}

@Composable
internal fun localizedCountdown(dueAtIso: String?, nowMs: Long): String {
    val dueMs = PocketModels.parseIsoMs(dueAtIso)
    if (dueMs <= 0L) return ""
    val diffSec = (dueMs - nowMs) / 1000L
    if (diffSec <= 0L) return ""
    return when {
        diffSec <= 60L -> stringResource(R.string.progress_countdown_soon)
        diffSec < 3600L -> stringResource(R.string.progress_countdown_mins, diffSec / 60L)
        diffSec < 86_400L -> {
            val h = diffSec / 3600L
            val m = (diffSec % 3600L) / 60L
            if (m > 0L) stringResource(R.string.progress_countdown_hours_mins, h, m)
            else stringResource(R.string.progress_countdown_hours, h)
        }
        else -> stringResource(R.string.progress_countdown_days, diffSec / 86_400L)
    }
}
