package com.lumi.agentpocket

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.R
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

internal sealed interface ThoughtBlock {
    data class Prose(val text: String) : ThoughtBlock
    data class Code(val language: String, val code: String) : ThoughtBlock
}

/**
 * Lightweight split of model thoughts into readable prose paragraphs and fenced code blocks
 * so regular reasoning reads in calm proportional typography while code stays monospaced.
 */
internal fun parseThoughtBlocks(raw: String): List<ThoughtBlock> {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return emptyList()
    val lines = trimmed.split('\n')
    val blocks = ArrayList<ThoughtBlock>()
    val proseBuf = StringBuilder()
    val codeBuf = StringBuilder()
    var inCode = false
    var codeLang = ""

    fun flushProse() {
        val text = proseBuf.toString().trim()
        if (text.isNotEmpty()) {
            blocks.add(ThoughtBlock.Prose(text))
        }
        proseBuf.setLength(0)
    }

    fun flushCode() {
        val code = codeBuf.toString().trimEnd()
        if (code.isNotEmpty()) {
            blocks.add(ThoughtBlock.Code(codeLang, code))
        }
        codeBuf.setLength(0)
        codeLang = ""
    }

    for (line in lines) {
        val t = line.trimStart()
        if (!inCode) {
            if (t.startsWith("```")) {
                flushProse()
                inCode = true
                codeLang = t.removePrefix("```").trim()
            } else if (line.isBlank()) {
                flushProse()
            } else {
                if (proseBuf.isNotEmpty()) proseBuf.append('\n')
                proseBuf.append(line)
            }
        } else {
            if (t.startsWith("```")) {
                flushCode()
                inCode = false
            } else {
                if (codeBuf.isNotEmpty()) codeBuf.append('\n')
                codeBuf.append(line)
            }
        }
    }
    if (inCode) flushCode() else flushProse()
    return blocks
}

private fun formatThoughtProseInline(
    text: String,
    strongColor: Color,
    codeColor: Color,
    codeBg: Color
): AnnotatedString = buildAnnotatedString {
    var i = 0
    val n = text.length
    while (i < n) {
        when {
            i + 1 < n && text[i] == '*' && text[i + 1] == '*' -> {
                val close = text.indexOf("**", startIndex = i + 2)
                if (close > i + 2) {
                    pushStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = strongColor))
                    append(text.substring(i + 2, close))
                    pop()
                    i = close + 2
                } else {
                    append(text[i])
                    i++
                }
            }
            text[i] == '`' -> {
                val close = text.indexOf('`', startIndex = i + 1)
                if (close > i + 1) {
                    pushStyle(
                        SpanStyle(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.5.sp,
                            color = codeColor,
                            background = codeBg
                        )
                    )
                    append(" ")
                    append(text.substring(i + 1, close))
                    append(" ")
                    pop()
                    i = close + 1
                } else {
                    append(text[i])
                    i++
                }
            }
            else -> {
                append(text[i])
                i++
            }
        }
    }
}

internal const val THOUGHTS_BOTTOM_COLLAPSE_MIN_CHARS = 260
internal const val THOUGHTS_BOTTOM_COLLAPSE_MIN_LINES = 10
internal const val THOUGHTS_BOTTOM_COLLAPSE_MIN_HEIGHT_DP = 280f

/**
 * Pure threshold predicate deciding whether an expanded thoughts card is tall enough to warrant
 * the whisper-quiet bottom collapse micro-pill above line 1 of the assistant's reply.
 */
internal fun shouldShowThoughtsBottomCollapse(
    charCount: Int,
    lineCount: Int,
    expandedHeightPx: Int,
    density: Float
): Boolean {
    if (charCount >= THOUGHTS_BOTTOM_COLLAPSE_MIN_CHARS) return true
    if (lineCount >= THOUGHTS_BOTTOM_COLLAPSE_MIN_LINES) return true
    if (density > 0f && expandedHeightPx > 0) {
        return expandedHeightPx > (THOUGHTS_BOTTOM_COLLAPSE_MIN_HEIGHT_DP * density)
    }
    return false
}

/**
 * Collapsible card rendered above an AI response when native model thoughts / reasoning text is present.
 * Delegates all surface styling, shapes, and colors to [LocalUiSurfaceProvider] & [LocalUiSkinTokens].
 */
@Composable
internal fun ModelThoughtsCard(
    thoughts: String,
    streaming: Boolean,
    night: Boolean,
    palette: String,
    defaultExpanded: Boolean = false,
    messageKey: String = ""
) {
    if (thoughts.isBlank()) return
    val skinTokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val stickyHost = LocalStickyThoughtsHost.current
    val density = LocalDensity.current.density
    val stableStateKey = if (messageKey.isNotBlank()) "thoughts:$messageKey" else "thoughts_default"
    var expanded by rememberSaveable(stableStateKey) { mutableStateOf(defaultExpanded) }
    val cardCoordsRef = remember(stableStateKey) { arrayOfNulls<LayoutCoordinates>(1) }
    var measuredBodyHeightPx by remember(stableStateKey) { mutableIntStateOf(0) }

    val chevronDeg by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing),
        label = "thoughtsChevron"
    )

    val accent = skinTokens.colors.accent
    val inkMain = skinTokens.colors.inkPrimary
    val inkSub = skinTokens.colors.inkSecondary
    val dividerColor = skinTokens.colors.divider
    val bodyInk = inkMain.copy(alpha = 0.88f)
    val strongInk = inkMain
    val codeBg = skinTokens.colors.badgeBacking
    val codeInk = inkMain

    val titleText = stringResource(if (streaming) R.string.chat_thoughts_streaming_title else R.string.chat_thoughts_title)
    val stickyTitleText = stringResource(if (streaming) R.string.chat_thoughts_sticky_streaming else R.string.chat_thoughts_sticky_title)
    val countLabel = stringResource(R.string.chat_thoughts_char_count, thoughts.length)
    val headerToggleDesc = stringResource(if (expanded) R.string.chat_thoughts_collapse_desc else R.string.chat_thoughts_expand_desc)
    val chevronDesc = stringResource(if (expanded) R.string.common_collapse else R.string.common_expand)
    val cleanThought = remember(thoughts) { thoughts.trim() }
    val thoughtLineCount = remember(cleanThought) {
        if (cleanThought.isEmpty()) 0 else cleanThought.count { it == '\n' } + 1
    }
    val showBottomCollapse = !streaming && shouldShowThoughtsBottomCollapse(
        charCount = cleanThought.length,
        lineCount = thoughtLineCount,
        expandedHeightPx = measuredBodyHeightPx,
        density = density
    )

    val collapseThoughts: () -> Unit = {
        stickyHost?.unregister(stableStateKey)
        expanded = false
    }
    val latestCollapseFromSticky by rememberUpdatedState(collapseThoughts)

    LaunchedEffect(stickyHost, stableStateKey, expanded, stickyTitleText, countLabel, streaming, showBottomCollapse) {
        val host = stickyHost ?: return@LaunchedEffect
        if (expanded) {
            host.registerOrUpdate(
                key = stableStateKey,
                title = stickyTitleText,
                countLabel = countLabel,
                streaming = streaming,
                coords = cardCoordsRef[0],
                hasBottomCollapsePill = showBottomCollapse,
                onCollapse = { latestCollapseFromSticky() }
            )
        } else {
            host.unregister(stableStateKey)
        }
    }
    DisposableEffect(stickyHost, stableStateKey, expanded) {
        onDispose {
            stickyHost?.unregister(stableStateKey)
        }
    }

    val containerMod = with(surfaceProvider) {
        Modifier
            .fillMaxWidth()
            .cardSurface(
                tokens = skinTokens,
                elevated = true,
                accentEdge = accent,
            )
    }

    val thoughtBlocks = remember(thoughts) { parseThoughtBlocks(thoughts) }
    val streamScrollState = rememberScrollState()
    LaunchedEffect(streaming, expanded, thoughts.length) {
        if (streaming && expanded) {
            streamScrollState.scrollTo(streamScrollState.maxValue)
        }
    }

    Column(
        modifier = containerMod.onPlaced { coords ->
            cardCoordsRef[0] = coords
            if (expanded) {
                stickyHost?.registerOrUpdate(
                    key = stableStateKey,
                    title = stickyTitleText,
                    countLabel = countLabel,
                    streaming = streaming,
                    coords = coords,
                    hasBottomCollapsePill = showBottomCollapse,
                    onCollapse = { latestCollapseFromSticky() }
                )
            }
        }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .semantics { contentDescription = headerToggleDesc }
                .clickable(role = Role.Button) {
                    if (expanded) {
                        collapseThoughts()
                    } else {
                        expanded = true
                    }
                }
                .padding(horizontal = 12.dp, vertical = 9.5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (streaming) {
                StreamingPulseDot(color = accent)
            } else {
                SculptedStarburstIcon(
                    tint = accent,
                    modifier = Modifier.size(11.5.dp)
                )
            }
            Text(
                text = titleText,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (streaming) accent else inkMain,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = countLabel,
                fontSize = 11.sp,
                color = inkSub,
                maxLines = 1
            )
            Icon(
                imageVector = Icons.Rounded.KeyboardArrowDown,
                contentDescription = chevronDesc,
                tint = inkSub,
                modifier = Modifier
                    .size(18.dp)
                    .rotate(chevronDeg)
            )
        }

        AnchoredCollapsibleBody(
            expanded = expanded,
            stateKey = stableStateKey,
            cardCoordsProvider = { cardCoordsRef[0] },
            collapseAnchorModeProvider = { CollapseAnchorMode.KEEP_TOP },
            expandDurationMs = 220,
            collapseDurationMs = 200,
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                HorizontalDivider(thickness = 0.75.dp, color = dividerColor)
                val bodyMod = Modifier
                    .fillMaxWidth()
                    .then(
                        if (streaming) {
                            Modifier
                                .heightIn(max = 260.dp)
                                .verticalScroll(streamScrollState)
                        } else {
                            Modifier.onSizeChanged { size ->
                                if (size.height > 0 && measuredBodyHeightPx != size.height) {
                                    measuredBodyHeightPx = size.height
                                }
                            }
                        }
                    )
                    .drawBehind {
                        val barW = 2.dp.toPx()
                        val x = 11.dp.toPx()
                        val insetY = 12.dp.toPx().coerceAtMost(size.height / 2f)
                        drawLine(
                            color = accent.copy(alpha = if (skinTokens.night) 0.44f else 0.34f),
                            start = Offset(x, insetY),
                            end = Offset(x, (size.height - insetY).coerceAtLeast(insetY)),
                            strokeWidth = barW,
                            cap = StrokeCap.Round
                        )
                    }
                    .padding(
                        start = 20.dp,
                        end = 14.dp,
                        top = 11.dp,
                        bottom = if (showBottomCollapse) 6.dp else 13.dp
                    )

                Box(modifier = bodyMod.messageTextSelection()) {
                    SelectionContainer {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            thoughtBlocks.forEach { block ->
                                when (block) {
                                    is ThoughtBlock.Prose -> {
                                        val styled = remember(block.text, strongInk, codeInk, codeBg) {
                                            formatThoughtProseInline(
                                                text = block.text,
                                                strongColor = strongInk,
                                                codeColor = codeInk,
                                                codeBg = codeBg
                                            )
                                        }
                                        Text(
                                            text = styled,
                                            fontSize = 13.sp,
                                            lineHeight = 20.5.sp,
                                            letterSpacing = 0.1.sp,
                                            fontFamily = FontFamily.Default,
                                            color = bodyInk
                                        )
                                    }
                                    is ThoughtBlock.Code -> {
                                        Column(
                                            modifier = with(surfaceProvider) {
                                                Modifier
                                                    .fillMaxWidth()
                                                    .excludeMessageTuck()
                                                    .codeBlockSurface(
                                                        tokens = skinTokens,
                                                        shape = skinTokens.shapes.input,
                                                    )
                                                    .padding(horizontal = 10.dp, vertical = 8.dp)
                                            },
                                            verticalArrangement = Arrangement.spacedBy(4.dp)
                                        ) {
                                            if (block.language.isNotBlank()) {
                                                Text(
                                                    text = block.language,
                                                    fontSize = 10.sp,
                                                    fontFamily = FontFamily.Monospace,
                                                    color = inkSub
                                                )
                                            }
                                            Text(
                                                text = block.code,
                                                fontSize = 11.5.sp,
                                                lineHeight = 17.5.sp,
                                                fontFamily = FontFamily.Monospace,
                                                color = codeInk,
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .horizontalScroll(rememberScrollState())
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                if (showBottomCollapse) {
                    ThoughtsBottomCollapseMicroPill(
                        paper = false,
                        night = skinTokens.night,
                        inkMain = inkMain,
                        inkSub = inkSub,
                        dividerColor = dividerColor,
                        onCollapse = collapseThoughts
                    )
                }
            }
        }
    }
}

@Composable
internal fun ThoughtsBottomCollapseMicroPill(
    paper: Boolean,
    night: Boolean,
    inkMain: Color,
    inkSub: Color,
    dividerColor: Color,
    label: String = "",
    onCollapse: () -> Unit
) {
    val skinTokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val defaultPillLabel = stringResource(R.string.chat_thoughts_collapse_pill)
    val defaultCollapseDesc = stringResource(R.string.chat_thoughts_collapse_desc)
    val displayLabel = label.ifEmpty { defaultPillLabel }
    val collapseDesc = if (label.isEmpty()) defaultCollapseDesc else label
    val interaction = remember { MutableInteractionSource() }

    Column(modifier = Modifier.fillMaxWidth()) {
        HorizontalDivider(
            thickness = 0.5.dp,
            color = skinTokens.colors.divider.copy(alpha = 0.55f),
            modifier = Modifier.padding(horizontal = 14.dp)
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 2.dp, bottom = 5.dp),
            contentAlignment = Alignment.Center
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .semantics { contentDescription = collapseDesc }
                    .clickable(
                        interactionSource = interaction,
                        indication = null,
                        role = Role.Button,
                        onClick = onCollapse
                    )
                    .padding(horizontal = 24.dp, vertical = 5.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                    modifier = with(surfaceProvider) {
                        Modifier
                            .controlPillSurface(
                                tokens = skinTokens,
                                shape = skinTokens.shapes.chip,
                                active = false,
                                tint = skinTokens.colors.accent,
                            )
                            .indication(interaction, LocalIndication.current)
                            .padding(horizontal = 11.dp, vertical = 3.5.dp)
                    }
                ) {
                    Icon(
                        imageVector = Icons.Rounded.KeyboardArrowUp,
                        contentDescription = null,
                        tint = skinTokens.colors.inkSecondary,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = displayLabel,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        letterSpacing = 0.15.sp,
                        color = skinTokens.colors.inkPrimary,
                        maxLines = 1
                    )
                }
            }
        }
    }
}
