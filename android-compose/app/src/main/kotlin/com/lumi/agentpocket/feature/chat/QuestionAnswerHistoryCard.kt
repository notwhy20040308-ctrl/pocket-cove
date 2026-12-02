package com.lumi.agentpocket

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.lumi.agentpocket.R
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.capsule.ContinuousCapsule
import com.kyant.capsule.ContinuousRoundedRectangle

/**
 * Dual-skin chat history card for answered `ask_question` / `request_user_input` turns (ISS-236).
 *
 * - Liquid Glass skin: frosted [GlassMaterialTier.CONTENT_CARD] surface with crisp specular border,
 *   accent-tinted option pills, and accented left-rule supplement quote callout.
 * - Paper Journal skin: delegates strictly to [PaperQuestionAnswerCardSurface] and its pure stationery
 *   primitives (zero GlassProbe hits, zero backdrop sampling).
 * - Skin selection is passed explicitly via [paper] with zero implicit skin CompositionLocal lookups.
 */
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
    val spec = remember(paper, night, palette) {
        resolveQuestionAnswerSurfaceSpec(paper = paper, night = night, palette = palette)
    }
    val semanticsLabel = remember(record) {
        if (record.items.isNotEmpty()) "${record.title}，${record.countLabel}" else record.title
    }
    val cardModifier = modifier.semantics { contentDescription = semanticsLabel }

    if (paper) {
        PaperQuestionAnswerCardSurface(
            spec = spec,
            highlighted = highlighted,
            showOuterSurface = showOuterSurface,
            onClick = onClick,
            onLongClick = onLongClick,
            modifier = cardModifier
        ) {
            QuestionAnswerHistoryCardBody(record = record, spec = spec)
        }
    } else {
        GlassQuestionAnswerCardSurface(
            spec = spec,
            highlighted = highlighted,
            showOuterSurface = showOuterSurface,
            onClick = onClick,
            onLongClick = onLongClick,
            modifier = cardModifier
        ) {
            QuestionAnswerHistoryCardBody(record = record, spec = spec)
        }
    }
}

@Composable
private fun QuestionAnswerHistoryCardBody(
    record: QuestionAnswerRecord,
    spec: QuestionAnswerSurfaceSpec
) {
    val headerTint = if (record.cancelled) spec.cancelledTint else spec.headerIconTint
    val titleFontFamily = if (spec.usesSerifTitle) FontFamily.Serif else FontFamily.Default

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
            fontWeight = if (spec.usesSerifTitle) FontWeight.Bold else FontWeight.SemiBold,
            color = spec.inkPrimary,
            modifier = Modifier.weight(1f)
        )
        if (record.items.isNotEmpty()) {
            QuestionAnswerBadgeSurface(
                paper = spec.paper,
                backgroundColor = spec.countPillBg,
                borderColor = spec.countPillBorder
            ) {
                Text(
                    text = stringResource(record.countLabelRes, record.items.size),
                    fontSize = 10.5.sp,
                    lineHeight = 14.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                    color = spec.countPillInk,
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
            color = spec.inkSecondary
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
                    color = spec.dividerColor
                )
            }
            QuestionAnswerItemSection(
                index = index + 1,
                item = item,
                spec = spec
            )
        }
    }
}

@Composable
private fun QuestionAnswerItemSection(
    index: Int,
    item: QuestionAnswerItem,
    spec: QuestionAnswerSurfaceSpec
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
                paper = spec.paper,
                backgroundColor = spec.indexTagBg,
                borderColor = spec.indexTagBorder,
                modifier = Modifier.padding(top = 1.dp)
            ) {
                Text(
                    text = "Q$index",
                    fontSize = 10.sp,
                    lineHeight = 13.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                    color = spec.indexTagInk,
                    maxLines = 1
                )
            }
            if (item.prompt.isNotBlank()) {
                Text(
                    text = item.prompt,
                    fontSize = 12.5.sp,
                    lineHeight = 18.sp,
                    fontWeight = FontWeight.Medium,
                    color = spec.inkSecondary,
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
                    QuestionAnswerSelectedOptionSurface(spec = spec) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = null,
                            tint = spec.selectedChipIconTint,
                            modifier = Modifier
                                .padding(top = 2.5.dp)
                                .size(13.5.dp)
                        )
                        Text(
                            text = label,
                            fontSize = 13.sp,
                            lineHeight = 18.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = spec.selectedChipInk,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }

        // Supplement / write-in block: distinct left-bar quote block with "补充" eyebrow tag
        if (item.hasWriteIn) {
            QuestionAnswerSupplementSurface(spec = spec) {
                Text(
                    text = stringResource(R.string.chat_qa_supplement_tag),
                    fontSize = 10.5.sp,
                    lineHeight = 14.sp,
                    fontFamily = if (spec.paper) FontFamily.Monospace else FontFamily.Default,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.4.sp,
                    color = spec.supplementTagInk
                )
                Text(
                    text = item.writeInText,
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                    fontWeight = FontWeight.Normal,
                    color = spec.supplementTextInk
                )
            }
        }

        // Skipped indicator: subtle muted pill
        if (item.isEffectivelySkipped) {
            QuestionAnswerBadgeSurface(
                paper = spec.paper,
                backgroundColor = spec.skippedPillBg,
                borderColor = spec.skippedPillBorder
            ) {
                Text(
                    text = stringResource(R.string.chat_qa_skipped_tag),
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    fontWeight = FontWeight.Medium,
                    color = spec.skippedPillInk,
                    maxLines = 1
                )
            }
        }
    }
}

@Composable
private fun QuestionAnswerBadgeSurface(
    paper: Boolean,
    backgroundColor: Color,
    borderColor: Color,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit
) {
    if (paper) {
        PaperQuestionAnswerBadgeSurface(
            backgroundColor = backgroundColor,
            borderColor = borderColor,
            modifier = modifier,
            content = content
        )
    } else {
        GlassQuestionAnswerBadgeSurface(
            backgroundColor = backgroundColor,
            borderColor = borderColor,
            modifier = modifier,
            content = content
        )
    }
}

@Composable
private fun QuestionAnswerSelectedOptionSurface(
    spec: QuestionAnswerSurfaceSpec,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit
) {
    if (spec.paper) {
        PaperQuestionAnswerSelectedOptionSurface(spec = spec, modifier = modifier, content = content)
    } else {
        GlassQuestionAnswerSelectedOptionSurface(spec = spec, modifier = modifier, content = content)
    }
}

@Composable
private fun QuestionAnswerSupplementSurface(
    spec: QuestionAnswerSurfaceSpec,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    if (spec.paper) {
        PaperQuestionAnswerSupplementSurface(spec = spec, modifier = modifier, content = content)
    } else {
        GlassQuestionAnswerSupplementSurface(spec = spec, modifier = modifier, content = content)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun GlassQuestionAnswerCardSurface(
    spec: QuestionAnswerSurfaceSpec,
    highlighted: Boolean,
    showOuterSurface: Boolean,
    onClick: (() -> Unit)?,
    onLongClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    val shape = ContinuousRoundedRectangle(spec.cardCornerDp.dp)
    val baseModifier = if (showOuterSurface) {
        modifier
            .liquidGlassTier(
                tier = GlassMaterialTier.CONTENT_CARD,
                shape = shape,
                night = spec.night,
                palette = spec.palette,
                tint = spec.accent,
                chromaticAberration = false,
                surfaceCore = spec.cardFill
            )
            .border(
                width = if (highlighted) 1.4.dp else 0.9.dp,
                color = if (highlighted) spec.highlightedBorder else spec.cardBorder,
                shape = shape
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
        modifier
    }

    Column(
        modifier = baseModifier,
        verticalArrangement = Arrangement.spacedBy(8.dp),
        content = content
    )
}

@Composable
private fun GlassQuestionAnswerBadgeSurface(
    backgroundColor: Color,
    borderColor: Color,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        modifier = modifier
            .clip(ContinuousCapsule)
            .background(backgroundColor, ContinuousCapsule)
            .border(0.75.dp, borderColor, ContinuousCapsule)
            .padding(horizontal = 7.dp, vertical = 2.dp),
        content = content
    )
}

@Composable
private fun GlassQuestionAnswerSelectedOptionSurface(
    spec: QuestionAnswerSurfaceSpec,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit
) {
    val shape = ContinuousRoundedRectangle(spec.chipCornerDp.dp)
    Row(
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(spec.selectedChipFill, shape)
            .border(0.8.dp, spec.selectedChipBorder, shape)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        content = content
    )
}

@Composable
private fun GlassQuestionAnswerSupplementSurface(
    spec: QuestionAnswerSurfaceSpec,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    val shape = ContinuousRoundedRectangle(10.dp)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(spec.supplementFill, shape)
            .drawBehind {
                drawRect(
                    color = spec.supplementBarColor,
                    topLeft = Offset.Zero,
                    size = Size(3.dp.toPx(), size.height)
                )
            }
            .border(0.75.dp, spec.supplementBorder, shape)
            .padding(start = 11.dp, end = 10.dp, top = 7.dp, bottom = 7.dp)
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(3.dp),
            content = content
        )
    }
}
