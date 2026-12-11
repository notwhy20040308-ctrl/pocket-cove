@file:JvmName("PocketSettingsSheetKt")
@file:JvmMultifileClass

package com.lumi.agentpocket

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.R
import com.lumi.agentpocket.ui.components.sheet.PocketSheetCloseButton
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.surface.UiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

@Composable
private fun rememberSettingsSurfaceProvider(
    skinId: String,
    editorialSurface: Boolean,
): UiSurfaceProvider {
    val activeProvider = LocalUiSurfaceProvider.current
    val activeTokens = LocalUiSkinTokens.current
    if (skinId.isNotEmpty()) {
        return if (activeProvider.skinId == skinId) {
            activeProvider
        } else {
            BuiltInSkinsBootstrap.resolveProvider(skinId)
        }
    }
    return when {
        editorialSurface == !activeTokens.capabilities.floatingChrome -> activeProvider
        editorialSurface -> BuiltInSkinsBootstrap.resolveProvider("paper_journal")
        else -> BuiltInSkinsBootstrap.resolveProvider("liquid_glass")
    }
}

@Composable
internal fun SettingsSheetBackdropShell(
    skinId: String = "",
    paper: Boolean,
    night: Boolean,
    palette: String,
) {
    val provider = rememberSettingsSurfaceProvider(skinId = skinId, editorialSurface = paper)
    val activeTokens = LocalUiSkinTokens.current
    val tokens = if (
        activeTokens.skinId == provider.skinId &&
        activeTokens.night == night &&
        activeTokens.palette == palette
    ) {
        activeTokens
    } else {
        remember(provider, night, palette) {
            provider.resolveTokens(night = night, palette = palette)
        }
    }
    val radius = tokens.shapes.sheetTopCorner
    val bottomRadius = SettingsSheetSpec.BOTTOM_CORNER_DP.dp
    val shape = RoundedCornerShape(
        topStart = radius,
        topEnd = radius,
        bottomStart = bottomRadius,
        bottomEnd = bottomRadius
    )
    val backdropMod = with(provider) {
        Modifier
            .fillMaxSize()
            .sheetBackdropSurface(
                tokens = tokens,
                shape = shape,
                hasWindowBlur = false,
            )
    }
    Box(modifier = backdropMod)
}

@Composable
internal fun SettingsSheetTopBar(
    destination: SettingsDestination,
    paper: Boolean,
    night: Boolean,
    accent: Color,
    ink: Color,
    edge: Color,
    pillIdleBg: Color,
    onBackPill: () -> Unit,
    onCloseAll: () -> Unit
) {
    val provider = LocalUiSurfaceProvider.current
    val activeTokens = LocalUiSkinTokens.current
    val tokens = if (activeTokens.skinId == provider.skinId && activeTokens.night == night) {
        activeTokens
    } else {
        remember(provider, night, activeTokens.palette) {
            provider.resolveTokens(night = night, palette = activeTokens.palette)
        }
    }
    val headerControlHeight = if (tokens.capabilities.floatingChrome) 32.dp else 30.dp
    val navEasing = FastOutSlowInEasing
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 18.dp, end = 18.dp, bottom = if (tokens.capabilities.floatingChrome) 10.dp else 8.dp)
    ) {
        AnimatedContent(
            targetState = destination,
            modifier = Modifier.weight(1f),
            transitionSpec = {
                val goingForward = targetState != SettingsDestination.Overview
                val goingBack = targetState == SettingsDestination.Overview &&
                    initialState != SettingsDestination.Overview
                when {
                    goingForward -> (
                        slideInHorizontally(tween(190, easing = navEasing)) { it / 6 } +
                            fadeIn(tween(190, easing = navEasing))
                        ).togetherWith(
                        slideOutHorizontally(tween(150, easing = navEasing)) { -it / 8 } +
                            fadeOut(tween(130, easing = navEasing))
                    )
                    goingBack -> (
                        slideInHorizontally(tween(190, easing = navEasing)) { -it / 6 } +
                            fadeIn(tween(190, easing = navEasing))
                        ).togetherWith(
                        slideOutHorizontally(tween(150, easing = navEasing)) { it / 8 } +
                            fadeOut(tween(130, easing = navEasing))
                    )
                    else -> fadeIn(tween(160)).togetherWith(fadeOut(tween(120)))
                }.using(SizeTransform(clip = false))
            },
            label = "settingsTopBar"
        ) { page ->
            if (page == SettingsDestination.Overview) {
                if (tokens.capabilities.showEditorialDoubleRules) {
                    Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                        Text(
                            text = "NOTEBOOK PREFERENCES",
                            fontSize = 9.5.sp,
                            fontFamily = tokens.typography.metaFont,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.2.sp,
                            color = accent
                        )
                        Text(
                            text = stringResource(R.string.settings_journal_title),
                            fontSize = 19.sp,
                            lineHeight = 24.sp,
                            letterSpacing = (-0.2).sp,
                            fontFamily = tokens.typography.titleFont,
                            fontWeight = FontWeight.Bold,
                            color = ink,
                            maxLines = 1
                        )
                    }
                } else {
                    Text(
                        text = stringResource(R.string.common_settings),
                        fontSize = 19.sp,
                        lineHeight = 24.sp,
                        letterSpacing = (-0.2).sp,
                        fontFamily = tokens.typography.titleFont,
                        fontWeight = FontWeight.Bold,
                        color = ink,
                        maxLines = 1
                    )
                }
            } else {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(9.dp),
                    modifier = Modifier.padding(end = 6.dp)
                ) {
                    SettingsBackPill(
                        height = headerControlHeight,
                        provider = provider,
                        tokens = tokens.copy(
                            colors = tokens.colors.copy(
                                inkPrimary = ink,
                                divider = edge,
                                pillIdleBg = pillIdleBg,
                            ),
                        ),
                        inkMain = ink,
                        onClick = onBackPill
                    )
                    Text(
                        text = stringResource(page.titleRes),
                        fontSize = 17.sp,
                        lineHeight = 22.sp,
                        letterSpacing = (-0.2).sp,
                        fontFamily = tokens.typography.titleFont,
                        fontWeight = FontWeight.Bold,
                        color = ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                }
            }
        }

        PocketSheetCloseButton(
            onClick = onCloseAll,
            contentDescription = stringResource(R.string.common_close_panel),
            tokens = tokens.copy(colors = tokens.colors.copy(inkPrimary = ink)),
            provider = provider,
        )
    }
}

@Composable
private fun SettingsBackPill(
    height: Dp,
    provider: UiSurfaceProvider,
    tokens: UiSkinTokens,
    inkMain: Color,
    onClick: () -> Unit
) {
    val backSettingsDesc = stringResource(R.string.settings_back_to_settings_desc)
    val pillModifier = with(provider) {
        Modifier
            .height(height)
            .controlPillSurface(
                tokens = tokens,
                shape = tokens.shapes.chip,
                active = false,
                tint = tokens.colors.accent,
            )
            .semantics { contentDescription = backSettingsDesc }
            .clickable(onClick = onClick)
            .padding(start = 6.dp, end = 10.dp)
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        modifier = pillModifier
    ) {
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
            contentDescription = null,
            tint = inkMain,
            modifier = Modifier.size(16.dp)
        )
        Text(
            text = stringResource(R.string.common_settings),
            fontSize = 12.sp,
            lineHeight = 15.sp,
            fontWeight = FontWeight.SemiBold,
            color = inkMain,
            maxLines = 1
        )
    }
}
