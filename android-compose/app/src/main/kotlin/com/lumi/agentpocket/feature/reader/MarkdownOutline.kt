package com.lumi.agentpocket

import androidx.compose.runtime.Immutable

@Immutable
internal data class MarkdownHeadingItem(
    val level: Int,
    val title: String,
    val lineIndex: Int,
    val chunkIndex: Int = 0
)

private val HEADING_LINK_REGEX = Regex("""\[([^\]]+)]\([^)]+\)""")
private val HEADING_INLINE_CODE_REGEX = Regex("""`([^`]+)`""")
private val REF_LINK_DEF_LINE_REGEX = Regex("""^\s{0,3}\[[^\]]+]:\s*\S+""")

/**
 * Extracts `#` / `##` / `###` ATX headings from Markdown content while skipping fenced code blocks
 * (` ``` ` and `~~~`). Cleans optional trailing `#` markers and Markdown link wrappers for crisp display.
 */
internal fun extractMarkdownHeadings(content: String): List<MarkdownHeadingItem> {
    if (content.isEmpty() || !content.contains('#')) return emptyList()
    val lines = content.replace("\r\n", "\n").replace('\r', '\n').split('\n')
    val headings = ArrayList<MarkdownHeadingItem>()
    var activeFenceChar: Char? = null
    var activeFenceLen = 0

    for (lineIdx in lines.indices) {
        val line = lines[lineIdx]
        val fenceUpdate = updateFenceState(line, activeFenceChar, activeFenceLen)
        activeFenceChar = fenceUpdate.first
        activeFenceLen = fenceUpdate.second
        if (fenceUpdate.third) continue
        if (activeFenceChar != null) continue

        val parsed = parseOutlineHeadingLine(line) ?: continue
        headings.add(
            MarkdownHeadingItem(
                level = parsed.first,
                title = parsed.second,
                lineIndex = lineIdx,
                chunkIndex = 0
            )
        )
    }
    return headings
}

/**
 * Splits a Markdown document into fence-safe render chunks AND produces heading outline items
 * whose [MarkdownHeadingItem.chunkIndex] maps directly to the chunk containing that heading.
 *
 * When the document has >= 2 headings (and no top-level reference link definitions), splits
 * cleanly before each `#`/`##`/`###` heading so tapping an outline item scrolls accurately in
 * both Rendered and Raw modes.
 */
internal fun splitMarkdownChunksWithOutline(
    content: String,
    chunkThresholdChars: Int = 6_000,
    targetChunkChars: Int = 3_200
): Pair<List<String>, List<MarkdownHeadingItem>> {
    if (content.isEmpty()) return listOf(content) to emptyList()
    val rawHeadings = extractMarkdownHeadings(content)
    val lines = content.replace("\r\n", "\n").replace('\r', '\n').split('\n')
    val hasRefDefs = lines.any { REF_LINK_DEF_LINE_REGEX.containsMatchIn(it) }

    if (rawHeadings.size < 2 || hasRefDefs) {
        val fallbackChunks = splitMarkdownIntoRenderChunks(content, chunkThresholdChars, targetChunkChars)
        val mapped = mapHeadingsToFallbackChunks(rawHeadings, lines, fallbackChunks)
        return fallbackChunks to mapped
    }

    val headingByLine = rawHeadings.associateBy { it.lineIndex }
    val chunks = ArrayList<String>(rawHeadings.size + 4)
    val headingChunkMap = HashMap<Int, Int>(rawHeadings.size)
    val buf = StringBuilder(targetChunkChars + 256)
    var activeFenceChar: Char? = null
    var activeFenceLen = 0

    fun flushBuffer() {
        val built = buf.toString().trimEnd()
        if (built.isNotEmpty()) chunks.add(built)
        buf.setLength(0)
    }

    for (lineIdx in lines.indices) {
        val line = lines[lineIdx]
        val fenceUpdate = updateFenceState(line, activeFenceChar, activeFenceLen)
        val wasInFence = activeFenceChar != null
        activeFenceChar = fenceUpdate.first
        activeFenceLen = fenceUpdate.second

        val heading = if (!wasInFence && activeFenceChar == null && !fenceUpdate.third) {
            headingByLine[lineIdx]
        } else {
            null
        }
        if (heading != null) {
            flushBuffer()
            headingChunkMap[lineIdx] = chunks.size
        }

        val canSplitOnBlank = activeFenceChar == null &&
            !fenceUpdate.third &&
            buf.length >= targetChunkChars &&
            line.trim().isEmpty()

        if (buf.isNotEmpty()) buf.append('\n')
        buf.append(line)

        if (canSplitOnBlank) {
            flushBuffer()
        }
    }
    flushBuffer()

    val finalChunks = if (chunks.isEmpty()) listOf(content) else chunks
    val mappedHeadings = rawHeadings.map { h ->
        val chunkIdx = (headingChunkMap[h.lineIndex] ?: 0).coerceIn(0, finalChunks.lastIndex)
        h.copy(chunkIndex = chunkIdx)
    }
    return finalChunks to mappedHeadings
}

private fun mapHeadingsToFallbackChunks(
    headings: List<MarkdownHeadingItem>,
    lines: List<String>,
    chunks: List<String>
): List<MarkdownHeadingItem> {
    if (headings.isEmpty() || chunks.size <= 1) return headings
    return headings.map { h ->
        val rawLine = lines.getOrNull(h.lineIndex)?.trim().orEmpty()
        val matchedIdx = chunks.indexOfFirst { chunk -> rawLine.isNotEmpty() && chunk.contains(rawLine) }
        h.copy(chunkIndex = if (matchedIdx >= 0) matchedIdx else 0)
    }
}

/**
 * Updates active fenced code block state for a single line.
 * Returns Triple(nextFenceChar, nextFenceLen, isFenceDelimiterLine).
 */
private fun updateFenceState(
    line: String,
    activeFenceChar: Char?,
    activeFenceLen: Int
): Triple<Char?, Int, Boolean> {
    var spaces = 0
    while (spaces < line.length && line[spaces] == ' ' && spaces < 4) spaces++
    if (spaces >= 4) return Triple(activeFenceChar, activeFenceLen, false)

    val trimmed = line.substring(spaces)
    val first = trimmed.firstOrNull()
    if (first != '`' && first != '~') return Triple(activeFenceChar, activeFenceLen, false)

    var count = 0
    while (count < trimmed.length && trimmed[count] == first) count++
    if (count < 3) return Triple(activeFenceChar, activeFenceLen, false)

    if (activeFenceChar == null) {
        val info = trimmed.substring(count)
        // CommonMark: backtick fence info string cannot contain backticks
        if (first == '`' && info.contains('`')) {
            return Triple(null, 0, false)
        }
        return Triple(first, count, true)
    }

    if (activeFenceChar == first && count >= activeFenceLen) {
        val rest = trimmed.substring(count)
        if (rest.all { it == ' ' || it == '\t' || it == '\r' }) {
            return Triple(null, 0, true)
        }
    }
    return Triple(activeFenceChar, activeFenceLen, false)
}

private fun parseOutlineHeadingLine(line: String): Pair<Int, String>? {
    var spaces = 0
    while (spaces < line.length && line[spaces] == ' ' && spaces < 4) spaces++
    if (spaces >= 4) return null

    val trimmed = line.substring(spaces)
    var level = 0
    while (level < trimmed.length && trimmed[level] == '#' && level < 4) level++
    if (level !in 1..3) return null
    if (level >= trimmed.length || (trimmed[level] != ' ' && trimmed[level] != '\t')) return null

    var title = trimmed.substring(level).trim()
    // Strip optional CommonMark closing hash sequence
    var end = title.length
    while (end > 0 && title[end - 1] == '#') end--
    if (end < title.length && (end == 0 || title[end - 1] == ' ' || title[end - 1] == '\t')) {
        title = title.substring(0, end).trimEnd()
    }
    // Clean inline markdown wrappers for concise outline label
    title = HEADING_LINK_REGEX.replace(title, "$1")
    title = HEADING_INLINE_CODE_REGEX.replace(title, "$1")
    title = title.replace("**", "").replace("__", "").trim()
    return if (title.isEmpty()) null else (level to title)
}
