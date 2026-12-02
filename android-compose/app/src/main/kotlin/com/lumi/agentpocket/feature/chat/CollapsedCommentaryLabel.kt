package com.lumi.agentpocket

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.lumi.agentpocket.R
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.capsule.ContinuousCapsule
import com.kyant.capsule.ContinuousRoundedRectangle
import java.util.WeakHashMap

internal class TurnProcessUiState {
    var expandedTurnProcessKeys by mutableStateOf(emptySet<String>())
        private set

    fun setExpanded(key: String, expanded: Boolean) {
        expandedTurnProcessKeys = if (expanded) expandedTurnProcessKeys + key else expandedTurnProcessKeys - key
    }
}

// The stream and outline sheet receive the same ChatContinuity, including when switching skins.
private val turnProcessStates = WeakHashMap<ChatContinuity, TurnProcessUiState>()

@Composable
internal fun rememberTurnProcessUiState(continuity: ChatContinuity): TurnProcessUiState =
    remember(continuity) { turnProcessStates.getOrPut(continuity) { TurnProcessUiState() } }

@Composable
private fun RefractionSparkIcon(tint: Color, size: Dp = 12.dp) {
    SculptedStarburstIcon(
        tint = tint,
        modifier = Modifier.size(size)
    )
}

/**
 * Final-reply header switch that toggles whether intermediate process bubbles
 * (commentary + mid-turn user follow-ups) expand natively above this bubble in the stream.
 */
@Composable
internal fun TurnProcessToggleBar(
    processCount: Int,
    mainId: String,
    uiState: TurnProcessUiState,
    night: Boolean,
    palette: String
) {
    if (processCount <= 0) return
    val tokens = rememberAdaptiveSheetTokens(night = night, palette = palette)
    val paper = tokens.paper
    val accent = tokens.accent
    val ink = tokens.inkMain
    val secondary = tokens.inkSub
    val divider = tokens.edge
    val expanded = mainId in uiState.expandedTurnProcessKeys
    val chevron by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(200, easing = FastOutSlowInEasing),
        label = "processToggleChevron"
    )
    val shape = if (paper) RoundedCornerShape(6.dp) else ContinuousRoundedRectangle(12.dp)
    val headerBg = if (paper) {
        val fill = if (expanded) JournalPaper.note(night) else tokens.insetBg
        val borderColor = if (expanded) accent.copy(alpha = 0.42f) else divider.copy(alpha = 0.65f)
        Modifier
            .background(fill)
            .border(0.65.dp, borderColor, shape)
    } else {
        val startAlpha = if (expanded) (if (night) 0.17f else 0.11f) else (if (night) 0.13f else 0.08f)
        val endColor = if (expanded) {
            accent.copy(alpha = if (night) 0.065f else 0.035f)
        } else {
            ink.copy(alpha = if (night) 0.055f else 0.035f)
        }
        val borderColor = if (expanded) {
            accent.copy(alpha = if (night) 0.36f else 0.28f)
        } else {
            divider.copy(alpha = if (night) 0.35f else 0.55f)
        }
        Modifier
            .background(Brush.horizontalGradient(colors = listOf(accent.copy(alpha = startAlpha), endColor)))
            .border(0.65.dp, borderColor, shape)
    }

    val toggleDesc = stringResource(
        if (expanded) R.string.chat_process_collapse_desc else R.string.chat_process_expand_desc,
        processCount
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 38.dp)
            .clip(shape)
            .then(headerBg)
            .semantics {
                contentDescription = toggleDesc
            }
            .foldHeaderClick(paper) { uiState.setExpanded(mainId, !expanded) }
            .padding(horizontal = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        RefractionSparkIcon(
            tint = accent.copy(alpha = if (expanded) (if (night) 0.96f else 0.92f) else (if (night) 0.92f else 0.85f))
        )
        Text(
            text = stringResource(if (expanded) R.string.chat_process_hide else R.string.chat_process_show),
            color = if (expanded) accent else ink,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1
        )
        Text(
            text = "· $processCount",
            modifier = Modifier.weight(1f),
            color = secondary,
            fontSize = 11.5.sp,
            style = TabularNumStyle,
            maxLines = 1
        )
        Icon(
            imageVector = Icons.Rounded.KeyboardArrowDown,
            contentDescription = null,
            tint = accent.copy(alpha = 0.85f),
            modifier = Modifier.size(18.dp).rotate(chevron)
        )
    }
}

/**
 * Whisper-quiet single-line collapse capsule rendered above the first expanded process bubble
 * when multiple process entries are expanded, so the reader can collapse from the top as well.
 */
@Composable
internal fun ExpandedProcessTopPill(
    count: Int,
    night: Boolean,
    palette: String,
    horizontalPadding: Dp,
    onCollapse: () -> Unit
) {
    val tokens = rememberAdaptiveSheetTokens(night = night, palette = palette)
    val paper = tokens.paper
    val accent = tokens.accent
    val ink = tokens.inkMain
    val secondary = tokens.inkSub
    val divider = tokens.edge
    val pillShape = if (paper) RoundedCornerShape(5.dp) else ContinuousCapsule
    val pillBg = when {
        paper -> tokens.insetBg
        night -> Color.White.copy(alpha = 0.06f)
        else -> ink.copy(alpha = 0.045f)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalPadding)
            .padding(bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        HorizontalDivider(modifier = Modifier.weight(1f), thickness = 0.5.dp, color = divider.copy(alpha = 0.55f))
        val collapseExpandedDesc = stringResource(R.string.chat_process_collapse_expanded_desc)
        Row(
            modifier = Modifier
                .clip(pillShape)
                .background(pillBg)
                .border(0.6.dp, divider.copy(alpha = if (night) 0.35f else 0.55f), pillShape)
                .semantics { contentDescription = collapseExpandedDesc }
                .foldHeaderClick(paper, onCollapse)
                .padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            RefractionSparkIcon(tint = accent.copy(alpha = if (night) 0.88f else 0.80f), size = 9.5.dp)
            Text(
                text = stringResource(R.string.chat_process_expanded_count, count),
                color = secondary,
                fontSize = 11.sp,
                style = TabularNumStyle,
                maxLines = 1
            )
            Text(
                text = stringResource(R.string.common_collapse),
                color = accent,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1
            )
            Icon(
                imageVector = Icons.Rounded.KeyboardArrowDown,
                contentDescription = null,
                tint = accent.copy(alpha = 0.85f),
                modifier = Modifier.size(14.dp).rotate(180f)
            )
        }
        HorizontalDivider(modifier = Modifier.weight(1f), thickness = 0.5.dp, color = divider.copy(alpha = 0.55f))
    }
}
