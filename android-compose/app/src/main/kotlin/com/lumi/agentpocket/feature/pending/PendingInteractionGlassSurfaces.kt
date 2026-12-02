package com.lumi.agentpocket

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.capsule.ContinuousCapsule
import com.kyant.capsule.ContinuousRoundedRectangle

/**
 * Pure Liquid Glass surface primitives for pending interaction cards (ISS-222).
 *
 * Uses [GlassMaterialTier.FLOATING_GEM] (chat card), [GlassMaterialTier.CONTENT_CARD] (home banner),
 * and single-layer [GlassMaterialTier.INLAY_CONTROL] (horizontal option bars & opinion input) so
 * glass never stacks double blur layers. Strictly zero implicit skin CompositionLocal lookups.
 */
@Composable
internal fun GlassPendingCardSurface(
    spec: PendingInteractionSurfaceSpec,
    modifier: Modifier = Modifier,
    emphasizedAccent: Color = spec.accent,
    content: @Composable ColumnScope.() -> Unit
) {
    val shape = ContinuousRoundedRectangle(spec.cardCornerDp.dp)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .liquidGlassTier(
                tier = GlassMaterialTier.FLOATING_GEM,
                shape = shape,
                night = spec.night,
                palette = spec.palette,
                tint = emphasizedAccent,
                chromaticAberration = false,
                surfaceCore = spec.cardFill,
                elevation = if (spec.night) 8.dp else 7.dp
            )
            .composerTopSpecularRim(shape, spec.night, emphasizedAccent, emphasized = true)
            .padding(horizontal = 13.dp, vertical = 11.dp),
        content = content
    )
}

@Composable
internal fun GlassPendingOptionRowSurface(
    spec: PendingInteractionSurfaceSpec,
    selected: Boolean,
    enabled: Boolean,
    accentOverride: Color? = null,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit
) {
    val shape = ContinuousRoundedRectangle(spec.optionCornerDp.dp)
    val accent = accentOverride ?: spec.accent
    val fill = when {
        selected && accentOverride != null -> accent.copy(alpha = if (spec.night) 0.24f else 0.14f)
        selected -> spec.optionSelectedFill
        else -> spec.optionFill
    }
    val edge = when {
        selected -> accent.copy(alpha = if (spec.night) 0.80f else 0.72f)
        else -> spec.optionBorder
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .liquidGlassTier(
                tier = GlassMaterialTier.INLAY_CONTROL,
                shape = shape,
                night = spec.night,
                palette = spec.palette,
                active = selected,
                surfaceCore = fill
            )
            .border(if (selected) 1.25.dp else 0.75.dp, edge, shape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        content = content
    )
}

@Composable
internal fun GlassPendingInputSurface(
    spec: PendingInteractionSurfaceSpec,
    focused: Boolean,
    hasText: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit
) {
    val shape = ContinuousRoundedRectangle(spec.optionCornerDp.dp)
    val active = focused || hasText
    val fill = if (active) {
        spec.accent.copy(alpha = if (spec.night) 0.14f else 0.08f)
    } else {
        spec.inputFill
    }
    val borderColor = if (active) spec.inputFocusedBorder else spec.optionBorder
    Row(
        verticalAlignment = Alignment.Top,
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .liquidGlassTier(
                tier = GlassMaterialTier.INLAY_CONTROL,
                shape = shape,
                night = spec.night,
                palette = spec.palette,
                active = active,
                surfaceCore = fill
            )
            .border(if (active) 1.2.dp else 0.75.dp, borderColor, shape)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        content = content
    )
}

@Composable
internal fun GlassPendingDetailBox(
    spec: PendingInteractionSurfaceSpec,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    val shape = ContinuousRoundedRectangle(12.dp)
    val fill = if (spec.night) Color.Black.copy(alpha = 0.28f) else Color.White.copy(alpha = 0.46f)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(fill, shape)
            .border(0.7.dp, spec.optionBorder, shape)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        content = content
    )
}

@Composable
internal fun GlassPendingPrimaryButton(
    spec: PendingInteractionSurfaceSpec,
    label: String,
    enabled: Boolean,
    danger: Boolean,
    busy: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leading: (@Composable () -> Unit)? = null
) {
    val activeFill = if (danger) spec.danger else spec.primaryButtonFill
    val fill = if (enabled || busy) activeFill else spec.disabledButtonFill
    val fg = when {
        !(enabled || busy) -> spec.disabledButtonContent
        danger -> Color.White
        else -> spec.primaryButtonContent
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = modifier
            .clip(ContinuousCapsule)
            .background(fill, ContinuousCapsule)
            .then(
                if (enabled || busy) Modifier.composerSubtleTopRim(ContinuousCapsule, spec.night, activeFill, emphasized = true)
                else Modifier.border(0.7.dp, spec.optionBorder, ContinuousCapsule)
            )
            .clickable(enabled = enabled && !busy, role = Role.Button, onClick = onClick)
            .padding(horizontal = 15.dp, vertical = 8.dp)
    ) {
        if (leading != null) leading()
        Text(
            text = label,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.Bold,
            color = fg,
            maxLines = 1,
            softWrap = false
        )
    }
}

@Composable
internal fun GlassPendingChip(
    spec: PendingInteractionSurfaceSpec,
    selected: Boolean = false,
    accentOverride: Color? = null,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    horizontalPadding: Dp = 9.dp,
    verticalPadding: Dp = 4.dp,
    content: @Composable RowScope.() -> Unit
) {
    val tint = accentOverride ?: spec.accent
    val fill = when {
        selected -> tint.copy(alpha = if (spec.night) 0.24f else 0.14f)
        else -> spec.optionFill
    }
    val edge = if (selected) tint.copy(alpha = 0.65f) else spec.optionBorder
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier
            .clip(ContinuousCapsule)
            .liquidGlassTier(
                tier = GlassMaterialTier.INLAY_CONTROL,
                shape = ContinuousCapsule,
                night = spec.night,
                palette = spec.palette,
                active = selected,
                surfaceCore = fill
            )
            .border(0.75.dp, edge, ContinuousCapsule)
            .then(
                if (onClick != null) Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick)
                else Modifier
            )
            .padding(horizontal = horizontalPadding, vertical = verticalPadding),
        content = content
    )
}

@Composable
internal fun GlassPendingHomeBannerSurface(
    spec: PendingInteractionSurfaceSpec,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit
) {
    val shape = ContinuousRoundedRectangle(18.dp)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .liquidGlassTier(
                tier = GlassMaterialTier.CONTENT_CARD,
                shape = shape,
                night = spec.night,
                palette = spec.palette,
                tint = spec.accent
            )
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 13.dp, vertical = 10.dp),
        content = content
    )
}

@Composable
internal fun GlassPendingModalSheet(
    night: Boolean,
    palette: String,
    onDismissRequest: () -> Unit,
    content: @Composable ColumnScope.() -> Unit
) {
    StableGlassBottomSheet(
        onDismissRequest = onDismissRequest,
        night = night,
        palette = palette,
        cornerRadius = 26.dp,
        content = content
    )
}
