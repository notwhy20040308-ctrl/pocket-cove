package com.lumi.agentpocket

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/**
 * Compatibility wrappers for answered question history card surfaces (ISS-236),
 * delegating all surface materials to [LocalPocketSurfaceProvider] and [LocalPocketSkinTokens].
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
    val skinTokens = LocalPocketSkinTokens.current
    val surfaceProvider = LocalPocketSurfaceProvider.current
    val accentEdge = if (highlighted) spec.highlightedBorder else spec.cardBorder
    val baseModifier = if (showOuterSurface) {
        with(surfaceProvider) {
            modifier.cardSurface(
                tokens = skinTokens,
                note = true,
                accentEdge = accentEdge,
                stackedShadow = true,
            )
        }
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
    val skinTokens = LocalPocketSkinTokens.current
    val surfaceProvider = LocalPocketSurfaceProvider.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        modifier = with(surfaceProvider) {
            modifier
                .tintedBadgeSurface(
                    tokens = skinTokens,
                    tone = borderColor,
                    selected = false,
                    shape = skinTokens.badgeShape,
                )
                .padding(horizontal = 6.dp, vertical = 2.dp)
        },
        content = content
    )
}

@Composable
internal fun PaperQuestionAnswerSelectedOptionSurface(
    spec: QuestionAnswerSurfaceSpec,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit
) {
    val skinTokens = LocalPocketSkinTokens.current
    val surfaceProvider = LocalPocketSurfaceProvider.current
    Row(
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = with(surfaceProvider) {
            modifier
                .fillMaxWidth()
                .tintedBadgeSurface(
                    tokens = skinTokens,
                    tone = spec.accent,
                    selected = true,
                    shape = skinTokens.chipShape,
                )
                .drawBehind {
                    drawRect(
                        color = spec.accent,
                        topLeft = Offset.Zero,
                        size = Size(2.5.dp.toPx(), size.height)
                    )
                }
                .padding(start = 10.dp, end = 9.dp, top = 6.5.dp, bottom = 6.5.dp)
        },
        content = content
    )
}

@Composable
internal fun PaperQuestionAnswerSupplementSurface(
    spec: QuestionAnswerSurfaceSpec,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    val skinTokens = LocalPocketSkinTokens.current
    val surfaceProvider = LocalPocketSurfaceProvider.current
    Box(
        modifier = with(surfaceProvider) {
            modifier
                .fillMaxWidth()
                .codeBlockSurface(
                    tokens = skinTokens,
                    shape = skinTokens.inputShape,
                )
                .drawBehind {
                    drawRect(
                        color = spec.supplementBarColor,
                        topLeft = Offset.Zero,
                        size = Size(3.dp.toPx(), size.height)
                    )
                }
                .padding(start = 11.dp, end = 9.dp, top = 7.dp, bottom = 7.dp)
        }
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(3.dp),
            content = content
        )
    }
}
