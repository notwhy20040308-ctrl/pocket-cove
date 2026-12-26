package com.lumi.agentpocket

import org.json.JSONArray
import org.json.JSONObject

internal object CollabParser {
    fun parseSourceAnchor(obj: JSONObject?): CollabSourceAnchor? {
        if (obj == null) return null
        val sessionId = BacklogJson.optStr(obj, "sessionId").ifBlank { BacklogJson.optStr(obj, "session_id") }
        val messageRef = BacklogJson.optNullableStr(obj, "messageRef") ?: BacklogJson.optNullableStr(obj, "message_ref")
        val gatewayId = BacklogJson.optNullableStr(obj, "gatewayId") ?: BacklogJson.optNullableStr(obj, "gateway_id")
        val label = BacklogJson.optNullableStr(obj, "label")
        if (sessionId.isEmpty() && messageRef.isNullOrBlank() && label.isNullOrBlank()) return null
        return CollabSourceAnchor(
            gatewayId = gatewayId,
            sessionId = sessionId,
            messageRef = messageRef,
            label = label,
        )
    }

    fun sourceAnchorToJson(anchor: CollabSourceAnchor): JSONObject = JSONObject().apply {
        anchor.gatewayId?.let { put("gatewayId", it) }
        if (anchor.sessionId.isNotBlank()) put("sessionId", anchor.sessionId)
        anchor.messageRef?.let { put("messageRef", it) }
        anchor.label?.let { put("label", it) }
    }

    fun parseArtifact(obj: JSONObject?): CollabArtifact? {
        if (obj == null) return null
        val path = BacklogJson.optStr(obj, "path")
        val label = BacklogJson.optStr(obj, "label")
        if (path.isEmpty() && label.isEmpty()) return null
        return CollabArtifact(
            path = path,
            label = label,
            kind = BacklogJson.optStr(obj, "kind"),
            sha256 = BacklogJson.optNullableStr(obj, "sha256"),
            sessionId = BacklogJson.optNullableStr(obj, "session_id") ?: BacklogJson.optNullableStr(obj, "sessionId"),
            sha256Status = BacklogJson.optNullableStr(obj, "sha256_status"),
        )
    }

    fun artifactToJson(item: CollabArtifact): JSONObject = JSONObject().apply {
        put("path", item.path)
        if (item.label.isNotBlank()) put("label", item.label)
        if (item.kind.isNotBlank()) put("kind", item.kind)
        item.sha256?.let { put("sha256", it) }
        item.sessionId?.let { put("session_id", it) }
        item.sha256Status?.let { put("sha256_status", it) }
    }

    fun parseArtifacts(arr: JSONArray?): List<CollabArtifact> {
        if (arr == null || arr.length() == 0) return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                parseArtifact(arr.optJSONObject(i))?.let(::add)
            }
        }
    }

    fun parseDecision(obj: JSONObject?): CollabDecision? {
        if (obj == null) return null
        val entryId = BacklogJson.optStr(obj, "entry_id").ifBlank { BacklogJson.optStr(obj, "id") }
        val scopeKey = BacklogJson.optStr(obj, "scope_key")
        val summary = BacklogJson.optStr(obj, "summary")
        if (entryId.isEmpty() && summary.isEmpty()) return null
        return CollabDecision(
            entryId = entryId,
            scopeKey = scopeKey,
            summary = summary,
            authorSessionId = BacklogJson.optStr(obj, "author_session_id"),
            authorRole = BacklogJson.optStr(obj, "author_role"),
            sourceAnchor = parseSourceAnchor(obj.optJSONObject("source_anchor")),
            seq = BacklogJson.optIntAny(obj, "seq", default = 0),
            createdAt = BacklogJson.optStr(obj, "created_at"),
            status = BacklogJson.optStr(obj, "status", "active"),
            supersededBy = BacklogJson.optNullableStr(obj, "superseded_by"),
        )
    }

    fun decisionToJson(item: CollabDecision): JSONObject = JSONObject().apply {
        put("entry_id", item.entryId)
        put("scope_key", item.scopeKey)
        put("summary", item.summary)
        if (item.authorSessionId.isNotBlank()) put("author_session_id", item.authorSessionId)
        if (item.authorRole.isNotBlank()) put("author_role", item.authorRole)
        item.sourceAnchor?.let { put("source_anchor", sourceAnchorToJson(it)) }
        put("seq", item.seq)
        if (item.createdAt.isNotBlank()) put("created_at", item.createdAt)
        put("status", item.status)
        item.supersededBy?.let { put("superseded_by", it) }
    }

    fun parseConflictScope(obj: JSONObject?): CollabConflictScope? {
        if (obj == null) return null
        val scopeKey = BacklogJson.optStr(obj, "scope_key")
        val headEntryId = BacklogJson.optStr(obj, "head_entry_id")
        if (scopeKey.isEmpty() && headEntryId.isEmpty()) return null
        val candidatesArr = obj.optJSONArray("candidates")
        val candidates = buildList {
            if (candidatesArr != null) {
                for (i in 0 until candidatesArr.length()) {
                    val c = candidatesArr.optJSONObject(i) ?: continue
                    val cid = BacklogJson.optStr(c, "entry_id").ifBlank { BacklogJson.optStr(c, "id") }
                    if (cid.isEmpty()) continue
                    add(
                        CollabConflictCandidate(
                            entryId = cid,
                            summary = BacklogJson.optStr(c, "summary"),
                            authorSessionId = BacklogJson.optStr(c, "author_session_id"),
                            authorRole = BacklogJson.optStr(c, "author_role"),
                            sourceAnchor = parseSourceAnchor(c.optJSONObject("source_anchor")),
                            createdAt = BacklogJson.optStr(c, "created_at"),
                        )
                    )
                }
            }
        }
        return CollabConflictScope(
            scopeKey = scopeKey,
            headEntryId = headEntryId,
            headSummary = BacklogJson.optStr(obj, "head_summary"),
            headAuthorRole = BacklogJson.optStr(obj, "head_author_role"),
            candidates = candidates,
        )
    }

    fun conflictScopeToJson(item: CollabConflictScope): JSONObject = JSONObject().apply {
        put("scope_key", item.scopeKey)
        put("head_entry_id", item.headEntryId)
        put("head_summary", item.headSummary)
        if (item.headAuthorRole.isNotBlank()) put("head_author_role", item.headAuthorRole)
        put(
            "candidates",
            JSONArray().apply {
                item.candidates.forEach { c ->
                    put(
                        JSONObject().apply {
                            put("entry_id", c.entryId)
                            put("summary", c.summary)
                            if (c.authorSessionId.isNotBlank()) put("author_session_id", c.authorSessionId)
                            if (c.authorRole.isNotBlank()) put("author_role", c.authorRole)
                            c.sourceAnchor?.let { put("source_anchor", sourceAnchorToJson(it)) }
                            if (c.createdAt.isNotBlank()) put("created_at", c.createdAt)
                        }
                    )
                }
            }
        )
    }

    fun parseLiveSession(obj: JSONObject?): CollabLiveSession? {
        if (obj == null) return null
        val status = BacklogJson.optStr(obj, "status")
        val platform = BacklogJson.optStr(obj, "platform")
        val title = BacklogJson.optStr(obj, "title")
        if (status.isEmpty() && platform.isEmpty() && title.isEmpty()) return null
        return CollabLiveSession(
            platform = platform,
            status = status,
            writable = obj.optBoolean("writable", false),
            title = title,
        )
    }

    fun parseHandoff(obj: JSONObject?): CollabHandoff? {
        if (obj == null) return null
        val id = BacklogJson.optStr(obj, "handoff_id").ifBlank { BacklogJson.optStr(obj, "id") }
        if (id.isEmpty()) return null
        return CollabHandoff(
            handoffId = id,
            title = BacklogJson.optStr(obj, "title", id),
            version = BacklogJson.optIntAny(obj, "version", default = 1).coerceAtLeast(1),
            state = BacklogJson.optStr(obj, "state", "open"),
            assigneeGatewayId = BacklogJson.optNullableStr(obj, "assignee_gateway_id"),
            assigneeSessionId = BacklogJson.optNullableStr(obj, "assignee_session_id"),
            assigneeRole = BacklogJson.optStr(obj, "assignee_role"),
            acceptorGatewayId = BacklogJson.optNullableStr(obj, "acceptor_gateway_id"),
            acceptorSessionId = BacklogJson.optNullableStr(obj, "acceptor_session_id"),
            acceptorRole = BacklogJson.optStr(obj, "acceptor_role"),
            inputDecisionIds = BacklogJson.parseStringList(obj.optJSONArray("input_decision_ids")),
            staleDecisionIds = BacklogJson.parseStringList(obj.optJSONArray("stale_decision_ids")),
            deliveryVersion = BacklogJson.optIntAny(obj, "delivery_version", default = 0),
            deliveryEntryId = BacklogJson.optNullableStr(obj, "delivery_entry_id"),
            artifacts = parseArtifacts(obj.optJSONArray("artifacts")),
            rejectionReason = BacklogJson.optNullableStr(obj, "rejection_reason"),
            rejectionNextStep = BacklogJson.optNullableStr(obj, "rejection_next_step"),
            updatedAt = BacklogJson.optStr(obj, "updated_at"),
            liveAssignee = parseLiveSession(obj.optJSONObject("live_assignee")),
        )
    }

    fun handoffToJson(item: CollabHandoff): JSONObject = JSONObject().apply {
        put("handoff_id", item.handoffId)
        put("title", item.title)
        put("version", item.version)
        put("state", item.state)
        item.assigneeGatewayId?.let { put("assignee_gateway_id", it) }
        item.assigneeSessionId?.let { put("assignee_session_id", it) }
        if (item.assigneeRole.isNotBlank()) put("assignee_role", item.assigneeRole)
        item.acceptorGatewayId?.let { put("acceptor_gateway_id", it) }
        item.acceptorSessionId?.let { put("acceptor_session_id", it) }
        if (item.acceptorRole.isNotBlank()) put("acceptor_role", item.acceptorRole)
        put("input_decision_ids", JSONArray(item.inputDecisionIds))
        put("stale_decision_ids", JSONArray(item.staleDecisionIds))
        put("delivery_version", item.deliveryVersion)
        item.deliveryEntryId?.let { put("delivery_entry_id", it) }
        put("artifacts", JSONArray().apply { item.artifacts.forEach { put(artifactToJson(it)) } })
        item.rejectionReason?.let { put("rejection_reason", it) }
        item.rejectionNextStep?.let { put("rejection_next_step", it) }
        if (item.updatedAt.isNotBlank()) put("updated_at", item.updatedAt)
        item.liveAssignee?.let { live ->
            put(
                "live_assignee",
                JSONObject().apply {
                    put("platform", live.platform)
                    put("status", live.status)
                    put("writable", live.writable)
                    put("title", live.title)
                }
            )
        }
    }

    fun parseMember(obj: JSONObject?): CollabMember? {
        if (obj == null) return null
        val sid = BacklogJson.optStr(obj, "session_id")
        if (sid.isEmpty()) return null
        val ackObj = obj.optJSONObject("acked_decisions")
        val ackMap = LinkedHashMap<String, String>()
        if (ackObj != null) {
            val keys = ackObj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = BacklogJson.optStr(ackObj, k)
                if (k.isNotBlank() && v.isNotBlank()) ackMap[k] = v
            }
        }
        return CollabMember(
            gatewayId = BacklogJson.optStr(obj, "gateway_id"),
            sessionId = sid,
            roleTier = BacklogJson.optStr(obj, "role_tier", "worker"),
            roleLabel = BacklogJson.optStr(obj, "role_label"),
            lastReadSeq = BacklogJson.optIntAny(obj, "last_read_seq", default = 0),
            ackedDecisions = ackMap,
            liveStatus = BacklogJson.optNullableStr(obj, "live_status"),
            liveWritable = BacklogJson.optBoolNullable(obj, "live_writable"),
            platform = BacklogJson.optNullableStr(obj, "platform"),
            title = BacklogJson.optNullableStr(obj, "title"),
        )
    }

    fun memberToJson(item: CollabMember): JSONObject = JSONObject().apply {
        put("gateway_id", item.gatewayId)
        put("session_id", item.sessionId)
        put("role_tier", item.roleTier)
        if (item.roleLabel.isNotBlank()) put("role_label", item.roleLabel)
        put("last_read_seq", item.lastReadSeq)
        put("acked_decisions", JSONObject().apply { item.ackedDecisions.forEach { (k, v) -> put(k, v) } })
        item.liveStatus?.let { put("live_status", it) }
        item.liveWritable?.let { put("live_writable", it) }
        item.platform?.let { put("platform", it) }
        item.title?.let { put("title", it) }
    }

    fun parseEntry(obj: JSONObject?): CollabEntry? {
        if (obj == null) return null
        val id = BacklogJson.optStr(obj, "id").ifBlank { BacklogJson.optStr(obj, "entry_id") }
        if (id.isEmpty()) return null
        return CollabEntry(
            id = id,
            seq = BacklogJson.optIntAny(obj, "seq", default = 0),
            entryType = BacklogJson.optStr(obj, "entry_type", "note"),
            audience = BacklogJson.optStr(obj, "audience", "project"),
            authorGatewayId = BacklogJson.optNullableStr(obj, "author_gateway_id"),
            authorSessionId = BacklogJson.optStr(obj, "author_session_id"),
            authorRole = BacklogJson.optStr(obj, "author_role"),
            sourceAnchor = parseSourceAnchor(obj.optJSONObject("source_anchor")),
            scopeKey = BacklogJson.optNullableStr(obj, "scope_key"),
            baseEntryId = BacklogJson.optNullableStr(obj, "base_entry_id"),
            supersedesEntryId = BacklogJson.optNullableStr(obj, "supersedes_entry_id"),
            supersededBy = BacklogJson.optNullableStr(obj, "superseded_by"),
            handoffId = BacklogJson.optNullableStr(obj, "handoff_id"),
            replyToEntryId = BacklogJson.optNullableStr(obj, "reply_to_entry_id"),
            summary = BacklogJson.optStr(obj, "summary"),
            artifacts = parseArtifacts(obj.optJSONArray("artifacts")),
            createdAt = BacklogJson.optStr(obj, "created_at"),
        )
    }

    fun parseDelivery(obj: JSONObject?): CollabDelivery? {
        if (obj == null) return null
        val id = BacklogJson.optStr(obj, "delivery_id").ifBlank { BacklogJson.optStr(obj, "id") }
        if (id.isEmpty()) return null
        val hv = if (obj.has("handoff_version") && !obj.isNull("handoff_version")) obj.optInt("handoff_version") else null
        return CollabDelivery(
            deliveryId = id,
            entryId = BacklogJson.optStr(obj, "entry_id"),
            handoffId = BacklogJson.optNullableStr(obj, "handoff_id"),
            handoffVersion = hv,
            reason = BacklogJson.optStr(obj, "reason"),
            targetGatewayId = BacklogJson.optStr(obj, "target_gateway_id"),
            targetSessionId = BacklogJson.optStr(obj, "target_session_id"),
            status = BacklogJson.optStr(obj, "status", "pending"),
            gatewayOpId = BacklogJson.optNullableStr(obj, "gateway_op_id"),
            attempts = BacklogJson.optIntAny(obj, "attempts", default = 0),
            updatedAt = BacklogJson.optStr(obj, "updated_at"),
        )
    }

    fun parseTopicSummary(obj: JSONObject?): CollabTopicSummary? {
        if (obj == null) return null
        val id = BacklogJson.optStr(obj, "id").ifBlank { BacklogJson.optStr(obj, "topic_id") }
        if (id.isEmpty()) return null
        val decisionsArr = obj.optJSONArray("active_decisions")
        val decisions = buildList {
            if (decisionsArr != null) {
                for (i in 0 until decisionsArr.length()) parseDecision(decisionsArr.optJSONObject(i))?.let(::add)
            }
        }
        val conflictsArr = obj.optJSONArray("conflict_scopes")
        val conflicts = buildList {
            if (conflictsArr != null) {
                for (i in 0 until conflictsArr.length()) parseConflictScope(conflictsArr.optJSONObject(i))?.let(::add)
            }
        }
        val handoffsArr = obj.optJSONArray("handoffs")
        val handoffs = buildList {
            if (handoffsArr != null) {
                for (i in 0 until handoffsArr.length()) parseHandoff(handoffsArr.optJSONObject(i))?.let(::add)
            }
        }
        val membersArr = obj.optJSONArray("members")
        val members = buildList {
            if (membersArr != null) {
                for (i in 0 until membersArr.length()) parseMember(membersArr.optJSONObject(i))?.let(::add)
            }
        }
        return CollabTopicSummary(
            id = id,
            project = BacklogJson.optStr(obj, "project"),
            title = BacklogJson.optStr(obj, "title", id),
            linkedKind = BacklogJson.optNullableStr(obj, "linked_kind"),
            linkedId = BacklogJson.optNullableStr(obj, "linked_id"),
            visibilityScope = BacklogJson.optStr(obj, "visibility_scope", "project"),
            lifecycle = BacklogJson.optStr(obj, "lifecycle", "active"),
            hasConflict = obj.optBoolean("has_conflict", conflicts.isNotEmpty()),
            openHandoffCount = BacklogJson.optIntAny(obj, "open_handoff_count", default = handoffs.count { it.isOpen() }),
            waitingDirector = obj.optBoolean("waiting_director", false),
            latestSeq = BacklogJson.optIntAny(obj, "latest_seq", default = 0),
            createdAt = BacklogJson.optStr(obj, "created_at"),
            updatedAt = BacklogJson.optStr(obj, "updated_at"),
            activeDecisions = decisions,
            conflictScopes = conflicts,
            handoffs = handoffs,
            members = members,
            allowedActions = BacklogJson.parseStringList(obj.optJSONArray("allowed_actions")),
        )
    }

    fun topicSummaryToJson(item: CollabTopicSummary): JSONObject = JSONObject().apply {
        put("id", item.id)
        put("project", item.project)
        put("title", item.title)
        item.linkedKind?.let { put("linked_kind", it) }
        item.linkedId?.let { put("linked_id", it) }
        put("visibility_scope", item.visibilityScope)
        put("lifecycle", item.lifecycle)
        put("has_conflict", item.hasConflict)
        put("open_handoff_count", item.openHandoffCount)
        put("waiting_director", item.waitingDirector)
        put("latest_seq", item.latestSeq)
        if (item.createdAt.isNotBlank()) put("created_at", item.createdAt)
        if (item.updatedAt.isNotBlank()) put("updated_at", item.updatedAt)
        put("active_decisions", JSONArray().apply { item.activeDecisions.forEach { put(decisionToJson(it)) } })
        put("conflict_scopes", JSONArray().apply { item.conflictScopes.forEach { put(conflictScopeToJson(it)) } })
        put("handoffs", JSONArray().apply { item.handoffs.forEach { put(handoffToJson(it)) } })
        put("members", JSONArray().apply { item.members.forEach { put(memberToJson(it)) } })
        put("allowed_actions", JSONArray(item.allowedActions))
    }

    fun parseCounts(obj: JSONObject?, fallbackTopics: List<CollabTopicSummary> = emptyList()): CollabCounts {
        if (obj == null) return computeCounts(fallbackTopics)
        return CollabCounts(
            total = BacklogJson.optIntAny(obj, "total", default = fallbackTopics.size),
            active = BacklogJson.optIntAny(obj, "active", default = fallbackTopics.count { !it.isSettled }),
            conflicts = BacklogJson.optIntAny(obj, "conflicts", default = fallbackTopics.count { it.effectiveHasConflict }),
            waitingHandoff = BacklogJson.optIntAny(obj, "waiting_handoff", default = fallbackTopics.count { it.hasWaitingHandoff }),
            waitingDirector = BacklogJson.optIntAny(obj, "waiting_director", default = fallbackTopics.count { it.waitingDirector }),
        )
    }

    fun countsToJson(counts: CollabCounts): JSONObject = JSONObject().apply {
        put("total", counts.total)
        put("active", counts.active)
        put("conflicts", counts.conflicts)
        put("waiting_handoff", counts.waitingHandoff)
        put("waiting_director", counts.waitingDirector)
    }

    fun computeCounts(topics: List<CollabTopicSummary>): CollabCounts = CollabCounts(
        total = topics.size,
        active = topics.count { !it.isSettled },
        conflicts = topics.count { !it.isSettled && it.effectiveHasConflict },
        waitingHandoff = topics.count { !it.isSettled && it.hasWaitingHandoff },
        waitingDirector = topics.count { !it.isSettled && it.waitingDirector },
    )

    fun parseTopicsSnapshot(root: JSONObject): CollabTopicsSnapshot {
        val arr = root.optJSONArray("items") ?: root.optJSONArray("topics") ?: JSONArray()
        val topics = buildList {
            for (i in 0 until arr.length()) {
                parseTopicSummary(arr.optJSONObject(i))?.let(::add)
            }
        }
        return CollabTopicsSnapshot(
            topics = topics,
            counts = parseCounts(root.optJSONObject("counts"), topics),
        )
    }

    fun parseTopicDetail(root: JSONObject): CollabTopicDetail? {
        val topicObj = root.optJSONObject("topic") ?: root
        val summary = parseTopicSummary(topicObj) ?: return null
        val historyArr = topicObj.optJSONArray("decision_history")
        val history = buildList {
            if (historyArr != null) {
                for (i in 0 until historyArr.length()) {
                    val obj = historyArr.optJSONObject(i) ?: continue
                    val nested = obj.optJSONArray("entries")
                    if (nested != null) {
                        val scopeKey = BacklogJson.optStr(obj, "scope_key")
                        val headEntryId = BacklogJson.optStr(obj, "head_entry_id")
                        val headState = BacklogJson.optStr(obj, "head_state", "active")
                        for (j in 0 until nested.length()) {
                            val entryObj = nested.optJSONObject(j) ?: continue
                            val parsed = parseDecision(entryObj) ?: continue
                            val entryType = BacklogJson.optStr(entryObj, "entry_type")
                            val isCurrentActiveHead = headState == "active" && parsed.entryId == headEntryId
                            if (!isCurrentActiveHead) {
                                val resolvedStatus = when {
                                    entryType == "decision_withdraw" -> "withdrawn"
                                    !parsed.supersededBy.isNullOrBlank() -> "superseded"
                                    headState == "withdrawn" -> "withdrawn"
                                    else -> parsed.status
                                }
                                add(
                                    parsed.copy(
                                        scopeKey = parsed.scopeKey.ifBlank { scopeKey },
                                        status = resolvedStatus,
                                    )
                                )
                            }
                        }
                    } else {
                        parseDecision(obj)?.let(::add)
                    }
                }
            }
        }
        val entriesArr = topicObj.optJSONArray("entries")
        val entries = buildList {
            if (entriesArr != null) {
                for (i in 0 until entriesArr.length()) parseEntry(entriesArr.optJSONObject(i))?.let(::add)
            }
        }
        val deliveriesArr = topicObj.optJSONArray("deliveries")
        val deliveries = buildList {
            if (deliveriesArr != null) {
                for (i in 0 until deliveriesArr.length()) parseDelivery(deliveriesArr.optJSONObject(i))?.let(::add)
            }
        }
        return CollabTopicDetail(
            summary = summary,
            decisionHistory = history,
            entries = entries,
            deliveries = deliveries,
        )
    }

    fun filterAndSortTopics(
        topics: List<CollabTopicSummary>,
        filter: String,
    ): List<CollabTopicSummary> {
        val filtered = when (filter.trim().lowercase()) {
            "conflicts" -> topics.filter { !it.isSettled && it.effectiveHasConflict }
            "waiting" -> topics.filter { !it.isSettled && (it.needsAttention || it.hasWaitingHandoff) }
            "settled" -> topics.filter { it.isSettled }
            else -> topics.filter { !it.isSettled }
        }
        return filtered.sortedWith(
            compareByDescending<CollabTopicSummary> { it.effectiveHasConflict }
                .thenByDescending { it.waitingDirector }
                .thenByDescending { it.handoffs.any { h -> h.isDelivered() } }
                .thenByDescending { it.openHandoffCount }
                .thenByDescending { PocketModels.parseIsoMs(it.updatedAt) }
                .thenByDescending { it.latestSeq }
        )
    }
}
