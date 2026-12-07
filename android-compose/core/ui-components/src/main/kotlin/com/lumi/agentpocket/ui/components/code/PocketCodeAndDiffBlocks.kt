package com.lumi.agentpocket.ui.components.code

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.contract.plugin.LocalUiWidgetSlots
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

public enum class PocketDiffLineKind {
    CONTEXT,
    ADDED,
    REMOVED,
    HUNK,
    META,
}

/**
 * Pure formatting and layout math helpers for code, diff, and file-tree blocks.
 */
public object PocketCodeDiffMath {
    public const val MAX_TREE_DEPTH: Int = 8
    public const val TREE_INDENT_STEP_DP: Float = 14f

    public fun formatLineNumber(n: Int?, width: Int = 4): String {
        val clampedWidth = width.coerceAtLeast(1)
        if (n == null || n < 0) return " ".repeat(clampedWidth)
        return n.toString().padStart(clampedWidth, ' ')
    }

    public fun treeIndentDp(depth: Int): Float {
        val clampedDepth = depth.coerceIn(0, MAX_TREE_DEPTH)
        return clampedDepth * TREE_INDENT_STEP_DP
    }

    public fun prefixFor(kind: PocketDiffLineKind): String = when (kind) {
        PocketDiffLineKind.ADDED -> "+"
        PocketDiffLineKind.REMOVED -> "-"
        PocketDiffLineKind.CONTEXT -> " "
        PocketDiffLineKind.HUNK -> "@@"
        PocketDiffLineKind.META -> ""
    }
}

/**
 * Skin-driven code block container with optional [title], [language] tag,
 * [LocalUiWidgetSlots.codeBlockHeaderAccessory], [headerActions], and horizontally scrollable
 * selectable monospace body.
 */
@Composable
public fun PocketCodeBlock(
    code: String,
    language: String = "",
    title: String? = null,
    headerActions: (@Composable RowScope.() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalUiSkinTokens.current
    val provider = LocalUiSurfaceProvider.current
    val widgetSlots = LocalUiWidgetSlots.current
    val showHeader = !title.isNullOrBlank() ||
        language.isNotBlank() ||
        headerActions != null ||
        widgetSlots.codeBlockHeaderAccessory != null

    val cardMod = with(provider) {
        modifier
            .fillMaxWidth()
            .cardSurface(tokens = tokens, elevated = false)
    }

    Column(modifier = cardMod) {
        if (showHeader) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(tokens.colors.insetBg)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                when {
                    !title.isNullOrBlank() -> {
                        Text(
                            text = title,
                            fontSize = 12.sp,
                            fontFamily = tokens.typography.metaFont,
                            fontWeight = FontWeight.SemiBold,
                            color = tokens.colors.inkPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    language.isNotBlank() -> {
                        Text(
                            text = language,
                            fontSize = 11.5.sp,
                            fontFamily = tokens.typography.metaFont,
                            fontWeight = FontWeight.SemiBold,
                            color = tokens.colors.inkSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    else -> {
                        Spacer(Modifier.weight(1f))
                    }
                }
                if (!title.isNullOrBlank() && language.isNotBlank()) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .clip(tokens.shapes.badge)
                            .background(tokens.colors.badgeBacking)
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    ) {
                        Text(
                            text = language,
                            fontSize = 10.sp,
                            fontFamily = tokens.typography.metaFont,
                            fontWeight = FontWeight.Medium,
                            color = tokens.colors.inkSecondary,
                            maxLines = 1,
                        )
                    }
                }
                widgetSlots.codeBlockHeaderAccessory?.invoke(language, tokens)
                if (headerActions != null) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        content = headerActions,
                    )
                }
            }
            provider.ChromeDivider(tokens)
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            SelectionContainer {
                Text(
                    text = code,
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    fontFamily = FontFamily.Monospace,
                    color = tokens.colors.inkPrimary,
                    softWrap = false,
                )
            }
        }
    }
}

/**
 * Single diff line row colored strictly from [LocalUiSkinTokens.colors] (`live`, `danger`, `accent`).
 */
@Composable
public fun PocketDiffLineRow(
    kind: PocketDiffLineKind,
    text: String,
    oldLine: Int? = null,
    newLine: Int? = null,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalUiSkinTokens.current
    val tintAlpha = if (tokens.night) 0.16f else 0.10f
    val rowBg = when (kind) {
        PocketDiffLineKind.ADDED -> tokens.colors.live.copy(alpha = tintAlpha)
        PocketDiffLineKind.REMOVED -> tokens.colors.danger.copy(alpha = tintAlpha)
        PocketDiffLineKind.HUNK -> tokens.colors.accent.copy(alpha = if (tokens.night) 0.14f else 0.08f)
        PocketDiffLineKind.META -> tokens.colors.insetBg
        PocketDiffLineKind.CONTEXT -> Color.Transparent
    }
    val markerColor = when (kind) {
        PocketDiffLineKind.ADDED -> tokens.colors.live
        PocketDiffLineKind.REMOVED -> tokens.colors.danger
        PocketDiffLineKind.HUNK -> tokens.colors.accent
        PocketDiffLineKind.META -> tokens.colors.inkSecondary
        PocketDiffLineKind.CONTEXT -> tokens.colors.inkSecondary
    }
    val contentColor = when (kind) {
        PocketDiffLineKind.HUNK -> tokens.colors.accent
        PocketDiffLineKind.META -> tokens.colors.inkSecondary
        PocketDiffLineKind.ADDED,
        PocketDiffLineKind.REMOVED,
        PocketDiffLineKind.CONTEXT,
        -> tokens.colors.inkPrimary
    }
    val showLineNumbers = oldLine != null ||
        newLine != null ||
        kind == PocketDiffLineKind.CONTEXT ||
        kind == PocketDiffLineKind.ADDED ||
        kind == PocketDiffLineKind.REMOVED
    val prefix = PocketCodeDiffMath.prefixFor(kind)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(rowBg)
            .padding(horizontal = 8.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (showLineNumbers) {
            Text(
                text = PocketCodeDiffMath.formatLineNumber(oldLine),
                fontSize = 10.5.sp,
                fontFamily = FontFamily.Monospace,
                color = tokens.colors.inkSecondary.copy(alpha = 0.72f),
                softWrap = false,
                maxLines = 1,
            )
            Text(
                text = PocketCodeDiffMath.formatLineNumber(newLine),
                fontSize = 10.5.sp,
                fontFamily = FontFamily.Monospace,
                color = tokens.colors.inkSecondary.copy(alpha = 0.72f),
                softWrap = false,
                maxLines = 1,
            )
        }
        if (prefix.isNotEmpty()) {
            Text(
                text = prefix,
                fontSize = 11.5.sp,
                fontFamily = tokens.typography.metaFont,
                fontWeight = FontWeight.SemiBold,
                color = markerColor,
                softWrap = false,
                maxLines = 1,
            )
        }
        Text(
            text = text,
            fontSize = 11.5.sp,
            lineHeight = 16.sp,
            fontFamily = FontFamily.Monospace,
            color = contentColor,
            softWrap = false,
            modifier = Modifier.weight(1f),
        )
    }
}

/**
 * Skin-driven directory / file tree row ready for Repo Explorer and Diff Review file trees.
 */
@Composable
public fun PocketTreeRow(
    name: String,
    depth: Int,
    isDirectory: Boolean,
    expanded: Boolean = false,
    badge: String? = null,
    badgeTint: Color? = null,
    selected: Boolean = false,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalUiSkinTokens.current
    val indentDp = PocketCodeDiffMath.treeIndentDp(depth).dp
    val resolvedBadgeTint = badgeTint?.takeIf { it != Color.Unspecified } ?: tokens.colors.accent
    val rowBg = if (selected) {
        tokens.colors.accent.copy(alpha = if (tokens.night) 0.16f else 0.10f)
    } else {
        Color.Transparent
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 36.dp)
            .clip(tokens.shapes.input)
            .background(rowBg)
            .clickable(onClick = onClick)
            .padding(start = 10.dp + indentDp, end = 10.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (isDirectory) {
            Icon(
                imageVector = if (expanded) {
                    Icons.Rounded.KeyboardArrowDown
                } else {
                    Icons.AutoMirrored.Rounded.KeyboardArrowRight
                },
                contentDescription = null,
                tint = if (selected) tokens.colors.accent else tokens.colors.inkSecondary,
                modifier = Modifier.size(16.dp),
            )
        } else {
            Box(
                modifier = Modifier.size(16.dp),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(5.dp)
                        .clip(tokens.shapes.badge)
                        .background(if (selected) tokens.colors.accent else tokens.colors.divider),
                )
            }
        }
        Text(
            text = name,
            fontSize = 13.sp,
            fontFamily = if (isDirectory) tokens.typography.bodyFont else FontFamily.Monospace,
            fontWeight = if (selected || isDirectory) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) tokens.colors.accent else tokens.colors.inkPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (!badge.isNullOrBlank()) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .clip(tokens.shapes.badge)
                    .background(resolvedBadgeTint.copy(alpha = if (tokens.night) 0.18f else 0.12f))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            ) {
                Text(
                    text = badge,
                    fontSize = 10.sp,
                    fontFamily = tokens.typography.metaFont,
                    fontWeight = FontWeight.SemiBold,
                    color = resolvedBadgeTint,
                    maxLines = 1,
                )
            }
        }
    }
}
