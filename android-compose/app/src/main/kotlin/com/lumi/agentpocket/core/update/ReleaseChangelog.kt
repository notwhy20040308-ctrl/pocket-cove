package com.lumi.agentpocket

import android.content.Context
import org.json.JSONObject

/**
 * Bundled offline release history loaded from `assets/release-changelog.json`.
 * Build and OTA publish gates verify that every new APK contains a matching entry.
 */
data class ReleaseChangelogEntry(
    val versionName: String,
    val versionCode: Long,
    val date: String,
    val title: String,
    val highlights: List<String>,
)

object ReleaseChangelog {
    const val ASSET_PATH: String = "release-changelog.json"

    @Volatile
    private var cachedEntries: List<ReleaseChangelogEntry>? = null

    fun parse(rawJson: String): List<ReleaseChangelogEntry> {
        val text = rawJson.trim().removePrefix("\uFEFF")
        if (text.isEmpty()) return emptyList()
        return try {
            val root = JSONObject(text)
            val arr = root.optJSONArray("releases") ?: return emptyList()
            val out = ArrayList<ReleaseChangelogEntry>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val versionName = obj.optString("versionName", "").trim()
                val versionCode = obj.optLong("versionCode", -1L)
                val date = obj.optString("date", "").trim()
                val title = obj.optString("title", "").trim()
                val rawHighlights = obj.optJSONArray("highlights")
                val highlights = buildList {
                    if (rawHighlights != null) {
                        for (j in 0 until rawHighlights.length()) {
                            val item = rawHighlights.optString(j, "").trim()
                            if (item.isNotEmpty()) add(item)
                        }
                    }
                }
                if (versionName.isNotEmpty() && versionCode > 0L && title.isNotEmpty() && highlights.isNotEmpty()) {
                    out.add(
                        ReleaseChangelogEntry(
                            versionName = versionName,
                            versionCode = versionCode,
                            date = date,
                            title = title,
                            highlights = highlights,
                        )
                    )
                }
            }
            out.sortedByDescending { it.versionCode }
        } catch (_: Exception) {
            emptyList()
        }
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

    fun loadFromAssets(context: Context): List<ReleaseChangelogEntry> {
        cachedEntries?.let { return it }
        val loaded = try {
            context.applicationContext.assets.open(ASSET_PATH).bufferedReader(Charsets.UTF_8).use {
                parse(it.readText())
            }
        } catch (_: Exception) {
            emptyList()
        }
        if (loaded.isNotEmpty()) {
            cachedEntries = loaded
        }
        return loaded
    }
}
