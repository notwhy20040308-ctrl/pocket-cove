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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

@Composable
internal fun CurrentWindowBaseCard(
    breakdown: CurrentWindowRoundBreakdown,
    baseColor: Color,
    trackColor: Color,
    expanded: Boolean,
    highlighted: Boolean,
    theme: UiSkinTokens,
    night: Boolean,
    onToggle: () -> Unit
) {
    val barShape = if (theme.capabilities.floatingChrome) CircleShape else RoundedCornerShape(2.dp)
    val highlightMod = if (highlighted) {
        Modifier.border(1.2.dp, theme.colors.accent.copy(alpha = if (night) 0.65f else 0.55f), theme.shapes.card)
    } else Modifier
    val pctStr = String.format(Locale.US, "%.1f%%", breakdown.basePercentOfWindow)
    val tokensStr = WorkbenchModels.formatTokensCompact(breakdown.baseTokens)
    val fill = (breakdown.basePercentOfWindow / 100.0).toFloat().coerceIn(0.02f, 1f)
    val reduceMotion = LocalReduceMotion.current

    HubGroupCard(night = night, theme = theme, modifier = highlightMod) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(
                    onClickLabel = stringResource(if (expanded) R.string.chat_round_base_collapse else R.string.chat_round_base_expand),
                    role = Role.Button,
                    onClick = onToggle
                )
                .padding(horizontal = 12.dp, vertical = 9.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth().heightIn(min = 24.dp)
            ) {
                Box(Modifier.size(7.5.dp).clip(CircleShape).background(baseColor))
                Text(
                    text = stringResource(R.string.chat_round_base_title),
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = theme.colors.inkPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = stringResource(R.string.chat_round_turn_share_fmt, tokensStr, pctStr),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = theme.colors.inkPrimary,
                    style = TabularNumStyle,
                    maxLines = 1,
                    softWrap = false
                )
                Icon(
                    imageVector = if (expanded) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                    contentDescription = null,
                    tint = theme.colors.inkSecondary,
                    modifier = Modifier.size(16.dp)
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp)
                    .height(3.dp)
                    .clip(barShape)
                    .background(trackColor)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(fill)
                        .fillMaxHeight()
                        .clip(barShape)
                        .background(baseColor.copy(alpha = 0.88f))
                )
            }
            AnimatedVisibility(
                visible = expanded,
                enter = if (reduceMotion) EnterTransition.None else expandVertically() + fadeIn(),
                exit = if (reduceMotion) ExitTransition.None else shrinkVertically() + fadeOut()
            ) {
                Column(
                    modifier = Modifier.padding(top = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    HorizontalDivider(color = hubDividerColor(night, theme), thickness = 0.6.dp)
                    if (breakdown.baseComponents.isNotEmpty()) {
                        breakdown.baseComponents.forEach { comp ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = localizedBucketLabel(comp.key, comp.label),
                                    fontSize = 12.sp,
                                    color = theme.colors.inkSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    text = WorkbenchModels.formatTokensCompact(comp.tokens),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = theme.colors.inkPrimary,
                                    style = TabularNumStyle,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                    } else {
                        Text(
                            text = stringResource(R.string.chat_round_base_inherited_only),
                            fontSize = 11.5.sp,
                            lineHeight = 16.sp,
                            color = theme.colors.inkSecondary
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun CurrentWindowBufferCard(
    tokens: Long,
    percent: Double,
    bufferColor: Color,
    trackColor: Color,
    expanded: Boolean,
    highlighted: Boolean,
    theme: UiSkinTokens,
    night: Boolean,
    onToggle: () -> Unit
) {
    val barShape = if (theme.capabilities.floatingChrome) CircleShape else RoundedCornerShape(2.dp)
    val highlightMod = if (highlighted) {
        Modifier.border(1.2.dp, theme.colors.accent.copy(alpha = if (night) 0.65f else 0.55f), theme.shapes.card)
    } else Modifier
    val tokensStr = WorkbenchModels.formatTokensCompact(tokens)
    val pctStr = String.format(Locale.US, "%.1f%%", percent)
    val fill = (percent / 100.0).toFloat().coerceIn(0.02f, 1f)
    val reduceMotion = LocalReduceMotion.current

    HubGroupCard(night = night, theme = theme, modifier = highlightMod) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(
                    onClickLabel = stringResource(if (expanded) R.string.chat_round_buffer_collapse else R.string.chat_round_buffer_expand),
                    role = Role.Button,
                    onClick = onToggle
                )
                .padding(horizontal = 12.dp, vertical = 9.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth().heightIn(min = 24.dp)
            ) {
                Box(Modifier.size(7.5.dp).clip(CircleShape).background(bufferColor))
                Text(
                    text = stringResource(R.string.chat_round_buffer_title),
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = theme.colors.inkPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = stringResource(R.string.chat_round_turn_share_fmt, tokensStr, pctStr),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = theme.colors.inkSecondary,
                    style = TabularNumStyle,
                    maxLines = 1,
                    softWrap = false
                )
                Icon(
                    imageVector = if (expanded) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                    contentDescription = null,
                    tint = theme.colors.inkSecondary,
                    modifier = Modifier.size(16.dp)
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp)
                    .height(3.dp)
                    .clip(barShape)
                    .background(trackColor)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(fill)
                        .fillMaxHeight()
                        .clip(barShape)
                        .background(bufferColor.copy(alpha = 0.85f))
                )
            }
            AnimatedVisibility(
                visible = expanded,
                enter = if (reduceMotion) EnterTransition.None else expandVertically() + fadeIn(),
                exit = if (reduceMotion) ExitTransition.None else shrinkVertically() + fadeOut()
            ) {
                Column(
                    modifier = Modifier.padding(top = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    HorizontalDivider(color = hubDividerColor(night, theme), thickness = 0.6.dp)
                    Text(
                        text = stringResource(R.string.chat_round_buffer_caption),
                        fontSize = 11.sp,
                        lineHeight = 15.5.sp,
                        color = theme.colors.inkSecondary
                    )
                }
            }
        }
    }
}

@Composable
internal fun ArchivedRoundsToggleRow(
    count: Int,
    expanded: Boolean,
    theme: UiSkinTokens,
    night: Boolean,
    onToggle: () -> Unit
) {
    val shape = RoundedCornerShape(if (theme.capabilities.floatingChrome) 12.dp else 6.dp)
    val desc = stringResource(
        if (expanded) R.string.chat_round_archived_collapse_desc else R.string.chat_round_archived_expand_desc
    )
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 44.dp)
            .clip(shape)
            .background(theme.colors.insetBg)
            .border(0.6.dp, hubDividerColor(night, theme), shape)
            .semantics { contentDescription = desc }
            .clickable(role = Role.Button, onClick = onToggle)
            .padding(horizontal = 12.dp, vertical = 9.dp)
    ) {
        Text(
            text = stringResource(R.string.chat_round_archived_header, count),
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Medium,
            color = theme.colors.inkSecondary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Icon(
            imageVector = if (expanded) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
            contentDescription = null,
            tint = theme.colors.inkSecondary,
            modifier = Modifier.size(18.dp)
        )
    }
}

@Composable
internal fun RoundEpochMark(epoch: RoundEpoch, theme: UiSkinTokens, night: Boolean) {
    val context = LocalContext.current
    val inherited = epoch.inheritedTokens?.takeIf { it.value != null && it.basis != "unknown" }
        ?.display { context.getString(R.string.chat_round_partial_value, it) }
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 5.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        HorizontalDivider(color = hubDividerColor(night, theme), thickness = 0.6.dp)
        Text(stringResource(R.string.chat_round_compaction), color = theme.colors.inkSecondary, fontSize = 12.sp)
        if (inherited != null) {
            Text(
                stringResource(R.string.chat_round_inherited, inherited),
                color = theme.colors.inkSecondary,
                fontSize = 11.sp,
                style = TabularNumStyle
            )
        }
    }
}
