package com.lumi.agentpocket

import com.lumi.agentpocket.WorkbenchModels.AccountQuotaOverview
import com.lumi.agentpocket.WorkbenchModels.ObservationStatus
import com.lumi.agentpocket.WorkbenchModels.PlanInfo
import com.lumi.agentpocket.WorkbenchModels.QuotaPool
import com.lumi.agentpocket.WorkbenchModels.QuotaWindow
import com.lumi.agentpocket.WorkbenchModels.deduplicatePools
import java.util.Locale
import org.json.JSONObject

/**
 * Account quotas, chat messages, tool activity details, reader payloads, settings, permissions,
 * local search, and simulated replies for Offline Demo Mode.
 */
internal object OfflineDemoWorkbenchFixtures {

    fun buildAccounts(pack: JSONObject): Map<String, AccountQuotaOverview> {
        val obj = pack.optJSONObject("accounts") ?: return emptyMap()
        val nowSec = System.currentTimeMillis() / 1000L
        val obsIso = PocketModels.nowIsoUtc()
        val out = LinkedHashMap<String, AccountQuotaOverview>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val a = obj.optJSONObject(k) ?: continue
            val poolsArr = a.optJSONArray("quotaPools")
            val pools = buildList {
                if (poolsArr != null) {
                    for (i in 0 until poolsArr.length()) {
                        val p = poolsArr.optJSONObject(i) ?: continue
                        val winsArr = p.optJSONArray("windows")
                        val wins = buildList {
                            if (winsArr != null) {
                                for (j in 0 until winsArr.length()) {
                                    val w = winsArr.optJSONObject(j) ?: continue
                                    add(
                                        QuotaWindow(
                                            durationSeconds = w.optLong("durationSeconds", 18000L),
                                            usedPercent = w.optDouble("usedPercent", 0.0),
                                            resetsAtSec = nowSec + w.optLong("resetsOffsetSec", 10800L),
                                            limit = if (w.has("limit") && !w.isNull("limit")) w.optDouble("limit") else null,
                                            remaining = if (w.has("remaining") && !w.isNull("remaining")) w.optDouble("remaining") else null,
                                            unit = w.optString("unit", "").ifBlank { null }
                                        )
                                    )
                                }
                            }
                        }
                        add(
                            QuotaPool(
                                id = p.optString("id", "pool-$i"),
                                name = p.optString("name", ""),
                                modelIds = OfflineDemoSessionParser.jsonStringList(p.optJSONArray("modelIds")),
                                windows = wins
                            )
                        )
                    }
                }
            }
            val ref = a.optString("accountRef", k)
            out[ref] = AccountQuotaOverview(
                accountRef = ref,
                platform = a.optString("platform", "codex"),
                accountAlias = a.optString("accountAlias", ref),
                loginState = a.optString("loginState", ""),
                status = ObservationStatus.AVAILABLE,
                source = "demo:sandbox",
                observedAt = obsIso,
                plan = PlanInfo(
                    type = a.optString("planType", "Pro"),
                    expiresAtSec = if (a.has("planExpiresOffsetSec") && !a.isNull("planExpiresOffsetSec")) {
                        nowSec + a.optLong("planExpiresOffsetSec", 0L)
                    } else null
                ),
                quotaPools = deduplicatePools(pools),
                isFixture = true
            )
        }
        return out
    }

    fun buildMessages(pack: JSONObject, sessionId: String): List<JSONObject> {
        val nowMs = System.currentTimeMillis()
        val arr = pack.optJSONObject("messagesBySession")?.optJSONArray(sessionId)
            ?: pack.optJSONObject("subagentMessagesById")?.optJSONArray(sessionId)
            ?: pack.optJSONObject("archivedMessagesBySession")?.optJSONArray(sessionId)
            ?: return emptyList()
        return buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val src = arr.optJSONObject(i) ?: continue
                val ts = nowMs + src.optLong("offsetSec", -(arr.length() - i) * 60L) * 1000L
                add(JSONObject(src.toString()).apply {
                    remove("offsetSec")
                    put("createdAt", OfflineDemoSessionParser.formatIsoUtc(ts))
                    put("timestampMs", ts)
                })
            }
        }
    }

    fun buildTurnProcess(pack: JSONObject, sessionId: String): TurnProcessDetail {
        val arr = pack.optJSONObject("turnProcessesBySession")?.optJSONArray(sessionId)
            ?: return TurnProcessDetail(text = "", tools = emptyList())
        return TurnProcessDetail(text = "", tools = OfflineDemoSessionParser.parseLiveActivities(arr))
    }

    fun buildActivityDetail(pack: JSONObject, sessionId: String, activityId: String): ToolActivityDetail {
        val bySession = pack.optJSONObject("activityDetailsBySession")?.optJSONObject(sessionId)
        val obj = bySession?.optJSONObject(activityId)
            ?: bySession?.keys()?.takeIf { it.hasNext() }?.next()?.let { bySession.optJSONObject(it) }
            ?: return ToolActivityDetail(text = "", images = emptyList(), children = emptyList(), childrenTruncated = false)
        val childrenArr = obj.optJSONArray("children")
        val children = buildList {
            if (childrenArr != null) {
                for (i in 0 until childrenArr.length()) {
                    val c = childrenArr.optJSONObject(i) ?: continue
                    val kind = when (c.optString("kind", "command")) {
                        "file" -> ToolActivityChildKind.File
                        else -> ToolActivityChildKind.Command
                    }
                    val fileOp = when (c.optString("fileOp", "")) {
                        "add" -> ToolActivityChildFileOp.Add
                        "delete" -> ToolActivityChildFileOp.Delete
                        "update" -> ToolActivityChildFileOp.Update
                        "move" -> ToolActivityChildFileOp.Move
                        else -> ToolActivityChildFileOp.Unknown
                    }
                    val statusKind = when (c.optString("statusKind", "exit_code")) {
                        "file_diff_counts" -> ToolActivityChildStatusKind.FileDiffCounts
                        "running" -> ToolActivityChildStatusKind.Running
                        else -> ToolActivityChildStatusKind.ExitCode
                    }
                    add(
                        ToolActivityChild(
                            id = c.optString("id", "child-$i"),
                            kind = kind,
                            command = c.optString("command", ""),
                            target = c.optString("target", ""),
                            fileOp = fileOp,
                            added = if (c.has("added") && !c.isNull("added")) c.optInt("added") else null,
                            removed = if (c.has("removed") && !c.isNull("removed")) c.optInt("removed") else null,
                            exitCode = if (c.has("exitCode") && !c.isNull("exitCode")) c.optInt("exitCode") else null,
                            statusKind = statusKind,
                            failed = c.optBoolean("failed", false),
                            hasDiff = c.optBoolean("hasDiff", false)
                        )
                    )
                }
            }
        }
        return ToolActivityDetail(
            text = obj.optString("text", ""),
            images = emptyList(),
            children = children,
            childrenTruncated = false
        )
    }

    fun buildFileDiff(pack: JSONObject, request: ReaderSheetRequest.ToolChildDiff): FileDiffPayload {
        val diffs = pack.optJSONObject("fileDiffs")
        val docs = pack.optJSONObject("markdownDocs")
        var entry = diffs?.optJSONObject(request.childId)
        if (entry == null && diffs != null && request.fileName.isNotBlank()) {
            val keys = diffs.keys()
            while (keys.hasNext()) {
                val cand = diffs.optJSONObject(keys.next()) ?: continue
                if (cand.optString("fileName", "").equals(request.fileName, ignoreCase = true)) {
                    entry = cand
                    break
                }
            }
        }
        if (entry == null && diffs != null) {
            val keys = diffs.keys()
            if (keys.hasNext()) entry = diffs.optJSONObject(keys.next())
        }
        val fileName = entry?.optString("fileName", "").orEmpty().ifBlank { request.fileName.ifBlank { "SampleFile.kt" } }
        val isMd = entry?.optBoolean("isMarkdown", false) == true || isMarkdownFileName(fileName)
        val mdKey = entry?.optString("markdownDocKey", "").orEmpty().ifBlank { fileName }
        val rawMd = if (isMd) docs?.optJSONObject(mdKey)?.optString("content", "")?.ifBlank { null } else null
        return FileDiffPayload(
            fileName = fileName,
            op = request.op.ifBlank { entry?.optString("op", "update") ?: "update" },
            added = request.added ?: entry?.optInt("added", 0) ?: 0,
            removed = request.removed ?: entry?.optInt("removed", 0) ?: 0,
            unifiedDiff = entry?.optString("unifiedDiff", "").orEmpty(),
            truncated = false,
            isMarkdown = isMd,
            rawMarkdown = rawMd,
            displayPath = entry?.optString("displayPath", fileName).orEmpty()
        )
    }

    fun buildMarkdownDoc(pack: JSONObject, request: ReaderSheetRequest.MessageMarkdownDoc): MarkdownDocPayload {
        val docs = pack.optJSONObject("markdownDocs")
        val targetName = request.fileName.ifBlank { "DESIGN_NOTES.md" }
        var entry = docs?.optJSONObject(targetName)
        if (entry == null && docs != null) {
            val keys = docs.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                if (k.equals(targetName, ignoreCase = true)) {
                    entry = docs.optJSONObject(k)
                    break
                }
            }
            if (entry == null) {
                val iter = docs.keys()
                if (iter.hasNext()) entry = docs.optJSONObject(iter.next())
            }
        }
        val resolvedFileName = entry?.optString("fileName", targetName)?.ifBlank { targetName } ?: targetName
        val rawDocKind = entry?.optString("docKind", "").orEmpty()
        val rawExt = entry?.optString("ext", "").orEmpty()
        val resolvedDocKind = resolveDocumentKind(
            docKind = rawDocKind,
            ext = rawExt,
            fileName = resolvedFileName
        )
        val resolvedExt = rawExt.ifBlank {
            if (resolvedDocKind == ReaderDocumentKind.HTML) "html" else "md"
        }
        val (embeddedMedia, embeddedMediaGallery) = parseEmbeddedDocumentMedia(
            entry?.optJSONArray("embeddedMedia")
        )
        return MarkdownDocPayload(
            fileName = resolvedFileName,
            content = entry?.optString("content", "").orEmpty(),
            truncated = false,
            revision = request.rev.ifBlank { entry?.optString("revision", "demo-rev-1") ?: "demo-rev-1" },
            displayPath = request.fallbackPath.ifBlank {
                entry?.optString("displayPath", "docs/$resolvedFileName") ?: "docs/$resolvedFileName"
            },
            title = entry?.optString("title", resolvedFileName)?.ifBlank { resolvedFileName } ?: resolvedFileName,
            docKind = resolvedDocKind,
            ext = resolvedExt,
            embeddedMedia = embeddedMedia,
            embeddedMediaGallery = embeddedMediaGallery
        )
    }

    fun buildModelSettings(pack: JSONObject, sessionId: String, agent: String): SessionCapabilities.ModelSettingsState {
        val platformKey = if (agent.equals("antigravity", true) || sessionId.contains("agy")) "antigravity" else "codex"
        val cfg = pack.optJSONObject("modelSettingsByPlatform")?.optJSONObject(platformKey) ?: JSONObject()
        val optsArr = cfg.optJSONArray("options")
        val options = buildList {
            if (optsArr != null) {
                for (i in 0 until optsArr.length()) {
                    val o = optsArr.optJSONObject(i) ?: continue
                    val thArr = o.optJSONArray("thinkingOptions")
                    val thOpts = buildList {
                        if (thArr != null) {
                            for (j in 0 until thArr.length()) {
                                val t = thArr.optJSONObject(j) ?: continue
                                add(SessionCapabilities.ThinkingOption(t.optString("id"), t.optString("label")))
                            }
                        }
                    }
                    add(
                        SessionCapabilities.ModelOption(
                            id = o.optString("id"),
                            label = o.optString("label"),
                            thinking = thOpts,
                            defaultThinking = o.optString("defaultThinking", "").ifBlank { null }
                        )
                    )
                }
            }
        }
        return SessionCapabilities.ModelSettingsState(
            sessionId = sessionId,
            revision = "demo-r1",
            scope = "session",
            effective = "next_turn",
            provider = cfg.optString("provider", platformKey),
            currentModelId = options.firstOrNull()?.id.orEmpty(),
            currentThinking = options.firstOrNull()?.defaultThinking.orEmpty(),
            options = options,
            writable = true
        )
    }

    fun buildCodexPermissions(pack: JSONObject): CodexSessionPermissionsSnapshot {
        val cfg = pack.optJSONObject("permissions")?.optJSONObject("codex") ?: JSONObject()
        return CodexSessionPermissionsSnapshot(
            scope = cfg.optString("scope", "session"),
            sandbox = cfg.optString("sandbox", "workspace-write"),
            approvalPolicy = cfg.optString("approvalPolicy", "on-request"),
            permissionMode = cfg.optString("permissionMode", "workspace"),
            sandboxOptions = OfflineDemoSessionParser.jsonStringList(cfg.optJSONArray("sandboxOptions"))
                .ifEmpty { listOf("read-only", "workspace-write", "danger-full-access") },
            approvalPolicyOptions = OfflineDemoSessionParser.jsonStringList(cfg.optJSONArray("approvalPolicyOptions"))
                .ifEmpty { listOf("on-request", "untrusted", "never") },
            writable = true,
            effective = "next_turn",
            revision = "demo-codex-perm-r1",
            source = "owner"
        )
    }

    fun buildAntigravityPermissions(pack: JSONObject): AntigravityPlatformPermissionsSnapshot {
        val cfg = pack.optJSONObject("permissions")?.optJSONObject("antigravity") ?: JSONObject()
        val term = cfg.optString("terminalAutoExecution", "auto")
        val rev = cfg.optString("artifactReviewMode", "auto")
        return AntigravityPlatformPermissionsSnapshot(
            scope = cfg.optString("scope", "platform"),
            platform = cfg.optString("platform", "antigravity"),
            terminalAutoExecution = term,
            artifactReviewMode = rev,
            permissionMode = cfg.optString("permissionMode", "workspace"),
            terminalAutoExecutionOptions = OfflineDemoSessionParser.jsonStringList(cfg.optJSONArray("terminalAutoExecutionOptions"))
                .ifEmpty { listOf("off", "auto", "sandbox", "eager") },
            artifactReviewModeOptions = OfflineDemoSessionParser.jsonStringList(cfg.optJSONArray("artifactReviewModeOptions"))
                .ifEmpty { listOf("always", "auto", "turbo") },
            writable = true,
            effective = "next_turn",
            revision = "demo-agy-perm-r1",
            source = "ide_global",
            ideBaseline = AntigravityIdeBaseline(
                terminalAutoExecution = term,
                artifactReviewMode = rev,
                secureMode = cfg.optBoolean("secureMode", true),
                allowNonWorkspaceFiles = false,
                allowGitignoreFiles = false
            )
        )
    }

    fun filterDemoSessions(all: List<PocketModels.SessionItem>, rawQuery: String): List<PocketModels.SessionItem> {
        val needle = rawQuery.trim()
        if (needle.isEmpty()) return all
        return all.filter { HomeSessionSearchEngine.matchesRaw(it, needle) }
    }

    fun buildDemoMessageSearch(
        sessionId: String,
        rawMessages: List<JSONObject>,
        rawQuery: String,
        limit: Int
    ): ChatRemoteSearchState {
        val needle = rawQuery.trim()
        if (needle.isEmpty()) {
            return ChatRemoteSearchState(sessionId = sessionId, query = "")
        }
        val safeLimit = limit.coerceIn(1, 100)
        val matches = mutableListOf<ChatRemoteSearchMatch>()
        var total = 0
        for (msg in rawMessages) {
            val mid = msg.optString("id", "").trim()
            val text = msg.optString("text", "")
            if (mid.isEmpty() || text.isBlank()) continue
            val span = ChatMessageSearchEngine.buildSnippetWithSpan(text, needle) ?: continue
            total++
            if (matches.size < safeLimit) {
                matches.add(
                    ChatRemoteSearchMatch(
                        messageId = mid,
                        role = msg.optString("role", "assistant"),
                        createdAt = msg.optString("createdAt", ""),
                        snippet = span.first,
                        matchStart = span.second,
                        matchLength = span.third
                    )
                )
            }
        }
        return ChatRemoteSearchState(
            sessionId = sessionId,
            query = needle,
            loading = false,
            unsupported = false,
            totalMatched = total,
            truncated = total > matches.size,
            matches = matches
        )
    }

    fun formatSimReply(pack: JSONObject, sessionId: String, agent: String, userText: String): String {
        val platformKey = if (agent.equals("antigravity", true) || sessionId.contains("agy")) "antigravity" else "codex"
        val template = pack.optJSONObject("simulatedReplies")?.optString(platformKey, "").orEmpty()
            .ifBlank { "**[Offline Demo]** Received:\n\n> %1\$s" }
        val cleanSnippet = userText.trim().replace("\n", " ").take(140)
        return String.format(Locale.getDefault(), template, cleanSnippet)
    }
}
