package com.lumi.agentpocket

import android.util.LruCache
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.res.stringResource
import com.lumi.agentpocket.R
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.capsule.ContinuousCapsule
import com.kyant.capsule.ContinuousRoundedRectangle
import com.mikepenz.markdown.annotator.annotatorSettings
import com.mikepenz.markdown.annotator.buildMarkdownAnnotatedString
import com.mikepenz.markdown.compose.LocalMarkdownComponents
import com.mikepenz.markdown.compose.MarkdownElement
import com.mikepenz.markdown.compose.components.markdownComponents
import com.mikepenz.markdown.m3.Markdown
import com.mikepenz.markdown.m3.markdownColor
import com.mikepenz.markdown.m3.markdownTypography
import com.mikepenz.markdown.model.MarkdownTypography
import com.mikepenz.markdown.model.State
import com.mikepenz.markdown.model.markdownAnimations
import com.mikepenz.markdown.model.markdownPadding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.MarkdownTokenTypes
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.ast.getTextInNode
import org.intellij.markdown.flavours.gfm.GFMElementTypes
import org.intellij.markdown.flavours.gfm.GFMTokenTypes

private val TRUNCATED_LINE_REGEX = Regex("""^\s*<truncated\s+(\d+)\s+bytes>\s*$""", RegexOption.IGNORE_CASE)
private val FENCE_OPEN_REGEX = Regex("""^\s{0,3}(`{3,}|~{3,})(.*)$""")

/**
 * Heals broken Markdown fences caused by upstream compact-log truncation (e.g. `<truncated 1428 bytes>`
 * swallowing a closing code fence so all trailing Markdown headings/lists get trapped inside a raw code box).
 */
internal fun sanitizeMarkdownForDisplay(
    raw: String,
    formatTruncatedNote: (String) -> String = { bytes -> "> *（原文此处被精简日志截断 $bytes 字节）*" }
): String {
    if (!raw.contains("```") && !raw.contains("~~~")) return raw
    if (!raw.contains("<truncated", ignoreCase = true)) return raw

    val lines = raw.split('\n')
    val out = ArrayList<String>(lines.size + 4)
    var openFenceChar: Char? = null
    var openFenceLen = 0

    for (idx in lines.indices) {
        val line = lines[idx]
        val trimmed = line.trimStart()
        val curChar = openFenceChar
        if (curChar == null) {
            val m = FENCE_OPEN_REGEX.matchEntire(line)
            if (m != null) {
                val fence = m.groupValues[1]
                val info = m.groupValues[2]
                // Backtick info strings cannot contain backticks per CommonMark
                if (fence[0] != '`' || !info.contains('`')) {
                    openFenceChar = fence[0]
                    openFenceLen = fence.length
                }
            }
            out.add(line)
        } else {
            // Check if this line is a normal closing fence
            val isClosing = trimmed.length >= openFenceLen &&
                trimmed.all { it == curChar || it == ' ' || it == '\t' || it == '\r' } &&
                trimmed.takeWhile { it == curChar }.length >= openFenceLen
            if (isClosing) {
                openFenceChar = null
                openFenceLen = 0
                out.add(line)
                continue
            }

            // Check if upstream truncation cut inside this open fence
            val truncMatch = TRUNCATED_LINE_REGEX.matchEntire(line)
            if (truncMatch != null) {
                // Only auto-close if there is no matching closing fence before the next markdown section or EOF
                val hasClosingAhead = (idx + 1 until lines.size).any { j ->
                    val t = lines[j].trimStart()
                    t.length >= openFenceLen &&
                        t.all { it == curChar || it == ' ' || it == '\t' || it == '\r' } &&
                        t.takeWhile { it == curChar }.length >= openFenceLen
                }
                if (!hasClosingAhead) {
                    val bytes = truncMatch.groupValues[1]
                    out.add(curChar.toString().repeat(openFenceLen))
                    out.add("")
                    out.add(formatTruncatedNote(bytes))
                    out.add("")
                    openFenceChar = null
                    openFenceLen = 0
                    continue
                }
            }
            out.add(line)
        }
    }
    return out.joinToString("\n")
}

/**
 * Process-wide LRU cache of pre-parsed GFM Markdown ASTs so fast-scrolling 120Hz LazyColumn
 * never re-parses Markdown on the main thread when bubbles re-enter the viewport.
 */
internal object MarkdownAstCache {
    private val cache = LruCache<String, State.Success>(140)

    private fun keyOf(content: String): String = "${content.length}:${content.hashCode()}:${content.take(24)}"

    fun get(content: String): State.Success? {
        val hit = synchronized(cache) { cache.get(keyOf(content)) }
        return if (hit != null && hit.content == content) hit else null
    }

    fun getOrParse(content: String): State.Success {
        get(content)?.let { return it }
        val success = parseChatMarkdown(content)
        synchronized(cache) { cache.put(keyOf(content), success) }
        return success
    }
}

/**
 * Fast single-pass heuristic to detect whether text uses Markdown formatting.
 * Plain text (most short user messages & casual replies) skips AST parsing & Markdown tree overhead completely.
 */
internal fun hasMarkdownSyntax(text: String, isStreaming: Boolean = false): Boolean {
    val len = text.length
    if (len == 0) return false
    var lineStart = true
    var sawPossibleItalicOpener = false
    var i = 0
    while (i < len) {
        val c = text[i]
        if (c == '\n') {
            lineStart = true
            i++
            continue
        }
        if (c == '`' || c == '|') return true
        if ((c == '*' || c == '_' || c == '~') && i + 1 < len && text[i + 1] == c) return true
        if (isStreaming && c == '~' && i == len - 1 && (i == 0 || text[i - 1] != '\\')) return true
        if (c == '*' && (i == 0 || text[i - 1] != '\\')) {
            if (isStreaming) return true
            if (sawPossibleItalicOpener && i > 0 && !text[i - 1].isWhitespace()) return true
            if (i + 1 < len && !text[i + 1].isWhitespace()) sawPossibleItalicOpener = true
        }
        if (c == ']' && i + 1 < len && text[i + 1] == '(') return true
        if (lineStart) {
            if (c == ' ' || c == '\t') {
                i++
                continue
            }
            if (c == '#' || c == '>') return true
            if ((c == '-' || c == '*' || c == '+') && i + 1 < len && text[i + 1] == ' ') return true
            if (c == '-' && i + 2 < len && text[i + 1] == '-' && text[i + 2] == '-') return true
            if (c in '0'..'9') {
                var j = i + 1
                while (j < len && j - i < 4 && text[j] in '0'..'9') j++
                if (j + 1 < len && text[j] == '.' && text[j + 1] == ' ') return true
            }
            lineStart = false
        }
        i++
    }
    return false
}

internal data class ExtractedCodeBlock(
    val language: String,
    val code: String
)

internal fun extractCodeBlockContent(content: String, node: ASTNode, isFence: Boolean): ExtractedCodeBlock {
    if (!isFence) {
        val raw = node.getTextInNode(content).toString()
        val dedented = raw.lines().joinToString("\n") { line ->
            when {
                line.startsWith("    ") -> line.drop(4)
                line.startsWith("\t") -> line.drop(1)
                else -> line
            }
        }.trimEnd('\n', '\r')
        return ExtractedCodeBlock(language = "", code = dedented)
    }

    var lang = ""
    val sb = StringBuilder()
    var sawStartFence = false
    for (child in node.children) {
        when (child.type) {
            MarkdownTokenTypes.CODE_FENCE_START -> sawStartFence = true
            MarkdownTokenTypes.FENCE_LANG -> lang = child.getTextInNode(content).toString().trim()
            MarkdownTokenTypes.CODE_FENCE_CONTENT -> sb.append(child.getTextInNode(content))
            MarkdownTokenTypes.EOL -> {
                if (sawStartFence && sb.isNotEmpty()) sb.append('\n')
            }
            MarkdownTokenTypes.CODE_FENCE_END -> break
        }
    }
    val cleaned = sb.toString().trimEnd('\n', '\r')
    return ExtractedCodeBlock(language = lang, code = cleaned)
}

/**
 * Restrained per-level indentation step for mobile chat bubbles.
 * Because nested lists render directly inside the parent item's full-width Column (rather than
 * compounding inside the parent marker's Row), total cumulative indent stays strictly <= 18.dp:
 * - depth 0: 0.dp (flush with bubble content)
 * - depth 1: +10.dp (10.dp total)
 * - depth 2: +8.dp (18.dp total)
 * - depth 3+: +0.dp (capped at 18.dp so deeply nested AI outlines stay wide & legible)
 */
internal fun computeMarkdownListStepIndentDp(depth: Int): Int = when {
    depth <= 0 -> 0
    depth == 1 -> 10
    depth == 2 -> 8
    else -> 0
}

internal fun extractOrderedListMarker(content: String, listItemNode: ASTNode, fallbackNumber: Int): String {
    val raw = listItemNode.children
        .firstOrNull { it.type == MarkdownTokenTypes.LIST_NUMBER }
        ?.getTextInNode(content)
        ?.toString()
        ?.trim()
        .orEmpty()
    if (raw.isEmpty()) return "$fallbackNumber."
    return if (raw.endsWith('.') || raw.endsWith(')')) raw else "$raw."
}

internal fun extractTaskListChecked(content: String, listItemNode: ASTNode): Boolean? {
    val boxNode = listItemNode.children.firstOrNull { it.type == GFMTokenTypes.CHECK_BOX } ?: return null
    val raw = boxNode.getTextInNode(content).toString()
    return raw.contains('x', ignoreCase = true)
}

/**
 * Pure semantic-color budget resolver for Markdown body typography (ISS-239):
 * Reserves theme accent strictly for interactive elements (links, active controls, user bubbles),
 * while list markers, ordered numbers, inline code chips, and quote bars stay in calm ink hierarchy
 * across both Liquid Glass and Paper Journal.
 */
internal data class MarkdownBodyInkSpec(
    val inlineCodeInk: Color,
    val inlineCodeBg: Color,
    val orderedListNumberColor: Color,
    val depth0BulletColor: Color,
    val depth1BulletColor: Color,
    val depth2BulletColor: Color,
    val blockQuoteBarColor: Color,
)

internal fun resolveMarkdownBodyInkSpec(
    ink: Color,
    nightMode: Boolean,
    paper: Boolean,
    onAccentSurface: Boolean,
): MarkdownBodyInkSpec = when {
    onAccentSurface -> MarkdownBodyInkSpec(
        inlineCodeInk = Color.White,
        inlineCodeBg = Color.White.copy(alpha = 0.22f),
        orderedListNumberColor = Color.White.copy(alpha = 0.86f),
        depth0BulletColor = Color.White.copy(alpha = 0.72f),
        depth1BulletColor = Color.White.copy(alpha = 0.56f),
        depth2BulletColor = Color.White.copy(alpha = 0.48f),
        blockQuoteBarColor = Color.White.copy(alpha = 0.60f),
    )
    paper -> {
        val muted = JournalPaper.inkMuted(nightMode)
        MarkdownBodyInkSpec(
            inlineCodeInk = JournalPaper.inlineCodeInk(nightMode),
            inlineCodeBg = JournalPaper.inlineCodeBg(nightMode),
            orderedListNumberColor = muted,
            depth0BulletColor = muted.copy(alpha = 0.86f),
            depth1BulletColor = muted.copy(alpha = 0.68f),
            depth2BulletColor = muted.copy(alpha = 0.56f),
            blockQuoteBarColor = JournalPaper.ruleStrong(nightMode).copy(alpha = 0.55f),
        )
    }
    else -> MarkdownBodyInkSpec(
        inlineCodeInk = ink.copy(alpha = if (nightMode) 0.94f else 0.92f),
        inlineCodeBg = ink.copy(alpha = if (nightMode) 0.13f else 0.075f),
        orderedListNumberColor = ink.copy(alpha = if (nightMode) 0.68f else 0.62f),
        depth0BulletColor = ink.copy(alpha = if (nightMode) 0.56f else 0.52f),
        depth1BulletColor = ink.copy(alpha = 0.46f),
        depth2BulletColor = ink.copy(alpha = 0.40f),
        blockQuoteBarColor = ink.copy(alpha = if (nightMode) 0.34f else 0.28f),
    )
}

/**
 * Shared 120Hz-friendly chat Markdown renderer:
 * - Auto-heals code fences severed by upstream `<truncated N bytes>` logs
 * - Plain text fast path (zero AST/Markdown overhead)
 * - Off-thread Dispatchers.Default AST parsing + LRU cache (zero main-thread jank on fling)
 * - Compact mobile-first nested list layout (max 18dp cumulative indent, calm ink-hierarchy markers)
 * - Calm neutral ink-tinted inline code styling & crisp rounded blockquotes
 * - Code blocks default to soft-wrap (`自动换行`) with a 1-tap toggle back to horizontal scroll (`普通滚动`)
 * - Custom multi-line wrapping GFM table renderer without BoxWithConstraints / IntrinsicSize.Min
 */
@Composable
internal fun ChatMarkdown(
    content: String,
    modifier: Modifier = Modifier,
    nightMode: Boolean = false,
    accent: Color = Color.Unspecified,
    onAccentSurface: Boolean = false,
    stableKey: String = "",
    isStreaming: Boolean = false,
    richRefs: List<PocketModels.RichMediaRef> = emptyList(),
    onOpenExternalLink: ((String) -> Unit)? = null
) {
    val ctx = LocalContext.current
    val safeUriHandler = remember(ctx, onOpenExternalLink) {
        object : UriHandler {
            override fun openUri(uri: String) {
                if (onOpenExternalLink != null) {
                    onOpenExternalLink(uri)
                } else {
                    SafeExternalLink.openExternalHttpsLink(ctx, uri)
                }
            }
        }
    }
    val sanitized = remember(content, ctx) {
        sanitizeMarkdownForDisplay(content) { bytes ->
            ctx.getString(R.string.chat_markdown_truncated_note, bytes)
        }
    }
    val bodyStyle = MaterialTheme.typography.bodyMedium.copy(
        fontSize = 14.5.sp,
        lineHeight = 21.5.sp
    )
    val paper = LocalPaperJournal.current
    val ink = LocalContentColor.current
    val resolvedAccent = when {
        onAccentSurface -> Color.White.copy(alpha = 0.92f)
        paper -> JournalPaper.margin(nightMode)
        accent != Color.Unspecified -> accent
        else -> MaterialTheme.colorScheme.primary
    }
    val isMarkdown = remember(sanitized, isStreaming) { hasMarkdownSyntax(sanitized, isStreaming) }
    val markers = LocalParagraphMarkers.current
    if (!isMarkdown) {
        var layout by remember(stableKey) { mutableStateOf<androidx.compose.ui.text.TextLayoutResult?>(null) }
        val starts = remember(sanitized) { paragraphStarts(sanitized) }
        val hasAnyLinks = remember(sanitized, richRefs) {
            resolveSafeRichLinkRefs(richRefs).isNotEmpty() || sanitized.contains("https://", ignoreCase = true)
        }
        if (hasAnyLinks) {
            val annotated = remember(sanitized, richRefs, resolvedAccent, safeUriHandler) {
                buildPlainTextWithHttpsLinks(
                    text = sanitized,
                    richRefs = richRefs,
                    linkColor = resolvedAccent,
                    onOpenHref = { href -> safeUriHandler.openUri(href) }
                )
            }
            Text(
                text = annotated,
                style = bodyStyle,
                color = ink,
                onTextLayout = { if (markers != null) layout = it },
                modifier = modifier.then(markers?.track(stableKey, starts, layout) ?: Modifier)
            )
        } else {
            Text(
                text = sanitized,
                style = bodyStyle,
                color = ink,
                onTextLayout = { if (markers != null) layout = it },
                modifier = modifier.then(markers?.track(stableKey, starts, layout) ?: Modifier)
            )
        }
        return
    }

    val markdownSource = remember(sanitized, richRefs) {
        if (richRefs.isEmpty()) sanitized else rewriteMarkdownWithRichLinks(sanitized, richRefs)
    }

    // Key by stable message ID when provided so streaming chunks NEVER tear down the rendered
    // Markdown tree or flash raw unstyled `**###` plain text while the next AST parses off-thread.
    val stateKey = stableKey.ifEmpty { markdownSource }
    var parsed by remember(stateKey) {
        mutableStateOf(if (isStreaming) null else MarkdownAstCache.get(markdownSource))
    }
    val cachedNow = if (isStreaming) null else MarkdownAstCache.get(markdownSource)
    val displayParsed = cachedNow ?: parsed

    LaunchedEffect(markdownSource, isStreaming) {
        if (cachedNow != null) {
            if (parsed !== cachedNow) parsed = cachedNow
            return@LaunchedEffect
        }
        val next = withContext(Dispatchers.Default) {
            if (isStreaming) parseChatMarkdown(markdownSource, isStreaming = true)
            else MarkdownAstCache.getOrParse(markdownSource)
        }
        parsed = next
    }

    if (displayParsed == null) {
        val fallback = remember(sanitized, isStreaming) {
            if (isStreaming) streamingMarkdownFallback(sanitized) else sanitized
        }
        Text(
            text = fallback,
            style = bodyStyle,
            color = ink,
            modifier = modifier
        )
        return
    }
    val bodyInkSpec = remember(ink, nightMode, paper, onAccentSurface) {
        resolveMarkdownBodyInkSpec(
            ink = ink,
            nightMode = nightMode,
            paper = paper,
            onAccentSurface = onAccentSurface
        )
    }
    val inlineCodeInk = bodyInkSpec.inlineCodeInk
    val inlineCodeBg = bodyInkSpec.inlineCodeBg

    val smallHeading = bodyStyle.copy(fontSize = 14.5.sp, lineHeight = 21.sp, fontWeight = FontWeight.SemiBold)
    val typography = markdownTypography(
        h1 = bodyStyle.copy(fontSize = 17.sp, lineHeight = 23.5.sp, fontWeight = FontWeight.Bold),
        h2 = bodyStyle.copy(fontSize = 15.8.sp, lineHeight = 22.5.sp, fontWeight = FontWeight.Bold),
        h3 = bodyStyle.copy(fontSize = 14.8.sp, lineHeight = 21.5.sp, fontWeight = FontWeight.SemiBold),
        h4 = smallHeading,
        h5 = smallHeading,
        h6 = smallHeading,
        text = bodyStyle,
        paragraph = bodyStyle,
        inlineCode = bodyStyle.copy(
            fontFamily = FontFamily.Monospace,
            fontSize = 12.6.sp,
            lineHeight = 19.sp,
            fontWeight = FontWeight.Medium,
            color = inlineCodeInk
        ),
        ordered = bodyStyle,
        bullet = bodyStyle,
        list = bodyStyle,
        quote = bodyStyle.copy(
            fontSize = 13.8.sp, lineHeight = 20.5.sp,
            color = if (paper) JournalPaper.ink(nightMode) else ink.copy(alpha = 0.84f)
        ),
        table = bodyStyle.copy(fontSize = 13.sp, lineHeight = 18.5.sp)
    )
    val colors = markdownColor(
        text = ink,
        codeBackground = ink.copy(alpha = 0.06f),
        inlineCodeBackground = inlineCodeBg,
        dividerColor = ink.copy(alpha = 0.12f),
        tableBackground = Color.Transparent
    )
    val padding = markdownPadding(
        block = 5.dp,
        list = 3.dp,
        listItemTop = 2.dp,
        listItemBottom = 2.dp,
        listIndent = 0.dp
    )
    val animations = markdownAnimations(animateTextSize = { this })
    val sourceParagraphs = remember(displayParsed.content, markers) {
        if (markers == null) emptyMap() else paragraphStarts(displayParsed.content).entries.associate { it.value to it.key }
    }
    val parentParagraph = LocalMarkdownComponents.current.paragraph
    val components = remember(nightMode, resolvedAccent, bodyInkSpec, markers, stableKey, parentParagraph, sourceParagraphs) {
        markdownComponents(
            paragraph = { model ->
                if (markers == null) parentParagraph(model)
                else {
                    val keys = remember(model.content, model.node) {
                        val start = model.node.startOffset
                        val text = model.content.substring(start, model.node.endOffset).trim()
                        val key = sourceParagraphs[start] ?: ParagraphKey(text, 0)
                        mapOf(key to 0)
                    }
                    Box(markers.track(stableKey, keys)) { parentParagraph(model) }
                }
            },
            orderedList = { model ->
                PocketMarkdownList(
                    content = model.content,
                    node = model.node,
                    isOrdered = true,
                    depth = 0,
                    accent = resolvedAccent,
                    bodyInkSpec = bodyInkSpec
                )
            },
            unorderedList = { model ->
                PocketMarkdownList(
                    content = model.content,
                    node = model.node,
                    isOrdered = false,
                    depth = 0,
                    accent = resolvedAccent,
                    bodyInkSpec = bodyInkSpec
                )
            },
            blockQuote = { model ->
                PocketMarkdownBlockQuote(
                    night = nightMode,
                    content = model.content,
                    node = model.node,
                    barColor = bodyInkSpec.blockQuoteBarColor
                )
            },
            codeFence = { model ->
                PocketMarkdownCodeBlock(
                    night = nightMode,
                    content = model.content,
                    node = model.node,
                    isFence = true
                )
            },
            codeBlock = { model ->
                PocketMarkdownCodeBlock(
                    night = nightMode,
                    content = model.content,
                    node = model.node,
                    isFence = false
                )
            },
            table = { model ->
                PocketMarkdownTable(
                    content = model.content,
                    node = model.node,
                    typography = model.typography
                )
            }
        )
    }
    CompositionLocalProvider(LocalUriHandler provides safeUriHandler) {
        Markdown(
            state = displayParsed,
            modifier = modifier,
            colors = colors,
            typography = typography,
            padding = padding,
            animations = animations,
            components = components
        )
    }
}

@Composable
private fun PocketMarkdownList(
    content: String,
    node: ASTNode,
    isOrdered: Boolean,
    depth: Int,
    accent: Color,
    bodyInkSpec: MarkdownBodyInkSpec
) {
    val components = LocalMarkdownComponents.current
    val ink = LocalContentColor.current
    val stepIndent = computeMarkdownListStepIndentDp(depth).dp
    val listItems = remember(node) {
        node.children.filter { it.type == MarkdownElementTypes.LIST_ITEM }
    }
    if (listItems.isEmpty()) return

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = stepIndent, top = if (depth == 0) 2.dp else 3.dp, bottom = if (depth == 0) 2.dp else 1.dp),
        verticalArrangement = Arrangement.spacedBy(if (depth == 0) 5.dp else 3.5.dp)
    ) {
        listItems.forEachIndexed { idx, itemNode ->
            val taskChecked = remember(content, itemNode) { extractTaskListChecked(content, itemNode) }
            val orderedMarker = remember(content, itemNode, idx, isOrdered) {
                if (isOrdered) extractOrderedListMarker(content, itemNode, idx + 1) else ""
            }
            val meaningfulChildren = remember(itemNode) {
                itemNode.children.filter { child ->
                    child.type != MarkdownTokenTypes.LIST_BULLET &&
                        child.type != MarkdownTokenTypes.LIST_NUMBER &&
                        child.type != MarkdownTokenTypes.EOL &&
                        child.type != MarkdownTokenTypes.WHITE_SPACE &&
                        child.type != GFMTokenTypes.CHECK_BOX
                }
            }
            val primaryChild = meaningfulChildren.firstOrNull { child ->
                child.type != MarkdownElementTypes.ORDERED_LIST &&
                    child.type != MarkdownElementTypes.UNORDERED_LIST
            }
            val remainingChildren = if (primaryChild != null) {
                meaningfulChildren.filter { it !== primaryChild }
            } else {
                meaningfulChildren
            }

            Column(modifier = Modifier.fillMaxWidth()) {
                if (primaryChild != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Top
                    ) {
                        when {
                            taskChecked != null -> {
                                val boxShape = ContinuousRoundedRectangle(4.dp)
                                Box(
                                    modifier = Modifier
                                        .padding(top = 4.dp, end = 6.dp)
                                        .size(13.5.dp)
                                        .clip(boxShape)
                                        .background(if (taskChecked) accent.copy(alpha = 0.85f) else Color.Transparent)
                                        .border(1.1.dp, if (taskChecked) accent else ink.copy(alpha = 0.36f), boxShape),
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (taskChecked) {
                                        Text(
                                            text = "✓",
                                            fontSize = 9.sp,
                                            lineHeight = 9.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = Color.White
                                        )
                                    }
                                }
                            }
                            isOrdered -> {
                                Text(
                                    text = orderedMarker,
                                    fontSize = 13.5.sp,
                                    lineHeight = 21.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = bodyInkSpec.orderedListNumberColor,
                                    style = TextStyle(fontFeatureSettings = "tnum"),
                                    modifier = Modifier
                                        .widthIn(min = 17.dp)
                                        .padding(end = 4.dp)
                                )
                            }
                            depth == 0 -> {
                                Box(
                                    modifier = Modifier
                                        .padding(top = 8.5.dp, end = 7.dp)
                                        .size(5.dp)
                                        .clip(CircleShape)
                                        .background(bodyInkSpec.depth0BulletColor)
                                )
                            }
                            depth == 1 -> {
                                Box(
                                    modifier = Modifier
                                        .padding(top = 8.5.dp, end = 7.dp)
                                        .size(4.5.dp)
                                        .border(1.15.dp, bodyInkSpec.depth1BulletColor, CircleShape)
                                )
                            }
                            else -> {
                                Box(
                                    modifier = Modifier
                                        .padding(top = 9.dp, end = 6.dp)
                                        .size(3.5.dp)
                                        .clip(CircleShape)
                                        .background(bodyInkSpec.depth2BulletColor)
                                )
                            }
                        }

                        Box(modifier = Modifier.weight(1f)) {
                            MarkdownElement(
                                node = primaryChild,
                                components = components,
                                content = content,
                                includeSpacer = false
                            )
                        }
                    }
                }

                remainingChildren.forEach { child ->
                    when (child.type) {
                        MarkdownElementTypes.ORDERED_LIST -> {
                            PocketMarkdownList(
                                content = content,
                                node = child,
                                isOrdered = true,
                                depth = depth + 1,
                                accent = accent,
                                bodyInkSpec = bodyInkSpec
                            )
                        }
                        MarkdownElementTypes.UNORDERED_LIST -> {
                            PocketMarkdownList(
                                content = content,
                                node = child,
                                isOrdered = false,
                                depth = depth + 1,
                                accent = accent,
                                bodyInkSpec = bodyInkSpec
                            )
                        }
                        else -> {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = if (depth == 0) 10.dp else 6.dp, top = 3.dp)
                            ) {
                                MarkdownElement(
                                    node = child,
                                    components = components,
                                    content = content,
                                    includeSpacer = false
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PocketMarkdownBlockQuote(
    night: Boolean,
    content: String,
    node: ASTNode,
    barColor: Color
) {
    val components = LocalMarkdownComponents.current
    val ink = LocalContentColor.current
    val paper = LocalPaperJournal.current
    val shape = RoundedCornerShape(10.dp)
    val bg = ink.copy(alpha = 0.045f)
    val quoteChildren = remember(node) {
        node.children.filter { child ->
            child.type != MarkdownTokenTypes.BLOCK_QUOTE &&
                child.type != MarkdownTokenTypes.EOL &&
                child.type != MarkdownTokenTypes.WHITE_SPACE
        }
    }
    if (quoteChildren.isEmpty()) return

    val surface = if (paper) {
        Modifier.journalInset(night, quote = true)
    } else {
        Modifier
            .clip(shape)
            .background(bg)
            .drawBehind {
                val barW = 3.dp.toPx()
                val vInset = 5.dp.toPx()
                val barH = (size.height - vInset * 2f).coerceAtLeast(8.dp.toPx())
                drawRoundRect(
                    color = barColor,
                    topLeft = Offset(4.dp.toPx(), (size.height - barH) * 0.5f),
                    size = Size(barW, barH),
                    cornerRadius = CornerRadius(barW * 0.5f, barW * 0.5f)
                )
            }
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp)
            .then(surface)
            .padding(start = 13.dp, end = 10.dp, top = 6.dp, bottom = 6.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        val quoteInk = if (paper) JournalPaper.ink(night) else ink.copy(alpha = 0.84f)
        CompositionLocalProvider(LocalContentColor provides quoteInk) {
            quoteChildren.forEach { child ->
                MarkdownElement(
                    node = child,
                    components = components,
                    content = content,
                    includeSpacer = false
                )
            }
        }
    }
}

@Composable
private fun PocketMarkdownCodeBlock(
    night: Boolean,
    content: String,
    node: ASTNode,
    isFence: Boolean
) {
    val block = remember(content, node, isFence) { extractCodeBlockContent(content, node, isFence) }
    val blockKey = remember(block.code) { "${block.language}:${block.code.length}:${block.code.hashCode()}" }
    // Default ON: soft-wrap long single-line text cleanly; user can tap toggle to switch to horizontal scroll mode
    var wrapLines by rememberSaveable(blockKey) { mutableStateOf(true) }
    var copied by remember { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current

    LaunchedEffect(copied) {
        if (copied) {
            delay(1_400L)
            copied = false
        }
    }

    val paper = LocalPaperJournal.current
    val ink = LocalContentColor.current
    val shape = if (paper) RoundedCornerShape(6.dp) else RoundedCornerShape(12.dp)
    val surface = if (paper) {
        Modifier.journalInset(night)
    } else {
        Modifier.background(ink.copy(alpha = 0.065f)).border(0.8.dp, ink.copy(alpha = 0.14f), shape)
    }
    val codeStyle = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontSize = 12.5.sp,
        lineHeight = 18.5.sp,
        color = if (paper) JournalPaper.ink(night) else ink.copy(alpha = 0.92f)
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .excludeMessageTuck()
            .clip(shape)
            .then(surface)
    ) {
        // Compact header bar: language + Wrap/Scroll toggle + Copy
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (paper) Modifier else Modifier.background(ink.copy(alpha = 0.05f)))
                .padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = block.language.ifBlank { stringResource(R.string.chat_code_fallback_lang) },
                fontSize = 10.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (paper) JournalPaper.inkMuted(night) else ink.copy(alpha = 0.62f),
                modifier = Modifier.weight(1f)
            )
            // Toggle between Auto-Wrap (default) and Normal Horizontal Scroll mode
            Box(
                modifier = Modifier
                    .then(
                        if (paper) Modifier
                        else Modifier.clip(ContinuousCapsule)
                            .background(ink.copy(alpha = if (wrapLines) 0.11f else 0.06f))
                            .border(0.7.dp, ink.copy(alpha = if (wrapLines) 0.24f else 0.14f), ContinuousCapsule)
                    )
                    .clickable { wrapLines = !wrapLines }
                    .padding(horizontal = 8.dp, vertical = 2.5.dp)
            ) {
                Text(
                    text = stringResource(if (wrapLines) R.string.chat_code_wrap_lines else R.string.chat_code_scroll_lines),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (paper) JournalPaper.ink(night) else ink.copy(alpha = if (wrapLines) 0.88f else 0.68f)
                )
            }
            Box(
                modifier = Modifier
                    .then(
                        if (paper) Modifier
                        else Modifier.clip(ContinuousCapsule)
                            .background(ink.copy(alpha = 0.06f))
                            .border(0.7.dp, ink.copy(alpha = 0.14f), ContinuousCapsule)
                    )
                    .clickable {
                        clipboard.setText(AnnotatedString(block.code))
                        copied = true
                    }
                    .padding(horizontal = 8.dp, vertical = 2.5.dp)
            ) {
                Text(
                    text = stringResource(if (copied) R.string.common_copied else R.string.common_copy),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (paper) JournalPaper.ink(night) else ink.copy(alpha = 0.78f)
                )
            }
        }

        if (!paper) HorizontalDivider(thickness = 0.6.dp, color = ink.copy(alpha = 0.14f))

        if (wrapLines) {
            Text(
                text = block.code,
                style = codeStyle,
                softWrap = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 9.dp)
            )
        } else {
            val hScroll = rememberScrollState()
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(hScroll)
                    .padding(horizontal = 10.dp, vertical = 9.dp)
            ) {
                Text(
                    text = block.code,
                    style = codeStyle,
                    softWrap = false
                )
            }
        }
    }
}

internal data class ParsedTableRow(
    val isHeader: Boolean,
    val cells: List<ASTNode>
)

internal fun trimAnnotatedString(value: AnnotatedString): AnnotatedString {
    var start = 0
    var end = value.length
    while (start < end && value[start].isWhitespace()) start++
    while (end > start && value[end - 1].isWhitespace()) end--
    return if (start == 0 && end == value.length) value else value.subSequence(start, end)
}

internal fun extractMarkdownTableRows(tableNode: ASTNode): List<ParsedTableRow> {
    val rows = mutableListOf<ParsedTableRow>()
    for (child in tableNode.children) {
        when (child.type) {
            GFMElementTypes.HEADER -> {
                val cells = child.children.filter { it.type == GFMTokenTypes.CELL }
                if (cells.isNotEmpty()) rows.add(ParsedTableRow(isHeader = true, cells = cells))
            }
            GFMElementTypes.ROW -> {
                val cells = child.children.filter { it.type == GFMTokenTypes.CELL }
                if (cells.isNotEmpty()) rows.add(ParsedTableRow(isHeader = false, cells = cells))
            }
        }
    }
    return rows
}

/**
 * Computes sensible per-column widths (in dp) based on visual character weight so short columns
 * stay compact while long-text columns expand and wrap cleanly across multiple lines.
 */
internal fun computeTableColumnWidthsDp(cellLengths: List<List<Int>>): List<Int> {
    val colCount = cellLengths.maxOfOrNull { it.size } ?: return emptyList()
    if (colCount <= 0) return emptyList()
    val maxWeight = IntArray(colCount)
    for (row in cellLengths) {
        for (c in 0 until minOf(colCount, row.size)) {
            if (row[c] > maxWeight[c]) maxWeight[c] = row[c]
        }
    }
    return List(colCount) { idx ->
        val w = maxWeight[idx]
        when {
            w <= 4 -> 64
            w <= 8 -> 86
            w <= 16 -> 124
            w <= 28 -> 162
            else -> 204
        }
    }
}

/**
 * Zero-subcomposition, zero-IntrinsicSize wrapping GFM table:
 * vertical column grid lines are drawn via `drawBehind` in a single pass for 120Hz scroll smoothness.
 */
@Composable
private fun PocketMarkdownTable(
    content: String,
    node: ASTNode,
    typography: MarkdownTypography
) {
    val rows = remember(content, node) { extractMarkdownTableRows(node) }
    if (rows.isEmpty()) return

    val colCount = remember(rows) { rows.maxOf { it.cells.size } }
    val colWidthsDp: List<Dp> = remember(content, rows) {
        val lengths = rows.map { row ->
            row.cells.map { cell ->
                val raw = cell.getTextInNode(content).toString().trim()
                var weight = 0
                for (ch in raw) weight += if (ch.code > 127) 2 else 1
                weight
            }
        }
        computeTableColumnWidthsDp(lengths).map { it.dp }
    }
    val totalWidthDp = remember(colWidthsDp) { colWidthsDp.fold(0.dp) { acc, w -> acc + w } }

    val ink = LocalContentColor.current
    val borderCol = ink.copy(alpha = 0.16f)
    val headerBg = ink.copy(alpha = 0.08f)
    val altRowBg = ink.copy(alpha = 0.035f)
    // Use RoundedCornerShape (Outline.Rounded) instead of ContinuousRoundedRectangle (Outline.Generic)
    // so very tall tables never lose descendant touch hit-testing, and key ScrollState per AST span
    // so multiple tables in one message always hold independent horizontal scroll state (ISS-250).
    val tableShape = RoundedCornerShape(10.dp)
    val hScroll = rememberSaveable(node.startOffset, node.endOffset, saver = ScrollState.Saver) {
        ScrollState(initial = 0)
    }
    val settings = annotatorSettings()
    val cellStyle: TextStyle = typography.table.copy(color = ink)

    Column(modifier = Modifier.fillMaxWidth().excludeMessageTuck().padding(vertical = 4.dp)) {
        Box(
            modifier = Modifier
                .clip(tableShape)
                .border(0.8.dp, borderCol, tableShape)
                .horizontalScroll(hScroll)
        ) {
            Column(
                modifier = Modifier
                    .width(totalWidthDp)
                    .drawBehind {
                        var x = 0f
                        val strokePx = 0.7.dp.toPx()
                        for (c in 0 until colWidthsDp.size - 1) {
                            x += colWidthsDp[c].toPx()
                            drawLine(
                                color = borderCol,
                                start = Offset(x, 0f),
                                end = Offset(x, size.height),
                                strokeWidth = strokePx
                            )
                        }
                    }
            ) {
                rows.forEachIndexed { rIdx, row ->
                    if (rIdx > 0) {
                        HorizontalDivider(thickness = 0.7.dp, color = borderCol)
                    }
                    val rowBg = when {
                        row.isHeader -> headerBg
                        rIdx % 2 == 0 -> altRowBg
                        else -> Color.Transparent
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(rowBg),
                        verticalAlignment = Alignment.Top
                    ) {
                        for (c in 0 until colCount) {
                            val cellNode = row.cells.getOrNull(c)
                            val w = colWidthsDp.getOrElse(c) { 120.dp }
                            Box(
                                modifier = Modifier
                                    .width(w)
                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                                contentAlignment = Alignment.TopStart
                            ) {
                                if (cellNode != null) {
                                    val activeCellStyle = if (row.isHeader) cellStyle.copy(fontWeight = FontWeight.SemiBold) else cellStyle
                                    val annotated: AnnotatedString = remember(content, cellNode, settings, activeCellStyle) {
                                        runCatching {
                                            trimAnnotatedString(
                                                content.buildMarkdownAnnotatedString(
                                                    textNode = cellNode,
                                                    style = activeCellStyle,
                                                    annotatorSettings = settings
                                                )
                                            )
                                        }.getOrElse {
                                            AnnotatedString(cellNode.getTextInNode(content).toString().trim())
                                        }
                                    }
                                    Text(
                                        text = annotated,
                                        style = activeCellStyle,
                                        softWrap = true,
                                        maxLines = Int.MAX_VALUE
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        if (hScroll.maxValue > 0) {
            Text(
                text = stringResource(R.string.chat_table_scroll_hint),
                fontSize = 10.sp,
                color = ink.copy(alpha = 0.52f),
                modifier = Modifier
                    .align(Alignment.End)
                    .padding(top = 3.dp, end = 2.dp)
            )
        }
    }
}
