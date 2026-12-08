package com.lumi.agentpocket

import android.content.Context
import androidx.annotation.StringRes
import com.lumi.agentpocket.R
import java.util.Locale

/**
 * Capability-driven UI resolution for session controls, v1.0 long-session outline anchors,
 * edit-and-resend gating, and gateway metrics formatting.
 */
object SessionCapabilities {
    private val ACTIVE_STATUSES = setOf("running", "waiting", "queued", "streaming", "in_progress")

    enum class StopAction(
        val label: String,
        val contentDesc: String,
        @StringRes val labelRes: Int = 0,
        @StringRes val contentDescRes: Int = 0
    ) {
        NONE("", "", 0, 0),
        EMERGENCY_STOP(
            "急停",
            "露米紧急中断",
            R.string.settings_stop_emergency,
            R.string.settings_stop_emergency_desc
        ),
        INTERRUPT_TURN(
            "中断",
            "中断当前轮次",
            R.string.settings_stop_interrupt,
            R.string.settings_stop_interrupt_desc
        )
    }

    fun resolveStopAction(capabilities: Collection<String>?, chatStatus: String?): StopAction {
        val st = chatStatus?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (st !in ACTIVE_STATUSES) return StopAction.NONE
        val caps = capabilities ?: return StopAction.NONE
        return when {
            "interruptTurn" in caps -> StopAction.INTERRUPT_TURN
            "emergencyStop" in caps -> StopAction.EMERGENCY_STOP
            else -> StopAction.NONE
        }
    }

    fun supportsSessionOutline(capabilities: Collection<String>?): Boolean =
        capabilities != null && "sessionOutline" in capabilities

    fun supportsEditAndResend(capabilities: Collection<String>?): Boolean =
        capabilities != null && ("editAndResend" in capabilities || "rewindTurn" in capabilities)

    fun supportsModelSettings(capabilities: Collection<String>?): Boolean =
        capabilities != null && "modelSettings" in capabilities

    fun supportsAccountQuota(capabilities: Collection<String>?): Boolean =
        capabilities != null && ("accountQuota" in capabilities || "accountOverview" in capabilities)

    fun supportsSessionContext(capabilities: Collection<String>?): Boolean =
        capabilities != null && ("sessionContext" in capabilities || "contextUsage" in capabilities)

    fun supportsSessionTelemetry(capabilities: Collection<String>?): Boolean =
        capabilities != null && ("sessionTelemetry" in capabilities || "sessionContext" in capabilities)

    fun supportsCancelQueued(capabilities: Collection<String>?): Boolean =
        capabilities != null && "cancelQueued" in capabilities

    data class ThinkingOption(
        val value: String,
        val label: String
    )

    data class ModelOption(
        val id: String,
        val label: String,
        val thinking: List<ThinkingOption>,
        val defaultThinking: String? = null,
        val inputTypes: List<String> = emptyList(),
        val contextWindowTokens: Long? = null,
        val availability: String = "available",
        val baseModel: String = "",
        val thinkingLevel: String = "",
        val thinkingLabel: String = ""
    )

    data class LastExecutionModel(
        val modelId: String,
        val thinking: String = "",
        val observedAt: String = ""
    )

    data class ModelSettingsControls(
        val model: String = "select",
        val thinking: String = "select"
    )

    data class ProfileVariant(
        val optionId: String,
        val effortLabel: String,
        val effortKey: String
    )

    data class ProfileFamilyGroup(
        val familyLabel: String,
        val variants: List<ProfileVariant>
    )

    data class ModelSettingsState(
        val sessionId: String,
        val revision: String,
        val scope: String,
        val effective: String,
        val provider: String,
        val currentModelId: String,
        val currentThinking: String,
        val options: List<ModelOption>,
        val writable: Boolean,
        val availability: String = if (writable) "available" else "read_only",
        val controls: ModelSettingsControls = ModelSettingsControls(),
        val lastExecution: LastExecutionModel? = null
    )

    fun parseModelSettings(json: org.json.JSONObject, fallbackSessionId: String = ""): ModelSettingsState? {
        val cur = json.optJSONObject("current") ?: return null
        val curModel = if (cur.isNull("modelId")) "" else cur.optString("modelId", "").trim()
        val curThinking = if (cur.isNull("thinking")) "" else cur.optString("thinking", "").trim()
        val optsArr = json.optJSONArray("options")
        val opts = ArrayList<ModelOption>()
        if (optsArr != null) {
            for (i in 0 until optsArr.length()) {
                val o = optsArr.optJSONObject(i) ?: continue
                val id = if (o.isNull("id")) "" else o.optString("id", "").trim()
                if (id.isEmpty()) continue
                val label = (if (o.isNull("label")) id else o.optString("label", id)).ifBlank { id }
                val tArr = o.optJSONArray("thinking")
                val tList = ArrayList<ThinkingOption>()
                if (tArr != null) {
                    for (j in 0 until tArr.length()) {
                        val t = tArr.optJSONObject(j) ?: continue
                        val v = if (t.isNull("value")) "" else t.optString("value", "").trim()
                        if (v.isEmpty()) continue
                        val tl = (if (t.isNull("label")) v else t.optString("label", v)).ifBlank { v }
                        tList.add(ThinkingOption(v, tl))
                    }
                }
                val defT = if (o.isNull("defaultThinking")) null else o.optString("defaultThinking", "").ifBlank { null }
                val inArr = o.optJSONArray("inputTypes")
                val inTypes = ArrayList<String>()
                if (inArr != null) {
                    for (k in 0 until inArr.length()) {
                        val itStr = inArr.optString(k, "").trim()
                        if (itStr.isNotEmpty()) inTypes.add(itStr)
                    }
                }
                val ctxWin = if (o.has("contextWindowTokens") && !o.isNull("contextWindowTokens")) o.optLong("contextWindowTokens", 0L).takeIf { it > 0L } else null
                val avail = if (o.isNull("availability")) "available" else o.optString("availability", "available").ifBlank { "available" }
                fun field(name: String) = (o.opt(name) as? String).orEmpty().trim()
                opts.add(ModelOption(id, label, tList, defT, inTypes, ctxWin, avail,
                    baseModel = field("baseModel"), thinkingLevel = field("thinkingLevel"), thinkingLabel = field("thinkingLabel")))
            }
        }
        val writable = json.optBoolean("writable", false)
        val availability = if (json.isNull("availability")) {
            if (writable) "available" else if (opts.isEmpty()) "unsupported" else "read_only"
        } else {
            json.optString("availability", "").trim().ifBlank {
                if (writable) "available" else "read_only"
            }
        }
        val ctrlObj = json.optJSONObject("controls")
        val controls = ModelSettingsControls(
            model = ctrlObj?.optString("model", "")?.trim()?.ifBlank { null }
                ?: if (writable) "select" else if (opts.isNotEmpty()) "read_only" else "unsupported",
            thinking = ctrlObj?.optString("thinking", "")?.trim()?.ifBlank { null }
                ?: if (opts.any { it.thinking.isNotEmpty() }) "select" else "unsupported"
        )
        val lastExecObj = json.optJSONObject("lastExecution")
        val lastExecution = if (lastExecObj != null) {
            val lm = if (lastExecObj.isNull("modelId")) "" else lastExecObj.optString("modelId", "").trim()
            val lt = if (lastExecObj.isNull("thinking")) "" else lastExecObj.optString("thinking", "").trim()
            val lo = if (lastExecObj.isNull("observedAt")) "" else lastExecObj.optString("observedAt", "").trim()
            if (lm.isNotEmpty() || lt.isNotEmpty()) LastExecutionModel(lm, lt, lo) else null
        } else null

        return ModelSettingsState(
            sessionId = (if (json.isNull("sessionId")) fallbackSessionId else json.optString("sessionId", fallbackSessionId)).ifBlank { fallbackSessionId },
            revision = if (json.isNull("revision")) "" else json.optString("revision", "").trim(),
            scope = (if (json.isNull("scope")) "session" else json.optString("scope", "session")).trim().ifBlank { "session" },
            effective = if (json.isNull("effective")) "" else json.optString("effective", "").trim(),
            provider = if (json.isNull("provider")) "" else json.optString("provider", "").trim(),
            currentModelId = curModel,
            currentThinking = curThinking,
            options = opts,
            writable = writable,
            availability = availability,
            controls = controls,
            lastExecution = lastExecution
        )
    }

    private val PROFILE_LABEL_REGEX = Regex("""^(.+?)\s*\(([^()]+)\)\s*$""")
    private val EFFORT_RANK = mapOf(
        "none" to -2,
        "off" to -2,
        "minimal" to 0,
        "min" to 0,
        "low" to 1,
        "medium" to 2,
        "med" to 2,
        "high" to 3,
        "xhigh" to 4,
        "extra_high" to 4,
        "extra high" to 4,
        "max" to 5,
        "ultra" to 6,
        "auto" to 7,
        "dynamic" to 7
    )

    private val PROFILE_MODEL_SEPARATOR = Regex("""[^\p{L}\p{N}]+""")
    private fun profileModelKey(value: String) = value.lowercase(Locale.ROOT).replace(PROFILE_MODEL_SEPARATOR, "-").trim('-')

    private fun profileVariant(opt: ModelOption): Pair<String, ProfileVariant> {
        val needLegacy = opt.baseModel.isBlank() || (opt.thinkingLevel.isBlank() && opt.baseModel != opt.label)
        val legacy = if (needLegacy) PROFILE_LABEL_REGEX.matchEntire(opt.label.trim()) else null
        val family = opt.baseModel.ifBlank { legacy?.groupValues?.get(1)?.trim() ?: opt.label }
        val level = opt.thinkingLevel.ifBlank { legacy?.groupValues?.get(2)?.trim().orEmpty() }
        val label = opt.thinkingLabel.ifBlank { SessionTelemetryModels.thinkingEffortLabel(level) }
        return family to ProfileVariant(opt.id, label, level.lowercase(Locale.ROOT))
    }

    /**
     * Groups profile-style options (e.g. `Gemini 4 Neon (High)`, `Gemini 4 Neon (Medium)`)
     * into Model Family -> Thinking/Tier variant lists so mobile UI stays clean and scannable.
     */
    fun groupProfileOptions(options: List<ModelOption>): List<ProfileFamilyGroup> {
        val grouped = LinkedHashMap<String, MutableList<ProfileVariant>>()
        for (opt in options) {
            val (family, variant) = profileVariant(opt)
            grouped.getOrPut(family) { mutableListOf() }.add(variant)
        }
        return grouped.map { (family, variants) ->
            val sorted = variants.sortedWith(
                compareBy<ProfileVariant> { EFFORT_RANK[it.effortKey] ?: 99 }
            )
            ProfileFamilyGroup(familyLabel = family, variants = sorted)
        }
    }

    /**
     * Resolves the best active option ID when `currentModelId` is populated or inferred from `lastExecution`
     * (e.g. Antigravity returns `lastExecution = { modelId: "gemini-4-neon", thinking: "high" }`).
     */
    fun resolveActiveProfileOptionId(ms: ModelSettingsState): String {
        if (ms.currentModelId.isNotBlank()) return ms.currentModelId
        val last = ms.lastExecution ?: return ""
        val normModel = last.modelId.trim().lowercase(Locale.ROOT)
        val normThink = last.thinking.trim().lowercase(Locale.ROOT)
        if (normModel.isEmpty()) return ""
        val familyKey = profileModelKey(normModel)
        val family = ms.options.filter { it.baseModel.isNotEmpty() && profileModelKey(it.baseModel) == familyKey }
        if (normThink.isNotEmpty()) {
            family.firstOrNull { it.thinkingLevel.equals(normThink, ignoreCase = true) }?.let { return it.id }
            val combined = "$normModel-$normThink"
            ms.options.firstOrNull { it.id.equals(combined, ignoreCase = true) }?.let { return it.id }
        }
        ms.options.firstOrNull { it.id.equals(normModel, ignoreCase = true) }?.let { return it.id }
        if (normThink.isEmpty()) family.singleOrNull()?.let { return it.id }
        ms.options.firstOrNull { it.baseModel.isEmpty() && it.id.lowercase(Locale.ROOT).startsWith("$normModel-") }?.let { return it.id }
        return ""
    }

    /**
     * Resolves initial draft `(modelId, thinking)` for model/thinking selector sheets.
     * For profile-based thinking platforms (`controls.thinking == "profile"`, e.g. Antigravity),
     * thinking effort is encoded inside the option ID itself so `draftThinking` stays blank.
     */
    fun resolveDraftModelSelection(ms: ModelSettingsState): Pair<String, String> {
        val draftModelId = resolveActiveProfileOptionId(ms)
        val isProfile = ms.controls.thinking == "profile"
        val draftThinking = if (isProfile) {
            ""
        } else {
            ms.currentThinking.ifBlank { ms.lastExecution?.thinking.orEmpty() }
        }
        return draftModelId to draftThinking
    }

    /**
     * Builds the `PATCH /model-settings` JSON payload for both profile-based platforms (Antigravity)
     * and separate model+thinking platforms (Codex).
     * Always includes `modelId` for profile-based platforms when non-blank so PATCH never degrades
     * into an empty `{"revision": "..."}` 422 payload.
     */
    fun buildModelSettingsPatchBody(
        ms: ModelSettingsState,
        modelId: String,
        thinking: String,
        baseRevision: String,
        baseModelId: String,
        baseThinking: String
    ): org.json.JSONObject {
        val selectedOpt = ms.options.firstOrNull { it.id == modelId }
        val isProfileThinking = ms.controls.thinking == "profile" ||
            (selectedOpt != null && selectedOpt.thinking.isEmpty())
        val body = org.json.JSONObject().put("revision", baseRevision)
        if (modelId.isNotBlank() && (isProfileThinking || modelId != baseModelId || thinking == baseThinking)) {
            body.put("modelId", modelId)
        }
        if (!isProfileThinking && thinking.isNotBlank()) {
            body.put("thinking", thinking)
        }
        return body
    }

    fun isRelayRouteBlocked(errorMessage: String?): Boolean {
        val msg = errorMessage?.trim().orEmpty()
        if (msg.isEmpty()) return false
        return msg.contains("此入口用于查看会话和发文字消息") || msg.contains("RELAY_ROUTE", ignoreCase = true)
    }

    fun resolveThinkingForModel(option: ModelOption?, currentThinking: String): String {
        if (option == null || option.thinking.isEmpty()) return currentThinking
        if (option.thinking.any { it.value == currentThinking }) return currentThinking
        if (!option.defaultThinking.isNullOrBlank() && option.thinking.any { it.value == option.defaultThinking }) {
            return option.defaultThinking
        }
        return option.thinking.first().value
    }

    fun scopeDescription(scope: String): String = when (scope.trim().lowercase(Locale.ROOT)) {
        "runtime" -> "露米网页与 QQ 的后续回复一起生效"
        "gateway" -> "应用于当前会话"
        else -> "此会话的后续回复"
    }

    @StringRes
    fun scopeDescriptionRes(scope: String): Int = when (scope.trim().lowercase(Locale.ROOT)) {
        "runtime" -> R.string.settings_scope_runtime
        "gateway" -> R.string.settings_scope_gateway
        else -> R.string.settings_scope_session
    }

    fun formatModelSheetSubtitle(agent: String, ms: ModelSettingsState? = null): String {
        val platform = when (agent.trim().lowercase(Locale.ROOT)) {
            "antigravity" -> "Antigravity"
            "codex" -> "Codex"
            "lumi" -> "露米"
            "aistudio" -> "AI Studio"
            "apm" -> "APM"
            else -> agent.trim().ifBlank { "当前平台" }
        }
        return if (ms != null && !ms.writable) "$platform · 只读" else platform
    }

    fun formatModelSheetSubtitle(context: Context, agent: String, ms: ModelSettingsState? = null): String {
        val platform = when (agent.trim().lowercase(Locale.ROOT)) {
            "antigravity" -> context.getString(R.string.settings_agent_antigravity)
            "codex" -> context.getString(R.string.settings_agent_codex)
            "lumi" -> context.getString(R.string.settings_agent_lumi)
            "aistudio" -> context.getString(R.string.settings_agent_aistudio)
            "apm" -> context.getString(R.string.settings_agent_apm)
            else -> agent.trim().ifBlank { context.getString(R.string.settings_platform_current) }
        }
        return if (ms != null && !ms.writable) {
            context.getString(R.string.settings_platform_readonly_fmt, platform)
        } else {
            platform
        }
    }

    fun formatModelSettingsBadge(ms: ModelSettingsState): String {
        val resolvedId = resolveActiveProfileOptionId(ms)
        val opt = resolvedId.takeIf { it.isNotBlank() }?.let { id -> ms.options.firstOrNull { it.id == id } }
        if (opt != null && (opt.baseModel.isNotBlank() || opt.thinkingLevel.isNotBlank() || opt.thinkingLabel.isNotBlank())) {
            val (family, variant) = profileVariant(opt)
            val cleanFamily = humanizeModelSlug(family)
            return if (variant.effortLabel.isBlank()) cleanFamily else "$cleanFamily · ${variant.effortLabel}"
        }
        val modelLbl = opt?.label
            ?: ms.currentModelId.takeIf { it.isNotBlank() }
            ?: ms.lastExecution?.modelId?.takeIf { it.isNotBlank() }
            ?: ""
        if (modelLbl.isBlank()) return ""
        val canFallbackLastExecutionThinking = ms.lastExecution != null && (
            ms.currentModelId.isBlank() ||
                ms.lastExecution.modelId.equals(ms.currentModelId, ignoreCase = true)
            )
        val rawThink = ms.currentThinking.ifBlank {
            // If option label already embeds "(High)"/"(Medium)" etc., don't duplicate thinking suffix
            if (opt != null && PROFILE_LABEL_REGEX.matches(opt.label.trim())) {
                ""
            } else if (canFallbackLastExecutionThinking) {
                ms.lastExecution.thinking
            } else {
                ""
            }
        }
        val rawThinkLbl = opt?.thinking?.firstOrNull { it.value == rawThink }?.label
            ?: rawThink
        val thinkLbl = SessionTelemetryModels.thinkingEffortLabel(rawThinkLbl)
        val rawBadge = if (thinkLbl.isNotBlank()) "$modelLbl · $thinkLbl" else modelLbl
        return formatCompactModelBadge(rawBadge)
    }

    private const val EFFORT_TOKEN_PATTERN =
        """Minimal|Min|Low|Medium|Med|High|XHigh|Extra[_ ]High|Max|Ultra|Off|None|Auto|Dynamic|极低|最少|低|中|高|极高|最高|超强|关闭|自动"""
    private const val SPACE_TRAILING_EFFORT_PATTERN =
        """XHigh|Extra[_ ]High|Minimal|Low|Medium|High"""
    private val COMPACT_PAREN_TIER_REGEX = Regex("""^(.*?)\s*\(($EFFORT_TOKEN_PATTERN)\)\s*$""", RegexOption.IGNORE_CASE)
    private val COMPACT_DOT_TIER_REGEX = Regex("""^(.*?)\s*·\s*($EFFORT_TOKEN_PATTERN)\s*$""", RegexOption.IGNORE_CASE)
    private val COMPACT_TIERED_SUFFIX_REGEX = Regex("""^(.*?)\s+Tiered\s+($EFFORT_TOKEN_PATTERN)\s*$""", RegexOption.IGNORE_CASE)
    private val COMPACT_SPACE_EFFORT_SUFFIX_REGEX = Regex("""^(.*?)\s+($SPACE_TRAILING_EFFORT_PATTERN)\s*$""", RegexOption.IGNORE_CASE)
    private val RAW_MODEL_SLUG_REGEX = Regex("""^(?:models/)?[a-z0-9]+(?:[-_][a-z0-9.]+)+$""")
    private val SHORT_VERSION_INT_REGEX = Regex("""^\d{1,2}$""")
    private val VERSION_TOKEN_REGEX = Regex("""^\d+(?:\.\d+)*[a-z]?$""")
    private val PARAM_SIZE_REGEX = Regex("""^\d+b$""")
    private val MODEL_BRAND_TOKENS = mapOf(
        "gpt" to "GPT",
        "gemini" to "Gemini",
        "claude" to "Claude",
        "deepseek" to "DeepSeek",
        "glm" to "GLM",
        "ai" to "AI",
        "api" to "API",
        "oss" to "OSS"
    )

    /**
     * Returns true only when the user can actually switch models from the chat top bar dropdown (`▾`).
     * Read-only / unavailable sessions (such as subagent views with `writable == false`) hide the misleading arrow.
     */
    fun canSwitchModelSelector(ms: ModelSettingsState?, agent: String?): Boolean {
        if (ChatPlatformRegistry.Native.resolve(agent).opensRemoteModelControls) return true
        return ms?.writable == true && !ms.availability.equals("unavailable", ignoreCase = true)
    }

    /**
     * Converts raw lowercase hyphen/underscore model slugs (e.g. `gemini-4-neon`, `gpt-6.2-astra`,
     * `claude-opus-4-6`) into clean human-readable display labels (`Gemini 4 Neon`, `GPT-6.2 Astra`,
     * `Claude Opus 4.6`) while leaving existing mixed-case or Chinese display labels untouched.
     */
    internal fun humanizeModelSlug(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || !RAW_MODEL_SLUG_REGEX.matches(trimmed)) return trimmed
        val withoutPrefix = trimmed.removePrefix("models/")
        val rawTokens = withoutPrefix.split('-', '_').filter { it.isNotEmpty() }
        if (rawTokens.size < 2) return trimmed

        val mergedTokens = ArrayList<String>(rawTokens.size)
        var i = 0
        while (i < rawTokens.size) {
            val cur = rawTokens[i]
            val next = rawTokens.getOrNull(i + 1)
            if (SHORT_VERSION_INT_REGEX.matches(cur) && next != null && SHORT_VERSION_INT_REGEX.matches(next)) {
                mergedTokens.add("$cur.$next")
                i += 2
            } else {
                mergedTokens.add(cur)
                i += 1
            }
        }

        val formatted = mergedTokens.map { tok ->
            MODEL_BRAND_TOKENS[tok] ?: when {
                PARAM_SIZE_REGEX.matches(tok) -> tok.uppercase(Locale.ROOT)
                VERSION_TOKEN_REGEX.matches(tok) -> tok
                else -> tok.replaceFirstChar { it.uppercaseChar() }
            }
        }

        val sb = StringBuilder()
        for (idx in formatted.indices) {
            val tok = formatted[idx]
            if (idx > 0) {
                val prev = formatted[idx - 1]
                val joinWithHyphen = prev == "GPT" && VERSION_TOKEN_REGEX.matches(tok)
                sb.append(if (joinWithHyphen) '-' else ' ')
            }
            sb.append(tok)
        }
        return sb.toString()
    }

    private fun stripEmbeddedBaseEffort(rawBase: String): Pair<String, String> {
        var current = humanizeModelSlug(rawBase.trim())
        var extractedTier = ""
        repeat(3) {
            val parenMatch = COMPACT_PAREN_TIER_REGEX.matchEntire(current)
            if (parenMatch != null) {
                val nextBase = parenMatch.groupValues[1].trim()
                if (nextBase.isNotEmpty()) {
                    if (extractedTier.isEmpty()) extractedTier = parenMatch.groupValues[2].trim()
                    current = humanizeModelSlug(nextBase)
                    return@repeat
                }
            }
            val tieredMatch = COMPACT_TIERED_SUFFIX_REGEX.matchEntire(current)
            if (tieredMatch != null) {
                val nextBase = tieredMatch.groupValues[1].trim()
                if (nextBase.isNotEmpty()) {
                    extractedTier = tieredMatch.groupValues[2].trim()
                    current = humanizeModelSlug(nextBase)
                    return@repeat
                }
            }
            val spaceMatch = COMPACT_SPACE_EFFORT_SUFFIX_REGEX.matchEntire(current)
            if (spaceMatch != null) {
                val nextBase = spaceMatch.groupValues[1].trim()
                if (nextBase.isNotEmpty()) {
                    if (extractedTier.isEmpty()) extractedTier = spaceMatch.groupValues[2].trim()
                    current = humanizeModelSlug(nextBase)
                    return@repeat
                }
            }
            return current to extractedTier
        }
        return current to extractedTier
    }

    private fun mergeNormalizedEfforts(embeddedRaw: String, explicitRaw: String): String {
        val embeddedLabel = SessionTelemetryModels.thinkingEffortLabel(embeddedRaw)
        val explicitLabel = SessionTelemetryModels.thinkingEffortLabel(explicitRaw)
        if (embeddedLabel.isEmpty()) return explicitLabel
        if (explicitLabel.isEmpty()) return embeddedLabel
        if (embeddedLabel == explicitLabel) return explicitLabel
        val embeddedIsFinerRefinement =
            (embeddedLabel == "极高" && explicitLabel == "高") ||
                (embeddedLabel == "极低" && explicitLabel == "低") ||
                (embeddedLabel == "最高" && explicitLabel in setOf("高", "极高")) ||
                (embeddedLabel == "超强" && explicitLabel in setOf("高", "极高", "最高"))
        return if (embeddedIsFinerRefinement) embeddedLabel else explicitLabel
    }

    /**
     * Formats a model badge cleanly for the narrow top chat status strip with unified Chinese thinking effort labels.
     * Examples:
     * - "Gemini 4 Neon (High)" -> "Gemini 4 Neon · 高"
     * - "gemini-4-neon · high" -> "Gemini 4 Neon · 高"
     * - "Gemini 4 Hydrogen Tiered Xhigh · 高" -> "Gemini 4 Hydrogen · 极高"
     * - "Gemini 4 Hydrogen Tiered Xhigh" -> "Gemini 4 Hydrogen · 极高"
     */
    fun formatCompactModelBadge(raw: String): String {
        val trimmed = raw.trim().replace(Regex("\\s+"), " ")
        if (trimmed.isEmpty()) return ""
        val dotMatch = COMPACT_DOT_TIER_REGEX.matchEntire(trimmed)
        if (dotMatch != null) {
            val rawBase = dotMatch.groupValues[1].trim()
            val explicitRaw = dotMatch.groupValues[2].trim()
            val (cleanBase, embeddedRaw) = stripEmbeddedBaseEffort(rawBase)
            val tier = mergeNormalizedEfforts(embeddedRaw = embeddedRaw, explicitRaw = explicitRaw)
            return if (cleanBase.isNotEmpty() && tier.isNotEmpty()) "$cleanBase · $tier" else trimmed
        }
        val (cleanBase, embeddedRaw) = stripEmbeddedBaseEffort(trimmed)
        if (embeddedRaw.isNotEmpty()) {
            val tier = SessionTelemetryModels.thinkingEffortLabel(embeddedRaw)
            return if (cleanBase.isNotEmpty() && tier.isNotEmpty()) "$cleanBase · $tier" else trimmed
        }
        return cleanBase
    }

    data class OutlineAnchor(
        val messageId: String,
        val turnIndex: Int,
        val listIndex: Int,
        val userTurnNumber: Int,
        val role: String,
        val snippet: String,
        val timeLabel: String,
        val hasAttachment: Boolean,
        val isError: Boolean,
        val reply: String = "",
        val milestone: Boolean = false
    )

    fun buildLocalOutline(turns: List<PocketModels.TurnNode>, query: String = "") =
        OutlineIndex.build(turns, null).filter(query)

    fun formatStreamRate(avgCharsPerSec: Double?): String {
        if (avgCharsPerSec == null || avgCharsPerSec.isNaN() || avgCharsPerSec <= 0.0) {
            return "暂无流式样本"
        }
        return String.format(Locale.US, "均速 %.1f 字/s", avgCharsPerSec)
    }

    fun formatStreamRate(context: Context, avgCharsPerSec: Double?): String {
        if (avgCharsPerSec == null || avgCharsPerSec.isNaN() || avgCharsPerSec <= 0.0) {
            return context.getString(R.string.settings_stream_rate_empty)
        }
        return context.getString(R.string.settings_stream_rate_fmt, avgCharsPerSec)
    }

    enum class ApmTone {
        ACTIVE,
        DELIVERED,
        WAITING,
        BLOCKED,
        NEUTRAL
    }

    data class ApmStatusMeta(
        val label: String,
        val tone: ApmTone
    )

    fun resolveApmStatus(status: String?, apmStage: String? = null): ApmStatusMeta {
        val raw = status?.trim()?.ifEmpty { null } ?: apmStage?.trim().orEmpty()
        return when (raw.lowercase(Locale.ROOT)) {
            "in_progress", "active", "running", "streaming" -> ApmStatusMeta("进行中", ApmTone.ACTIVE)
            "done", "verified", "completed", "delivered" -> ApmStatusMeta("已交付", ApmTone.DELIVERED)
            "waiting", "queued", "pending" -> ApmStatusMeta("等待中", ApmTone.WAITING)
            "paused", "hold", "on_hold" -> ApmStatusMeta("已暂停", ApmTone.WAITING)
            "blocked", "error", "failed", "rejected" -> ApmStatusMeta("受阻", ApmTone.BLOCKED)
            "planned", "todo", "draft", "open" -> ApmStatusMeta("待开始", ApmTone.NEUTRAL)
            else -> ApmStatusMeta(raw.ifBlank { "记录" }, ApmTone.NEUTRAL)
        }
    }

    @StringRes
    fun resolveApmStatusLabelRes(status: String?, apmStage: String? = null): Int? {
        val raw = status?.trim()?.ifEmpty { null } ?: apmStage?.trim().orEmpty()
        return when (raw.lowercase(Locale.ROOT)) {
            "in_progress", "active", "running", "streaming" -> R.string.settings_apm_in_progress
            "done", "verified", "completed", "delivered" -> R.string.settings_apm_delivered
            "waiting", "queued", "pending" -> R.string.status_waiting
            "paused", "hold", "on_hold" -> R.string.settings_apm_paused
            "blocked", "error", "failed", "rejected" -> R.string.settings_apm_blocked
            "planned", "todo", "draft", "open" -> R.string.settings_apm_planned
            else -> if (raw.isBlank()) R.string.settings_apm_record else null
        }
    }

    fun resolveApmStatus(context: Context, status: String?, apmStage: String? = null): ApmStatusMeta {
        val base = resolveApmStatus(status, apmStage)
        val resId = resolveApmStatusLabelRes(status, apmStage)
        return if (resId != null) base.copy(label = context.getString(resId)) else base
    }
}
