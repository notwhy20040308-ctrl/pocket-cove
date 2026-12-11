package com.lumi.agentpocket

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

/**
 * Skin-driven floating in-chat message search bar docked directly beneath the chat top bar.
 * Supports instant local match navigation (prev/next wrap-around) + expandable server-side
 * older history search with matched-span highlighting.
 */
@Stable
internal class InChatSearchController(
    val open: Boolean,
    val query: String,
    val localMatches: List<ChatLocalSearchMatch>,
    val activeMatchIndex: Int,
    val loadedMessageIds: Set<String>,
    val locatingMessageId: String?,
    val onOpen: () -> Unit,
    val onQueryChange: (String) -> Unit,
    val onPrev: () -> Unit,
    val onNext: () -> Unit,
    val onSearchOlderNow: () -> Unit,
    val onSelectRemoteMatch: (ChatRemoteSearchMatch) -> Unit,
    val onClose: () -> Unit
) {
    val activeMatchMessageId: String?
        get() = if (open && query.isNotBlank()) localMatches.getOrNull(activeMatchIndex)?.messageId else null
}

@Composable
internal fun rememberInChatSearchController(
    sessionId: String,
    turns: List<PocketModels.TurnNode>,
    continuity: ChatContinuity,
    onJumpToMessage: (String) -> Unit,
    onJumpToUnloadedAnchor: (String, (Boolean) -> Unit) -> Unit,
    onSearchRemote: (String, Boolean) -> Unit
): InChatSearchController {
    var open by continuity.showChatSearchBar
    var query by continuity.chatSearchQuery
    var appliedQuery by continuity.chatSearchAppliedQuery
    var activeMatchId by continuity.chatSearchMatchId
    var locatingMessageId by continuity.chatSearchLocatingId
    var pendingReadyJumpId by continuity.chatSearchPendingJumpId

    val latestJump by rememberUpdatedState(onJumpToMessage)
    val latestJumpUnloaded by rememberUpdatedState(onJumpToUnloadedAnchor)
    val latestSearchRemote by rememberUpdatedState(onSearchRemote)

    val loadedIds = remember(turns) { turns.mapNotNull { it.id }.toHashSet() }
    val localMatches = remember(turns, query, open) {
        if (open) ChatMessageSearchEngine.findLocalMatches(turns, query) else emptyList()
    }

    val activeMatchIndex = localMatches.indexOfFirst { it.messageId == activeMatchId }

    fun selectMatch(index: Int) {
        val messageId = localMatches[index].messageId
        activeMatchId = messageId
        latestJump(messageId)
    }

    LaunchedEffect(sessionId, open, query) {
        val trimmed = query.trim()
        if (!open || trimmed == appliedQuery) return@LaunchedEffect
        appliedQuery = trimmed
        latestSearchRemote(trimmed, false)
        activeMatchId = null
        val initial = ChatMessageSearchEngine.initialMatchIndex(localMatches.size)
        if (trimmed.isNotEmpty() && initial >= 0) selectMatch(initial)
    }

    LaunchedEffect(localMatches, activeMatchId, open) {
        if (open && query.isNotBlank() && activeMatchIndex < 0 && localMatches.isNotEmpty()) {
            activeMatchId = localMatches[ChatMessageSearchEngine.initialMatchIndex(localMatches.size)].messageId
        }
    }

    LaunchedEffect(open, pendingReadyJumpId, turns) {
        val targetId = pendingReadyJumpId ?: return@LaunchedEffect
        if (open && targetId in loadedIds) {
            pendingReadyJumpId = null
            activeMatchId = targetId
            latestJump(targetId)
        }
    }

    return InChatSearchController(
        open = open,
        query = query,
        localMatches = localMatches,
        activeMatchIndex = activeMatchIndex,
        loadedMessageIds = loadedIds,
        locatingMessageId = locatingMessageId,
        onOpen = { open = true },
        onQueryChange = { query = it },
        onPrev = {
            val next = ChatMessageSearchEngine.stepMatchIndex(activeMatchIndex, localMatches.size, -1)
            if (next >= 0) selectMatch(next)
        },
        onNext = {
            val next = ChatMessageSearchEngine.stepMatchIndex(activeMatchIndex, localMatches.size, +1)
            if (next >= 0) selectMatch(next)
        },
        onSearchOlderNow = {
            val trimmed = query.trim()
            if (trimmed.isNotEmpty()) latestSearchRemote(trimmed, true)
        },
        onSelectRemoteMatch = { match ->
            if (match.messageId in loadedIds) {
                if (localMatches.any { it.messageId == match.messageId }) activeMatchId = match.messageId
                latestJump(match.messageId)
            } else if (locatingMessageId == null) {
                locatingMessageId = match.messageId
                latestJumpUnloaded(match.messageId) { ok ->
                    if (locatingMessageId == match.messageId) {
                        locatingMessageId = null
                        if (open && ok) pendingReadyJumpId = match.messageId
                    }
                }
            }
        },
        onClose = {
            open = false
            query = ""
            appliedQuery = null
            activeMatchId = null
            locatingMessageId = null
            pendingReadyJumpId = null
            latestSearchRemote("", false)
        }
    )
}

@Composable
internal fun ChatInChatSearchBar(
    query: String,
    localMatchesCount: Int,
    activeMatchIndex: Int,
    remoteSearch: ChatRemoteSearchState,
    loadedMessageIds: Set<String>,
    hasOlderMessages: Boolean,
    offlineDemoMode: Boolean,
    paper: Boolean,
    night: Boolean,
    palette: String,
    onQueryChange: (String) -> Unit,
    onPrevMatch: () -> Unit,
    onNextMatch: () -> Unit,
    onSearchOlderNow: () -> Unit,
    onSelectRemoteMatch: (ChatRemoteSearchMatch) -> Unit,
    locatingMessageId: String?,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        runCatching { focusRequester.requestFocus() }
    }
    var olderExpanded by remember(query) { mutableStateOf(false) }

    val trimmed = query.trim()
    val olderOnlyMatches = remember(remoteSearch.matches, loadedMessageIds) {
        remoteSearch.matches.filter { it.messageId !in loadedMessageIds }
    }
    val expandableRemoteMatches = remember(olderOnlyMatches, remoteSearch.matches, offlineDemoMode) {
        if (olderOnlyMatches.isNotEmpty()) olderOnlyMatches
        else if (offlineDemoMode && remoteSearch.matches.isNotEmpty()) remoteSearch.matches
        else emptyList()
    }

    val skinTokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val inkMain = skinTokens.colors.inkPrimary
    val inkSub = skinTokens.colors.inkSecondary
    val accent = skinTokens.colors.accent
    val rule = skinTokens.colors.divider
    val wellBg = skinTokens.colors.insetBg
    val wellShape = skinTokens.shapes.input
    val btnShape = skinTokens.shapes.control

    val containerModifier = modifier
        .fillMaxWidth()
        .padding(
            horizontal = skinTokens.metrics.chromeHorizontalMargin.coerceAtLeast(10.dp),
            vertical = 4.dp,
        )
        .let { mod ->
            with(surfaceProvider) {
                mod.floatingOverlaySurface(
                    tokens = skinTokens,
                    tint = accent,
                    shape = skinTokens.shapes.card,
                )
            }
        }
    val navButtonSurface = with(surfaceProvider) {
        Modifier.controlPillSurface(
            tokens = skinTokens,
            shape = btnShape,
            active = false,
            tint = accent,
        )
    }

    val searchDesc = stringResource(R.string.chat_search_desc)
    val clearDesc = stringResource(R.string.chat_search_clear_desc)
    val closeDesc = stringResource(R.string.chat_search_close_desc)
    val prevDesc = stringResource(R.string.chat_search_prev_desc)
    val nextDesc = stringResource(R.string.chat_search_next_desc)

    Column(
        modifier = containerModifier.padding(horizontal = 9.dp, vertical = 7.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
                singleLine = true,
                textStyle = TextStyle(color = inkMain, fontSize = 13.sp),
                cursorBrush = SolidColor(accent),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 34.dp)
                    .focusRequester(focusRequester)
                    .clip(wellShape)
                    .background(wellBg)
                    .border(0.75.dp, rule, wellShape)
                    .semantics { contentDescription = searchDesc },
                decorationBox = { inner ->
                    Row(
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Search,
                            contentDescription = null,
                            tint = inkSub,
                            modifier = Modifier.size(15.dp)
                        )
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .padding(horizontal = 6.dp),
                            contentAlignment = Alignment.CenterStart
                        ) {
                            if (query.isEmpty()) {
                                Text(
                                    text = stringResource(R.string.chat_search_placeholder),
                                    color = inkSub.copy(alpha = 0.78f),
                                    fontSize = 12.5.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            inner()
                        }
                        if (query.isNotEmpty()) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(22.dp)
                                    .clip(btnShape)
                                    .semantics { contentDescription = clearDesc }
                                    .clickable(role = Role.Button) { onQueryChange("") }
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = null,
                                    tint = inkSub,
                                    modifier = Modifier.size(13.5.dp)
                                )
                            }
                        }
                    }
                }
            )

            if (trimmed.isNotEmpty()) {
                val countText = if (localMatchesCount > 0 && activeMatchIndex in 0 until localMatchesCount) {
                    stringResource(R.string.chat_search_match_counter, activeMatchIndex + 1, localMatchesCount)
                } else {
                    stringResource(R.string.chat_search_no_match)
                }
                Text(
                    text = countText,
                    fontSize = 11.sp,
                    fontFamily = skinTokens.typography.metaFont,
                    fontWeight = FontWeight.SemiBold,
                    color = if (localMatchesCount > 0) inkMain else inkSub,
                    style = TabularNumStyle,
                    maxLines = 1,
                    softWrap = false
                )
            }

            val navEnabled = localMatchesCount > 0
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(28.dp)
                    .then(navButtonSurface)
                    .semantics { contentDescription = prevDesc }
                    .clickable(enabled = navEnabled, role = Role.Button, onClick = onPrevMatch)
            ) {
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowUp,
                    contentDescription = null,
                    tint = if (navEnabled) inkMain else inkSub.copy(alpha = 0.36f),
                    modifier = Modifier.size(17.dp)
                )
            }

            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(28.dp)
                    .then(navButtonSurface)
                    .semantics { contentDescription = nextDesc }
                    .clickable(enabled = navEnabled, role = Role.Button, onClick = onNextMatch)
            ) {
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowDown,
                    contentDescription = null,
                    tint = if (navEnabled) inkMain else inkSub.copy(alpha = 0.36f),
                    modifier = Modifier.size(17.dp)
                )
            }

            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(28.dp)
                    .then(navButtonSurface)
                    .semantics { contentDescription = closeDesc }
                    .clickable(role = Role.Button, onClick = onClose)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = null,
                    tint = inkSub,
                    modifier = Modifier.size(15.dp)
                )
            }
        }

        // Expandable server-side older-history / full-history search row
        val showOlderStrip = trimmed.isNotEmpty() && !remoteSearch.unsupported && (
            remoteSearch.loading ||
                expandableRemoteMatches.isNotEmpty() ||
                (hasOlderMessages && (remoteSearch.query != trimmed || remoteSearch.matches.isEmpty()))
            )

        if (showOlderStrip) {
            HorizontalDivider(thickness = 0.6.dp, color = rule)
            when {
                remoteSearch.loading -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp)
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(12.dp),
                            strokeWidth = 1.6.dp,
                            color = accent
                        )
                        Text(
                            text = stringResource(R.string.chat_search_older_searching),
                            fontSize = 11.5.sp,
                            color = inkSub,
                            maxLines = 1
                        )
                    }
                }
                expandableRemoteMatches.isNotEmpty() -> {
                    val isOlderOnly = olderOnlyMatches.isNotEmpty()
                    val headerLabel = when {
                        isOlderOnly && remoteSearch.truncated ->
                            stringResource(R.string.chat_search_older_found_truncated, olderOnlyMatches.size)
                        isOlderOnly ->
                            stringResource(R.string.chat_search_older_found, olderOnlyMatches.size)
                        else ->
                            stringResource(R.string.chat_search_older_all_found, expandableRemoteMatches.size)
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(wellShape)
                            .clickable(role = Role.Button) { olderExpanded = !olderExpanded }
                            .padding(horizontal = 6.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = headerLabel,
                            fontSize = 11.5.sp,
                            fontFamily = skinTokens.typography.metaFont,
                            fontWeight = FontWeight.SemiBold,
                            color = accent,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Icon(
                            imageVector = if (olderExpanded) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                            contentDescription = null,
                            tint = accent,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                    AnimatedVisibility(
                        visible = olderExpanded,
                        enter = fadeIn() + expandVertically(),
                        exit = fadeOut() + shrinkVertically()
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 200.dp)
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            expandableRemoteMatches.forEach { match ->
                                RemoteSearchMatchRow(
                                    match = match,
                                    locating = locatingMessageId == match.messageId,
                                    tokens = skinTokens,
                                    onClick = { onSelectRemoteMatch(match) }
                                )
                            }
                        }
                    }
                }
                hasOlderMessages && remoteSearch.query != trimmed -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(wellShape)
                            .clickable(role = Role.Button, onClick = onSearchOlderNow)
                            .padding(horizontal = 6.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        Text(
                            text = stringResource(R.string.chat_search_older_button),
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = accent
                        )
                    }
                }
                hasOlderMessages -> {
                    Text(
                        text = stringResource(R.string.chat_search_older_empty),
                        fontSize = 11.sp,
                        color = inkSub,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun RemoteSearchMatchRow(
    match: ChatRemoteSearchMatch,
    locating: Boolean,
    tokens: UiSkinTokens,
    onClick: () -> Unit
) {
    val rowShape = tokens.shapes.input
    val inkMain = tokens.colors.inkPrimary
    val inkSub = tokens.colors.inkSecondary
    val accent = tokens.colors.accent
    val roleLabel = stringResource(
        if (match.role.equals("user", ignoreCase = true)) R.string.chat_search_older_role_user
        else R.string.chat_search_older_role_ai
    )
    val timeLabel = remember(match.createdAt) { PocketModels.shortTime(match.createdAt) }
    val highlightBg = tokens.colors.softTint(accent, strong = true)
    val annotatedSnippet = remember(match.snippet, match.matchStart, match.matchLength, highlightBg, inkMain) {
        buildAnnotatedString {
            val text = match.snippet
            val start = match.matchStart
            val end = (start + match.matchLength).coerceAtMost(text.length)
            if (start >= 0 && start < end && end <= text.length) {
                append(text.substring(0, start))
                withStyle(SpanStyle(background = highlightBg, color = inkMain, fontWeight = FontWeight.Bold)) {
                    append(text.substring(start, end))
                }
                append(text.substring(end))
            } else {
                append(text)
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(rowShape)
            .background(tokens.colors.insetBg)
            .border(0.6.dp, tokens.colors.divider, rowShape)
            .clickable(enabled = !locating, role = Role.Button, onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = roleLabel,
                fontSize = 10.sp,
                fontFamily = tokens.typography.metaFont,
                fontWeight = FontWeight.Bold,
                color = accent,
                maxLines = 1
            )
            if (timeLabel.isNotBlank()) {
                Text(
                    text = timeLabel,
                    fontSize = 10.sp,
                    fontFamily = tokens.typography.metaFont,
                    color = inkSub,
                    style = TabularNumStyle,
                    maxLines = 1
                )
            }
            Spacer(Modifier.weight(1f))
            if (locating) {
                CircularProgressIndicator(
                    modifier = Modifier.size(11.dp),
                    strokeWidth = 1.5.dp,
                    color = accent
                )
                Text(
                    text = stringResource(R.string.chat_search_older_locating),
                    fontSize = 10.sp,
                    color = accent
                )
            }
        }
        Text(
            text = annotatedSnippet,
            fontSize = 12.sp,
            lineHeight = 16.sp,
            color = inkMain,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}
