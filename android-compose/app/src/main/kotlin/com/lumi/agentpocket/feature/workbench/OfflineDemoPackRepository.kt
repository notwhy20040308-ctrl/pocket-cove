package com.lumi.agentpocket

import android.content.Context
import android.graphics.Color
import com.lumi.agentpocket.WorkbenchModels.AccountQuotaOverview
import com.lumi.agentpocket.WorkbenchModels.ObservationStatus
import com.lumi.agentpocket.WorkbenchModels.PlanInfo
import com.lumi.agentpocket.WorkbenchModels.QuotaPool
import com.lumi.agentpocket.WorkbenchModels.QuotaWindow
import com.lumi.agentpocket.WorkbenchModels.SessionContextSnapshot
import com.lumi.agentpocket.WorkbenchModels.deduplicatePools
import com.lumi.agentpocket.core.theme.AppLanguage
import com.lumi.agentpocket.core.theme.AppLanguageStore
import java.io.File
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.time.ZoneId
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import org.json.JSONArray
import org.json.JSONObject

/**
 * Decoupled, data-driven repository for Offline Demo Mode.
 *
 * Loads structured scenario packs from `assets/offline-demo/pack-{en,zh}.json` (with JVM unit-test
 * file fallback) and materializes relative timestamps against current wall clock so future demo
 * updates never require hardcoding scenario prose, diffs, queues, or pending cards in Kotlin.
 */
internal object OfflineDemoPackRepository {
    private const val ASSET_DIR = "offline-demo"
    private val packCache = ConcurrentHashMap<String, JSONObject>()

    fun clearCache() {
        packCache.clear()
    }

    internal fun resolveLocaleKey(context: Context?): String {
        val selected = AppLanguageStore.languageFlow.value
        if (selected == AppLanguage.ZH) return "zh"
        if (selected == AppLanguage.EN) return "en"
        if (context != null) {
            val localized = runCatching { AppLanguageStore.wrapContext(context) }.getOrDefault(context)
            val lang = runCatching { localized.resources.configuration.locales[0]?.language }.getOrNull().orEmpty()
            if (lang.equals("zh", ignoreCase = true)) return "zh"
            if (lang.isNotBlank()) return "en"
        }
        return if (Locale.getDefault().language.equals("zh", ignoreCase = true)) "zh" else "en"
    }

    internal fun loadPack(isZh: Boolean): JSONObject =
        loadPackByLocale(if (isZh) "zh" else "en", context = null)

    internal fun loadPack(context: Context): JSONObject =
        loadPackByLocale(resolveLocaleKey(context), context = context)

    private fun loadPackByLocale(localeKey: String, context: Context?): JSONObject {
        val norm = if (localeKey == "zh") "zh" else "en"
        packCache[norm]?.let { return it }
        val fileName = "pack-$norm.json"
        val rawText = readPackText(fileName, context)
            ?: if (norm != "en") readPackText("pack-en.json", context) else null
        val parsed = runCatching {
            if (!rawText.isNullOrBlank()) JSONObject(rawText) else JSONObject()
        }.getOrDefault(JSONObject())
        if (parsed.length() > 0) {
            packCache[norm] = parsed
        }
        return parsed
    }

    private fun readPackText(fileName: String, context: Context?): String? {
        if (context != null) {
            runCatching {
                context.assets.open("$ASSET_DIR/$fileName").bufferedReader(Charsets.UTF_8).use { it.readText() }
            }.getOrNull()?.takeIf { it.isNotBlank() }?.let { return it }
        }
        val candidates = listOf(
            File("src/main/assets/$ASSET_DIR/$fileName"),
            File("app/src/main/assets/$ASSET_DIR/$fileName"),
            File("android-compose/app/src/main/assets/$ASSET_DIR/$fileName")
        )
        val file = candidates.firstOrNull { it.isFile } ?: return null
        return runCatching { file.readText(Charsets.UTF_8) }.getOrNull()
    }

    private fun formatIsoUtc(epochMs: Long): String {
        val sdf = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
        sdf.timeZone = TimeZone.getTimeZone("UTC")
        return sdf.format(Date(epochMs))
    }

    private fun offsetIso(nowMs: Long, offsetSec: Long): String = formatIsoUtc(nowMs + offsetSec * 1000L)

    private fun parseColorHex(raw: String, fallback: Int): Int =
        runCatching { Color.parseColor(raw) }.getOrDefault(fallback)

    private fun materializeGoalJson(raw: JSONObject, nowMs: Long): JSONObject = JSONObject().apply {
        put("goalId", raw.optString("goalId", ""))
        put("title", raw.optString("title", ""))
        put("detail", raw.optString("detail", ""))
        put("status", raw.optString("status", "active"))
        put("mode", raw.optString("mode", "long_goal"))
        if (raw.has("startedOffsetSec")) put("startedAt", offsetIso(nowMs, raw.optLong("startedOffsetSec", 0L)))
        if (raw.has("updatedOffsetSec")) put("updatedAt", offsetIso(nowMs, raw.optLong("updatedOffsetSec", 0L)))
        if (raw.has("completedOffsetSec")) put("completedAt", offsetIso(nowMs, raw.optLong("completedOffsetSec", 0L)))
        raw.optString("source", "").takeIf { it.isNotBlank() }?.let { put("source", it) }
    }

    private fun parseRunGoal(raw: JSONObject, nowMs: Long): RunProgressModels.RunGoal = RunProgressModels.RunGoal(
        title = raw.optString("title", ""),
        detail = raw.optString("detail", ""),
        status = raw.optString("status", "active"),
        mode = raw.optString("mode", "long_goal"),
        id = raw.optString("goalId", ""),
        startedAt = if (raw.has("startedOffsetSec")) offsetIso(nowMs, raw.optLong("startedOffsetSec", 0L)) else "",
        updatedAt = if (raw.has("updatedOffsetSec")) offsetIso(nowMs, raw.optLong("updatedOffsetSec", 0L)) else "",
        completedAt = if (raw.has("completedOffsetSec")) offsetIso(nowMs, raw.optLong("completedOffsetSec", 0L)) else "",
        source = raw.optString("source", "")
    )

    private fun jsonStringList(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        return buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val s = arr.optString(i, "").trim()
                if (s.isNotEmpty()) add(s)
            }
        }
    }

    fun sessions(isZh: Boolean): List<PocketModels.SessionItem> = buildSessions(loadPack(isZh))
    fun sessions(context: Context): List<PocketModels.SessionItem> = buildSessions(loadPack(context))

    private fun buildSessions(pack: JSONObject): List<PocketModels.SessionItem> {
        val arr = pack.optJSONArray("sessions") ?: return emptyList()
        val nowMs = System.currentTimeMillis()
        val isZh = pack.optString("locale", "en") == "zh"
        return buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                add(parseSessionObject(obj, nowMs, isZh))
            }
        }
    }

    private fun runGoalToJson(goal: RunProgressModels.RunGoal): JSONObject = JSONObject().apply {
        put("goalId", goal.id)
        put("title", goal.title)
        put("detail", goal.detail)
        put("status", goal.status)
        put("mode", goal.mode.ifBlank { "long_goal" })
        if (goal.startedAt.isNotBlank()) put("startedAt", goal.startedAt)
        if (goal.updatedAt.isNotBlank()) put("updatedAt", goal.updatedAt)
        if (goal.completedAt.isNotBlank()) put("completedAt", goal.completedAt)
        if (goal.source.isNotBlank()) put("source", goal.source)
    }

    private fun parseSessionObject(obj: JSONObject, nowMs: Long, isZh: Boolean = false): PocketModels.SessionItem {
        val sid = obj.optString("id", "")
        val agentName = obj.optString("agent", "codex")
        val updatedTs = nowMs + obj.optLong("updatedOffsetSec", -60L) * 1000L
        val updatedIso = formatIsoUtc(updatedTs)
        val turnStartIso = if (obj.has("turnStartedOffsetSec")) {
            offsetIso(nowMs, obj.optLong("turnStartedOffsetSec", -30L))
        } else ""
        val caps = jsonStringList(obj.optJSONArray("capabilities"))
        val goalObj = obj.optJSONObject("goal")?.let { materializeGoalJson(it, nowMs) }
        val packPastGoals = buildList {
            val src = obj.optJSONArray("pastGoals")
            if (src != null) {
                for (j in 0 until src.length()) {
                    src.optJSONObject(j)?.let { add(parseRunGoal(it, nowMs)) }
                }
            }
        }
        val extraPastGoals = OfflineDemoShowcaseData.pastGoalsForSession(sid, isZh, nowMs)
        val mergedPastGoals = RunProgressModels.dedupePastGoals(packPastGoals + extraPastGoals, limit = 5)
        val pastGoalsArr = if (mergedPastGoals.isNotEmpty()) {
            JSONArray().apply {
                mergedPastGoals.forEach { put(runGoalToJson(it)) }
            }
        } else null
        val projectIdStr = obj.optString("projectId", "")
        val projectNameStr = obj.optString("projectName", "")
        val normalizedSendModes = obj.optJSONObject("sendModes")?.let { src ->
            JSONObject(src.toString()).apply {
                // Normalize legacy "queued" key to wire "wait" key so WorkbenchModels.parseSendModes enables queueing.
                if (!has("wait") && has("queued")) {
                    put("wait", optJSONObject("queued")?.let { JSONObject(it.toString()) })
                }
            }
        }
        val slashScope = if (agentName.equals("antigravity", ignoreCase = true) || sid.contains("agy", ignoreCase = true)) {
            "demo:antigravity"
        } else {
            "demo:codex"
        }
        val rawObj = JSONObject().apply {
            put("id", sid)
            put("agent", agentName)
            put("title", obj.optString("displayTitle", ""))
            put("displayTitle", obj.optString("displayTitle", ""))
            put("preview", obj.optString("preview", ""))
            put("status", obj.optString("status", "idle"))
            obj.optString("runHeadline", "").takeIf { it.isNotBlank() }?.let { put("runHeadline", it) }
            if (turnStartIso.isNotBlank()) put("turnStartedAt", turnStartIso)
            obj.optString("currentTurnId", "").takeIf { it.isNotBlank() }?.let { put("currentTurnId", it) }
            obj.optString("accountRef", "").takeIf { it.isNotBlank() }?.let { put("accountRef", it) }
            put("modelId", obj.optString("modelId", ""))
            obj.optString("cwd", "").takeIf { it.isNotBlank() }?.let { put("cwd", it) }
            put("writable", obj.optBoolean("writable", true))
            put("updatedAt", updatedIso)
            put("timestampMs", updatedTs)
            if (obj.optBoolean("isSubagent", false)) {
                put("isSubagent", true)
                put("parentSessionId", obj.optString("parentSessionId", ""))
                put("subagentRole", obj.optString("subagentRole", ""))
                put("subagentNickname", obj.optString("subagentNickname", ""))
            }
            if (obj.has("subagentCount")) {
                put("subagentCount", obj.optInt("subagentCount", 0))
                put("activeSubagentCount", obj.optInt("activeSubagentCount", 0))
            }
            put("capabilities", JSONArray(caps))
            if (normalizedSendModes != null) put("sendModes", normalizedSendModes)
            put(
                "slashCatalog",
                obj.optJSONObject("slashCatalog")?.let { JSONObject(it.toString()) } ?: JSONObject()
                    .put("scopeId", slashScope)
                    .put("catalogRevision", "demo-slash-v1")
                    .put("availability", "available")
            )
            if (goalObj != null) put("goal", goalObj)
            if (pastGoalsArr != null) put("pastGoals", pastGoalsArr)
            if (projectIdStr.isNotBlank()) {
                put("project", JSONObject().put("id", projectIdStr).put("name", projectNameStr))
            }
        }
        return PocketModels.SessionItem().apply {
            id = sid
            agent = agentName
            nativeId = obj.optString("nativeId", sid)
            displayTitle = obj.optString("displayTitle", "")
            preview = obj.optString("preview", "")
            status = obj.optString("status", "idle")
            runHeadline = obj.optString("runHeadline", "")
            turnStartedAt = turnStartIso
            currentTurnId = obj.optString("currentTurnId", "")
            writable = obj.optBoolean("writable", true)
            updatedAt = updatedIso
            timestampMs = updatedTs
            turnCount = obj.optInt("turnCount", 0)
            sessionKind = if (obj.optBoolean("isSubagent", false)) "subagent" else "primary"
            parentSessionId = obj.optString("parentSessionId", "")
            subagentRole = obj.optString("subagentRole", "")
            subagentNickname = obj.optString("subagentNickname", "")
            if (obj.has("subagentCount")) {
                subagentCount = obj.optInt("subagentCount", 0)
                activeSubagentCount = obj.optInt("activeSubagentCount", 0)
                hasExplicitActiveSubagentCount = true
            }
            projectId = projectIdStr
            projectName = projectNameStr
            projectSource = if (projectIdStr.isNotBlank()) "path" else ""
            projectReason = ""
            projectRevision = ""
            projectColor = parseColorHex(obj.optString("projectColorHex", "#2ABAAA"), 0xFF2ABAAA.toInt())
            accountRef = obj.optString("accountRef", "")
            modelId = obj.optString("modelId", "")
            capabilities.addAll(caps)
            if (goalObj != null) {
                hasGoalField = true
                goalJson = goalObj
            }
            if (pastGoalsArr != null) {
                hasPastGoalsField = true
                pastGoalsJson = pastGoalsArr
            }
            raw = rawObj
        }
    }

    fun accounts(isZh: Boolean): Map<String, AccountQuotaOverview> = buildAccounts(loadPack(isZh))
    fun accounts(context: Context): Map<String, AccountQuotaOverview> = buildAccounts(loadPack(context))

    private fun buildAccounts(pack: JSONObject): Map<String, AccountQuotaOverview> {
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
                                modelIds = jsonStringList(p.optJSONArray("modelIds")),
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

    fun messages(sessionId: String, isZh: Boolean): List<JSONObject> = buildMessages(loadPack(isZh), sessionId)
    fun messages(sessionId: String, context: Context): List<JSONObject> = buildMessages(loadPack(context), sessionId)

    private fun buildMessages(pack: JSONObject, sessionId: String): List<JSONObject> {
        val nowMs = System.currentTimeMillis()
        val arr = pack.optJSONObject("messagesBySession")?.optJSONArray(sessionId)
            ?: pack.optJSONObject("subagentMessagesById")?.optJSONArray(sessionId)
            ?: return emptyList()
        return buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val src = arr.optJSONObject(i) ?: continue
                val ts = nowMs + src.optLong("offsetSec", -(arr.length() - i) * 60L) * 1000L
                add(JSONObject(src.toString()).apply {
                    remove("offsetSec")
                    put("createdAt", formatIsoUtc(ts))
                    put("timestampMs", ts)
                })
            }
        }
    }

    fun turnProcess(sessionId: String, isZh: Boolean): TurnProcessDetail = buildTurnProcess(loadPack(isZh), sessionId)
    fun turnProcess(sessionId: String, context: Context): TurnProcessDetail = buildTurnProcess(loadPack(context), sessionId)

    private fun buildTurnProcess(pack: JSONObject, sessionId: String): TurnProcessDetail {
        val arr = pack.optJSONObject("turnProcessesBySession")?.optJSONArray(sessionId)
            ?: return TurnProcessDetail(text = "", tools = emptyList(), complete = true, availability = TurnToolAvailability.Recorded)
        return TurnProcessDetail(text = "", tools = parseLiveActivities(arr), complete = true, availability = TurnToolAvailability.Recorded)
    }

    private fun parseLiveActivities(arr: JSONArray?): List<LiveToolActivity> {
        if (arr == null) return emptyList()
        return buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val a = arr.optJSONObject(i) ?: continue
                add(
                    LiveToolActivity(
                        id = a.optString("id", "act-$i"),
                        name = a.optString("name", ""),
                        state = a.optString("state", "returned"),
                        summary = a.optString("summary", ""),
                        durationMs = if (a.has("durationMs") && !a.isNull("durationMs")) a.optLong("durationMs") else null,
                        detailSummary = a.optString("name", ""),
                        toolKind = a.optString("toolKind", "command"),
                        exitCode = if (a.has("exitCode") && !a.isNull("exitCode")) a.optInt("exitCode") else null,
                        detailAvailable = a.optBoolean("detailAvailable", true),
                        activityOrdinal = i + 1
                    )
                )
            }
        }
    }

    fun activityDetail(sessionId: String, activityId: String, isZh: Boolean): ToolActivityDetail =
        buildActivityDetail(loadPack(isZh), sessionId, activityId)

    fun activityDetail(sessionId: String, activityId: String, context: Context): ToolActivityDetail =
        buildActivityDetail(loadPack(context), sessionId, activityId)

    private fun buildActivityDetail(pack: JSONObject, sessionId: String, activityId: String): ToolActivityDetail {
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

    fun fileDiff(request: ReaderSheetRequest.ToolChildDiff, context: Context? = null, isZh: Boolean? = null): FileDiffPayload {
        val pack = when {
            isZh != null -> loadPack(isZh)
            context != null -> loadPack(context)
            else -> loadPack(resolveLocaleKey(null) == "zh")
        }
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

    fun markdownDoc(request: ReaderSheetRequest.MessageMarkdownDoc, context: Context? = null, isZh: Boolean? = null): MarkdownDocPayload {
        val pack = when {
            isZh != null -> loadPack(isZh)
            context != null -> loadPack(context)
            else -> loadPack(resolveLocaleKey(null) == "zh")
        }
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
        return MarkdownDocPayload(
            fileName = entry?.optString("fileName", targetName) ?: targetName,
            content = entry?.optString("content", "").orEmpty(),
            truncated = false,
            revision = request.rev.ifBlank { entry?.optString("revision", "demo-rev-1") ?: "demo-rev-1" },
            displayPath = request.fallbackPath.ifBlank { entry?.optString("displayPath", "docs/$targetName") ?: "docs/$targetName" },
            title = entry?.optString("title", targetName) ?: targetName
        )
    }

    fun initialQueuedOperations(sessionId: String, isZh: Boolean): List<QueuedOperationItem> =
        buildQueuedOps(loadPack(isZh), sessionId)

    fun initialQueuedOperations(sessionId: String, context: Context): List<QueuedOperationItem> =
        buildQueuedOps(loadPack(context), sessionId)

    private fun buildQueuedOps(pack: JSONObject, sessionId: String): List<QueuedOperationItem> {
        val arr = pack.optJSONObject("queuedOperationsBySession")?.optJSONArray(sessionId) ?: return emptyList()
        val nowMs = System.currentTimeMillis()
        return buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val q = arr.optJSONObject(i) ?: continue
                add(
                    QueuedOperationItem(
                        operationId = q.optString("operationId", "demo-op-$i"),
                        reference = q.optString("reference", ""),
                        text = q.optString("text", ""),
                        receiptState = q.optString("receiptState", "queued"),
                        waitReason = q.optString("waitReason", "WAITING_FOR_ACTIVE_TURN"),
                        waitingAhead = q.optString("waitingAhead", ""),
                        createdAt = offsetIso(nowMs, q.optLong("offsetSec", -(arr.length() - i) * 10L)),
                        canCancel = q.optBoolean("canCancel", true),
                        canPromote = q.optBoolean("canPromote", true)
                    )
                )
            }
        }
    }

    fun runProgress(sessionId: String, isZh: Boolean): RunProgressModels.RunProgressSnapshot? =
        buildRunProgress(loadPack(isZh), sessionId)

    fun runProgress(sessionId: String, context: Context): RunProgressModels.RunProgressSnapshot? =
        buildRunProgress(loadPack(context), sessionId)

    private fun buildRunProgress(pack: JSONObject, sessionId: String): RunProgressModels.RunProgressSnapshot? {
        val obj = pack.optJSONObject("runProgressBySession")?.optJSONObject(sessionId) ?: return null
        val isZh = pack.optString("locale", "en") == "zh"
        val nowMs = System.currentTimeMillis()
        val nowIso = formatIsoUtc(nowMs)
        val stepsArr = obj.optJSONArray("steps")
        val parsedSteps = buildList {
            if (stepsArr != null) {
                for (i in 0 until stepsArr.length()) {
                    val s = stepsArr.optJSONObject(i) ?: continue
                    add(
                        RunProgressModels.RunStepItem(
                            id = s.optString("id", "step-$i"),
                            title = s.optString("title", ""),
                            status = s.optString("status", "pending")
                        )
                    )
                }
            }
        }
        val steps = parsedSteps.ifEmpty { OfflineDemoShowcaseData.goalStepsForSession(sessionId, isZh) }
        val subsArr = obj.optJSONArray("subagents")
        val subagents = buildList {
            if (subsArr != null) {
                for (i in 0 until subsArr.length()) {
                    val sub = subsArr.optJSONObject(i) ?: continue
                    add(
                        RunProgressModels.RunSubagentItem(
                            id = sub.optString("id", "sub-$i"),
                            label = sub.optString("label", ""),
                            status = sub.optString("status", "idle"),
                            summary = sub.optString("summary", ""),
                            startedAt = offsetIso(nowMs, sub.optLong("startedOffsetSec", -60L))
                        )
                    )
                }
            }
        }
        val changesObj = obj.optJSONObject("changes")
        val changes = changesObj?.let { c ->
            val files = buildList {
                val fa = c.optJSONArray("files")
                if (fa != null) {
                    for (i in 0 until fa.length()) {
                        val f = fa.optJSONObject(i) ?: continue
                        add(RunProgressModels.ChangedFileItem(f.optString("path"), f.optString("basename"), f.optString("op", "edit"), f.optInt("count", 1)))
                    }
                }
            }
            val commits = buildList {
                val ca = c.optJSONArray("commits")
                if (ca != null) {
                    for (i in 0 until ca.length()) {
                        val cm = ca.optJSONObject(i) ?: continue
                        add(RunProgressModels.ChangedCommitItem(cm.optString("sha"), cm.optString("summary")))
                    }
                }
            }
            val docs = buildList {
                val da = c.optJSONArray("docs")
                if (da != null) {
                    for (i in 0 until da.length()) {
                        val d = da.optJSONObject(i) ?: continue
                        add(RunProgressModels.ChangedDocItem(d.optString("path"), d.optString("title")))
                    }
                }
            }
            RunProgressModels.RunChanges(files = files, commits = commits, docs = docs)
        }
        val goalObj = obj.optJSONObject("goal")?.let { parseRunGoal(it, nowMs) }
        val packPastGoals = buildList {
            val pa = obj.optJSONArray("pastGoals")
            if (pa != null) {
                for (i in 0 until pa.length()) {
                    pa.optJSONObject(i)?.let { add(parseRunGoal(it, nowMs)) }
                }
            }
        }
        val pastGoals = RunProgressModels.dedupePastGoals(
            packPastGoals + OfflineDemoShowcaseData.pastGoalsForSession(sessionId, isZh, nowMs),
            limit = 5
        )
        val focusText = obj.optString("focus", "").ifBlank {
            OfflineDemoShowcaseData.goalFocusForSession(sessionId, isZh)
        }.ifBlank { null }
        return RunProgressModels.RunProgressSnapshot(
            schemaVersion = 2,
            platform = obj.optString("platform", "codex"),
            turnId = obj.optString("turnId", ""),
            status = obj.optString("status", "running"),
            turnStartedAt = offsetIso(nowMs, obj.optLong("turnStartedOffsetSec", -30L)),
            activeStepStartedAt = if (obj.has("activeStepStartedOffsetSec")) offsetIso(nowMs, obj.optLong("activeStepStartedOffsetSec", -10L)) else "",
            lastEventAt = nowIso,
            updatedAt = nowIso,
            waitReason = obj.optString("waitReason", "").ifBlank { null },
            waitDetail = obj.optString("waitDetail", "").ifBlank { null },
            headline = obj.optString("headline", ""),
            phase = obj.optString("phase", "").ifBlank { null },
            goal = goalObj,
            pastGoals = pastGoals,
            focus = focusText,
            steps = steps,
            subagents = subagents,
            activities = parseLiveActivities(obj.optJSONArray("activities")),
            changes = changes,
            sessionId = sessionId,
            hasGoalField = goalObj != null
        )
    }

    fun pendingInteractions(isZh: Boolean): List<PendingInteraction> = buildPendingInteractions(loadPack(isZh))
    fun pendingInteractions(context: Context): List<PendingInteraction> = buildPendingInteractions(loadPack(context))

    private fun buildPendingInteractions(pack: JSONObject): List<PendingInteraction> {
        val arr = pack.optJSONArray("pendingInteractions") ?: return emptyList()
        return buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                runCatching { decodePendingCard(item) }.getOrNull()?.let(::add)
            }
        }
    }

    fun subagentSessions(parentSessionId: String, isZh: Boolean): List<PocketModels.SessionItem> =
        buildSubagentSessions(loadPack(isZh), parentSessionId)

    fun subagentSessions(parentSessionId: String, context: Context): List<PocketModels.SessionItem> =
        buildSubagentSessions(loadPack(context), parentSessionId)

    private fun buildSubagentSessions(pack: JSONObject, parentSessionId: String): List<PocketModels.SessionItem> {
        val arr = pack.optJSONObject("subagentsByParent")?.optJSONArray(parentSessionId) ?: return emptyList()
        val nowMs = System.currentTimeMillis()
        return buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let { add(parseSessionObject(it, nowMs)) }
            }
        }
    }

    fun contextSnapshot(sessionId: String, agent: String, modelId: String?, context: Context? = null, isZh: Boolean? = null): SessionContextSnapshot {
        val pack = when {
            isZh != null -> loadPack(isZh)
            context != null -> loadPack(context)
            else -> loadPack(resolveLocaleKey(null) == "zh")
        }
        val obsIso = PocketModels.nowIsoUtc()
        val nowMs = System.currentTimeMillis()
        val bySession = pack.optJSONObject("contextBySession")
        val obj = bySession?.optJSONObject(sessionId)
            ?: bySession?.keys()?.takeIf { it.hasNext() }?.next()?.let { bySession.optJSONObject(it) }
            ?: JSONObject()
        val resolvedModel = modelId?.takeIf { it.isNotBlank() }
            ?: obj.optString("modelId", "").ifBlank { if (agent.equals("antigravity", true)) "gemini-3.5-pro" else "gpt-5.4" }
        val env = SessionTelemetryModels.TelemetryEnvironment(
            workspace = obj.optString("workspace", "~/workspace/project"),
            branch = obj.optString("branch", "main"),
            worktree = false,
            mode = "default",
            permission = "workspace",
            permissionSource = obj.optString("permissionSource", "owner"),
            permissionEffective = "next_turn",
            permissionScope = obj.optString("permissionScope", "session"),
            terminalAutoExecution = obj.optString("terminalAutoExecution", "").ifBlank { null },
            artifactReviewMode = obj.optString("artifactReviewMode", "").ifBlank { null }
        )
        return SessionContextSnapshot(
            status = ObservationStatus.AVAILABLE,
            source = "demo:sandbox",
            observedAt = obsIso,
            inputTokens = obj.optLong("inputTokens", 28_400L),
            cachedInputTokens = obj.optLong("cachedInputTokens", 19_600L),
            outputTokens = obj.optLong("outputTokens", 2_640L),
            contextWindowTokens = obj.optLong("contextWindowTokens", 128_000L),
            compactionCount = obj.optInt("compactionCount", 0),
            lastCompactedAt = if (obj.has("lastCompactedOffsetSec")) offsetIso(nowMs, obj.optLong("lastCompactedOffsetSec", -120L)) else null,
            scope = "latest_request",
            ttfbMs = obj.optLong("ttfbMs", 360L),
            charsPerSec = obj.optDouble("charsPerSec", 64.0),
            requestedModelId = resolvedModel,
            actualModelId = resolvedModel,
            modelLabel = obj.optString("modelLabel", resolvedModel),
            environment = env,
            isFixture = true
        )
    }

    fun telemetry(sessionId: String, agent: String, modelId: String?, isZh: Boolean): SessionTelemetryModels.SessionTelemetrySnapshot =
        buildTelemetry(loadPack(isZh), sessionId, agent, modelId, isZh = isZh)

    fun telemetry(sessionId: String, agent: String, modelId: String?, context: Context): SessionTelemetryModels.SessionTelemetrySnapshot =
        buildTelemetry(loadPack(context), sessionId, agent, modelId, context = context)

    private fun buildTelemetry(
        pack: JSONObject,
        sessionId: String,
        agent: String,
        modelId: String?,
        context: Context? = null,
        isZh: Boolean? = null
    ): SessionTelemetryModels.SessionTelemetrySnapshot {
        val obsIso = PocketModels.nowIsoUtc()
        val overview = contextSnapshot(sessionId, agent, modelId, context = context, isZh = isZh)
        val bySession = pack.optJSONObject("telemetryBySession")
        val obj = bySession?.optJSONObject(sessionId)
            ?: bySession?.keys()?.takeIf { it.hasNext() }?.next()?.let { bySession.optJSONObject(it) }
            ?: JSONObject()
        val platform = obj.optString("platform", agent.ifBlank { "codex" })
        val bucketsArr = obj.optJSONArray("buckets")
        val bucketItems = buildList {
            if (bucketsArr != null) {
                for (i in 0 until bucketsArr.length()) {
                    val b = bucketsArr.optJSONObject(i) ?: continue
                    add(SessionTelemetryModels.ContextBucketItem(b.optString("id"), b.optString("label"), b.optLong("tokens"), b.optDouble("pct")))
                }
            }
        }
        val stepsArr = obj.optJSONArray("steps")
        val steps = buildList {
            if (stepsArr != null) {
                for (i in 0 until stepsArr.length()) {
                    val s = stepsArr.optJSONObject(i) ?: continue
                    add(
                        SessionTelemetryModels.TelemetryStepItem(
                            stepId = s.optString("stepId", "$sessionId:step-$i"),
                            stepIndex = s.optInt("stepIndex", i + 1),
                            turnIndex = s.optInt("turnIndex", i + 1),
                            turnPromptPreview = s.optString("turnPromptPreview", ""),
                            createdAt = obsIso,
                            agentId = "main",
                            agentLabel = if (platform == "antigravity") "Antigravity" else "Codex",
                            agentKind = "main",
                            purpose = "chat",
                            modelId = s.optString("modelId", overview.actualModelId.orEmpty()),
                            modelLabel = s.optString("modelLabel", overview.modelLabel.orEmpty()),
                            thinkingEffort = s.optString("thinkingEffort", "high"),
                            status = s.optString("status", "done"),
                            promptTokens = s.optLong("promptTokens", 0L),
                            freshInputTokens = s.optLong("freshInputTokens", 0L),
                            cachedInputTokens = s.optLong("cachedInputTokens", 0L),
                            outputTokens = s.optLong("outputTokens", 0L),
                            cacheHitPct = s.optDouble("cacheHitPct", 0.0),
                            durationMs = s.optLong("durationMs", 0L),
                            ttftMs = s.optLong("ttftMs", 0L),
                            tokPerSec = s.optDouble("tokPerSec", 0.0),
                            speedBasis = "generation",
                            speedEligible = true,
                            costUsd = s.optDouble("costUsd", 0.0),
                            costBasis = "catalog_estimate",
                            hasToolCalls = s.optBoolean("hasToolCalls", false)
                        )
                    )
                }
            }
        }
        val totalPrompt = steps.sumOf { it.promptTokens ?: 0L }
        val totalCached = steps.sumOf { it.cachedInputTokens ?: 0L }
        val totalFresh = steps.sumOf { it.freshInputTokens ?: 0L }
        val totalOut = steps.sumOf { it.outputTokens ?: 0L }
        val totalDur = steps.sumOf { it.durationMs ?: 0L }
        val totalCost = steps.sumOf { it.costUsd ?: 0.0 }
        val avgCache = if (totalPrompt > 0L) (totalCached * 100.0) / totalPrompt else 0.0
        val range = SessionTelemetryModels.TelemetryRangeSummary(
            callCount = steps.size,
            avgCacheHitPct = avgCache,
            totalDurationMs = totalDur,
            totalOutputTokens = totalOut,
            totalCachedInputTokens = totalCached,
            totalUncachedInputTokens = totalFresh,
            totalInputTokens = totalPrompt
        )
        return SessionTelemetryModels.SessionTelemetrySnapshot(
            sessionId = sessionId,
            platform = platform,
            status = ObservationStatus.AVAILABLE,
            source = "demo:sandbox",
            observedAt = obsIso,
            telemetryRevision = "demo-rev-1",
            agentScope = "all",
            inputBasis = "includes_cache_read",
            overview = overview,
            buckets = SessionTelemetryModels.ContextBucketsSection(
                status = ObservationStatus.AVAILABLE,
                source = "demo:sandbox",
                observedAt = obsIso,
                alignedToTokens = overview.inputTokens,
                windowTokens = overview.contextWindowTokens,
                items = bucketItems
            ),
            stepsPage = SessionTelemetryModels.TelemetryStepsPage(
                status = ObservationStatus.AVAILABLE,
                totalCount = steps.size,
                returnedCount = steps.size,
                hasMore = false,
                items = steps
            ),
            rangeSummaries = SessionTelemetryModels.TelemetryRangeSummaries(today = range, week = range, all = range),
            models = listOf(
                SessionTelemetryModels.TelemetryModelSummary(
                    modelId = overview.actualModelId.orEmpty(),
                    modelLabel = overview.modelLabel.orEmpty(),
                    callCount = steps.size,
                    promptTokens = totalPrompt,
                    cachedInputTokens = totalCached,
                    outputTokens = totalOut,
                    avgTokPerSec = overview.charsPerSec ?: 62.0,
                    costUsd = totalCost
                )
            ),
            environment = overview.environment,
            isFixture = true
        )
    }

    fun roundUsage(sessionId: String, part: RoundUsagePart, agentScope: String, isZh: Boolean): RoundUsageResponse =
        buildRoundUsage(loadPack(isZh), sessionId, part, agentScope)

    fun roundUsage(sessionId: String, part: RoundUsagePart, agentScope: String, context: Context): RoundUsageResponse =
        buildRoundUsage(loadPack(context), sessionId, part, agentScope)

    private fun buildRoundUsage(pack: JSONObject, sessionId: String, part: RoundUsagePart, agentScope: String): RoundUsageResponse {
        val nowMs = System.currentTimeMillis()
        val bySession = pack.optJSONObject("roundUsageBySession")
        val obj = bySession?.optJSONObject(sessionId)
            ?: bySession?.keys()?.takeIf { it.hasNext() }?.next()?.let { bySession.optJSONObject(it) }
            ?: return RoundUsageResponse(RoundPageStatus.Unavailable)
        if (part == RoundUsagePart.Agents) {
            val arr = obj.optJSONArray("agents")
            val agents = buildList {
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val a = arr.optJSONObject(i) ?: continue
                        add(
                            RoundAgent(
                                agentId = a.optString("agentId", MAIN_ROUND_AGENT),
                                kind = a.optString("kind", "main"),
                                label = a.optString("label", "Main"),
                                lastActiveAt = offsetIso(nowMs, a.optLong("offsetSec", -30L))
                            )
                        )
                    }
                }
            }
            return RoundUsageResponse(
                status = RoundPageStatus.Ready,
                page = RoundUsagePage(revision = "demo-rounds-r1", next = null, agents = agents),
                etag = "demo-agents-$sessionId"
            )
        }
        val epochsArr = obj.optJSONArray("epochs")
        val epochs = buildList {
            if (epochsArr != null) {
                for (i in 0 until epochsArr.length()) {
                    val e = epochsArr.optJSONObject(i) ?: continue
                    val inh = e.optJSONObject("inheritedTokens")?.let {
                        RoundMetric(it.optLong("value"), it.optString("basis", "measured"))
                    }
                    add(RoundEpoch(e.optString("epochId", "epoch-1"), offsetIso(nowMs, e.optLong("offsetSec", -300L)), inh))
                }
            }
        }
        val roundsArr = obj.optJSONArray("rounds")
        val rounds = buildList {
            if (roundsArr != null) {
                for (i in 0 until roundsArr.length()) {
                    val r = roundsArr.optJSONObject(i) ?: continue
                    val mObj = r.optJSONObject("metrics")
                    val metrics = buildMap {
                        if (mObj != null) {
                            val mk = mObj.keys()
                            while (mk.hasNext()) {
                                val key = mk.next()
                                val mv = mObj.optJSONObject(key) ?: continue
                                put(key, RoundMetric(mv.optLong("value"), mv.optString("basis", "measured")))
                            }
                        }
                    }
                    add(
                        UsageRound(
                            epochId = r.optString("epochId", "epoch-1"),
                            turnId = r.optString("turnId", "turn-$i"),
                            ordinal = r.optInt("ordinal", roundsArr.length() - i),
                            continuation = r.optBoolean("continuation", false),
                            title = r.optString("title", ""),
                            lastActiveAt = offsetIso(nowMs, r.optLong("offsetSec", -60L)),
                            status = r.optString("status", "done"),
                            metrics = metrics
                        )
                    )
                }
            }
        }
        return RoundUsageResponse(
            status = RoundPageStatus.Ready,
            page = RoundUsagePage(
                revision = "demo-rounds-r1",
                next = null,
                rounds = rounds,
                epochs = epochs,
                currentEpochId = obj.optString("currentEpochId", epochs.firstOrNull()?.epochId ?: "epoch-1")
            ),
            etag = "demo-rounds-$sessionId-$agentScope"
        )
    }

    fun usageHeatmap(days: Int = 28, isZh: Boolean = false): UsageHeatmapSnapshot =
        buildUsageHeatmap(loadPack(isZh), days)

    fun usageHeatmap(days: Int = 28, context: Context): UsageHeatmapSnapshot =
        buildUsageHeatmap(loadPack(context), days)

    private fun buildUsageHeatmap(pack: JSONObject, days: Int): UsageHeatmapSnapshot {
        val safeDays = days.coerceIn(7, 90)
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        val fromDate = today.minusDays((safeDays - 1).toLong())
        val obsIso = PocketModels.nowIsoUtc()
        val hm = pack.optJSONObject("usageHeatmap") ?: JSONObject()

        fun readLongs(arr: JSONArray?, fallback: LongArray): LongArray {
            if (arr == null || arr.length() == 0) return fallback
            return LongArray(arr.length()) { arr.optLong(it, 0L) }
        }

        val codexPattern = readLongs(hm.optJSONArray("codexDailyRequests"), longArrayOf(8, 16, 21, 14, 24, 10, 6))
        val agyPattern = readLongs(hm.optJSONArray("antigravityDailyRequests"), longArrayOf(5, 11, 15, 9, 18, 7, 4))

        fun buildPoints(pattern: LongArray, mult: Long): List<UsageHeatmapPoint> = (0 until safeDays).map { idx ->
            val d = fromDate.plusDays(idx.toLong())
            val req = pattern[idx % pattern.size]
            val input = req * mult * 1_450L
            UsageHeatmapPoint(
                date = d.toString(),
                requests = req,
                measuredRequests = req,
                inputTokens = input,
                cachedInputTokens = (input * 68L) / 100L,
                outputTokens = req * mult * 140L
            )
        }

        return UsageHeatmapSnapshot(
            schemaVersion = 1,
            granularity = "day",
            timeZone = zone.id,
            from = fromDate.toString(),
            to = today.toString(),
            series = listOf(
                UsageHeatmapSeries("codex", "demo:sandbox", "local_measurements", "includes_cache_read", "available", buildPoints(codexPattern, 12L), obsIso),
                UsageHeatmapSeries("antigravity", "demo:sandbox", "local_measurements", "includes_cache_read", "available", buildPoints(agyPattern, 10L), obsIso)
            )
        )
    }

    fun usageRecap(period: String, isZh: Boolean): UsageRecapSnapshot =
        buildUsageRecap(loadPack(isZh), period)

    fun usageRecap(period: String, context: Context): UsageRecapSnapshot =
        buildUsageRecap(loadPack(context), period)

    private fun buildUsageRecap(pack: JSONObject, period: String): UsageRecapSnapshot {
        val safePeriod = if (period in setOf("day", "week", "month")) period else "day"
        val isZh = pack.optString("locale", "en") == "zh"
        val recapMeta = pack.optJSONObject("usageRecapByPeriod")?.optJSONObject(safePeriod) ?: JSONObject()
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        val obsIso = PocketModels.nowIsoUtc()
        val factor = recapMeta.optLong("factor", 1L).coerceAtLeast(1L)
        val totalDays = recapMeta.optInt("totalDays", 1).coerceAtLeast(1)
        val activeDays = recapMeta.optInt("activeDays", 1).coerceAtLeast(1)
        val codexReqs = 28L * factor
        val agyReqs = 22L * factor
        val totalReqs = codexReqs + agyReqs

        val codexPlat = RecapPlatformItem("codex", codexReqs, codexReqs.toDouble() / totalReqs, 684_000L * factor, 478_800L * factor, 48_200L * factor, 16_400L * factor, 0.70, 2, "includes_cache_read")
        val agyPlat = RecapPlatformItem("antigravity", agyReqs, agyReqs.toDouble() / totalReqs, 512_000L * factor, 337_920L * factor, 39_600L * factor, 12_800L * factor, 0.66, 2, "includes_cache_read")
        val hourly = listOf(0L, 0L, 0L, 0L, 0L, 0L, 0L, 1L, 3L, 6L, 9L, 7L, 2L, 4L, 8L, 10L, 9L, 5L, 3L, 4L, 7L, 6L, 2L, 0L).map { it * factor }
        val dailySeries = (0 until totalDays).map { idx ->
            RecapDailyPoint(today.minusDays((totalDays - 1 - idx).toLong()).toString(), 32L + ((idx * 7) % 24).toLong())
        }
        val demoSessions = buildSessions(pack)
        val topSessions = demoSessions.take(3).mapIndexed { idx, s ->
            RecapSessionItem(
                sessionId = s.id,
                agent = s.agent,
                title = s.displayTitle,
                requests = (16L - idx * 2L).coerceAtLeast(4L) * factor,
                outputTokens = (28_400L - idx * 4_200L).coerceAtLeast(8_000L) * factor,
                lastActiveAt = obsIso,
                topModel = if (s.agent == "antigravity") "Gemini 3.5 Pro" else "GPT-5.4",
                topEffort = "high",
                projectHint = s.projectName
            )
        }
        val topModels = listOf(
            RecapModelItem("gpt-5.4", "GPT-5.4", codexReqs, codexPlat.share, codexPlat.outputTokens, listOf("codex")),
            RecapModelItem("gemini-3.5-pro", "Gemini 3.5 Pro", agyReqs, agyPlat.share, agyPlat.outputTokens, listOf("antigravity"))
        )
        val efforts = listOf(
            RecapEffortItem("high", if (isZh) "高" else "High", (totalReqs * 72L) / 100L, 0.72, listOf("codex", "antigravity")),
            RecapEffortItem("medium", if (isZh) "中" else "Medium", (totalReqs * 28L) / 100L, 0.28, listOf("codex", "antigravity"))
        )
        val overall = RecapSlice(
            summary = RecapSummary(
                title = recapMeta.optString("title", "Pocket Cove"),
                badge = recapMeta.optString("badge", ""),
                oneLiner = recapMeta.optString("oneLiner", ""),
                totalRequests = totalReqs,
                activeSessions = demoSessions.size,
                activeDays = activeDays,
                totalDays = totalDays,
                peakHour = 15,
                peakHourRequests = 10L * factor,
                cacheHitRate = 0.68,
                deltaRequestsPct = 14.5
            ),
            platforms = listOf(codexPlat, agyPlat),
            topModels = topModels,
            thinkingEfforts = efforts,
            thinkingCoverage = RecapThinkingCoverage(totalReqs, totalReqs),
            hourly = hourly,
            dailySeries = dailySeries,
            topSessions = topSessions
        )
        val key = today.toString()
        return UsageRecapSnapshot(
            schemaVersion = 1,
            period = safePeriod,
            key = key,
            label = key,
            from = today.minusDays((totalDays - 1).toLong()).toString(),
            to = key,
            timeZone = zone.id,
            status = "live",
            generatedAt = obsIso,
            availableKeys = RecapAvailableKeys(listOf(key), listOf(key), listOf(key)),
            overall = overall,
            byPlatform = mapOf(
                "codex" to overall.copy(
                    summary = overall.summary.copy(totalRequests = codexReqs, activeSessions = demoSessions.count { it.agent == "codex" }, cacheHitRate = 0.70),
                    platforms = listOf(codexPlat.copy(share = 1.0)),
                    topModels = listOf(topModels[0].copy(share = 1.0)),
                    topSessions = topSessions.filter { it.agent == "codex" }
                ),
                "antigravity" to overall.copy(
                    summary = overall.summary.copy(totalRequests = agyReqs, activeSessions = demoSessions.count { it.agent == "antigravity" }, cacheHitRate = 0.66),
                    platforms = listOf(agyPlat.copy(share = 1.0)),
                    topModels = listOf(topModels[1].copy(share = 1.0)),
                    topSessions = topSessions.filter { it.agent == "antigravity" }
                )
            )
        )
    }

    fun modelSettings(sessionId: String, agent: String, isZh: Boolean): SessionCapabilities.ModelSettingsState =
        buildModelSettings(loadPack(isZh), sessionId, agent)

    fun modelSettings(sessionId: String, agent: String, context: Context): SessionCapabilities.ModelSettingsState =
        buildModelSettings(loadPack(context), sessionId, agent)

    private fun buildModelSettings(pack: JSONObject, sessionId: String, agent: String): SessionCapabilities.ModelSettingsState {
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

    fun codexPermissions(context: Context? = null, isZh: Boolean? = null): CodexSessionPermissionsSnapshot {
        val pack = when {
            isZh != null -> loadPack(isZh)
            context != null -> loadPack(context)
            else -> loadPack(false)
        }
        val cfg = pack.optJSONObject("permissions")?.optJSONObject("codex") ?: JSONObject()
        return CodexSessionPermissionsSnapshot(
            scope = cfg.optString("scope", "session"),
            sandbox = cfg.optString("sandbox", "workspace-write"),
            approvalPolicy = cfg.optString("approvalPolicy", "on-request"),
            permissionMode = cfg.optString("permissionMode", "workspace"),
            sandboxOptions = jsonStringList(cfg.optJSONArray("sandboxOptions")).ifEmpty { listOf("read-only", "workspace-write", "danger-full-access") },
            approvalPolicyOptions = jsonStringList(cfg.optJSONArray("approvalPolicyOptions")).ifEmpty { listOf("on-request", "untrusted", "never") },
            writable = true,
            effective = "next_turn",
            revision = "demo-codex-perm-r1",
            source = "owner"
        )
    }

    fun antigravityPermissions(context: Context? = null, isZh: Boolean? = null): AntigravityPlatformPermissionsSnapshot {
        val pack = when {
            isZh != null -> loadPack(isZh)
            context != null -> loadPack(context)
            else -> loadPack(false)
        }
        val cfg = pack.optJSONObject("permissions")?.optJSONObject("antigravity") ?: JSONObject()
        val term = cfg.optString("terminalAutoExecution", "auto")
        val rev = cfg.optString("artifactReviewMode", "auto")
        return AntigravityPlatformPermissionsSnapshot(
            scope = cfg.optString("scope", "platform"),
            platform = cfg.optString("platform", "antigravity"),
            terminalAutoExecution = term,
            artifactReviewMode = rev,
            permissionMode = cfg.optString("permissionMode", "workspace"),
            terminalAutoExecutionOptions = jsonStringList(cfg.optJSONArray("terminalAutoExecutionOptions")).ifEmpty { listOf("off", "auto", "sandbox", "eager") },
            artifactReviewModeOptions = jsonStringList(cfg.optJSONArray("artifactReviewModeOptions")).ifEmpty { listOf("always", "auto", "turbo") },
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

    fun simulatedReply(sessionId: String, agent: String, userText: String, isZh: Boolean): String =
        formatSimReply(loadPack(isZh), sessionId, agent, userText)

    fun simulatedReply(sessionId: String, agent: String, userText: String, context: Context): String =
        formatSimReply(loadPack(context), sessionId, agent, userText)

    fun searchSessions(query: String, isZh: Boolean): List<PocketModels.SessionItem> =
        filterDemoSessions(sessions(isZh), query)

    fun searchSessions(query: String, context: Context): List<PocketModels.SessionItem> =
        filterDemoSessions(sessions(context), query)

    private fun filterDemoSessions(all: List<PocketModels.SessionItem>, rawQuery: String): List<PocketModels.SessionItem> {
        val needle = rawQuery.trim()
        if (needle.isEmpty()) return all
        return all.filter { HomeSessionSearchEngine.matchesRaw(it, needle) }
    }

    fun searchMessages(
        sessionId: String,
        query: String,
        limit: Int = 30,
        isZh: Boolean
    ): ChatRemoteSearchState = buildDemoMessageSearch(sessionId, messages(sessionId, isZh), query, limit)

    fun searchMessages(
        sessionId: String,
        query: String,
        limit: Int = 30,
        context: Context,
        extraMessages: List<JSONObject>? = null
    ): ChatRemoteSearchState = buildDemoMessageSearch(
        sessionId = sessionId,
        rawMessages = extraMessages?.takeIf { it.isNotEmpty() } ?: messages(sessionId, context),
        rawQuery = query,
        limit = limit
    )

    private fun buildDemoMessageSearch(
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

    private fun formatSimReply(pack: JSONObject, sessionId: String, agent: String, userText: String): String {
        val platformKey = if (agent.equals("antigravity", true) || sessionId.contains("agy")) "antigravity" else "codex"
        val template = pack.optJSONObject("simulatedReplies")?.optString(platformKey, "").orEmpty()
            .ifBlank { "**[Offline Demo]** Received:\n\n> %1\$s" }
        val cleanSnippet = userText.trim().replace("\n", " ").take(140)
        return String.format(Locale.getDefault(), template, cleanSnippet)
    }

    fun projectHub(isZh: Boolean): BacklogModels.ProjectHubState =
        OfflineDemoShowcaseData.projectHub(isZh = isZh)

    fun projectHub(context: Context): BacklogModels.ProjectHubState =
        OfflineDemoShowcaseData.projectHub(isZh = resolveLocaleKey(context) == "zh")

    fun slashSnapshot(sessionId: String, isZh: Boolean): SlashSnapshot =
        OfflineDemoShowcaseData.slashSnapshot(sessionId = sessionId, isZh = isZh)

    fun slashSnapshot(sessionId: String, context: Context): SlashSnapshot =
        OfflineDemoShowcaseData.slashSnapshot(sessionId = sessionId, isZh = resolveLocaleKey(context) == "zh")

    fun slashCommandReply(commandName: String, argsText: String, isZh: Boolean): String =
        OfflineDemoShowcaseData.slashCommandReply(commandName = commandName, argsText = argsText, isZh = isZh)

    fun slashCommandReply(commandName: String, argsText: String, context: Context): String =
        OfflineDemoShowcaseData.slashCommandReply(
            commandName = commandName,
            argsText = argsText,
            isZh = resolveLocaleKey(context) == "zh"
        )

    fun demoWorkspaces(): List<String> = OfflineDemoShowcaseData.DEMO_WORKSPACES

    fun demoProjectHandleKeys(): List<String> = OfflineDemoShowcaseData.DEMO_PROJECT_HANDLE_KEYS

    fun demoMetricsSummary(isZh: Boolean): String = OfflineDemoShowcaseData.demoMetricsSummary(isZh)

    fun demoMetricsSummary(context: Context): String =
        OfflineDemoShowcaseData.demoMetricsSummary(resolveLocaleKey(context) == "zh")
}
