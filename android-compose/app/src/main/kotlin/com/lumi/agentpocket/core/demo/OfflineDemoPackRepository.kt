package com.lumi.agentpocket

import android.content.Context
import com.lumi.agentpocket.WorkbenchModels.AccountQuotaOverview
import com.lumi.agentpocket.WorkbenchModels.SessionContextSnapshot
import com.lumi.agentpocket.core.theme.AppLanguage
import com.lumi.agentpocket.core.theme.AppLanguageStore
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import org.json.JSONObject

/**
 * Decoupled, data-driven repository facade for Offline Demo Mode.
 *
 * Loads structured scenario packs from `assets/offline-demo/pack-{en,zh}.json` (with JVM unit-test
 * file fallback) and delegates model materialization to sibling parsers and projection helpers:
 * - [OfflineDemoSessionParser]: sessions, subagents, goals, run progress, queued ops, pending cards
 * - [OfflineDemoWorkbenchFixtures]: accounts, chat messages, tool activities, diffs/docs, settings, search
 * - [OfflineDemoTelemetryProjections]: context snapshots, telemetry, round usage, heatmap, recap
 * - [OfflineDemoShowcaseData]: engineering hub, slash catalog, showcase workspaces & metrics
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

    private fun resolvePackOrLocale(context: Context?, isZh: Boolean?): JSONObject = when {
        isZh != null -> loadPack(isZh)
        context != null -> loadPack(context)
        else -> loadPack(resolveLocaleKey(null) == "zh")
    }

    private fun resolvePackOrDefaultEn(context: Context?, isZh: Boolean?): JSONObject = when {
        isZh != null -> loadPack(isZh)
        context != null -> loadPack(context)
        else -> loadPack(false)
    }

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

    fun sessions(isZh: Boolean): List<PocketModels.SessionItem> =
        OfflineDemoSessionParser.buildSessions(loadPack(isZh))

    fun sessions(context: Context): List<PocketModels.SessionItem> =
        OfflineDemoSessionParser.buildSessions(loadPack(context))

    fun archivedHosts(isZh: Boolean): List<ArchivedHostDescriptor> =
        OfflineDemoSessionParser.buildArchivedHosts(loadPack(isZh))

    fun archivedHosts(context: Context): List<ArchivedHostDescriptor> =
        OfflineDemoSessionParser.buildArchivedHosts(loadPack(context))

    fun archivedSessions(isZh: Boolean): List<ArchivedSessionEntry> =
        OfflineDemoSessionParser.buildArchivedSessions(loadPack(isZh))

    fun archivedSessions(context: Context): List<ArchivedSessionEntry> =
        OfflineDemoSessionParser.buildArchivedSessions(loadPack(context))

    fun accounts(isZh: Boolean): Map<String, AccountQuotaOverview> =
        OfflineDemoWorkbenchFixtures.buildAccounts(loadPack(isZh))

    fun accounts(context: Context): Map<String, AccountQuotaOverview> =
        OfflineDemoWorkbenchFixtures.buildAccounts(loadPack(context))

    fun messages(sessionId: String, isZh: Boolean): List<JSONObject> =
        OfflineDemoWorkbenchFixtures.buildMessages(loadPack(isZh), sessionId)

    fun messages(sessionId: String, context: Context): List<JSONObject> =
        OfflineDemoWorkbenchFixtures.buildMessages(loadPack(context), sessionId)

    fun turnProcess(sessionId: String, isZh: Boolean): TurnProcessDetail =
        OfflineDemoWorkbenchFixtures.buildTurnProcess(loadPack(isZh), sessionId)

    fun turnProcess(sessionId: String, context: Context): TurnProcessDetail =
        OfflineDemoWorkbenchFixtures.buildTurnProcess(loadPack(context), sessionId)

    fun activityDetail(sessionId: String, activityId: String, isZh: Boolean): ToolActivityDetail =
        OfflineDemoWorkbenchFixtures.buildActivityDetail(loadPack(isZh), sessionId, activityId)

    fun activityDetail(sessionId: String, activityId: String, context: Context): ToolActivityDetail =
        OfflineDemoWorkbenchFixtures.buildActivityDetail(loadPack(context), sessionId, activityId)

    fun fileDiff(request: ReaderSheetRequest.ToolChildDiff, context: Context? = null, isZh: Boolean? = null): FileDiffPayload =
        OfflineDemoWorkbenchFixtures.buildFileDiff(resolvePackOrLocale(context, isZh), request)

    fun markdownDoc(request: ReaderSheetRequest.MessageMarkdownDoc, context: Context? = null, isZh: Boolean? = null): MarkdownDocPayload =
        OfflineDemoWorkbenchFixtures.buildMarkdownDoc(resolvePackOrLocale(context, isZh), request)

    fun initialQueuedOperations(sessionId: String, isZh: Boolean): List<QueuedOperationItem> =
        OfflineDemoSessionParser.buildQueuedOps(loadPack(isZh), sessionId)

    fun initialQueuedOperations(sessionId: String, context: Context): List<QueuedOperationItem> =
        OfflineDemoSessionParser.buildQueuedOps(loadPack(context), sessionId)

    fun runProgress(sessionId: String, isZh: Boolean): RunProgressModels.RunProgressSnapshot? =
        OfflineDemoSessionParser.buildRunProgress(loadPack(isZh), sessionId)

    fun runProgress(sessionId: String, context: Context): RunProgressModels.RunProgressSnapshot? =
        OfflineDemoSessionParser.buildRunProgress(loadPack(context), sessionId)

    fun pendingInteractions(isZh: Boolean): List<PendingInteraction> =
        OfflineDemoSessionParser.buildPendingInteractions(loadPack(isZh))

    fun pendingInteractions(context: Context): List<PendingInteraction> =
        OfflineDemoSessionParser.buildPendingInteractions(loadPack(context))

    fun subagentSessions(parentSessionId: String, isZh: Boolean): List<PocketModels.SessionItem> =
        OfflineDemoSessionParser.buildSubagentSessions(loadPack(isZh), parentSessionId)

    fun subagentSessions(parentSessionId: String, context: Context): List<PocketModels.SessionItem> =
        OfflineDemoSessionParser.buildSubagentSessions(loadPack(context), parentSessionId)

    fun contextSnapshot(sessionId: String, agent: String, modelId: String?, context: Context? = null, isZh: Boolean? = null): SessionContextSnapshot =
        OfflineDemoTelemetryProjections.buildContextSnapshot(resolvePackOrLocale(context, isZh), sessionId, agent, modelId)

    fun telemetry(sessionId: String, agent: String, modelId: String?, isZh: Boolean): SessionTelemetryModels.SessionTelemetrySnapshot =
        OfflineDemoTelemetryProjections.buildTelemetry(loadPack(isZh), sessionId, agent, modelId)

    fun telemetry(sessionId: String, agent: String, modelId: String?, context: Context): SessionTelemetryModels.SessionTelemetrySnapshot =
        OfflineDemoTelemetryProjections.buildTelemetry(loadPack(context), sessionId, agent, modelId)

    fun roundUsage(sessionId: String, part: RoundUsagePart, agentScope: String, isZh: Boolean): RoundUsageResponse =
        OfflineDemoTelemetryProjections.buildRoundUsage(loadPack(isZh), sessionId, part, agentScope)

    fun roundUsage(sessionId: String, part: RoundUsagePart, agentScope: String, context: Context): RoundUsageResponse =
        OfflineDemoTelemetryProjections.buildRoundUsage(loadPack(context), sessionId, part, agentScope)

    fun usageHeatmap(days: Int = 28, isZh: Boolean = false): UsageHeatmapSnapshot =
        OfflineDemoTelemetryProjections.buildUsageHeatmap(loadPack(isZh), days)

    fun usageHeatmap(days: Int = 28, context: Context): UsageHeatmapSnapshot =
        OfflineDemoTelemetryProjections.buildUsageHeatmap(loadPack(context), days)

    fun usageRecap(period: String, isZh: Boolean): UsageRecapSnapshot =
        OfflineDemoTelemetryProjections.buildUsageRecap(loadPack(isZh), period)

    fun usageRecap(period: String, context: Context): UsageRecapSnapshot =
        OfflineDemoTelemetryProjections.buildUsageRecap(loadPack(context), period)

    fun modelSettings(sessionId: String, agent: String, isZh: Boolean): SessionCapabilities.ModelSettingsState =
        OfflineDemoWorkbenchFixtures.buildModelSettings(loadPack(isZh), sessionId, agent)

    fun modelSettings(sessionId: String, agent: String, context: Context): SessionCapabilities.ModelSettingsState =
        OfflineDemoWorkbenchFixtures.buildModelSettings(loadPack(context), sessionId, agent)

    fun codexPermissions(context: Context? = null, isZh: Boolean? = null): CodexSessionPermissionsSnapshot =
        OfflineDemoWorkbenchFixtures.buildCodexPermissions(resolvePackOrDefaultEn(context, isZh))

    fun antigravityPermissions(context: Context? = null, isZh: Boolean? = null): AntigravityPlatformPermissionsSnapshot =
        OfflineDemoWorkbenchFixtures.buildAntigravityPermissions(resolvePackOrDefaultEn(context, isZh))

    fun simulatedReply(sessionId: String, agent: String, userText: String, isZh: Boolean): String =
        OfflineDemoWorkbenchFixtures.formatSimReply(loadPack(isZh), sessionId, agent, userText)

    fun simulatedReply(sessionId: String, agent: String, userText: String, context: Context): String =
        OfflineDemoWorkbenchFixtures.formatSimReply(loadPack(context), sessionId, agent, userText)

    fun searchSessions(query: String, isZh: Boolean): List<PocketModels.SessionItem> =
        OfflineDemoWorkbenchFixtures.filterDemoSessions(sessions(isZh), query)

    fun searchSessions(query: String, context: Context): List<PocketModels.SessionItem> =
        OfflineDemoWorkbenchFixtures.filterDemoSessions(sessions(context), query)

    fun searchMessages(
        sessionId: String,
        query: String,
        limit: Int = 30,
        isZh: Boolean
    ): ChatRemoteSearchState =
        OfflineDemoWorkbenchFixtures.buildDemoMessageSearch(sessionId, messages(sessionId, isZh), query, limit)

    fun searchMessages(
        sessionId: String,
        query: String,
        limit: Int = 30,
        context: Context,
        extraMessages: List<JSONObject>? = null
    ): ChatRemoteSearchState = OfflineDemoWorkbenchFixtures.buildDemoMessageSearch(
        sessionId = sessionId,
        rawMessages = extraMessages?.takeIf { it.isNotEmpty() } ?: messages(sessionId, context),
        rawQuery = query,
        limit = limit
    )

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
