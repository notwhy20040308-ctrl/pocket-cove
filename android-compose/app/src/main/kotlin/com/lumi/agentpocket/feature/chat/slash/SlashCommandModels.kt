package com.lumi.agentpocket

import org.json.JSONObject
import java.util.UUID

data class SlashCatalogHint(val session: String, val scope: String, val revision: String, val availability: String) {
    companion object {
        internal fun forSession(session: String, hint: SlashCatalogHint?): SlashCatalogHint =
            hint?.takeIf { it.session == session } ?: SlashCatalogHint(session, "", "", "unknown")

        internal fun read(session: String, body: JSONObject?): SlashCatalogHint? {
            if (body == null) return null
            body.optJSONObject("slashCatalog")?.let { return readScope(session, it) }
            if (!body.has("slashCatalogRevision")) return null
            val revision = if (body.isNull("slashCatalogRevision")) "" else body.optString("slashCatalogRevision")
            return SlashCatalogHint(session, "", revision, "unknown")
        }
        internal fun readScope(session: String, data: JSONObject): SlashCatalogHint? {
            val scope = data.optString("scopeId").takeIf { it.isNotBlank() } ?: return null
            return SlashCatalogHint(session, scope, if (data.isNull("catalogRevision")) "" else data.optString("catalogRevision"),
                data.optString("availability", "available"))
        }
    }
}

internal enum class SlashCategory(val label: String) {
    ALL("全部"),
    FREQUENT("常用"),
    PLATFORM("平台"),
    LOCAL("本地"),
    SKILL("技能"),
    WORKFLOW("工作流"),
    PROMPT("提示词")
}

internal enum class SlashSyncState {
    IDLE,
    LOADING,
    READY,
    ROUTE_UNSUPPORTED,
    ERROR
}

internal data class SlashSyncStatus(
    val state: SlashSyncState = SlashSyncState.IDLE,
    val detail: String = ""
)

internal data class SlashSyncOutcome(
    val snapshot: SlashSnapshot?,
    val status: SlashSyncStatus
)

internal fun shouldAutoRetrySlashSync(
    paletteVisible: Boolean,
    online: Boolean,
    hasSnapshot: Boolean,
    syncStatus: SlashSyncStatus
): Boolean = paletteVisible && online && !hasSnapshot &&
    syncStatus.state in setOf(SlashSyncState.IDLE, SlashSyncState.ERROR, SlashSyncState.ROUTE_UNSUPPORTED)

internal enum class SlashTriggerDecision {
    INSERT_SLASH,
    EXPAND,
    COLLAPSE,
    NO_OP
}

internal val SLASH_PINNED_NAMES = listOf(
    "compact", "plan", "model", "outline", "boost", "goal",
    "grill-me", "teamwork", "browser", "schedule", "learn", "status", "review"
)

private val SLASH_PINNED_INDEX = SLASH_PINNED_NAMES.withIndex().associate { it.value to it.index }

internal data class SlashCommand(
    val id: String, val name: String, val description: String, val source: String = "builtin",
    val kind: String = "client_local", val revision: String = "", val args: String = "none",
    val required: Boolean = false, val confirm: Boolean = false, val aliases: List<String> = emptyList()
) {
    val local get() = kind == "client_local"
    val executable get() = local || (kind == "rpc_action" && args in setOf("text", "none"))
    val isSkill get() = !local && source == "skill"
    val isWorkflow get() = !local && source == "workflow"
    val isPrompt get() = !local && source == "prompt"
    val isPlatform get() = !local && !isSkill && !isWorkflow && !isPrompt
    val isPinned get() = name.lowercase() in SLASH_PINNED_INDEX
    val badge get() = when {
        local -> "本地"
        source == "workflow" -> "工作流"
        source == "prompt" -> "提示词"
        source == "skill" -> "技能"
        else -> "原生"
    }

    companion object {
        val builtins = listOf(
            SlashCommand("session.model", "model", "模型与思考档位", aliases = listOf("切换模型", "推理")),
            SlashCommand("chat.outline", "outline", "会话目录", aliases = listOf("大纲", "导航"))
        )
        fun parse(row: JSONObject): SlashCommand? {
            val kind = row.optString("executionKind")
            val id = row.optString("id")
            val name = row.optString("name")
            val builtin = builtins.find { it.id == id }
            if (kind == "client_local") return builtin?.takeIf { it.name == name }
            if (builtin != null) return null
            val revision = row.optString("entryRevision")
            if (id.isBlank() || name.isBlank() || name.any(Char::isWhitespace) || revision.isBlank()) return null
            val aliases = row.optJSONArray("aliases")
            return SlashCommand(id, name, row.optString("description"), row.optString("source"), kind, revision,
                row.optString("argsSpec", "none"), row.optBoolean("requiresArgs"), row.optBoolean("confirmNeeded"),
                List(aliases?.length() ?: 0) { aliases!!.optString(it) })
        }
        fun merged(catalog: List<SlashCommand>?): List<SlashCommand> {
            if (catalog == null) return builtins
            val ids = catalog.mapTo(mutableSetOf()) { it.id }
            return (builtins.filter { it.id in ids } + catalog.filterNot { it.local }).distinctBy { it.id }
        }
    }
}

internal fun slashPinnedRank(command: SlashCommand): Int {
    val pinned = SLASH_PINNED_INDEX[command.name.lowercase()]
    if (pinned != null) {
        return if (command.local || command.isPlatform) pinned else 100 + pinned
    }
    return if (command.isPlatform) 1_000 else 2_000
}

internal fun slashAvailableCategories(commands: List<SlashCommand>): List<SlashCategory> {
    val hasPlatform = commands.any { it.isPlatform }
    val hasLocal = commands.any { it.local }
    val hasSkill = commands.any { it.isSkill }
    val hasWorkflow = commands.any { it.isWorkflow }
    val hasPrompt = commands.any { it.isPrompt }
    val groupCount = listOf(hasLocal, hasPlatform, hasSkill, hasWorkflow, hasPrompt).count { it }
    if (groupCount < 2) return emptyList()
    val pinnedCount = commands.count { it.isPinned }
    return buildList {
        add(SlashCategory.ALL)
        if (pinnedCount in 1 until commands.size) add(SlashCategory.FREQUENT)
        if (hasPlatform) add(SlashCategory.PLATFORM)
        if (hasLocal) add(SlashCategory.LOCAL)
        if (hasSkill) add(SlashCategory.SKILL)
        if (hasWorkflow) add(SlashCategory.WORKFLOW)
        if (hasPrompt) add(SlashCategory.PROMPT)
    }
}

internal fun slashFilterCategory(commands: List<SlashCommand>, category: SlashCategory): List<SlashCommand> = when (category) {
    SlashCategory.ALL -> commands
    SlashCategory.FREQUENT -> commands.filter { it.isPinned }
    SlashCategory.PLATFORM -> commands.filter { it.isPlatform }
    SlashCategory.LOCAL -> commands.filter { it.local }
    SlashCategory.SKILL -> commands.filter { it.isSkill }
    SlashCategory.WORKFLOW -> commands.filter { it.isWorkflow }
    SlashCategory.PROMPT -> commands.filter { it.isPrompt }
}

internal fun resolveSlashTrigger(
    currentText: String,
    paletteVisible: Boolean,
    hasAttachments: Boolean = false,
    hasBanner: Boolean = false
): SlashTriggerDecision {
    if (hasAttachments || hasBanner) return SlashTriggerDecision.NO_OP
    if (currentText.isBlank()) return SlashTriggerDecision.INSERT_SLASH
    val token = slashToken(currentText)
    if (token != null && !token.contains('/') && !currentText.contains('\n')) {
        return if (paletteVisible) SlashTriggerDecision.COLLAPSE else SlashTriggerDecision.EXPAND
    }
    return SlashTriggerDecision.NO_OP
}

internal fun slashToken(text: String): String? =
    text.takeIf { it.startsWith("/") && !it.startsWith("//") }?.drop(1)?.takeWhile { !it.isWhitespace() }

private fun String.matchesSubsequence(query: String): Boolean {
    var cursor = 0
    for (character in this) {
        if (cursor == query.length) break
        if (character.equals(query[cursor], ignoreCase = true)) cursor++
    }
    return cursor == query.length
}

internal fun slashMatches(commands: List<SlashCommand>, token: String): List<SlashCommand> {
    if (token.isEmpty()) {
        return commands.sortedBy(::slashPinnedRank)
    }
    val direct = mutableListOf<Triple<Int, Int, SlashCommand>>()
    val fallback = mutableListOf<Triple<Int, Int, SlashCommand>>()
    for (command in commands) {
        val isNamespaced = ':' in command.name
        val namespacedTail = if (isNamespaced) command.name.substringAfterLast(':') else ""
        val directScore = when {
            command.name.equals(token, ignoreCase = true) -> 0
            command.aliases.any { it.equals(token, ignoreCase = true) } -> 1
            isNamespaced && namespacedTail.equals(token, ignoreCase = true) -> 1
            command.name.startsWith(token, ignoreCase = true) -> 2
            command.aliases.any { it.startsWith(token, ignoreCase = true) } -> 3
            isNamespaced && namespacedTail.startsWith(token, ignoreCase = true) -> 3
            command.name.contains(token, ignoreCase = true) -> 4
            command.aliases.any { it.contains(token, ignoreCase = true) } -> 5
            else -> -1
        }
        if (directScore >= 0) {
            direct.add(Triple(directScore, slashPinnedRank(command), command))
            continue
        }
        val isPluginSkill = command.isSkill && isNamespaced
        val fallbackScore = when {
            isPluginSkill -> -1
            command.name.matchesSubsequence(token) -> 6
            command.description.contains(token, ignoreCase = true) -> 7
            else -> -1
        }
        if (fallbackScore >= 0) {
            fallback.add(Triple(fallbackScore, slashPinnedRank(command), command))
        }
    }
    val candidates = if (direct.isNotEmpty()) direct else fallback
    return candidates
        .sortedWith(compareBy<Triple<Int, Int, SlashCommand>> { it.first }.thenBy { it.second })
        .map { it.third }
}

internal data class SlashSnapshot(val scope: String, val revision: String, val etag: String, val rows: List<SlashCommand>)

internal data class SlashIntent(val sid: String, val name: String, val body: JSONObject) {
    val id: String get() = body.getString("operationId")
    companion object {
        fun create(sid: String, snapshot: SlashSnapshot, command: SlashCommand, text: String): SlashIntent {
            val args = JSONObject()
            if (command.args == "text" && text.isNotBlank()) args.put("text", text)
            return SlashIntent(sid, command.name, JSONObject().put("operationId", UUID.randomUUID().toString())
                .put("commandId", command.id).put("scopeId", snapshot.scope)
                .put("expectedCatalogRevision", snapshot.revision).put("expectedEntryRevision", command.revision).put("args", args))
        }
    }
}
