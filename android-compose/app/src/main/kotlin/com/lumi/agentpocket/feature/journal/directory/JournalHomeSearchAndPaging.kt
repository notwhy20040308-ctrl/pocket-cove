package com.lumi.agentpocket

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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun JournalHomeSearchBar(
    query: String,
    loading: Boolean,
    night: Boolean,
    palette: String,
    onQueryChange: (String) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        runCatching { focusRequester.requestFocus() }
    }
    val ink = JournalPaper.ink(night)
    val inkMuted = JournalPaper.inkMuted(night)
    val rule = JournalPaper.rule(night)
    val insetBg = JournalPaper.inset(night)
    val stamp = JournalPaper.stamp(palette, night)
    val fieldShape = RoundedCornerShape(6.dp)
    val searchDesc = stringResource(R.string.home_cd_search_sessions)
    val clearDesc = stringResource(R.string.home_search_clear_desc)
    val closeDesc = stringResource(R.string.home_search_close_desc)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp)
            .padding(bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        BasicTextField(
            value = query,
            onValueChange = onQueryChange,
            singleLine = true,
            textStyle = TextStyle(color = ink, fontSize = 13.5.sp),
            cursorBrush = SolidColor(stamp),
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 38.dp)
                .focusRequester(focusRequester)
                .clip(fieldShape)
                .background(insetBg)
                .border(1.dp, rule, fieldShape)
                .semantics { contentDescription = searchDesc },
            decorationBox = { inner ->
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = null,
                        tint = inkMuted,
                        modifier = Modifier.size(16.dp)
                    )
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 8.dp),
                        contentAlignment = Alignment.CenterStart
                    ) {
                        if (query.isEmpty()) {
                            Text(
                                text = stringResource(R.string.home_search_sessions_placeholder),
                                color = inkMuted.copy(alpha = 0.80f),
                                fontSize = 12.5.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        inner()
                    }
                    if (loading) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(13.dp),
                            strokeWidth = 1.6.dp,
                            color = stamp
                        )
                        Spacer(Modifier.width(6.dp))
                    }
                    if (query.isNotEmpty()) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(24.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .semantics { contentDescription = clearDesc }
                                .clickable(role = Role.Button) { onQueryChange("") }
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = null,
                                tint = inkMuted,
                                modifier = Modifier.size(14.dp)
                            )
                        }
                    }
                }
            }
        )
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(32.dp)
                .clip(RoundedCornerShape(5.dp))
                .journalIconButton(night = night, cornerRadius = 5.dp)
                .semantics { contentDescription = closeDesc }
                .clickable(role = Role.Button, onClick = onClose)
        ) {
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = null,
                tint = inkMuted,
                modifier = Modifier.size(15.dp)
            )
        }
    }
}

@Composable
internal fun JournalHomeSearchResultsCard(
    matches: List<SessionProjection>,
    loading: Boolean,
    night: Boolean,
    palette: String,
    archivingIds: Set<String>,
    onOpenSession: (SessionProjection) -> Unit,
    onRequestArchiveSession: (SessionProjection) -> Unit
) {
    val ink = JournalPaper.ink(night)
    val inkMuted = JournalPaper.inkMuted(night)
    val rule = JournalPaper.rule(night)
    val stamp = JournalPaper.stamp(palette, night)
    val tokens = rememberAdaptiveSheetTokens(night, palette)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .journalCard(night = night, cornerRadius = 5.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = stringResource(R.string.home_search_results_count, matches.size),
                fontSize = 11.5.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold,
                color = inkMuted,
                style = TabularNumStyle,
                modifier = Modifier.weight(1f)
            )
            if (loading) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(11.dp),
                        strokeWidth = 1.5.dp,
                        color = stamp
                    )
                    Text(
                        text = stringResource(R.string.home_search_searching_remote),
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        color = inkMuted,
                        maxLines = 1
                    )
                }
            }
        }
        HorizontalDivider(thickness = 0.75.dp, color = rule)
        if (matches.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = stringResource(R.string.home_search_empty_title),
                    fontSize = 14.sp,
                    fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.Bold,
                    color = ink
                )
                Text(
                    text = stringResource(R.string.home_search_empty_subtitle),
                    fontSize = 11.5.sp,
                    color = inkMuted
                )
            }
        } else {
            matches.forEachIndexed { idx, session ->
                if (idx > 0) {
                    HorizontalDivider(
                        thickness = 0.65.dp,
                        color = rule,
                        modifier = Modifier.padding(horizontal = 12.dp)
                    )
                }
                DirectorySessionRow(
                    session = session,
                    night = night,
                    palette = palette,
                    showPlatform = true,
                    grouped = true,
                    archiving = session.id in archivingIds,
                    onArchive = if (session.canArchive) {
                        { onRequestArchiveSession(session) }
                    } else null,
                    tokens = tokens,
                    onOpen = { onOpenSession(session) }
                )
            }
        }
    }
}

@Composable
internal fun JournalLoadMoreSessionsFooter(
    loadedCount: Int,
    totalCount: Int,
    loading: Boolean,
    night: Boolean,
    palette: String,
    onLoadMore: () -> Unit,
    modifier: Modifier = Modifier
) {
    val ink = JournalPaper.ink(night)
    val inkMuted = JournalPaper.inkMuted(night)
    val rule = JournalPaper.rule(night)
    val cardBg = JournalPaper.card(night)
    val stamp = JournalPaper.stamp(palette, night)
    val shape = RoundedCornerShape(6.dp)
    val effectiveTotal = maxOf(totalCount, loadedCount)
    val loadMoreDesc = stringResource(R.string.home_load_more_sessions)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(cardBg)
            .border(1.dp, rule, shape)
            .semantics { contentDescription = loadMoreDesc }
            .clickable(enabled = !loading, role = Role.Button, onClick = onLoadMore)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        if (loading) {
            CircularProgressIndicator(
                modifier = Modifier.size(13.dp),
                strokeWidth = 1.6.dp,
                color = stamp
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = stringResource(R.string.home_loading_more_sessions),
                fontSize = 12.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Medium,
                color = ink
            )
        } else {
            Text(
                text = stringResource(R.string.home_load_more_sessions),
                fontSize = 12.5.sp,
                fontFamily = FontFamily.Serif,
                fontWeight = FontWeight.Bold,
                color = stamp
            )
            if (effectiveTotal > loadedCount) {
                Spacer(Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.home_sessions_shown_progress, loadedCount, effectiveTotal),
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    color = inkMuted,
                    style = TabularNumStyle
                )
            }
        }
    }
}
