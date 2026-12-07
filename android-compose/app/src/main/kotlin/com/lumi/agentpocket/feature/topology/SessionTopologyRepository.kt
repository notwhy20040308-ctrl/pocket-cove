package com.lumi.agentpocket

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

private val TOPOLOGY_SESSION_ID_REGEX = Regex(
    pattern = """(?:session://)?((?:antigravity|codex|lumi|aistudio):[A-Za-z0-9_-]{6,})""",
    option = RegexOption.IGNORE_CASE,
)

private fun JSONObject.optCleanString(key: String): String =
    if (!has(key) || isNull(key)) "" else optString(key, "").trim()

private const val MAX_FALLBACK_PEER_SESSIONS = 6
private const val MAX_FALLBACK_PRIMARY_NODES = 14

/**
 * Fetches the session relation topology graph from `GET /api/agents/topology`, with automatic
 * graceful fallback to local synthesis ([buildLocalFallbackTopology]) whenever the gateway
 * endpoint is unavailable (e.g. HTTP 404 before gateway rollout), fails over network, or returns
 * no edges yet.
 */
internal suspend fun fetchSessionTopology(
    context: Context,
    store: PocketStore,
    focusSessionId: String?,
    sessions: List<PocketModels.SessionItem>,
    includeSubagents: Boolean = false,
): SessionTopologyGraph = withContext(Dispatchers.IO) {
    val cleanFocus = focusSessionId?.trim()?.takeIf { it.isNotEmpty() }
    val path = buildTopologyRequestPath(
        focusSessionId = cleanFocus,
        includeSubagents = includeSubagents,
    )
    val serverGraph = try {
        val json = PocketHttp.request(context.applicationContext, store, "GET", path, null)
        parseSessionTopologyJson(json, sessions)
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: Exception) {
        null
    }

    if (serverGraph != null && serverGraph.nodes.isNotEmpty() && serverGraph.edges.isNotEmpty()) {
        return@withContext serverGraph
    }

    val fallbackGraph = buildLocalFallbackTopology(
        focusSessionId = cleanFocus,
        sessions = sessions,
        includeSubagents = includeSubagents,
    )
    if (fallbackGraph.nodes.isEmpty() && serverGraph != null && serverGraph.nodes.isNotEmpty()) {
        return@withContext serverGraph.copy(fromServer = false)
    }
    fallbackGraph
}

internal fun buildTopologyRequestPath(
    focusSessionId: String?,
    includeSubagents: Boolean,
): String {
    val params = ArrayList<String>(2)
    val cleanFocus = focusSessionId?.trim().orEmpty()
    if (cleanFocus.isNotEmpty()) {
        params.add("focusSessionId=${Uri.encode(cleanFocus)}")
    }
    params.add("includeSubagents=${if (includeSubagents) "true" else "false"}")
    return "/api/agents/topology?${params.joinToString("&")}"
}

internal fun parseSessionTopologyJson(
    json: JSONObject,
    fallbackSessions: List<PocketModels.SessionItem> = emptyList(),
): SessionTopologyGraph {
    val version = json.optInt("version", 1)
    val generatedAt = json.optString("generatedAt", "").trim()
    val localById = LinkedHashMap<String, PocketModels.SessionItem>()
    for (item in fallbackSessions) {
        val id = item.id?.trim().orEmpty()
        if (id.isNotEmpty()) localById[id] = item
    }

    val nodesMap = LinkedHashMap<String, TopologyNode>()
    val rawNodes: JSONArray? = json.optJSONArray("nodes")
    if (rawNodes != null) {
        for (i in 0 until rawNodes.length()) {
            val obj = rawNodes.optJSONObject(i) ?: continue
            val sessionId = obj.optString("sessionId", "").trim()
            if (sessionId.isEmpty()) continue
            val localItem = localById[sessionId]
            val agent = obj.optString("agent", "").trim()
                .ifEmpty { localItem?.agent?.trim().orEmpty() }
                .ifEmpty { inferAgentFromSessionId(sessionId) }
            val title = obj.optString("title", "").trim()
                .ifEmpty { obj.optString("displayTitle", "").trim() }
                .ifEmpty { localItem?.displayTitle?.trim().orEmpty() }
                .ifEmpty { sessionId }
            val roleLabel = obj.optCleanString("roleLabel")
                .ifEmpty { localItem?.subagentRole?.trim().orEmpty() }
            val sessionKind = obj.optCleanString("sessionKind")
                .ifEmpty { localItem?.sessionKind?.trim().orEmpty() }
                .ifEmpty { "primary" }
            val status = normalizeTopologyStatus(
                obj.optCleanString("status")
                    .ifEmpty { localItem?.status?.trim().orEmpty() }
            )
            val projectId = obj.optCleanString("projectId")
                .ifEmpty { localItem?.projectId?.trim().orEmpty() }
            val subagentCount = obj.optInt("subagentCount", localItem?.subagentCount ?: 0)
                .coerceAtLeast(0)
            val activeSubagentCount = obj.optInt(
                "activeSubagentCount",
                localItem?.activeSubagentCount ?: 0
            ).coerceAtLeast(0)
            val contextPct = if (obj.has("contextPct") && !obj.isNull("contextPct")) {
                obj.optInt("contextPct").coerceIn(0, 100)
            } else {
                extractContextPct(localItem)
            }
            val updatedAt = obj.optCleanString("updatedAt")
                .ifEmpty { localItem?.updatedAt?.trim().orEmpty() }

            nodesMap[sessionId] = TopologyNode(
                sessionId = sessionId,
                agent = agent,
                title = title,
                roleLabel = roleLabel,
                sessionKind = sessionKind,
                status = status,
                projectId = projectId,
                subagentCount = maxOf(subagentCount, activeSubagentCount),
                activeSubagentCount = activeSubagentCount,
                contextPct = contextPct,
                updatedAt = updatedAt,
            )
        }
    }

    val edges = ArrayList<SessionRelationEdge>()
    val seenEdges = HashSet<String>()
    val rawEdges: JSONArray? = json.optJSONArray("edges")
    if (rawEdges != null) {
        for (i in 0 until rawEdges.length()) {
            val obj = rawEdges.optJSONObject(i) ?: continue
            val fromId = obj.optCleanString("fromSessionId")
            val toId = obj.optCleanString("toSessionId")
            if (fromId.isEmpty() || toId.isEmpty() || fromId == toId) continue
            val kind = normalizeTopologyEdgeKind(obj.optCleanString("kind").ifEmpty { "reference" })
            val dedupKey = "$fromId->$toId:$kind"
            if (!seenEdges.add(dedupKey)) continue

            val id = obj.optCleanString("id").ifEmpty { "rel:$dedupKey" }
            val source = obj.optCleanString("source").ifEmpty { "message_link" }
            val taskRef = obj.optCleanString("taskRef")
            val messageRef = obj.optCleanString("messageRef")
            val label = obj.optCleanString("label")
            val status = obj.optCleanString("status").ifEmpty { "active" }
            val createdAt = obj.optCleanString("createdAt")
            val updatedAt = obj.optCleanString("updatedAt")

            edges.add(
                SessionRelationEdge(
                    id = id,
                    fromSessionId = fromId,
                    toSessionId = toId,
                    kind = kind,
                    source = source,
                    taskRef = taskRef,
                    messageRef = messageRef,
                    label = label,
                    status = status,
                    createdAt = createdAt,
                    updatedAt = updatedAt,
                )
            )

            // Backfill any edge endpoint missing from server node list.
            if (fromId !in nodesMap) {
                nodesMap[fromId] = localById[fromId]?.let { toTopologyNode(it, 0, 0) }
                    ?: syntheticTopologyNode(fromId)
            }
            if (toId !in nodesMap) {
                nodesMap[toId] = localById[toId]?.let { toTopologyNode(it, 0, 0) }
                    ?: syntheticTopologyNode(toId)
            }
        }
    }

    return SessionTopologyGraph(
        version = version,
        generatedAt = generatedAt,
        nodes = nodesMap.values.toList(),
        edges = edges,
        fromServer = true,
    )
}

/**
 * Synthesizes a local session topology graph from already-loaded [PocketModels.SessionItem] rows:
 * 1. `parentSessionId` -> `subagent` edges (folded into parent badges when `includeSubagents == false`).
 * 2. Regex extraction of standard session IDs (`antigravity|codex|lumi|aistudio:...`) from
 *    session previews/titles/goals/headlines -> `dispatch` / `receipt` / `handoff` / `reference`.
 * 3. Shared `projectId` peer grouping around `focusSessionId` (or across active primary sessions).
 */
internal fun buildLocalFallbackTopology(
    focusSessionId: String?,
    sessions: List<PocketModels.SessionItem>,
    includeSubagents: Boolean = false,
): SessionTopologyGraph {
    val cleanFocus = focusSessionId?.trim()?.takeIf { it.isNotEmpty() }
    val allById = LinkedHashMap<String, PocketModels.SessionItem>()
    val nonArchived = ArrayList<PocketModels.SessionItem>(sessions.size)

    for (item in sessions) {
        val id = item.id?.trim().orEmpty()
        if (id.isEmpty()) continue
        allById[id] = item
        val archived = item.raw?.optBoolean("archived", false) == true
        if (!archived || id == cleanFocus) {
            nonArchived.add(item)
        }
    }

    if (nonArchived.isEmpty()) {
        return SessionTopologyGraph(version = 1, fromServer = false)
    }

    // Aggregate child subagent counts per parent session.
    val childrenByParent = LinkedHashMap<String, MutableList<PocketModels.SessionItem>>()
    for (item in nonArchived) {
        val parentId = item.parentSessionId?.trim().orEmpty()
        val itemId = item.id?.trim().orEmpty()
        if (parentId.isNotEmpty() && parentId != itemId) {
            childrenByParent.getOrPut(parentId) { ArrayList() }.add(item)
        }
    }

    fun isSubagentItem(item: PocketModels.SessionItem): Boolean {
        val kind = item.sessionKind?.trim()?.lowercase(Locale.ROOT).orEmpty()
        return kind == "subagent" || !item.parentSessionId.isNullOrBlank()
    }

    fun subagentCountsFor(item: PocketModels.SessionItem): Pair<Int, Int> {
        val id = item.id?.trim().orEmpty()
        val children = childrenByParent[id].orEmpty()
        val activeFromChildren = children.count { isLiveSessionStatus(it.status) }
        val activeCount = maxOf(item.activeSubagentCount.coerceAtLeast(0), activeFromChildren)
        val totalCount = maxOf(item.subagentCount.coerceAtLeast(0), children.size, activeCount)
        return totalCount to activeCount
    }

    val sortedPrimary = nonArchived
        .filter { !isSubagentItem(it) }
        .sortedWith(
            compareByDescending<PocketModels.SessionItem> { it.id == cleanFocus }
                .thenByDescending { statusPriority(it.status) }
                .thenByDescending { it.timestampMs }
        )

    val edges = ArrayList<SessionRelationEdge>()
    val seenEdges = HashSet<String>()
    val includedNodeIds = LinkedHashSet<String>()

    fun addEdge(
        fromId: String,
        toId: String,
        kind: String,
        source: String,
        taskRef: String = "",
        label: String = "",
        status: String = "active",
    ) {
        if (fromId.isBlank() || toId.isBlank() || fromId == toId) return
        val normalizedKind = normalizeTopologyEdgeKind(kind)
        val dedupKey = "$fromId->$toId:$normalizedKind"
        if (!seenEdges.add(dedupKey)) return
        edges.add(
            SessionRelationEdge(
                id = "local:$dedupKey",
                fromSessionId = fromId,
                toSessionId = toId,
                kind = normalizedKind,
                source = source,
                taskRef = taskRef,
                label = label,
                status = status,
            )
        )
        includedNodeIds.add(fromId)
        includedNodeIds.add(toId)
    }

    val focusItem = cleanFocus?.let { allById[it] }
    if (cleanFocus != null && focusItem != null) {
        includedNodeIds.add(cleanFocus)
        // If focus itself is a subagent, always include its parent relationship.
        val focusParentId = focusItem.parentSessionId?.trim().orEmpty()
        if (focusParentId.isNotEmpty() && focusParentId != cleanFocus) {
            addEdge(
                fromId = focusParentId,
                toId = cleanFocus,
                kind = "subagent",
                source = "family",
                label = focusItem.subagentRole?.trim().orEmpty()
                    .ifEmpty { focusItem.subagentNickname?.trim().orEmpty() },
                status = edgeStatusFromSessionStatus(focusItem.status),
            )
        }
    }

    // Candidate pool for regex & subagent link extraction.
    val primaryCandidates: List<PocketModels.SessionItem> = if (focusItem != null) {
        val focusProjectId = focusItem.projectId?.trim().orEmpty()
        val focusRootId = focusItem.parentSessionId?.trim()?.takeIf { it.isNotEmpty() } ?: focusItem.id.orEmpty()
        val selected = LinkedHashMap<String, PocketModels.SessionItem>()
        allById[focusRootId]?.let { selected[focusRootId] = it }
        selected[focusItem.id.orEmpty()] = focusItem
        for (item in sortedPrimary) {
            val id = item.id?.trim().orEmpty()
            if (id.isEmpty() || id in selected) continue
            val sameProject = focusProjectId.isNotEmpty() && item.projectId?.trim() == focusProjectId
            if (sameProject || isLiveSessionStatus(item.status)) {
                selected[id] = item
                if (selected.size >= MAX_FALLBACK_PRIMARY_NODES) break
            }
        }
        if (selected.size < 6) {
            for (item in sortedPrimary) {
                val id = item.id?.trim().orEmpty()
                if (id.isNotEmpty() && id !in selected) {
                    selected[id] = item
                    if (selected.size >= 6) break
                }
            }
        }
        selected.values.toList()
    } else {
        sortedPrimary.take(MAX_FALLBACK_PRIMARY_NODES)
    }

    // 1. Regex extraction of standard session IDs from preview, title, headline, goal, and APM task.
    for (item in primaryCandidates) {
        val fromId = item.id?.trim().orEmpty()
        if (fromId.isEmpty()) continue
        val corpus = buildString {
            append(item.displayTitle.orEmpty()).append('\n')
            append(item.preview.orEmpty()).append('\n')
            append(item.runHeadline.orEmpty()).append('\n')
            append(item.goalText.orEmpty()).append('\n')
            append(item.apmTaskTitle.orEmpty())
        }
        if (corpus.isBlank()) continue
        for (match in TOPOLOGY_SESSION_ID_REGEX.findAll(corpus)) {
            val rawRef = match.groupValues.getOrNull(1)?.trim().orEmpty()
            if (rawRef.isEmpty()) continue
            val resolvedId = resolveMatchingSessionId(rawRef, allById)
            if (resolvedId == fromId) continue
            val kind = inferRelationKindFromText(corpus, match.range)
            val targetItem = allById[resolvedId]
            val edgeStatus = edgeStatusFromSessionStatus(targetItem?.status ?: item.status)
            addEdge(
                fromId = fromId,
                toId = resolvedId,
                kind = kind,
                source = "message_link",
                taskRef = item.apmTaskTitle?.trim().orEmpty(),
                status = edgeStatus,
            )
        }
    }

    // 2. Parent -> Subagent edges when subagents are expanded.
    if (includeSubagents) {
        val parentIdsToExpand = LinkedHashSet<String>()
        if (cleanFocus != null) {
            parentIdsToExpand.add(cleanFocus)
            focusItem?.parentSessionId?.trim()?.takeIf { it.isNotEmpty() }?.let { parentIdsToExpand.add(it) }
        }
        for (item in primaryCandidates) {
            val id = item.id?.trim().orEmpty()
            if (id.isNotEmpty()) parentIdsToExpand.add(id)
        }
        for (parentId in parentIdsToExpand) {
            val children = childrenByParent[parentId].orEmpty()
                .sortedWith(
                    compareByDescending<PocketModels.SessionItem> { statusPriority(it.status) }
                        .thenByDescending { it.timestampMs }
                )
                .take(8)
            for (child in children) {
                val childId = child.id?.trim().orEmpty()
                if (childId.isEmpty()) continue
                addEdge(
                    fromId = parentId,
                    toId = childId,
                    kind = "subagent",
                    source = "family",
                    label = child.subagentRole?.trim().orEmpty()
                        .ifEmpty { child.subagentNickname?.trim().orEmpty() },
                    status = edgeStatusFromSessionStatus(child.status),
                )
            }
        }
    }

    // 3. Shared projectId peer grouping around focusSessionId or within active project clusters.
    if (focusItem != null) {
        val anchorId = focusItem.id?.trim().orEmpty()
        val focusProjectId = focusItem.projectId?.trim().orEmpty()
        if (focusProjectId.isNotEmpty()) {
            val peers = sortedPrimary
                .filter { it.id != anchorId && it.projectId?.trim() == focusProjectId }
                .take(MAX_FALLBACK_PEER_SESSIONS)
            for (peer in peers) {
                val peerId = peer.id?.trim().orEmpty()
                if (peerId.isEmpty()) continue
                val alreadyConnected = edges.any {
                    (it.fromSessionId == anchorId && it.toSessionId == peerId) ||
                        (it.fromSessionId == peerId && it.toSessionId == anchorId)
                }
                if (!alreadyConnected) {
                    val projectLabel = peer.projectName?.trim().orEmpty().ifEmpty { focusProjectId }
                    addEdge(
                        fromId = anchorId,
                        toId = peerId,
                        kind = "reference",
                        source = "project_group",
                        label = projectLabel,
                        status = edgeStatusFromSessionStatus(peer.status),
                    )
                }
            }
        }
        // Always include other running primary sessions so user can spot live peers.
        for (item in sortedPrimary) {
            val id = item.id?.trim().orEmpty()
            if (id.isNotEmpty() && isLiveSessionStatus(item.status)) {
                includedNodeIds.add(id)
                if (includedNodeIds.size >= MAX_FALLBACK_PRIMARY_NODES) break
            }
        }
    } else {
        // All-active mode: group primary sessions sharing a projectId around the top anchor per project.
        val byProject = LinkedHashMap<String, MutableList<PocketModels.SessionItem>>()
        for (item in primaryCandidates) {
            val id = item.id?.trim().orEmpty()
            if (id.isNotEmpty()) includedNodeIds.add(id)
            val pid = item.projectId?.trim().orEmpty()
            if (pid.isNotEmpty()) {
                byProject.getOrPut(pid) { ArrayList() }.add(item)
            }
        }
        for ((pid, group) in byProject) {
            if (group.size < 2) continue
            val anchor = group.first()
            val anchorId = anchor.id?.trim().orEmpty()
            val projectLabel = anchor.projectName?.trim().orEmpty().ifEmpty { pid }
            for (peer in group.drop(1).take(MAX_FALLBACK_PEER_SESSIONS)) {
                val peerId = peer.id?.trim().orEmpty()
                val alreadyConnected = edges.any {
                    (it.fromSessionId == anchorId && it.toSessionId == peerId) ||
                        (it.fromSessionId == peerId && it.toSessionId == anchorId)
                }
                if (!alreadyConnected) {
                    addEdge(
                        fromId = anchorId,
                        toId = peerId,
                        kind = "reference",
                        source = "project_group",
                        label = projectLabel,
                        status = edgeStatusFromSessionStatus(peer.status),
                    )
                }
            }
        }
    }

    // If focus view still has only 1 node and there are other recent primary sessions, surface a few peers.
    if (includedNodeIds.size <= 1) {
        for (item in sortedPrimary.take(6)) {
            val id = item.id?.trim().orEmpty()
            if (id.isNotEmpty()) includedNodeIds.add(id)
        }
    }

    val nodes = includedNodeIds.map { id ->
        val item = allById[id]
        if (item != null) {
            val (subCount, activeSubCount) = subagentCountsFor(item)
            toTopologyNode(item, subCount, activeSubCount)
        } else {
            syntheticTopologyNode(id)
        }
    }

    return SessionTopologyGraph(
        version = 1,
        generatedAt = "",
        nodes = nodes,
        edges = edges,
        fromServer = false,
    )
}

private fun toTopologyNode(
    item: PocketModels.SessionItem,
    subagentCount: Int,
    activeSubagentCount: Int,
): TopologyNode {
    val sessionId = item.id?.trim().orEmpty()
    val agent = item.agent?.trim().orEmpty().ifEmpty { inferAgentFromSessionId(sessionId) }
    val title = item.displayTitle?.trim().orEmpty()
        .ifEmpty { item.apmTaskTitle?.trim().orEmpty() }
        .ifEmpty { sessionId }
    val roleLabel = item.subagentRole?.trim().orEmpty()
        .ifEmpty { item.subagentNickname?.trim().orEmpty() }
        .ifEmpty { item.projectName?.trim().orEmpty() }
    val sessionKind = item.sessionKind?.trim().orEmpty()
        .ifEmpty { if (!item.parentSessionId.isNullOrBlank()) "subagent" else "primary" }
    return TopologyNode(
        sessionId = sessionId,
        agent = agent,
        title = title,
        roleLabel = roleLabel,
        sessionKind = sessionKind,
        status = normalizeTopologyStatus(item.status),
        projectId = item.projectId?.trim().orEmpty(),
        subagentCount = maxOf(subagentCount, activeSubagentCount),
        activeSubagentCount = activeSubagentCount,
        contextPct = extractContextPct(item),
        updatedAt = item.updatedAt?.trim().orEmpty(),
    )
}

private fun syntheticTopologyNode(sessionId: String): TopologyNode {
    val agent = inferAgentFromSessionId(sessionId)
    val shortTitle = sessionId.substringAfter(':', sessionId).take(14)
    return TopologyNode(
        sessionId = sessionId,
        agent = agent,
        title = if (shortTitle.isNotEmpty()) "$agent:$shortTitle" else sessionId,
        roleLabel = "",
        sessionKind = "primary",
        status = "idle",
    )
}

private fun resolveMatchingSessionId(
    rawRef: String,
    allById: Map<String, PocketModels.SessionItem>,
): String {
    val colon = rawRef.indexOf(':')
    val normalized = if (colon > 0) {
        rawRef.substring(0, colon).lowercase(Locale.ROOT) + rawRef.substring(colon)
    } else {
        rawRef
    }
    if (normalized in allById) return normalized
    // Match prefix when previews contain abbreviated IDs like `codex:01a223b4`.
    val match = allById.keys.firstOrNull { candidate ->
        candidate.startsWith(normalized, ignoreCase = true)
    }
    return match ?: normalized
}

private fun inferRelationKindFromText(text: String, matchRange: IntRange): String {
    val start = (matchRange.first - 60).coerceAtLeast(0)
    val end = (matchRange.last + 60).coerceAtMost(text.length)
    val window = text.substring(start, end).lowercase(Locale.ROOT)
    return when {
        "<subtask_assignment>" in window || "dispatch" in window || "派发" in window || "派工" in window -> "dispatch"
        "receipt" in window || "回执" in window || "完工" in window -> "receipt"
        "handoff" in window || "交接" in window || "接班" in window -> "handoff"
        else -> "reference"
    }
}

private fun inferAgentFromSessionId(sessionId: String): String {
    val prefix = sessionId.substringBefore(':', "").trim().lowercase(Locale.ROOT)
    return when {
        prefix.contains("antigravity") || prefix == "agy" -> "antigravity"
        prefix.contains("codex") -> "codex"
        prefix.contains("lumi") || prefix.contains("cyber") -> "lumi"
        prefix.contains("aistudio") || prefix.contains("gemini") -> "aistudio"
        prefix.isNotEmpty() -> prefix
        else -> "codex"
    }
}

private fun normalizeTopologyStatus(raw: String?): String =
    when (raw?.trim()?.lowercase(Locale.ROOT).orEmpty()) {
        "running", "busy", "active", "streaming", "working" -> "running"
        "waiting", "pending", "queued", "approval", "blocked" -> "waiting"
        else -> "idle"
    }

private fun normalizeTopologyEdgeKind(raw: String?): String =
    when (raw?.trim()?.lowercase(Locale.ROOT).orEmpty()) {
        "subagent" -> "subagent"
        "dispatch" -> "dispatch"
        "receipt" -> "receipt"
        "handoff" -> "handoff"
        else -> "reference"
    }

private fun isLiveSessionStatus(raw: String?): Boolean {
    val s = normalizeTopologyStatus(raw)
    return s == "running" || s == "waiting"
}

private fun statusPriority(raw: String?): Int = when (normalizeTopologyStatus(raw)) {
    "running" -> 2
    "waiting" -> 1
    else -> 0
}

private fun edgeStatusFromSessionStatus(raw: String?): String = when (normalizeTopologyStatus(raw)) {
    "running" -> "active"
    "waiting" -> "queued"
    else -> "done"
}

private fun extractContextPct(item: PocketModels.SessionItem?): Int? {
    val raw = item?.raw ?: return null
    if (!raw.has("contextPct") || raw.isNull("contextPct")) return null
    return raw.optInt("contextPct", -1).takeIf { it in 0..100 }
}
