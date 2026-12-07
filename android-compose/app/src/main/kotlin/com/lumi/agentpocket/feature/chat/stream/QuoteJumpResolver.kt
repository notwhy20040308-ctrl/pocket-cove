package com.lumi.agentpocket

import androidx.compose.runtime.compositionLocalOf

internal val LocalQuoteBlockJump = compositionLocalOf<((String) -> Unit)?> { null }

/**
 * Pure resolver for clicking an inline message quote block (`> 引用：...` / `> Quote: ...`)
 * and jumping to the closest earlier matching turn in the loaded conversation.
 */
internal object QuoteJumpResolver {
    private val quotePrefixRegex = Regex("""^\s*(?:>\s*)*(?:引用|Quote)\s*[：:]\s*""", RegexOption.IGNORE_CASE)
    private val leadingQuoteBlockRegex = Regex("""^\s*(?:>\s*(?:引用|Quote)\s*[：:][^\n]*\n+)+""", RegexOption.IGNORE_CASE)
    private val whitespaceRegex = Regex("""\s+""")
    private val markdownNoiseRegex = Regex("""[#*`_~\[\]()>]+""")

    /**
     * Extracts the quoted preview text if [rawBlockText] is an AgentPocket message quote block,
     * or returns null for ordinary Markdown blockquotes.
     */
    fun extractQuoteSnippet(rawBlockText: String): String? {
        if (rawBlockText.isBlank()) return null
        val flattened = rawBlockText
            .lineSequence()
            .map { it.trimStart().removePrefix(">").trim() }
            .filter { it.isNotEmpty() }
            .joinToString(" ")
        val match = quotePrefixRegex.find(flattened) ?: return null
        val body = flattened.substring(match.range.last + 1)
            .trim()
            .trimEnd('…', '.')
            .trim()
        return body.takeIf { it.length >= 2 }
    }

    private fun normalizePlain(text: String): String {
        val withoutOwnQuote = leadingQuoteBlockRegex.replace(text, "")
        return whitespaceRegex.replace(withoutOwnQuote.replace('\n', ' '), " ").trim()
    }

    private fun stripMarkdownNoise(text: String): String =
        whitespaceRegex.replace(markdownNoiseRegex.replace(text, " "), " ").trim()

    /**
     * Finds the closest earlier turn before [sourceTurnId] whose body matches [quoteSnippet].
     */
    fun resolveQuotedTurnId(
        turns: List<PocketModels.TurnNode>,
        sourceTurnId: String,
        quoteSnippet: String
    ): String? {
        val cleanSnippet = whitespaceRegex.replace(quoteSnippet.trim().trimEnd('…', '.'), " ").trim()
        if (cleanSnippet.length < 2 || turns.isEmpty()) return null

        val sourceIdx = turns.indexOfFirst { it.id == sourceTurnId }
        val endExclusive = if (sourceIdx >= 0) sourceIdx else turns.size
        if (endExclusive <= 0) return null

        val strippedSnippet = stripMarkdownNoise(cleanSnippet)
        val probePrefix = if (strippedSnippet.length > 24) strippedSnippet.take(24) else strippedSnippet

        var substringHit: String? = null
        var normalizedHit: String? = null

        for (i in (endExclusive - 1) downTo 0) {
            val candidate = turns[i]
            if (candidate.id == sourceTurnId) continue
            val rawText = candidate.fullText
            if (rawText.isBlank()) continue
            val norm = normalizePlain(rawText)
            if (norm.isEmpty()) continue

            // Pass 1: exact prefix match (canonical format from ChatPort / ArchipelagoComposerLogic)
            if (norm.startsWith(cleanSnippet, ignoreCase = true)) {
                return candidate.id
            }
            // Pass 2: direct substring match (e.g. quoted from middle or slightly wrapped)
            if (substringHit == null && cleanSnippet.length >= 4 && norm.contains(cleanSnippet, ignoreCase = true)) {
                substringHit = candidate.id
            }
            // Pass 3: markdown-stripped match (handles truncated headings like "### 1." -> "#...")
            if (normalizedHit == null && probePrefix.length >= 4) {
                val strippedCandidate = stripMarkdownNoise(norm)
                if (strippedCandidate.startsWith(probePrefix, ignoreCase = true) ||
                    (strippedSnippet.length >= 6 && strippedCandidate.contains(strippedSnippet, ignoreCase = true)) ||
                    (probePrefix.length >= 10 && strippedCandidate.contains(probePrefix, ignoreCase = true))
                ) {
                    normalizedHit = candidate.id
                }
            }
        }
        return substringHit ?: normalizedHit
    }
}
