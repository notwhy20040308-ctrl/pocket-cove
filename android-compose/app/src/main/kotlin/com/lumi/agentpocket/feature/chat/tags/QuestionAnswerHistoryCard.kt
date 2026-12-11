package com.lumi.agentpocket

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.R
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.surface.UiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

/**
 * Skin-agnostic chat history card for answered `ask_question` / `request_user_input` turns (ISS-236).
 * Delegates all surface materials, shapes, typography, and colors uniformly to
 * [LocalUiSurfaceProvider] & [LocalUiSkinTokens].
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun QuestionAnswerHistoryCard(
    record: QuestionAnswerRecord,
    night: Boolean,
    palette: String,
    paper: Boolean,
    highlighted: Boolean = false,
    showOuterSurface: Boolean = true,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val skinTokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val semanticsLabel = remember(record) {
        if (record.items.isNotEmpty()) "${record.title}，${record.countLabel}" else record.title
    }
    val cardModifier = modifier.semantics { contentDescription = semanticsLabel }
    val accentEdge = if (highlighted) skinTokens.colors.sealAccent else skinTokens.colors.accent

    val baseModifier = if (showOuterSurface) {
        with(surfaceProvider) {
            cardModifier.cardSurfaceWithNote(
                tokens = skinTokens,
                elevated = true,
                accentEdge = accentEdge,
                shape = skinTokens.shapes.card,
                note = true,
            )
        }
            .then(
                if (highlighted) {
                    Modifier.border(
                        width = 1.4.dp,
                        color = skinTokens.colors.sealAccent,
                        shape = skinTokens.shapes.card,
                    )
                } else {
                    Modifier
                }
            )
            .then(
                if (onClick != null || onLongClick != null) {
                    Modifier.combinedClickable(
                        onClick = { onClick?.invoke() },
                        onLongClick = onLongClick
                    )
                } else {
                    Modifier
                }
            )
            .padding(horizontal = 13.dp, vertical = 11.dp)
    } else {
        cardModifier
    }

    Column(
        modifier = baseModifier,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        QuestionAnswerHistoryCardBody(
            record = record,
            skinTokens = skinTokens,
            surfaceProvider = surfaceProvider,
        )
    }
}

@Composable
private fun QuestionAnswerHistoryCardBody(
    record: QuestionAnswerRecord,
    skinTokens: UiSkinTokens,
    surfaceProvider: UiSurfaceProvider,
) {
    val headerTint = if (record.cancelled) skinTokens.colors.danger else skinTokens.colors.accent
    val titleFontFamily = skinTokens.typography.titleFont

    // Header row: crisp Compose vector icon + title + tabular count pill
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        Icon(
            imageVector = if (record.cancelled) Icons.Rounded.Close else Icons.Rounded.CheckCircle,
            contentDescription = null,
            tint = headerTint,
            modifier = Modifier.size(16.dp)
        )
        Text(
            text = stringResource(record.titleRes),
            fontSize = 13.sp,
            lineHeight = 18.sp,
            fontFamily = titleFontFamily,
            fontWeight = FontWeight.SemiBold,
            color = skinTokens.colors.inkPrimary,
            modifier = Modifier.weight(1f)
        )
        if (record.items.isNotEmpty()) {
            QuestionAnswerBadgeSurface(
                skinTokens = skinTokens,
                surfaceProvider = surfaceProvider,
                tone = skinTokens.colors.accent,
            ) {
                Text(
                    text = stringResource(record.countLabelRes, record.items.size),
                    fontSize = 10.5.sp,
                    lineHeight = 14.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                    color = skinTokens.colors.accent,
                    maxLines = 1
                )
            }
        }
    }

    if (record.items.isEmpty()) {
        Text(
            text = stringResource(if (record.cancelled) R.string.chat_qa_cancelled_empty else R.string.chat_qa_no_details),
            fontSize = 12.sp,
            lineHeight = 17.sp,
            color = skinTokens.colors.inkSecondary
        )
        return
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        record.items.forEachIndexed { index, item ->
            if (index > 0) {
                HorizontalDivider(
                    thickness = 0.65.dp,
                    color = skinTokens.colors.divider
                )
            }
            QuestionAnswerItemSection(
                index = index + 1,
                item = item,
                skinTokens = skinTokens,
                surfaceProvider = surfaceProvider,
            )
        }
    }
}

@Composable
private fun QuestionAnswerItemSection(
    index: Int,
    item: QuestionAnswerItem,
    skinTokens: UiSkinTokens,
    surfaceProvider: UiSurfaceProvider,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        // Question prompt header: compact Q1 / Q2 index tag + readable prompt text
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            QuestionAnswerBadgeSurface(
                skinTokens = skinTokens,
                surfaceProvider = surfaceProvider,
                tone = skinTokens.colors.accent,
                modifier = Modifier.padding(top = 1.dp)
            ) {
                Text(
                    text = "Q$index",
                    fontSize = 10.sp,
                    lineHeight = 13.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                    color = skinTokens.colors.accent,
                    maxLines = 1
                )
            }
            if (item.prompt.isNotBlank()) {
                Text(
                    text = item.prompt,
                    fontSize = 12.5.sp,
                    lineHeight = 18.sp,
                    fontWeight = FontWeight.Medium,
                    color = skinTokens.colors.inkSecondary,
                    modifier = Modifier.weight(1f)
                )
            }
        }

        // Selected option rows: full-width wrapping accent-tinted pill containers with vector check
        if (item.hasSelections) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                item.selectedLabels.forEach { label ->
                    QuestionAnswerSelectedOptionSurface(
                        skinTokens = skinTokens,
                        surfaceProvider = surfaceProvider,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = null,
                            tint = skinTokens.colors.accent,
                            modifier = Modifier
                                .padding(top = 2.5.dp)
                                .size(13.5.dp)
                        )
                        Text(
                            text = label,
                            fontSize = 13.sp,
                            lineHeight = 18.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = skinTokens.colors.inkPrimary,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }

        // Supplement / write-in block: distinct left-bar quote block with "补充" eyebrow tag
        if (item.hasWriteIn) {
            QuestionAnswerSupplementSurface(
                skinTokens = skinTokens,
                surfaceProvider = surfaceProvider,
            ) {
                Text(
                    text = stringResource(R.string.chat_qa_supplement_tag),
                    fontSize = 10.5.sp,
                    lineHeight = 14.sp,
                    fontFamily = skinTokens.typography.metaFont,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.4.sp,
                    color = skinTokens.colors.sealAccent
                )
                Text(
                    text = item.writeInText,
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                    fontWeight = FontWeight.Normal,
                    color = skinTokens.colors.inkPrimary
                )
            }
        }

        // Skipped indicator: subtle muted pill
        if (item.isEffectivelySkipped) {
            QuestionAnswerBadgeSurface(
                skinTokens = skinTokens,
                surfaceProvider = surfaceProvider,
                tone = skinTokens.colors.inkSecondary,
            ) {
                Text(
                    text = stringResource(R.string.chat_qa_skipped_tag),
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    fontWeight = FontWeight.Medium,
                    color = skinTokens.colors.inkSecondary,
                    maxLines = 1
                )
            }
        }
    }
}

@Composable
private fun QuestionAnswerBadgeSurface(
    skinTokens: UiSkinTokens,
    surfaceProvider: UiSurfaceProvider,
    tone: Color,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        modifier = with(surfaceProvider) {
            modifier
                .tintedBadgeSurface(
                    tokens = skinTokens,
                    tone = tone,
                    selected = false,
                    shape = skinTokens.shapes.badge,
                )
                .padding(horizontal = 7.dp, vertical = 2.dp)
        },
        content = content
    )
}

@Composable
private fun QuestionAnswerSelectedOptionSurface(
    skinTokens: UiSkinTokens,
    surfaceProvider: UiSurfaceProvider,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit
) {
    Row(
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = with(surfaceProvider) {
            modifier
                .fillMaxWidth()
                .tintedBadgeSurface(
                    tokens = skinTokens,
                    tone = skinTokens.colors.accent,
                    selected = true,
                    shape = skinTokens.shapes.chip,
                )
                .padding(horizontal = 10.dp, vertical = 7.dp)
        },
        content = content
    )
}

@Composable
private fun QuestionAnswerSupplementSurface(
    skinTokens: UiSkinTokens,
    surfaceProvider: UiSurfaceProvider,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    Box(
        modifier = with(surfaceProvider) {
            modifier
                .fillMaxWidth()
                .codeBlockSurface(
                    tokens = skinTokens,
                    shape = skinTokens.shapes.input,
                )
                .drawBehind {
                    drawRect(
                        color = skinTokens.colors.sealAccent,
                        topLeft = Offset.Zero,
                        size = Size(3.dp.toPx(), size.height)
                    )
                }
                .padding(start = 11.dp, end = 10.dp, top = 7.dp, bottom = 7.dp)
        }
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(3.dp),
            content = content
        )
    }
}
