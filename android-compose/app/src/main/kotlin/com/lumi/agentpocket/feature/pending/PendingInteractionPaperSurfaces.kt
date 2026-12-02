package com.lumi.agentpocket

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Pure Paper Journal surface primitives for pending interaction cards (ISS-222).
 *
 * Strictly isolated from Liquid Glass: zero backdrop sampling, zero GlassProbe hits,
 * zero implicit skin CompositionLocal lookups.
 */
@Composable
internal fun PaperPendingCardSurface(
    spec: PendingInteractionSurfaceSpec,
    modifier: Modifier = Modifier,
    emphasizedAccent: Color = spec.sealAccent,
    content: @Composable ColumnScope.() -> Unit
) {
    val corner = spec.cardCornerDp.dp
    Column(
        modifier = modifier
            .fillMaxWidth()
            .journalCard(
                night = spec.night,
                cornerRadius = corner,
                note = false,
                accentEdge = emphasizedAccent.copy(alpha = if (spec.night) 0.56f else 0.46f),
                stackedShadow = true
            )
            .drawBehind {
                // Archival top-left corner wax-seal ink accent bar
                val accentW = 3.dp.toPx()
                drawRect(
                    color = emphasizedAccent,
                    topLeft = Offset.Zero,
                    size = Size(accentW, size.height)
                )
            }
            .padding(start = 13.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
        content = content
    )
}

@Composable
internal fun PaperPendingOptionRowSurface(
    spec: PendingInteractionSurfaceSpec,
    selected: Boolean,
    enabled: Boolean,
    accentOverride: Color? = null,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit
) {
    val shape = RoundedCornerShape(spec.optionCornerDp.dp)
    val accent = accentOverride ?: spec.accent
    val bg = when {
        selected -> spec.optionSelectedFill
        else -> spec.optionFill
    }
    val edge = when {
        selected -> accent
        else -> spec.optionBorder
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(bg, shape)
            .journalPaperGrain(spec.night, if (selected) 0.50f else 0.38f)
            .drawBehind {
                if (selected) {
                    drawRect(
                        color = accent,
                        topLeft = Offset.Zero,
                        size = Size(3.dp.toPx(), size.height)
                    )
                }
            }
            .border(if (selected) 1.25.dp else 0.85.dp, edge, shape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(start = if (selected) 12.dp else 11.dp, end = 11.dp, top = 10.dp, bottom = 10.dp),
        content = content
    )
}

@Composable
internal fun PaperPendingInputSurface(
    spec: PendingInteractionSurfaceSpec,
    focused: Boolean,
    hasText: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit
) {
    val shape = RoundedCornerShape(spec.optionCornerDp.dp)
    val active = focused || hasText
    val bg = if (active) JournalPaper.card(spec.night) else spec.inputFill
    val borderColor = if (active) spec.inputFocusedBorder else JournalPaper.rule(spec.night)
    val ruleColor = if (active) spec.accent.copy(alpha = 0.50f) else JournalPaper.rule(spec.night).copy(alpha = 0.72f)
    Row(
        verticalAlignment = Alignment.Top,
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(bg, shape)
            .journalPaperGrain(spec.night, 0.30f)
            .border(if (active) 1.2.dp else 0.85.dp, borderColor, shape)
            .drawBehind {
                // Subtle manuscript notebook baseline rule inside the free-text box
                val y = size.height - 6.dp.toPx()
                if (y > 0f) {
                    drawLine(
                        color = ruleColor,
                        start = Offset(11.dp.toPx(), y),
                        end = Offset(size.width - 11.dp.toPx(), y),
                        strokeWidth = 0.7.dp.toPx()
                    )
                }
            }
            .padding(horizontal = 11.dp, vertical = 10.dp),
        content = content
    )
}

@Composable
internal fun PaperPendingDetailBox(
    spec: PendingInteractionSurfaceSpec,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    val shape = RoundedCornerShape(5.dp)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .journalInset(spec.night, quote = true)
            .border(0.75.dp, JournalPaper.rule(spec.night), shape)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        content = content
    )
}

@Composable
internal fun PaperPendingPrimaryButton(
    spec: PendingInteractionSurfaceSpec,
    label: String,
    enabled: Boolean,
    danger: Boolean,
    busy: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leading: (@Composable () -> Unit)? = null
) {
    val shape = RoundedCornerShape(spec.buttonCornerDp.dp)
    val activeFill = if (danger) JournalPaper.margin(spec.night) else spec.accent
    val fill = if (enabled || busy) activeFill else spec.disabledButtonFill
    val fg = if (enabled || busy) spec.primaryButtonContent else spec.disabledButtonContent
    val edge = if (enabled || busy) activeFill else JournalPaper.rule(spec.night)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = modifier
            .clip(shape)
            .background(fill, shape)
            .border(1.dp, edge, shape)
            .clickable(enabled = enabled && !busy, role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp)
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
internal fun PaperPendingChip(
    spec: PendingInteractionSurfaceSpec,
    selected: Boolean = false,
    accentOverride: Color? = null,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    horizontalPadding: Dp = 8.dp,
    verticalPadding: Dp = 4.dp,
    content: @Composable RowScope.() -> Unit
) {
    val shape = RoundedCornerShape(5.dp)
    val tint = accentOverride ?: spec.accent
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier
            .clip(shape)
            .journalStamp(night = spec.night, tint = tint, selected = selected, cornerRadius = 5.dp)
            .then(
                if (onClick != null) Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick)
                else Modifier
            )
            .padding(horizontal = horizontalPadding, vertical = verticalPadding),
        content = content
    )
}

@Composable
internal fun PaperPendingHomeBannerSurface(
    spec: PendingInteractionSurfaceSpec,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit
) {
    val seal = JournalPaper.margin(spec.night)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .journalCard(
                night = spec.night,
                cornerRadius = 7.dp,
                note = true,
                accentEdge = seal.copy(alpha = if (spec.night) 0.68f else 0.58f),
                stackedShadow = true
            )
            .drawBehind {
                drawRect(
                    color = seal,
                    topLeft = Offset.Zero,
                    size = Size(3.dp.toPx(), size.height)
                )
            }
            .clickable(role = Role.Button, onClick = onClick)
            .padding(start = 12.dp, end = 10.dp, top = 10.dp, bottom = 10.dp),
        content = content
    )
}

@Composable
internal fun PaperPendingModalSheet(
    night: Boolean,
    palette: String,
    onDismissRequest: () -> Unit,
    content: @Composable ColumnScope.() -> Unit
) {
    JournalBottomSheet(
        onDismissRequest = onDismissRequest,
        night = night,
        palette = palette,
        content = content
    )
}
