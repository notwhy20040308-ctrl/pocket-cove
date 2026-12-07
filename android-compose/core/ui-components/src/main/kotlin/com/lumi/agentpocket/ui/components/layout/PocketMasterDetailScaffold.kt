package com.lumi.agentpocket.ui.components.layout

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

public enum class PocketMasterDetailLayoutMode {
    SINGLE_PANE,
    TWO_PANE,
}

public fun resolvePocketMasterDetailMode(
    availableWidthDp: Float,
    minTwoPaneWidthDp: Float = 660f,
): PocketMasterDetailLayoutMode {
    if (!availableWidthDp.isFinite()) return PocketMasterDetailLayoutMode.SINGLE_PANE
    val threshold = if (minTwoPaneWidthDp.isFinite()) minTwoPaneWidthDp.coerceAtLeast(1f) else 660f
    return if (availableWidthDp >= threshold) {
        PocketMasterDetailLayoutMode.TWO_PANE
    } else {
        PocketMasterDetailLayoutMode.SINGLE_PANE
    }
}

/**
 * Adaptive master-detail container driven by local available width via [BoxWithConstraints].
 * Selection state, back navigation, and scroll state remain strictly hoisted to the caller.
 */
@Composable
public fun PocketMasterDetailScaffold(
    modifier: Modifier = Modifier,
    minTwoPaneWidthDp: Dp = 660.dp,
    masterWeight: Float = 0.43f,
    paneSpacing: Dp = 14.dp,
    showDetailInSinglePane: Boolean = false,
    master: @Composable () -> Unit,
    detail: @Composable () -> Unit,
) {
    val tokens = LocalUiSkinTokens.current
    BoxWithConstraints(modifier = modifier) {
        val mode = resolvePocketMasterDetailMode(
            availableWidthDp = maxWidth.value,
            minTwoPaneWidthDp = minTwoPaneWidthDp.value,
        )
        when (mode) {
            PocketMasterDetailLayoutMode.TWO_PANE -> {
                val clampedMasterWeight = masterWeight.coerceIn(0.2f, 0.8f)
                val detailWeight = 1f - clampedMasterWeight
                val boundedHeight = constraints.hasBoundedHeight
                val paneHeightModifier = if (boundedHeight) Modifier.fillMaxHeight() else Modifier
                val halfSpacing = if (paneSpacing > 0.dp) paneSpacing / 2f else 0.dp
                Row(
                    modifier = if (boundedHeight) Modifier.fillMaxSize() else Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(halfSpacing),
                ) {
                    Box(
                        modifier = Modifier
                            .weight(clampedMasterWeight)
                            .then(paneHeightModifier),
                    ) {
                        master()
                    }
                    VerticalDivider(
                        modifier = paneHeightModifier.padding(vertical = 4.dp),
                        thickness = 0.75.dp,
                        color = tokens.colors.divider,
                    )
                    Box(
                        modifier = Modifier
                            .weight(detailWeight)
                            .then(paneHeightModifier),
                    ) {
                        detail()
                    }
                }
            }

            PocketMasterDetailLayoutMode.SINGLE_PANE -> {
                val singlePaneModifier = if (constraints.hasFixedHeight) {
                    Modifier.fillMaxSize()
                } else {
                    Modifier.fillMaxWidth()
                }
                Box(modifier = singlePaneModifier) {
                    if (showDetailInSinglePane) {
                        detail()
                    } else {
                        master()
                    }
                }
            }
        }
    }
}
