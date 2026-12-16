package com.lumi.agentpocket

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.R
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

private const val MAX_XML_NESTING_DEPTH: Int = 6

/**
 * Renders a parsed [RichSegment.TaggedBlock] according to its [TagDisplayMode]:
 * - [TagDisplayMode.COLLAPSE]: default-collapsed disclosure card (`◈ label <tagName>` or `◈ <tagName>`).
 * - [TagDisplayMode.CALLOUT]: default-expanded accented callout note card that can also be collapsed.
 * - [TagDisplayMode.HIDE]: renders nothing.
 */
@Composable
internal fun RichTaggedBlockCard(
    block: RichSegment.TaggedBlock,
    night: Boolean,
    palette: String,
    stableKey: String = "",
    rules: List<XmlTagRule> = RichTagParser.DEFAULT_RULES,
    onOpenExternalLink: ((String) -> Unit)? = null,
    xmlDepth: Int = 0
) {
    when (block.mode) {
        TagDisplayMode.HIDE -> return
        TagDisplayMode.COLLAPSE -> CollapseTaggedBlockCard(
            block = block,
            night = night,
            palette = palette,
            stableKey = stableKey,
            rules = rules,
            onOpenExternalLink = onOpenExternalLink,
            xmlDepth = xmlDepth
        )
        TagDisplayMode.CALLOUT -> CalloutTaggedBlockCard(
            block = block,
            night = night,
            palette = palette,
            stableKey = stableKey,
            rules = rules,
            onOpenExternalLink = onOpenExternalLink,
            xmlDepth = xmlDepth
        )
    }
}

@Composable
private fun taggedBlockSummaryMetric(content: String): String? {
    if (content.isBlank()) return null
    val lineCount = content.count { it == '\n' } + 1
    return if (lineCount >= 2) {
        stringResource(R.string.chat_tag_lines_count, lineCount)
    } else {
        stringResource(R.string.chat_tag_chars_count, content.length)
    }
}

@Composable
private fun TaggedBlockInnerContent(
    block: RichSegment.TaggedBlock,
    night: Boolean,
    palette: String,
    accent: Color,
    stableKey: String,
    rules: List<XmlTagRule>,
    onOpenExternalLink: ((String) -> Unit)?,
    xmlDepth: Int
) {
    if (xmlDepth < MAX_XML_NESTING_DEPTH && block.content.contains('<')) {
        RichParsedMarkdownBody(
            text = block.content,
            rules = rules,
            nightMode = night,
            palette = palette,
            accent = accent,
            onAccentSurface = false,
            stableKey = "${stableKey}_in",
            isStreaming = !block.closed,
            onOpenExternalLink = onOpenExternalLink,
            xmlDepth = xmlDepth + 1
        )
    } else {
        ChatMarkdown(
            content = block.content,
            nightMode = night,
            accent = accent,
            stableKey = "${stableKey}_md",
            isStreaming = !block.closed,
            onOpenExternalLink = onOpenExternalLink
        )
    }
}

@Composable
private fun CollapseTaggedBlockCard(
    block: RichSegment.TaggedBlock,
    night: Boolean,
    palette: String,
    stableKey: String = "",
    rules: List<XmlTagRule> = RichTagParser.DEFAULT_RULES,
    onOpenExternalLink: ((String) -> Unit)? = null,
    xmlDepth: Int = 0
) {
    val skinTokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val stateKey = if (stableKey.isNotBlank()) "tag:$stableKey:${block.tagName}" else "tag:${block.tagName}"
    var expanded by rememberSaveable(stateKey) { mutableStateOf(false) }
    val cardCoordsRef = remember(stateKey) { arrayOfNulls<LayoutCoordinates>(1) }

    val chevronDeg by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing),
        label = "tagBlockChevron"
    )

    val accent = skinTokens.colors.accent
    val inkMain = skinTokens.colors.inkPrimary
    val inkSub = skinTokens.colors.inkSecondary
    val dividerColor = skinTokens.colors.divider

    val mod = with(surfaceProvider) {
        Modifier
            .fillMaxWidth()
            .cardSurface(
                tokens = skinTokens,
                elevated = false,
                accentEdge = accent,
            )
    }

    Column(
        modifier = mod.onPlaced { coords ->
            cardCoordsRef[0] = coords
        }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .semantics { contentDescription = "${block.label} ${block.tagName}" }
                .clickable(role = Role.Button) { expanded = !expanded }
                .padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (!block.closed) {
                StreamingPulseDot(color = accent)
            }
            val resolvedBlockLabel = RichTagParser.localizedDefaultLabelResForLabel(block.label)?.let { stringResource(it) } ?: block.label
            val headerTitle = if (resolvedBlockLabel.equals(block.tagName, ignoreCase = true)) {
                "◈ <${block.tagName}>"
            } else {
                "◈ $resolvedBlockLabel <${block.tagName}>"
            }
            Text(
                text = headerTitle,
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
            } else if (!expanded) {
                taggedBlockSummaryMetric(block.content)?.let { metric ->
                    Text(
                        text = metric,
                        fontSize = 10.5.sp,
                        color = inkSub.copy(alpha = 0.78f),
                        maxLines = 1
                    )
                }
            }
            Icon(
                imageVector = Icons.Rounded.KeyboardArrowDown,
                contentDescription = stringResource(if (expanded) R.string.common_collapse else R.string.common_expand),
                tint = inkSub,
                modifier = Modifier
                    .size(18.dp)
                    .rotate(chevronDeg)
            )
        }

        AnchoredCollapsibleBody(
            expanded = expanded,
            stateKey = stateKey,
            cardCoordsProvider = { cardCoordsRef[0] },
            expandDurationMs = 200,
            collapseDurationMs = 180,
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
                            LocalContentColor provides inkMain.copy(alpha = 0.88f)
                        ) {
                            TaggedBlockInnerContent(
                                block = block,
                                night = night,
                                palette = palette,
                                accent = accent,
                                stableKey = stateKey,
                                rules = rules,
                                onOpenExternalLink = onOpenExternalLink,
                                xmlDepth = xmlDepth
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
    palette: String,
    stableKey: String = "",
    rules: List<XmlTagRule> = RichTagParser.DEFAULT_RULES,
    onOpenExternalLink: ((String) -> Unit)? = null,
    xmlDepth: Int = 0
) {
    val skinTokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val inkMain = skinTokens.colors.inkPrimary
    val inkSub = skinTokens.colors.inkSecondary
    val calloutAccent = calloutTintFor(block.tagName, skinTokens)
    val stateKey = if (stableKey.isNotBlank()) "callout:$stableKey:${block.tagName}" else "callout:${block.tagName}"
    var expanded by rememberSaveable(stateKey) { mutableStateOf(true) }
    val cardCoordsRef = remember(stateKey) { arrayOfNulls<LayoutCoordinates>(1) }

    val chevronDeg by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing),
        label = "calloutBlockChevron"
    )

    val cardMod = with(surfaceProvider) {
        Modifier
            .fillMaxWidth()
            .cardSurfaceWithNote(
                tokens = skinTokens,
                elevated = true,
                accentEdge = calloutAccent,
                shape = skinTokens.shapes.card,
                note = true,
            )
    }

    Column(
        modifier = cardMod
            .onPlaced { coords ->
                cardCoordsRef[0] = coords
            }
            .drawBehind {
                val barW = 3.dp.toPx()
                drawLine(
                    color = calloutAccent.copy(alpha = if (skinTokens.night) 0.78f else 0.72f),
                    start = Offset(barW / 2f, 8.dp.toPx()),
                    end = Offset(barW / 2f, size.height - 8.dp.toPx()),
                    strokeWidth = barW
                )
            }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .semantics { contentDescription = "${block.label} ${block.tagName}" }
                .clickable(role = Role.Button) { expanded = !expanded }
                .padding(start = 14.dp, end = 12.dp, top = 10.dp, bottom = if (expanded) 6.dp else 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (!block.closed) {
                StreamingPulseDot(color = calloutAccent)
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
                modifier = with(surfaceProvider) {
                    Modifier
                        .tintedBadgeSurface(
                            tokens = skinTokens,
                            tone = calloutAccent,
                            selected = false,
                            shape = skinTokens.shapes.badge,
                        )
                        .padding(horizontal = 6.dp, vertical = 1.5.dp)
                }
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
            } else if (!expanded) {
                taggedBlockSummaryMetric(block.content)?.let { metric ->
                    Text(
                        text = metric,
                        fontSize = 10.5.sp,
                        color = inkSub.copy(alpha = 0.78f),
                        maxLines = 1
                    )
                }
            }
            Icon(
                imageVector = Icons.Rounded.KeyboardArrowDown,
                contentDescription = stringResource(if (expanded) R.string.common_collapse else R.string.common_expand),
                tint = inkSub,
                modifier = Modifier
                    .size(18.dp)
                    .rotate(chevronDeg)
            )
        }

        AnchoredCollapsibleBody(
            expanded = expanded,
            stateKey = stateKey,
            cardCoordsProvider = { cardCoordsRef[0] },
            expandDurationMs = 200,
            collapseDurationMs = 180,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 14.dp, end = 12.dp, bottom = 11.dp)
            ) {
                if (block.content.isBlank()) {
                    Text(
                        text = stringResource(if (!block.closed) R.string.chat_tag_generating_content else R.string.chat_tag_empty_content),
                        fontSize = 13.sp,
                        color = inkSub
                    )
                } else {
                    CompositionLocalProvider(LocalContentColor provides inkMain) {
                        TaggedBlockInnerContent(
                            block = block,
                            night = night,
                            palette = palette,
                            accent = calloutAccent,
                            stableKey = stateKey,
                            rules = rules,
                            onOpenExternalLink = onOpenExternalLink,
                            xmlDepth = xmlDepth
                        )
                    }
                }
            }
        }
    }
}

private fun calloutTintFor(tagName: String, tokens: UiSkinTokens): Color {
    val low = tagName.lowercase()
    return when {
        "status" in low || "state" in low || "summary" in low || "memory" in low -> tokens.colors.accent
        "tucao" in low || "commentary" in low || "note" in low -> tokens.colors.warn
        else -> tokens.colors.sealAccent
    }
}

@Composable
internal fun StreamingPulseDot(
    color: Color,
    editorialSurface: Boolean = !LocalUiSkinTokens.current.capabilities.supportsLiveBackdrop
) {
    val motion = rememberVisibleDecorativeMotion(active = !editorialSurface)
    val pulse = rememberDecorativePhase(
        enabled = motion.enabled,
        durationMillis = 680,
        initialValue = 0.35f,
    )
    Canvas(modifier = Modifier.size(7.dp).graphicsLayer {}.then(motion.modifier)) {
        drawCircle(color.copy(alpha = pulse?.value ?: color.alpha))
    }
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
    onOpenExternalLink: ((String) -> Unit)? = null,
    xmlDepth: Int = 0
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
                onOpenExternalLink = onOpenExternalLink,
                xmlDepth = xmlDepth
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
                            richRefs = richRefs,
                            onOpenExternalLink = onOpenExternalLink
                        )
                    }
                }
                is RichSegment.TaggedBlock -> {
                    RichTaggedBlockCard(
                        block = seg,
                        night = nightMode,
                        palette = palette,
                        stableKey = "${stableKey}_t$idx",
                        rules = rules,
                        onOpenExternalLink = onOpenExternalLink,
                        xmlDepth = xmlDepth
                    )
                }
            }
        }
    }
}
