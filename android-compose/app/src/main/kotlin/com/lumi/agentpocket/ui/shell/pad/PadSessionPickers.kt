package com.lumi.agentpocket

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.core.port.HomeHeadlessPresenter
import java.util.Locale
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

internal enum class PadSwitcherFilter {
    ALL,
    RUNNING,
    PINNED,
}

@StringRes
private fun PadSwitcherFilter.labelRes(): Int = when (this) {
    PadSwitcherFilter.ALL -> R.string.pad_shell_filter_all
    PadSwitcherFilter.RUNNING -> R.string.pad_shell_filter_running
    PadSwitcherFilter.PINNED -> R.string.pad_shell_filter_pinned
}

internal fun selectPadSwitcherHotSessions(
    sortedSessions: List<SessionProjection>,
    limit: Int = 4,
): List<SessionProjection> = sortedSessions
    .sortedWith(
        compareByDescending<SessionProjection> { it.status.trim().lowercase(Locale.ROOT) in activeStates }
            .thenByDescending { it.pinned }
            .thenByDescending { it.timestampMs }
    )
    .take(limit.coerceAtLeast(0))

internal fun filterPadSwitcherSessions(
    sortedSessions: List<SessionProjection>,
    filter: PadSwitcherFilter,
    query: String,
    includeAgentInQuery: Boolean = true,
): List<SessionProjection> {
    val normQuery = query.trim().lowercase(Locale.ROOT)
    return sortedSessions.filter { s ->
        val matchFilter = when (filter) {
            PadSwitcherFilter.ALL -> true
            PadSwitcherFilter.RUNNING -> s.status.trim().lowercase(Locale.ROOT) in activeStates
            PadSwitcherFilter.PINNED -> s.pinned
        }
        val matchQuery = normQuery.isEmpty() ||
            s.displayTitle.lowercase(Locale.ROOT).contains(normQuery) ||
            s.preview.lowercase(Locale.ROOT).contains(normQuery) ||
            s.projectName.lowercase(Locale.ROOT).contains(normQuery) ||
            (includeAgentInQuery && s.agent.lowercase(Locale.ROOT).contains(normQuery))
        matchFilter && matchQuery
    }
}

internal fun resolveAdjacentPadSessionId(
    sessions: List<SessionProjection>,
    currentSessionId: String?,
    delta: Int,
): String? {
    val ordered = HomeHeadlessPresenter.sortSessions(sessions)
    if (ordered.isEmpty()) return null
    val currentIdx = ordered.indexOfFirst { it.id == currentSessionId }
    val nextIdx = when {
        currentIdx < 0 -> 0
        else -> (currentIdx + delta).coerceIn(0, ordered.lastIndex)
    }
    val target = ordered[nextIdx]
    return target.id.takeIf { it != currentSessionId }
}

internal fun stepAdjacentSession(
    sessions: List<SessionProjection>,
    currentSessionId: String?,
    delta: Int,
    onSelectSession: (String) -> Unit,
) {
    resolveAdjacentPadSessionId(
        sessions = sessions,
        currentSessionId = currentSessionId,
        delta = delta,
    )?.let(onSelectSession)
}

@Composable
internal fun PadSessionSwitcherPopover(
    targetSlot: PadPaneSlot,
    sessions: List<SessionProjection>,
    currentSessionId: String?,
    otherPaneSessionId: String?,
    searchFocusRequester: FocusRequester,
    maxHeight: Dp,
    onSelectSession: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val tokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(PadSwitcherFilter.ALL) }
    val sorted = remember(sessions) { HomeHeadlessPresenter.sortSessions(sessions) }
    val hotSessions = remember(sorted, currentSessionId) {
        selectPadSwitcherHotSessions(sortedSessions = sorted)
    }
    val normQuery = query.trim().lowercase(Locale.ROOT)
    val filtered = remember(sorted, filter, normQuery) {
        filterPadSwitcherSessions(
            sortedSessions = sorted,
            filter = filter,
            query = normQuery,
            includeAgentInQuery = true,
        )
    }

    val shape = tokens.shapes.dialog
    val closeDesc = stringResource(R.string.pad_cmd_close_modal)

    Column(
        modifier = Modifier
            .width(500.dp)
            .heightIn(max = maxHeight)
            .padFloatingGlassIsland(tokens = tokens, shape = shape)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = stringResource(
                    if (targetSlot == PadPaneSlot.PRIMARY) {
                        R.string.pad_switcher_title_primary
                    } else {
                        R.string.pad_switcher_title_secondary
                    }
                ),
                color = tokens.colors.inkPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = tokens.typography.titleFont,
            )
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(34.dp)
                    .clip(tokens.shapes.control)
                    .semantics { contentDescription = closeDesc }
                    .clickable(role = Role.Button, onClick = onDismiss),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = null,
                    tint = tokens.colors.inkSecondary,
                    modifier = Modifier.size(18.dp),
                )
            }
        }

        // Top hot session pills (3–4 recent/active threads)
        if (hotSessions.isNotEmpty() && normQuery.isEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = stringResource(R.string.pad_switcher_hot_label),
                    color = tokens.colors.inkSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = tokens.typography.metaFont,
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    hotSessions.forEach { session ->
                        val isCurrent = session.id == currentSessionId
                        val isRunning = session.status.trim().lowercase(Locale.ROOT) in activeStates
                        val chipMod = with(surfaceProvider) {
                            Modifier.chipSurface(
                                tokens = tokens,
                                tint = if (isRunning) tokens.colors.runningAccent else tokens.colors.accent,
                                selected = isCurrent,
                            )
                        }
                        Row(
                            modifier = Modifier
                                .widthIn(max = 200.dp)
                                .height(36.dp)
                                .clip(tokens.shapes.chip)
                                .then(chipMod)
                                .clickable(role = Role.Button) { onSelectSession(session.id) }
                                .padding(horizontal = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            PocketRoleTile(roleKey = session.agent, size = 18.dp, nightMode = tokens.night)
                            if (isRunning) {
                                Box(
                                    modifier = Modifier
                                        .size(6.dp)
                                        .clip(CircleShape)
                                        .background(tokens.colors.runningAccent),
                                )
                            }
                            Text(
                                text = session.displayTitle,
                                color = tokens.colors.inkPrimary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }

        // Search input + filter pills
        val inputMod = with(surfaceProvider) {
            Modifier.inputFieldSurface(tokens = tokens, focused = query.isNotEmpty())
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(40.dp)
                .clip(tokens.shapes.input)
                .then(inputMod)
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Search,
                contentDescription = null,
                tint = tokens.colors.inkSecondary,
                modifier = Modifier.size(16.dp),
            )
            Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                if (query.isEmpty()) {
                    Text(
                        text = stringResource(R.string.pad_switcher_search_hint),
                        color = tokens.colors.inkSecondary.copy(alpha = 0.78f),
                        fontSize = 13.sp,
                        fontFamily = tokens.typography.bodyFont,
                    )
                }
                BasicTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    textStyle = TextStyle(
                        color = tokens.colors.inkPrimary,
                        fontSize = 13.5.sp,
                        fontFamily = tokens.typography.bodyFont,
                    ),
                    cursorBrush = SolidColor(tokens.colors.accent),
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(searchFocusRequester),
                )
            }
            if (query.isNotEmpty()) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = stringResource(R.string.pad_shell_nav_clear_search),
                    tint = tokens.colors.inkSecondary,
                    modifier = Modifier
                        .size(16.dp)
                        .clickable { query = "" },
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            PadSwitcherFilter.entries.forEach { item ->
                val selected = filter == item
                val chipMod = with(surfaceProvider) {
                    Modifier.chipSurface(tokens = tokens, tint = tokens.colors.accent, selected = selected)
                }
                Box(
                    modifier = Modifier
                        .clip(tokens.shapes.chip)
                        .then(chipMod)
                        .clickable(role = Role.Tab) { filter = item }
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Text(
                        text = stringResource(item.labelRes()),
                        color = if (selected) tokens.colors.accent else tokens.colors.inkSecondary,
                        fontSize = 12.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        fontFamily = tokens.typography.metaFont,
                    )
                }
            }
        }

        HorizontalDivider(thickness = 0.5.dp, color = padShellDividerColor(tokens))

        if (filtered.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxWidth().height(120.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = stringResource(R.string.pad_shell_sessions_empty),
                    color = tokens.colors.inkSecondary,
                    fontSize = 13.sp,
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f, fill = false),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(items = filtered, key = { it.id }) { session ->
                    val isCurrent = session.id == currentSessionId
                    val isOther = session.id == otherPaneSessionId
                    val isRunning = session.status.trim().lowercase(Locale.ROOT) in activeStates
                    val rowBg = if (isCurrent) {
                        tokens.colors.accent.copy(alpha = if (tokens.night) 0.16f else 0.10f)
                    } else {
                        tokens.colors.insetBg.copy(alpha = if (tokens.capabilities.floatingChrome) 0.66f else 0.85f)
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(tokens.shapes.input)
                            .background(rowBg)
                            .border(
                                width = if (isCurrent) 1.dp else 0.6.dp,
                                color = if (isCurrent) tokens.colors.accent.copy(alpha = 0.65f) else padShellDividerColor(tokens).copy(alpha = 0.7f),
                                shape = tokens.shapes.input,
                            )
                            .clickable(role = Role.Button) { onSelectSession(session.id) }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        PocketRoleTile(roleKey = session.agent, size = 24.dp, nightMode = tokens.night)
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = session.displayTitle,
                                    color = tokens.colors.inkPrimary,
                                    fontSize = 13.5.sp,
                                    fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                if (isRunning) {
                                    Box(
                                        modifier = Modifier
                                            .size(7.dp)
                                            .clip(CircleShape)
                                            .background(tokens.colors.runningAccent),
                                    )
                                }
                            }
                            if (session.preview.isNotBlank()) {
                                Text(
                                    text = session.preview,
                                    color = tokens.colors.inkSecondary,
                                    fontSize = 11.5.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        if (isCurrent) {
                            Text(
                                text = stringResource(R.string.pad_switcher_current_badge),
                                color = tokens.colors.accent,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                fontFamily = tokens.typography.metaFont,
                            )
                        } else if (isOther) {
                            Text(
                                text = stringResource(
                                    if (targetSlot == PadPaneSlot.PRIMARY) {
                                        R.string.pad_split_pane_secondary_tag
                                    } else {
                                        R.string.pad_split_pane_primary_tag
                                    }
                                ),
                                color = tokens.colors.inkSecondary,
                                fontSize = 11.sp,
                                fontFamily = tokens.typography.metaFont,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun PadInlineSplitSessionPicker(
    sessions: List<SessionProjection>,
    excludeSessionId: String?,
    onSelectSession: (String) -> Unit,
) {
    val tokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(PadSwitcherFilter.ALL) }
    val sorted = remember(sessions, excludeSessionId) {
        HomeHeadlessPresenter.sortSessions(sessions).filter { it.id != excludeSessionId }
    }
    val normQuery = query.trim().lowercase(Locale.ROOT)
    val filtered = remember(sorted, filter, normQuery) {
        filterPadSwitcherSessions(
            sortedSessions = sorted,
            filter = filter,
            query = normQuery,
            includeAgentInQuery = false,
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .padding(horizontal = 18.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = stringResource(R.string.pad_split_picker_title),
                color = tokens.colors.inkPrimary,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = tokens.typography.titleFont,
            )
            Text(
                text = stringResource(R.string.pad_split_picker_subtitle),
                color = tokens.colors.inkSecondary,
                fontSize = 12.5.sp,
                fontFamily = tokens.typography.bodyFont,
            )
        }

        val inputMod = with(surfaceProvider) {
            Modifier.inputFieldSurface(tokens = tokens, focused = query.isNotEmpty())
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(40.dp)
                .clip(tokens.shapes.input)
                .then(inputMod)
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Search,
                contentDescription = null,
                tint = tokens.colors.inkSecondary,
                modifier = Modifier.size(16.dp),
            )
            Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                if (query.isEmpty()) {
                    Text(
                        text = stringResource(R.string.pad_switcher_search_hint),
                        color = tokens.colors.inkSecondary.copy(alpha = 0.78f),
                        fontSize = 13.sp,
                    )
                }
                BasicTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    textStyle = TextStyle(
                        color = tokens.colors.inkPrimary,
                        fontSize = 13.5.sp,
                        fontFamily = tokens.typography.bodyFont,
                    ),
                    cursorBrush = SolidColor(tokens.colors.accent),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (query.isNotEmpty()) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = stringResource(R.string.pad_shell_nav_clear_search),
                    tint = tokens.colors.inkSecondary,
                    modifier = Modifier
                        .size(16.dp)
                        .clickable { query = "" },
                )
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            PadSwitcherFilter.entries.forEach { item ->
                val selected = filter == item
                val chipMod = with(surfaceProvider) {
                    Modifier.chipSurface(tokens = tokens, tint = tokens.colors.accent, selected = selected)
                }
                Box(
                    modifier = Modifier
                        .clip(tokens.shapes.chip)
                        .then(chipMod)
                        .clickable(role = Role.Tab) { filter = item }
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Text(
                        text = stringResource(item.labelRes()),
                        color = if (selected) tokens.colors.accent else tokens.colors.inkSecondary,
                        fontSize = 12.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        fontFamily = tokens.typography.metaFont,
                    )
                }
            }
        }

        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(items = filtered, key = { it.id }) { session ->
                val isRunning = session.status.trim().lowercase(Locale.ROOT) in activeStates
                val cardMod = with(surfaceProvider) { Modifier.cardSurface(tokens = tokens) }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(tokens.shapes.card)
                        .then(cardMod)
                        .clickable(role = Role.Button) { onSelectSession(session.id) }
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    PocketRoleTile(roleKey = session.agent, size = 28.dp, nightMode = tokens.night)
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = session.displayTitle,
                                color = tokens.colors.inkPrimary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            if (isRunning) {
                                Box(
                                    modifier = Modifier
                                        .size(7.dp)
                                        .clip(CircleShape)
                                        .background(tokens.colors.runningAccent),
                                )
                            }
                        }
                        if (session.preview.isNotBlank()) {
                            Text(
                                text = session.preview,
                                color = tokens.colors.inkSecondary,
                                fontSize = 12.sp,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}
