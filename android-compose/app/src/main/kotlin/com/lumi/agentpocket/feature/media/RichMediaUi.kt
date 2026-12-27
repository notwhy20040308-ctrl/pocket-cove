package com.lumi.agentpocket

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

internal data class OpenedRichMediaImage(
    val sessionId: String,
    val messageId: String,
    val ref: PocketModels.RichMediaRef,
    val gallery: List<PocketModels.RichMediaRef> = listOf(ref),
    val initialIndex: Int = 0
) {
    val resolvedGallery: List<PocketModels.RichMediaRef>
        get() = normalizeLightboxGallery(ref, gallery, initialIndex).first

    val resolvedInitialIndex: Int
        get() = normalizeLightboxGallery(ref, gallery, initialIndex).second
}

internal fun resolveRichImageRefs(node: PocketModels.TurnNode): List<PocketModels.RichMediaRef> {
    if (node.role == "user" || node.richRefs.isEmpty()) return emptyList()
    return node.richRefs.filter { it.isFetchableImage() || it.isPlayableClip }
}

internal fun resolveRichAudioRefs(node: PocketModels.TurnNode): List<PocketModels.RichMediaRef> {
    if (node.role == "user" || node.richRefs.isEmpty()) return emptyList()
    return node.richRefs.filter { it.isPlayableAudio }
}

internal sealed interface ChatRichMediaBlock {
    data class Text(
        val text: String,
        val richRefs: List<PocketModels.RichMediaRef>,
    ) : ChatRichMediaBlock

    data class ImageGroup(
        val refs: List<PocketModels.RichMediaRef>,
    ) : ChatRichMediaBlock
}

internal data class ChatRichMediaLayout(
    val blocks: List<ChatRichMediaBlock>,
    val remainingMediaRefs: List<PocketModels.RichMediaRef>,
    val allGalleryRefs: List<PocketModels.RichMediaRef>,
) {
    val hasInlineImages: Boolean
        get() = blocks.any { it is ChatRichMediaBlock.ImageGroup }
}

private data class ChatLineSpan(
    val start: Int,
    val contentEnd: Int,
    val end: Int,
)

private fun scanChatLines(text: String): List<ChatLineSpan> {
    val len = text.length
    if (len == 0) return emptyList()
    val lines = ArrayList<ChatLineSpan>(8)
    var pos = 0
    while (pos < len) {
        val nl = text.indexOf('\n', pos)
        val rawEnd = if (nl >= 0) nl else len
        val contentEnd = if (rawEnd > pos && text[rawEnd - 1] == '\r') rawEnd - 1 else rawEnd
        val next = if (nl >= 0) nl + 1 else len
        lines.add(ChatLineSpan(start = pos, contentEnd = contentEnd, end = next))
        pos = next
    }
    return lines
}

private fun isBlankRange(text: String, start: Int, end: Int): Boolean {
    for (i in start until end) {
        if (!text[i].isWhitespace()) return false
    }
    return true
}

/**
 * Splits a finalized assistant/notice/commentary message into interleaved prose blocks and
 * inline image groups whenever fetchable image `richRefs` occupy standalone line(s)
 * (single image under a heading, or consecutive image lines grouped side-by-side).
 *
 * - Keeps inline-in-sentence image mentions and video clips untouched in [ChatRichMediaLayout.remainingMediaRefs].
 * - Preserves non-image `richRefs` (`link`, `session`) inside every split prose block with exact
 *   UTF-16 offsets re-anchored via [PocketModels.RichMediaRef.relativeTo].
 */
internal fun splitChatMessageRichMediaBlocks(
    text: String,
    richRefs: List<PocketModels.RichMediaRef>,
): ChatRichMediaLayout {
    val allMediaRefs = richRefs.filter { it.isFetchableImage() || it.isPlayableClip }
    if (text.isEmpty() || allMediaRefs.isEmpty()) {
        val blocks = if (text.isEmpty()) emptyList() else listOf(ChatRichMediaBlock.Text(text, richRefs))
        return ChatRichMediaLayout(blocks = blocks, remainingMediaRefs = allMediaRefs, allGalleryRefs = allMediaRefs)
    }

    val imageCandidates = richRefs
        .filter { it.isFetchableImage() && it.validRange && it.start in 0..text.length && it.end in (it.start + 1)..text.length }
        .sortedBy { it.start }
    if (imageCandidates.isEmpty()) {
        return ChatRichMediaLayout(
            blocks = listOf(ChatRichMediaBlock.Text(text, richRefs)),
            remainingMediaRefs = allMediaRefs,
            allGalleryRefs = allMediaRefs,
        )
    }

    val lines = scanChatLines(text)
    val lineImages = arrayOfNulls<List<PocketModels.RichMediaRef>>(lines.size)
    val inlinedSet = java.util.IdentityHashMap<PocketModels.RichMediaRef, Boolean>()

    var candIdx = 0
    for (li in lines.indices) {
        val line = lines[li]
        while (candIdx < imageCandidates.size && imageCandidates[candIdx].end <= line.start) {
            candIdx++
        }
        val matched = ArrayList<PocketModels.RichMediaRef>(2)
        var scan = candIdx
        var cursor = line.start
        var validStandalone = true
        while (scan < imageCandidates.size && imageCandidates[scan].start < line.contentEnd) {
            val ref = imageCandidates[scan]
            if (ref.start < cursor || ref.end > line.contentEnd) {
                validStandalone = false
                break
            }
            if (!isBlankRange(text, cursor, ref.start)) {
                validStandalone = false
                break
            }
            matched.add(ref)
            cursor = ref.end
            scan++
        }
        if (validStandalone && matched.isNotEmpty() && isBlankRange(text, cursor, line.contentEnd)) {
            lineImages[li] = matched
            for (ref in matched) {
                inlinedSet[ref] = true
            }
        }
    }

    if (inlinedSet.isEmpty()) {
        return ChatRichMediaLayout(
            blocks = listOf(ChatRichMediaBlock.Text(text, richRefs)),
            remainingMediaRefs = allMediaRefs,
            allGalleryRefs = allMediaRefs,
        )
    }

    val nonInlinedRefs = richRefs.filter { !inlinedSet.containsKey(it) }
    val blocks = ArrayList<ChatRichMediaBlock>(lines.size)
    var textRangeStart = -1
    var textRangeEnd = -1
    var activeImageGroup: ArrayList<PocketModels.RichMediaRef>? = null

    fun flushText() {
        if (textRangeStart < 0 || textRangeEnd <= textRangeStart) {
            textRangeStart = -1
            textRangeEnd = -1
            return
        }
        val slice = text.substring(textRangeStart, textRangeEnd)
        if (slice.isNotBlank()) {
            val shiftedRefs = nonInlinedRefs.mapNotNull { ref ->
                if (ref.validRange && ref.start >= textRangeStart && ref.end <= textRangeEnd) {
                    ref.relativeTo(textRangeStart)
                } else {
                    null
                }
            }
            blocks.add(ChatRichMediaBlock.Text(slice, shiftedRefs))
        }
        textRangeStart = -1
        textRangeEnd = -1
    }

    fun flushImages() {
        val group = activeImageGroup ?: return
        if (group.isNotEmpty()) {
            blocks.add(ChatRichMediaBlock.ImageGroup(group.toList()))
        }
        activeImageGroup = null
    }

    for (li in lines.indices) {
        val line = lines[li]
        val imgs = lineImages[li]
        if (imgs != null) {
            flushText()
            val group = activeImageGroup ?: ArrayList<PocketModels.RichMediaRef>(imgs.size).also { activeImageGroup = it }
            group.addAll(imgs)
            continue
        }
        val blank = isBlankRange(text, line.start, line.contentEnd)
        if (blank) {
            // Blank lines between consecutive standalone image lines stay merged into one side-by-side group;
            // blank lines inside prose stay part of prose so paragraphs remain intact.
            continue
        }
        flushImages()
        if (textRangeStart < 0) textRangeStart = line.start
        textRangeEnd = line.contentEnd
    }
    flushText()
    flushImages()

    val remaining = allMediaRefs.filter { !inlinedSet.containsKey(it) }
    return ChatRichMediaLayout(
        blocks = blocks,
        remainingMediaRefs = remaining,
        allGalleryRefs = allMediaRefs,
    )
}

internal fun resolveLightboxGalleryIndex(
    ref: PocketModels.RichMediaRef,
    gallery: List<PocketModels.RichMediaRef>,
    fallbackIndex: Int,
): Int {
    val exact = gallery.indexOfFirst { it === ref }
    if (exact >= 0) return exact
    val matched = gallery.indexOfFirst {
        it.start == ref.start && it.end == ref.end && it.mediaId == ref.mediaId && it.revision == ref.revision
    }
    if (matched >= 0) return matched
    val byId = gallery.indexOfFirst {
        (ref.revision.isNotEmpty() && it.revision == ref.revision) ||
            (ref.mediaId.isNotEmpty() && it.mediaId == ref.mediaId)
    }
    return if (byId >= 0) byId else fallbackIndex.coerceIn(0, (gallery.size - 1).coerceAtLeast(0))
}

internal fun resolveSafeRichLinkRefs(richRefs: List<PocketModels.RichMediaRef>): List<PocketModels.RichMediaRef> {
    if (richRefs.isEmpty()) return emptyList()
    return richRefs.filter {
        it.isLinkRef() && (
            SafeExternalLink.isAllowedHttpsUrl(it.href) ||
                parseConversationLinkSessionId(it.href) != null ||
                parsePocketDocRefIndex(it.href) != null
            )
    }
}

private val BARE_CONVERSATION_LINK_REGEX = Regex(
    """conversation://(?:gateway/[0-9a-fA-F-]{36}/)?(?:[a-z][a-z0-9_-]*:[A-Za-z0-9_-][A-Za-z0-9_.-]{0,159}|[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})(?![A-Za-z0-9_./?#%-])""",
    RegexOption.IGNORE_CASE
)
private val BARE_PLATFORM_SESSION_ID_REGEX = Regex(
    """(?<![A-Za-z0-9_/:.-])([a-z][a-z0-9_-]{1,23}:[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})(?![A-Za-z0-9_.:-])""",
    RegexOption.IGNORE_CASE
)

internal fun PocketModels.RichMediaRef.isLinkRef(): Boolean =
    isLink() && validRange && href.isNotEmpty()

/**
 * Rewrites safe `kind == "link"` richRefs spans and backtick/bare known-platform session IDs
 * inside Markdown prose into standard Markdown links `[display](href)` so clicking them flows
 * through the unified safe `LocalUriHandler` (`https://` external links and `conversation://`
 * in-app session jumps). Never alters fenced code blocks or existing `[label](url)` links.
 */
internal fun rewriteMarkdownWithRichLinks(
    text: String,
    richRefs: List<PocketModels.RichMediaRef>,
    titleResolver: (String) -> String? = SessionTitleRegistry::lookup,
    labels: SessionLinkLabels? = null
): String {
    val links = resolveSafeRichLinkRefs(richRefs)
        .filter { it.start in 0..text.length && it.end in (it.start + 1)..text.length }
        .sortedBy { it.start }
    if (links.isEmpty()) return rewriteInlineSessionIdTokensToLinks(text, titleResolver)

    val sb = StringBuilder(text.length + links.size * 32)
    var cursor = 0
    for (ref in links) {
        if (ref.start < cursor) continue
        val validHttps = SafeExternalLink.validateHttpsUrl(ref.href)
        val conversationHref = if (validHttps == null && parseConversationLinkSessionId(ref.href) != null) {
            ref.href.trim()
        } else {
            null
        }
        val pocketDocHref = if (validHttps == null && conversationHref == null && parsePocketDocRefIndex(ref.href) != null) {
            ref.href.trim()
        } else {
            null
        }
        if (validHttps == null && conversationHref == null && pocketDocHref == null) continue
        val before = text.substring(0, ref.start)
        // Skip if inside an open fenced code block or inline backtick span
        val fenceCount = Regex("""(?m)^\s{0,3}(?:```|~~~)""").findAll(before).count()
        if (fenceCount % 2 == 1) continue
        val backtickCount = before.count { it == '`' }
        if (backtickCount % 2 == 1) continue
        // Skip if already formatted as `[label](...)`
        val afterEnd = if (ref.end < text.length) text.substring(ref.end) else ""
        if (ref.start > 0 && text[ref.start - 1] == '[' && afterEnd.startsWith("](")) continue

        sb.append(text, cursor, ref.start)
        val rawSpan = text.substring(ref.start, ref.end)
        val rawDisplay = when {
            validHttps != null -> {
                SafeExternalLink.formatDisplayLabel(validHttps.originalHref, rawSpan.ifBlank { ref.label })
            }
            conversationHref != null -> {
                val sid = parseConversationLinkSessionId(conversationHref)
                val fallbackTitle = rawSpan.ifBlank { ref.label }.trim()
                if (sid != null) {
                    val title = formatInlineSessionDisplayLabel(sid, fallbackTitle, titleResolver)
                    labels?.display(sid, title) ?: title
                } else {
                    fallbackTitle.ifEmpty { conversationHref }
                }
            }
            else -> {
                rawSpan.ifBlank { ref.label }.trim().ifEmpty { pocketDocHref!! }
            }
        }
        val display = rawDisplay
            .replace("[", "\\[")
            .replace("]", "\\]")
        val safeTarget = (validHttps?.originalHref ?: conversationHref ?: pocketDocHref!!).replace(")", "%29")
        sb.append('[').append(display).append("](").append(safeTarget).append(')')
        cursor = ref.end
    }
    val afterRichRefs = if (cursor == 0) {
        text
    } else {
        sb.append(text, cursor, text.length)
        sb.toString()
    }
    return rewriteInlineSessionIdTokensToLinks(afterRichRefs, titleResolver)
}

/**
 * Builds an [AnnotatedString] for the plain-text fast path unifying:
 * 1) Server-projected `richRefs` where `kind == "link"` (validated HTTPS or `conversation://` session href)
 * 2) Bare `https://...` URLs and `conversation://...` session URIs in plain text
 */
internal fun buildPlainTextWithHttpsLinks(
    text: String,
    richRefs: List<PocketModels.RichMediaRef>,
    linkColor: Color,
    labels: SessionLinkLabels? = null,
    onOpenHref: (String) -> Unit
): AnnotatedString {
    data class LinkSpan(val start: Int, val end: Int, val display: String, val href: String, val tag: String)

    fun sessionLabel(key: String, title: String = ""): String {
        val label = formatInlineSessionDisplayLabel(key, title) { id ->
            if (labels == null) SessionTitleRegistry.lookup(id) else labels.title(id)
        }
        return labels?.display(key, label) ?: label
    }

    val spans = mutableListOf<LinkSpan>()
    for (ref in resolveSafeRichLinkRefs(richRefs)) {
        if (ref.start in 0 until text.length && ref.end in (ref.start + 1)..text.length) {
            val rawLabel = text.substring(ref.start, ref.end)
            val validHttps = SafeExternalLink.validateHttpsUrl(ref.href)
            if (validHttps != null) {
                val display = SafeExternalLink.formatDisplayLabel(validHttps.originalHref, rawLabel.ifBlank { ref.label })
                spans.add(LinkSpan(ref.start, ref.end, display, validHttps.originalHref, "https_link"))
            } else if (parseConversationLinkSessionId(ref.href) != null) {
                val display = sessionLabel(parseConversationLinkSessionId(ref.href) ?: continue, rawLabel.ifBlank { ref.label })
                spans.add(LinkSpan(ref.start, ref.end, display, ref.href.trim(), "conversation_link"))
            } else if (parsePocketDocRefIndex(ref.href) != null) {
                val display = rawLabel.ifBlank { ref.label }.trim().ifEmpty { ref.href.trim() }
                spans.add(LinkSpan(ref.start, ref.end, display, ref.href.trim(), "pocket_doc_link"))
            }
        }
    }
    for ((range, valid) in SafeExternalLink.extractBareHttpsLinks(text)) {
        val start = range.first
        val end = range.last + 1
        val overlaps = spans.any { start < it.end && end > it.start }
        if (!overlaps) {
            spans.add(LinkSpan(start, end, valid.displayText, valid.originalHref, "https_link"))
        }
    }
    if (text.contains("conversation://", ignoreCase = true)) {
        for (match in BARE_CONVERSATION_LINK_REGEX.findAll(text)) {
            val start = match.range.first
            val end = match.range.last + 1
            val href = match.value
            val sid = parseConversationLinkSessionId(href)
            val overlaps = spans.any { start < it.end && end > it.start }
            if (!overlaps && sid != null) {
                spans.add(LinkSpan(start, end, sessionLabel(sid), href, "conversation_link"))
            }
        }
    }
    if (hasInlineSessionReferenceCue(text)) {
        for (match in BARE_PLATFORM_SESSION_ID_REGEX.findAll(text)) {
            val start = match.range.first
            val end = match.range.last + 1
            val sid = parseKnownPlatformSessionId(match.groupValues[1]) ?: continue
            val overlaps = spans.any { start < it.end && end > it.start }
            if (!overlaps) {
                spans.add(
                    LinkSpan(
                        start = start,
                        end = end,
                        display = sessionLabel(sid),
                        href = "conversation://$sid",
                        tag = "conversation_link"
                    )
                )
            }
        }
    }
    if (spans.isEmpty()) return AnnotatedString(text)
    spans.sortBy { it.start }

    val linkStyles = TextLinkStyles(
        style = SpanStyle(
            color = linkColor,
            fontWeight = FontWeight.Medium,
            textDecoration = TextDecoration.Underline
        )
    )
    return buildAnnotatedString {
        var cursor = 0
        for (span in spans) {
            if (span.start < cursor || span.end > text.length) continue
            append(text.substring(cursor, span.start))
            val linkStart = length
            append(span.display)
            val linkEnd = length
            addLink(
                LinkAnnotation.Clickable(
                    tag = span.tag,
                    styles = linkStyles,
                    linkInteractionListener = { onOpenHref(span.href) }
                ),
                start = linkStart,
                end = linkEnd
            )
            cursor = span.end
        }
        if (cursor < text.length) {
            append(text.substring(cursor))
        }
    }
}

/**
 * Dual-skin inline thumbnail gallery for AI-referenced local images (`richRefs` with `kind == "image"`).
 *
 * - Strictly zero Liquid Glass / `GlassProbe` calls so Paper Journal maintains `GlassProbe == 0`.
 * - Liquid Glass bubbles use an ultra-light `0.5dp` hairline frame (never double-stacked thick glass).
 * - Paper Journal uses warm cotton card frames with crisp `0.8dp` ink borders.
 * - Lazy-loads ONLY `/thumb` when visible in Compose; cancels immediately when scrolled off-screen.
 * - Never triggers `/full` during scrolling; `/full` loads strictly on tap in [RichMediaLightboxDialog].
 */
@Composable
internal fun RichMediaImageGallery(
    sessionId: String,
    messageId: String,
    refs: List<PocketModels.RichMediaRef>,
    resources: ChatResources,
    nightMode: Boolean,
    palette: String,
    onOpenLightbox: (OpenedRichMediaImage) -> Unit,
    modifier: Modifier = Modifier,
    lightboxGallery: List<PocketModels.RichMediaRef> = refs,
) {
    if (refs.isEmpty()) return
    val tokens = rememberUiSkinTokens(nightMode, palette)
    val skinTokens = tokens
    val inkMain = tokens.colors.inkPrimary
    val inkSub = tokens.colors.inkSecondary
    val accent = tokens.colors.accent
    val resolvedGallery = if (lightboxGallery.isNotEmpty()) lightboxGallery else refs

    if (refs.size == 1) {
        RichMediaThumbTile(
            sessionId = sessionId,
            messageId = messageId,
            ref = refs[0],
            gallery = resolvedGallery,
            galleryIndex = resolveLightboxGalleryIndex(refs[0], resolvedGallery, 0),
            resources = resources,
            singleMode = true,
            skinTokens = skinTokens,
            nightMode = nightMode,
            inkMain = inkMain,
            inkSub = inkSub,
            accent = accent,
            onOpenLightbox = onOpenLightbox,
            modifier = modifier.fillMaxWidth()
        )
        return
    }

    val rows = remember(refs) { refs.chunked(2) }
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        rows.forEachIndexed { rowIndex, rowRefs ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                rowRefs.forEachIndexed { colIndex, ref ->
                    RichMediaThumbTile(
                        sessionId = sessionId,
                        messageId = messageId,
                        ref = ref,
                        gallery = resolvedGallery,
                        galleryIndex = resolveLightboxGalleryIndex(ref, resolvedGallery, rowIndex * 2 + colIndex),
                        resources = resources,
                        singleMode = false,
                        skinTokens = skinTokens,
                        nightMode = nightMode,
                        inkMain = inkMain,
                        inkSub = inkSub,
                        accent = accent,
                        onOpenLightbox = onOpenLightbox,
                        modifier = Modifier.weight(1f)
                    )
                }
                if (rowRefs.size == 1) {
                    Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
internal fun ChatRichMediaBlocksColumn(
    blocks: List<ChatRichMediaBlock>,
    gallery: List<PocketModels.RichMediaRef>,
    sessionId: String,
    messageId: String,
    stableKeyPrefix: String,
    resources: ChatResources,
    xmlTagRules: List<XmlTagRule>,
    nightMode: Boolean,
    palette: String,
    accent: Color,
    onAccentSurface: Boolean,
    onOpenLightbox: (OpenedRichMediaImage) -> Unit,
    onOpenExternalLink: ((String) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        blocks.forEachIndexed { index, block ->
            when (block) {
                is ChatRichMediaBlock.Text -> {
                    if (block.text.isNotBlank()) {
                        RichParsedMarkdownBody(
                            text = block.text,
                            rules = xmlTagRules,
                            nightMode = nightMode,
                            palette = palette,
                            accent = accent,
                            onAccentSurface = onAccentSurface,
                            stableKey = "${stableKeyPrefix}_b$index",
                            isStreaming = false,
                            richRefs = block.richRefs,
                            onOpenExternalLink = onOpenExternalLink,
                        )
                    }
                }
                is ChatRichMediaBlock.ImageGroup -> {
                    DisableSelection {
                        RichMediaImageGallery(
                            sessionId = sessionId,
                            messageId = messageId,
                            refs = block.refs,
                            resources = resources,
                            nightMode = nightMode,
                            palette = palette,
                            onOpenLightbox = onOpenLightbox,
                            lightboxGallery = gallery,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RichMediaThumbTile(
    sessionId: String,
    messageId: String,
    ref: PocketModels.RichMediaRef,
    gallery: List<PocketModels.RichMediaRef>,
    galleryIndex: Int,
    resources: ChatResources,
    singleMode: Boolean,
    skinTokens: UiSkinTokens,
    nightMode: Boolean,
    inkMain: Color,
    inkSub: Color,
    accent: Color,
    onOpenLightbox: (OpenedRichMediaImage) -> Unit,
    modifier: Modifier = Modifier
) {
    val stableKey = remember(resources, sessionId, ref.revision, ref.thumbnailVariant) {
        listOf(resources, sessionId, ref.revision.ifBlank { ref.mediaId }, ref.thumbnailVariant)
    }
    val video = ref.isPlayableClip
    var visible by remember(stableKey) { mutableStateOf(!video) }
    var bmp by remember(stableKey) { mutableStateOf<Bitmap?>(resources.cachedRichMediaThumb(ref)) }
    var loading by remember(stableKey) { mutableStateOf(bmp == null) }
    var failed by remember(stableKey) { mutableStateOf(false) }
    var retryNonce by remember(stableKey) { mutableIntStateOf(0) }

    DisposableEffect(stableKey) {
        resources.pinRichMedia(ref, ref.thumbnailVariant)
        onDispose { resources.unpinRichMedia(ref, ref.thumbnailVariant) }
    }

    LaunchedEffect(stableKey, retryNonce, visible, ref.mediaId, ref.expiresAtMs) {
        if (!visible) return@LaunchedEffect
        if (video && !ref.supportsVariant(RichMediaVariant.POSTER)) {
            loading = false
            return@LaunchedEffect
        }
        if (retryNonce == 0 && bmp != null) {
            loading = false
            failed = false
            return@LaunchedEffect
        }
        loading = true
        failed = false
        val (loaded, _) = resources.richMediaThumb(messageId, ref)
        if (loaded != null) {
            bmp = loaded
            failed = false
        } else if (bmp == null) {
            failed = true
        }
        loading = false
    }

    val floating = skinTokens.capabilities.floatingChrome
    val cardShape = skinTokens.shapes.card
    val cardBg = if (floating) {
        inkMain.copy(alpha = if (nightMode) 0.055f else 0.042f)
    } else {
        skinTokens.colors.cardBg
    }
    val cardBorderColor = if (floating) {
        inkMain.copy(alpha = if (nightMode) 0.14f else 0.11f)
    } else {
        skinTokens.colors.divider
    }
    val borderWidth = if (floating) 0.5.dp else 0.8.dp
    val placeholderBg = if (floating) {
        inkMain.copy(alpha = if (nightMode) 0.08f else 0.055f)
    } else {
        skinTokens.colors.insetBg
    }

    val loadedRatio = bmp?.let {
        if (it.height > 0) it.width.toFloat() / it.height.toFloat() else null
    }
    val aspect = if (singleMode) {
        (ref.aspectRatio ?: loadedRatio ?: 1.55f).coerceIn(0.72f, 2.1f)
    } else {
        1.22f
    }

    val caption = ref.label.ifBlank { stringResource(if (video) R.string.rich_media_clip else R.string.rich_media_default_caption) }
    val viewHdDesc = if (video) stringResource(R.string.rich_media_play_clip, caption) else stringResource(R.string.rich_media_view_hd_cd, caption)
    val retryThumbDesc = stringResource(R.string.rich_media_retry_thumb_cd)

    Column(
        modifier = modifier
            .then(if (video) Modifier.onGloballyPositioned {
                val bounds = it.boundsInWindow()
                visible = bounds.width > 0 && bounds.height > 0
            } else Modifier)
            .clip(cardShape)
            .background(cardBg)
            .border(borderWidth, cardBorderColor, cardShape)
            .semantics { contentDescription = viewHdDesc }
            .clickable {
                if (failed && bmp == null && !video) {
                    retryNonce++
                } else {
                    onOpenLightbox(
                        OpenedRichMediaImage(
                            sessionId = sessionId,
                            messageId = messageId,
                            ref = ref,
                            gallery = gallery,
                            initialIndex = galleryIndex,
                        )
                    )
                }
            }
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    if (singleMode) {
                        Modifier
                            .aspectRatio(aspect)
                            .heightIn(min = 120.dp, max = 248.dp)
                    } else {
                        Modifier.aspectRatio(aspect)
                    }
                )
                .background(placeholderBg)
        ) {
            when {
                bmp != null -> Image(
                    bitmap = bmp!!.asImageBitmap(),
                    contentDescription = caption,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
                loading -> CircularProgressIndicator(
                    color = accent.copy(alpha = 0.72f),
                    strokeWidth = 1.8.dp,
                    modifier = Modifier.size(18.dp)
                )
                !video || failed -> {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(cardBg)
                            .border(borderWidth, cardBorderColor, CircleShape)
                            .semantics { contentDescription = retryThumbDesc }
                            .clickable { retryNonce++ }
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = retryThumbDesc,
                            tint = accent,
                            modifier = Modifier.size(17.dp)
                        )
                    }
                }
                else -> Unit
            }
            if (video) {
                val duration = ref.durationMs.takeIf { it > 0 }?.let {
                    val seconds = it / 1000
                    java.lang.String.format(java.util.Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
                }
                Text(listOfNotNull("▶", duration).joinToString(" "), color = Color.White,
                    modifier = Modifier.align(Alignment.BottomStart).padding(6.dp)
                        .background(Color.Black.copy(alpha = 0.72f), CircleShape).padding(horizontal = 10.dp, vertical = 4.dp))
            }
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 9.dp, vertical = 6.dp)
        ) {
            Text(
                text = caption,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Medium,
                color = inkSub,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (failed && bmp != null) {
                Icon(
                    imageVector = Icons.Rounded.Refresh,
                    contentDescription = retryThumbDesc,
                    tint = accent,
                    modifier = Modifier
                        .size(15.dp)
                        .clickable { retryNonce++ }
                )
            }
        }
    }
}

/**
 * Full-screen unified mixed-media lightbox for AI-referenced images and playable clips.
 *
 * - Opens immediately with cached thumbnail/poster placeholder (0ms).
 * - Supports horizontal swiping across sibling renders/clips in the same message,
 *   focal-point double-tap zoom, vertical drag-down-to-dismiss, landscape fullscreen,
 *   gallery save, and system share.
 */
@Composable
internal fun RichMediaLightboxDialog(
    item: OpenedRichMediaImage,
    resources: ChatResources,
    onDismiss: () -> Unit
) {
    ImmersiveRichMediaGalleryDialog(
        item = item,
        resources = resources,
        onDismiss = onDismiss,
    )
}
