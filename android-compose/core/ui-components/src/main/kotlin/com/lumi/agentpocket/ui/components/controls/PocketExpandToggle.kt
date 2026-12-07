package com.lumi.agentpocket.ui.components.controls

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

/**
 * Pure, skin-agnostic collapsible toggle pill compiled strictly against `:core:ui-contract`.
 *
 * Designed for free composition across chat side rails (Pad left gutter), bubble headers,
 * inspector sections, and expandable cards: owns ONLY interaction, state, and semantics while
 * delegating 100% of surface material and colors to [LocalUiSurfaceProvider] & [LocalUiSkinTokens].
 */
@Composable
public fun PocketExpandToggle(
    expanded: Boolean,
    label: String,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    countText: String? = null,
    compact: Boolean = false,
    reduceMotion: Boolean = false,
    contentDescriptionText: String = label,
    titleTestTag: String? = null,
    countTestTag: String? = null,
    arrowTestTag: String? = null,
    leadingIcon: (@Composable () -> Unit)? = null,
) {
    val tokens = LocalUiSkinTokens.current
    val provider = LocalUiSurfaceProvider.current
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(
            durationMillis = if (reduceMotion) 0 else 200,
            easing = FastOutSlowInEasing,
        ),
        label = "pocketExpandToggleChevron",
    )
    val shape = if (compact) tokens.shapes.chip else tokens.shapes.control
    val surfaceMod = with(provider) {
        Modifier.controlPillSurface(
            tokens = tokens,
            shape = shape,
            active = expanded,
            tint = tokens.colors.accent,
        )
    }
    val titleColor = if (expanded) tokens.colors.accent else tokens.colors.inkPrimary
    val countColor = tokens.colors.inkSecondary
    val arrowColor = if (expanded) tokens.colors.accent else tokens.colors.inkSecondary

    Row(
        modifier = modifier
            .then(
                if (compact) {
                    Modifier.heightIn(min = 32.dp)
                } else {
                    Modifier.fillMaxWidth().heightIn(min = 38.dp)
                },
            )
            .then(surfaceMod)
            .semantics {
                contentDescription = contentDescriptionText
            }
            .clickable(role = Role.Button, onClick = onToggle)
            .padding(
                horizontal = if (compact) 7.dp else 11.dp,
                vertical = if (compact) 4.dp else 6.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (compact) 3.dp else 7.dp),
    ) {
        if (!compact && leadingIcon != null) {
            leadingIcon()
        }
        Text(
            text = label,
            color = titleColor,
            modifier = if (titleTestTag != null) Modifier.testTag(titleTestTag) else Modifier,
            fontSize = if (compact) 10.5.sp else 12.5.sp,
            fontFamily = tokens.typography.metaFont,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            softWrap = false,
        )
        if (!countText.isNullOrBlank()) {
            val countMod = (if (compact) Modifier else Modifier.weight(1f))
                .let { if (countTestTag != null) it.testTag(countTestTag) else it }
            Text(
                text = countText,
                modifier = countMod,
                color = countColor,
                fontSize = if (compact) 10.5.sp else 11.5.sp,
                fontFamily = tokens.typography.metaFont,
                style = TextStyle(fontFeatureSettings = "tnum"),
                maxLines = 1,
                softWrap = false,
            )
        }
        Icon(
            imageVector = Icons.Rounded.KeyboardArrowDown,
            contentDescription = null,
            tint = arrowColor,
            modifier = Modifier
                .size(if (compact) 15.dp else 18.dp)
                .let { if (arrowTestTag != null) it.testTag(arrowTestTag) else it }
                .rotate(chevronRotation),
        )
    }
}
