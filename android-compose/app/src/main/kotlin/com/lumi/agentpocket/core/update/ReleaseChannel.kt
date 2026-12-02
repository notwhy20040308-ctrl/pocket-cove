package com.lumi.agentpocket

import java.util.Locale

/**
 * Release wire and cache identifiers. App updates converge on the single `rel` (`stable`) mainline.
 *
 * Wire contract (`ISS-171 / ISS-208`):
 * - `rel` (`stable`) uses query-free unified endpoints (`/api/app/updates/current`, `/api/app/ui-config`,
 *   `/api/app/themes/<sha>.json`) and canonical storage keys.
 * - `dev` enum and protocol helpers remain for parser/verifier compatibility.
 */
enum class ReleaseChannel(val wire: String, val displayLabel: String) {
    REL(wire = "stable", displayLabel = "rel"),
    DEV(wire = "dev", displayLabel = "dev");

    val isDev: Boolean get() = this == DEV

    companion object {
        const val STORE_KEY: String = "release_channel"

        fun parse(raw: String?): ReleaseChannel =
            if (raw?.trim()?.lowercase(Locale.ROOT) == DEV.wire) DEV else REL

        fun load(store: PocketStore): ReleaseChannel = load(store::get, store::put)

        internal fun load(
            read: (key: String, fallback: String) -> String,
            write: (key: String, value: String) -> Unit
        ): ReleaseChannel {
            // PocketStreamClient reads the same key to select update events on SSE.
            // Migrate legacy `"dev"` or blank preferences in-place to the unified `"stable"` mainline.
            if (read(STORE_KEY, "") != REL.wire) {
                write(STORE_KEY, REL.wire)
            }
            return REL
        }

        fun querySuffix(channel: ReleaseChannel): String =
            if (channel == DEV) "?channel=dev" else ""

        fun querySuffix(wireChannel: String): String =
            if (wireChannel.trim().lowercase(Locale.ROOT) == DEV.wire) "?channel=dev" else ""

        fun updatesCurrentPath(channel: ReleaseChannel): String =
            "/api/app/updates/current" + querySuffix(channel)

        fun uiConfigPath(channel: ReleaseChannel): String =
            "/api/app/ui-config" + querySuffix(channel)

        fun themeFilePath(sha256: String, channel: ReleaseChannel): String =
            "/api/app/themes/${sha256.trim().lowercase(Locale.ROOT)}.json" + querySuffix(channel)

        fun apkDownloadPath(versionCode: Long, wireChannel: String): String =
            "/api/app/updates/$versionCode/apk" + querySuffix(wireChannel)

        fun deltaDownloadPath(versionCode: Long, sha256: String, wireChannel: String): String =
            "/api/app/updates/$versionCode/delta/$sha256" + querySuffix(wireChannel)

        fun storeKey(baseKey: String, channel: ReleaseChannel): String =
            if (channel == REL) baseKey else "$baseKey:${channel.wire}"

        fun cacheFilePrefix(channel: ReleaseChannel): String =
            if (channel == REL) "agent-pocket-" else "agent-pocket-${channel.wire}-"
    }
}
