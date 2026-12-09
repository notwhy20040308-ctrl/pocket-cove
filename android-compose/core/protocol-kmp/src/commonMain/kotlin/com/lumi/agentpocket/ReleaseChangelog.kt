package com.lumi.agentpocket

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

@Serializable
data class ReleaseChangelogEntry(
    val versionName: String,
    val versionCode: Long,
    val date: String,
    val title: String,
    val highlights: List<String>,
)

object ReleaseChangelog {
    const val ASSET_PATH = "release-changelog.json"

    fun parse(rawJson: String): List<ReleaseChangelogEntry> {
        val root = try {
            Json.parseToJsonElement(rawJson.trim().removePrefix("\uFEFF")) as? JsonObject
        } catch (_: SerializationException) {
            null
        }
        val releases = root?.get("releases") as? JsonArray ?: return emptyList()
        return releases.mapNotNull { node ->
            val entry = node as? JsonObject ?: return@mapNotNull null
            val versionName = entry.text("versionName").orEmpty().trim()
            val versionCode = (entry["versionCode"] as? JsonPrimitive)?.longOrNull ?: return@mapNotNull null
            val title = entry.text("title").orEmpty().trim()
            val highlights = (entry["highlights"] as? JsonArray).orEmpty().mapNotNull { highlight ->
                (highlight as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            }
            if (versionName.isEmpty() || versionCode <= 0L || title.isEmpty() || highlights.isEmpty()) {
                return@mapNotNull null
            }
            ReleaseChangelogEntry(versionName, versionCode, entry.text("date").orEmpty().trim(), title, highlights)
        }.sortedByDescending { it.versionCode }
    }

    fun formatNotes(entry: ReleaseChangelogEntry): String = buildString {
        append(entry.title.trim())
        for (item in entry.highlights) {
            val clean = item.trim()
            if (clean.isNotEmpty()) {
                append('\n')
                append("• ")
                append(clean)
            }
        }
    }

    fun findForVersion(
        entries: List<ReleaseChangelogEntry>,
        versionCode: Long,
        versionName: String = "",
    ): ReleaseChangelogEntry? {
        if (versionCode > 0L) {
            entries.firstOrNull { it.versionCode == versionCode }?.let { return it }
        }
        val cleanName = versionName.trim()
        if (cleanName.isNotEmpty()) {
            return entries.firstOrNull { it.versionName == cleanName }
        }
        return null
    }
}
