package com.lumi.agentpocket

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import com.lumi.agentpocket.core.theme.PocketDialog
import com.lumi.agentpocket.core.theme.ProvideAppLanguageLocals
import java.time.Instant
import java.util.Locale
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

private enum class CollaborationScope {
    FOCUSED,
    CLUSTERS,
}

private data class DeduplicatedLink(
    val peer: TopologyNode,
    val primaryKind: String,
    val taskRef: String,
    val edgeCount: Int,
    val latestEpochMs: Long,
    val peerHasMoreLinks: Boolean,
)

private data class CollaborationCluster(
    val hub: TopologyNode,
    val links: List<DeduplicatedLink>,
    val runningCount: Int,
    val latestEpochMs: Long,
)

private val ACTIVE_NODE_STATES = setOf("running", "streaming", "thinking", "working", "busy", "active")
private const val DEFAULT_VISIBLE_LINKS = 6
private const val DEFAULT_VISIBLE_CLUSTERS = 5
private const val DEFAULT_VISIBLE_CLUSTER_MEMBERS = 4

@Composable
internal fun SessionTopologyModal(
    visible: Boolean,
    focusSessionId: String?,
    sessions: List<PocketModels.SessionItem>,
    store: PocketStore,
    night: Boolean,
    palette: String,
    isLandscapePad: Boolean,
    onSelectPrimary: (String) -> Unit,
    onSelectSecondarySplit: ((String) -> Unit)?,
    onDismiss: () -> Unit,
) {
    if (!visible) return

    val context = LocalContext.current
    val provider = LocalUiSurfaceProvider.current
    val sheetTokens = rememberUiSkinTokens(night, palette)
    val tokens = sheetTokens

    var activeFocusId by remember(focusSessionId) {
        mutableStateOf(focusSessionId?.trim()?.takeIf { it.isNotEmpty() })
    }
    val focusHistory = remember(focusSessionId) { mutableStateListOf<String>() }
    var scope by remember(focusSessionId) {
        mutableStateOf(
            if (focusSessionId.isNullOrBlank()) CollaborationScope.CLUSTERS else CollaborationScope.FOCUSED
        )
    }
    var includeSubagents by remember(focusSessionId) { mutableStateOf(false) }
    var refreshNonce by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var graph by remember { mutableStateOf(SessionTopologyGraph()) }

    val queryFocusId = if (scope == CollaborationScope.FOCUSED) activeFocusId else null

    LaunchedEffect(visible, queryFocusId, includeSubagents, refreshNonce, sessions.size) {
        loading = true
        graph = fetchSessionTopology(
            context = context,
            store = store,
            focusSessionId = queryFocusId,
            sessions = sessions,
            includeSubagents = includeSubagents,
        )
        loading = false
    }

    val nodeById = remember(graph.nodes) { graph.nodes.associateBy { it.sessionId } }
    val degreeById = remember(graph.edges) {
        val map = HashMap<String, Int>()
        graph.edges.forEach { edge ->
            if (edge.fromSessionId != edge.toSessionId) {
                map[edge.fromSessionId] = (map[edge.fromSessionId] ?: 0) + 1
                map[edge.toSessionId] = (map[edge.toSessionId] ?: 0) + 1
            }
        }
        map
    }

    val focusNode = remember(activeFocusId, nodeById) {
        activeFocusId?.let { nodeById[it] }
    }
    val upstreamLinks = remember(activeFocusId, graph.edges, nodeById, degreeById) {
        val fid = activeFocusId ?: return@remember emptyList()
        buildDeduplicatedLinks(
            edges = graph.edges.filter { it.toSessionId == fid && it.fromSessionId != fid },
            peerSelector = { it.fromSessionId },
            nodeById = nodeById,
            degreeById = degreeById,
        )
    }
    val downstreamLinks = remember(activeFocusId, graph.edges, nodeById, degreeById) {
        val fid = activeFocusId ?: return@remember emptyList()
        buildDeduplicatedLinks(
            edges = graph.edges.filter { it.fromSessionId == fid && it.toSessionId != fid },
            peerSelector = { it.toSessionId },
            nodeById = nodeById,
            degreeById = degreeById,
        )
    }
    val clusters = remember(graph.nodes, graph.edges, nodeById, degreeById) {
        buildCollaborationClusters(
            nodes = graph.nodes,
            edges = graph.edges,
            nodeById = nodeById,
            degreeById = degreeById,
        )
    }

    val drillInto: (String) -> Unit = { targetId ->
        if (targetId != activeFocusId) {
            activeFocusId?.let { current ->
                if (focusHistory.lastOrNull() != current) focusHistory.add(current)
            }
            activeFocusId = targetId
            scope = CollaborationScope.FOCUSED
        }
    }

    val summaryText = if (scope == CollaborationScope.FOCUSED) {
        stringResource(R.string.topology_link_count_summary, upstreamLinks.size + downstreamLinks.size)
    } else {
        stringResource(R.string.topology_cluster_count_summary, clusters.size)
    }

    PocketDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        ProvideAppLanguageLocals {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = if (night) 0.56f else 0.30f))
                    .clickable(onClick = onDismiss),
                contentAlignment = Alignment.Center,
            ) {
                val containerShape = if (isLandscapePad) tokens.shapes.dialog else RectangleShape
                val containerMod = with(provider) {
                    if (isLandscapePad) {
                        Modifier
                            .fillMaxWidth(0.76f)
                            .widthIn(max = 860.dp)
                            .fillMaxHeight(0.84f)
                            .dialogBackdropSurface(tokens = tokens, shape = containerShape, hasWindowBlur = false)
                    } else {
                        Modifier
                            .fillMaxSize()
                            .dialogBackdropSurface(tokens = tokens, shape = containerShape, hasWindowBlur = false)
                            .statusBarsPadding()
                            .navigationBarsPadding()
                    }
                }

                Column(
                    modifier = containerMod.clickable(enabled = false, onClick = {}),
                ) {
                    // Header
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        PadTopologyGraphGlyph(tint = tokens.colors.accent, size = 18.dp)
                        Text(
                            text = stringResource(R.string.topology_title),
                            color = tokens.colors.inkPrimary,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = tokens.typography.titleFont,
                            maxLines = 1,
                        )
                        val sourceColor = if (graph.fromServer) tokens.colors.live else tokens.colors.inkSecondary
                        Box(
                            modifier = Modifier
                                .clip(tokens.shapes.badge)
                                .background(sourceColor.copy(alpha = if (night) 0.16f else 0.10f))
                                .padding(horizontal = 7.dp, vertical = 2.dp),
                        ) {
                            Text(
                                text = stringResource(
                                    if (graph.fromServer) R.string.topology_source_server else R.string.topology_source_local
                                ),
                                color = sourceColor,
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                fontFamily = tokens.typography.metaFont,
                            )
                        }
                        Spacer(Modifier.weight(1f))
                        TopologyHeaderIconButton(
                            desc = stringResource(R.string.topology_refresh),
                            tokens = tokens,
                            onClick = { refreshNonce += 1 },
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = null,
                                tint = tokens.colors.inkPrimary,
                                modifier = Modifier.size(17.dp),
                            )
                        }
                        TopologyHeaderIconButton(
                            desc = stringResource(R.string.topology_close),
                            tokens = tokens,
                            onClick = onDismiss,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = null,
                                tint = tokens.colors.inkPrimary,
                                modifier = Modifier.size(17.dp),
                            )
                        }
                    }

                    // Slim Filter Bar (no visual noise)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (!activeFocusId.isNullOrBlank()) {
                            TopologyTabPill(
                                label = stringResource(R.string.topology_scope_focused),
                                selected = scope == CollaborationScope.FOCUSED,
                                tokens = tokens,
                                onClick = { scope = CollaborationScope.FOCUSED },
                            )
                        }
                        TopologyTabPill(
                            label = stringResource(R.string.topology_clusters_tab),
                            selected = scope == CollaborationScope.CLUSTERS,
                            tokens = tokens,
                            onClick = { scope = CollaborationScope.CLUSTERS },
                        )
                        TopologyTabPill(
                            label = stringResource(R.string.topology_toggle_subagents),
                            selected = includeSubagents,
                            tokens = tokens,
                            onClick = { includeSubagents = !includeSubagents },
                        )
                        Spacer(Modifier.weight(1f))
                        Text(
                            text = summaryText,
                            color = tokens.colors.inkSecondary,
                            fontSize = 11.5.sp,
                            fontFamily = tokens.typography.metaFont,
                            maxLines = 1,
                        )
                    }

                    provider.ChromeDivider(tokens)

                    // Body
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                    ) {
                        when {
                            loading && graph.nodes.isEmpty() -> {
                                Column(
                                    modifier = Modifier.align(Alignment.Center),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(24.dp),
                                        strokeWidth = 2.dp,
                                        color = tokens.colors.accent,
                                    )
                                    Text(
                                        text = stringResource(R.string.topology_loading),
                                        color = tokens.colors.inkSecondary,
                                        fontSize = 13.sp,
                                    )
                                }
                            }
                            scope == CollaborationScope.FOCUSED && focusNode != null -> {
                                FocusedCollaborationBody(
                                    focusNode = focusNode,
                                    upstreamLinks = upstreamLinks,
                                    downstreamLinks = downstreamLinks,
                                    canGoBack = focusHistory.isNotEmpty(),
                                    tokens = tokens,
                                    sheetTokens = sheetTokens,
                                    onBackFocus = {
                                        if (focusHistory.isNotEmpty()) {
                                            activeFocusId = focusHistory.removeAt(focusHistory.lastIndex)
                                        }
                                    },
                                    onSwitchToClusters = { scope = CollaborationScope.CLUSTERS },
                                    onDrillInto = drillInto,
                                    onSelectPrimary = onSelectPrimary,
                                    onSelectSecondarySplit = onSelectSecondarySplit,
                                )
                            }
                            else -> {
                                ClustersCollaborationBody(
                                    clusters = clusters,
                                    tokens = tokens,
                                    sheetTokens = sheetTokens,
                                    onDrillInto = drillInto,
                                    onSelectPrimary = onSelectPrimary,
                                    onSelectSecondarySplit = onSelectSecondarySplit,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FocusedCollaborationBody(
    focusNode: TopologyNode,
    upstreamLinks: List<DeduplicatedLink>,
    downstreamLinks: List<DeduplicatedLink>,
    canGoBack: Boolean,
    tokens: UiSkinTokens,
    sheetTokens: UiSkinTokens,
    onBackFocus: () -> Unit,
    onSwitchToClusters: () -> Unit,
    onDrillInto: (String) -> Unit,
    onSelectPrimary: (String) -> Unit,
    onSelectSecondarySplit: ((String) -> Unit)?,
) {
    var showAllUpstream by remember(focusNode.sessionId) { mutableStateOf(false) }
    var showAllDownstream by remember(focusNode.sessionId) { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (canGoBack) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                modifier = Modifier
                    .clip(tokens.shapes.chip)
                    .clickable(role = Role.Button, onClick = onBackFocus)
                    .padding(horizontal = 6.dp, vertical = 4.dp),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = null,
                    tint = tokens.colors.accent,
                    modifier = Modifier.size(15.dp),
                )
                Text(
                    text = stringResource(R.string.topology_back_prev_focus),
                    color = tokens.colors.accent,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = tokens.typography.metaFont,
                )
            }
        }

        // 1. Upstream Sources (only shown when non-empty)
        if (upstreamLinks.isNotEmpty()) {
            SectionTitleLabel(
                text = stringResource(R.string.topology_section_upstream, upstreamLinks.size),
                tokens = tokens,
            )
            val shown = if (showAllUpstream) upstreamLinks else upstreamLinks.take(DEFAULT_VISIBLE_LINKS)
            shown.forEach { link ->
                CollaborationPeerRow(
                    link = link,
                    directionPrefix = "\u2190",
                    tokens = tokens,
                    sheetTokens = sheetTokens,
                    onDrillInto = if (link.peerHasMoreLinks) ({ onDrillInto(link.peer.sessionId) }) else null,
                    onOpenPrimary = { onSelectPrimary(link.peer.sessionId) },
                    onOpenSplit = onSelectSecondarySplit?.let { split -> { split(link.peer.sessionId) } },
                )
            }
            if (upstreamLinks.size > DEFAULT_VISIBLE_LINKS) {
                ExpandCollapseToggleRow(
                    expanded = showAllUpstream,
                    hiddenCount = upstreamLinks.size - DEFAULT_VISIBLE_LINKS,
                    tokens = tokens,
                    onToggle = { showAllUpstream = !showAllUpstream },
                )
            }
        }

        // 2. Focused Session Anchor Card
        SectionTitleLabel(
            text = stringResource(R.string.topology_section_focus),
            tokens = tokens,
        )
        FocusAnchorCard(
            node = focusNode,
            upstreamCount = upstreamLinks.size,
            downstreamCount = downstreamLinks.size,
            tokens = tokens,
            sheetTokens = sheetTokens,
            onOpenPrimary = { onSelectPrimary(focusNode.sessionId) },
            onOpenSplit = onSelectSecondarySplit?.let { split -> { split(focusNode.sessionId) } },
        )

        // 3. Downstream Collaborators (only shown when non-empty)
        if (downstreamLinks.isNotEmpty()) {
            SectionTitleLabel(
                text = stringResource(R.string.topology_section_downstream, downstreamLinks.size),
                tokens = tokens,
            )
            val shown = if (showAllDownstream) downstreamLinks else downstreamLinks.take(DEFAULT_VISIBLE_LINKS)
            shown.forEach { link ->
                CollaborationPeerRow(
                    link = link,
                    directionPrefix = "\u2192",
                    tokens = tokens,
                    sheetTokens = sheetTokens,
                    onDrillInto = if (link.peerHasMoreLinks) ({ onDrillInto(link.peer.sessionId) }) else null,
                    onOpenPrimary = { onSelectPrimary(link.peer.sessionId) },
                    onOpenSplit = onSelectSecondarySplit?.let { split -> { split(link.peer.sessionId) } },
                )
            }
            if (downstreamLinks.size > DEFAULT_VISIBLE_LINKS) {
                ExpandCollapseToggleRow(
                    expanded = showAllDownstream,
                    hiddenCount = downstreamLinks.size - DEFAULT_VISIBLE_LINKS,
                    tokens = tokens,
                    onToggle = { showAllDownstream = !showAllDownstream },
                )
            }
        }

        // Empty relation state
        if (upstreamLinks.isEmpty() && downstreamLinks.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(tokens.shapes.card)
                    .background(tokens.colors.insetBg)
                    .padding(horizontal = 16.dp, vertical = 18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = stringResource(R.string.topology_focus_empty),
                    color = tokens.colors.inkSecondary,
                    fontSize = 13.sp,
                )
                TopologyActionChip(
                    label = stringResource(R.string.topology_clusters_tab),
                    primary = true,
                    tokens = tokens,
                    onClick = onSwitchToClusters,
                )
            }
        }
    }
}

@Composable
private fun ClustersCollaborationBody(
    clusters: List<CollaborationCluster>,
    tokens: UiSkinTokens,
    sheetTokens: UiSkinTokens,
    onDrillInto: (String) -> Unit,
    onSelectPrimary: (String) -> Unit,
    onSelectSecondarySplit: ((String) -> Unit)?,
) {
    if (clusters.isEmpty()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(28.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = stringResource(R.string.topology_clusters_empty),
                color = tokens.colors.inkSecondary,
                fontSize = 13.5.sp,
            )
        }
        return
    }

    var showAllClusters by remember { mutableStateOf(false) }
    val visibleClusters = if (showAllClusters) clusters else clusters.take(DEFAULT_VISIBLE_CLUSTERS)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        visibleClusters.forEach { cluster ->
            ClusterCard(
                cluster = cluster,
                tokens = tokens,
                sheetTokens = sheetTokens,
                onDrillInto = onDrillInto,
                onSelectPrimary = onSelectPrimary,
                onSelectSecondarySplit = onSelectSecondarySplit,
            )
        }
        if (clusters.size > DEFAULT_VISIBLE_CLUSTERS) {
            ExpandCollapseToggleRow(
                expanded = showAllClusters,
                hiddenCount = clusters.size - DEFAULT_VISIBLE_CLUSTERS,
                tokens = tokens,
                onToggle = { showAllClusters = !showAllClusters },
            )
        }
    }
}

@Composable
private fun ClusterCard(
    cluster: CollaborationCluster,
    tokens: UiSkinTokens,
    sheetTokens: UiSkinTokens,
    onDrillInto: (String) -> Unit,
    onSelectPrimary: (String) -> Unit,
    onSelectSecondarySplit: ((String) -> Unit)?,
) {
    var expandedMembers by remember(cluster.hub.sessionId) { mutableStateOf(false) }
    val hubStatusColor = topologyStatusColor(cluster.hub.status, tokens)
    val hubStatusText = topologyStatusLabel(cluster.hub.status)
    val shownLinks = if (expandedMembers) cluster.links else cluster.links.take(DEFAULT_VISIBLE_CLUSTER_MEMBERS)

    val provider = LocalUiSurfaceProvider.current
    val cardMod = with(provider) {
        Modifier
            .fillMaxWidth()
            .cardSurface(
                tokens = tokens,
                elevated = false,
                accentEdge = if (cluster.runningCount > 0) tokens.colors.live else null,
            )
            .padding(12.dp)
    }

    Column(
        modifier = cardMod,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // Hub Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            PocketRoleTile(roleKey = cluster.hub.agent, size = 24.dp, nightMode = tokens.night)
            Column(
                modifier = Modifier
                    .weight(1f)
                    .clickable(role = Role.Button) { onDrillInto(cluster.hub.sessionId) },
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = cluster.hub.title.ifBlank { cluster.hub.sessionId },
                    color = tokens.colors.inkPrimary,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = tokens.typography.titleFont,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(hubStatusColor),
                    )
                    Text(
                        text = hubStatusText,
                        color = if (isNodeRunning(cluster.hub.status)) hubStatusColor else tokens.colors.inkSecondary,
                        fontSize = 11.sp,
                        fontFamily = tokens.typography.metaFont,
                    )
                    Text(
                        text = stringResource(R.string.topology_cluster_member_count, cluster.links.size),
                        color = tokens.colors.inkSecondary,
                        fontSize = 11.sp,
                        fontFamily = tokens.typography.metaFont,
                    )
                    val relTime = rememberRelativeEpochLabel(cluster.latestEpochMs)
                    if (relTime.isNotEmpty()) {
                        Text(
                            text = "· $relTime",
                            color = tokens.colors.inkSecondary,
                            fontSize = 11.sp,
                            fontFamily = tokens.typography.metaFont,
                        )
                    }
                }
            }
            if (onSelectSecondarySplit != null) {
                TopologyActionChip(
                    label = stringResource(R.string.topology_action_split_short),
                    primary = false,
                    tokens = tokens,
                    onClick = { onSelectSecondarySplit(cluster.hub.sessionId) },
                )
            }
            TopologyActionChip(
                label = stringResource(R.string.topology_action_enter_short),
                primary = true,
                tokens = tokens,
                onClick = { onSelectPrimary(cluster.hub.sessionId) },
            )
        }

        HorizontalDivider(thickness = 0.5.dp, color = sheetTokens.colors.divider.copy(alpha = 0.7f))

        // Indented linked members
        shownLinks.forEach { link ->
            val peerStatusColor = topologyStatusColor(link.peer.status, tokens)
            val edgeLabel = topologyEdgeKindLabel(link.primaryKind)
            val edgeTint = topologyEdgeKindColor(link.primaryKind, tokens)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 10.dp)
                    .clip(tokens.shapes.chip)
                    .clickable(role = Role.Button) { onSelectPrimary(link.peer.sessionId) }
                    .padding(horizontal = 6.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                Text(
                    text = "\u21B3",
                    color = tokens.colors.inkSecondary.copy(alpha = 0.65f),
                    fontSize = 12.sp,
                )
                Box(
                    modifier = Modifier
                        .clip(tokens.shapes.badge)
                        .background(edgeTint.copy(alpha = if (tokens.night) 0.20f else 0.12f))
                        .padding(horizontal = 6.dp, vertical = 1.dp),
                ) {
                    Text(
                        text = if (link.edgeCount > 1) "$edgeLabel ×${link.edgeCount}" else edgeLabel,
                        color = edgeTint,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = tokens.typography.metaFont,
                        maxLines = 1,
                    )
                }
                PocketRoleTile(roleKey = link.peer.agent, size = 16.dp, nightMode = tokens.night)
                Text(
                    text = link.peer.title.ifBlank { link.peer.sessionId },
                    color = tokens.colors.inkPrimary,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Box(
                    modifier = Modifier
                        .size(5.5.dp)
                        .clip(CircleShape)
                        .background(peerStatusColor),
                )
                if (link.peerHasMoreLinks) {
                    Text(
                        text = stringResource(R.string.topology_drill_down),
                        color = tokens.colors.accent,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = tokens.typography.metaFont,
                        modifier = Modifier
                            .clip(tokens.shapes.badge)
                            .clickable(role = Role.Button) { onDrillInto(link.peer.sessionId) }
                            .padding(horizontal = 5.dp, vertical = 2.dp),
                    )
                }
                if (onSelectSecondarySplit != null) {
                    Text(
                        text = stringResource(R.string.topology_action_split_short),
                        color = tokens.colors.inkSecondary,
                        fontSize = 11.sp,
                        fontFamily = tokens.typography.metaFont,
                        modifier = Modifier
                            .clip(tokens.shapes.badge)
                            .clickable(role = Role.Button) { onSelectSecondarySplit(link.peer.sessionId) }
                            .padding(horizontal = 5.dp, vertical = 2.dp),
                    )
                }
            }
        }

        if (cluster.links.size > DEFAULT_VISIBLE_CLUSTER_MEMBERS) {
            ExpandCollapseToggleRow(
                expanded = expandedMembers,
                hiddenCount = cluster.links.size - DEFAULT_VISIBLE_CLUSTER_MEMBERS,
                tokens = tokens,
                onToggle = { expandedMembers = !expandedMembers },
            )
        }
    }
}

@Composable
private fun FocusAnchorCard(
    node: TopologyNode,
    upstreamCount: Int,
    downstreamCount: Int,
    tokens: UiSkinTokens,
    sheetTokens: UiSkinTokens,
    onOpenPrimary: () -> Unit,
    onOpenSplit: (() -> Unit)?,
) {
    val provider = LocalUiSurfaceProvider.current
    val statusColor = topologyStatusColor(node.status, tokens)
    val statusLabel = topologyStatusLabel(node.status)
    val anchorMod = with(provider) {
        Modifier
            .fillMaxWidth()
            .cardSurfaceWithNote(
                tokens = tokens,
                elevated = false,
                accentEdge = tokens.colors.accent,
                shape = tokens.shapes.card,
                note = true,
            )
            .padding(horizontal = 12.dp, vertical = 10.dp)
    }
    Row(
        modifier = anchorMod,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        PocketRoleTile(roleKey = node.agent, size = 24.dp, nightMode = tokens.night)
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = node.title.ifBlank { node.sessionId },
                color = tokens.colors.inkPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = tokens.typography.titleFont,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(statusColor),
                )
                Text(
                    text = statusLabel,
                    color = if (isNodeRunning(node.status)) statusColor else tokens.colors.inkSecondary,
                    fontSize = 11.sp,
                    fontFamily = tokens.typography.metaFont,
                )
                Text(
                    text = stringResource(R.string.topology_focus_direction_summary, upstreamCount, downstreamCount),
                    color = tokens.colors.inkSecondary,
                    fontSize = 11.sp,
                    fontFamily = tokens.typography.metaFont,
                )
            }
        }
        if (onOpenSplit != null) {
            TopologyActionChip(
                label = stringResource(R.string.topology_action_split_short),
                primary = false,
                tokens = tokens,
                onClick = onOpenSplit,
            )
        }
        TopologyActionChip(
            label = stringResource(R.string.topology_action_enter_short),
            primary = true,
            tokens = tokens,
            onClick = onOpenPrimary,
        )
    }
}

@Composable
private fun CollaborationPeerRow(
    link: DeduplicatedLink,
    directionPrefix: String,
    tokens: UiSkinTokens,
    sheetTokens: UiSkinTokens,
    onDrillInto: (() -> Unit)?,
    onOpenPrimary: () -> Unit,
    onOpenSplit: (() -> Unit)?,
) {
    val peer = link.peer
    val statusColor = topologyStatusColor(peer.status, tokens)
    val statusLabel = topologyStatusLabel(peer.status)
    val edgeLabel = topologyEdgeKindLabel(link.primaryKind)
    val edgeTint = topologyEdgeKindColor(link.primaryKind, tokens)
    val relTime = rememberRelativeEpochLabel(link.latestEpochMs)

    val provider = LocalUiSurfaceProvider.current
    val rowMod = with(provider) {
        Modifier
            .fillMaxWidth()
            .cardSurface(tokens = tokens)
            .clickable(role = Role.Button, onClick = onOpenPrimary)
            .padding(horizontal = 12.dp, vertical = 10.dp)
    }

    Row(
        modifier = rowMod,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        PocketRoleTile(roleKey = peer.agent, size = 22.dp, nightMode = tokens.night)
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = peer.title.ifBlank { peer.sessionId },
                color = tokens.colors.inkPrimary,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = tokens.typography.titleFont,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    modifier = Modifier
                        .clip(tokens.shapes.badge)
                        .background(edgeTint.copy(alpha = if (tokens.night) 0.20f else 0.12f))
                        .padding(horizontal = 6.dp, vertical = 1.dp),
                ) {
                    Text(
                        text = buildString {
                            append(directionPrefix)
                            append(' ')
                            append(edgeLabel)
                            if (link.edgeCount > 1) append(" ×${link.edgeCount}")
                        },
                        color = edgeTint,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = tokens.typography.metaFont,
                        maxLines = 1,
                    )
                }
                Box(
                    modifier = Modifier
                        .size(5.5.dp)
                        .clip(CircleShape)
                        .background(statusColor),
                )
                Text(
                    text = statusLabel,
                    color = if (isNodeRunning(peer.status)) statusColor else tokens.colors.inkSecondary,
                    fontSize = 11.sp,
                    fontFamily = tokens.typography.metaFont,
                    maxLines = 1,
                )
                if (link.taskRef.isNotBlank()) {
                    Text(
                        text = "· ${link.taskRef}",
                        color = tokens.colors.inkSecondary,
                        fontSize = 11.sp,
                        fontFamily = tokens.typography.metaFont,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                }
                if (relTime.isNotEmpty()) {
                    Text(
                        text = "· $relTime",
                        color = tokens.colors.inkSecondary,
                        fontSize = 11.sp,
                        fontFamily = tokens.typography.metaFont,
                        maxLines = 1,
                    )
                }
            }
        }
        if (onDrillInto != null) {
            TopologyActionChip(
                label = stringResource(R.string.topology_drill_down),
                primary = false,
                tokens = tokens,
                onClick = onDrillInto,
            )
        }
        if (onOpenSplit != null) {
            TopologyActionChip(
                label = stringResource(R.string.topology_action_split_short),
                primary = false,
                tokens = tokens,
                onClick = onOpenSplit,
            )
        }
        TopologyActionChip(
            label = stringResource(R.string.topology_action_enter_short),
            primary = true,
            tokens = tokens,
            onClick = onOpenPrimary,
        )
    }
}

@Composable
private fun SectionTitleLabel(
    text: String,
    tokens: UiSkinTokens,
) {
    Text(
        text = text,
        color = tokens.colors.inkSecondary,
        fontSize = 11.5.sp,
        fontWeight = FontWeight.SemiBold,
        fontFamily = tokens.typography.metaFont,
    )
}

@Composable
private fun ExpandCollapseToggleRow(
    expanded: Boolean,
    hiddenCount: Int,
    tokens: UiSkinTokens,
    onToggle: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(tokens.shapes.chip)
            .clickable(role = Role.Button, onClick = onToggle)
            .padding(vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = if (expanded) {
                stringResource(R.string.topology_collapse_more)
            } else {
                stringResource(R.string.topology_expand_more, hiddenCount)
            },
            color = tokens.colors.accent,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            fontFamily = tokens.typography.metaFont,
        )
    }
}

@Composable
private fun TopologyTabPill(
    label: String,
    selected: Boolean,
    tokens: UiSkinTokens,
    onClick: () -> Unit,
) {
    val provider = LocalUiSurfaceProvider.current
    val pillMod = with(provider) {
        Modifier
            .height(30.dp)
            .controlPillSurface(
                tokens = tokens,
                shape = tokens.shapes.chip,
                active = selected,
                tint = tokens.colors.accent,
            )
            .clickable(role = Role.Tab, onClick = onClick)
            .padding(horizontal = 11.dp)
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = pillMod,
    ) {
        Text(
            text = label,
            color = if (selected) (if (tokens.night && tokens.capabilities.floatingChrome) tokens.colors.onAccent else tokens.colors.accent) else tokens.colors.inkSecondary,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            fontFamily = tokens.typography.metaFont,
            maxLines = 1,
        )
    }
}

@Composable
private fun TopologyActionChip(
    label: String,
    primary: Boolean,
    tokens: UiSkinTokens,
    onClick: () -> Unit,
) {
    val provider = LocalUiSurfaceProvider.current
    val chipMod = with(provider) {
        if (primary) {
            Modifier
                .height(28.dp)
                .clip(tokens.shapes.chip)
                .background(tokens.colors.accent)
                .clickable(role = Role.Button, onClick = onClick)
                .padding(horizontal = 9.dp)
        } else {
            Modifier
                .height(28.dp)
                .controlPillSurface(
                    tokens = tokens,
                    shape = tokens.shapes.chip,
                    active = false,
                    tint = tokens.colors.accent,
                )
                .clickable(role = Role.Button, onClick = onClick)
                .padding(horizontal = 9.dp)
        }
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = chipMod,
    ) {
        Text(
            text = label,
            color = if (primary) tokens.colors.onAccent else tokens.colors.inkPrimary,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold,
            fontFamily = tokens.typography.metaFont,
            maxLines = 1,
        )
    }
}

@Composable
private fun TopologyHeaderIconButton(
    desc: String,
    tokens: UiSkinTokens,
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    val provider = LocalUiSurfaceProvider.current
    val btnMod = with(provider) {
        Modifier
            .size(32.dp)
            .clip(tokens.shapes.control)
            .toolbarButtonSurface(tokens = tokens, active = false)
            .semantics { contentDescription = desc }
            .clickable(role = Role.Button, onClick = onClick)
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = btnMod,
    ) {
        content()
    }
}

private fun buildDeduplicatedLinks(
    edges: List<SessionRelationEdge>,
    peerSelector: (SessionRelationEdge) -> String,
    nodeById: Map<String, TopologyNode>,
    degreeById: Map<String, Int>,
): List<DeduplicatedLink> {
    if (edges.isEmpty()) return emptyList()
    val grouped = LinkedHashMap<String, MutableList<SessionRelationEdge>>()
    edges.forEach { edge ->
        val peerId = peerSelector(edge)
        if (peerId in nodeById) {
            grouped.getOrPut(peerId) { ArrayList() }.add(edge)
        }
    }
    return grouped.mapNotNull { (peerId, peerEdges) ->
        val peer = nodeById[peerId] ?: return@mapNotNull null
        val strongest = peerEdges.maxWithOrNull(
            compareBy<SessionRelationEdge> { edgeKindPriority(it.kind) }
                .thenBy { parseIsoEpochMs(it.updatedAt.ifBlank { it.createdAt }) }
        ) ?: peerEdges.first()
        val latestMs = maxOf(
            peerEdges.maxOfOrNull { parseIsoEpochMs(it.updatedAt.ifBlank { it.createdAt }) } ?: 0L,
            parseIsoEpochMs(peer.updatedAt),
        )
        val cleanTaskRef = peerEdges.firstNotNullOfOrNull { edge ->
            edge.taskRef.trim().takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }
                ?: edge.label.trim().takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }
        }.orEmpty()
        DeduplicatedLink(
            peer = peer,
            primaryKind = strongest.kind,
            taskRef = cleanTaskRef,
            edgeCount = peerEdges.size,
            latestEpochMs = latestMs,
            peerHasMoreLinks = (degreeById[peerId] ?: 0) > 1,
        )
    }.sortedWith(
        compareByDescending<DeduplicatedLink> { isNodeRunning(it.peer.status) }
            .thenByDescending { isNodeWaiting(it.peer.status) }
            .thenByDescending { edgeKindPriority(it.primaryKind) }
            .thenByDescending { it.latestEpochMs }
    )
}

private fun buildCollaborationClusters(
    nodes: List<TopologyNode>,
    edges: List<SessionRelationEdge>,
    nodeById: Map<String, TopologyNode>,
    degreeById: Map<String, Int>,
): List<CollaborationCluster> {
    val validEdges = edges.filter {
        it.fromSessionId != it.toSessionId && it.fromSessionId in nodeById && it.toSessionId in nodeById
    }
    if (validEdges.isEmpty()) return emptyList()

    // Group edges by outgoing coordinator/sender first so real dispatch hubs naturally form clusters
    val outgoingByFrom = validEdges.groupBy { it.fromSessionId }
    val clusters = ArrayList<CollaborationCluster>()
    outgoingByFrom.forEach { (hubId, hubEdges) ->
        val hub = nodeById[hubId] ?: return@forEach
        val links = buildDeduplicatedLinks(
            edges = hubEdges,
            peerSelector = { it.toSessionId },
            nodeById = nodeById,
            degreeById = degreeById,
        )
        if (links.isEmpty()) return@forEach
        val runningCount = (if (isNodeRunning(hub.status)) 1 else 0) + links.count { isNodeRunning(it.peer.status) }
        val latestMs = maxOf(
            parseIsoEpochMs(hub.updatedAt),
            links.maxOfOrNull { it.latestEpochMs } ?: 0L,
        )
        clusters.add(
            CollaborationCluster(
                hub = hub,
                links = links,
                runningCount = runningCount,
                latestEpochMs = latestMs,
            )
        )
    }

    return clusters.sortedWith(
        compareByDescending<CollaborationCluster> { it.runningCount > 0 }
            .thenByDescending { it.runningCount }
            .thenByDescending { it.links.size }
            .thenByDescending { it.latestEpochMs }
    )
}

private fun edgeKindPriority(kind: String): Int = when (kind.trim().lowercase(Locale.ROOT)) {
    "dispatch" -> 5
    "handoff" -> 4
    "receipt" -> 3
    "subagent" -> 2
    "reference" -> 1
    else -> 0
}

private fun isNodeRunning(status: String): Boolean =
    status.trim().lowercase(Locale.ROOT) in ACTIVE_NODE_STATES

private fun isNodeWaiting(status: String): Boolean =
    status.trim().lowercase(Locale.ROOT) == "waiting"

private fun topologyStatusColor(status: String, tokens: UiSkinTokens): Color = when {
    isNodeWaiting(status) -> tokens.colors.warn
    isNodeRunning(status) -> tokens.colors.live
    else -> tokens.colors.inkSecondary
}

@Composable
private fun topologyStatusLabel(status: String): String = when {
    isNodeWaiting(status) -> stringResource(R.string.topology_status_waiting)
    isNodeRunning(status) -> stringResource(R.string.topology_status_running)
    else -> stringResource(R.string.topology_status_idle)
}

@Composable
private fun topologyEdgeKindLabel(kind: String): String = when (kind.trim().lowercase(Locale.ROOT)) {
    "dispatch" -> stringResource(R.string.topology_edge_dispatch)
    "receipt" -> stringResource(R.string.topology_edge_receipt)
    "handoff" -> stringResource(R.string.topology_edge_handoff)
    "subagent" -> stringResource(R.string.topology_edge_subagent)
    else -> stringResource(R.string.topology_edge_reference)
}

private fun topologyEdgeKindColor(kind: String, tokens: UiSkinTokens): Color = when (kind.trim().lowercase(Locale.ROOT)) {
    "dispatch", "handoff" -> tokens.colors.accent
    "receipt" -> tokens.colors.live
    "reference" -> tokens.colors.warn
    else -> tokens.colors.inkSecondary
}

private fun parseIsoEpochMs(raw: String): Long {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return 0L
    trimmed.toLongOrNull()?.let { numeric ->
        return if (numeric > 1_000_000_000_000L) numeric else numeric * 1000L
    }
    return runCatching { Instant.parse(trimmed).toEpochMilli() }.getOrDefault(0L)
}

@Composable
private fun rememberRelativeEpochLabel(epochMs: Long): String {
    if (epochMs <= 0L) return ""
    val deltaSec = ((System.currentTimeMillis() - epochMs) / 1000L).coerceAtLeast(0L)
    return when {
        deltaSec < 60L -> stringResource(R.string.topology_time_just_now)
        deltaSec < 3600L -> stringResource(R.string.topology_time_minutes_ago, (deltaSec / 60L).toInt())
        deltaSec < 86400L -> stringResource(R.string.topology_time_hours_ago, (deltaSec / 3600L).toInt())
        else -> stringResource(R.string.topology_time_days_ago, (deltaSec / 86400L).toInt())
    }
}
