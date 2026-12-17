package com.lumi.agentpocket.ext.aistudio

import com.lumi.agentpocket.ui.contract.extension.ExtensionRemoteTurnAction
import com.lumi.agentpocket.ui.contract.extension.ExtensionRemoteTurnTarget
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Default thinking level choices shown in UI when the browser bridge does not enumerate them.
 */
internal val AI_STUDIO_DEFAULT_THINKING_LEVELS: List<String> = listOf("Off", "Low", "Medium", "High")

/**
 * Per-turn metadata attached to AI Studio messages (`message.meta`).
 */
public data class AiStudioTurnMeta(
    val turnIndex: Int?,
    val thoughts: String,
    val thoughtsStreaming: Boolean,
    val actions: Set<String>,
) {
    val hasThoughts: Boolean
        get() = thoughts.isNotBlank()

    val hasAnyAction: Boolean
        get() = actions.isNotEmpty()

    public fun supports(action: AiStudioTurnAction): Boolean = action.wireName in actions
}

/**
 * Toggle states for AI Studio Run Settings tools.
 */
public data class AiStudioToolsConfig(
    val structuredOutputs: Boolean = false,
    val codeExecution: Boolean = false,
    val functionCalling: Boolean = false,
    val googleSearch: Boolean = false,
    val googleMaps: Boolean = false,
    val urlContext: Boolean = false,
)

/**
 * Live Run Settings & System Instructions snapshot for an AI Studio session.
 * Synced via `GET` & `PATCH /api/agents/sessions/:encodedSid/studio-config`.
 */
public data class AiStudioConfigState(
    val sessionId: String,
    val writable: Boolean,
    val systemInstructions: String,
    val modelId: String,
    val availableModels: List<String>,
    val thinkingLevel: String,
    val thinkingLevels: List<String>,
    val temperature: Float?,
    val topP: Float?,
    val maxOutputLength: Int?,
    val tools: AiStudioToolsConfig,
)

/**
 * Supported turn-level remote actions for `POST /api/agents/sessions/:encodedSid/turn-action`.
 */
public enum class AiStudioTurnAction(public val wireName: String, public val label: String) {
    RERUN("rerun", "重 roll"),
    DELETE("delete", "删除此轮"),
    EDIT("edit", "原地改写"),
}

internal fun ExtensionRemoteTurnAction.aiStudioAction(): AiStudioTurnAction = when (this) {
    ExtensionRemoteTurnAction.RERUN -> AiStudioTurnAction.RERUN
    ExtensionRemoteTurnAction.EDIT -> AiStudioTurnAction.EDIT
    ExtensionRemoteTurnAction.DELETE -> AiStudioTurnAction.DELETE
}

/** Immutable fields the user saw and the gateway history exposed when the action was chosen. */
internal data class AiStudioTurnSnapshot(
    val messageId: String,
    val nativeIndex: Int,
    val role: String,
    val fullText: String,
    private val actions: Set<String>,
    private val originalText: String,
    private val operationId: String,
    private val approval: String?,
) : ExtensionRemoteTurnTarget {
    override val supported: Set<ExtensionRemoteTurnAction>
        get() = if (role == "user") {
            setOf(ExtensionRemoteTurnAction.EDIT, ExtensionRemoteTurnAction.DELETE)
        } else {
            ExtensionRemoteTurnAction.entries.toSet()
        }

    override val authorized: Set<ExtensionRemoteTurnAction>
        get() = supported.filterTo(linkedSetOf()) { it.aiStudioAction().wireName in actions }

    fun matches(turns: List<JSONObject>): Boolean =
        turns.getOrNull(findUniqueRow(turns))?.let(::fromWireJson) == this

    fun matches(turns: List<JSONObject>, action: AiStudioTurnAction): Boolean {
        val current = turns.getOrNull(findUniqueRow(turns))?.let(::fromWireJson) ?: return false
        return sameWriteIdentity(current) && current.authorized.any { it.aiStudioAction() == action }
    }

    // The gateway can reuse a message ID derived from its native index.
    fun sameWriteIdentity(current: AiStudioTurnSnapshot): Boolean =
        messageId == current.messageId &&
            nativeIndex == current.nativeIndex &&
            role == current.role &&
            fullText == current.fullText &&
            originalText == current.originalText &&
            operationId == current.operationId &&
            approval == current.approval

    fun findUniqueRow(turns: List<JSONObject>): Int {
        var found = -1
        var nativeMatches = 0
        for ((position, row) in turns.withIndex()) {
            if (row.optString("id", "") == messageId) {
                if (found != -1) return -1
                found = position
            }
            val meta = row.optJSONObject("meta")
            val index = meta?.let { optNonNegativeInt(studioTurnMetaSource(it), "turnIndex", "turn_index") }
            if (index == nativeIndex && ++nativeMatches > 1) return -1
        }
        return found
    }

    companion object {
        fun fromFields(
            messageId: String,
            role: String,
            status: String,
            operationId: String,
            text: String,
            raw: JSONObject?,
            meta: JSONObject?,
        ): AiStudioTurnSnapshot? {
            val id = messageId.takeIf { it.isNotBlank() && !it.startsWith("studio-op-") } ?: return null
            val cleanRole = role.takeIf { it == "user" || it == "assistant" } ?: return null
            if (status != "final") return null
            val resolvedMeta = meta ?: raw?.optJSONObject("meta")
            val turn = parseTurnMeta(resolvedMeta)
            val index = turn.turnIndex ?: return null
            val rawText = raw?.let { optRawString(it, "rawText", "text") } ?: text
            return AiStudioTurnSnapshot(
                messageId = id,
                nativeIndex = index,
                role = cleanRole,
                fullText = text,
                actions = turn.actions,
                originalText = rawText,
                operationId = operationId,
                approval = resolvedMeta?.let { optRawString(it, "approval") },
            )
        }

        fun fromWireJson(row: JSONObject): AiStudioTurnSnapshot? = fromFields(
            messageId = row.optString("id", ""),
            role = row.optString("role", ""),
            status = row.optString("status", "final"),
            operationId = row.optString("operationId", ""),
            text = row.optString("text", ""),
            raw = row,
            meta = row.optJSONObject("meta"),
        )
    }
}

internal data class AiStudioTurnCommand(
    val sessionId: String,
    val operationId: String,
    val action: AiStudioTurnAction,
    val target: AiStudioTurnSnapshot,
    val text: String?,
)

private fun studioTurnMetaSource(meta: JSONObject): JSONObject {
    val hasDirect = meta.has("turnIndex") || meta.has("turn_index") || meta.has("thoughts") ||
        meta.has("thoughtsStreaming") || meta.has("thoughts_streaming") || meta.has("actions")
    return if (hasDirect) meta else meta.optJSONObject("aiStudio") ?: meta.optJSONObject("aistudio") ?: meta
}

/**
 * Parses per-turn AI Studio metadata from a message's `meta` JSON object.
 */
public fun parseTurnMeta(meta: JSONObject?): AiStudioTurnMeta {
    if (meta == null) {
        return AiStudioTurnMeta(
            turnIndex = null,
            thoughts = "",
            thoughtsStreaming = false,
            actions = emptySet(),
        )
    }
    val source = studioTurnMetaSource(meta)

    val turnIndex = optNonNegativeInt(source, "turnIndex", "turn_index")
    val thoughts = optCleanString(source, "thoughts", trim = true)
    val thoughtsStreaming = optBoolean(source, false, "thoughtsStreaming", "thoughts_streaming")
    val actions = parseActionSet(source.optJSONArray("actions") ?: source.optJSONArray("availableActions"))

    return AiStudioTurnMeta(
        turnIndex = turnIndex,
        thoughts = thoughts,
        thoughtsStreaming = thoughtsStreaming,
        actions = actions,
    )
}

/**
 * Parses `GET /api/agents/sessions/:encodedSid/studio-config` response into [AiStudioConfigState].
 */
public fun parseStudioConfig(res: JSONObject, fallbackSessionId: String): AiStudioConfigState {
    val cfg = res.optJSONObject("config")
        ?: res.optJSONObject("studioConfig")
        ?: res

    val sessionId = optCleanString(res, "sessionId", trim = true)
        .ifEmpty { optCleanString(cfg, "sessionId", trim = true) }
        .ifEmpty { fallbackSessionId }

    val writable = optNullableBoolean(res, "writable")
        ?: optNullableBoolean(cfg, "writable")
        ?: false

    val systemInstructions = optRawString(cfg, "systemInstructions", "systemInstruction", "system_instructions")
        ?: optRawString(res, "systemInstructions", "systemInstruction", "system_instructions")
        ?: ""

    val modelId = optCleanString(cfg, "modelId", "model", trim = true)
        .ifEmpty { optCleanString(res, "modelId", "model", trim = true) }

    val availableModels = parseStringList(
        cfg.optJSONArray("availableModels")
            ?: res.optJSONArray("availableModels")
            ?: cfg.optJSONArray("models")
            ?: res.optJSONArray("models"),
    )

    val thinkingLevel = optCleanString(cfg, "thinkingLevel", "thinking", trim = true)
        .ifEmpty { optCleanString(res, "thinkingLevel", "thinking", trim = true) }

    val thinkingLevels = parseStringList(
        cfg.optJSONArray("thinkingLevels")
            ?: res.optJSONArray("thinkingLevels")
            ?: cfg.optJSONArray("availableThinkingLevels")
            ?: res.optJSONArray("availableThinkingLevels"),
    )

    val temperature = optNullableFloat(cfg, "temperature")
        ?: optNullableFloat(res, "temperature")

    val topP = optNullableFloat(cfg, "topP", "top_p")
        ?: optNullableFloat(res, "topP", "top_p")

    val maxOutputLength = optNonNegativeInt(cfg, "maxOutputLength", "maxOutputTokens", "max_output_length")
        ?: optNonNegativeInt(res, "maxOutputLength", "maxOutputTokens", "max_output_length")

    val toolsObj = cfg.optJSONObject("tools") ?: res.optJSONObject("tools")
    val tools = parseToolsConfig(toolsObj)

    return AiStudioConfigState(
        sessionId = sessionId,
        writable = writable,
        systemInstructions = systemInstructions,
        modelId = modelId,
        availableModels = availableModels,
        thinkingLevel = thinkingLevel,
        thinkingLevels = thinkingLevels,
        temperature = temperature,
        topP = topP,
        maxOutputLength = maxOutputLength,
        tools = tools,
    )
}

/**
 * Builds a minimal PATCH payload for `/api/agents/sessions/:encodedSid/studio-config`.
 * Always includes `operationId` plus ONLY fields whose values changed from [before] to [after].
 */
public fun buildStudioConfigPatchBody(
    operationId: String,
    before: AiStudioConfigState,
    after: AiStudioConfigState,
): JSONObject {
    val body = JSONObject()
    body.put("operationId", operationId)

    if (before.systemInstructions != after.systemInstructions) {
        body.put("systemInstructions", after.systemInstructions)
    }
    if (before.modelId != after.modelId && after.modelId.isNotBlank()) {
        body.put("modelId", after.modelId.trim())
    }
    if (before.thinkingLevel != after.thinkingLevel && after.thinkingLevel.isNotBlank()) {
        body.put("thinkingLevel", after.thinkingLevel.trim())
    }
    if (!floatEquals(before.temperature, after.temperature) && after.temperature != null && after.temperature.isFinite()) {
        body.put("temperature", roundTwoDecimals(after.temperature))
    }
    if (!floatEquals(before.topP, after.topP) && after.topP != null && after.topP.isFinite()) {
        body.put("topP", roundTwoDecimals(after.topP))
    }
    if (before.maxOutputLength != after.maxOutputLength && after.maxOutputLength != null && after.maxOutputLength > 0) {
        body.put("maxOutputLength", after.maxOutputLength)
    }

    val toolsDiff = buildToolsPatch(before.tools, after.tools)
    if (toolsDiff.length() > 0) {
        body.put("tools", toolsDiff)
    }

    return body
}

/**
 * Returns true if any editable config field differs between [before] and [after].
 */
public fun hasStudioConfigChanges(before: AiStudioConfigState, after: AiStudioConfigState): Boolean =
    buildStudioConfigPatchBody("", before, after).length() > 1

/**
 * Builds the request body for `POST /api/agents/sessions/:encodedSid/turn-action`.
 */
public fun buildTurnActionBody(
    operationId: String,
    action: AiStudioTurnAction,
    turnIndex: Int,
    text: String? = null,
): JSONObject {
    val body = JSONObject()
        .put("operationId", operationId)
        .put("action", action.wireName)
        .put("turnIndex", turnIndex)
    if (action == AiStudioTurnAction.EDIT) {
        body.put("text", text ?: "")
    } else if (text != null) {
        body.put("text", text)
    }
    return body
}

private fun parseToolsConfig(obj: JSONObject?): AiStudioToolsConfig {
    if (obj == null) return AiStudioToolsConfig()
    return AiStudioToolsConfig(
        structuredOutputs = optBoolean(obj, false, "structuredOutputs", "structured_outputs"),
        codeExecution = optBoolean(obj, false, "codeExecution", "code_execution"),
        functionCalling = optBoolean(obj, false, "functionCalling", "function_calling"),
        googleSearch = optBoolean(obj, false, "googleSearch", "google_search", "googleSearchGrounding"),
        googleMaps = optBoolean(obj, false, "googleMaps", "google_maps"),
        urlContext = optBoolean(obj, false, "urlContext", "url_context"),
    )
}

private fun buildToolsPatch(before: AiStudioToolsConfig, after: AiStudioToolsConfig): JSONObject {
    val diff = JSONObject()
    if (before.structuredOutputs != after.structuredOutputs) {
        diff.put("structuredOutputs", after.structuredOutputs)
    }
    if (before.codeExecution != after.codeExecution) {
        diff.put("codeExecution", after.codeExecution)
    }
    if (before.functionCalling != after.functionCalling) {
        diff.put("functionCalling", after.functionCalling)
    }
    if (before.googleSearch != after.googleSearch) {
        diff.put("googleSearch", after.googleSearch)
    }
    if (before.googleMaps != after.googleMaps) {
        diff.put("googleMaps", after.googleMaps)
    }
    if (before.urlContext != after.urlContext) {
        diff.put("urlContext", after.urlContext)
    }
    return diff
}

private fun parseActionSet(arr: JSONArray?): Set<String> {
    if (arr == null || arr.length() == 0) return emptySet()
    val out = LinkedHashSet<String>(arr.length())
    for (i in 0 until arr.length()) {
        if (arr.isNull(i)) continue
        val value = arr.optString(i, "").trim().lowercase(Locale.ROOT)
        if (value.isNotEmpty()) out.add(value)
    }
    return out
}

private fun parseStringList(arr: JSONArray?): List<String> {
    if (arr == null || arr.length() == 0) return emptyList()
    val seen = LinkedHashSet<String>(arr.length())
    for (i in 0 until arr.length()) {
        if (arr.isNull(i)) continue
        val item = arr.opt(i)
        val raw = when (item) {
            is String -> item
            is JSONObject -> optCleanString(item, "id", "value", "label", "name", trim = true)
            else -> item?.toString().orEmpty()
        }.trim()
        if (raw.isNotEmpty()) seen.add(raw)
    }
    return seen.toList()
}

private fun optRawString(obj: JSONObject, vararg keys: String): String? {
    for (key in keys) {
        if (!obj.has(key) || obj.isNull(key)) continue
        val value = obj.opt(key)
        if (value is String) return value
    }
    return null
}

private fun optCleanString(obj: JSONObject, vararg keys: String, trim: Boolean): String {
    val raw = optRawString(obj, *keys) ?: return ""
    return if (trim) raw.trim() else raw
}

private fun optNullableBoolean(obj: JSONObject, vararg keys: String): Boolean? {
    for (key in keys) {
        if (!obj.has(key) || obj.isNull(key)) continue
        val v = obj.opt(key)
        when (v) {
            is Boolean -> return v
            is String -> when (v.trim().lowercase(Locale.ROOT)) {
                "true" -> return true
                "false" -> return false
            }
        }
    }
    return null
}

private fun optBoolean(obj: JSONObject, defaultValue: Boolean, vararg keys: String): Boolean =
    optNullableBoolean(obj, *keys) ?: defaultValue

private fun optNonNegativeInt(obj: JSONObject, vararg keys: String): Int? {
    for (key in keys) {
        if (!obj.has(key) || obj.isNull(key)) continue
        val v = obj.opt(key)
        val parsed = when (v) {
            is Int -> v
            is Long -> if (v in 0L..Int.MAX_VALUE.toLong()) v.toInt() else null
            is Number -> {
                val d = v.toDouble()
                if (d.isFinite() && d >= 0.0 && d <= Int.MAX_VALUE.toDouble() && d == d.toInt().toDouble()) {
                    d.toInt()
                } else {
                    null
                }
            }
            is String -> v.trim().toIntOrNull()
            else -> null
        }
        if (parsed != null && parsed >= 0) return parsed
    }
    return null
}

private fun optNullableFloat(obj: JSONObject, vararg keys: String): Float? {
    for (key in keys) {
        if (!obj.has(key) || obj.isNull(key)) continue
        val v = obj.opt(key)
        val parsed = when (v) {
            is Number -> v.toDouble().takeIf { it.isFinite() }?.toFloat()
            is String -> v.trim().toFloatOrNull()?.takeIf { it.isFinite() }
            else -> null
        }
        if (parsed != null) return parsed
    }
    return null
}

private fun floatEquals(a: Float?, b: Float?): Boolean {
    if (a == null && b == null) return true
    if (a == null || b == null) return false
    return abs(a - b) < 0.0005f
}

private fun roundTwoDecimals(value: Float): Double =
    (value * 100.0).roundToInt() / 100.0
