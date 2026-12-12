package com.lumi.agentpocket

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import com.lumi.agentpocket.ui.components.controls.PocketButton
import com.lumi.agentpocket.ui.components.controls.PocketButtonTone
import com.lumi.agentpocket.ui.components.controls.PocketTextField
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

internal val LocalSecondaryDeskRow = staticCompositionLocalOf<DeskSession?> { null }
internal val LocalDeskPicker = staticCompositionLocalOf<((DeskSession) -> Unit)?> { null }
internal val LocalDeskPool = staticCompositionLocalOf<HostSessionPoolViewModel?> { null }

private class DeskBrowse(initial: DeskPage?, search: Boolean) {
    var page by mutableStateOf(initial)
    var loading by mutableStateOf(search)
    var failure by mutableStateOf(false)
    var trigger by mutableIntStateOf(if (search) 1 else 0)
}

@Composable
private fun rememberDeskBrowse(host: HostEntry, term: String, base: DeskPage?, refresh: Int, enabled: Boolean): DeskBrowse {
    val context = LocalContext.current
    val searching = term.isNotEmpty()
    val state = remember(host.deskKey, term, base.takeUnless { searching }, refresh, enabled) {
        DeskBrowse(base.takeUnless { searching }, searching && enabled)
    }
    LaunchedEffect(state, state.trigger) {
        if (state.trigger == 0 || !enabled) return@LaunchedEffect
        val before = state.page
        val offset = if (before == null) 0 else before.nextOffset ?: return@LaunchedEffect
        state.loading = true
        state.failure = false
        try {
            if (searching && offset == 0) delay(450)
            val page = loadDeskPage(context, host, DeviceDirectoryQuery(term, offset, 40))
            state.page = before?.appendPage(host, page) ?: page
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            state.failure = true
        } finally {
            state.loading = false
        }
    }
    return state
}

@Composable
internal fun DeviceDeskPicker(
    onChoose: ((DeskSession) -> Unit)?,
    original: @Composable () -> Unit,
) {
    val pool = LocalDeskPool.current
    val hosts = LocalHostHubController.current.index.hosts
    if (hosts.size < 2 || pool == null || onChoose == null) {
        original()
        return
    }
    var allComputers by rememberSaveable { mutableStateOf(true) }
    if (!allComputers) {
        Column {
            PocketButton(stringResource(R.string.desk_title), { allComputers = true }, tone = PocketButtonTone.GHOST)
            Box(Modifier.weight(1f)) { original() }
        }
        return
    }
    DeskSessionDirectory(hosts, pool, picking = true, onBack = { allComputers = false }, onChoose = onChoose)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DeskSessionDirectory(
    hosts: List<HostEntry>,
    pool: HostSessionPoolViewModel,
    picking: Boolean,
    onBack: () -> Unit,
    onChoose: (DeskSession) -> Unit,
) {
    val tokens = LocalUiSkinTokens.current
    val colors = tokens.colors
    Column(Modifier.fillMaxSize()) {
        var request by rememberSaveable { mutableIntStateOf(0) }
        var searchOpen by rememberSaveable { mutableStateOf(false) }
        var query by rememberSaveable { mutableStateOf("") }
        val term = if (searchOpen) query.trim() else ""
        var refreshing by rememberSaveable { mutableStateOf(false) }
        val owner = LocalLifecycleOwner.current
        val keys = hosts.map { it.deskKey }
        LaunchedEffect(owner, keys, request) {
            owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                refreshing = true
                try {
                    pool.refreshDeskHosts(hosts.filter { host ->
                        host.gatewayId.isNotBlank() && hosts.count { it.gatewayId.equals(host.gatewayId, true) } == 1
                    }, includeReviews = !picking)
                } finally {
                    refreshing = false
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (!picking) IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.device_hub_title), tint = colors.inkPrimary)
            }
            Text(
                stringResource(if (picking) R.string.desk_pick else R.string.desk_title),
                modifier = Modifier.weight(1f).padding(start = if (picking) 8.dp else 0.dp),
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = colors.inkPrimary,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
            )
            if (picking) PocketButton(stringResource(R.string.desk_single), onBack, tone = PocketButtonTone.GHOST, compact = true)
            IconButton(onClick = { searchOpen = !searchOpen; query = "" }) {
                Icon(if (searchOpen) Icons.Default.Close else Icons.Default.Search,
                    stringResource(if (searchOpen) R.string.device_send_close else R.string.desk_search), tint = colors.accent)
            }
            IconButton(onClick = { request++ }, enabled = !refreshing) {
                if (refreshing) CircularProgressIndicator(Modifier.size(19.dp), color = colors.accent, strokeWidth = 2.dp)
                else Icon(Icons.Default.Refresh, stringResource(R.string.desk_refresh), tint = colors.accent)
            }
        }
        if (searchOpen) {
            PocketTextField(query, { query = it.take(200) }, Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                singleLine = true, placeholder = stringResource(R.string.desk_search))
        }
        PullToRefreshBox(
            isRefreshing = refreshing,
            indicator = {}, // progress occupies the refresh button, never the first device row
            onRefresh = { if (!refreshing) request++ },
            modifier = Modifier.weight(1f),
        ) {
            var expanded by rememberSaveable { mutableStateOf<String?>(null) }
            val list = rememberLazyListState()
            LaunchedEffect(term) { if (searchOpen) list.scrollToItem(0) }
            val browsing = hosts.map { host ->
                val eligible = host.gatewayId.isNotBlank() && hosts.count { it.gatewayId.equals(host.gatewayId, true) } == 1
                rememberDeskBrowse(host, term, pool.desk[host.deskKey]?.page, request, eligible)
            }
            val sessions = hosts.mapIndexed { i, host ->
                val snapshot = pool.desk[host.deskKey]
                val page = browsing[i].page
                remember(host.deskKey, snapshot, page, term) {
                    if (term.isNotEmpty()) page?.rows.orEmpty()
                    else snapshot?.copy(page = page)?.sessionsFor(host).orEmpty()
                }
            }
            LazyColumn(Modifier.fillMaxSize(), state = list, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                hosts.forEachIndexed { index, host ->
                    val rows = sessions[index]
                    val browse = browsing[index]
                    val snapshot = pool.desk[host.deskKey]
                    val running = snapshot?.runningCount?.takeUnless { it == 0 && snapshot?.page?.partial == true }
                    val pendingCount = snapshot?.pending?.rows?.size?.takeUnless { it == 0 && snapshot?.pending?.next != null }
                    val pending = snapshot?.pending?.rows
                    val groups = snapshot?.groups?.groups.orEmpty()
                    item(key = host.hostId) {
                        Column(
                            Modifier.fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                                .clip(tokens.shapes.card)
                                .background(colors.accent.copy(alpha = if (tokens.night) 0.13f else 0.065f))
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Text(
                                host.deskHeading(),
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                                color = colors.inkPrimary,
                                fontWeight = FontWeight.Bold,
                                fontSize = 17.sp,
                            )
                            val status = when {
                                snapshot == null && refreshing -> R.string.desk_loading
                                snapshot == null -> R.string.desk_unavailable
                                snapshot.cached && rows.isEmpty() && refreshing -> R.string.desk_loading
                                snapshot.cached && rows.isEmpty() -> R.string.desk_review_unavailable
                                snapshot.cached -> R.string.desk_cached
                                snapshot.partial -> R.string.desk_partial
                                else -> R.string.desk_latest
                            }
                            Text(
                                stringResource(R.string.desk_summary, running?.toString() ?: "—", pendingCount?.toString() ?: "—") +
                                    "  ·  " + stringResource(status),
                                fontSize = 13.sp,
                                color = colors.inkSecondary,
                            )
                            if (!picking && term.isEmpty()) DeskReviewSummary(snapshot?.reviews ?: DeskReviews())
                        }
                    }
                    val showAll = expanded == host.hostId
                    items(if (showAll) rows else rows.take(5), key = { host.hostId + "/" + it.target.sessionId }) { row ->
                        val session = row.projection
                        val group = groups.find { it.id == snapshot?.groups?.assignments?.get(session.id) }
                        val card = pending?.firstOrNull { it.sessionId == session.id }
                        val tags = listOfNotNull(
                            group?.name,
                            if (session.status.lowercase() in TaskNotificationTracker.ACTIVE_STATES)
                                stringResource(R.string.desk_running) else null,
                            card?.summary?.ifBlank { stringResource(R.string.desk_pending) },
                        )
                        Row(
                            Modifier.fillMaxWidth().clickable {
                                if (pool.hosts.index().resolveDeskHost(row.target)?.hostId == host.hostId) {
                                    onChoose(row)
                                }
                            }.padding(horizontal = 20.dp, vertical = 9.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            PocketRoleTile(roleKey = session.agent, size = 30.dp, nightMode = tokens.night)
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text(
                                    session.displayTitle.ifBlank { session.id },
                                    color = colors.inkPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    fontWeight = FontWeight.SemiBold, fontSize = 15.sp,
                                )
                                Text(
                                    tags.takeIf { it.isNotEmpty() }?.joinToString("  ·  ") ?: localizedPlatformName(session.agent),
                                    color = if (card != null) colors.warn else colors.inkSecondary,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 12.sp,
                                )
                            }
                            if (session.pinned) {
                                SessionPinIcon(colors.inkSecondary, size = 13.dp)
                            }
                        }
                    }
                    if (browse.loading) item {
                        Text(stringResource(R.string.desk_loading), Modifier.padding(horizontal = 16.dp), color = colors.inkSecondary)
                    } else if (browse.failure || (browse.page?.nextOffset != null && (showAll || rows.size <= 5))) {
                        item {
                            PocketButton(
                                stringResource(if (browse.failure) R.string.desk_retry_page else R.string.device_send_more),
                                { expanded = host.hostId; browse.trigger++ },
                                tone = PocketButtonTone.GHOST, compact = true,
                            )
                        }
                    } else if (term.isNotEmpty() && rows.isEmpty() && browse.page != null) item {
                        Text(stringResource(R.string.desk_no_matches), Modifier.padding(horizontal = 16.dp), color = colors.inkSecondary)
                    }
                    if (rows.size > 5) item {
                        PocketButton(
                            stringResource(if (showAll) R.string.desk_less else R.string.desk_more, rows.size),
                            { expanded = if (showAll) null else host.hostId },
                            tone = PocketButtonTone.GHOST,
                            compact = true,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DeskReviewSummary(reviews: DeskReviews) {
    val colors = LocalUiSkinTokens.current.colors
    @Composable
    fun label(list: DeskReviewList): String = when (list.status) {
        ReviewStatus.UNKNOWN -> "—"
        ReviewStatus.CURRENT -> list.count.toString()
        ReviewStatus.PARTIAL -> "${list.count}+"
        ReviewStatus.CACHED -> stringResource(R.string.desk_review_cached, requireNotNull(list.count))
        ReviewStatus.UNAVAILABLE -> stringResource(R.string.desk_review_unavailable)
        ReviewStatus.NOT_CONFIGURED -> stringResource(R.string.desk_review_not_configured)
    }
    val preview = listOfNotNull(reviews.issues.preview, reviews.ideas.preview)
    Text(
        stringResource(R.string.desk_review_summary, label(reviews.issues), label(reviews.ideas)),
        color = if (preview.isEmpty()) colors.inkSecondary else colors.warn,
        fontSize = 13.sp,
    )
    if (preview.isNotEmpty()) Text(
        preview.joinToString("  ·  "),
        color = colors.inkPrimary,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        fontSize = 13.sp,
    )
}
