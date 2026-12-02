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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/**
 * Pure Paper Journal stationery surfaces for answered question history cards (ISS-236).
 * Strictly isolated from backdrop and glass rendering paths: 0 glass calls, 0 GlassProbe hits.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PaperQuestionAnswerCardSurface(
    spec: QuestionAnswerSurfaceSpec,
    highlighted: Boolean,
    showOuterSurface: Boolean,
    onClick: (() -> Unit)?,
    onLongClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    val accentEdge = if (highlighted) spec.highlightedBorder else spec.cardBorder
    val baseModifier = if (showOuterSurface) {
        modifier
            .journalCard(
                night = spec.night,
                cornerRadius = 5.dp,
                note = true,
                accentEdge = accentEdge,
                stackedShadow = true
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
internal fun PaperQuestionAnswerBadgeSurface(
    backgroundColor: Color,
    borderColor: Color,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit
) {
    val shape = RoundedCornerShape(4.dp)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        modifier = modifier
            .clip(shape)
            .background(backgroundColor, shape)
            .border(0.85.dp, borderColor, shape)
            .padding(horizontal = 6.dp, vertical = 2.dp),
        content = content
    )
}

@Composable
internal fun PaperQuestionAnswerSelectedOptionSurface(
    spec: QuestionAnswerSurfaceSpec,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit
) {
    val shape = RoundedCornerShape(spec.chipCornerDp.dp)
    Row(
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(spec.selectedChipFill, shape)
            .journalPaperGrain(spec.night, 0.36f)
            .drawBehind {
                drawRect(
                    color = spec.accent,
                    topLeft = Offset.Zero,
                    size = Size(2.5.dp.toPx(), size.height)
                )
            }
            .border(0.85.dp, spec.selectedChipBorder, shape)
            .padding(start = 10.dp, end = 9.dp, top = 6.5.dp, bottom = 6.5.dp),
        content = content
    )
}

@Composable
internal fun PaperQuestionAnswerSupplementSurface(
    spec: QuestionAnswerSurfaceSpec,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    val shape = RoundedCornerShape(4.dp)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(spec.supplementFill, shape)
            .journalImpression(spec.night)
            .drawBehind {
                drawRect(
                    color = spec.supplementBarColor,
                    topLeft = Offset.Zero,
                    size = Size(3.dp.toPx(), size.height)
                )
            }
            .border(0.75.dp, spec.supplementBorder, shape)
            .padding(start = 11.dp, end = 9.dp, top = 7.dp, bottom = 7.dp)
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(3.dp),
            content = content
        )
    }
}
