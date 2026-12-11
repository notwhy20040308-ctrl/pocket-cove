package com.lumi.agentpocket

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lumi.agentpocket.ui.contract.surface.UiSurfaceRole
import org.json.JSONObject
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

@Composable
internal fun HistoryEmptyOverlay(
    loadingHistory: Boolean,
    loadingHistoryHint: String,
    hasOlder: Boolean,
    nightMode: Boolean,
    onLoadOlder: () -> Unit,
    modifier: Modifier = Modifier,
    isSecondarySession: Boolean = false,
    sessionRunning: Boolean = false,
    liveProgressTitle: String = "",
    liveProgressDetail: String = "",
    onOpenSubagents: (() -> Unit)? = null
) {
    val skinTokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val tokens = rememberUiSkinTokens(night = nightMode, palette = LocalThemePalette.current)
    val showSubagentCard = isSecondarySession && !loadingHistory && !hasOlder
    val boxMod = modifier
        .padding(horizontal = if (showSubagentCard) 24.dp else 28.dp)
        .let { mod ->
            with(surfaceProvider) {
                if (showSubagentCard) {
                    mod.floatingOverlaySurface(tokens = skinTokens, tint = skinTokens.colors.accent, shape = skinTokens.shapes.card)
                } else {
                    mod.cardSurface(tokens = skinTokens)
                }
            }
        }
    Box(modifier = boxMod) {
        HistoryEmptyOverlayContent(
            showSubagentCard = showSubagentCard,
            tokens = tokens,
            nightMode = nightMode,
            loadingHistory = loadingHistory,
            loadingHistoryHint = loadingHistoryHint,
            hasOlder = hasOlder,
            sessionRunning = sessionRunning,
            liveProgressTitle = liveProgressTitle,
            liveProgressDetail = liveProgressDetail,
            onLoadOlder = onLoadOlder,
            onOpenSubagents = onOpenSubagents
        )
    }
}

@Composable
internal fun PaperBookmarkJumpTab(
    listState: androidx.compose.foundation.lazy.LazyListState,
    reversedTurns: List<PocketModels.TurnNode>,
    hasHiddenUpdates: Boolean,
    suppressBottomOffsetPill: Boolean = false,
    nightMode: Boolean,
    palette: String,
    bottomPadding: Dp,
    onOpenOutline: () -> Unit,
    onJumpPrevUser: (Int) -> Unit,
    onJumpLatest: () -> Unit,
    modifier: Modifier = Modifier,
    renderer: PlatformRenderer = GenericFallbackRenderer
) {
    val navState = rememberJumpPillNavigationState(listState, reversedTurns, hasHiddenUpdates, suppressBottomOffsetPill, renderer)
    val activeTokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val skinTokens = if (activeTokens.night == nightMode && activeTokens.palette == palette && !activeTokens.capabilities.floatingChrome) {
        activeTokens
    } else {
        remember(nightMode, palette) {
            BuiltInSkinsBootstrap.resolveTokens(skinId = "paper_journal", night = nightMode, palette = palette)
        }
    }
    val ink = skinTokens.colors.inkPrimary
    val noteEdge = if (nightMode) Color(0xFF745A3E) else Color(0xFFC5A675)
    val rule = skinTokens.colors.divider
    val inkMuted = skinTokens.colors.inkSecondary
    val marginAccent = skinTokens.colors.sealAccent

    JumpPillVisibilityContainer(visible = navState.showPill, bottomPadding = bottomPadding, modifier = modifier) {
        Box(
            modifier = Modifier
                .let { mod ->
                    with(surfaceProvider) {
                        mod.surfaceRole(
                            role = UiSurfaceRole.CARD,
                            tokens = skinTokens,
                            shape = RoundedCornerShape(8.dp),
                            tint = Color.Unspecified,
                            active = false,
                        )
                    }
                }
                .border(0.8.dp, noteEdge, RoundedCornerShape(8.dp))
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
            ) {
                JumpPrevTurnAction(
                    enabled = navState.prevUserRevIdx != null,
                    tint = ink,
                    disabledTint = inkMuted.copy(alpha = 0.42f),
                    onClick = { navState.prevUserRevIdx?.let(onJumpPrevUser) }
                )
                Box(modifier = Modifier.width(0.6.dp).height(13.dp).background(rule))
                JumpOutlineAction(ink, onOpenOutline)
                Box(modifier = Modifier.width(0.6.dp).height(13.dp).background(rule))
                JumpNextTurnAction(
                    enabled = navState.nextUserRevIdx != null,
                    tint = ink,
                    disabledTint = inkMuted.copy(alpha = 0.42f),
                    onClick = { navState.nextUserRevIdx?.let(onJumpPrevUser) }
                )
                Box(modifier = Modifier.width(0.6.dp).height(13.dp).background(rule))
                JumpLatestAction(
                    hasHiddenUpdates = hasHiddenUpdates,
                    tint = ink,
                    badgeColor = marginAccent,
                    onClick = onJumpLatest
                )
            }
        }
    }
}

@Composable
internal fun FloatingJumpPill(
    listState: androidx.compose.foundation.lazy.LazyListState,
    reversedTurns: List<PocketModels.TurnNode>,
    hasHiddenUpdates: Boolean,
    suppressBottomOffsetPill: Boolean = false,
    nightMode: Boolean,
    palette: String = LocalThemePalette.current,
    accent: Color,
    inkMain: Color,
    inkSub: Color,
    bottomPadding: Dp,
    onOpenOutline: () -> Unit,
    onJumpPrevUser: (Int) -> Unit,
    onJumpLatest: () -> Unit,
    modifier: Modifier = Modifier,
    renderer: PlatformRenderer = GenericFallbackRenderer
) {
    if (TRACE_GLASS) GlassProbe.hit("FloatingJumpPill")
    val navState = rememberJumpPillNavigationState(listState, reversedTurns, hasHiddenUpdates, suppressBottomOffsetPill, renderer)
    val jumpSpec = remember(nightMode, palette) {
        resolveFloatingJumpPillGlassSpec(night = nightMode, palette = palette)
    }

    val skinTokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    JumpPillVisibilityContainer(visible = navState.showPill, bottomPadding = bottomPadding, modifier = modifier) {
        Box(
            modifier = Modifier
                .let { mod ->
                    with(surfaceProvider) {
                        mod.floatingOverlaySurface(
                            tokens = skinTokens,
                            tint = accent,
                            shape = skinTokens.shapes.chip,
                        )
                    }
                }
                .glassTouchLumen(shape = skinTokens.shapes.chip, night = nightMode, accent = accent)
        ) {
            FloatingJumpPillActionRow(
                navState = navState,
                jumpSpec = jumpSpec,
                hasHiddenUpdates = hasHiddenUpdates,
                nightMode = nightMode,
                inkMain = inkMain,
                inkSub = inkSub,
                onOpenOutline = onOpenOutline,
                onJumpPrevUser = onJumpPrevUser,
                onJumpLatest = onJumpLatest
            )
        }
    }
}

internal data class FloatingJumpPillGlassSpec(
    val tier: GlassMaterialTier,
    val elevationDp: Float,
    val usesOpaquePanelCore: Boolean,
    val surfaceCore: Color,
    val horizontalPaddingDp: Float,
    val verticalPaddingDp: Float,
    val dividerWidthDp: Float,
    val dividerHeightDp: Float,
    val dividerAlpha: Float,
    val palette: String,
    val accentTint: Color,
)

internal data class AttachmentBubbleVisualSpec(
    val paper: Boolean,
    val glassTier: GlassMaterialTier?,
    val containerFill: Color,
    val borderColor: Color,
    val borderWidthDp: Float,
    val imageCornerRadiusDp: Float,
    val fileCornerRadiusDp: Float,
    val iconTint: Color,
    val accentTint: Color,
    val primaryInk: Color,
    val secondaryInk: Color,
    val loaderTrackColor: Color,
)

private fun Modifier.paperAttachmentContainer(spec: AttachmentBubbleVisualSpec, cornerRadius: Dp): Modifier {
    val shape = RoundedCornerShape(cornerRadius)
    return this.clip(shape).background(spec.containerFill).border(spec.borderWidthDp.dp, spec.borderColor, shape)
}

@Composable
private fun Modifier.liquidGlassAttachmentContainer(
    spec: AttachmentBubbleVisualSpec,
    nightMode: Boolean,
    palette: String,
    cornerRadius: Dp,
): Modifier {
    val skinTokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val shape = RoundedCornerShape(cornerRadius)
    return with(surfaceProvider) {
        this@liquidGlassAttachmentContainer
            .controlPillSurface(
                tokens = skinTokens,
                shape = shape,
                active = false,
                tint = spec.accentTint,
            )
            .clip(shape)
            .border(spec.borderWidthDp.dp, spec.borderColor, shape)
    }
}

@Composable
internal fun AttachmentBubbleItem(
    att: JSONObject,
    resources: ChatResources,
    onImageTap: (SharedAttachment) -> Unit,
    nightMode: Boolean = false,
    palette: String = LocalThemePalette.current,
    onAccentSurface: Boolean = false,
) {
    val editorialSurface = !LocalUiSkinTokens.current.capabilities.floatingChrome
    val spec = remember(editorialSurface, nightMode, palette, onAccentSurface) {
        resolveAttachmentBubbleVisualSpec(paper = editorialSurface, night = nightMode, palette = palette, onAccentSurface = onAccentSurface)
    }
    val meta = resolveAttachmentBubbleMeta(att)
    if (meta.kind == "image" && meta.thumbUrl.isNotEmpty()) {
        val thumbState = rememberAttachmentThumbnailState(thumbUrl = meta.thumbUrl, resources = resources)
        val imageContainer = if (editorialSurface) {
            Modifier.paperAttachmentContainer(spec, spec.imageCornerRadiusDp.dp)
        } else {
            Modifier.liquidGlassAttachmentContainer(spec, nightMode, palette, spec.imageCornerRadiusDp.dp)
        }
        Box(
            modifier = Modifier
                .size(width = 200.dp, height = 136.dp)
                .then(imageContainer)
                .semantics { contentDescription = meta.viewOriginalDesc }
                .clickable {
                    if (thumbState.failed) thumbState.retry()
                    if (meta.url.isNotEmpty()) onImageTap(SharedAttachment(meta.name, meta.url, meta.mediaType.ifBlank { "image/jpeg" }))
                },
            contentAlignment = Alignment.Center,
        ) {
            when {
                thumbState.bitmap != null -> Image(
                    bitmap = thumbState.bitmap.asImageBitmap(),
                    contentDescription = meta.viewOriginalNamedDesc,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
                thumbState.loading -> AttachmentImageLoadingPlaceholder(
                    spec = spec,
                    indicator = {
                        AttachmentSoftLoadingIndicator(tint = spec.iconTint, trackColor = spec.loaderTrackColor, modifier = Modifier.size(13.dp))
                    },
                )
                else -> AttachmentImageFailedPlaceholder(
                    name = meta.name,
                    spec = spec,
                    icon = { AttachmentImageFrameIcon(tint = spec.iconTint, accentTint = spec.accentTint, modifier = Modifier.size(24.dp)) },
                )
            }
        }
    } else {
        val fileContainer = if (editorialSurface) {
            Modifier.paperAttachmentContainer(spec, spec.fileCornerRadiusDp.dp)
        } else {
            Modifier.liquidGlassAttachmentContainer(spec, nightMode, palette, spec.fileCornerRadiusDp.dp)
        }
        AttachmentFileChipRow(
            meta = meta,
            spec = spec,
            containerModifier = fileContainer,
            onImageTap = onImageTap,
            icon = { AttachmentDocumentFoldIcon(tint = spec.iconTint, accentTint = spec.accentTint, modifier = Modifier.size(15.dp)) },
        )
    }
}
