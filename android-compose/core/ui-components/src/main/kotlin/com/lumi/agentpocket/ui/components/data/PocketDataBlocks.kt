package com.lumi.agentpocket.ui.components.data

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.contract.plugin.LocalUiWidgetSlots
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiColorBudgetPolicy
import com.lumi.agentpocket.ui.contract.tokens.UiMetricTone

/**
 * Skin-agnostic section header with [title], optional [subtitle], and [trailing] action slot.
 */
@Composable
public fun PocketSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    val tokens = LocalUiSkinTokens.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                fontSize = 14.sp,
                fontFamily = tokens.typography.titleFont,
                fontWeight = FontWeight.SemiBold,
                color = tokens.colors.inkPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    fontSize = 11.5.sp,
                    fontFamily = tokens.typography.metaFont,
                    color = tokens.colors.inkSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (trailing != null) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                content = trailing,
            )
        }
    }
}

/**
 * Semantic KPI / metric tile backed by [LocalUiSurfaceProvider.cardSurface] and
 * [UiColorBudgetPolicy] (v3.1 B0). Metric values bind strictly to semantic [UiMetricTone]
 * roles instead of arbitrary tints so telemetry and recap sheets stay calm monochrome ink.
 */
@Composable
public fun PocketMetricTile(
    label: String,
    value: String,
    tone: UiMetricTone,
    delta: String? = null,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
) {
    val tokens = LocalUiSkinTokens.current
    val provider = LocalUiSurfaceProvider.current
    val valueColor = UiColorBudgetPolicy.resolveMetricColor(tone, tokens)
    val tileMod = with(provider) {
        modifier
            .cardSurface(
                tokens = tokens,
                elevated = false,
                accentEdge = null,
            )
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 12.dp, vertical = 10.dp)
    }

    Column(
        modifier = tileMod,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = label,
            fontSize = 11.sp,
            fontFamily = tokens.typography.metaFont,
            fontWeight = FontWeight.Medium,
            color = tokens.colors.inkSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = value,
            fontSize = 20.sp,
            fontFamily = tokens.typography.titleFont,
            fontWeight = FontWeight.SemiBold,
            color = valueColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (!delta.isNullOrBlank()) {
            Text(
                text = delta,
                fontSize = 11.sp,
                fontFamily = tokens.typography.metaFont,
                fontWeight = FontWeight.Medium,
                color = tokens.colors.inkSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Legacy arbitrary-accent metric tile kept only while Phase 2 migrates callers to [UiMetricTone].
 */
@Deprecated(
    message = "Use semantic PocketMetricTile(label, value, tone = UiMetricTone.NEUTRAL_PRIMARY) instead of arbitrary accent color.",
)
@Composable
public fun PocketMetricTile(
    label: String,
    value: String,
    delta: String? = null,
    accent: Color? = null,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
) {
    val tokens = LocalUiSkinTokens.current
    val provider = LocalUiSurfaceProvider.current
    val resolvedAccent = accent?.takeIf { it != Color.Unspecified }
    val tileMod = with(provider) {
        modifier
            .cardSurface(
                tokens = tokens,
                elevated = false,
                accentEdge = resolvedAccent,
            )
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 12.dp, vertical = 10.dp)
    }

    Column(
        modifier = tileMod,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = label,
            fontSize = 11.sp,
            fontFamily = tokens.typography.metaFont,
            fontWeight = FontWeight.Medium,
            color = tokens.colors.inkSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = value,
            fontSize = 20.sp,
            fontFamily = tokens.typography.titleFont,
            fontWeight = FontWeight.SemiBold,
            color = resolvedAccent ?: tokens.colors.inkPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (!delta.isNullOrBlank()) {
            Text(
                text = delta,
                fontSize = 11.sp,
                fontFamily = tokens.typography.metaFont,
                fontWeight = FontWeight.Medium,
                color = resolvedAccent ?: tokens.colors.inkSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Key-value metadata row supporting optional [valueColor], [monospaceValue], and [trailing] slot.
 */
@Composable
public fun PocketKeyValueRow(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    valueColor: Color? = null,
    monospaceValue: Boolean = false,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    val tokens = LocalUiSkinTokens.current
    val resolvedValueColor = valueColor?.takeIf { it != Color.Unspecified } ?: tokens.colors.inkPrimary
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontFamily = tokens.typography.metaFont,
            color = tokens.colors.inkSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(0.42f, fill = false),
        )
        Text(
            text = value,
            fontSize = 12.5.sp,
            fontFamily = if (monospaceValue) FontFamily.Monospace else tokens.typography.bodyFont,
            fontWeight = FontWeight.Medium,
            color = resolvedValueColor,
            textAlign = TextAlign.End,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (trailing != null) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                content = trailing,
            )
        }
    }
}

/**
 * Centered empty-state placeholder. Uses [icon] when supplied, otherwise falls back to
 * [LocalUiWidgetSlots.emptyStateIllustration] if provided by the active skin or plugin.
 */
@Composable
public fun PocketEmptyState(
    title: String,
    modifier: Modifier = Modifier,
    message: String? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    icon: (@Composable () -> Unit)? = null,
) {
    val tokens = LocalUiSkinTokens.current
    val provider = LocalUiSurfaceProvider.current
    val widgetSlots = LocalUiWidgetSlots.current

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (icon != null) {
            icon()
        } else {
            widgetSlots.emptyStateIllustration?.invoke(tokens)
        }
        Text(
            text = title,
            fontSize = 15.sp,
            fontFamily = tokens.typography.titleFont,
            fontWeight = FontWeight.SemiBold,
            color = tokens.colors.inkPrimary,
            textAlign = TextAlign.Center,
        )
        if (!message.isNullOrBlank()) {
            Text(
                text = message,
                fontSize = 12.5.sp,
                fontFamily = tokens.typography.bodyFont,
                color = tokens.colors.inkSecondary,
                textAlign = TextAlign.Center,
            )
        }
        if (!actionLabel.isNullOrBlank() && onAction != null) {
            Spacer(Modifier.height(4.dp))
            val actionMod = with(provider) {
                Modifier
                    .clip(tokens.shapes.chip)
                    .controlPillSurface(
                        tokens = tokens,
                        shape = tokens.shapes.chip,
                        active = true,
                        tint = tokens.colors.accent,
                    )
                    .clickable(onClick = onAction)
                    .padding(horizontal = 16.dp, vertical = 8.dp)
            }
            Box(
                modifier = actionMod,
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = actionLabel,
                    fontSize = 12.5.sp,
                    fontFamily = tokens.typography.metaFont,
                    fontWeight = FontWeight.SemiBold,
                    color = tokens.colors.accent,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
