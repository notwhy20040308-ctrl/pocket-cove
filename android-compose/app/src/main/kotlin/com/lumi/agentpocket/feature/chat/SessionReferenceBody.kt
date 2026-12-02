package com.lumi.agentpocket

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import com.kyant.capsule.ContinuousCapsule
import java.util.Locale

internal val LocalOpenSessionReference = staticCompositionLocalOf<((String) -> Unit)?> { null }
internal val LocalActiveSessionPrefix = staticCompositionLocalOf { "codex" }

internal const val CREATED_THREAD_DEFAULT_LABEL = "已创建子线程"

private val SESSION_PREFIX_REGEX = Regex("^[a-z][a-z0-9_-]*$")
private val FULL_SESSION_ID_REGEX = Regex("^[a-z][a-z0-9_-]*:[A-Za-z0-9_-][A-Za-z0-9_.-]{0,159}$")
private val RAW_THREAD_ID_REGEX = Regex("^[A-Za-z0-9_-][A-Za-z0-9_.-]{0,159}$")
private val UUID_LIKE_REGEX = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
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

internal fun resolveSessionPlatformPrefix(sessionId: String?, agent: String? = null): String {
    val fromId = sessionId?.substringBefore(':', "")?.trim()?.lowercase(Locale.ROOT).orEmpty()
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
    val tokens = rememberAdaptiveSheetTokens(night = night, palette = palette)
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
 * - Reads skin tokens exclusively through [AdaptiveSheetTokens] with zero direct skin-boolean reads.
 */
@Composable
private fun SessionReferenceCard(
    target: ReferenceBodyPart.Target,
    night: Boolean,
    tokens: AdaptiveSheetTokens,
    enabled: Boolean,
    onClick: () -> Unit
) {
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
    val actionShape = if (tokens.paper) RoundedCornerShape(5.dp) else ContinuousCapsule
    val actionBg = tokens.accent.copy(alpha = if (night) 0.16f else 0.11f)
    val iconWellBg = tokens.accent.copy(alpha = if (night) 0.14f else 0.10f)
    val iconWellShape = if (tokens.paper) RoundedCornerShape(6.dp) else RoundedCornerShape(10.dp)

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
            SessionThreadBranchIcon(tint = tokens.accent)
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = subtitleText,
                fontSize = 10.5.sp,
                lineHeight = 14.sp,
                fontFamily = if (tokens.paper && !hasCustomTitle) FontFamily.Monospace else FontFamily.Default,
                fontWeight = FontWeight.Medium,
                color = tokens.inkSub,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = titleText,
                fontSize = 13.5.sp,
                lineHeight = 18.sp,
                fontFamily = if (tokens.paper) FontFamily.Serif else FontFamily.Default,
                fontWeight = FontWeight.SemiBold,
                color = tokens.inkMain,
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
                color = tokens.accent,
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
