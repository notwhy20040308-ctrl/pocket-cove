package com.lumi.agentpocket

import android.webkit.WebResourceResponse
import android.webkit.WebView
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.components.controls.PocketButton
import com.lumi.agentpocket.ui.components.controls.PocketButtonTone
import com.lumi.agentpocket.ui.components.controls.PocketSurface
import com.lumi.agentpocket.ui.contract.surface.UiSurfaceRole
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import java.io.File
import java.io.FileInputStream
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

internal fun composeColorToRgbHex(color: Color): String {
    val rgb = color.toArgb() and 0x00FFFFFF
    return String.format(Locale.US, "#%06x", rgb)
}

private const val SYNC_HTML_PREPARE_THRESHOLD_CHARS = 32 * 1024

private fun readFileHeaderBytes(file: File, maxBytes: Int = 16): ByteArray = runCatching {
    FileInputStream(file).use { input ->
        val buf = ByteArray(maxBytes)
        val count = input.read(buf)
        if (count > 0) buf.copyOf(count) else ByteArray(0)
    }
}.getOrDefault(ByteArray(0))

private fun buildLocalFileWebResourceResponse(
    file: File,
    mime: String,
    rangeHeader: String?,
): WebResourceResponse? {
    val total = file.length()
    if (!file.isFile || total <= 0L) return null
    val baseHeaders = LinkedHashMap<String, String>(5).apply {
        putAll(DOCUMENT_ASSET_HEADERS)
        put("Accept-Ranges", "bytes")
    }
    return when (val parsed = parseLocalByteRange(rangeHeader, total)) {
        LocalByteRangeResult.None -> {
            val stream = runCatching { FileInputStream(file) }.getOrNull() ?: return null
            baseHeaders["Content-Length"] = total.toString()
            WebResourceResponse(mime, null, 200, "OK", baseHeaders, stream)
        }
        is LocalByteRangeResult.Satisfiable -> {
            val stream = runCatching {
                BoundedRandomAccessInputStream(file, parsed.start, parsed.length)
            }.getOrNull() ?: return null
            baseHeaders["Content-Range"] = "bytes ${parsed.start}-${parsed.end}/$total"
            baseHeaders["Content-Length"] = parsed.length.toString()
            WebResourceResponse(mime, null, 206, "Partial Content", baseHeaders, stream)
        }
        LocalByteRangeResult.Unsatisfiable -> {
            baseHeaders["Content-Range"] = "bytes */$total"
            WebResourceResponse("text/plain", "UTF-8", 416, "Range Not Satisfiable", baseHeaders, null)
        }
    }
}

internal class DocumentDynamicMediaResolver(
    private val fetchRef: suspend (String) -> PocketModels.RichMediaRef?,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val resolvedByKey = ConcurrentHashMap<String, PocketModels.RichMediaRef>()
    private val inFlight = ConcurrentHashMap<String, CompletableDeferred<PocketModels.RichMediaRef?>>()
    private val gallery = CopyOnWriteArrayList<PocketModels.RichMediaRef>()
    private val galleryIds = ConcurrentHashMap.newKeySet<String>()

    fun snapshotGallery(): List<PocketModels.RichMediaRef> = gallery.toList()

    suspend fun resolve(relativeTarget: String, forceRefresh: Boolean = false): PocketModels.RichMediaRef? {
        val key = normalizeMarkdownMediaTargetKey(relativeTarget)
        if (key.isEmpty()) return null
        val now = clock()
        if (!forceRefresh) {
            resolvedByKey[key]?.takeIf { !it.isExpired(now) }?.let { return it }
        } else {
            resolvedByKey.remove(key)
        }
        inFlight[key]?.let { existing ->
            return existing.await()
        }
        val created = CompletableDeferred<PocketModels.RichMediaRef?>()
        val raced = inFlight.putIfAbsent(key, created)
        if (raced != null) return raced.await()
        return try {
            val fresh = fetchRef(relativeTarget)
            if (fresh != null) {
                resolvedByKey[key] = fresh
                if (fresh.isFetchableImage()) {
                    val identity = fresh.revision.ifBlank { fresh.mediaId }
                    if (galleryIds.add(identity)) {
                        gallery.add(fresh)
                    }
                }
            }
            created.complete(fresh)
            fresh
        } catch (t: Throwable) {
            created.completeExceptionally(t)
            throw t
        } finally {
            inFlight.remove(key, created)
        }
    }
}

@Composable
internal fun ReaderHtmlViewport(
    rawHtml: String,
    stableKey: String,
    truncated: Boolean,
    onOpenExternalLink: (String) -> Unit,
    onSwitchToRaw: () -> Unit,
    modifier: Modifier = Modifier,
    displayPath: String = "",
    viewportMode: HtmlReportViewportMode = HtmlReportViewportMode.MOBILE_FIT,
    textZoomPercent: Int = 100,
    immersiveFullscreen: Boolean = false,
    onExitFullscreen: (() -> Unit)? = null,
    embeddedAssets: Map<String, HtmlEmbeddedAsset> = emptyMap(),
    mediaHost: MarkdownRichMediaHost? = null,
    onOpenDocumentPage: ((String) -> Unit)? = null,
    onWebViewChanged: ((WebView?) -> Unit)? = null,
    onContentRendered: (() -> Unit)? = null,
    onMediaAssetMissing: ((String) -> Unit)? = null,
    onRetry: () -> Unit = {},
) {
    val currentEmbeddedAssets by rememberUpdatedState(embeddedAssets)
    val currentMediaHost by rememberUpdatedState(mediaHost)
    val currentOnMediaAssetMissing by rememberUpdatedState(onMediaAssetMissing)
    val coroutineScope = rememberCoroutineScope()
    val mainDocumentUrl = remember(displayPath) { buildHtmlReportMainUrl(displayPath) }
    val imageLoadPermits = remember(stableKey, mainDocumentUrl) { Semaphore(3) }
    val avLoadPermits = remember(stableKey, mainDocumentUrl) { Semaphore(2) }
    val allowedDocumentAssets = remember(embeddedAssets, mediaHost) {
        buildSet {
            addAll(embeddedAssets.keys)
            mediaHost?.mediaByTarget?.keys?.forEach { target ->
                normalizeSandboxDocumentAssetKey(target, allowParent = true)?.let(::add)
            }
        }
    }
    val allowedDocumentMedia = remember(mediaHost) {
        buildSet {
            mediaHost?.mediaByTarget?.forEach { (target, ref) ->
                if (ref.isFetchableImage()) {
                    normalizeSandboxDocumentAssetKey(target, allowParent = true)?.let(::add)
                }
            }
        }
    }
    val allowDynamicDocumentMedia = mediaHost?.resolveDynamicTarget != null
    val uiTokens = LocalUiSkinTokens.current
    val opaqueSurface = remember(uiTokens.colors.cardBg, uiTokens.colors.modalBg) {
        uiTokens.colors.cardBg.compositeOver(uiTokens.colors.modalBg.copy(alpha = 1f))
    }
    val surfaceBgHex = remember(opaqueSurface) { composeColorToRgbHex(opaqueSurface) }
    val accentHex = remember(uiTokens.colors.accent) { composeColorToRgbHex(uiTokens.colors.accent) }
    val inkPrimaryHex = remember(uiTokens.colors.inkPrimary) { composeColorToRgbHex(uiTokens.colors.inkPrimary) }
    val preparedHtmlSync = remember(rawHtml, uiTokens.night, accentHex, surfaceBgHex, inkPrimaryHex, viewportMode) {
        if (rawHtml.length <= SYNC_HTML_PREPARE_THRESHOLD_CHARS) {
            prepareHtmlReportDocument(
                rawHtml = rawHtml,
                night = uiTokens.night,
                accentHex = accentHex,
                surfaceBgHex = surfaceBgHex,
                inkPrimaryHex = inkPrimaryHex,
                viewportMode = viewportMode,
            )
        } else {
            null
        }
    }
    val preparedHtml by produceState<String?>(
        initialValue = preparedHtmlSync,
        key1 = rawHtml,
        key2 = "${uiTokens.night}:$accentHex:$surfaceBgHex:$inkPrimaryHex:${viewportMode.name}",
    ) {
        value = preparedHtmlSync ?: withContext(Dispatchers.Default) {
            prepareHtmlReportDocument(
                rawHtml = rawHtml,
                night = uiTokens.night,
                accentHex = accentHex,
                surfaceBgHex = surfaceBgHex,
                inkPrimaryHex = inkPrimaryHex,
                viewportMode = viewportMode,
            )
        }
    }

    var viewportState by remember(stableKey) {
        mutableStateOf(HtmlSandboxViewportState())
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (viewportState.phase == HtmlSandboxRenderPhase.FAILED) {
            PocketSurface(
                role = UiSurfaceRole.CARD,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(horizontal = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 22.dp),
                ) {
                    Text(
                        text = stringResource(R.string.chat_reader_html_render_failed_title),
                        fontSize = 14.5.sp,
                        lineHeight = 20.sp,
                        fontFamily = uiTokens.typography.titleFont,
                        fontWeight = FontWeight.SemiBold,
                        color = uiTokens.colors.inkPrimary,
                        textAlign = TextAlign.Center,
                    )
                    Text(
                        text = stringResource(R.string.chat_reader_html_render_failed_detail),
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        fontFamily = uiTokens.typography.bodyFont,
                        color = uiTokens.colors.inkSecondary,
                        textAlign = TextAlign.Center,
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(top = 4.dp),
                    ) {
                        PocketButton(
                            text = stringResource(R.string.chat_reader_html_switch_to_raw),
                            tone = PocketButtonTone.PRIMARY,
                            compact = true,
                            onClick = {
                                val next = reduceHtmlSandboxViewportState(
                                    current = viewportState,
                                    action = HtmlSandboxViewportAction.SwitchToRaw,
                                )
                                viewportState = next.state
                                if (next.shouldSwitchToRaw) {
                                    onSwitchToRaw()
                                }
                            },
                        )
                        PocketButton(
                            text = stringResource(R.string.common_retry),
                            tone = PocketButtonTone.SECONDARY,
                            compact = true,
                            onClick = {
                                val next = reduceHtmlSandboxViewportState(
                                    current = viewportState,
                                    action = HtmlSandboxViewportAction.Retry,
                                )
                                viewportState = next.state
                                onRetry()
                            },
                        )
                    }
                }
            }
        } else {
            val isDesktopPanorama = viewportMode == HtmlReportViewportMode.DESKTOP_PANORAMA
            val readyHtml = preparedHtml
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            ) {
                if (readyHtml != null) {
                OfflineSandboxWebView(
                    profile = SandboxProfile.HTML_REPORT,
                    documentHtml = readyHtml,
                    stableKey = "$stableKey:$mainDocumentUrl:${uiTokens.night}:$surfaceBgHex:$accentHex:${viewportMode.name}:#${viewportState.attempt}",
                    backgroundColorArgb = opaqueSurface.toArgb(),
                    modifier = Modifier.fillMaxSize(),
                    enablePinchZoom = true,
                    useWideViewPort = true,
                    loadWithOverviewMode = isDesktopPanorama,
                    textZoomPercent = if (isDesktopPanorama) 100 else textZoomPercent,
                    mainDocumentUrl = mainDocumentUrl,
                    allowedDocumentAssets = allowedDocumentAssets,
                    allowedDocumentMedia = allowedDocumentMedia,
                    allowDynamicDocumentMedia = allowDynamicDocumentMedia,
                    onLoadDocumentAsset = { relativeTarget, rangeHeader ->
                        val assetKey = relativeTarget.lowercase(Locale.ROOT)
                        val textAsset = currentEmbeddedAssets[assetKey]
                        if (textAsset != null) {
                            WebResourceResponse(
                                textAsset.mime,
                                "UTF-8",
                                200,
                                "OK",
                                DOCUMENT_ASSET_HEADERS,
                                textAsset.content.byteInputStream(Charsets.UTF_8),
                            )
                        } else {
                            val host = currentMediaHost
                            if (host == null) {
                                null
                            } else {
                                val file = runCatching {
                                    runBlocking(Dispatchers.IO) {
                                        val staticRef = host.resolve(assetKey) ?: host.resolve(relativeTarget)
                                        val dynamicResolver = host.resolveDynamicTarget
                                        var ref = staticRef ?: dynamicResolver?.invoke(relativeTarget, false)
                                        if (ref == null) return@runBlocking null
                                        suspend fun fetchMediaFile(targetRef: PocketModels.RichMediaRef): RichMediaOutcome? {
                                            val isAv = targetRef.isPlayableClip() || targetRef.isPlayableAudio()
                                            val permits = if (isAv) avLoadPermits else imageLoadPermits
                                            return permits.withPermit {
                                                when {
                                                    targetRef.isPlayableClip() -> host.resources.richMediaClipFile(host.documentKey, targetRef)
                                                    targetRef.isPlayableAudio() -> host.resources.richMediaAudioFile(host.documentKey, targetRef)
                                                    else -> host.resources.richMediaFullFile(host.documentKey, targetRef)
                                                }
                                            }
                                        }
                                        var outcome = fetchMediaFile(ref)
                                        if (dynamicResolver != null &&
                                            (outcome is RichMediaOutcome.GoneOrNotFound || outcome is RichMediaOutcome.Expired)
                                        ) {
                                            val refreshed = dynamicResolver.invoke(relativeTarget, true)
                                            if (refreshed != null) {
                                                ref = refreshed
                                                outcome = fetchMediaFile(refreshed)
                                            }
                                        }
                                        val resolvedFile = (outcome as? RichMediaOutcome.Success)?.file
                                        if (resolvedFile == null) {
                                            currentOnMediaAssetMissing?.invoke(relativeTarget)
                                        }
                                        resolvedFile
                                    }
                                }.getOrNull()
                                if (file == null || !file.isFile || file.length() <= 0L) {
                                    null
                                } else {
                                    val mime = detectCachedMediaMimeType(readFileHeaderBytes(file), assetKey)
                                    buildLocalFileWebResourceResponse(file, mime, rangeHeader)
                                }
                            }
                        }
                    },
                    onOpenDocumentMedia = { relativeTarget ->
                        val host = currentMediaHost ?: return@OfflineSandboxWebView
                        val assetKey = relativeTarget.lowercase(Locale.ROOT)
                        val staticRef = host.resolve(assetKey) ?: host.resolve(relativeTarget)
                        fun openLightbox(ref: PocketModels.RichMediaRef) {
                            if (!ref.isFetchableImage()) return
                            val gallery = host.effectiveGallery(ref).ifEmpty { listOf(ref) }
                            host.onOpenLightbox(
                                OpenedRichMediaImage(
                                    sessionId = host.sessionId,
                                    messageId = host.documentKey,
                                    ref = ref,
                                    gallery = gallery,
                                    initialIndex = host.galleryIndexFor(ref, gallery),
                                )
                            )
                        }
                        if (staticRef != null && (!staticRef.isExpired(System.currentTimeMillis()) || host.resolveDynamicTarget == null)) {
                            openLightbox(staticRef)
                        } else {
                            val resolver = host.resolveDynamicTarget ?: return@OfflineSandboxWebView
                            val forceRefresh = staticRef != null
                            coroutineScope.launch {
                                val resolved = withContext(Dispatchers.IO) {
                                    runCatching { resolver.invoke(relativeTarget, forceRefresh) }.getOrNull()
                                }
                                if (resolved != null) {
                                    openLightbox(resolved)
                                } else if (staticRef != null) {
                                    openLightbox(staticRef)
                                }
                            }
                        }
                    },
                    onOpenDocumentPage = onOpenDocumentPage,
                    onExternalLinkClick = onOpenExternalLink,
                    onWebViewChanged = onWebViewChanged,
                    onPageFinished = onContentRendered,
                    onRenderFailure = {
                        viewportState = reduceHtmlSandboxViewportState(
                            current = viewportState,
                            action = HtmlSandboxViewportAction.RenderFailed("webview_render_failure"),
                        ).state
                    },
                )
                }
                if (immersiveFullscreen && onExitFullscreen != null) {
                    PocketButton(
                        text = stringResource(R.string.chat_reader_html_exit_fullscreen),
                        tone = PocketButtonTone.SECONDARY,
                        compact = true,
                        onClick = onExitFullscreen,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(top = 8.dp, end = 10.dp),
                    )
                }
            }
        }
        if (truncated && !immersiveFullscreen) {
            Text(
                text = stringResource(R.string.chat_reader_truncated_footnote),
                fontSize = 11.sp,
                lineHeight = 15.sp,
                fontFamily = uiTokens.typography.metaFont,
                color = uiTokens.colors.inkSecondary,
                modifier = Modifier.padding(horizontal = 12.dp),
            )
        }
    }
}
