package com.lumi.agentpocket.material.engine

import androidx.compose.runtime.Immutable
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/**
 * Validated, cross-version (Android 12 API 31+ AND Android 13+) dynamic material theme.
 *
 * Carried live from the gateway dynamic theme catalog (`GET /api/app/v3/catalog` + SSE `v3Catalog`)
 * so adding, editing, or deleting materials/themes requires ZERO APK updates on both Phone & Tablet.
 */
@Immutable
public data class V3MaterialTheme(
    val id: String,
    val displayName: String,
    val version: String,
    val dayTokens: UiDesignTokensV3,
    val nightTokens: UiDesignTokensV3,
    val backdropFrag: String? = null,
    val surfaceFrag: String? = null,
    val sourceSha256: String,
) {
    public fun tokensFor(night: Boolean): UiDesignTokensV3 = if (night) nightTokens else dayTokens

    public val hasCustomShaders: Boolean
        get() = !backdropFrag.isNullOrBlank() || !surfaceFrag.isNullOrBlank()

    public companion object {
        public const val MAX_GLSL_BYTES: Int = 64 * 1024
        private val THEME_ID_REGEX = Regex("^[a-z0-9][a-z0-9._-]{0,63}$")

        public val BUILTIN_DEFAULT: V3MaterialTheme = build(
            id = "builtin-titanium",
            displayName = "Titanium Default",
            version = "3.0.0",
            dayTokens = UiDesignTokensV3.DEFAULT_DAY,
            nightTokens = UiDesignTokensV3.DEFAULT_NIGHT,
            backdropFrag = null,
            surfaceFrag = null,
        )

        /**
         * Validates a GLSL ES 3.00 fragment shader (`#version 300 es`) before GPU compilation.
         * Returns the normalized source string, or `null` if invalid/unsafe.
         */
        public fun sanitizeGlsl300Es(raw: String?): String? {
            if (raw.isNullOrBlank()) return null
            val trimmed = raw.trim()
            if (trimmed.indexOf('\u0000') >= 0) return null
            val bytes = trimmed.toByteArray(Charsets.UTF_8)
            if (bytes.isEmpty() || bytes.size > MAX_GLSL_BYTES) return null
            if (!trimmed.startsWith("#version 300 es")) return null
            if (!trimmed.contains("void main(") && !trimmed.contains("void main (")) return null
            return trimmed
        }

        public fun sha256Hex(text: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
            val sb = StringBuilder(digest.size * 2)
            for (b in digest) {
                val v = b.toInt() and 0xFF
                sb.append("0123456789abcdef"[v ushr 4])
                sb.append("0123456789abcdef"[v and 0x0F])
            }
            return sb.toString()
        }

        public fun build(
            id: String,
            displayName: String,
            version: String,
            dayTokens: UiDesignTokensV3,
            nightTokens: UiDesignTokensV3,
            backdropFrag: String? = null,
            surfaceFrag: String? = null,
        ): V3MaterialTheme {
            val cleanId = id.trim().lowercase().takeIf { THEME_ID_REGEX.matches(it) } ?: "custom-theme"
            val cleanName = displayName.trim().ifBlank { cleanId }.take(64)
            val cleanVer = version.trim().ifBlank { "1.0.0" }.take(32)
            val cleanBackdrop = sanitizeGlsl300Es(backdropFrag)
            val cleanSurface = sanitizeGlsl300Es(surfaceFrag)
            val fingerprint = sha256Hex(
                listOf(
                    cleanId,
                    cleanName,
                    cleanVer,
                    dayTokens.toDivVariables().toString(),
                    nightTokens.toDivVariables().toString(),
                    cleanBackdrop.orEmpty(),
                    cleanSurface.orEmpty(),
                ).joinToString("|"),
            )
            return V3MaterialTheme(
                id = cleanId,
                displayName = cleanName,
                version = cleanVer,
                dayTokens = dayTokens,
                nightTokens = nightTokens,
                backdropFrag = cleanBackdrop,
                surfaceFrag = cleanSurface,
                sourceSha256 = fingerprint,
            )
        }

        public fun fromJson(raw: JSONObject?): V3MaterialTheme? {
            if (raw == null) return null
            val id = raw.optString("id", "").trim().lowercase()
            if (!THEME_ID_REGEX.matches(id)) return null
            val displayName = raw.optString("displayName", raw.optString("name", id)).trim()
            val version = raw.optString("version", "1.0.0").trim()
            val dayTokens = UiDesignTokensV3.fromJson(raw.optJSONObject("day"), UiDesignTokensV3.DEFAULT_DAY)
            val nightTokens = UiDesignTokensV3.fromJson(raw.optJSONObject("night"), UiDesignTokensV3.DEFAULT_NIGHT)
            val shaders = raw.optJSONObject("shaders")
            val backdrop = shaders?.opt("backdropFrag") as? String ?: raw.opt("backdropFrag") as? String
            val surface = shaders?.opt("surfaceFrag") as? String ?: raw.opt("surfaceFrag") as? String
            return build(
                id = id,
                displayName = displayName,
                version = version,
                dayTokens = dayTokens,
                nightTokens = nightTokens,
                backdropFrag = backdrop,
                surfaceFrag = surface,
            )
        }
    }
}

/**
 * Dynamic catalog of active v3 themes pushed from the gateway.
 * Deleting a theme folder on PC removes it cleanly; if the active theme is deleted,
 * [resolveActive] deterministically falls back to the first available theme or [V3MaterialTheme.BUILTIN_DEFAULT].
 */
@Immutable
public data class V3ThemeCatalog(
    val revision: String = "builtin",
    val themes: List<V3MaterialTheme> = listOf(V3MaterialTheme.BUILTIN_DEFAULT),
) {
    public fun findById(id: String?): V3MaterialTheme? {
        if (id.isNullOrBlank()) return null
        val norm = id.trim().lowercase()
        return themes.firstOrNull { it.id == norm }
    }

    public fun resolveActive(selectedId: String?): V3MaterialTheme =
        findById(selectedId) ?: themes.firstOrNull() ?: V3MaterialTheme.BUILTIN_DEFAULT

    public companion object {
        public fun fromJson(raw: JSONObject?): V3ThemeCatalog {
            if (raw == null) return V3ThemeCatalog()
            val rev = raw.optString("revision", "").trim().ifBlank { "unknown" }
            val arr: JSONArray? = raw.optJSONArray("themes")
            if (arr == null || arr.length() == 0) {
                return V3ThemeCatalog(revision = rev, themes = listOf(V3MaterialTheme.BUILTIN_DEFAULT))
            }
            val list = ArrayList<V3MaterialTheme>(arr.length())
            val seen = HashSet<String>()
            for (i in 0 until arr.length()) {
                val parsed = V3MaterialTheme.fromJson(arr.optJSONObject(i)) ?: continue
                if (seen.add(parsed.id)) list.add(parsed)
            }
            return V3ThemeCatalog(
                revision = rev,
                themes = if (list.isEmpty()) listOf(V3MaterialTheme.BUILTIN_DEFAULT) else list,
            )
        }
    }
}
