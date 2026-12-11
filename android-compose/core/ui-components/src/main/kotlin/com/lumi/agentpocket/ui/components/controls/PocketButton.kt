package com.lumi.agentpocket.ui.components.controls

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

public enum class PocketButtonTone {
    PRIMARY,
    SECONDARY,
    GHOST,
    DANGER,
}

@Immutable
public data class PocketButtonStyle(
    val contentColor: Color,
    val primaryFill: Color,
    val primaryBorder: Color,
    val surfaceTint: Color,
    val surfaceActive: Boolean,
)

public fun resolvePocketButtonStyle(
    tone: PocketButtonTone,
    tokens: UiSkinTokens,
    enabled: Boolean = true,
    accentOverride: Color? = null,
): PocketButtonStyle {
    val accent = accentOverride ?: tokens.colors.accent
    val disabledAlpha = 0.42f
    return when (tone) {
        PocketButtonTone.PRIMARY -> PocketButtonStyle(
            contentColor = if (enabled) tokens.colors.onAccent else tokens.colors.onAccent.copy(alpha = 0.72f),
            primaryFill = if (enabled) accent else accent.copy(alpha = 0.36f),
            primaryBorder = if (enabled) accent.copy(alpha = 0.65f) else Color.Transparent,
            surfaceTint = accent,
            surfaceActive = true,
        )
        PocketButtonTone.SECONDARY -> {
            val baseContent = accentOverride ?: tokens.colors.inkPrimary
            PocketButtonStyle(
                contentColor = if (enabled) baseContent else baseContent.copy(alpha = disabledAlpha),
                primaryFill = Color.Transparent,
                primaryBorder = Color.Transparent,
                surfaceTint = accent,
                surfaceActive = enabled && accentOverride != null,
            )
        }
        PocketButtonTone.GHOST -> {
            val baseContent = accentOverride ?: tokens.colors.inkSecondary
            PocketButtonStyle(
                contentColor = if (enabled) baseContent else baseContent.copy(alpha = disabledAlpha),
                primaryFill = Color.Transparent,
                primaryBorder = Color.Transparent,
                surfaceTint = accent,
                surfaceActive = false,
            )
        }
        PocketButtonTone.DANGER -> {
            val danger = tokens.colors.danger
            PocketButtonStyle(
                contentColor = if (enabled) danger else danger.copy(alpha = disabledAlpha),
                primaryFill = Color.Transparent,
                primaryBorder = Color.Transparent,
                surfaceTint = danger,
                surfaceActive = enabled,
            )
        }
    }
}

/**
 * Skin-native action button supporting [PocketButtonTone.PRIMARY], [PocketButtonTone.SECONDARY],
 * [PocketButtonTone.GHOST], and [PocketButtonTone.DANGER], backed by [LocalUiSurfaceProvider] and
 * [LocalUiSkinTokens].
 */
@Composable
public fun PocketButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tone: PocketButtonTone = PocketButtonTone.PRIMARY,
    enabled: Boolean = true,
    compact: Boolean = false,
    shape: Shape = LocalUiSkinTokens.current.shapes.chip,
    accentColor: Color? = null,
    leadingIcon: (@Composable (Color) -> Unit)? = null,
    trailingIcon: (@Composable (Color) -> Unit)? = null,
) {
    val tokens = LocalUiSkinTokens.current
    val provider = LocalUiSurfaceProvider.current
    val style = resolvePocketButtonStyle(
        tone = tone,
        tokens = tokens,
        enabled = enabled,
        accentOverride = accentColor,
    )
    val surfaceModifier = when (tone) {
        PocketButtonTone.PRIMARY -> Modifier
            .clip(shape)
            .background(style.primaryFill)
            .border(0.75.dp, style.primaryBorder, shape)
        PocketButtonTone.SECONDARY -> with(provider) {
            Modifier.controlPillSurface(
                tokens = tokens,
                shape = shape,
                active = style.surfaceActive,
                tint = style.surfaceTint,
            )
        }
        PocketButtonTone.GHOST -> Modifier.clip(shape)
        PocketButtonTone.DANGER -> with(provider) {
            Modifier.controlPillSurface(
                tokens = tokens,
                shape = shape,
                active = style.surfaceActive,
                tint = style.surfaceTint,
            )
        }
    }

    val minHeight = if (compact) 32.dp else 42.dp
    val hPad = if (compact) 12.dp else 16.dp
    val vPad = if (compact) 5.dp else 9.dp
    val fontSize = if (compact) 12.sp else 13.5.sp
    val weight = when (tone) {
        PocketButtonTone.PRIMARY, PocketButtonTone.DANGER -> FontWeight.SemiBold
        PocketButtonTone.SECONDARY -> if (accentColor != null) FontWeight.SemiBold else FontWeight.Medium
        PocketButtonTone.GHOST -> FontWeight.Medium
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        modifier = modifier
            .heightIn(min = minHeight)
            .then(surfaceModifier)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = hPad, vertical = vPad),
    ) {
        if (leadingIcon != null) {
            leadingIcon(style.contentColor)
        }
        Text(
            text = text,
            fontSize = fontSize,
            fontFamily = tokens.typography.bodyFont,
            fontWeight = weight,
            color = style.contentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (trailingIcon != null) {
            trailingIcon(style.contentColor)
        }
    }
}
