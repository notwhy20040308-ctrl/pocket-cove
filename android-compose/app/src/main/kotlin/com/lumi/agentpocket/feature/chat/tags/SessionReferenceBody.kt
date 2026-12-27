package com.lumi.agentpocket

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import com.lumi.agentpocket.R
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

internal val LocalOpenSessionReference = staticCompositionLocalOf<((String) -> Unit)?> { null }
internal val LocalActiveSessionPrefix = staticCompositionLocalOf { "codex" }

internal const val CREATED_THREAD_DEFAULT_LABEL = "已创建子线程"

private val SESSION_PREFIX_REGEX = Regex("^[a-z][a-z0-9_-]*$")
private val FULL_SESSION_ID_REGEX = Regex("^[a-z][a-z0-9_-]*:[A-Za-z0-9_-][A-Za-z0-9_.-]{0,159}$")
private val NON_PLATFORM_URI_SCHEMES = setOf(
    "http", "https", "ftp", "ftps", "file", "mailto", "tel", "data",
    "javascript", "about", "blob", "ws", "wss", "intent", "market",
    "content", "android", "conversation", "session", "ssh", "git", "urn",
)
private val KNOWN_CORE_AGENT_PLATFORM_PREFIXES = setOf(
    "codex", "antigravity", "agy", "claude", "gemini", "opencode",
)
private val KNOWN_PLATFORM_SESSION_ID_REGEX = Regex(
    "^([a-z][a-z0-9_-]{1,23}):([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}|[A-Za-z0-9][A-Za-z0-9_.-]{7,127})$",
    RegexOption.IGNORE_CASE
)
private val INLINE_SESSION_TOKEN_REGEX = Regex(
    """(`+)(conversation://(?:[a-z][a-z0-9_-]*:[A-Za-z0-9_-][A-Za-z0-9_.-]{0,159}|[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})|[a-z][a-z0-9_-]{1,23}:(?:[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}|[A-Za-z0-9][A-Za-z0-9_.-]{7,127}))\1|(?<![A-Za-z0-9_/:.-])([a-z][a-z0-9_-]{1,23}:(?:[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}))(?![A-Za-z0-9_.:-])""",
    RegexOption.IGNORE_CASE
)
private val MD_CONVERSATION_LINK_REGEX = Regex(
    """\[([^\]]+)\]\((conversation://[^)\s]+)\)""",
    RegexOption.IGNORE_CASE
)
private val RAW_THREAD_ID_REGEX = Regex("^[A-Za-z0-9_-][A-Za-z0-9_.-]{0,159}$")
private val UUID_LIKE_REGEX = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")

/**
 * Lightweight in-memory directory title index populated whenever session lists refresh,
 * allowing inline session links and jump pills to show friendly session titles instead of raw UUIDs.
 */
internal object SessionTitleRegistry {
    private val titles = ConcurrentHashMap<Pair<String, String>, String>()
    private val observedPrefixes = ConcurrentHashMap.newKeySet<String>()
    var version by mutableIntStateOf(0)
        private set

    private fun recordPrefix(sessionId: String) {
        val colon = sessionId.indexOf(':')
        if (colon > 0) {
            val prefix = sessionId.substring(0, colon).lowercase(Locale.ROOT)
            if (SESSION_PREFIX_REGEX.matches(prefix) && prefix !in NON_PLATFORM_URI_SCHEMES) {
                observedPrefixes.add(prefix)
            }
        }
    }

    fun hasPlatformPrefix(prefix: String): Boolean =
        observedPrefixes.contains(prefix.lowercase(Locale.ROOT))

    fun update(hostId: String, sessions: List<PocketModels.SessionItem>) {
        var changed = false
        for (s in sessions) {
            val id = s.id?.trim().orEmpty()
            if (id.isNotEmpty()) recordPrefix(id)
            val title = s.displayTitle?.trim().orEmpty()
            if (id.isNotEmpty() && title.isNotEmpty() && !title.equals(id, ignoreCase = true)) {
                val prev = titles.put(hostId to id, title)
                if (prev != title) changed = true
            }
        }
        if (changed) version += 1
    }

    fun put(sessionId: String, title: String, hostId: String = "") {
        val id = sessionId.trim()
        val clean = title.trim()
        if (id.isNotEmpty() && clean.isNotEmpty()) {
            recordPrefix(id)
            val prev = titles.put(hostId to id, clean)
            if (prev != clean) version += 1
        }
    }

    fun lookup(sessionId: String): String? = lookup("", sessionId)

    fun lookup(hostId: String, sessionId: String): String? = titles[hostId to sessionId.trim()]

    fun clear() {
        observedPrefixes.clear()
        if (titles.isNotEmpty()) {
            titles.clear()
            version += 1
        }
    }
}

internal data class InlineSessionMention(
    val sessionId: String,
    val platform: String,
    val customTitle: String,
    val href: String
)

internal fun parseKnownPlatformSessionId(raw: String?): String? {
    val trimmed = raw?.trim().orEmpty()
    val match = KNOWN_PLATFORM_SESSION_ID_REGEX.matchEntire(trimmed) ?: return null
    val prefix = match.groupValues[1].lowercase(Locale.ROOT)
    if (prefix in NON_PLATFORM_URI_SCHEMES) return null
    val isKnownPlatform = prefix in KNOWN_CORE_AGENT_PLATFORM_PREFIXES ||
        PocketExtensionRegistry.resolveChatPlatform(prefix) != null ||
        SessionTitleRegistry.hasPlatformPrefix(prefix)
    if (!isKnownPlatform) return null
    val native = match.groupValues[2]
    if (".." in native || native.endsWith('.')) return null
    if ((prefix == "codex" || prefix == "antigravity" || prefix == "agy") && !UUID_LIKE_REGEX.matches(native)) return null
    val normalizedNative = if (UUID_LIKE_REGEX.matches(native)) native.lowercase(Locale.ROOT) else native
    return "$prefix:$normalizedNative"
}

internal fun hasInlineSessionReferenceCue(text: String): Boolean {
    if (text.length < 14) return false
    return text.contains("conversation://", ignoreCase = true) || text.contains(':')
}

internal fun sessionPlatformDisplayName(platform: String): String = when (platform.lowercase(Locale.ROOT)) {
    "codex" -> "Codex"
    "antigravity", "agy" -> "Antigravity"
    else -> resolvePlatformLabel(platform)
}

internal fun formatInlineSessionDisplayLabel(
    sessionId: String,
    customTitle: String = "",
    titleResolver: (String) -> String? = SessionTitleRegistry::lookup
): String {
    val cleanCustom = customTitle.trim()
    val isRawLike = cleanCustom.isEmpty() ||
        cleanCustom.startsWith("conversation://", ignoreCase = true) ||
        parseKnownPlatformSessionId(cleanCustom) != null
    if (!isRawLike) return cleanCustom
    val resolvedTitle = titleResolver(sessionId)?.trim().orEmpty()
    if (resolvedTitle.isNotEmpty()) return resolvedTitle
    val platform = resolveSessionPlatformPrefix(sessionId)
    return "${sessionPlatformDisplayName(platform)} · ${shortSessionReferenceCode(sessionId)}"
}

/**
 * Rewrites backtick-wrapped or bare known-platform session IDs (e.g. `` `codex:<uuid>` ``,
 * `antigravity:<uuid>`) outside fenced code blocks and existing `[label](...)` links into
 * clean clickable Markdown `[Title / Platform · shortId](conversation://<sessionId>)` links.
 */
internal fun rewriteInlineSessionIdTokensToLinks(
    text: String,
    titleResolver: (String) -> String? = SessionTitleRegistry::lookup
): String {
    if (!hasInlineSessionReferenceCue(text)) return text
    val lines = text.split('\n')
    var openFenceChar: Char? = null
    var openFenceLen = 0
    var changed = false
    val out = ArrayList<String>(lines.size)

    for (line in lines) {
        val trimmed = line.trimStart()
        val curChar = openFenceChar
        if (curChar == null) {
            val fm = FENCE_START_REGEX.find(line)
            if (fm != null) {
                val mark = fm.groupValues[1]
                openFenceChar = mark[0]
                openFenceLen = mark.length
                out.add(line)
                continue
            }
        } else {
            val isClosing = trimmed.length >= openFenceLen &&
                trimmed.all { it == curChar || it == ' ' || it == '\t' || it == '\r' } &&
                trimmed.takeWhile { it == curChar }.length >= openFenceLen
            if (isClosing) {
                openFenceChar = null
                openFenceLen = 0
            }
            out.add(line)
            continue
        }

        if (!hasInlineSessionReferenceCue(line)) {
            out.add(line)
            continue
        }
        val sb = StringBuilder(line.length + 32)
        var cursor = 0
        val existing = MD_CONVERSATION_LINK_REGEX.findAll(line).map { it.range }.toList()
        for (m in INLINE_SESSION_TOKEN_REGEX.findAll(line)) {
            if (existing.any { m.range.first in it }) continue
            val start = m.range.first
            val end = m.range.last + 1
            if (start < cursor) continue
            // Skip tokens already inside a Markdown link target `](...)` or link label `[...](...)`
            val before = line.substring(0, start)
            val after = if (end < line.length) line.substring(end) else ""
            if (before.endsWith("](") || before.endsWith("conversation://", ignoreCase = true)) continue
            if (before.endsWith("[") && after.startsWith("](")) continue

            val rawToken = m.groupValues[2].ifEmpty { m.groupValues[3] }
            val sessionId = parseConversationLinkSessionId(rawToken)
                ?: parseKnownPlatformSessionId(rawToken)
                ?: continue
            val label = formatInlineSessionDisplayLabel(sessionId, titleResolver = titleResolver)
                .replace("[", "\\[")
                .replace("]", "\\]")
            sb.append(line, cursor, start)
            sb.append('[').append(label).append("](conversation://").append(sessionId).append(')')
            cursor = end
            changed = true
        }
        if (cursor == 0) {
            out.add(line)
        } else {
            sb.append(line, cursor, line.length)
            out.add(sb.toString())
        }
    }
    return if (changed) out.joinToString("\n") else text
}

/**
 * Extracts unique inline session references (from server `richRefs`, `[title](conversation://...)`,
 * bare `conversation://...`, and backtick/bare known-platform session IDs outside fenced code blocks)
 * for rendering sleek dual-skin quick-jump chips beneath the bubble text.
 */
internal fun extractInlineSessionMentions(
    text: String,
    richRefs: List<PocketModels.RichMediaRef> = emptyList(),
    defaultPlatformPrefix: String = "antigravity"
): List<InlineSessionMention> {
    val hasRefLinks = richRefs.any { it.isLinkRef() && parseConversationLinkSessionId(it.href, defaultPlatformPrefix) != null }
    if (!hasRefLinks && !hasInlineSessionReferenceCue(text)) return emptyList()

    val ordered = LinkedHashMap<String, InlineSessionMention>()
    fun record(sessionId: String, customTitle: String, href: String) {
        val key = sessionId
        val cleanCustom = customTitle.trim()
        val existing = ordered[key]
        if (existing == null) {
            ordered[key] = InlineSessionMention(
                sessionId = sessionId,
                platform = resolveSessionPlatformPrefix(sessionId),
                customTitle = cleanCustom,
                href = href
            )
        } else if (existing.customTitle.isEmpty() && cleanCustom.isNotEmpty()) {
            ordered[key] = existing.copy(customTitle = cleanCustom)
        }
    }

    val covered = richRefs.filter { it.isLinkRef() && it.start >= 0 && it.end in (it.start + 1)..text.length }
    for (ref in resolveSafeRichLinkRefs(richRefs)) {
        val sid = parseConversationLinkSessionId(ref.href, defaultPlatformPrefix) ?: continue
        val slice = if (ref.start in 0 until text.length && ref.end in (ref.start + 1)..text.length) {
            text.substring(ref.start, ref.end)
        } else ""
        val title = slice.ifBlank { ref.label }.trim()
        record(sid, title, ref.href.trim())
    }

    val lines = text.split('\n')
    var openFenceChar: Char? = null
    var openFenceLen = 0
    var nextOffset = 0
    for (line in lines) {
        val lineStart = nextOffset
        nextOffset += line.length + 1
        val trimmed = line.trimStart()
        val curChar = openFenceChar
        if (curChar == null) {
            val fm = FENCE_START_REGEX.find(line)
            if (fm != null) {
                val mark = fm.groupValues[1]
                openFenceChar = mark[0]
                openFenceLen = mark.length
                continue
            }
        } else {
            val isClosing = trimmed.length >= openFenceLen &&
                trimmed.all { it == curChar || it == ' ' || it == '\t' || it == '\r' } &&
                trimmed.takeWhile { it == curChar }.length >= openFenceLen
            if (isClosing) {
                openFenceChar = null
                openFenceLen = 0
            }
            continue
        }
        if (!hasInlineSessionReferenceCue(line)) continue
        val existing = MD_CONVERSATION_LINK_REGEX.findAll(line).toList()
        for (m in existing) {
            val label = m.groupValues[1].trim()
            val href = m.groupValues[2].trim()
            val sid = parseConversationLinkSessionId(href, defaultPlatformPrefix) ?: continue
            record(sid, label, href)
        }
        for (m in INLINE_SESSION_TOKEN_REGEX.findAll(line)) {
            if (existing.any { m.range.first in it.range }) continue
            if (covered.any { lineStart + m.range.first in it.start until it.end }) continue
            val rawToken = m.groupValues[2].ifEmpty { m.groupValues[3] }
            val sid = parseConversationLinkSessionId(rawToken, defaultPlatformPrefix)
                ?: parseKnownPlatformSessionId(rawToken)
                ?: continue
            record(sid, "", "conversation://$sid")
        }
    }
    return ordered.values.toList()
}
private val CREATED_THREAD_DIRECTIVE_REGEX = Regex(
    """^[ \t]*::created-thread\{threadId="([A-Za-z0-9][A-Za-z0-9_.:-]{0,159})"\}[ \t]*$""",
    RegexOption.IGNORE_CASE
)
private val FENCE_START_REGEX = Regex("^ {0,3}(`{3,}|~{3,})")
private val BLOCKQUOTE_LINE_REGEX = Regex("^\\s*>")
private val HTML_BLOCK_OPEN_REGEX = Regex("^ {0,3}<(pre|code|blockquote|script|style|textarea)(?:\\s|>)", RegexOption.IGNORE_CASE)
private val MARKUP_OR_REF_LINE_REGEX = Regex("^\\s*(?:<\\w+[\\s>]|!?\\[[^\\]]+\\]:)")
private val INDENTED_OR_SHELL_CODE_REGEX = Regex(
    "^(?: {4}|\\t)|^\\s*(?:[$>]|(?:cmd|powershell|pwsh|python|node|copy|move|type|start|dir|curl|echo|cat|open|git)\\s)",
    RegexOption.IGNORE_CASE
)
private val BACKTICK_RUN_REGEX = Regex("`+")

internal sealed interface ReferenceBodyPart {
    data class Prose(val text: String, val refs: List<PocketModels.RichMediaRef>) : ReferenceBodyPart
    data class Target(
        val ref: PocketModels.RichMediaRef,
        val isFallbackDirective: Boolean = false
    ) : ReferenceBodyPart
}

internal fun parseConversationLinkSessionId(
    rawUri: String?,
    defaultPlatformPrefix: String = "antigravity"
): String? {
    val trimmed = rawUri?.trim().orEmpty()
    if (trimmed.length <= "conversation://".length || !trimmed.startsWith("conversation://", ignoreCase = true)) {
        return null
    }
    for (ch in trimmed) {
        if (ch.code <= 0x1F || ch.code == 0x7F || ch.isWhitespace()) return null
    }
    val rawPayload = trimmed.substring("conversation://".length)
    if (rawPayload.startsWith("gateway/")) {
        return DeviceReference.parse(rawPayload)?.let { DeviceReference.key(it) }
    }
    val payload = rawPayload.trimEnd('/')
    if (payload.isEmpty() || payload.contains('/') || payload.contains('\\') || payload.contains('?') || payload.contains('#')) {
        return null
    }
    val safePrefix = defaultPlatformPrefix.trim().lowercase(Locale.ROOT)
        .takeIf { SESSION_PREFIX_REGEX.matches(it) } ?: "antigravity"
    val resolved = when {
        FULL_SESSION_ID_REGEX.matches(payload) -> {
            val prefix = payload.substringBefore(':').lowercase(Locale.ROOT)
            val native = payload.substringAfter(':')
            val normalizedNative = if (UUID_LIKE_REGEX.matches(native)) native.lowercase(Locale.ROOT) else native
            "$prefix:$normalizedNative"
        }
        UUID_LIKE_REGEX.matches(payload) -> "$safePrefix:${payload.lowercase(Locale.ROOT)}"
        else -> null
    }
    return resolved?.takeIf { FULL_SESSION_ID_REGEX.matches(it) }
}

internal fun resolveSessionPlatformPrefix(sessionId: String?, agent: String? = null): String {
    val fromId = sessionId?.substringAfterLast('/')?.substringBefore(':', "")?.trim()?.lowercase(Locale.ROOT).orEmpty()
    if (SESSION_PREFIX_REGEX.matches(fromId)) return fromId
    val fromAgent = agent?.trim()?.lowercase(Locale.ROOT).orEmpty()
    if (SESSION_PREFIX_REGEX.matches(fromAgent)) return fromAgent
    return "codex"
}

/**
 * Defensive client-side extractor for bare `::created-thread{threadId="..."}` directives in
 * unprojected or cached assistant prose (ISS-205). Mirrors gateway `proseLines()` protection
 * rules so fenced code blocks, indented code, inline backticks, HTML blocks, and blockquotes
 * are never altered.
 */
internal fun extractFallbackCreatedThreadRefs(
    text: String,
    defaultPlatformPrefix: String = "codex"
): List<PocketModels.RichMediaRef> {
    if (!text.contains("::created-thread", ignoreCase = true)) return emptyList()
    val safePrefix = defaultPlatformPrefix.trim().lowercase(Locale.ROOT)
        .takeIf { SESSION_PREFIX_REGEX.matches(it) } ?: "codex"

    val out = mutableListOf<PocketModels.RichMediaRef>()
    var fence: String? = null
    var quote = false
    var inlineTicks = ""
    var comment = false
    var htmlBlock: String? = null

    val lines = text.split('\n')
    var start = 0
    for (rawLine in lines) {
        val line = rawLine.removeSuffix("\r")
        val mark = FENCE_START_REGEX.find(line)?.groupValues?.get(1)
        if (line.isBlank()) quote = false
        if (BLOCKQUOTE_LINE_REGEX.containsMatchIn(line)) quote = true
        if (fence == null && inlineTicks.isEmpty() && !comment && htmlBlock == null) {
            htmlBlock = HTML_BLOCK_OPEN_REGEX.find(line)?.groupValues?.get(1)?.lowercase(Locale.ROOT)
        }
        val markup = htmlBlock != null || comment || line.contains("<!--") || MARKUP_OR_REF_LINE_REGEX.containsMatchIn(line)
        if (line.contains("<!--")) comment = true
        if (line.contains("-->")) comment = false

        val continuedCode = inlineTicks.isNotEmpty()
        if (fence == null && mark == null && !quote) {
            for (m in BACKTICK_RUN_REGEX.findAll(line)) {
                val ticks = m.value
                if (inlineTicks.isEmpty()) inlineTicks = ticks
                else if (inlineTicks == ticks) inlineTicks = ""
            }
            if (line.isBlank()) inlineTicks = ""
        }

        val protectedLine = fence != null || mark != null || quote || continuedCode || markup ||
            INDENTED_OR_SHELL_CODE_REGEX.containsMatchIn(line)

        if (mark != null && fence == null) {
            fence = mark
        } else if (mark != null && fence != null && mark[0] == fence[0] && mark.length >= fence.length && line.trim() == mark) {
            fence = null
        }
        if (htmlBlock != null && line.lowercase(Locale.ROOT).contains("</$htmlBlock>")) {
            htmlBlock = null
        }

        if (!protectedLine && line.contains("::created-thread", ignoreCase = true)) {
            val match = CREATED_THREAD_DIRECTIVE_REGEX.matchEntire(line)
            if (match != null) {
                val rawThreadId = match.groupValues[1].trim()
                val resolvedSessionId = when {
                    FULL_SESSION_ID_REGEX.matches(rawThreadId) -> rawThreadId
                    RAW_THREAD_ID_REGEX.matches(rawThreadId) -> {
                        val normalizedNative = if (UUID_LIKE_REGEX.matches(rawThreadId)) {
                            rawThreadId.lowercase(Locale.ROOT)
                        } else {
                            rawThreadId
                        }
                        "$safePrefix:$normalizedNative"
                    }
                    else -> null
                }
                if (resolvedSessionId != null && FULL_SESSION_ID_REGEX.matches(resolvedSessionId)) {
                    out += PocketModels.RichMediaRef.sessionRef(
                        start,
                        start + rawLine.length,
                        CREATED_THREAD_DEFAULT_LABEL,
                        resolvedSessionId
                    )
                }
            }
        }
        start += rawLine.length + 1
    }
    return out
}

private data class SessionTargetSpan(
    val ref: PocketModels.RichMediaRef,
    val isFallbackDirective: Boolean
)

internal fun sessionReferenceParts(
    text: String,
    refs: List<PocketModels.RichMediaRef>,
    defaultPlatformPrefix: String = "codex"
): List<ReferenceBodyPart> {
    val gatewayTargets = refs.mapNotNull { ref ->
        if (ref.kind != "session" || !ref.validRange ||
            ref.start < 0 || ref.end !in (ref.start + 1)..text.length ||
            text.substring(ref.start, ref.end) != ref.label
        ) null else SessionTargetSpan(ref, isFallbackDirective = false)
    }

    val fallbackTargets = extractFallbackCreatedThreadRefs(text, defaultPlatformPrefix)
        .filter { fb ->
            gatewayTargets.none { gw -> fb.start < gw.ref.end && fb.end > gw.ref.start }
        }
        .map { SessionTargetSpan(it, isFallbackDirective = true) }

    if (gatewayTargets.isEmpty() && fallbackTargets.isEmpty()) return emptyList()

    val orderedTargets = (gatewayTargets + fallbackTargets).sortedBy { it.ref.start }
    val parts = mutableListOf<ReferenceBodyPart>()
    var cursor = 0

    fun prose(end: Int) {
        if (end <= cursor) return
        var from = cursor
        var to = end
        while (from < to && cursor > 0 && text[from] in "\r\n") from++
        while (to > from && end < text.length && text[to - 1] in "\r\n") to--
        val slice = text.substring(from, to)
        if (slice.isNotBlank()) {
            parts += ReferenceBodyPart.Prose(
                text = slice,
                refs = refs.filter {
                    it.kind != "session" && it.validRange && it.start >= from && it.end <= to
                }.map { it.relativeTo(from) }
            )
        }
    }

    for (span in orderedTargets) {
        val ref = span.ref
        if (ref.start < cursor || ref.end !in (ref.start + 1)..text.length) continue
        prose(ref.start)
        parts += ReferenceBodyPart.Target(ref, isFallbackDirective = span.isFallbackDirective)
        cursor = ref.end
    }
    if (parts.isEmpty()) return emptyList()
    prose(text.length)
    return parts
}

internal fun shortSessionReferenceCode(sessionId: String): String {
    val native = sessionId.substringAfter(':', sessionId).trim()
    return if (native.length <= 10) native else native.take(8)
}

@Composable
internal fun SessionReferenceBody(
    parts: List<ReferenceBodyPart>,
    night: Boolean,
    palette: String,
    prose: @Composable (ReferenceBodyPart.Prose, Int) -> Unit
) {
    val open = LocalOpenSessionReference.current
    val tokens = rememberUiSkinTokens(night = night, palette = palette)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        parts.forEachIndexed { i, part ->
            when (part) {
                is ReferenceBodyPart.Prose -> prose(part, i)
                is ReferenceBodyPart.Target -> SessionReferenceCard(
                    target = part,
                    night = night,
                    tokens = tokens,
                    enabled = open != null,
                    onClick = { open?.invoke(part.ref.sessionId) }
                )
            }
        }
    }
}

/**
 * Dual-skin interactive card for created/referenced child sessions (ISS-205):
 * - Liquid Glass: translucent crystal inlay card via [hubGroupSurface]
 * - Paper Journal: warm archival cotton-paper card via [hubGroupSurface] (strictly zero glass probes)
 * - Reads skin tokens exclusively through [UiSkinTokens] with zero direct skin-boolean reads.
 */
@Composable
private fun SessionReferenceCard(
    target: ReferenceBodyPart.Target,
    night: Boolean,
    tokens: UiSkinTokens,
    enabled: Boolean,
    onClick: () -> Unit
) {
    val skinTokens = tokens
    val defaultThreadLabel = stringResource(R.string.chat_session_ref_created_thread)
    val hasCustomTitle = !target.isFallbackDirective &&
        target.ref.label.isNotBlank() &&
        target.ref.label != CREATED_THREAD_DEFAULT_LABEL
    val titleText = if (hasCustomTitle) target.ref.label else defaultThreadLabel
    val subtitleText = if (hasCustomTitle) {
        defaultThreadLabel
    } else {
        stringResource(R.string.chat_session_ref_thread_code, shortSessionReferenceCode(target.ref.sessionId))
    }
    val openDesc = stringResource(R.string.chat_session_ref_open_desc, defaultThreadLabel, titleText)
    val actionShape = skinTokens.shapes.chip
    val actionBg = skinTokens.colors.softTint(skinTokens.colors.accent)
    val iconWellBg = skinTokens.colors.accent.copy(alpha = if (night) 0.14f else 0.10f)
    val iconWellShape = if (skinTokens.capabilities.floatingChrome) RoundedCornerShape(10.dp) else RoundedCornerShape(6.dp)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .hubGroupSurface(night = night, theme = tokens, glassCorner = 14.dp, paperCorner = 8.dp)
            .semantics {
                role = Role.Button
                contentDescription = openDesc
            }
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(
            modifier = Modifier
                .size(30.dp)
                .clip(iconWellShape)
                .background(iconWellBg),
            contentAlignment = Alignment.Center
        ) {
            SessionThreadBranchIcon(tint = tokens.colors.accent)
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = subtitleText,
                fontSize = 10.5.sp,
                lineHeight = 14.sp,
                fontFamily = if (!hasCustomTitle) skinTokens.typography.metaFont else skinTokens.typography.bodyFont,
                fontWeight = FontWeight.Medium,
                color = tokens.colors.inkSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = titleText,
                fontSize = 13.5.sp,
                lineHeight = 18.sp,
                fontFamily = skinTokens.typography.titleFont,
                fontWeight = FontWeight.SemiBold,
                color = tokens.colors.inkPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }

        Row(
            modifier = Modifier
                .clip(actionShape)
                .background(actionBg)
                .padding(horizontal = 9.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = stringResource(R.string.chat_session_ref_open_cta),
                fontSize = 11.5.sp,
                lineHeight = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = tokens.colors.accent,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun SessionThreadBranchIcon(tint: Color) {
    Canvas(Modifier.size(16.dp)) {
        val w = size.width
        val h = size.height
        val sw = 1.55.dp.toPx()
        val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val r = 1.9.dp.toPx()
        // Vertical parent stem + curved fork to child thread node
        drawLine(tint, Offset(w * 0.28f, h * 0.22f), Offset(w * 0.28f, h * 0.78f), sw, cap = StrokeCap.Round)
        val branch = Path().apply {
            moveTo(w * 0.28f, h * 0.56f)
            cubicTo(w * 0.28f, h * 0.34f, w * 0.72f, h * 0.44f, w * 0.72f, h * 0.26f)
        }
        drawPath(branch, tint, style = stroke)
        drawCircle(tint, r, Offset(w * 0.28f, h * 0.22f))
        drawCircle(tint, r, Offset(w * 0.28f, h * 0.78f))
        drawCircle(tint, r, Offset(w * 0.72f, h * 0.26f))
    }
}

private fun sessionPlatformChipAccent(platform: String, skinTokens: UiSkinTokens): Color {
    val raw = platform.lowercase(Locale.ROOT)
    val normalized = when (raw) {
        "agy" -> "antigravity"
        else -> PocketExtensionRegistry.normalizePlatformAlias(raw)
    }
    PocketExtensionRegistry.resolvePlatformAccentColor(normalized, skinTokens.night)?.let { return it }
    return when (normalized) {
        "codex", "antigravity", "apm" -> skinTokens.colors.platformAccent(normalized)
        else -> skinTokens.colors.sealAccent
    }
}

/**
 * Dual-skin quick-jump session pills rendered cleanly beneath chat prose whenever a message
 * references one or more sessions via `[title](conversation://...)` or backtick/bare platform IDs (ISS-318).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SessionJumpChipsRow(
    mentions: List<InlineSessionMention>,
    nightMode: Boolean,
    paper: Boolean,
    onAccentSurface: Boolean,
    onOpenSession: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    if (mentions.isEmpty()) return
    val activeTokens = LocalUiSkinTokens.current
    val provider = LocalUiSurfaceProvider.current
    val skinTokens = if (activeTokens.night == nightMode) {
        activeTokens
    } else {
        remember(provider, nightMode, activeTokens.palette) {
            provider.resolveTokens(night = nightMode, palette = activeTokens.palette)
        }
    }
    // Subscribe to title registry updates so pills upgrade from short IDs to friendly titles automatically.
    val registryVersion = SessionTitleRegistry.version
    val sessionLabels = rememberSessionLinkLabels()
    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(7.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        mentions.take(6).forEach { mention ->
            val label = formatInlineSessionDisplayLabel(
                sessionId = mention.sessionId,
                customTitle = mention.customTitle,
                titleResolver = { id ->
                    @Suppress("UNUSED_EXPRESSION")
                    registryVersion
                    sessionLabels.title(id)
                }
            )
            SessionJumpPill(
                platform = mention.platform,
                label = sessionLabels.display(mention.sessionId, label),
                nightMode = nightMode,
                skinTokens = skinTokens,
                onAccentSurface = onAccentSurface,
                onClick = { onOpenSession(mention.sessionId) }
            )
        }
    }
}

@Composable
private fun SessionJumpPill(
    platform: String,
    label: String,
    nightMode: Boolean,
    skinTokens: UiSkinTokens,
    onAccentSurface: Boolean,
    onClick: () -> Unit
) {
    val accent = sessionPlatformChipAccent(platform, skinTokens)
    val shape = skinTokens.shapes.chip
    val bgColor = when {
        onAccentSurface -> Color.White.copy(alpha = 0.17f)
        !skinTokens.capabilities.floatingChrome -> skinTokens.colors.badgeBacking.copy(alpha = 0.96f)
        else -> accent.copy(alpha = if (nightMode) 0.16f else 0.095f)
    }
    val borderColor = when {
        onAccentSurface -> Color.White.copy(alpha = 0.34f)
        !skinTokens.capabilities.floatingChrome -> accent.copy(alpha = if (nightMode) 0.34f else 0.28f)
        else -> accent.copy(alpha = if (nightMode) 0.36f else 0.24f)
    }
    val textColor = when {
        onAccentSurface -> Color.White.copy(alpha = 0.96f)
        else -> skinTokens.colors.inkPrimary
    }
    val arrowTint = when {
        onAccentSurface -> Color.White.copy(alpha = 0.88f)
        else -> accent
    }
    val localizedPlatform = localizedPlatformLabel(platform).ifBlank { sessionPlatformDisplayName(platform) }
    val openDesc = stringResource(R.string.chat_session_ref_open_desc, localizedPlatform, label)

    Row(
        modifier = Modifier
            .clip(shape)
            .background(bgColor)
            .border(width = if (skinTokens.capabilities.floatingChrome) 0.75.dp else 0.85.dp, color = borderColor, shape = shape)
            .semantics {
                role = Role.Button
                contentDescription = openDesc
            }
            .clickable(onClick = onClick)
            .padding(start = 6.dp, end = 8.dp, top = 4.5.dp, bottom = 4.5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.5.dp)
    ) {
        PocketRoleTile(
            roleKey = platform,
            size = 17.dp,
            nightMode = nightMode || onAccentSurface
        )
        Text(
            text = label,
            fontSize = 11.8.sp,
            lineHeight = 15.sp,
            fontFamily = skinTokens.typography.titleFont,
            fontWeight = FontWeight.SemiBold,
            color = textColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 210.dp)
        )
        SessionJumpArrowIcon(tint = arrowTint)
    }
}

@Composable
private fun SessionJumpArrowIcon(tint: Color) {
    Canvas(Modifier.size(10.5.dp)) {
        val w = size.width
        val h = size.height
        val sw = 1.45.dp.toPx()
        // Diagonal stem from bottom-left to top-right
        drawLine(
            color = tint,
            start = Offset(w * 0.22f, h * 0.78f),
            end = Offset(w * 0.78f, h * 0.22f),
            strokeWidth = sw,
            cap = StrokeCap.Round
        )
        // Crisp angled corner head
        val head = Path().apply {
            moveTo(w * 0.34f, h * 0.22f)
            lineTo(w * 0.78f, h * 0.22f)
            lineTo(w * 0.78f, h * 0.66f)
        }
        drawPath(
            path = head,
            color = tint,
            style = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
    }
}
