package com.lumi.agentpocket.ui.components.controls

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.PopupProperties
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

/**
 * Skin-native popup dropdown menu backed by [LocalUiSurfaceProvider.menuOverlaySurface] and
 * [LocalUiSkinTokens], stripping raw Material3 opaque container chrome.
 */
@Composable
public fun PocketDropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    offset: DpOffset = DpOffset(0.dp, 4.dp),
    minWidth: Dp = 180.dp,
    maxWidth: Dp = 280.dp,
    maxHeight: Dp = 360.dp,
    shape: Shape = LocalUiSkinTokens.current.shapes.card,
    properties: PopupProperties = PopupProperties(focusable = true),
    content: @Composable ColumnScope.() -> Unit,
) {
    val tokens = LocalUiSkinTokens.current
    val provider = LocalUiSurfaceProvider.current
    val menuTokens = remember(tokens) {
        val opaqueModal = tokens.colors.modalBg.copy(
            alpha = tokens.colors.modalBg.alpha.coerceAtLeast(0.96f),
        )
        tokens.copy(colors = tokens.colors.copy(modalBg = opaqueModal))
    }

    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        offset = offset,
        properties = properties,
        shape = RectangleShape,
        containerColor = Color.Transparent,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
        border = null,
    ) {
        CompositionLocalProvider(LocalContentColor provides menuTokens.colors.inkPrimary) {
            Box(modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp)) {
                val surfaceMod = with(provider) {
                    Modifier.menuOverlaySurface(tokens = menuTokens, shape = shape)
                }
                Column(
                    modifier = modifier
                        .widthIn(min = minWidth, max = maxWidth)
                        .heightIn(max = maxHeight)
                        .then(surfaceMod)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 6.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                    content = content,
                )
            }
        }
    }
}

/**
 * Skin-native menu item for [PocketDropdownMenu] with rounded press feedback and semantic tinting.
 */
@Composable
public fun PocketDropdownMenuItem(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    selected: Boolean = false,
    destructive: Boolean = false,
    startIndent: Dp = 0.dp,
    fontSizeSp: Float = 13f,
    fontWeight: FontWeight? = null,
    leadingIcon: (@Composable (Color) -> Unit)? = null,
    trailingIcon: (@Composable (Color) -> Unit)? = null,
) {
    val tokens = LocalUiSkinTokens.current
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val tint = when {
        destructive -> tokens.colors.danger
        selected -> tokens.colors.accent
        else -> tokens.colors.inkPrimary
    }.let { if (enabled) it else it.copy(alpha = 0.45f) }

    val highlightColor = when {
        pressed && enabled -> tokens.colors.softTint(
            tone = if (destructive) tokens.colors.danger else tokens.colors.accent,
            strong = false,
        )
        selected -> tokens.colors.softTint(tokens.colors.accent, strong = false)
        else -> Color.Transparent
    }
    val animatedBg by animateColorAsState(
        targetValue = highlightColor,
        animationSpec = tween(durationMillis = if (pressed) 55 else 140),
        label = "pocketDropdownItemBg",
    )

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 38.dp)
            .clip(tokens.shapes.input)
            .background(animatedBg)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = enabled,
                onClick = onClick,
            )
            .padding(start = 10.dp + startIndent, end = 10.dp, top = 7.dp, bottom = 7.dp),
    ) {
        if (leadingIcon != null) {
            leadingIcon(tint)
        }
        Text(
            text = text,
            fontSize = fontSizeSp.sp,
            fontFamily = tokens.typography.bodyFont,
            fontWeight = fontWeight ?: when {
                selected || destructive -> FontWeight.SemiBold
                else -> FontWeight.Normal
            },
            color = tint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (trailingIcon != null) {
            trailingIcon(tint)
        }
    }
}
