package com.lumi.agentpocket

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import java.net.IDN
import java.net.URI
import java.util.Locale

internal data class ValidatedHttpsLink(
    val originalHref: String,
    val displayText: String,
    val asciiHost: String,
    val pathSummary: String
)

/**
 * Unified HTTPS-only external link validator, display formatter, and browser launcher.
 *
 * Security invariants:
 * - Allows ONLY `https://` scheme (rejects http, javascript, file, content, data, intent, etc.).
 * - Rejects userinfo (`user:pass@host`), control characters, internal whitespace, and invalid/empty hosts.
 * - Uses ASCII punycode host when IDN contains non-ASCII characters to prevent homograph spoofing.
 * - Display text omits query & fragment; opening preserves original valid query & fragment.
 * - Zero outbound network calls during list rendering (no title/favicon/OpenGraph fetching).
 */
internal object SafeExternalLink {
    private val BARE_HTTPS_REGEX = Regex("""https://[A-Za-z0-9\-._~:/?#\[\]@!$&'()*+,;=%]+""", RegexOption.IGNORE_CASE)
    private val TRAILING_PUNCT = setOf('.', ',', ';', ':', '!', '?', '。', '，', '；', '：', '！', '？', '）', '】', '》', '”', '’', '、')

    fun validateHttpsUrl(raw: String?): ValidatedHttpsLink? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.length > 4096) return null
        for (ch in trimmed) {
            if (ch.code <= 0x1F || ch.code == 0x7F || ch.isWhitespace()) return null
        }
        if (!trimmed.startsWith("https://", ignoreCase = true)) return null

        val uri = try {
            URI(trimmed)
        } catch (_: Exception) {
            return null
        }
        if (!"https".equals(uri.scheme, ignoreCase = true)) return null
        if (uri.rawUserInfo != null) return null

        val rawAuthority = uri.rawAuthority?.trim().orEmpty()
        if (rawAuthority.isEmpty() || rawAuthority.contains('@') || rawAuthority.contains('\\')) return null

        // Extract host (handling IPv6 bracketed literals and optional :port)
        val rawHost: String
        val portStr: String
        if (rawAuthority.startsWith("[")) {
            val closeIdx = rawAuthority.indexOf(']')
            if (closeIdx <= 1) return null
            rawHost = rawAuthority.substring(0, closeIdx + 1)
            val rest = rawAuthority.substring(closeIdx + 1)
            if (rest.isNotEmpty() && !rest.startsWith(":")) return null
            portStr = if (rest.startsWith(":")) rest.substring(1) else ""
        } else {
            val colonIdx = rawAuthority.indexOf(':')
            if (colonIdx >= 0) {
                if (rawAuthority.indexOf(':', colonIdx + 1) >= 0) return null
                rawHost = rawAuthority.substring(0, colonIdx)
                portStr = rawAuthority.substring(colonIdx + 1)
            } else {
                rawHost = rawAuthority
                portStr = ""
            }
        }
        if (rawHost.isEmpty() || rawHost.startsWith('.') || rawHost.endsWith('.') || rawHost.contains("..")) return null
        if (portStr.isNotEmpty()) {
            val port = portStr.toIntOrNull() ?: return null
            if (port !in 1..65535) return null
        }

        val asciiHost = if (rawHost.startsWith("[")) {
            rawHost.lowercase(Locale.ROOT)
        } else {
            val hasNonAscii = rawHost.any { it.code > 0x7E }
            val converted = try {
                if (hasNonAscii) IDN.toASCII(rawHost, IDN.USE_STD3_ASCII_RULES) else rawHost
            } catch (_: Exception) {
                return null
            }
            val lower = converted.lowercase(Locale.ROOT)
            if (lower.isEmpty() || !ASCII_HOST_REGEX.matches(lower)) return null
            lower
        }

        val hostWithPort = if (portStr.isNotEmpty() && portStr != "443") "$asciiHost:$portStr" else asciiHost
        val rawPath = uri.path.orEmpty()
        val cleanPath = when {
            rawPath.isEmpty() || rawPath == "/" -> ""
            rawPath.endsWith("/") && rawPath.length > 1 -> rawPath.dropLast(1)
            else -> rawPath
        }
        val pathSummary = if (cleanPath.length > 48) cleanPath.take(45) + "…" else cleanPath
        val display = hostWithPort + pathSummary

        return ValidatedHttpsLink(
            originalHref = trimmed,
            displayText = display,
            asciiHost = asciiHost,
            pathSummary = pathSummary
        )
    }

    fun isAllowedHttpsUrl(raw: String?): Boolean = validateHttpsUrl(raw) != null

    fun formatDisplayLabel(href: String, preferredLabel: String? = null): String {
        val valid = validateHttpsUrl(href) ?: return preferredLabel?.trim().orEmpty()
        val cleanPref = preferredLabel?.trim().orEmpty()
        if (cleanPref.isEmpty()) return valid.displayText
        // If preferred label is itself a raw URL with scheme/query/fragment, normalize to host + readable path
        if (cleanPref.startsWith("https://", ignoreCase = true) || cleanPref.startsWith("http://", ignoreCase = true)) {
            return valid.displayText
        }
        return cleanPref
    }

    /**
     * Extracts bare `https://` URLs with their UTF-16 ranges in plain text, trimming trailing sentence punctuation
     * while preserving balanced parentheses in URLs.
     */
    fun extractBareHttpsLinks(text: String): List<Pair<IntRange, ValidatedHttpsLink>> {
        if (!text.contains("https://", ignoreCase = true)) return emptyList()
        val results = mutableListOf<Pair<IntRange, ValidatedHttpsLink>>()
        for (m in BARE_HTTPS_REGEX.findAll(text)) {
            val start = m.range.first
            var endExclusive = m.range.last + 1
            while (endExclusive > start) {
                val ch = text[endExclusive - 1]
                if (ch in TRAILING_PUNCT) {
                    endExclusive--
                } else if (ch == ')') {
                    val sub = text.substring(start, endExclusive)
                    if (sub.count { it == ')' } > sub.count { it == '(' }) endExclusive-- else break
                } else if (ch == ']') {
                    val sub = text.substring(start, endExclusive)
                    if (sub.count { it == ']' } > sub.count { it == '[' }) endExclusive-- else break
                } else {
                    break
                }
            }
            if (endExclusive <= start) continue
            val candidate = text.substring(start, endExclusive)
            val valid = validateHttpsUrl(candidate) ?: continue
            results.add((start until endExclusive) to valid)
        }
        return results
    }

    fun openExternalHttpsLink(
        context: Context,
        rawHref: String,
        onToast: (String) -> Unit = {}
    ): Boolean {
        val valid = validateHttpsUrl(rawHref)
        if (valid == null) {
            onToast("仅支持打开安全的 HTTPS 链接")
            return false
        }
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(valid.originalHref)).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            context.startActivity(intent)
            true
        } catch (_: ActivityNotFoundException) {
            copyFallback(context, valid.originalHref, onToast)
            false
        } catch (_: Exception) {
            copyFallback(context, valid.originalHref, onToast)
            false
        }
    }

    private fun copyFallback(context: Context, url: String, onToast: (String) -> Unit) {
        runCatching {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.setPrimaryClip(ClipData.newPlainText("HTTPS 链接", url))
        }
        onToast("未找到可用浏览器，已复制链接")
    }

    private val ASCII_HOST_REGEX = Regex("""^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?(?:\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)*$""")
}
