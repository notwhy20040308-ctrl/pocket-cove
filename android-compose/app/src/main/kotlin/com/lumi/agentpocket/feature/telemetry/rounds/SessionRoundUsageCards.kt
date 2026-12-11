package com.lumi.agentpocket

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RoundUsageCard(
    round: UsageRound,
    expanded: Boolean,
    highlighted: Boolean,
    isOddTurn: Boolean,
    theme: UiSkinTokens,
    night: Boolean,
    windowTurn: CurrentWindowTurnItem? = null,
    turnSwatchColor: Color? = null,
    trackColor: Color? = null,
    archivedBadge: Boolean = false,
    onClick: () -> Unit
) {
    val context = LocalContext.current
    val provider = LocalUiSurfaceProvider.current
    val skinTokens = if (theme.night == night) {
        theme
    } else {
        remember(provider, night, theme.palette) {
            provider.resolveTokens(night = night, palette = theme.palette)
        }
    }
    val barPalette = remember(skinTokens, theme.colors.accent) {
        resolveRoundContextBarPalette(tokens = skinTokens, accent = theme.colors.accent)
    }
    val shares = remember(round) { extractRoundCategoryShares(round) }
    val partialFmt: (String) -> String = { v -> context.getString(R.string.chat_round_partial_value, v) }
    fun metric(name: String) = round.metrics[name]?.display(partialFmt) ?: "—"
    val highlightMod = if (highlighted) {
        Modifier.border(1.2.dp, theme.colors.accent.copy(alpha = if (night) 0.65f else 0.55f), skinTokens.shapes.card)
    } else Modifier
    val pillShape = skinTokens.shapes.badge
    val barShape = if (skinTokens.capabilities.floatingChrome) CircleShape else RoundedCornerShape(2.dp)
    val resolvedTitle = round.title.ifBlank { stringResource(R.string.chat_round_no_title) }
    val dotColor = turnSwatchColor ?: theme.colors.inkSecondary.copy(alpha = 0.55f)
    val reduceMotion = LocalReduceMotion.current

    HubGroupCard(night = night, theme = theme, modifier = highlightMod) {
        Column(
            Modifier
                .fillMaxWidth()
                .clickable(
                    onClickLabel = stringResource(if (expanded) R.string.chat_round_collapse else R.string.chat_round_expand),
                    role = Role.Button,
                    onClick = onClick
                )
                .padding(horizontal = 12.dp, vertical = 9.dp)
        ) {
            // Compact single-line ledger row (~50-54dp total card height when collapsed)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth().heightIn(min = 24.dp)
            ) {
                Box(Modifier.size(7.5.dp).clip(CircleShape).background(dotColor))
                Text(
                    text = stringResource(R.string.chat_round_round_number, round.ordinal),
                    color = if (highlighted) theme.colors.accent else theme.colors.inkSecondary,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    style = TabularNumStyle,
                    maxLines = 1,
                    softWrap = false
                )
                Text(
                    text = resolvedTitle,
                    color = theme.colors.inkPrimary,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )

                // Visual focal point: bold total + window share (or concise Pending chip)
                if (windowTurn != null) {
                    if (windowTurn.pendingDispatch) {
                        Box(
                            modifier = Modifier
                                .clip(pillShape)
                                .background(theme.colors.insetBg)
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.chat_round_pending_short),
                                color = theme.colors.inkSecondary,
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    } else {
                        val compactTokens = WorkbenchModels.formatTokensCompact(windowTurn.windowTokens)
                        val displayTokens = if (windowTurn.basis == RoundCategoryBasis.ESTIMATED) "≈$compactTokens" else compactTokens
                        val shareLabel = windowTurn.percentOfWindow?.let { pct ->
                            stringResource(
                                R.string.chat_round_turn_share_fmt,
                                displayTokens,
                                String.format(Locale.US, "%.1f%%", pct)
                            )
                        } ?: displayTokens
                        Text(
                            text = shareLabel,
                            color = theme.colors.inkPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            style = TabularNumStyle,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                } else {
                    val archivedTotal = formatRoundCategoryMetric(
                        tokens = shares.totalTokens,
                        basis = shares.combinedBasis,
                        partialFormatter = partialFmt
                    )
                    Text(
                        text = archivedTotal,
                        color = theme.colors.inkSecondary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        style = TabularNumStyle,
                        maxLines = 1,
                        softWrap = false
                    )
                }

                Icon(
                    imageVector = if (expanded) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                    contentDescription = null,
                    tint = theme.colors.inkSecondary,
                    modifier = Modifier.size(16.dp)
                )
            }

            // Bottom edge 3dp micro proportion bar for instant visual weight scan
            if (windowTurn != null && turnSwatchColor != null && trackColor != null) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp)
                        .height(3.dp)
                        .clip(barShape)
                        .background(trackColor)
                ) {
                    if (!windowTurn.pendingDispatch && windowTurn.shareOfWindow > 0f) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(windowTurn.shareOfWindow.coerceIn(0.02f, 1f))
                                .fillMaxHeight()
                                .clip(barShape)
                                .background(turnSwatchColor.copy(alpha = 0.90f))
                        )
                    }
                }
            } else {
                RoundTurnMiniStackedBar(
                    round = round,
                    isOddTurn = isOddTurn,
                    theme = theme,
                    night = night,
                    modifier = Modifier.padding(top = 6.dp)
                )
            }

            // Smooth expandable detail drawer: full title + basis/status/time chips + 3-col split + sub-metrics
            AnimatedVisibility(
                visible = expanded,
                enter = if (reduceMotion) EnterTransition.None else expandVertically() + fadeIn(),
                exit = if (reduceMotion) ExitTransition.None else shrinkVertically() + fadeOut()
            ) {
                Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    HorizontalDivider(color = hubDividerColor(night, theme), thickness = 0.6.dp)
                    Text(
                        text = resolvedTitle,
                        color = theme.colors.inkPrimary,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis
                    )

                    val basisChipText = when {
                        windowTurn?.pendingDispatch == true -> stringResource(R.string.chat_round_pending_dispatch)
                        windowTurn != null -> when (windowTurn.basis) {
                            RoundCategoryBasis.MEASURED -> stringResource(R.string.chat_round_basis_measured)
                            RoundCategoryBasis.ESTIMATED -> stringResource(R.string.chat_round_basis_estimated)
                            RoundCategoryBasis.PARTIAL -> stringResource(R.string.chat_round_basis_partial)
                            RoundCategoryBasis.UNKNOWN -> null
                        }
                        else -> when (shares.combinedBasis) {
                            RoundCategoryBasis.MEASURED -> stringResource(R.string.chat_round_basis_measured)
                            RoundCategoryBasis.ESTIMATED -> stringResource(R.string.chat_round_basis_estimated)
                            RoundCategoryBasis.PARTIAL -> stringResource(R.string.chat_round_basis_partial)
                            RoundCategoryBasis.UNKNOWN -> null
                        }
                    }
                    val timeChipText = round.lastActiveAt?.takeIf { it.isNotBlank() }?.let { PocketModels.shortTime(it) }?.takeIf { it.isNotBlank() }
                    val detailChips = listOfNotNull(
                        basisChipText,
                        stringResource(R.string.chat_round_continued).takeIf { round.continuation },
                        when (round.status) {
                            "interrupted" -> stringResource(R.string.chat_round_interrupted)
                            "running" -> stringResource(R.string.chat_round_running)
                            else -> null
                        },
                        stringResource(R.string.chat_round_archived_badge).takeIf { archivedBadge },
                        timeChipText
                    )
                    if (detailChips.isNotEmpty()) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            detailChips.forEach { chip ->
                                Box(
                                    modifier = Modifier
                                        .clip(pillShape)
                                        .background(theme.colors.insetBg)
                                        .padding(horizontal = 6.dp, vertical = 2.dp)
                                ) {
                                    Text(
                                        text = chip,
                                        color = theme.colors.inkSecondary,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Medium,
                                        style = TabularNumStyle,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                        }
                    }

                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        for ((label, metricKey, catDot) in listOf(
                            Triple(R.string.chat_round_user, "userTokens", barPalette.userColor(isOddTurn)),
                            Triple(R.string.chat_round_intermediate, "intermediateTokens", barPalette.writeColor(isOddTurn)),
                            Triple(R.string.chat_round_output, "outputTokens", barPalette.outputColor(isOddTurn))
                        )) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Box(Modifier.size(6.dp).clip(CircleShape).background(catDot))
                                    Text(
                                        text = stringResource(label),
                                        color = theme.colors.inkSecondary,
                                        fontSize = 11.sp,
                                        lineHeight = 14.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Text(
                                    text = metric(metricKey),
                                    color = theme.colors.inkPrimary,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    style = TabularNumStyle,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    HorizontalDivider(color = hubDividerColor(night, theme), thickness = 0.5.dp)
                    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        for ((label, metricKey) in listOf(
                            R.string.chat_round_tool to "toolTokens",
                            R.string.chat_round_reports to "agentReportTokens",
                            R.string.chat_round_other to "otherInputTokens",
                            R.string.chat_round_final to "finalTokens",
                            R.string.chat_round_process to "processTokens",
                            R.string.chat_round_chars to "finalChars"
                        )) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text(stringResource(label), color = theme.colors.inkSecondary, fontSize = 11.5.sp, modifier = Modifier.weight(1f))
                                Text(metric(metricKey), color = theme.colors.inkPrimary, fontSize = 11.5.sp, style = TabularNumStyle)
                            }
                        }
                    }
                }
            }
        }
    }
}
