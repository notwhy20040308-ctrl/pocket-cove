package com.lumi.agentpocket

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.capsule.ContinuousCapsule
import java.util.Locale
import kotlin.math.roundToInt

internal const val USER_MESSAGE_TOP_COLLAPSE_CHAR_THRESHOLD = 320
internal const val USER_MESSAGE_TOP_COLLAPSE_LINE_THRESHOLD = 6

/** Returns the character count for the toggle, or null when the whole message fits. */
internal fun collapsibleUserMessageCount(text: String): Int? {
    if (text.isBlank()) return null
    val count = text.codePointCount(0, text.length)
    return count.takeIf { it > 240 || text.lineSequence().drop(6).any() }
}

/**
 * Long user / dispatch messages (> 320 chars or > 6 lines) display a top collapse header bar
 * in addition to the bottom chevron pill so readers can collapse from either end.
 */
internal fun shouldShowUserMessageTopCollapseBar(text: String): Boolean {
    if (text.isBlank()) return false
    val count = text.codePointCount(0, text.length)
    return count > USER_MESSAGE_TOP_COLLAPSE_CHAR_THRESHOLD ||
        text.lineSequence().drop(USER_MESSAGE_TOP_COLLAPSE_LINE_THRESHOLD).any()
}

internal fun formatUserMessageCharCount(charCount: Int): String = if (charCount >= 1000) {
    String.format(Locale.US, "约 %.1fk 字", charCount / 1000.0)
} else {
    "约 ${charCount} 字"
}

internal fun resolveUserMessageTopHeaderLabel(charCount: Int, isSecondarySession: Boolean): String =
    if (isSecondarySession) {
        "派工长文 · ${formatUserMessageCharCount(charCount)}"
    } else {
        "长消息 · ${formatUserMessageCharCount(charCount)}"
    }

private val COLLAPSED_MD_HEADING_REGEX = Regex("""^\s{0,3}#{1,6}\s+(.*)$""")
private val COLLAPSED_MD_FENCE_REGEX = Regex("""^\s{0,3}(?:`{3,}|~{3,}).*$""")
private val COLLAPSED_MD_BLOCKQUOTE_REGEX = Regex("""^\s{0,3}>\s?(.*)$""")
private val COLLAPSED_MD_LINK_REGEX = Regex("""\[([^\[\]]+)]\([^)]+\)""")

/**
 * Formats a collapsed multi-line user bubble preview with readable inline Markdown styling
 * (stripping raw headings `###`, code fences, backticks, `**`, and link URLs) while strictly
 * preserving the bubble's high-contrast [ink] color in both Liquid Glass and Paper skins.
 */
internal fun formatCollapsedUserMessagePreview(
    raw: String,
    ink: Color,
    onAccentSurface: Boolean
): AnnotatedString {
    if (raw.isEmpty() || raw.none { it in "#*`~_>[\\" }) return AnnotatedString(raw)
    val codeBg = if (onAccentSurface) Color.White.copy(alpha = 0.22f) else ink.copy(alpha = 0.09f)
    val codeStyle = SpanStyle(fontFamily = FontFamily.Monospace, color = ink, background = codeBg)
    val boldStyle = SpanStyle(fontWeight = FontWeight.SemiBold, color = ink)
    val strikeStyle = SpanStyle(textDecoration = TextDecoration.LineThrough, color = ink)

    fun AnnotatedString.Builder.appendFormattedInline(line: String) {
        val cleaned = COLLAPSED_MD_LINK_REGEX.replace(line, "$1")
        var i = 0
        val len = cleaned.length
        while (i < len) {
            val c = cleaned[i]
            when {
                c == '\\' && i + 1 < len && cleaned[i + 1] in "*_`~[]()\\#" -> {
                    append(cleaned[i + 1])
                    i += 2
                }
                c == '`' -> {
                    val close = cleaned.indexOf('`', i + 1)
                    if (close in (i + 1) until len) {
                        val inner = cleaned.substring(i + 1, close)
                        if (inner.isNotEmpty()) {
                            withStyle(codeStyle) { append(inner) }
                        }
                        i = close + 1
                    } else {
                        // Drop stray unmatched backtick so truncated or unbalanced snippets never leak raw "`"
                        i++
                    }
                }
                (c == '*' || c == '_' || c == '~') && i + 1 < len && cleaned[i + 1] == c -> {
                    val delim = cleaned.substring(i, i + 2)
                    val close = cleaned.indexOf(delim, i + 2)
                    if (close > i + 2) {
                        val style = if (c == '~') strikeStyle else boldStyle
                        withStyle(style) { appendFormattedInline(cleaned.substring(i + 2, close)) }
                        i = close + 2
                    } else {
                        append(c)
                        i++
                    }
                }
                else -> {
                    append(c)
                    i++
                }
            }
        }
    }

    val lines = raw.replace("\r\n", "\n").replace('\r', '\n').split('\n')
    return buildAnnotatedString {
        var emitted = 0
        var prevBlank = false
        for (line in lines) {
            if (COLLAPSED_MD_FENCE_REGEX.matches(line)) continue
            val isBlank = line.isBlank()
            if (isBlank && (emitted == 0 || prevBlank)) continue
            if (emitted > 0) append('\n')
            val headingMatch = COLLAPSED_MD_HEADING_REGEX.matchEntire(line)
            if (headingMatch != null) {
                withStyle(boldStyle) {
                    appendFormattedInline(headingMatch.groupValues[1].trim())
                }
            } else {
                val quoteMatch = COLLAPSED_MD_BLOCKQUOTE_REGEX.matchEntire(line)
                appendFormattedInline(quoteMatch?.groupValues?.get(1) ?: line)
            }
            emitted++
            prevBlank = isBlank
        }
    }
}

/** Accessibility label for the pure-icon expand/collapse micro-capsule. */
internal fun userMessageToggleLabel(expanded: Boolean, count: Int = 0): String =
    if (expanded) "收起" else "展开全文"

@Composable
internal fun localizedUserMessageTopHeaderLabel(charCount: Int, isSecondarySession: Boolean): String {
    val countLabel = if (charCount >= 1000) {
        stringResource(R.string.chat_user_msg_chars_k, String.format(Locale.US, "%.1f", charCount / 1000.0))
    } else {
        stringResource(R.string.chat_user_msg_chars, charCount)
    }
    return stringResource(
        if (isSecondarySession) R.string.chat_user_msg_dispatch_header else R.string.chat_user_msg_long_header,
        countLabel
    )
}

@Composable
internal fun localizedUserMessageToggleLabel(expanded: Boolean): String =
    stringResource(if (expanded) R.string.common_collapse else R.string.chat_user_msg_expand_full)

private class UserMessageExpandCache {
    var collapsedHeightPx: Int = 0
    var expandedHeightPx: Int = 0
    var currentBodyHeightPx: Int = 0
    var cardCoords: LayoutCoordinates? = null
}

private fun Modifier.bottomFadeMask(fadeAlpha: Float): Modifier {
    val clamped = fadeAlpha.coerceIn(0f, 1f)
    if (clamped <= 0.01f) return this
    return this
        .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
        .drawWithContent {
            drawContent()
            drawRect(
                brush = Brush.verticalGradient(
                    colorStops = arrayOf(
                        0.0f to Color.Black,
                        0.56f to Color.Black,
                        0.84f to Color.Black.copy(alpha = 1f - 0.60f * clamped),
                        1.0f to Color.Black.copy(alpha = 1f - clamped)
                    )
                ),
                blendMode = BlendMode.DstIn
            )
        }
}

@Composable
internal fun CollapsibleUserMessage(
    messageKey: String,
    text: String,
    isSecondarySession: Boolean = false,
    fullBody: @Composable () -> Unit
) {
    val count = remember(text) { collapsibleUserMessageCount(text) }
    if (count == null) {
        fullBody()
        return
    }
    val showTopCollapse = remember(text) { shouldShowUserMessageTopCollapseBar(text) }

    // Scope the restored LazyColumn item state to its conversation as well as its turn.
    key(messageKey) {
        val paper = LocalChatSurfaces.current.isPaperSurface
        val compensator = LocalReverseStreamExpandCompensator.current
        var expanded by rememberSaveable(messageKey) { mutableStateOf(false) }
        var settledExpanded by remember(messageKey) { mutableStateOf(expanded) }
        var animating by remember(messageKey) { mutableStateOf(false) }
        var animatingHeightPx by remember(messageKey) { mutableIntStateOf(-1) }
        var collapseFadeAlpha by remember(messageKey) { mutableFloatStateOf(if (expanded) 0f else 1f) }
        val cache = remember(messageKey) { UserMessageExpandCache() }

        // Synchronously lock frame-0 height on toggle so fullBody pre-measures with 0px jump.
        if (expanded != settledExpanded && !animating) {
            val startH = cache.currentBodyHeightPx
            if (startH > 0) {
                animating = true
                animatingHeightPx = startH
                collapseFadeAlpha = if (expanded) 1f else 0f
            } else {
                settledExpanded = expanded
                collapseFadeAlpha = if (expanded) 0f else 1f
            }
        }

        LaunchedEffect(messageKey, expanded) {
            if (!animating && expanded == settledExpanded) {
                animatingHeightPx = -1
                collapseFadeAlpha = if (expanded) 0f else 1f
                return@LaunchedEffect
            }
            if (expanded) {
                val startH = (if (animatingHeightPx > 0) animatingHeightPx else cache.collapsedHeightPx)
                    .coerceAtLeast(1)
                animating = true
                animatingHeightPx = startH
                var startNs = withFrameNanos { it }
                var targetH = cache.expandedHeightPx
                if (targetH <= 0) {
                    startNs = withFrameNanos { it }
                    targetH = cache.expandedHeightPx
                }
                val growthPx = (targetH - startH).coerceAtLeast(0)
                if (growthPx <= 0) {
                    animating = false
                    animatingHeightPx = -1
                    collapseFadeAlpha = 0f
                    settledExpanded = true
                    return@LaunchedEffect
                }
                val session = compensator?.beginExpandTransition(
                    totalGrowthPx = growthPx,
                    cardCoords = cache.cardCoords
                )
                val initialTop = cache.cardCoords?.takeIf { it.isAttached }?.positionInWindow()?.y
                val durationNs = 220_000_000L
                var appliedScrollPx = 0
                var scrollStopped = false
                var completed = false
                var finalHeightRequested = false
                try {
                    while (true) {
                        val nowNs = withFrameNanos { it }
                        val raw = ((nowNs - startNs).toFloat() / durationNs.toFloat()).coerceIn(0f, 1f)
                        val eased = FastOutSlowInEasing.transform(raw)
                        val liveTargetH = cache.expandedHeightPx.takeIf { it > 0 } ?: targetH
                        val nextH = (startH + (liveTargetH - startH) * eased).roundToInt().coerceAtLeast(1)
                        animatingHeightPx = nextH
                        collapseFadeAlpha = (1f - (raw / 0.65f).coerceIn(0f, 1f))
                        if (session != null && initialTop != null && !scrollStopped) {
                            // The reverse list and Markdown can remeasure independently. Correct only
                            // the displacement that actually reached the screen on the preceding frame.
                            val coords = cache.cardCoords?.takeIf { it.isAttached }
                            val growth = (cache.currentBodyHeightPx - startH).coerceIn(0, growthPx)
                            val targetTop = initialTop - growth * (1f - session.compensationRatio)
                            val deltaScroll = coords?.let { (targetTop - it.positionInWindow().y).roundToInt() } ?: 0
                            if (deltaScroll != 0) {
                                if (session.applyFrameScrollDelta(deltaScroll)) {
                                    appliedScrollPx += deltaScroll
                                } else {
                                    scrollStopped = true
                                }
                            }
                        }
                        // Let the final height reach layout before taking the last position reading.
                        if (finalHeightRequested) break
                        finalHeightRequested = raw >= 1f
                    }
                    completed = true
                } finally {
                    session?.finish(appliedScrollPx, completed)
                }
                animating = false
                animatingHeightPx = -1
                collapseFadeAlpha = 0f
                settledExpanded = true
            } else {
                val startH = (if (animatingHeightPx > 0) animatingHeightPx else cache.currentBodyHeightPx)
                    .coerceAtLeast(0)
                if (startH <= 0) {
                    animating = false
                    animatingHeightPx = -1
                    collapseFadeAlpha = 1f
                    settledExpanded = false
                    return@LaunchedEffect
                }
                animating = true
                animatingHeightPx = startH
                var startNs = withFrameNanos { it }
                var targetH = cache.collapsedHeightPx
                if (targetH <= 0) {
                    startNs = withFrameNanos { it }
                    targetH = cache.collapsedHeightPx
                }
                val shrinkPx = (startH - targetH).coerceAtLeast(0)
                if (targetH <= 0 || shrinkPx <= 0) {
                    animating = false
                    animatingHeightPx = -1
                    collapseFadeAlpha = 1f
                    settledExpanded = false
                    return@LaunchedEffect
                }
                val session = compensator?.beginCollapseTransition(
                    totalShrinkPx = shrinkPx,
                    cardCoords = cache.cardCoords
                )
                val durationNs = 200_000_000L
                var appliedScrollPx = 0
                var scrollStopped = false
                var completed = false
                try {
                    while (true) {
                        val nowNs = withFrameNanos { it }
                        val raw = ((nowNs - startNs).toFloat() / durationNs.toFloat()).coerceIn(0f, 1f)
                        val eased = FastOutSlowInEasing.transform(raw)
                        val liveTargetH = cache.collapsedHeightPx.takeIf { it > 0 } ?: targetH
                        val nextH = (startH + (liveTargetH - startH) * eased).roundToInt().coerceAtLeast(1)
                        animatingHeightPx = nextH
                        collapseFadeAlpha = ((raw - 0.25f) / 0.75f).coerceIn(0f, 1f)
                        if (session != null && !scrollStopped) {
                            val deltaScroll = ReverseStreamExpandCompensation.computeFrameScrollDeltaPx(
                                cumulativeHeightDeltaPx = nextH - startH,
                                compensationRatio = session.compensationRatio,
                                appliedScrollPx = appliedScrollPx
                            )
                            if (deltaScroll != 0) {
                                if (session.applyFrameScrollDelta(deltaScroll)) {
                                    appliedScrollPx += deltaScroll
                                } else {
                                    scrollStopped = true
                                }
                            }
                        }
                        if (raw >= 1f) break
                    }
                    completed = true
                } finally {
                    session?.finish(appliedScrollPx, completed)
                }
                animating = false
                animatingHeightPx = -1
                collapseFadeAlpha = 1f
                settledExpanded = false
            }
        }

        val chevronDeg by animateFloatAsState(
            targetValue = if (expanded) 180f else 0f,
            animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing),
            label = "userMsgChevron"
        )
        val ink = LocalContentColor.current
        val onAccentSurface = !paper
        val collapsedPreview = remember(text, ink, onAccentSurface) {
            formatCollapsedUserMessagePreview(
                raw = text,
                ink = ink,
                onAccentSurface = onAccentSurface
            )
        }
        val topHeaderLabel = localizedUserMessageTopHeaderLabel(count, isSecondarySession)
        val collapseFullDesc = stringResource(R.string.chat_user_msg_collapse_full)
        val toggleLabelDesc = localizedUserMessageToggleLabel(expanded)
        val pillShape = if (paper) RoundedCornerShape(6.dp) else ContinuousCapsule
        val pillBg = if (paper) ink.copy(alpha = 0.06f) else Color.White.copy(alpha = 0.14f)
        val pillBorder = if (paper) ink.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.28f)
        val pillBorderWidth = if (paper) 0.6.dp else 0.5.dp
        val toggleInteraction = remember { MutableInteractionSource() }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .onGloballyPositioned { coords ->
                    cache.cardCoords = coords
                }
        ) {
            // Top lightweight collapse header bar for long expanded messages (dual top + bottom collapse)
            AnimatedVisibility(
                visible = expanded && showTopCollapse,
                enter = fadeIn(tween(180)) + expandVertically(tween(180)),
                exit = fadeOut(tween(150)) + shrinkVertically(tween(150))
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = topHeaderLabel,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            color = ink.copy(alpha = if (paper) 0.72f else 0.84f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                            modifier = Modifier
                                .clip(pillShape)
                                .background(pillBg, pillShape)
                                .border(pillBorderWidth, pillBorder, pillShape)
                                .semantics { contentDescription = collapseFullDesc }
                                .clickable(role = Role.Button) { expanded = false }
                                .padding(horizontal = 9.dp, vertical = 3.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.common_collapse),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = ink.copy(alpha = if (paper) 0.86f else 0.96f),
                                maxLines = 1,
                                softWrap = false
                            )
                            Icon(
                                imageVector = Icons.Rounded.KeyboardArrowDown,
                                contentDescription = null,
                                tint = ink.copy(alpha = if (paper) 0.78f else 0.92f),
                                modifier = Modifier
                                    .size(14.dp)
                                    .rotate(180f)
                            )
                        }
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(0.6.dp)
                            .background(ink.copy(alpha = if (paper) 0.14f else 0.20f))
                    )
                    Spacer(Modifier.height(7.dp))
                }
            }

            if (animating) {
                val needMeasureCollapsed = !expanded && cache.collapsedHeightPx <= 0
                Layout(
                    content = {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 3.dp)
                        ) {
                            fullBody()
                        }
                        if (needMeasureCollapsed) {
                            Text(
                                text = collapsedPreview,
                                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.5.sp, lineHeight = 21.5.sp),
                                color = ink,
                                maxLines = 5,
                                overflow = TextOverflow.Clip,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .clipToBounds()
                        .bottomFadeMask(collapseFadeAlpha)
                ) { measurables, constraints ->
                    val childConstraints = constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity)
                    val fullPlaceable = measurables[0].measure(childConstraints)
                    cache.expandedHeightPx = fullPlaceable.height
                    if (measurables.size > 1) {
                        val collapsedPlaceable = measurables[1].measure(childConstraints)
                        cache.collapsedHeightPx = collapsedPlaceable.height
                    }
                    val rawOutH = if (animatingHeightPx > 0) animatingHeightPx else fullPlaceable.height
                    val outH = rawOutH.coerceIn(constraints.minHeight, constraints.maxHeight)
                    cache.currentBodyHeightPx = outH
                    layout(fullPlaceable.width, outH) {
                        fullPlaceable.placeRelative(0, 0)
                    }
                }
            } else if (expanded) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 3.dp)
                        .onSizeChanged { size ->
                            if (size.height > 0) {
                                cache.expandedHeightPx = size.height
                                cache.currentBodyHeightPx = size.height
                            }
                        }
                ) {
                    fullBody()
                }
            } else {
                Text(
                    text = collapsedPreview,
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.5.sp, lineHeight = 21.5.sp),
                    color = ink,
                    maxLines = 5,
                    overflow = TextOverflow.Clip,
                    modifier = Modifier
                        .fillMaxWidth()
                        .onSizeChanged { size ->
                            if (size.height > 0) {
                                cache.collapsedHeightPx = size.height
                                cache.currentBodyHeightPx = size.height
                            }
                        }
                        .bottomFadeMask(1f)
                )
            }

            // Strictly bottom-centered pure-icon micro-capsule in both collapsed & expanded states.
            // Outer Box provides a generous thumb hit target without inflating visual vertical height.
            Box(
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .semantics { contentDescription = toggleLabelDesc }
                        .clickable(
                            interactionSource = toggleInteraction,
                            indication = null,
                            role = Role.Button
                        ) {
                            expanded = !expanded
                        }
                        .padding(horizontal = 20.dp, vertical = 5.dp)
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(width = 46.dp, height = 22.dp)
                            .clip(pillShape)
                            .background(pillBg, pillShape)
                            .border(pillBorderWidth, pillBorder, pillShape)
                            .indication(toggleInteraction, LocalIndication.current)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.KeyboardArrowDown,
                            contentDescription = null,
                            tint = ink.copy(alpha = if (paper) 0.78f else 0.90f),
                            modifier = Modifier
                                .size(16.dp)
                                .rotate(chevronDeg)
                        )
                    }
                }
            }
        }
    }
}
