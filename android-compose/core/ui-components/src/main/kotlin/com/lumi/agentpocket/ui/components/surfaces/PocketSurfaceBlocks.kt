package com.lumi.agentpocket.ui.components.surfaces

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

/**
 * Skin-agnostic multi-slot card building block.
 * Supports optional [header], [leading], [trailing], [footer], and primary [content] slots so
 * feature screens and future plugins can assemble rich cards without duplicating skin painting.
 */
@Composable
public fun PocketCard(
    modifier: Modifier = Modifier,
    elevated: Boolean = false,
    accentEdge: Color? = null,
    contentPadding: PaddingValues = PaddingValues(12.dp),
    onClick: (() -> Unit)? = null,
    header: (@Composable RowScope.() -> Unit)? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    footer: (@Composable RowScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val tokens = LocalUiSkinTokens.current
    val provider = LocalUiSurfaceProvider.current
    val cardMod = with(provider) {
        modifier
            .cardSurface(tokens = tokens, elevated = elevated, accentEdge = accentEdge)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(contentPadding)
    }
    Column(modifier = cardMod) {
        if (header != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                content = header,
            )
            Spacer(Modifier.height(8.dp))
        }
        if (leading != null || trailing != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (leading != null) leading()
                Column(modifier = Modifier.weight(1f), content = content)
                if (trailing != null) trailing()
            }
        } else {
            content()
        }
        if (footer != null) {
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                content = footer,
            )
        }
    }
}

/**
 * Skin-agnostic grouped container building block (Settings groups, Hub sections, Inspector cards)
 * with optional [title], [headerTrailing], and [footer] extension slots.
 */
@Composable
public fun PocketGroupedSection(
    modifier: Modifier = Modifier,
    cornerDp: Dp = Dp.Unspecified,
    title: (@Composable RowScope.() -> Unit)? = null,
    headerTrailing: (@Composable RowScope.() -> Unit)? = null,
    footer: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val tokens = LocalUiSkinTokens.current
    val provider = LocalUiSurfaceProvider.current
    Column(modifier = modifier.fillMaxWidth()) {
        if (title != null || headerTrailing != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (title != null) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        content = title,
                    )
                }
                if (headerTrailing != null) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        content = headerTrailing,
                    )
                }
            }
        }
        val groupMod = with(provider) {
            Modifier
                .fillMaxWidth()
                .groupedContainerSurface(tokens = tokens, cornerDp = cornerDp)
        }
        Column(modifier = groupMod, content = content)
        if (footer != null) {
            Box(modifier = Modifier.padding(horizontal = 4.dp, vertical = 5.dp)) {
                footer()
            }
        }
    }
}

/**
 * Standard multi-slot interactive row with [leading], [title], [subtitle], [badge], and [trailing].
 */
@Composable
public fun PocketListRow(
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(horizontal = 14.dp, vertical = 11.dp),
    onClick: (() -> Unit)? = null,
    leading: (@Composable () -> Unit)? = null,
    badge: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    subtitle: (@Composable () -> Unit)? = null,
    title: @Composable () -> Unit,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(contentPadding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (leading != null) leading()
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(modifier = Modifier.weight(1f, fill = false)) { title() }
                if (badge != null) badge()
            }
            if (subtitle != null) subtitle()
        }
        if (trailing != null) trailing()
    }
}

/**
 * Unified skin-driven modal/panel scaffold with composable [headerLeading], [title], [subtitle],
 * [headerActions], [subHeader], [body], and [footer] extension slots.
 */
@Composable
public fun PocketSheetScaffold(
    modifier: Modifier = Modifier,
    hasWindowBlur: Boolean = false,
    showHeaderDivider: Boolean = false,
    headerLeading: (@Composable () -> Unit)? = null,
    subtitle: (@Composable () -> Unit)? = null,
    headerActions: (@Composable RowScope.() -> Unit)? = null,
    subHeader: (@Composable ColumnScope.() -> Unit)? = null,
    footer: (@Composable ColumnScope.() -> Unit)? = null,
    title: @Composable () -> Unit,
    body: @Composable ColumnScope.() -> Unit,
) {
    val tokens = LocalUiSkinTokens.current
    val provider = LocalUiSurfaceProvider.current
    val sheetShape = RoundedCornerShape(
        topStart = tokens.shapes.sheetTopCorner,
        topEnd = tokens.shapes.sheetTopCorner,
    )
    val surfaceMod = with(provider) {
        modifier
            .fillMaxWidth()
            .sheetBackdropSurface(
                tokens = tokens,
                shape = sheetShape,
                hasWindowBlur = hasWindowBlur,
            )
    }
    Column(modifier = surfaceMod) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (headerLeading != null) headerLeading()
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                title()
                if (subtitle != null) subtitle()
            }
            if (headerActions != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    content = headerActions,
                )
            }
        }
        if (subHeader != null) {
            Column(modifier = Modifier.fillMaxWidth(), content = subHeader)
        }
        if (showHeaderDivider) {
            provider.ChromeDivider(tokens)
        }
        Column(modifier = Modifier.fillMaxWidth(), content = body)
        if (footer != null) {
            provider.ChromeDivider(tokens)
            Column(modifier = Modifier.fillMaxWidth(), content = footer)
        }
    }
}
