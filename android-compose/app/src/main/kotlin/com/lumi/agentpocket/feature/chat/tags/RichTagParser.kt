package com.lumi.agentpocket

import androidx.annotation.StringRes
import com.lumi.agentpocket.R
import org.json.JSONArray
import org.json.JSONObject

enum class TagDisplayMode {
    COLLAPSE,
    CALLOUT,
    HIDE;

    fun displayLabel(): String = when (this) {
        COLLAPSE -> "折叠收起"
        CALLOUT -> "卡片展开"
        HIDE -> "纯净隐藏"
    }

    @StringRes
    fun displayLabelRes(): Int = when (this) {
        COLLAPSE -> R.string.chat_xml_mode_collapse
        CALLOUT -> R.string.chat_xml_mode_callout
        HIDE -> R.string.chat_xml_mode_hide
    }

    fun next(): TagDisplayMode = when (this) {
        COLLAPSE -> CALLOUT
        CALLOUT -> HIDE
        HIDE -> COLLAPSE
    }

    companion object {
        fun fromWire(raw: String?): TagDisplayMode = when (raw?.trim()?.uppercase()) {
            "COLLAPSE" -> COLLAPSE
            "CALLOUT" -> CALLOUT
            "HIDE" -> HIDE
            else -> COLLAPSE
        }
    }
}

data class XmlTagRule(
    val id: String,
    val pattern: String,
    val label: String,
    val mode: TagDisplayMode,
    val enabled: Boolean = true,
    val isRegex: Boolean = false
)

sealed class RichSegment {
    data class Prose(val text: String) : RichSegment()
    data class TaggedBlock(
        val tagName: String,
        val label: String,
        val content: String,
        val mode: TagDisplayMode,
        val closed: Boolean
    ) : RichSegment()
}

/**
 * SillyTavern (酒馆)-style streaming-safe XML tag-pair parser & rule store.
 * Pure Kotlin + org.json (zero Android UI imports) for fast JVM unit testing and 120Hz Compose rendering.
 */
object RichTagParser {
    const val STORE_KEY: String = "xml_tag_rules_v1"

    val DEFAULT_RULES: List<XmlTagRule> = listOf(
        XmlTagRule(id = "default_thinking", pattern = "thinking", label = "思维/规划", mode = TagDisplayMode.COLLAPSE),
        XmlTagRule(id = "default_thought", pattern = "*thought*", label = "思维/规划", mode = TagDisplayMode.COLLAPSE),
        XmlTagRule(id = "default_planning", pattern = "*planning*", label = "思维/规划", mode = TagDisplayMode.COLLAPSE),
        XmlTagRule(id = "default_plan", pattern = "plan", label = "思维/规划", mode = TagDisplayMode.COLLAPSE),
        XmlTagRule(id = "default_cot", pattern = "cot", label = "思维/规划", mode = TagDisplayMode.COLLAPSE),
        XmlTagRule(id = "default_tucao", pattern = "tucao", label = "附注/吐槽", mode = TagDisplayMode.CALLOUT),
        XmlTagRule(id = "default_commentary", pattern = "commentary", label = "附注/吐槽", mode = TagDisplayMode.CALLOUT),
        XmlTagRule(id = "default_note", pattern = "note", label = "附注/吐槽", mode = TagDisplayMode.CALLOUT),
        XmlTagRule(id = "default_status", pattern = "status", label = "状态栏", mode = TagDisplayMode.CALLOUT),
        XmlTagRule(id = "default_state", pattern = "state", label = "状态栏", mode = TagDisplayMode.CALLOUT),
        XmlTagRule(id = "default_summary", pattern = "summary", label = "状态栏", mode = TagDisplayMode.CALLOUT),
        XmlTagRule(id = "default_memory", pattern = "memory", label = "状态栏", mode = TagDisplayMode.CALLOUT)
    )

    @StringRes
    fun defaultLabelResFor(ruleId: String): Int? = when (ruleId) {
        "default_thinking", "default_thought", "default_planning", "default_plan", "default_cot" ->
            R.string.chat_xml_default_label_thinking
        "default_tucao", "default_commentary", "default_note" ->
            R.string.chat_xml_default_label_note
        "default_status", "default_state", "default_summary", "default_memory" ->
            R.string.chat_xml_default_label_status
        else -> null
    }

    @StringRes
    fun localizedDefaultLabelResForLabel(label: String): Int? = when (label) {
        "思维/规划" -> R.string.chat_xml_default_label_thinking
        "附注/吐槽" -> R.string.chat_xml_default_label_note
        "状态栏" -> R.string.chat_xml_default_label_status
        else -> null
    }

    private data class CompiledRule(
        val rule: XmlTagRule,
        val matcher: (String) -> Boolean
    )

    private data class ParsedOpenTag(
        val tagName: String,
        val endExclusive: Int,
        val selfClosing: Boolean,
        val rawAttributes: String = ""
    )

    private val TAG_LABEL_ATTR_REGEX = Regex(
        """(?:^|\s)(?:title|label|name)\s*=\s*(?:"([^"]+)"|'([^']+)')""",
        RegexOption.IGNORE_CASE
    )

    private val LEADING_SUMMARY_REGEX = Regex(
        """^\s*<summary(?:\s[^>]*)?>(.*?)</summary\s*>\s*""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )

    private val EXCLUDED_GENERIC_HTML_TAGS: Set<String> = setOf(
        "a", "abbr", "address", "area", "article", "aside", "audio",
        "b", "base", "bdi", "bdo", "blockquote", "body", "br", "button",
        "canvas", "caption", "center", "cite", "code", "col", "colgroup",
        "data", "datalist", "dd", "del", "dfn", "dialog", "div", "dl", "dt",
        "em", "embed", "fieldset", "figcaption", "figure", "font", "footer", "form",
        "h1", "h2", "h3", "h4", "h5", "h6", "head", "header", "hgroup", "hr", "html",
        "i", "iframe", "img", "input", "ins", "kbd", "label", "legend", "li", "link",
        "main", "map", "mark", "menu", "meta", "meter", "nav", "noscript",
        "object", "ol", "optgroup", "option", "output", "p", "param", "picture", "pre", "progress",
        "q", "rp", "rt", "ruby", "s", "samp", "script", "search", "section", "select", "slot",
        "small", "source", "span", "strike", "strong", "style", "sub", "summary", "sup", "svg",
        "table", "tbody", "td", "template", "textarea", "tfoot", "th", "thead", "time", "title", "tr", "track", "tt",
        "u", "ul", "var", "video", "wbr"
    )

    private data class FenceMarker(
        val ch: Char,
        val len: Int,
        val lineEndExclusive: Int
    )

    fun isDefaultRuleId(id: String): Boolean = id.startsWith("default_")

    fun normalizePatternInput(raw: String, isRegex: Boolean): String {
        val trimmed = raw.trim()
        if (isRegex || trimmed.isEmpty()) return trimmed
        var s = trimmed
        if (s.startsWith("<")) s = s.removePrefix("<")
        if (s.endsWith(">")) s = s.removeSuffix(">")
        if (s.startsWith("/")) s = s.removePrefix("/")
        return s.trim()
    }

    fun isValidRegexPattern(pattern: String): Boolean {
        if (pattern.isBlank()) return false
        return runCatching { Regex(pattern, RegexOption.IGNORE_CASE) }.isSuccess
    }

    fun matchesRule(tagName: String, rule: XmlTagRule): Boolean {
        if (!rule.enabled) return false
        return compileRule(rule)?.matcher?.invoke(tagName) ?: false
    }

    /**
     * Parses [rawText] into ordered [RichSegment]s using enabled [rules], with optional generic
     * fallback for balanced XML tag pairs (`<tag ...>...</tag>`).
     *
     * - Ignores XML-like tags inside Markdown fenced code blocks (``` / ~~~) and inline backtick spans.
     * - Explicit enabled [rules] match first (including streaming unclosed tags with `closed = false`).
     * - Explicit disabled [rules] opt that tag out of generic fallback.
     * - When [collapseUnmatchedXml] is true, any other balanced non-HTML XML tag pair with non-blank
     *   content becomes a collapsible [RichSegment.TaggedBlock] (`TagDisplayMode.COLLAPSE`).
     * - Unclosed unmatched tags and standard HTML inline/layout tags stay untouched in [RichSegment.Prose].
     * - By default (`includeHidden = false`), [TagDisplayMode.HIDE] blocks are omitted from visible output;
     *   pass `includeHidden = true` to inspect hidden blocks alongside visible ones.
     */
    fun parse(
        rawText: String,
        rules: List<XmlTagRule> = DEFAULT_RULES,
        includeHidden: Boolean = false,
        collapseUnmatchedXml: Boolean = true
    ): List<RichSegment> {
        if (rawText.isEmpty()) return emptyList()
        val compiled = rules.asSequence()
            .filter { it.enabled }
            .mapNotNull { compileRule(it) }
            .toList()
        val compiledDisabled = rules.asSequence()
            .filter { !it.enabled }
            .mapNotNull { compileRule(it) }
            .toList()
        if (compiled.isEmpty() && !collapseUnmatchedXml) return listOf(RichSegment.Prose(rawText))
        if (!rawText.contains('<')) return listOf(RichSegment.Prose(rawText))

        val rawSegments = ArrayList<RichSegment>()
        val proseBuf = StringBuilder()
        var matchedAnyBlock = false

        val len = rawText.length
        var i = 0
        var atLineStart = true
        var openFenceChar: Char? = null
        var openFenceLen = 0

        fun flushProse() {
            if (proseBuf.isNotEmpty()) {
                rawSegments.add(RichSegment.Prose(proseBuf.toString()))
                proseBuf.setLength(0)
            }
        }

        while (i < len) {
            if (atLineStart) {
                val curFence = openFenceChar
                if (curFence == null) {
                    val fence = parseOpeningFence(rawText, i)
                    if (fence != null) {
                        openFenceChar = fence.ch
                        openFenceLen = fence.len
                        proseBuf.append(rawText, i, fence.lineEndExclusive)
                        i = fence.lineEndExclusive
                        atLineStart = i > 0 && rawText[i - 1] == '\n'
                        continue
                    }
                } else {
                    val closeEnd = parseClosingFence(rawText, i, curFence, openFenceLen)
                    if (closeEnd != null) {
                        openFenceChar = null
                        openFenceLen = 0
                        proseBuf.append(rawText, i, closeEnd)
                        i = closeEnd
                        atLineStart = i > 0 && rawText[i - 1] == '\n'
                        continue
                    }
                }
            }

            val c = rawText[i]
            if (openFenceChar != null) {
                proseBuf.append(c)
                atLineStart = (c == '\n')
                i++
                continue
            }

            // Skip closed inline backtick code spans (e.g. `<thinking>`) so inline documentation never gets extracted
            if (c == '`') {
                val spanEnd = findInlineCodeSpanEnd(rawText, i)
                if (spanEnd != null) {
                    proseBuf.append(rawText, i, spanEnd)
                    atLineStart = rawText[spanEnd - 1] == '\n'
                    i = spanEnd
                    continue
                }
            }

            if (c == '<') {
                val openTag = parseOpeningTag(rawText, i)
                if (openTag != null && !openTag.selfClosing) {
                    val matched = compiled.firstOrNull { it.matcher(openTag.tagName) }
                    if (matched != null) {
                        matchedAnyBlock = true
                        val closeRange = findMatchingClosingTag(rawText, openTag.endExclusive, openTag.tagName)
                        val bodyRaw: String
                        val closed: Boolean
                        val nextIdx: Int
                        if (closeRange != null) {
                            bodyRaw = rawText.substring(openTag.endExclusive, closeRange.first)
                            closed = true
                            nextIdx = closeRange.last + 1
                        } else {
                            bodyRaw = stripTrailingPartialClose(
                                rawText.substring(openTag.endExclusive),
                                openTag.tagName
                            )
                            closed = false
                            nextIdx = len
                        }

                        val block = RichSegment.TaggedBlock(
                            tagName = openTag.tagName,
                            label = matched.rule.label.ifBlank { openTag.tagName },
                            content = normalizeBlockContent(bodyRaw),
                            mode = matched.rule.mode,
                            closed = closed
                        )

                        if (block.mode == TagDisplayMode.HIDE && !includeHidden) {
                            // Collapse excessive blank lines left right at the hidden-tag seam
                            if (proseBuf.endsWith("\n\n") && nextIdx < len && rawText[nextIdx] == '\n') {
                                i = nextIdx + 1
                            } else {
                                i = nextIdx
                            }
                            atLineStart = i == 0 || (i > 0 && rawText[i - 1] == '\n')
                            continue
                        }

                        flushProse()
                        rawSegments.add(block)
                        i = nextIdx
                        atLineStart = i == 0 || (i > 0 && rawText[i - 1] == '\n')
                        continue
                    } else if (
                        collapseUnmatchedXml &&
                        !EXCLUDED_GENERIC_HTML_TAGS.contains(openTag.tagName.lowercase()) &&
                        compiledDisabled.none { it.matcher(openTag.tagName) }
                    ) {
                        val closeRange = findMatchingClosingTag(rawText, openTag.endExclusive, openTag.tagName)
                        if (closeRange != null) {
                            val bodyRaw = rawText.substring(openTag.endExclusive, closeRange.first)
                            val (resolvedLabel, resolvedBody) = resolveGenericBlockLabelAndBody(openTag, bodyRaw)
                            if (resolvedBody.isNotBlank()) {
                                matchedAnyBlock = true
                                flushProse()
                                rawSegments.add(
                                    RichSegment.TaggedBlock(
                                        tagName = openTag.tagName,
                                        label = resolvedLabel,
                                        content = resolvedBody,
                                        mode = TagDisplayMode.COLLAPSE,
                                        closed = true
                                    )
                                )
                                i = closeRange.last + 1
                                atLineStart = i == 0 || (i > 0 && rawText[i - 1] == '\n')
                                continue
                            }
                        }
                    }
                }
            }

            proseBuf.append(c)
            atLineStart = (c == '\n')
            i++
        }

        flushProse()

        if (!matchedAnyBlock) {
            return listOf(RichSegment.Prose(rawText))
        }

        return normalizeSegments(rawSegments)
    }

    fun serializeRules(rules: List<XmlTagRule>): String {
        val arr = JSONArray()
        for (rule in rules) {
            arr.put(
                JSONObject()
                    .put("id", rule.id)
                    .put("pattern", rule.pattern)
                    .put("label", rule.label)
                    .put("mode", rule.mode.name)
                    .put("enabled", rule.enabled)
                    .put("isRegex", rule.isRegex)
            )
        }
        return arr.toString()
    }

    fun parseRules(json: String?): List<XmlTagRule> {
        if (json.isNullOrBlank()) return DEFAULT_RULES
        return runCatching {
            val arr = JSONArray(json)
            if (arr.length() == 0) return@runCatching emptyList()
            val out = ArrayList<XmlTagRule>(arr.length())
            for (idx in 0 until arr.length()) {
                val obj = arr.optJSONObject(idx) ?: continue
                val pattern = obj.optString("pattern", "").trim()
                if (pattern.isEmpty()) continue
                val id = obj.optString("id", "").ifBlank { "rule_$idx" }
                val label = obj.optString("label", "").ifBlank { pattern }
                val mode = TagDisplayMode.fromWire(obj.optString("mode", "COLLAPSE"))
                val enabled = obj.optBoolean("enabled", true)
                val isRegex = if (obj.has("isRegex")) {
                    obj.optBoolean("isRegex", false)
                } else {
                    obj.optBoolean("is_regex", false)
                }
                out.add(
                    XmlTagRule(
                        id = id,
                        pattern = pattern,
                        label = label,
                        mode = mode,
                        enabled = enabled,
                        isRegex = isRegex
                    )
                )
            }
            if (out.isEmpty()) DEFAULT_RULES else out
        }.getOrElse { DEFAULT_RULES }
    }

    fun loadRules(store: PocketStore): List<XmlTagRule> =
        runCatching { parseRules(store.get(STORE_KEY, "")) }.getOrElse { DEFAULT_RULES }

    fun saveRules(store: PocketStore, rules: List<XmlTagRule>) {
        runCatching { store.put(STORE_KEY, serializeRules(rules)) }
    }

    private fun normalizeSegments(raw: List<RichSegment>): List<RichSegment> {
        if (raw.isEmpty()) return emptyList()
        val out = ArrayList<RichSegment>(raw.size)

        for (seg in raw) {
            when (seg) {
                is RichSegment.TaggedBlock -> out.add(seg)
                is RichSegment.Prose -> {
                    val cleaned = seg.text.trim('\r', '\n')
                    if (cleaned.isBlank()) continue
                    val prev = out.lastOrNull()
                    if (prev is RichSegment.Prose) {
                        out[out.lastIndex] = RichSegment.Prose(prev.text + cleaned)
                    } else {
                        out.add(RichSegment.Prose(cleaned))
                    }
                }
            }
        }
        return out
    }

    private fun compileRule(rule: XmlTagRule): CompiledRule? {
        val rawPattern = normalizePatternInput(rule.pattern, rule.isRegex)
        if (rawPattern.isEmpty()) return null
        if (rule.isRegex) {
            val regex = runCatching { Regex(rawPattern, RegexOption.IGNORE_CASE) }.getOrNull() ?: return null
            return CompiledRule(rule) { tagName -> regex.matches(tagName) }
        }
        val tokens = rawPattern.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return null
        val matchers: List<(String) -> Boolean> = tokens.map { tok ->
            if (!tok.contains('*')) {
                val exact: (String) -> Boolean = { tagName -> tagName.equals(tok, ignoreCase = true) }
                exact
            } else {
                val regexStr = "^" + tok.split('*').joinToString(".*") { Regex.escape(it) } + "$"
                val regex = Regex(regexStr, RegexOption.IGNORE_CASE)
                val wildcard: (String) -> Boolean = { tagName -> regex.matches(tagName) }
                wildcard
            }
        }
        return CompiledRule(rule) { tagName -> matchers.any { it(tagName) } }
    }

    private fun isTagNameStart(c: Char): Boolean = c.isLetter() || c == '_'

    private fun isTagNameChar(c: Char): Boolean =
        c.isLetterOrDigit() || c == '_' || c == '-' || c == '~' || c == '.' || c == ':'

    private fun parseOpeningTag(text: String, start: Int): ParsedOpenTag? {
        val len = text.length
        if (start + 2 >= len || text[start] != '<') return null
        val first = text[start + 1]
        if (!isTagNameStart(first)) return null

        var j = start + 2
        while (j < len && isTagNameChar(text[j])) j++
        val tagName = text.substring(start + 1, j)
        if (j >= len) return null

        if (text[j] == '>') {
            return ParsedOpenTag(tagName = tagName, endExclusive = j + 1, selfClosing = false)
        }
        if (text[j] == '/' && j + 1 < len && text[j + 1] == '>') {
            return ParsedOpenTag(tagName = tagName, endExclusive = j + 2, selfClosing = true)
        }
        // Only allow attributes when separated by whitespace from tag name (keeps angle brackets like `<a+b>` safe)
        if (!text[j].isWhitespace()) return null

        var k = j + 1
        var quoteChar: Char? = null
        while (k < len) {
            val ch = text[k]
            if (quoteChar != null) {
                if (ch == quoteChar) quoteChar = null
                k++
                continue
            }
            if (ch == '"' || ch == '\'') {
                quoteChar = ch
                k++
                continue
            }
            if (ch == '<' || ch == '\n') return null
            if (ch == '>') {
                val selfClose = k > start + 1 && text[k - 1] == '/'
                val attrEnd = if (selfClose) k - 1 else k
                val rawAttrs = if (attrEnd > j) text.substring(j, attrEnd).trim() else ""
                return ParsedOpenTag(
                    tagName = tagName,
                    endExclusive = k + 1,
                    selfClosing = selfClose,
                    rawAttributes = rawAttrs
                )
            }
            k++
        }
        return null
    }

    private fun parseClosingTag(text: String, start: Int, expectedTagName: String): Int? {
        val len = text.length
        if (start + 3 >= len || text[start] != '<' || text[start + 1] != '/') return null
        var j = start + 2
        while (j < len && isTagNameChar(text[j])) j++
        if (j == start + 2) return null
        val found = text.substring(start + 2, j)
        if (!found.equals(expectedTagName, ignoreCase = true)) return null
        while (j < len && (text[j] == ' ' || text[j] == '\t')) j++
        return if (j < len && text[j] == '>') j else null
    }

    /**
     * Finds the matching `</tagName>` starting from [searchStart], respecting nested same-name tags
     * and Markdown fenced code blocks inside the tagged content.
     */
    private fun findMatchingClosingTag(text: String, searchStart: Int, tagName: String): IntRange? {
        val len = text.length
        var i = searchStart
        var depth = 1
        var atLineStart = searchStart == 0 || text[searchStart - 1] == '\n'
        var openFenceChar: Char? = null
        var openFenceLen = 0

        while (i < len) {
            if (atLineStart) {
                val curFence = openFenceChar
                if (curFence == null) {
                    val fence = parseOpeningFence(text, i)
                    if (fence != null) {
                        openFenceChar = fence.ch
                        openFenceLen = fence.len
                        i = fence.lineEndExclusive
                        atLineStart = i > 0 && text[i - 1] == '\n'
                        continue
                    }
                } else {
                    val closeEnd = parseClosingFence(text, i, curFence, openFenceLen)
                    if (closeEnd != null) {
                        openFenceChar = null
                        openFenceLen = 0
                        i = closeEnd
                        atLineStart = i > 0 && text[i - 1] == '\n'
                        continue
                    }
                }
            }

            val c = text[i]
            if (openFenceChar != null) {
                atLineStart = (c == '\n')
                i++
                continue
            }

            if (c == '`') {
                val spanEnd = findInlineCodeSpanEnd(text, i)
                if (spanEnd != null) {
                    atLineStart = text[spanEnd - 1] == '\n'
                    i = spanEnd
                    continue
                }
            }

            if (c == '<') {
                val closeEndInclusive = parseClosingTag(text, i, tagName)
                if (closeEndInclusive != null) {
                    depth--
                    if (depth == 0) {
                        return i..closeEndInclusive
                    }
                    i = closeEndInclusive + 1
                    atLineStart = false
                    continue
                }
                val nestedOpen = parseOpeningTag(text, i)
                if (nestedOpen != null && !nestedOpen.selfClosing && nestedOpen.tagName.equals(tagName, ignoreCase = true)) {
                    depth++
                    i = nestedOpen.endExclusive
                    atLineStart = false
                    continue
                }
            }

            atLineStart = (c == '\n')
            i++
        }
        return null
    }

    private fun normalizeBlockContent(bodyRaw: String): String {
        if (bodyRaw.isBlank()) return ""
        return if (bodyRaw.contains('\n')) {
            bodyRaw.trimIndent().trim()
        } else {
            bodyRaw.trim()
        }
    }

    private fun extractTagLabelAttribute(rawAttributes: String): String? {
        if (rawAttributes.isBlank()) return null
        val match = TAG_LABEL_ATTR_REGEX.find(rawAttributes) ?: return null
        return (match.groupValues[1].ifBlank { match.groupValues[2] }).trim().ifBlank { null }
    }

    private fun resolveGenericBlockLabelAndBody(openTag: ParsedOpenTag, bodyRaw: String): Pair<String, String> {
        if (openTag.tagName.equals("details", ignoreCase = true)) {
            val summaryMatch = LEADING_SUMMARY_REGEX.find(bodyRaw)
            if (summaryMatch != null) {
                val summaryTitle = summaryMatch.groupValues[1].replace('\n', ' ').trim()
                val rest = normalizeBlockContent(bodyRaw.substring(summaryMatch.range.last + 1))
                val label = summaryTitle.ifBlank { extractTagLabelAttribute(openTag.rawAttributes) ?: openTag.tagName }
                return label to rest
            }
        }
        val attrLabel = extractTagLabelAttribute(openTag.rawAttributes)
        return (attrLabel ?: openTag.tagName) to normalizeBlockContent(bodyRaw)
    }

    private fun stripTrailingPartialClose(body: String, tagName: String): String {
        val lastLt = body.lastIndexOf("</")
        if (lastLt < 0) return body
        val tail = body.substring(lastLt)
        val fullClose = "</$tagName>"
        return if (tail.length < fullClose.length && fullClose.startsWith(tail, ignoreCase = true)) {
            body.substring(0, lastLt)
        } else {
            body
        }
    }

    private fun parseOpeningFence(text: String, lineStart: Int): FenceMarker? {
        val len = text.length
        var p = lineStart
        var spaces = 0
        while (p < len && text[p] == ' ' && spaces < 3) {
            p++
            spaces++
        }
        if (p >= len) return null
        val ch = text[p]
        if (ch != '`' && ch != '~') return null
        var run = 0
        while (p + run < len && text[p + run] == ch) run++
        if (run < 3) return null

        val afterFence = p + run
        var eol = afterFence
        while (eol < len && text[eol] != '\n') eol++
        // Per CommonMark, backtick fence info strings cannot contain backticks
        if (ch == '`') {
            for (k in afterFence until eol) {
                if (text[k] == '`') return null
            }
        }
        val lineEndExclusive = if (eol < len && text[eol] == '\n') eol + 1 else len
        return FenceMarker(ch = ch, len = run, lineEndExclusive = lineEndExclusive)
    }

    private fun parseClosingFence(text: String, lineStart: Int, fenceChar: Char, minLen: Int): Int? {
        val len = text.length
        var p = lineStart
        var spaces = 0
        while (p < len && text[p] == ' ' && spaces < 3) {
            p++
            spaces++
        }
        if (p >= len || text[p] != fenceChar) return null
        var run = 0
        while (p + run < len && text[p + run] == fenceChar) run++
        if (run < minLen) return null
        var q = p + run
        while (q < len && (text[q] == ' ' || text[q] == '\t' || text[q] == '\r')) q++
        return when {
            q >= len -> len
            text[q] == '\n' -> q + 1
            else -> null
        }
    }

    private fun findInlineCodeSpanEnd(text: String, start: Int): Int? {
        val len = text.length
        var ticks = 0
        while (start + ticks < len && text[start + ticks] == '`') ticks++
        if (ticks == 0) return null
        var i = start + ticks
        while (i < len) {
            if (text[i] == '\n' && i + 1 < len && text[i + 1] == '\n') return null
            if (text[i] == '`') {
                var closeTicks = 0
                while (i + closeTicks < len && text[i + closeTicks] == '`') closeTicks++
                if (closeTicks == ticks) return i + closeTicks
                i += closeTicks
                continue
            }
            i++
        }
        return null
    }
}
