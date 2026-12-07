package com.lumi.agentpocket

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.R
import java.util.Locale
import kotlinx.coroutines.delay

@Composable
internal fun RunningSpotlight(
    running: List<SessionProjection>,
    stale: Boolean,
    night: Boolean,
    palette: String,
    onOpen: (SessionProjection) -> Unit,
    onShowAll: () -> Unit,
    tokens: AdaptiveSheetTokens = rememberAdaptiveSheetTokens(night, palette)
) {
    val skinTokens = tokens.skinTokens
    val surfaceProvider = LocalPocketSurfaceProvider.current
    val runningAccent = skinTokens.runningAccent
    val inkMain = skinTokens.inkPrimary
    val inkSub = skinTokens.inkSecondary
    val dividerColor = skinTokens.divider
    if (running.isEmpty()) {
        val idleMod = with(surfaceProvider) {
            Modifier
                .fillMaxWidth()
                .cardSurface(
                    tokens = skinTokens,
                    note = false,
                    accentEdge = if (stale) skinTokens.warn else null,
                    stackedShadow = true,
                )
        }
        Box(modifier = idleMod) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 13.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(if (stale) skinTokens.warn else inkSub.copy(alpha = 0.42f))
                )
                Text(
                    text = stringResource(R.string.home_card_running_zero),
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = inkSub,
                    maxLines = 1,
                    modifier = Modifier.weight(1f)
                )
                if (stale) {
                    Text(
                        text = stringResource(R.string.home_card_offline_cache),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = skinTokens.warn,
                        maxLines = 1
                    )
                }
            }
        }
        return
    }

    var expanded by rememberSaveable { mutableStateOf(true) }
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(running.size) {
        while (true) {
            nowMs = System.currentTimeMillis()
            delay(1000L)
        }
    }

    val chevronRot by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = spring(dampingRatio = 0.8f, stiffness = 420f),
        label = "pulseChevronRot"
    )

    val lumiLabel = stringResource(R.string.home_platform_lumi)
    val runningHeader = if (running.size == 1) {
        stringResource(R.string.home_card_running_count_one)
    } else {
        stringResource(R.string.home_card_running_count, running.size)
    }
    val toggleRunningDesc = stringResource(R.string.home_card_cd_toggle_running_tasks)

    fun shortAgentTag(agent: String): String = when (agent.lowercase(Locale.ROOT)) {
        "antigravity" -> "AGY"
        "codex" -> "Codex"
        "lumi" -> lumiLabel
        else -> platformName(agent)
    }

    val summaryLine = remember(running, nowMs, runningHeader, lumiLabel) {
        val items = running.take(3).map { s ->
            val tag = shortAgentTag(s.agent)
            val elapsed = RunProgressModels.formatElapsedCompact(s.turnStartedAt, nowMs)
            if (elapsed.isNotEmpty()) "$tag $elapsed" else tag
        }
        if (items.isNotEmpty()) "$runningHeader · ${items.joinToString(" · ")}" else runningHeader
    }

    val runningMod = with(surfaceProvider) {
        Modifier
            .fillMaxWidth()
            .cardSurface(
                tokens = skinTokens,
                note = false,
                accentEdge = runningAccent,
                stackedShadow = true,
            )
    }
    Box(modifier = runningMod) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // 1-Line Compact Concurrent Task Pulse Strip
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { contentDescription = toggleRunningDesc }
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 13.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    Modifier
                        .size(7.5.dp)
                        .clip(CircleShape)
                        .background(runningAccent)
                )
                Text(
                    text = summaryLine,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = inkMain,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowDown,
                    contentDescription = stringResource(if (expanded) R.string.common_collapse else R.string.common_expand),
                    tint = inkSub,
                    modifier = Modifier
                        .size(18.dp)
                        .graphicsLayer { rotationZ = chevronRot }
                )
            }

            // Expanded Running Session List (1-tap jump into each live session)
            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically(animationSpec = spring(stiffness = Spring.StiffnessMediumLow)) + fadeIn(),
                exit = shrinkVertically(animationSpec = spring(stiffness = Spring.StiffnessMediumLow)) + fadeOut()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 12.dp, bottom = 11.dp),
                    verticalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    HorizontalDivider(thickness = 0.65.dp, color = dividerColor.copy(alpha = if (night) 0.22f else 0.55f))
                    running.take(6).forEach { session ->
                        val elapsed = RunProgressModels.formatElapsedCompact(session.turnStartedAt, nowMs)
                        val subtitle = session.runHeadline.takeIf { it.isNotBlank() }
                            ?: session.preview.orEmpty().ifBlank { localizedPlatformName(session.agent) }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(skinTokens.inputShape)
                                .background(skinTokens.insetBg)
                                .border(0.75.dp, dividerColor, skinTokens.inputShape)
                                .clickable { onOpen(session) }
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(9.dp)
                        ) {
                            PocketRoleTile(session.agent, 28.dp, night)
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.5.dp)) {
                                Text(
                                    text = session.displayTitle,
                                    fontSize = 12.5.sp,
                                    lineHeight = 16.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = inkMain,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = rememberPreviewMarkdown(subtitle, night, inkMain),
                                    fontSize = 11.sp,
                                    color = inkSub,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            if (elapsed.isNotEmpty()) {
                                Text(
                                    text = elapsed,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = runningAccent,
                                    maxLines = 1
                                )
                            }
                            Chevron(inkSub)
                        }
                    }
                    if (running.size > 6) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(skinTokens.chipShape)
                                .clickable(onClick = onShowAll)
                                .padding(vertical = 4.dp),
                            horizontalArrangement = Arrangement.Center
                        ) {
                            Text(
                                text = stringResource(R.string.home_card_view_all_running, running.size),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = runningAccent
                            )
                        }
                    }
                }
            }
        }
    }
}
