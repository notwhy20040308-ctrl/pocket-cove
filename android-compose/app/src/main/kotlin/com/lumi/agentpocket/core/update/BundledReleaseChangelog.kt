package com.lumi.agentpocket

import android.content.Context
import java.io.IOException

@Volatile
private var bundledReleaseHistory: List<ReleaseChangelogEntry>? = null

internal fun loadBundledReleaseChangelog(context: Context): List<ReleaseChangelogEntry> {
    bundledReleaseHistory?.let { return it }
    val entries = try {
        context.applicationContext.assets.open(ReleaseChangelog.ASSET_PATH)
            .bufferedReader(Charsets.UTF_8).use { ReleaseChangelog.parse(it.readText()) }
    } catch (_: IOException) {
        emptyList()
    }
    if (entries.isNotEmpty()) bundledReleaseHistory = entries
    return entries
}
