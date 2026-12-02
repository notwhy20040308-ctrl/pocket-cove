package com.lumi.agentpocket

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.lumi.agentpocket.R
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.capsule.ContinuousCapsule
import com.kyant.capsule.ContinuousRoundedRectangle

/**
 * Renders a parsed [RichSegment.TaggedBlock] according to its [TagDisplayMode]:
 * - [TagDisplayMode.COLLAPSE]: default-collapsed disclosure card (`◈ label <tagName>`).
 * - [TagDisplayMode.CALLOUT]: warm kraft note card (Paper Journal) or tinted glass card (Liquid Glass).
 * - [TagDisplayMode.HIDE]: renders nothing.
 */
@Composable
internal fun RichTaggedBlockCard(
    block: RichSegment.TaggedBlock,
    night: Boolean,
    palette: String,
    stableKey: String = ""
) {
    val tokens = rememberAdaptiveSheetTokens(night = night, palette = palette)
    when (block.mode) {
        TagDisplayMode.HIDE -> return
        TagDisplayMode.COLLAPSE -> CollapseTaggedBlockCard(
            block = block,
            night = night,
            tokens = tokens,
            stableKey = stableKey
        )
        TagDisplayMode.CALLOUT -> CalloutTaggedBlockCard(
            block = block,
            night = night,
            tokens = tokens
        )
    }
}

@Composable
private fun CollapseTaggedBlockCard(
    block: RichSegment.TaggedBlock,
    night: Boolean,
    tokens: AdaptiveSheetTokens,
    stableKey: String = ""
) {
    val paper = tokens.paper
    val stateKey = if (stableKey.isNotBlank()) "tag:$stableKey:${block.tagName}" else "tag:${block.tagName}"
    var expanded by rememberSaveable(stateKey) { mutableStateOf(false) }
    val crease = if (paper) remember(stateKey) { androidx.compose.runtime.mutableFloatStateOf(0f) } else null
    val cardCoordsRef = remember(stateKey) { arrayOfNulls<LayoutCoordinates>(1) }

    val chevronDeg by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing),
        label = "tagBlockChevron"
    )

    val accent = tokens.accent
    val inkMain = tokens.inkMain
    val inkSub = tokens.inkSub
    val dividerColor = tokens.edge

    val shape = if (paper) RoundedCornerShape(6.dp) else ContinuousRoundedRectangle(14.dp)
    val mod = if (paper) {
        Modifier
            .fillMaxWidth()
            .journalCard(night = night, cornerRadius = 6.dp, note = false, stackedShadow = false)
            .clip(shape)
    } else {
        Modifier
            .fillMaxWidth()
            .liquidGlassCardLite(shape = shape, night = night, tint = accent, style = LiquidGlassStyle.CARD)
    }

    Column(
        modifier = mod.onGloballyPositioned { coords ->
            cardCoordsRef[0] = coords
        }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (crease != null) Modifier.paperFoldLine(night) { crease.floatValue } else Modifier)
                .semantics { contentDescription = "${block.label} ${block.tagName}" }
                .foldHeaderClick(paper) { expanded = !expanded }
                .padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (!block.closed) {
                StreamingPulseDot(color = accent, isPaperSurface = paper)
            }
            val resolvedBlockLabel = RichTagParser.localizedDefaultLabelResForLabel(block.label)?.let { stringResource(it) } ?: block.label
            Text(
                text = "◈ $resolvedBlockLabel <${block.tagName}>",
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = inkMain,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (!block.closed) {
                Text(
                    text = stringResource(R.string.chat_tag_generating),
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = accent
                )
            }
            Icon(
                imageVector = Icons.Rounded.KeyboardArrowDown,
                contentDescription = stringResource(if (expanded) R.string.common_collapse else R.string.common_expand),
                tint = if (paper) inkMain else inkSub,
                modifier = Modifier
                    .size(18.dp)
                    .rotate(chevronDeg)
            )
        }

        AnchoredCollapsibleBody(
            expanded = expanded,
            stateKey = stateKey,
            cardCoordsProvider = { cardCoordsRef[0] },
            expandDurationMs = if (paper) 220 else 200,
            collapseDurationMs = if (paper) 200 else 180,
            paperCrease = crease
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                HorizontalDivider(thickness = 0.8.dp, color = dividerColor)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                ) {
                    if (block.content.isBlank()) {
                        Text(
                            text = stringResource(if (!block.closed) R.string.chat_tag_generating_content else R.string.chat_tag_empty_block),
                            fontSize = 12.5.sp,
                            color = inkSub
                        )
                    } else {
                        CompositionLocalProvider(
                            LocalContentColor provides inkMain.copy(alpha = if (night) 0.88f else 0.86f)
                        ) {
                            ChatMarkdown(
                                content = block.content,
                                nightMode = night,
                                accent = accent,
                                isStreaming = !block.closed
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CalloutTaggedBlockCard(
    block: RichSegment.TaggedBlock,
    night: Boolean,
    tokens: AdaptiveSheetTokens
) {
    val paper = tokens.paper
    val inkMain = tokens.inkMain
    val inkSub = tokens.inkSub
    val calloutAccent = if (paper) {
        JournalPaper.margin(night)
    } else {
        calloutTintFor(block.tagName, tokens.accent, night)
    }

    val shape = if (paper) RoundedCornerShape(6.dp) else ContinuousRoundedRectangle(15.dp)
    val cardMod = if (paper) {
        Modifier
            .fillMaxWidth()
            .journalCard(
                night = night,
                cornerRadius = 6.dp,
                note = true,
                accentEdge = JournalPaper.noteEdge(night),
                stackedShadow = true
            )
            .clip(shape)
    } else {
        Modifier
            .fillMaxWidth()
            .liquidGlassCardLite(
                shape = shape,
                night = night,
                tint = calloutAccent,
                style = LiquidGlassStyle.CARD
            )
    }

    Column(
        modifier = cardMod
            .drawBehind {
                val barW = 3.dp.toPx()
                drawLine(
                    color = calloutAccent.copy(alpha = if (night) 0.78f else 0.72f),
                    start = Offset(barW / 2f, 8.dp.toPx()),
                    end = Offset(barW / 2f, size.height - 8.dp.toPx()),
                    strokeWidth = barW
                )
            }
            .padding(start = 14.dp, end = 12.dp, top = 10.dp, bottom = 11.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (!block.closed) {
                StreamingPulseDot(color = calloutAccent, isPaperSurface = paper)
            }
            val resolvedCalloutLabel = RichTagParser.localizedDefaultLabelResForLabel(block.label)?.let { stringResource(it) } ?: block.label
            Text(
                text = resolvedCalloutLabel,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                color = calloutAccent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Box(
                modifier = Modifier
                    .clip(if (paper) RoundedCornerShape(4.dp) else ContinuousCapsule)
                    .background(calloutAccent.copy(alpha = if (night) 0.18f else 0.11f))
                    .padding(horizontal = 6.dp, vertical = 1.5.dp)
            ) {
                Text(
                    text = "<${block.tagName}>",
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                    color = inkSub,
                    maxLines = 1
                )
            }
            Spacer(Modifier.weight(1f))
            if (!block.closed) {
                Text(
                    text = stringResource(R.string.chat_tag_generating),
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = calloutAccent
                )
            }
        }

        if (block.content.isBlank()) {
            Text(
                text = stringResource(if (!block.closed) R.string.chat_tag_generating_content else R.string.chat_tag_empty_content),
                fontSize = 13.sp,
                color = inkSub
            )
        } else {
            CompositionLocalProvider(LocalContentColor provides inkMain) {
                ChatMarkdown(
                    content = block.content,
                    nightMode = night,
                    accent = calloutAccent,
                    isStreaming = !block.closed
                )
            }
        }
    }
}

private fun calloutTintFor(tagName: String, fallbackAccent: Color, night: Boolean): Color {
    val low = tagName.lowercase()
    return when {
        "status" in low || "state" in low || "summary" in low || "memory" in low ->
            if (night) Color(0xFF38BDF8) else Color(0xFF1A6CF0)
        "tucao" in low || "commentary" in low || "note" in low ->
            if (night) Color(0xFFF59E0B) else Color(0xFFC86442)
        else -> fallbackAccent
    }
}

@Composable
internal fun StreamingPulseDot(
    color: Color,
    isPaperSurface: Boolean = LocalChatSurfaces.current.isPaperSurface
) {
    if (isPaperSurface) {
        Box(Modifier.size(7.dp).clip(CircleShape).background(color))
        return
    }
    val transition = rememberInfiniteTransition(label = "streamPulse")
    val alpha by transition.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 680, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "streamPulseAlpha"
    )
    Box(
        modifier = Modifier
            .size(7.dp)
            .clip(CircleShape)
            .background(color.copy(alpha = alpha))
    )
}

/**
 * Renders assistant Markdown text split through [RichTagParser.parse], displaying matched
 * XML tag-pairs as collapsible/callout [RichTaggedBlockCard]s while keeping plain prose
 * in [ChatMarkdown]. Zero extra Column allocation when no tags match.
 */
@Composable
internal fun RichParsedMarkdownBody(
    text: String,
    rules: List<XmlTagRule>,
    nightMode: Boolean,
    palette: String,
    accent: Color,
    onAccentSurface: Boolean,
    stableKey: String,
    isStreaming: Boolean,
    richRefs: List<PocketModels.RichMediaRef> = emptyList(),
    onOpenExternalLink: ((String) -> Unit)? = null
) {
    val activePrefix = LocalActiveSessionPrefix.current
    val parts = remember(text, richRefs, activePrefix) {
        sessionReferenceParts(text, richRefs, defaultPlatformPrefix = activePrefix)
    }
    if (parts.isNotEmpty()) {
        SessionReferenceBody(parts = parts, night = nightMode, palette = palette) { part, index ->
            RichParsedMarkdownBody(
                text = part.text,
                rules = rules,
                nightMode = nightMode,
                palette = palette,
                accent = accent,
                onAccentSurface = onAccentSurface,
                stableKey = "${stableKey}_ref$index",
                isStreaming = isStreaming,
                richRefs = part.refs,
                onOpenExternalLink = onOpenExternalLink
            )
        }
        return
    }
    val segments = remember(text, rules) { RichTagParser.parse(text, rules) }
    if (segments.isEmpty()) return
    val singleProse = segments.singleOrNull() as? RichSegment.Prose
    if (singleProse != null) {
        if (singleProse.text.isNotEmpty()) {
            ChatMarkdown(
                content = singleProse.text,
                nightMode = nightMode,
                accent = accent,
                onAccentSurface = onAccentSurface,
                stableKey = stableKey,
                isStreaming = isStreaming,
                richRefs = richRefs,
                onOpenExternalLink = onOpenExternalLink
            )
        }
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        segments.forEachIndexed { idx, seg ->
            when (seg) {
                is RichSegment.Prose -> {
                    if (seg.text.isNotBlank()) {
                        ChatMarkdown(
                            content = seg.text,
                            nightMode = nightMode,
                            accent = accent,
                            onAccentSurface = onAccentSurface,
                            stableKey = "${stableKey}_p$idx",
                            isStreaming = isStreaming && idx == segments.lastIndex,
                            onOpenExternalLink = onOpenExternalLink
                        )
                    }
                }
                is RichSegment.TaggedBlock -> {
                    RichTaggedBlockCard(
                        block = seg,
                        night = nightMode,
                        palette = palette,
                        stableKey = "${stableKey}_t$idx"
                    )
                }
            }
        }
    }
}
