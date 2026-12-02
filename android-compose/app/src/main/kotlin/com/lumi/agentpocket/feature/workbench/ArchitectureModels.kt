package com.lumi.agentpocket

import org.json.JSONObject
import java.security.MessageDigest
import java.util.Locale

/**
 * Pure domain models, parsers, and SHA-256 integrity verification for the
 * Developer Architecture View (ISS-029 Phase 2, aligned with docs/architecture/05-core-api-contracts.md).
 */
object ArchitectureModels {
    /**
     * Master release-build switch for the Developer Architecture View.
     * Personal dev builds keep this true; public release builds can flip this to false.
     */
    const val ENABLE_DEV_ARCHITECTURE_VIEW_DEFAULT: Boolean = true
    const val DEFAULT_PROJECT_ID: String = "agent-pocket"

    enum class Audience(val wire: String, val label: String) {
        HUMAN("human", "人类导览"),
        ALL("all", "全部"),
        AGENT("agent", "Agent 速查");

        fun includes(sectionAudience: String): Boolean {
            val norm = sectionAudience.trim().lowercase(Locale.ROOT)
            return when (this) {
                ALL -> true
                HUMAN -> norm == "human" || norm == "both" || norm.isEmpty()
                AGENT -> norm == "agent" || norm == "both" || norm.isEmpty()
            }
        }

        companion object {
            fun parse(raw: String?): Audience = when (raw?.trim()?.lowercase(Locale.ROOT)) {
                "human" -> HUMAN
                "agent" -> AGENT
                else -> ALL
            }
        }
    }

    enum class RenderKind(val wire: String, val label: String, val hint: String) {
        NARRATIVE("narrative", "导览", "叙事与演进说明"),
        DIAGRAM("diagram", "拓扑图", "分层与依赖链路"),
        TREE("tree", "目录树", "写域与文件索引"),
        MATRIX("matrix", "能力矩阵", "四平台能力对照"),
        API_TABLE("api_table", "接口表", "HTTP / SSE / 参数契约"),
        QUICK_CARD("quick_card", "执行卡", "命令与发布速查");

        companion object {
            fun parse(raw: String?): RenderKind =
                entries.firstOrNull { it.wire.equals(raw?.trim(), ignoreCase = true) } ?: NARRATIVE
        }
    }

    data class StageInfo(
        val mode: String = "",
        val label: String = "",
        val allowsControlledBreakingChanges: Boolean = false,
        val principles: List<String> = emptyList()
    )

    data class BaselineInfo(
        val repoCommit: String = "",
        val gatewayVersion: String = "",
        val androidVersion: String = "",
        val androidVersionCode: Int = 0,
        val apmCommit: String = "",
        val companionCommit: String = "",
        val updatedAt: String = ""
    )

    data class SectionMeta(
        val id: String,
        val order: Int,
        val title: String,
        val shortTitle: String,
        val file: String,
        val audience: String,
        val renderKind: RenderKind,
        val tags: List<String>,
        val summary: String,
        val hasDiagrams: Boolean,
        val sha256: String,
        val bytes: Long,
        val lineCount: Int
    )

    data class Manifest(
        val schemaVersion: Int = 1,
        val project: String = DEFAULT_PROJECT_ID,
        val title: String = "",
        val stage: StageInfo = StageInfo(),
        val baseline: BaselineInfo = BaselineInfo(),
        val sections: List<SectionMeta> = emptyList()
    )

    data class SectionContent(
        val section: SectionMeta,
        val markdown: String,
        val computedSha256: String,
        val integrityVerified: Boolean,
        val fromCache: Boolean = false
    )

    data class UiState(
        val developerEnabled: Boolean = ENABLE_DEV_ARCHITECTURE_VIEW_DEFAULT,
        val project: String = DEFAULT_PROJECT_ID,
        val audience: Audience = Audience.HUMAN,
        val manifest: Manifest? = null,
        val selectedSectionId: String? = null,
        val sectionsById: Map<String, SectionContent> = emptyMap(),
        val loadingManifest: Boolean = false,
        val loadingSectionId: String? = null,
        val error: String? = null,
        val endpointUnavailable: Boolean = false
    ) {
        val visibleSections: List<SectionMeta>
            get() = manifest?.sections.orEmpty().filter { audience.includes(it.audience) }

        val activeSectionMeta: SectionMeta?
            get() = visibleSections.firstOrNull { it.id == selectedSectionId } ?: visibleSections.firstOrNull()

        val activeContent: SectionContent?
            get() = activeSectionMeta?.id?.let { sectionsById[it] }
    }

    fun sha256Hex(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(digest.size * 2)
        for (b in digest) {
            sb.append(String.format(Locale.US, "%02x", b.toInt() and 0xff))
        }
        return sb.toString()
    }

    fun formatByteSize(bytes: Long): String = when {
        bytes <= 0L -> ""
        bytes < 1024L -> "${bytes} B"
        else -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
    }

    fun parseSectionMeta(obj: JSONObject?): SectionMeta? {
        if (obj == null) return null
        val id = obj.optString("id", "").trim()
        if (id.isEmpty()) return null
        val tagsArr = obj.optJSONArray("tags")
        val tags = if (tagsArr != null) {
            (0 until tagsArr.length()).mapNotNull { tagsArr.optString(it, "").trim().takeIf(String::isNotEmpty) }
        } else emptyList()
        val title = obj.optString("title", id).trim().ifEmpty { id }
        val shortTitle = obj.optString("shortTitle", title).trim().ifEmpty { title }
        return SectionMeta(
            id = id,
            order = obj.optInt("order", 0),
            title = title,
            shortTitle = shortTitle,
            file = obj.optString("file", "").trim(),
            audience = obj.optString("audience", "both").trim().ifEmpty { "both" },
            renderKind = RenderKind.parse(obj.optString("renderKind", "narrative")),
            tags = tags,
            summary = obj.optString("summary", "").trim(),
            hasDiagrams = obj.optBoolean("hasDiagrams", false),
            sha256 = obj.optString("sha256", "").trim().lowercase(Locale.ROOT),
            bytes = obj.optLong("bytes", 0L),
            lineCount = obj.optInt("lineCount", 0)
        )
    }

    fun parseManifest(root: JSONObject?): Manifest? {
        if (root == null) return null
        val obj = root.optJSONObject("manifest") ?: root
        val sectionsArr = obj.optJSONArray("sections") ?: return null
        val sections = (0 until sectionsArr.length())
            .mapNotNull { parseSectionMeta(sectionsArr.optJSONObject(it)) }
            .sortedBy { it.order }

        val stageObj = obj.optJSONObject("stage")
        val principlesArr = stageObj?.optJSONArray("principles")
        val principles = if (principlesArr != null) {
            (0 until principlesArr.length()).mapNotNull {
                principlesArr.optString(it, "").trim().takeIf(String::isNotEmpty)
            }
        } else emptyList()
        val stage = StageInfo(
            mode = stageObj?.optString("mode", "").orEmpty().trim(),
            label = stageObj?.optString("label", "").orEmpty().trim(),
            allowsControlledBreakingChanges = stageObj?.optBoolean("allowsControlledBreakingChanges", false) ?: false,
            principles = principles
        )

        val baseObj = obj.optJSONObject("baseline")
        val baseline = BaselineInfo(
            repoCommit = baseObj?.optString("repoCommit", "").orEmpty().trim(),
            gatewayVersion = baseObj?.optString("gatewayVersion", "").orEmpty().trim(),
            androidVersion = baseObj?.optString("androidVersion", "").orEmpty().trim(),
            androidVersionCode = baseObj?.optInt("androidVersionCode", 0) ?: 0,
            apmCommit = baseObj?.optString("apmCommit", "").orEmpty().trim(),
            companionCommit = baseObj?.optString("companionCommit", "").orEmpty().trim(),
            updatedAt = baseObj?.optString("updatedAt", "").orEmpty().trim()
        )

        return Manifest(
            schemaVersion = obj.optInt("schemaVersion", 1),
            project = obj.optString("project", DEFAULT_PROJECT_ID).trim().ifEmpty { DEFAULT_PROJECT_ID },
            title = obj.optString("title", "项目架构").trim().ifEmpty { "项目架构" },
            stage = stage,
            baseline = baseline,
            sections = sections
        )
    }

    fun parseSectionResponse(root: JSONObject?, fromCache: Boolean = false): SectionContent? {
        if (root == null) return null
        val meta = parseSectionMeta(root.optJSONObject("section")) ?: return null
        if (!root.has("markdown") || root.isNull("markdown")) return null
        val markdown = root.optString("markdown", "")
        val computed = sha256Hex(markdown)
        val verified = meta.sha256.isEmpty() || computed.equals(meta.sha256, ignoreCase = true)
        return SectionContent(
            section = meta,
            markdown = markdown,
            computedSha256 = computed,
            integrityVerified = verified,
            fromCache = fromCache
        )
    }
}
