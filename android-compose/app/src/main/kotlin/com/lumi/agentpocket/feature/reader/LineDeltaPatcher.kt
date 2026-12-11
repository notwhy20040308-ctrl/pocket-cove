package com.lumi.agentpocket

import org.json.JSONArray
import java.util.Locale

/**
 * Pure line-level delta patcher implementing Gateway's frozen `line-ops-v1` transfer format.
 *
 * Contract:
 * - Splits [baseText] immediately after every `\n` so `\r\n` vs `\n` and missing trailing newlines
 *   round-trip byte-for-byte (`splitLinesPreservingEndings(s).joinToString("") == s`).
 * - Applies `ops` tuples:
 *   - `["eq", count]`  -> copy next `count` lines from `baseLines` and advance cursor
 *   - `["del", count]` -> skip next `count` lines from `baseLines` and advance cursor
 *   - `["ins", ["line1\n", ...]]` -> append inserted line strings verbatim
 * - Requires exact cursor exhaustion (`cursor == baseLines.size`) and exact UTF-8 SHA-256 match
 *   against [expectedTargetSha256]. Returns `null` on any mismatch so callers cleanly fall back to
 *   full body transfer.
 */
internal object LineDeltaPatcher {
    internal const val FORMAT_LINE_OPS_V1 = "line-ops-v1"
    private val HEX_64_REGEX = Regex("^[0-9a-f]{64}$")

    internal fun splitLinesPreservingEndings(text: String): List<String> {
        if (text.isEmpty()) return emptyList()
        val out = ArrayList<String>()
        var start = 0
        val len = text.length
        while (start < len) {
            val nl = text.indexOf('\n', start)
            if (nl < 0) {
                out.add(text.substring(start, len))
                break
            }
            out.add(text.substring(start, nl + 1))
            start = nl + 1
        }
        return out
    }

    internal fun sha256Hex(text: String): String =
        RichMediaCacheKey.sha256Hex(text.toByteArray(Charsets.UTF_8))

    internal fun apply(
        baseText: String,
        ops: JSONArray?,
        expectedTargetSha256: String
    ): String? {
        if (ops == null) return null
        val normalizedExpected = expectedTargetSha256.trim().lowercase(Locale.ROOT)
        if (!HEX_64_REGEX.matches(normalizedExpected)) return null

        val baseLines = splitLinesPreservingEndings(baseText)
        val out = StringBuilder(baseText.length)
        var cursor = 0

        for (i in 0 until ops.length()) {
            val tuple = ops.optJSONArray(i) ?: return null
            if (tuple.length() != 2) return null
            val op = tuple.opt(0) as? String ?: return null
            when (op) {
                "eq" -> {
                    val count = extractStrictNonNegativeInt(tuple.opt(1)) ?: return null
                    if (count > baseLines.size - cursor) return null
                    val end = cursor + count
                    for (idx in cursor until end) {
                        out.append(baseLines[idx])
                    }
                    cursor = end
                }
                "del" -> {
                    val count = extractStrictNonNegativeInt(tuple.opt(1)) ?: return null
                    if (count > baseLines.size - cursor) return null
                    cursor += count
                }
                "ins" -> {
                    val inserted = tuple.optJSONArray(1) ?: return null
                    for (j in 0 until inserted.length()) {
                        val line = inserted.opt(j) as? String ?: return null
                        out.append(line)
                    }
                }
                else -> return null
            }
        }

        if (cursor != baseLines.size) return null
        val reconstructed = out.toString()
        val actualSha = sha256Hex(reconstructed)
        return if (actualSha == normalizedExpected) reconstructed else null
    }

    private fun extractStrictNonNegativeInt(raw: Any?): Int? = when (raw) {
        is Int -> raw.takeIf { it >= 0 }
        is Long -> raw.takeIf { it in 0L..Int.MAX_VALUE.toLong() }?.toInt()
        else -> null
    }
}
