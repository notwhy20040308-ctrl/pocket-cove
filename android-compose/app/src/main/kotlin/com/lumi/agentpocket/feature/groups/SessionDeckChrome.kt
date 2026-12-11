package com.lumi.agentpocket

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.components.sheet.PocketSheetCloseButton
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

internal data class DeckChromeTokens(
    val trackShape: Shape,
    val stamp: Color,
    val liveDotColor: Color,
    val liveInkColor: Color,
    val dividerThickness: Dp,
    val dividerColor: Color,
)

/** Crisp 4-point editorial sparkle icon drawn with Canvas (avoids material-icons-extended dependency). */
@Composable
internal fun DeckSparkleIcon(tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val cx = size.width * 0.5f
        val cy = size.height * 0.5f
        val r = minOf(size.width, size.height) * 0.48f
        val inner = r * 0.24f
        val path = Path().apply {
            moveTo(cx, cy - r)
            quadraticTo(cx + inner * 0.4f, cy - inner * 0.4f, cx + r, cy)
            quadraticTo(cx + inner * 0.4f, cy + inner * 0.4f, cx, cy + r)
            quadraticTo(cx - inner * 0.4f, cy + inner * 0.4f, cx - r, cy)
            quadraticTo(cx - inner * 0.4f, cy - inner * 0.4f, cx, cy - r)
            close()
        }
        drawPath(path, color = tint)
    }
}

/** Crisp 4-corner fullscreen expand icon drawn with Canvas (Paper-safe & zero extra icon dep). */
@Composable
internal fun DeckExpandIcon(tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val sw = 1.4.dp.toPx()
        val w = size.width
        val h = size.height
        val pad = w * 0.14f
        val arm = w * 0.24f
        val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val path = Path().apply {
            // Top-left corner
            moveTo(pad, pad + arm); lineTo(pad, pad); lineTo(pad + arm, pad)
            // Top-right corner
            moveTo(w - pad - arm, pad); lineTo(w - pad, pad); lineTo(w - pad, pad + arm)
            // Bottom-right corner
            moveTo(w - pad, h - pad - arm); lineTo(w - pad, h - pad); lineTo(w - pad - arm, h - pad)
            // Bottom-left corner
            moveTo(pad + arm, h - pad); lineTo(pad, h - pad); lineTo(pad, h - pad - arm)
        }
        drawPath(path, color = tint, style = stroke)
    }
}

@Composable
private fun Modifier.deckPillSurface(
    skinTokens: UiSkinTokens,
    tint: Color,
    floatingFallbackBg: Color,
): Modifier {
    val surfaceProvider = LocalUiSurfaceProvider.current
    return if (skinTokens.capabilities.floatingChrome) {
        this.background(floatingFallbackBg)
    } else {
        with(surfaceProvider) {
            this@deckPillSurface.chipSurface(
                tokens = skinTokens,
                tint = tint,
                selected = false,
            )
        }
    }
}

@Composable
internal fun SessionDeckCardHeader(
    groupCount: Int,
    totalRunningCount: Int,
    partial: Boolean,
    night: Boolean,
    tokens: UiSkinTokens,
    colors: HomeSessionsTabBarColors,
    chrome: DeckChromeTokens,
    onExpandFullscreen: () -> Unit,
    onCreateGroup: () -> Unit,
    onOrganize: () -> Unit,
) {
    val skinTokens = tokens
    val floatingChrome = skinTokens.capabilities.floatingChrome
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = if (floatingChrome) 12.dp else 10.dp)
            .padding(bottom = 8.dp)
            .height(31.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.padding(start = 2.dp)
        ) {
            Text(
                text = "${stringResource(R.string.deck_groups)} · $groupCount",
                fontSize = 13.sp,
                fontFamily = skinTokens.typography.titleFont,
                fontWeight = FontWeight.Bold,
                color = tokens.colors.inkPrimary,
                style = TabularNumStyle,
                maxLines = 1,
                softWrap = false
            )
            if (totalRunningCount > 0) {
                Box(Modifier.size(5.5.dp).clip(CircleShape).background(chrome.liveDotColor))
                Text(
                    text = "$totalRunningCount",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = chrome.liveInkColor,
                    style = TabularNumStyle,
                    maxLines = 1,
                    softWrap = false
                )
            }
            if (partial) {
                Text(
                    text = "· ${stringResource(R.string.groups_partial)}",
                    fontSize = 10.sp,
                    color = tokens.colors.inkSecondary.copy(alpha = 0.72f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        Spacer(Modifier.weight(1f))

        val expandDesc = stringResource(R.string.deck_fullscreen_expand)
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(28.dp)
                .clip(chrome.trackShape)
                .deckPillSurface(
                    skinTokens = skinTokens,
                    tint = chrome.stamp,
                    floatingFallbackBg = colors.allButtonBg,
                )
                .clickable(role = Role.Button, onClick = onExpandFullscreen)
                .semantics { contentDescription = expandDesc }
        ) {
            DeckExpandIcon(
                tint = if (floatingChrome) colors.allButtonInk else chrome.stamp,
                modifier = Modifier.size(13.5.dp)
            )
        }

        DeckActionButtons(
            night = night,
            tokens = tokens,
            colors = colors,
            chrome = chrome,
            compact = true,
            onCreateGroup = onCreateGroup,
            onOrganize = onOrganize,
        )
    }
}

@Composable
private fun DeckActionButtons(
    night: Boolean,
    tokens: UiSkinTokens,
    colors: HomeSessionsTabBarColors,
    chrome: DeckChromeTokens,
    compact: Boolean,
    onCreateGroup: () -> Unit,
    onOrganize: () -> Unit,
) {
    val skinTokens = tokens
    val floatingChrome = skinTokens.capabilities.floatingChrome
    val buttonSize = if (compact) 28.dp else 30.dp
    val createDesc = stringResource(R.string.deck_new_group)
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(buttonSize)
            .clip(chrome.trackShape)
            .deckPillSurface(
                skinTokens = skinTokens,
                tint = chrome.stamp,
                floatingFallbackBg = colors.allButtonBg,
            )
            .clickable(role = Role.Button, onClick = onCreateGroup)
            .semantics { contentDescription = createDesc }
    ) {
        Icon(
            imageVector = Icons.Rounded.Add,
            contentDescription = null,
            tint = if (floatingChrome) colors.allButtonInk else chrome.stamp,
            modifier = Modifier.size(if (compact) 14.5.dp else 15.dp)
        )
    }

    val organizeDesc = stringResource(R.string.groups_smart)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier
            .height(buttonSize)
            .clip(chrome.trackShape)
            .deckPillSurface(
                skinTokens = skinTokens,
                tint = chrome.stamp,
                floatingFallbackBg = colors.allButtonBg,
            )
            .clickable(role = Role.Button, onClick = onOrganize)
            .semantics { contentDescription = organizeDesc }
            .padding(horizontal = if (compact) 8.5.dp else 9.dp)
    ) {
        DeckSparkleIcon(tint = chrome.stamp, modifier = Modifier.size(if (compact) 12.dp else 12.5.dp))
        Text(
            text = organizeDesc,
            fontSize = if (compact) 11.sp else 11.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = chrome.stamp,
            maxLines = 1,
            softWrap = false
        )
    }
}

@Composable
internal fun SessionDeckCardFooter(
    observedCount: Int,
    night: Boolean,
    tokens: UiSkinTokens,
    colors: HomeSessionsTabBarColors,
    chrome: DeckChromeTokens,
    onSwitchToSessions: () -> Unit,
    onShowMore: () -> Unit,
) {
    val skinTokens = tokens
    val floatingChrome = skinTokens.capabilities.floatingChrome
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = if (floatingChrome) 12.dp else 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        val sessionsLabel = stringResource(R.string.deck_all_sessions)
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .height(28.dp)
                .clip(chrome.trackShape)
                .deckPillSurface(
                    skinTokens = skinTokens,
                    tint = chrome.stamp,
                    floatingFallbackBg = colors.allButtonBg,
                )
                .clickable(role = Role.Tab, onClick = onSwitchToSessions)
                .semantics { contentDescription = sessionsLabel }
                .padding(horizontal = 10.dp)
        ) {
            Text(
                text = sessionsLabel,
                fontSize = if (floatingChrome) 11.sp else 10.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = chrome.stamp,
                maxLines = 1,
                softWrap = false
            )
        }
        val viewAllDesc = stringResource(R.string.home_cd_view_all_sessions)
        val allBtnLabel = if (observedCount > 0) {
            stringResource(R.string.home_sessions_all_count, observedCount)
        } else {
            stringResource(R.string.home_sessions_all)
        }
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .height(28.dp)
                .clip(chrome.trackShape)
                .deckPillSurface(
                    skinTokens = skinTokens,
                    tint = chrome.stamp,
                    floatingFallbackBg = colors.allButtonBg,
                )
                .clickable(onClick = onShowMore)
                .semantics { contentDescription = viewAllDesc }
                .padding(horizontal = 10.dp)
        ) {
            Text(
                text = allBtnLabel,
                fontSize = if (floatingChrome) 11.sp else 10.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.allButtonInk,
                style = TabularNumStyle,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
internal fun SessionDeckFullscreenSheet(
    snapshot: DeckSnapshot,
    directory: GroupDirectory,
    deck: DeckActions,
    night: Boolean,
    palette: String,
    tokens: UiSkinTokens,
    colors: HomeSessionsTabBarColors,
    chrome: DeckChromeTokens,
    fastScrollDesc: String,
    aiDrawerOpen: Boolean,
    onToggleAiDrawer: () -> Unit,
    inboxOpen: Boolean,
    onToggleInbox: () -> Unit,
    showAllInbox: Boolean,
    onToggleShowAllInbox: () -> Unit,
    onDismiss: () -> Unit,
    open: (SessionProjection) -> Unit,
    archiveSession: (SessionProjection) -> Unit,
) {
    val skinTokens = tokens
    val surfaceProvider = LocalUiSurfaceProvider.current
    val fullScrollState = rememberScrollState()
    AdaptiveThemeBottomSheet(
        onDismissRequest = onDismiss,
        night = night,
        palette = palette,
        glassPreset = GlassSheetPreset.DENSE_READER
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.92f)
                .padding(top = 6.dp, bottom = 10.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                Text(
                    text = "${stringResource(R.string.deck_groups)} · ${directory.groups.size}",
                    fontSize = 16.sp,
                    fontFamily = skinTokens.typography.titleFont,
                    fontWeight = FontWeight.Bold,
                    color = tokens.colors.inkPrimary,
                    style = TabularNumStyle
                )
                if (snapshot.totalRunningCount > 0) {
                    Box(Modifier.size(6.dp).clip(CircleShape).background(chrome.liveDotColor))
                    Text(
                        text = "${snapshot.totalRunningCount}",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = chrome.liveInkColor,
                        style = TabularNumStyle
                    )
                }
                Spacer(Modifier.weight(1f))
                DeckActionButtons(
                    night = night,
                    tokens = tokens,
                    colors = colors,
                    chrome = chrome,
                    compact = false,
                    onCreateGroup = {
                        onDismiss()
                        deck.createGroup()
                    },
                    onOrganize = {
                        onDismiss()
                        deck.organize()
                    },
                )
                PocketSheetCloseButton(
                    onClick = onDismiss,
                    contentDescription = stringResource(R.string.common_close_panel),
                    tokens = skinTokens,
                    provider = surfaceProvider,
                )
            }
            HorizontalDivider(thickness = chrome.dividerThickness, color = chrome.dividerColor)
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                val fullCanScroll by remember(fullScrollState) { derivedStateOf { fullScrollState.maxValue > 0 } }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(fullScrollState)
                        .padding(horizontal = 4.dp)
                        .padding(end = if (fullCanScroll) 14.dp else 0.dp, bottom = 18.dp)
                ) {
                    GroupsDeckBodyItems(
                        snapshot = snapshot,
                        directory = directory,
                        deck = deck,
                        night = night,
                        palette = palette,
                        tokens = tokens,
                        colors = colors,
                        chrome = chrome,
                        aiDrawerOpen = aiDrawerOpen,
                        onToggleAiDrawer = onToggleAiDrawer,
                        inboxOpen = inboxOpen,
                        onToggleInbox = onToggleInbox,
                        showAllInbox = showAllInbox,
                        onToggleShowAllInbox = onToggleShowAllInbox,
                        defaultExpandRunning = true,
                        open = { row ->
                            onDismiss()
                            open(row)
                        },
                        archiveSession = archiveSession
                    )
                }
                ScrollStateFastScroller(
                    scrollState = fullScrollState,
                    description = fastScrollDesc,
                    paper = !skinTokens.capabilities.floatingChrome,
                    night = night,
                    secondary = tokens.colors.inkSecondary,
                    accent = tokens.colors.accent,
                    modifier = Modifier.matchParentSize()
                )
            }
        }
    }
}
