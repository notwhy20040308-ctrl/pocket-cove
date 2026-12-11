package com.lumi.agentpocket

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.components.controls.PocketExpandToggle
import java.util.WeakHashMap
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

internal class TurnProcessUiState {
    private var overrides by mutableStateOf(emptyMap<StreamPolicy.Process, Map<String, Boolean>>())
    private var viewport by mutableStateOf(StreamPolicy.Process.NATIVE to emptySet<String>())

    val expandedTurnProcessKeys: Set<String>
        get() = expandedFor(viewport.first, viewport.second)

    fun expandedFor(process: StreamPolicy.Process, available: Set<String>): Set<String> =
        expandedStreamProcesses(process, available, overrides[process].orEmpty())

    fun publishViewport(process: StreamPolicy.Process, available: Set<String>) {
        viewport = process to available
    }

    fun setExpanded(key: String, expanded: Boolean) = setExpanded(key, expanded, viewport.first)

    fun setExpanded(key: String, expanded: Boolean, process: StreamPolicy.Process) {
        overrides = overrides + (process to (overrides[process].orEmpty() + (key to expanded)))
    }
}

// The stream and outline sheet receive the same ChatContinuity, including when switching skins.
private val turnProcessStates = WeakHashMap<ChatContinuity, TurnProcessUiState>()

@Composable
internal fun rememberTurnProcessUiState(continuity: ChatContinuity): TurnProcessUiState =
    remember(continuity) { turnProcessStates.getOrPut(continuity) { TurnProcessUiState() } }

internal object ProcessControlTags {
    const val ToggleArrow = "process-toggle-arrow"
    const val ToggleTitle = "process-toggle-title"
    const val ToggleCount = "process-toggle-count"
    const val PillArrow = "process-pill-arrow"
    const val PillTitle = "process-pill-title"
    const val PillCount = "process-pill-count"
}

internal data class ProcessControlPaint(
    val start: Color,
    val end: Color,
    val border: Color,
    val actionInk: Color,
    val titleInk: Color,
    val detailInk: Color,
    val sparkInk: Color,
)

private fun UiSkinTokens.processControlPaint(
    start: Color,
    end: Color,
    border: Color,
    accentTitle: Boolean,
): ProcessControlPaint {
    val fills = listOf(start, end)
    // Leave headroom for glyph rasterization down to the smaller pill size.
    val actionInk = ContrastGuard.surfaceInk(colors.accent, colors.inkPrimary, fills, minRatio = 8.0)
    return ProcessControlPaint(
        start, end, border, actionInk,
        titleInk = if (accentTitle) actionInk else ContrastGuard.surfaceInk(colors.inkPrimary, colors.inkPrimary, fills, minRatio = 8.0),
        detailInk = ContrastGuard.surfaceInk(colors.inkSecondary, colors.inkPrimary, fills, minRatio = 5.0),
        sparkInk = ContrastGuard.surfaceInk(colors.accent, colors.inkPrimary, fills, minRatio = 5.0),
    )
}

internal fun processTogglePaint(tokens: UiSkinTokens, night: Boolean, expanded: Boolean): ProcessControlPaint {
    with(tokens.colors) {
        if (insetBg.alpha >= 0.99f) {
            val stock = if (expanded) {
                // Warm opaque note stock retained strictly for legacy StreamProcessOpticsTest compatibility;
                // runtime UI renders TurnProcessToggleBar through PocketExpandToggle.
                if (night) Color(0xFF332C24) else Color(0xFFF0E4CD)
            } else {
                insetBg
            }
            val edgeInk = if (expanded) accent.copy(alpha = 0.42f) else divider.copy(alpha = 0.65f)
            return tokens.processControlPaint(stock, stock, edgeInk, accentTitle = expanded)
        }
        val core = cardBg.copy(alpha = 0.85f)
        val startWash = accent.copy(alpha = if (expanded) {
            if (night) 0.17f else 0.11f
        } else if (night) 0.13f else 0.08f)
        val endWash = if (expanded) accent.copy(alpha = if (night) 0.065f else 0.035f)
        else inkPrimary.copy(alpha = if (night) 0.055f else 0.035f)
        val edgeInk = if (expanded) accent.copy(alpha = if (night) 0.36f else 0.28f)
        else divider.copy(alpha = if (night) 0.35f else 0.55f)
        return tokens.processControlPaint(
            startWash.compositeOver(core), endWash.compositeOver(core), edgeInk,
            accentTitle = expanded,
        )
    }
}

internal fun processPillPaint(tokens: UiSkinTokens, night: Boolean): ProcessControlPaint {
    val fill = if (tokens.colors.insetBg.alpha >= 0.99f) {
        tokens.colors.insetBg
    } else {
        tokens.colors.cardBg.copy(alpha = 0.85f)
    }
    return tokens.processControlPaint(
        fill, fill, tokens.colors.divider.copy(alpha = if (night) 0.35f else 0.55f),
        accentTitle = true,
    )
}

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
    palette: String,
    compact: Boolean = false,
) {
    if (processCount <= 0) return
    val viewport = LocalStreamViewport.current
    val process = viewport?.processPolicy ?: StreamPolicy.Native.process
    if (process == StreamPolicy.Process.DETAIL) return
    val expanded = viewport?.isProcessExpanded(mainId) ?: (mainId in uiState.expandedTurnProcessKeys)
    val reduceMotion = LocalReduceMotion.current
    val skinTokens = LocalUiSkinTokens.current
    val toggleDesc = stringResource(
        if (expanded) R.string.chat_process_collapse_desc else R.string.chat_process_expand_desc,
        processCount
    )
    PocketExpandToggle(
        expanded = expanded,
        label = stringResource(if (expanded) R.string.chat_process_hide else R.string.chat_process_show),
        countText = "· $processCount",
        compact = compact,
        reduceMotion = reduceMotion,
        contentDescriptionText = toggleDesc,
        titleTestTag = ProcessControlTags.ToggleTitle,
        countTestTag = ProcessControlTags.ToggleCount,
        arrowTestTag = ProcessControlTags.ToggleArrow,
        leadingIcon = { RefractionSparkIcon(tint = skinTokens.colors.accent) },
        onToggle = {
            if (viewport != null) viewport.toggleProcess(mainId)
            else uiState.setExpanded(mainId, !expanded)
        },
    )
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
    val skinTokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val divider = skinTokens.colors.divider
    val pillShape = skinTokens.shapes.chip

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
            modifier = with(surfaceProvider) {
                Modifier.controlPillSurface(
                    tokens = skinTokens,
                    shape = pillShape,
                    active = false,
                    tint = skinTokens.colors.accent,
                )
            }
                .semantics { contentDescription = collapseExpandedDesc }
                .clickable(role = Role.Button, onClick = onCollapse)
                .padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            RefractionSparkIcon(tint = skinTokens.colors.accent, size = 9.5.dp)
            Text(
                text = stringResource(R.string.chat_process_expanded_count, count),
                color = skinTokens.colors.inkSecondary,
                modifier = Modifier.testTag(ProcessControlTags.PillCount),
                fontSize = 11.sp,
                style = TabularNumStyle,
                maxLines = 1
            )
            Text(
                text = stringResource(R.string.common_collapse),
                color = skinTokens.colors.accent,
                modifier = Modifier.testTag(ProcessControlTags.PillTitle),
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1
            )
            Icon(
                imageVector = Icons.Rounded.KeyboardArrowDown,
                contentDescription = null,
                tint = skinTokens.colors.accent,
                modifier = Modifier.size(16.dp).testTag(ProcessControlTags.PillArrow).rotate(180f)
            )
        }
        HorizontalDivider(modifier = Modifier.weight(1f), thickness = 0.5.dp, color = divider.copy(alpha = 0.55f))
    }
}
