package com.lumi.agentpocket.ui.components.surfaces

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.contract.plugin.LocalUiWidgetSlots
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.surface.UiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

/**
 * Unified skin-driven dialog scaffold with optional [subtitle], [headerActions], and [footer]
 * slots. Delegates backdrop, pill chrome, and dividers strictly to [surfaceProvider] + [tokens],
 * and honors [LocalUiWidgetSlots.dialogHeaderAccessory] when installed by a skin or plugin.
 */
@Composable
public fun PocketDialogScaffold(
    title: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    headerActions: (@Composable RowScope.() -> Unit)? = null,
    footer: (@Composable RowScope.() -> Unit)? = null,
    tokens: UiSkinTokens = LocalUiSkinTokens.current,
    surfaceProvider: UiSurfaceProvider = LocalUiSurfaceProvider.current,
    content: @Composable ColumnScope.() -> Unit,
) {
    val widgetSlots = LocalUiWidgetSlots.current
    val surfaceMod = with(surfaceProvider) {
        modifier
            .fillMaxWidth()
            .dialogBackdropSurface(
                tokens = tokens,
                shape = tokens.shapes.dialog,
                hasWindowBlur = false,
            )
    }
    val closeButtonMod = with(surfaceProvider) {
        Modifier
            .size(32.dp)
            .clip(tokens.shapes.control)
            .controlPillSurface(
                tokens = tokens,
                shape = tokens.shapes.control,
                active = false,
                tint = tokens.colors.accent,
            )
            .clickable(onClick = onDismiss)
    }

    Column(modifier = surfaceMod) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            widgetSlots.dialogHeaderAccessory?.invoke(tokens)
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = title,
                    fontSize = 16.sp,
                    fontFamily = tokens.typography.titleFont,
                    fontWeight = FontWeight.SemiBold,
                    color = tokens.colors.inkPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        fontSize = 12.sp,
                        fontFamily = tokens.typography.metaFont,
                        color = tokens.colors.inkSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (headerActions != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    content = headerActions,
                )
            }
            Box(
                modifier = closeButtonMod,
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "Close",
                    tint = tokens.colors.inkPrimary,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
        surfaceProvider.ChromeDivider(tokens)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            content = content,
        )
        if (footer != null) {
            surfaceProvider.ChromeDivider(tokens)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                content = footer,
            )
        }
    }
}
