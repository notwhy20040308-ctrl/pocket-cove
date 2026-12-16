package com.lumi.agentpocket

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class OfflineDemoAssetGalleryHost(
    val entries: List<OfflineDemoAssetMediaEntry>,
    val onOpenAsset: (String) -> Unit,
)

private val LocalOfflineDemoAssetGallery = compositionLocalOf<OfflineDemoAssetGalleryHost?> { null }

@Composable
internal fun PocketMarkdownImageCard(
    alt: String,
    target: String,
    nightMode: Boolean,
    modifier: Modifier = Modifier,
    embeddedInCarousel: Boolean = false,
) {
    val skinTokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val mediaHost = LocalMarkdownRichMedia.current
    val offlineAssetPath = remember(target) { resolveOfflineDemoAssetPath(target) }
    val ref = remember(mediaHost, target) { mediaHost?.resolve(target) }
    val displayCaption = remember(alt, ref, target) {
        alt.trim()
            .ifBlank { ref?.label?.trim().orEmpty() }
            .ifBlank {
                val clean = target.replace('\\', '/').trimEnd('/').substringAfterLast('/')
                clean.ifBlank { target }
            }
    }

    DisableSelection {
        if (offlineAssetPath != null) {
            PocketOfflineDemoAssetImageCard(
                assetPath = offlineAssetPath,
                caption = displayCaption,
                nightMode = nightMode,
                embeddedInCarousel = embeddedInCarousel,
                modifier = modifier,
            )
        } else if (mediaHost != null && ref != null) {
            PocketResolvedMarkdownImageCard(
                host = mediaHost,
                ref = ref,
                caption = displayCaption,
                nightMode = nightMode,
                embeddedInCarousel = embeddedInCarousel,
                modifier = modifier,
            )
        } else {
            val containerMod = if (embeddedInCarousel) {
                modifier.fillMaxWidth()
            } else {
                with(surfaceProvider) {
                    modifier
                        .fillMaxWidth()
                        .padding(vertical = 3.dp)
                        .codeBlockSurface(tokens = skinTokens, shape = skinTokens.shapes.card)
                }
            }
            Row(
                modifier = containerMod.padding(horizontal = 11.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Info,
                    contentDescription = null,
                    tint = skinTokens.colors.inkSecondary.copy(alpha = 0.72f),
                    modifier = Modifier.size(18.dp),
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = displayCaption,
                        fontSize = 12.5.sp,
                        lineHeight = 17.sp,
                        fontWeight = FontWeight.Medium,
                        color = skinTokens.colors.inkPrimary,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = stringResource(R.string.chat_markdown_image_unavailable),
                        fontSize = 11.sp,
                        lineHeight = 14.sp,
                        color = skinTokens.colors.inkSecondary.copy(alpha = 0.78f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun PocketResolvedMarkdownImageCard(
    host: MarkdownRichMediaHost,
    ref: PocketModels.RichMediaRef,
    caption: String,
    nightMode: Boolean,
    embeddedInCarousel: Boolean,
    modifier: Modifier = Modifier,
) {
    val skinTokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val accent = skinTokens.colors.accent
    val inkMain = skinTokens.colors.inkPrimary
    val inkSub = skinTokens.colors.inkSecondary
    val stableKey = remember(host.resources, host.sessionId, ref.revision, ref.thumbnailVariant) {
        listOf(host.resources, host.sessionId, ref.revision.ifBlank { ref.mediaId }, ref.thumbnailVariant)
    }

    var bmp by remember(stableKey) { mutableStateOf<Bitmap?>(host.resources.cachedRichMediaThumb(ref)) }
    var loading by remember(stableKey) { mutableStateOf(bmp == null) }
    var failed by remember(stableKey) { mutableStateOf(false) }
    var retryNonce by remember(stableKey) { mutableIntStateOf(0) }
    var captionExpanded by rememberSaveable(stableKey.toString()) { mutableStateOf(false) }
    var captionOverflowed by remember(caption) { mutableStateOf(false) }

    DisposableEffect(stableKey) {
        host.resources.pinRichMedia(ref, ref.thumbnailVariant)
        onDispose { host.resources.unpinRichMedia(ref, ref.thumbnailVariant) }
    }

    LaunchedEffect(stableKey, retryNonce, ref.mediaId, ref.expiresAtMs) {
        if (retryNonce == 0 && bmp != null) {
            loading = false
            failed = false
            return@LaunchedEffect
        }
        loading = true
        failed = false
        val (loaded, _) = host.resources.richMediaThumb(host.documentKey, ref)
        if (loaded != null) {
            bmp = loaded
            failed = false
        } else if (bmp == null) {
            failed = true
        }
        loading = false
    }

    val loadedRatio = bmp?.let { if (it.height > 0) it.width.toFloat() / it.height.toFloat() else null }
    val aspect = (ref.aspectRatio ?: loadedRatio ?: 1.6f).coerceIn(0.65f, 2.2f)
    val openDesc = stringResource(R.string.rich_media_view_hd_cd, caption)
    val retryDesc = stringResource(R.string.rich_media_retry_thumb_cd)
    val imageShape = skinTokens.shapes.card
    val placeholderBg = skinTokens.colors.insetBg

    val containerMod = if (embeddedInCarousel) {
        modifier.fillMaxWidth()
    } else {
        with(surfaceProvider) {
            modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp)
                .codeBlockSurface(tokens = skinTokens, shape = imageShape)
        }
    }

    Column(modifier = containerMod) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxWidth()
                .clip(imageShape)
                .background(placeholderBg)
                .aspectRatio(aspect)
                .heightIn(min = 124.dp, max = 320.dp)
                .semantics { contentDescription = openDesc }
                .clickable(role = Role.Button) {
                    if (failed && bmp == null) {
                        retryNonce++
                    } else {
                        host.onOpenLightbox(
                            OpenedRichMediaImage(
                                sessionId = host.sessionId,
                                messageId = host.documentKey,
                                ref = ref,
                                gallery = host.gallery.ifEmpty { listOf(ref) },
                                initialIndex = host.galleryIndexFor(ref),
                            )
                        )
                    }
                }
        ) {
            when {
                bmp != null -> {
                    Image(
                        bitmap = bmp!!.asImageBitmap(),
                        contentDescription = caption,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(8.dp)
                            .clip(skinTokens.shapes.chip)
                            .background(skinTokens.colors.scrimColor.copy(alpha = if (nightMode) 0.56f else 0.46f))
                            .padding(horizontal = 7.dp, vertical = 3.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Search,
                                contentDescription = null,
                                tint = skinTokens.colors.onAccent,
                                modifier = Modifier.size(12.dp),
                            )
                            Text(
                                text = stringResource(R.string.chat_markdown_image_tap_zoom),
                                fontSize = 10.sp,
                                lineHeight = 13.sp,
                                fontWeight = FontWeight.Medium,
                                color = skinTokens.colors.onAccent,
                                maxLines = 1,
                            )
                        }
                    }
                }
                loading -> {
                    CircularProgressIndicator(
                        color = accent.copy(alpha = 0.78f),
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(22.dp),
                    )
                }
                else -> {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(skinTokens.colors.cardBg)
                            .border(0.8.dp, skinTokens.colors.divider, CircleShape)
                            .semantics { contentDescription = retryDesc }
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = null,
                            tint = inkMain.copy(alpha = 0.80f),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }

        if (caption.isNotBlank()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        horizontal = if (embeddedInCarousel) 4.dp else 10.dp,
                        vertical = 7.dp,
                    ),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = caption,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    color = inkSub,
                    maxLines = if (captionExpanded) Int.MAX_VALUE else 3,
                    overflow = TextOverflow.Ellipsis,
                    onTextLayout = { layout ->
                        if (!captionExpanded) {
                            captionOverflowed = layout.hasVisualOverflow
                        }
                    },
                )
                if (captionOverflowed || captionExpanded) {
                    Text(
                        text = stringResource(
                            if (captionExpanded) R.string.chat_markdown_image_collapse_caption
                            else R.string.chat_markdown_image_expand_caption
                        ),
                        fontSize = 11.sp,
                        lineHeight = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = accent,
                        modifier = Modifier
                            .clip(skinTokens.shapes.chip)
                            .clickable(role = Role.Button) { captionExpanded = !captionExpanded }
                            .padding(vertical = 2.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun PocketOfflineDemoAssetImageCard(
    assetPath: String,
    caption: String,
    nightMode: Boolean,
    embeddedInCarousel: Boolean,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val skinTokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val galleryHost = LocalOfflineDemoAssetGallery.current
    val accent = skinTokens.colors.accent
    val inkSub = skinTokens.colors.inkSecondary

    var bmp by remember(assetPath) { mutableStateOf<Bitmap?>(OfflineDemoAssetBitmapCache.get(assetPath)) }
    var loading by remember(assetPath) { mutableStateOf(bmp == null) }
    var failed by remember(assetPath) { mutableStateOf(false) }
    var retryNonce by remember(assetPath) { mutableIntStateOf(0) }
    var captionExpanded by rememberSaveable("offline:$assetPath") { mutableStateOf(false) }
    var captionOverflowed by remember(caption) { mutableStateOf(false) }
    var standaloneLightbox by remember(assetPath) { mutableStateOf<OpenedRichMediaImage?>(null) }

    LaunchedEffect(assetPath, retryNonce) {
        if (retryNonce == 0 && bmp != null) {
            loading = false
            failed = false
            return@LaunchedEffect
        }
        loading = true
        failed = false
        val decoded = withContext(Dispatchers.IO) {
            decodeOfflineDemoAssetBitmap(context.applicationContext, assetPath)
        }
        if (decoded != null) {
            bmp = decoded
            failed = false
        } else if (bmp == null) {
            failed = true
        }
        loading = false
    }

    val loadedRatio = bmp?.let { if (it.height > 0) it.width.toFloat() / it.height.toFloat() else null }
    val aspect = (loadedRatio ?: (16f / 9f)).coerceIn(0.65f, 2.2f)
    val openDesc = stringResource(R.string.rich_media_view_hd_cd, caption)
    val retryDesc = stringResource(R.string.rich_media_retry_thumb_cd)
    val imageShape = skinTokens.shapes.card
    val placeholderBg = skinTokens.colors.insetBg

    val containerMod = if (embeddedInCarousel) {
        modifier.fillMaxWidth()
    } else {
        with(surfaceProvider) {
            modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp)
                .codeBlockSurface(tokens = skinTokens, shape = imageShape)
        }
    }

    Column(modifier = containerMod) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxWidth()
                .clip(imageShape)
                .background(placeholderBg)
                .aspectRatio(aspect)
                .heightIn(min = 124.dp, max = 320.dp)
                .semantics { contentDescription = openDesc }
                .clickable(role = Role.Button) {
                    if (failed && bmp == null) {
                        retryNonce++
                    } else if (galleryHost != null && galleryHost.entries.any { it.assetPath == assetPath }) {
                        galleryHost.onOpenAsset(assetPath)
                    } else {
                        val ref = buildOfflineDemoAssetMediaRef(
                            assetPath = assetPath,
                            label = caption,
                            aspectRatio = aspect,
                        )
                        standaloneLightbox = OpenedRichMediaImage(
                            sessionId = "fixture:demo:offline-media",
                            messageId = "offline-asset:$assetPath",
                            ref = ref,
                            gallery = listOf(ref),
                            initialIndex = 0,
                        )
                    }
                }
        ) {
            when {
                bmp != null -> {
                    Image(
                        bitmap = bmp!!.asImageBitmap(),
                        contentDescription = caption,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize(),
                    )
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(8.dp)
                            .clip(skinTokens.shapes.chip)
                            .background(skinTokens.colors.scrimColor.copy(alpha = if (nightMode) 0.56f else 0.46f))
                            .padding(horizontal = 7.dp, vertical = 3.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Search,
                                contentDescription = null,
                                tint = skinTokens.colors.onAccent,
                                modifier = Modifier.size(12.dp),
                            )
                            Text(
                                text = stringResource(R.string.chat_markdown_image_tap_zoom),
                                fontSize = 10.sp,
                                lineHeight = 13.sp,
                                fontWeight = FontWeight.Medium,
                                color = skinTokens.colors.onAccent,
                                maxLines = 1,
                            )
                        }
                    }
                }
                loading -> {
                    CircularProgressIndicator(
                        color = accent.copy(alpha = 0.78f),
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(22.dp),
                    )
                }
                else -> {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(skinTokens.colors.cardBg)
                            .border(0.8.dp, skinTokens.colors.divider, CircleShape)
                            .semantics { contentDescription = retryDesc }
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = null,
                            tint = skinTokens.colors.inkPrimary.copy(alpha = 0.80f),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }

        if (caption.isNotBlank()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        horizontal = if (embeddedInCarousel) 4.dp else 10.dp,
                        vertical = 7.dp,
                    ),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = caption,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    color = inkSub,
                    maxLines = if (captionExpanded) Int.MAX_VALUE else 3,
                    overflow = TextOverflow.Ellipsis,
                    onTextLayout = { layout ->
                        if (!captionExpanded) {
                            captionOverflowed = layout.hasVisualOverflow
                        }
                    },
                )
                if (captionOverflowed || captionExpanded) {
                    Text(
                        text = stringResource(
                            if (captionExpanded) R.string.chat_markdown_image_collapse_caption
                            else R.string.chat_markdown_image_expand_caption
                        ),
                        fontSize = 11.sp,
                        lineHeight = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = accent,
                        modifier = Modifier
                            .clip(skinTokens.shapes.chip)
                            .clickable(role = Role.Button) { captionExpanded = !captionExpanded }
                            .padding(vertical = 2.dp),
                    )
                }
            }
        }
    }

    val activeStandalone = standaloneLightbox
    if (activeStandalone != null) {
        val resources = remember(context, assetPath, activeStandalone.ref.mediaId) {
            OfflineDemoAssetChatResources(
                context = context,
                assetPathsByMediaId = mapOf(activeStandalone.ref.mediaId to assetPath),
            )
        }
        RichMediaLightboxDialog(
            item = activeStandalone,
            resources = resources,
            onDismiss = { standaloneLightbox = null },
        )
    }
}

@Composable
internal fun PocketMarkdownCarouselCard(
    slides: List<String>,
    nightMode: Boolean,
    accent: Color,
    onAccentSurface: Boolean,
    onOpenExternalLink: ((String) -> Unit)?,
    modifier: Modifier = Modifier,
) {
    if (slides.isEmpty()) return
    val context = LocalContext.current
    val skinTokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val inkMain = skinTokens.colors.inkPrimary
    val inkSub = skinTokens.colors.inkSecondary
    val pagerState = rememberPagerState(initialPage = 0, pageCount = { slides.size })
    val scope = rememberCoroutineScope()
    val currentPage = pagerState.currentPage.coerceIn(0, slides.lastIndex)
    val offlineAssets = remember(slides) { extractOfflineDemoCarouselAssets(slides) }
    var openedOfflineLightbox by remember(slides) { mutableStateOf<OpenedRichMediaImage?>(null) }
    val offlineGalleryHost = remember(offlineAssets) {
        if (offlineAssets.isEmpty()) {
            null
        } else {
            val refs = offlineAssets.map { it.ref }
            OfflineDemoAssetGalleryHost(
                entries = offlineAssets,
                onOpenAsset = { tappedAssetPath ->
                    val idx = offlineAssets.indexOfFirst { it.assetPath == tappedAssetPath }.coerceAtLeast(0)
                    openedOfflineLightbox = OpenedRichMediaImage(
                        sessionId = "fixture:demo:offline-carousel",
                        messageId = "offline-carousel:${slides.hashCode()}",
                        ref = refs[idx],
                        gallery = refs,
                        initialIndex = idx,
                    )
                },
            )
        }
    }

    DisableSelection {
        val cardMod = with(surfaceProvider) {
            modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp)
                .codeBlockSurface(tokens = skinTokens, shape = skinTokens.shapes.card)
        }
        Column(
            modifier = cardMod.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // Carousel header: slide counter + crisp prev/next stepper buttons
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(R.string.chat_markdown_carousel_counter, currentPage + 1, slides.size),
                    fontSize = 11.5.sp,
                    lineHeight = 15.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold,
                    color = inkSub,
                    maxLines = 1,
                )
                if (slides.size > 1) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        val canPrev = currentPage > 0
                        val canNext = currentPage < slides.lastIndex
                        CarouselStepButton(
                            enabled = canPrev,
                            contentDesc = stringResource(R.string.chat_markdown_carousel_prev_cd),
                            onClick = {
                                if (canPrev) {
                                    scope.launch { pagerState.animateScrollToPage(currentPage - 1) }
                                }
                            },
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
                                contentDescription = null,
                                tint = if (canPrev) inkMain else inkSub.copy(alpha = 0.35f),
                                modifier = Modifier.size(16.dp),
                            )
                        }
                        CarouselStepButton(
                            enabled = canNext,
                            contentDesc = stringResource(R.string.chat_markdown_carousel_next_cd),
                            onClick = {
                                if (canNext) {
                                    scope.launch { pagerState.animateScrollToPage(currentPage + 1) }
                                }
                            },
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                contentDescription = null,
                                tint = if (canNext) inkMain else inkSub.copy(alpha = 0.35f),
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            }

            // Swipeable slide pager
            CompositionLocalProvider(LocalOfflineDemoAssetGallery provides offlineGalleryHost) {
                HorizontalPager(
                    state = pagerState,
                    pageSpacing = 10.dp,
                    verticalAlignment = Alignment.Top,
                    modifier = Modifier.fillMaxWidth(),
                ) { pageIndex ->
                    val slideMd = slides[pageIndex]
                    val segments = remember(slideMd) { splitMarkdownParagraphImages(slideMd) }
                    val singleImage = segments.size == 1 && segments.first() is MarkdownParagraphSegment.Image
                    if (singleImage) {
                        val img = segments.first() as MarkdownParagraphSegment.Image
                        PocketMarkdownImageCard(
                            alt = img.alt,
                            target = img.target,
                            nightMode = nightMode,
                            embeddedInCarousel = true,
                        )
                    } else {
                        ChatMarkdown(
                            content = slideMd,
                            modifier = Modifier.fillMaxWidth(),
                            nightMode = nightMode,
                            accent = accent,
                            onAccentSurface = onAccentSurface,
                            stableKey = "carousel-slide:$pageIndex:${slideMd.hashCode()}",
                            isStreaming = false,
                            onOpenExternalLink = onOpenExternalLink,
                        )
                    }
                }
            }

            // Compact pagination dots (2..12 slides)
            if (slides.size in 2..12) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    for (idx in slides.indices) {
                        val active = idx == currentPage
                        Box(
                            modifier = Modifier
                                .height(5.dp)
                                .width(if (active) 14.dp else 5.dp)
                                .clip(CircleShape)
                                .background(
                                    if (active) skinTokens.colors.accent
                                    else inkSub.copy(alpha = 0.28f)
                                )
                                .clickable(role = Role.Button) {
                                    scope.launch { pagerState.animateScrollToPage(idx) }
                                }
                        )
                    }
                }
            }
        }
    }

    val activeOfflineLightbox = openedOfflineLightbox
    if (activeOfflineLightbox != null && offlineAssets.isNotEmpty()) {
        val offlineResources = remember(context, offlineAssets) {
            OfflineDemoAssetChatResources(
                context = context,
                assetPathsByMediaId = offlineAssets.associate { it.ref.mediaId to it.assetPath },
            )
        }
        RichMediaLightboxDialog(
            item = activeOfflineLightbox,
            resources = offlineResources,
            onDismiss = { openedOfflineLightbox = null },
        )
    }
}

@Composable
private fun CarouselStepButton(
    enabled: Boolean,
    contentDesc: String,
    onClick: () -> Unit,
    icon: @Composable () -> Unit,
) {
    val skinTokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val mod = with(surfaceProvider) {
        Modifier
            .size(26.dp)
            .controlPillSurface(
                tokens = skinTokens,
                shape = skinTokens.shapes.chip,
                active = false,
                tint = skinTokens.colors.accent,
            )
            .semantics { contentDescription = contentDesc }
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
    }
    Box(contentAlignment = Alignment.Center, modifier = mod) {
        icon()
    }
}

@Composable
internal fun PocketMarkdownAlertCard(
    alert: MarkdownAlertSpec,
    nightMode: Boolean,
    accent: Color,
    onAccentSurface: Boolean,
    onOpenExternalLink: ((String) -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val skinTokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val tone = when (alert.kind) {
        MarkdownAlertKind.NOTE -> skinTokens.colors.accent
        MarkdownAlertKind.TIP -> skinTokens.colors.live
        MarkdownAlertKind.IMPORTANT -> skinTokens.colors.sealAccent
        MarkdownAlertKind.WARNING -> skinTokens.colors.warn
        MarkdownAlertKind.CAUTION -> skinTokens.colors.danger
    }
    val labelRes = when (alert.kind) {
        MarkdownAlertKind.NOTE -> R.string.chat_markdown_alert_note
        MarkdownAlertKind.TIP -> R.string.chat_markdown_alert_tip
        MarkdownAlertKind.IMPORTANT -> R.string.chat_markdown_alert_important
        MarkdownAlertKind.WARNING -> R.string.chat_markdown_alert_warning
        MarkdownAlertKind.CAUTION -> R.string.chat_markdown_alert_caution
    }
    val icon = when (alert.kind) {
        MarkdownAlertKind.NOTE -> Icons.Rounded.Info
        MarkdownAlertKind.TIP -> Icons.Rounded.Star
        MarkdownAlertKind.IMPORTANT -> Icons.Rounded.Notifications
        MarkdownAlertKind.WARNING -> Icons.Rounded.Warning
        MarkdownAlertKind.CAUTION -> Icons.Rounded.Warning
    }

    val cardMod = with(surfaceProvider) {
        modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp)
            .codeBlockSurface(tokens = skinTokens, shape = skinTokens.shapes.card)
    }.drawBehind {
        val barW = 3.dp.toPx()
        val vInset = 5.dp.toPx()
        val barH = (size.height - vInset * 2f).coerceAtLeast(8.dp.toPx())
        drawRoundRect(
            color = tone,
            topLeft = Offset(4.dp.toPx(), (size.height - barH) * 0.5f),
            size = Size(barW, barH),
            cornerRadius = CornerRadius(barW * 0.5f, barW * 0.5f),
        )
    }

    Column(
        modifier = cardMod.padding(start = 13.dp, end = 10.dp, top = 7.dp, bottom = 7.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tone,
                modifier = Modifier.size(14.dp),
            )
            Text(
                text = stringResource(labelRes),
                fontSize = 11.5.sp,
                lineHeight = 15.sp,
                fontFamily = skinTokens.typography.titleFont,
                fontWeight = FontWeight.Bold,
                color = tone,
                maxLines = 1,
            )
        }
        if (alert.bodyMarkdown.isNotEmpty()) {
            CompositionLocalProvider(LocalContentColor provides skinTokens.colors.inkPrimary.copy(alpha = 0.90f)) {
                ChatMarkdown(
                    content = alert.bodyMarkdown,
                    modifier = Modifier.fillMaxWidth(),
                    nightMode = nightMode,
                    accent = accent,
                    onAccentSurface = onAccentSurface,
                    stableKey = "alert:${alert.kind.name}:${alert.bodyMarkdown.hashCode()}",
                    isStreaming = false,
                    onOpenExternalLink = onOpenExternalLink,
                )
            }
        }
    }
}
