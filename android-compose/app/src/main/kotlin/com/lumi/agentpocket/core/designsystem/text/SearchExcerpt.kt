package com.lumi.agentpocket

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight

internal data class SearchExcerpt(val text: String, val matchStart: Int, val matchEnd: Int) {
    fun highlighted(accent: Color) = buildAnnotatedString {
        append(text)
        addStyle(SpanStyle(color = accent, fontWeight = FontWeight.Bold), matchStart, matchEnd)
    }

    companion object {
        private val whitespace = Regex("\\s+")

        fun find(rawText: String, rawQuery: String): SearchExcerpt? {
            val query = rawQuery.replace(whitespace, " ").trim()
            if (query.isEmpty()) return null
            val text = rawText.replace(whitespace, " ").trim()
            val matchStart = text.indexOf(query, ignoreCase = true)
            if (matchStart < 0) return null
            val matchEnd = matchStart + query.length
            val start = text.offsetByCodePoints(matchStart, -text.codePointCount(0, matchStart).coerceAtMost(6))
            val end = text.offsetByCodePoints(matchEnd, text.codePointCount(matchEnd, text.length).coerceAtMost(100))
            val prefix = if (start > 0) "…" else ""
            val suffix = if (end < text.length) "…" else ""
            val offset = prefix.length - start
            return SearchExcerpt(prefix + text.substring(start, end) + suffix, matchStart + offset, matchEnd + offset)
        }
    }
}
