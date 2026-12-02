package com.lumi.agentpocket

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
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
import com.kyant.capsule.ContinuousRoundedRectangle

internal data class OpenedRichMediaImage(
    val sessionId: String,
    val messageId: String,
    val ref: PocketModels.RichMediaRef
)

internal fun resolveRichImageRefs(node: PocketModels.TurnNode): List<PocketModels.RichMediaRef> {
    if (node.role == "user" || node.richRefs.isEmpty()) return emptyList()
    return node.richRefs.filter { it.isFetchableImage() }
}

internal fun resolveSafeRichLinkRefs(richRefs: List<PocketModels.RichMediaRef>): List<PocketModels.RichMediaRef> {
    if (richRefs.isEmpty()) return emptyList()
    return richRefs.filter { it.isLinkRef() && SafeExternalLink.isAllowedHttpsUrl(it.href) }
}

internal fun PocketModels.RichMediaRef.isLinkRef(): Boolean =
    isLink() && validRange && href.isNotEmpty()

/**
 * Rewrites safe `kind == "link"` richRefs spans inside Markdown prose into standard Markdown links
 * `[display](href)` so clicking them flows through the unified safe HTTPS `LocalUriHandler`.
 * Never touches spans inside fenced code blocks, inline backticks, or already-linked `[label](url)` text.
 */
internal fun rewriteMarkdownWithRichLinks(
    text: String,
    richRefs: List<PocketModels.RichMediaRef>
): String {
    val links = resolveSafeRichLinkRefs(richRefs)
        .filter { it.start in 0..text.length && it.end in (it.start + 1)..text.length }
        .sortedBy { it.start }
    if (links.isEmpty()) return text

    val sb = StringBuilder(text.length + links.size * 32)
    var cursor = 0
    for (ref in links) {
        if (ref.start < cursor) continue
        val valid = SafeExternalLink.validateHttpsUrl(ref.href) ?: continue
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
        val display = SafeExternalLink.formatDisplayLabel(valid.originalHref, rawSpan.ifBlank { ref.label })
            .replace("[", "\\[")
            .replace("]", "\\]")
        val safeTarget = valid.originalHref.replace(")", "%29")
        sb.append('[').append(display).append("](").append(safeTarget).append(')')
        cursor = ref.end
    }
    if (cursor == 0) return text
    sb.append(text, cursor, text.length)
    return sb.toString()
}

/**
 * Builds an [AnnotatedString] for the plain-text fast path unifying both:
 * 1) Server-projected `richRefs` where `kind == "link"` (with validated HTTPS href)
 * 2) Bare `https://...` URLs in plain text (displayed cleanly as `host/path`, opening full URL)
 */
internal fun buildPlainTextWithHttpsLinks(
    text: String,
    richRefs: List<PocketModels.RichMediaRef>,
    linkColor: Color,
    onOpenHref: (String) -> Unit
): AnnotatedString {
    data class LinkSpan(val start: Int, val end: Int, val display: String, val href: String)

    val spans = mutableListOf<LinkSpan>()
    for (ref in resolveSafeRichLinkRefs(richRefs)) {
        if (ref.start in 0 until text.length && ref.end in (ref.start + 1)..text.length) {
            val valid = SafeExternalLink.validateHttpsUrl(ref.href) ?: continue
            val rawLabel = text.substring(ref.start, ref.end)
            val display = SafeExternalLink.formatDisplayLabel(valid.originalHref, rawLabel.ifBlank { ref.label })
            spans.add(LinkSpan(ref.start, ref.end, display, valid.originalHref))
        }
    }
    for ((range, valid) in SafeExternalLink.extractBareHttpsLinks(text)) {
        val start = range.first
        val end = range.last + 1
        val overlaps = spans.any { start < it.end && end > it.start }
        if (!overlaps) {
            spans.add(LinkSpan(start, end, valid.displayText, valid.originalHref))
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
                    tag = "https_link",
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
    modifier: Modifier = Modifier
) {
    if (refs.isEmpty()) return
    val tokens = rememberAdaptiveSheetTokens(nightMode, palette)
    val paper = tokens.paper
    val inkMain = tokens.inkMain
    val inkSub = tokens.inkSub
    val accent = tokens.accent

    if (refs.size == 1) {
        RichMediaThumbTile(
            sessionId = sessionId,
            messageId = messageId,
            ref = refs[0],
            resources = resources,
            singleMode = true,
            paper = paper,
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
        rows.forEach { rowRefs ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                rowRefs.forEach { ref ->
                    RichMediaThumbTile(
                        sessionId = sessionId,
                        messageId = messageId,
                        ref = ref,
                        resources = resources,
                        singleMode = false,
                        paper = paper,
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
private fun RichMediaThumbTile(
    sessionId: String,
    messageId: String,
    ref: PocketModels.RichMediaRef,
    resources: ChatResources,
    singleMode: Boolean,
    paper: Boolean,
    nightMode: Boolean,
    inkMain: Color,
    inkSub: Color,
    accent: Color,
    onOpenLightbox: (OpenedRichMediaImage) -> Unit,
    modifier: Modifier = Modifier
) {
    val stableKey = remember(sessionId, ref.mediaId, ref.revision) { ref.stableIdentity(sessionId) }
    var bmp by remember(stableKey) { mutableStateOf<Bitmap?>(resources.cachedRichMediaThumb(ref)) }
    var loading by remember(stableKey) { mutableStateOf(bmp == null) }
    var failed by remember(stableKey) { mutableStateOf(false) }
    var retryNonce by remember(stableKey) { mutableIntStateOf(0) }

    DisposableEffect(stableKey) {
        resources.pinRichMedia(ref, RichMediaVariant.THUMB)
        onDispose { resources.unpinRichMedia(ref, RichMediaVariant.THUMB) }
    }

    LaunchedEffect(stableKey, retryNonce) {
        if (retryNonce == 0 && bmp != null) {
            loading = false
            failed = false
            return@LaunchedEffect
        }
        loading = true
        failed = false
        val (loaded, _) = resources.richMediaThumb(messageId, ref)
        bmp = loaded
        failed = loaded == null
        loading = false
    }

    val cardShape = if (paper) RoundedCornerShape(8.dp) else ContinuousRoundedRectangle(14.dp)
    val cardBg = if (paper) {
        JournalPaper.card(nightMode)
    } else {
        inkMain.copy(alpha = if (nightMode) 0.055f else 0.042f)
    }
    val cardBorderColor = if (paper) {
        JournalPaper.rule(nightMode)
    } else {
        inkMain.copy(alpha = if (nightMode) 0.14f else 0.11f)
    }
    val borderWidth = if (paper) 0.8.dp else 0.5.dp
    val placeholderBg = if (paper) {
        JournalPaper.inset(nightMode)
    } else {
        inkMain.copy(alpha = if (nightMode) 0.08f else 0.055f)
    }

    val loadedRatio = bmp?.let {
        if (it.height > 0) it.width.toFloat() / it.height.toFloat() else null
    }
    val aspect = if (singleMode) {
        (ref.aspectRatio ?: loadedRatio ?: 1.55f).coerceIn(0.72f, 2.1f)
    } else {
        1.22f
    }

    val caption = ref.label.ifBlank { stringResource(R.string.rich_media_default_caption) }
    val viewHdDesc = stringResource(R.string.rich_media_view_hd_cd, caption)
    val retryThumbDesc = stringResource(R.string.rich_media_retry_thumb_cd)

    Column(
        modifier = modifier
            .clip(cardShape)
            .background(cardBg)
            .border(borderWidth, cardBorderColor, cardShape)
            .semantics { contentDescription = viewHdDesc }
            .clickable {
                if (failed && bmp == null) {
                    retryNonce++
                } else {
                    onOpenLightbox(OpenedRichMediaImage(sessionId, messageId, ref))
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
                else -> {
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
 * Full-screen lightbox for AI-referenced rich media.
 *
 * - Opens immediately with cached thumbnail placeholder (0ms).
 * - Triggers `/full` download strictly upon opening; cancels in-flight download on dismiss.
 * - Uses stable media identity (`sessionId | mediaId | revision`) as `gestureKey` so replacing
 *   the thumbnail with the arriving high-res bitmap NEVER resets pinch-zoom scale or pan offset.
 */
@Composable
internal fun RichMediaLightboxDialog(
    item: OpenedRichMediaImage,
    resources: ChatResources,
    onDismiss: () -> Unit
) {
    val stableIdentity = remember(item.sessionId, item.ref.mediaId, item.ref.revision) {
        item.ref.stableIdentity(item.sessionId)
    }
    val thumbFallback = remember(stableIdentity) {
        resources.cachedRichMediaThumb(item.ref)
    }
    var fullBitmap by remember(stableIdentity) { mutableStateOf<Bitmap?>(null) }
    var loadingFull by remember(stableIdentity) { mutableStateOf(true) }
    var failedFull by remember(stableIdentity) { mutableStateOf(false) }
    var retryNonce by remember(stableIdentity) { mutableIntStateOf(0) }

    DisposableEffect(stableIdentity) {
        resources.pinRichMedia(item.ref, RichMediaVariant.THUMB)
        resources.pinRichMedia(item.ref, RichMediaVariant.FULL)
        onDispose {
            resources.unpinRichMedia(item.ref, RichMediaVariant.FULL)
            resources.unpinRichMedia(item.ref, RichMediaVariant.THUMB)
        }
    }

    LaunchedEffect(stableIdentity, retryNonce) {
        loadingFull = true
        failedFull = false
        val (loaded, _) = resources.richMediaFull(item.messageId, item.ref)
        fullBitmap = loaded
        failedFull = loaded == null
        loadingFull = false
    }

    val shownBitmap = fullBitmap ?: thumbFallback
    val title = item.ref.label.ifBlank { stringResource(R.string.attachment_image_preview_title) }
    val retryHdDesc = stringResource(R.string.rich_media_retry_hd_cd)

    FullScreenImageLightboxDialog(
        title = title,
        bitmap = shownBitmap,
        loading = loadingFull,
        gestureKey = stableIdentity,
        emptyMessage = if (failedFull && shownBitmap == null) title else null,
        onDismiss = onDismiss,
        bottomActions = {
            if (failedFull && !loadingFull) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.16f))
                        .border(0.75.dp, Color.White.copy(alpha = 0.25f), CircleShape)
                        .semantics { contentDescription = retryHdDesc }
                        .clickable { retryNonce++ }
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = retryHdDesc,
                        tint = Color.White,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    )
}
