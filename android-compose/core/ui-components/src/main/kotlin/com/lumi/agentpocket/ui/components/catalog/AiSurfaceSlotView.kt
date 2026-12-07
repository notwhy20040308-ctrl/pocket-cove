package com.lumi.agentpocket.ui.components.catalog

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.components.surfaces.PocketCard
import com.lumi.agentpocket.ui.contract.catalog.AiSurfaceAction
import com.lumi.agentpocket.ui.contract.catalog.AiSurfaceBlock
import com.lumi.agentpocket.ui.contract.catalog.AiSurfaceSlotSpec
import com.lumi.agentpocket.ui.contract.catalog.AiSurfaceTone
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

/**
 * Skin-agnostic dynamic AI surface renderer.
 * Renders [AiSurfaceSlotSpec] strictly via [UiSkinTokens] and [LocalUiSurfaceProvider],
 * allowing native structured cards and future A2UI/MCP adapters to inherit the active skin automatically.
 */
@Composable
public fun AiSurfaceSlotView(
    spec: AiSurfaceSlotSpec,
    modifier: Modifier = Modifier,
    onAction: (surfaceId: String, actionId: String) -> Unit = { _, _ -> },
) {
    val tokens = LocalUiSkinTokens.current
    PocketCard(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(14.dp),
        header = spec.title?.takeIf { it.isNotBlank() }?.let { heading ->
            {
                Text(
                    text = heading,
                    fontFamily = tokens.typography.titleFont,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = tokens.colors.inkPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            spec.blocks.forEach { block ->
                AiSurfaceBlockView(
                    block = block,
                    tokens = tokens,
                    onAction = { actionId -> onAction(spec.surfaceId, actionId) },
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AiSurfaceBlockView(
    block: AiSurfaceBlock,
    tokens: UiSkinTokens,
    onAction: (String) -> Unit,
) {
    val provider = LocalUiSurfaceProvider.current
    when (block) {
        is AiSurfaceBlock.StatusBanner -> {
            val toneColor = resolveToneColor(block.tone, tokens)
            val mod = with(provider) {
                Modifier
                    .fillMaxWidth()
                    .tintedBadgeSurface(
                        tokens = tokens,
                        tone = toneColor,
                        selected = false,
                        shape = tokens.shapes.badge,
                    )
                    .padding(horizontal = 12.dp, vertical = 8.dp)
            }
            Column(modifier = mod, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = block.title,
                    fontFamily = tokens.typography.bodyFont,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = toneColor,
                )
                val detail = block.detail
                if (!detail.isNullOrBlank()) {
                    Text(
                        text = detail,
                        fontFamily = tokens.typography.bodyFont,
                        fontSize = 12.sp,
                        color = tokens.colors.inkSecondary,
                    )
                }
            }
        }

        is AiSurfaceBlock.KeyValueList -> {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val heading = block.heading
                if (!heading.isNullOrBlank()) {
                    Text(
                        text = heading,
                        fontFamily = tokens.typography.metaFont,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = tokens.colors.inkSecondary,
                    )
                }
                block.rows.forEach { (key, value) ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = key,
                            fontFamily = tokens.typography.metaFont,
                            fontSize = 12.sp,
                            color = tokens.colors.inkSecondary,
                            modifier = Modifier.weight(0.42f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = value,
                            fontFamily = tokens.typography.bodyFont,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = tokens.colors.inkPrimary,
                            modifier = Modifier.weight(0.58f),
                        )
                    }
                }
            }
        }

        is AiSurfaceBlock.MetricBar -> {
            val toneColor = resolveToneColor(block.tone, tokens)
            val clamped = block.progress.coerceIn(0f, 1f)
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = block.label,
                        fontFamily = tokens.typography.bodyFont,
                        fontSize = 12.sp,
                        color = tokens.colors.inkSecondary,
                    )
                    Text(
                        text = block.valueText,
                        fontFamily = tokens.typography.metaFont,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = tokens.colors.inkPrimary,
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(tokens.shapes.badge)
                        .background(tokens.colors.insetBg),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(clamped)
                            .fillMaxHeight()
                            .background(toneColor),
                    )
                }
            }
        }

        is AiSurfaceBlock.CodeSnippet -> {
            val codeMod = with(provider) {
                Modifier
                    .fillMaxWidth()
                    .codeBlockSurface(tokens = tokens, shape = tokens.shapes.card)
                    .padding(10.dp)
            }
            Column(modifier = codeMod, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (block.language.isNotBlank()) {
                    Text(
                        text = block.language,
                        fontFamily = tokens.typography.metaFont,
                        fontSize = 10.5.sp,
                        color = tokens.colors.inkSecondary,
                    )
                }
                Text(
                    text = block.code,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    color = tokens.colors.inkPrimary,
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                )
            }
        }

        is AiSurfaceBlock.ActionRow -> {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                block.actions.forEach { action ->
                    AiSurfaceActionChip(action = action, tokens = tokens, onClick = { onAction(action.actionId) })
                }
            }
        }

        is AiSurfaceBlock.SectionCard -> {
            PocketCard(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(12.dp),
                header = {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = block.title,
                            fontFamily = tokens.typography.titleFont,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = tokens.colors.inkPrimary,
                        )
                        val subtitle = block.subtitle
                        if (!subtitle.isNullOrBlank()) {
                            Text(
                                text = subtitle,
                                fontFamily = tokens.typography.bodyFont,
                                fontSize = 11.5.sp,
                                color = tokens.colors.inkSecondary,
                            )
                        }
                    }
                },
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    block.children.forEach { child ->
                        AiSurfaceBlockView(block = child, tokens = tokens, onAction = onAction)
                    }
                }
            }
        }
    }
}

@Composable
private fun AiSurfaceActionChip(
    action: AiSurfaceAction,
    tokens: UiSkinTokens,
    onClick: () -> Unit,
) {
    val provider = LocalUiSurfaceProvider.current
    val toneColor = resolveToneColor(action.tone, tokens)
    val selected = action.tone == AiSurfaceTone.ACCENT || action.tone == AiSurfaceTone.DANGER
    val mod = with(provider) {
        Modifier
            .chipSurface(tokens = tokens, tint = toneColor, selected = selected)
            .then(if (action.enabled) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 12.dp, vertical = 7.dp)
    }
    Box(modifier = mod, contentAlignment = Alignment.Center) {
        Text(
            text = action.label,
            fontFamily = tokens.typography.bodyFont,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.Medium,
            color = when {
                !action.enabled -> tokens.colors.inkSecondary.copy(alpha = 0.5f)
                selected -> toneColor
                else -> tokens.colors.inkPrimary
            },
        )
    }
}

private fun resolveToneColor(tone: AiSurfaceTone, tokens: UiSkinTokens): Color = when (tone) {
    AiSurfaceTone.NEUTRAL -> tokens.colors.inkPrimary
    AiSurfaceTone.ACCENT -> tokens.colors.accent
    AiSurfaceTone.LIVE -> tokens.colors.live
    AiSurfaceTone.WARN -> tokens.colors.warn
    AiSurfaceTone.DANGER -> tokens.colors.danger
}
