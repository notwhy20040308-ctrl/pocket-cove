package com.lumi.agentpocket

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import com.lumi.agentpocket.ui.components.sheet.PocketBottomSheetHost
import com.lumi.agentpocket.ui.contract.sheet.UiBottomSheetSpec
import com.lumi.agentpocket.ui.contract.sheet.UiSheetPreset
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

internal sealed interface ReaderLoadState {
    data object Loading : ReaderLoadState
    data class DiffLoaded(
        val payload: FileDiffPayload,
        val prepared: PreparedDiffDocument,
        val markdownChunks: List<String>
    ) : ReaderLoadState
    data class MarkdownLoaded(
        val payload: MarkdownDocPayload,
        val prepared: PreparedSourceDocument,
        val markdownChunks: List<String>,
        val headings: List<MarkdownHeadingItem> = emptyList()
    ) : ReaderLoadState
    data class Failed(
        val reason: ReaderUnavailableReason,
        val isDiff: Boolean,
        val detail: String = "",
        val errorCode: String = ""
    ) : ReaderLoadState
}

internal sealed interface MarkdownLocalDiffState {
    data object Idle : MarkdownLocalDiffState
    data object Loading : MarkdownLocalDiffState
    data class Ready(
        val prepared: PreparedDiffDocument,
        val added: Int,
        val removed: Int,
        val isReviewedBookmark: Boolean
    ) : MarkdownLocalDiffState
    data object Unavailable : MarkdownLocalDiffState
}

/**
 * Skin-agnostic On-Demand Diff & Markdown Reader Sheet (P3 / P-3B3).
 *
 * - Presents through [LocalUiSurfaceProvider.AdaptiveBottomSheet] (or the active auxiliary dock).
 * - Zero prefetch: fetches strictly on demand when opened, and prepares segmented lines off-thread.
 */
@Composable
internal fun FileAndDiffReaderSheet(
    request: ReaderSheetRequest,
    paper: Boolean,
    night: Boolean,
    palette: String,
    onToast: (String) -> Unit,
    onDismiss: () -> Unit,
    dockInChat: Boolean = false,
    onSubmitReviewFeedback: ((String) -> Unit)? = null,
) {
    val dock = if (dockInChat) LocalShellAuxiliaryDock.current else null
    val splitCodeHost = LocalPadSplitCodeHost.current
    val skinTokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val readerTokens = rememberReaderSheetTokens()
    val body = key(request) {
        rememberAuxiliaryContent(docked = dock != null) {
            CompositionLocalProvider(LocalPadSplitCodeHost provides splitCodeHost) {
                FileAndDiffReaderContent(
                    request = request,
                    paper = paper,
                    night = night,
                    palette = palette,
                    onToast = onToast,
                    onDismiss = onDismiss,
                    embeddedInDock = dock != null,
                    onSubmitReviewFeedback = onSubmitReviewFeedback,
                )
            }
        }
    }

    if (dock != null) {
        dock.Present(ShellAuxiliaryKind.Reader, onDismiss, body)
    } else {
        PocketBottomSheetHost(
            onDismiss = onDismiss,
            spec = UiBottomSheetSpec(
                cornerRadius = skinTokens.shapes.sheetTopCorner,
                contentColor = readerTokens.inkPrimary,
                fullBleedTop = true,
                animateEntrance = !LocalReduceMotion.current,
                preset = UiSheetPreset.DENSE_READER,
                containerColor = readerTokens.glassSheetContainer,
                windowBlur = surfaceProvider.supportsLiveBackdrop,
            ),
            tokens = skinTokens,
            provider = surfaceProvider,
        ) {
            body()
        }
    }
}

@Composable
internal fun FileAndDiffReaderContent(
    request: ReaderSheetRequest,
    @Suppress("UNUSED_PARAMETER") paper: Boolean,
    @Suppress("UNUSED_PARAMETER") night: Boolean,
    @Suppress("UNUSED_PARAMETER") palette: String,
    onToast: (String) -> Unit,
    onDismiss: (() -> Unit)? = null,
    embeddedInDock: Boolean = false,
    modifier: Modifier = Modifier,
    onSubmitReviewFeedback: ((String) -> Unit)? = null,
) {
    val ctx = LocalContext.current
    val skinTokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val splitCodeHost = LocalPadSplitCodeHost.current
    val tokens = rememberReaderSheetTokens()
    val onDockToRightSplit: (() -> Unit)? = splitCodeHost?.let { host ->
        {
            host.openInRightSplit(request)
            onDismiss?.invoke()
        }
    }

    var loadState by remember(request) { mutableStateOf<ReaderLoadState>(ReaderLoadState.Loading) }
    var openedLightbox by remember(request) { mutableStateOf<OpenedRichMediaImage?>(null) }
    val sessionResources = LocalToolChatResources.current?.takeIf { it.parentSessionId == request.sessionId }
    val activeMarkdownRequest = request as? ReaderSheetRequest.MessageMarkdownDoc
    var selectedEvent by remember(request) { mutableStateOf<String?>(null) }
    var historyOpen by remember(request) { mutableStateOf(false) }
    var anchor by remember(request) { mutableStateOf<ReaderVersion?>(null) }
    var bookmarkedEventId by remember(request) { mutableStateOf<String?>(null) }
    var reloadNonce by remember(request) { mutableIntStateOf(0) }
    var htmlViewportMode by remember(request) { mutableStateOf(HtmlReportViewportMode.MOBILE_FIT) }
    var htmlTextZoom by remember(request) { mutableIntStateOf(100) }
    var htmlImmersiveFullscreen by remember(request) { mutableStateOf(false) }
    var htmlReviewBarExpanded by remember(request) { mutableStateOf(false) }
    var viewMode by remember(request) {
        mutableStateOf(
            when (request) {
                is ReaderSheetRequest.MessageMarkdownDoc -> DocumentViewMode.RENDERED
                is ReaderSheetRequest.ToolChildDiff -> DocumentViewMode.RAW
            }
        )
    }
    var wrapLines by remember(request) { mutableStateOf(true) }
    var justCopied by remember(request) { mutableStateOf(false) }

    // Heading outline jump & active section tracking
    var outlineJumpNonce by remember(request) { mutableIntStateOf(0) }
    var outlineTargetChunk by remember(request) { mutableStateOf<Int?>(null) }
    var outlineTargetLine by remember(request) { mutableStateOf<Int?>(null) }
    var activeHeadingTitle by remember(request) { mutableStateOf<String?>(null) }

    // Lazy local diff state for MessageMarkdownDoc 3rd tab (`变更`)
    var localDiffState by remember(request, selectedEvent) {
        mutableStateOf<MarkdownLocalDiffState>(MarkdownLocalDiffState.Idle)
    }

    LaunchedEffect(justCopied) {
        if (justCopied) {
            delay(1_400L)
            justCopied = false
        }
    }

    LaunchedEffect(request, reloadNonce, selectedEvent) {
        loadState = ReaderLoadState.Loading
        localDiffState = MarkdownLocalDiffState.Idle
        if (selectedEvent == null) anchor = null
        loadState = when (request) {
            is ReaderSheetRequest.ToolChildDiff -> {
                when (val res = fetchToolChildDiff(ctx.applicationContext, request, selectedEvent)) {
                    is DiffFetchResult.Success -> {
                        anchor = res.payload.review
                        val prepared = withContext(Dispatchers.Default) {
                            prepareDiffDocument(res.payload)
                        }
                        val mdChunks = if (res.payload.isMarkdown && !res.payload.rawMarkdown.isNullOrBlank()) {
                            withContext(Dispatchers.Default) {
                                splitMarkdownIntoRenderChunks(res.payload.rawMarkdown)
                            }
                        } else {
                            emptyList()
                        }
                        if (res.payload.unifiedDiff.isBlank() &&
                            res.payload.isMarkdown &&
                            !res.payload.rawMarkdown.isNullOrBlank()
                        ) {
                            viewMode = DocumentViewMode.RENDERED
                        }
                        ReaderLoadState.DiffLoaded(
                            payload = res.payload,
                            prepared = prepared,
                            markdownChunks = mdChunks
                        )
                    }
                    is DiffFetchResult.Unavailable -> ReaderLoadState.Failed(
                        reason = res.reason,
                        isDiff = true,
                        detail = res.detail,
                        errorCode = res.errorCode
                    )
                }
            }
            is ReaderSheetRequest.MessageMarkdownDoc -> {
                when (val res = fetchMessageMarkdownDoc(ctx.applicationContext, request, selectedEvent)) {
                    is MarkdownDocFetchResult.Success -> {
                        anchor = res.payload.review
                        val (prepared, mdChunks, headings) = withContext(Dispatchers.Default) {
                            val sourceDoc = prepareSourceDocument(res.payload.content)
                            if (res.payload.isHtml) {
                                Triple(sourceDoc, emptyList<String>(), emptyList<MarkdownHeadingItem>())
                            } else {
                                val (chunks, extractedHeadings) = splitMarkdownChunksWithOutline(res.payload.content)
                                Triple(sourceDoc, chunks, extractedHeadings)
                            }
                        }
                        activeHeadingTitle = headings.firstOrNull()?.title
                        ReaderLoadState.MarkdownLoaded(
                            payload = res.payload,
                            prepared = prepared,
                            markdownChunks = mdChunks,
                            headings = headings
                        )
                    }
                    is MarkdownDocFetchResult.Unavailable -> ReaderLoadState.Failed(
                        reason = res.reason,
                        isDiff = false,
                        detail = res.detail,
                        errorCode = res.errorCode
                    )
                }
            }
        }
    }

    val diffBaseTarget = remember(request, loadState, bookmarkedEventId) {
        val mdState = loadState as? ReaderLoadState.MarkdownLoaded
        if (request is ReaderSheetRequest.MessageMarkdownDoc && mdState != null) {
            resolveMarkdownDiffBaseTarget(mdState.payload.review, bookmarkedEventId)
        } else {
            null
        }
    }

    val showDiffTab = diffBaseTarget != null

    LaunchedEffect(showDiffTab) {
        if (!showDiffTab && viewMode == DocumentViewMode.DIFF) {
            viewMode = DocumentViewMode.RENDERED
        }
    }

    // Lazily load base snapshot & build local unified diff ONLY when user opens the `变更` tab
    LaunchedEffect(request, loadState, viewMode, diffBaseTarget) {
        if (viewMode != DocumentViewMode.DIFF) return@LaunchedEffect
        val mdReq = request as? ReaderSheetRequest.MessageMarkdownDoc ?: return@LaunchedEffect
        val mdState = loadState as? ReaderLoadState.MarkdownLoaded ?: return@LaunchedEffect
        val currentVersion = mdState.payload.review ?: return@LaunchedEffect
        val target = diffBaseTarget ?: return@LaunchedEffect

        localDiffState = MarkdownLocalDiffState.Loading
        val baseText = fetchMarkdownDiffBaseText(
            context = ctx.applicationContext,
            request = mdReq,
            currentVersion = currentVersion,
            baseTarget = target
        )
        if (baseText == null) {
            localDiffState = MarkdownLocalDiffState.Unavailable
            return@LaunchedEffect
        }
        val (diffRes, preparedDiff) = withContext(Dispatchers.Default) {
            val built = UnifiedDiffBuilder.build(
                oldText = baseText,
                newText = mdState.payload.content,
                fileName = extractFileBasename(mdState.payload.fileName).ifBlank { mdReq.fileName }
            )
            val payload = FileDiffPayload(
                fileName = mdState.payload.fileName,
                op = "update",
                added = built.added,
                removed = built.removed,
                unifiedDiff = built.unifiedDiff,
                diffScope = "unified"
            )
            built to prepareDiffDocument(payload)
        }
        localDiffState = MarkdownLocalDiffState.Ready(
            prepared = preparedDiff,
            added = diffRes.added,
            removed = diffRes.removed,
            isReviewedBookmark = target.isReviewedBookmark
        )
    }

    val rawDisplayPath = remember(request, loadState) {
        when (val s = loadState) {
            is ReaderLoadState.DiffLoaded -> s.payload.displayPath.ifBlank { s.payload.fileName }.ifBlank { request.fileName }
            is ReaderLoadState.MarkdownLoaded -> s.payload.displayPath.ifBlank { s.payload.fileName }.ifBlank { request.fileName }
            else -> (request as? ReaderSheetRequest.MessageMarkdownDoc)?.fallbackPath?.ifBlank { request.fileName } ?: request.fileName
        }
    }

    val headerFileName = remember(rawDisplayPath, request, loadState) {
        val candidate = when (val s = loadState) {
            is ReaderLoadState.MarkdownLoaded -> s.payload.title.ifBlank { extractFileBasename(rawDisplayPath) }
            else -> extractFileBasename(rawDisplayPath)
        }
        candidate.ifBlank { rawDisplayPath }
    }

    val parentDirSubtitle = remember(rawDisplayPath) {
        extractParentDirPath(rawDisplayPath)
    }

    val activeHeadings = remember(loadState, viewMode) {
        val mdState = loadState as? ReaderLoadState.MarkdownLoaded
        if (mdState != null && viewMode != DocumentViewMode.DIFF) mdState.headings else emptyList()
    }

    val copyableText: String? = remember(loadState, viewMode, localDiffState) {
        when (val s = loadState) {
            is ReaderLoadState.DiffLoaded -> {
                if (viewMode == DocumentViewMode.RENDERED && !s.payload.rawMarkdown.isNullOrBlank()) {
                    s.payload.rawMarkdown
                } else {
                    s.prepared.copyableText.takeIf { it.isNotEmpty() }
                }
            }
            is ReaderLoadState.MarkdownLoaded -> {
                if (viewMode == DocumentViewMode.DIFF) {
                    (localDiffState as? MarkdownLocalDiffState.Ready)?.prepared?.copyableText?.takeIf { it.isNotEmpty() }
                } else {
                    s.prepared.copyableText.takeIf { it.isNotEmpty() }
                }
            }
            else -> null
        }
    }

    val copiedDiffToast = stringResource(R.string.chat_reader_copied_diff_toast)
    val copiedDocToast = stringResource(R.string.chat_reader_copied_doc_toast)

    val showModeSwitcher = when (val s = loadState) {
        is ReaderLoadState.MarkdownLoaded -> s.payload.content.isNotBlank()
        is ReaderLoadState.DiffLoaded -> s.payload.isMarkdown && !s.payload.rawMarkdown.isNullOrBlank()
        else -> false
    }

    val showWrapToggle = when (val s = loadState) {
        is ReaderLoadState.DiffLoaded -> {
            val showingRenderedMd = s.payload.isMarkdown &&
                !s.payload.rawMarkdown.isNullOrBlank() &&
                viewMode == DocumentViewMode.RENDERED
            !showingRenderedMd && s.prepared.lines.isNotEmpty()
        }
        is ReaderLoadState.MarkdownLoaded -> when (viewMode) {
            DocumentViewMode.RAW -> s.prepared.lines.isNotEmpty()
            DocumentViewMode.DIFF -> (localDiffState as? MarkdownLocalDiffState.Ready)?.prepared?.lines?.isNotEmpty() == true
            DocumentViewMode.RENDERED -> false
        }
        else -> false
    }

    val isHtmlDocument = (loadState as? ReaderLoadState.MarkdownLoaded)?.payload?.isHtml == true
    val isHtmlRenderedActive = isHtmlDocument &&
        viewMode == DocumentViewMode.RENDERED &&
        (loadState as? ReaderLoadState.MarkdownLoaded)?.payload?.content?.isNotBlank() == true
    val htmlImmersiveNow = isHtmlRenderedActive && htmlImmersiveFullscreen

    BackHandler(enabled = htmlImmersiveNow) {
        htmlImmersiveFullscreen = false
    }

    val chromeHorizontalPadding = if (isHtmlRenderedActive) 10.dp else 0.dp
    Column(
        modifier = modifier
            .fillMaxWidth()
            .fillMaxHeight()
            .padding(horizontal = if (isHtmlRenderedActive) 0.dp else 10.dp)
            .padding(
                top = when {
                    htmlImmersiveNow -> 0.dp
                    embeddedInDock -> 6.dp
                    else -> 0.dp
                },
                bottom = if (htmlImmersiveNow) 0.dp else 8.dp,
            ),
        verticalArrangement = Arrangement.spacedBy(if (htmlImmersiveNow) 0.dp else 6.dp)
    ) {
        if (!htmlImmersiveNow) {
            // Row 1: compact title + outline jump + copy + close
            Row(modifier = Modifier.fillMaxWidth().padding(horizontal = chromeHorizontalPadding)) {
                ReaderHeaderRow(
                    fileName = headerFileName,
                    parentDirSubtitle = parentDirSubtitle,
                    request = request,
                    loadState = loadState,
                    tokens = tokens,
                    copyEnabled = copyableText != null,
                    justCopied = justCopied,
                    onCopy = {
                        val text = copyableText ?: return@ReaderHeaderRow
                        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cm?.setPrimaryClip(ClipData.newPlainText(headerFileName, text))
                        justCopied = true
                        val isDocCopy = (loadState is ReaderLoadState.MarkdownLoaded && viewMode != DocumentViewMode.DIFF) ||
                            (loadState is ReaderLoadState.DiffLoaded && viewMode == DocumentViewMode.RENDERED)
                        onToast(if (isDocCopy) copiedDocToast else copiedDiffToast)
                    },
                    onDismiss = onDismiss.takeIf { !embeddedInDock },
                    headings = activeHeadings,
                    activeHeadingTitle = activeHeadingTitle,
                    onJumpToHeading = { heading ->
                        activeHeadingTitle = heading.title
                        outlineTargetChunk = heading.chunkIndex
                        outlineTargetLine = heading.lineIndex
                        outlineJumpNonce++
                    }
                )
            }
        }

        val versionAvailable = loadState is ReaderLoadState.MarkdownLoaded || loadState is ReaderLoadState.DiffLoaded
        val mdReview = (loadState as? ReaderLoadState.MarkdownLoaded)?.payload?.review
        val deltaBadgeText = if (mdReview?.transfer == "delta") {
            val saved = mdReview.deltaSavedBytes
            if (saved != null && saved >= 128) {
                stringResource(R.string.chat_reader_badge_delta_saved, formatCompactBytes(saved))
            } else {
                stringResource(R.string.chat_reader_badge_delta_sync)
            }
        } else {
            null
        }

        // Row 2: unified compact toolbar (mode switcher pinned left + scrollable secondary chips right)
        if (!htmlImmersiveNow && (showModeSwitcher || anchor != null || showWrapToggle || onDockToRightSplit != null || deltaBadgeText != null)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = chromeHorizontalPadding),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (showModeSwitcher) {
                    ReaderViewModeSegmentedBar(
                        selectedMode = viewMode,
                        tokens = tokens,
                        onSelect = { nextMode ->
                            viewMode = nextMode
                            if (nextMode != DocumentViewMode.RENDERED) {
                                htmlImmersiveFullscreen = false
                            }
                        },
                        showDiffTab = showDiffTab,
                        compact = true
                    )
                }

                Row(
                    modifier = Modifier
                        .weight(1f)
                        .horizontalScroll(rememberScrollState()),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.End)
                ) {
                    if (isHtmlRenderedActive) {
                        val isDesktop = htmlViewportMode == HtmlReportViewportMode.DESKTOP_PANORAMA
                        ReaderCompactActionChip(
                            label = stringResource(
                                if (isDesktop) R.string.chat_reader_html_viewport_desktop
                                else R.string.chat_reader_html_viewport_mobile
                            ),
                            active = isDesktop,
                            tokens = tokens,
                            onClick = {
                                htmlViewportMode = if (isDesktop) {
                                    HtmlReportViewportMode.MOBILE_FIT
                                } else {
                                    HtmlReportViewportMode.DESKTOP_PANORAMA
                                }
                            }
                        )
                        if (!isDesktop) {
                            ReaderCompactActionChip(
                                label = "A $htmlTextZoom%",
                                contentDesc = stringResource(R.string.chat_reader_html_text_zoom_desc),
                                active = htmlTextZoom != 100,
                                tokens = tokens,
                                onClick = { htmlTextZoom = nextHtmlReportTextZoom(htmlTextZoom) }
                            )
                        }
                        ReaderCompactActionChip(
                            label = stringResource(R.string.chat_reader_html_fullscreen),
                            active = false,
                            tokens = tokens,
                            onClick = { htmlImmersiveFullscreen = true }
                        )
                        if (onSubmitReviewFeedback != null) {
                            ReaderCompactActionChip(
                                label = stringResource(R.string.chat_reader_html_review_toggle),
                                active = htmlReviewBarExpanded,
                                tokens = tokens,
                                onClick = { htmlReviewBarExpanded = !htmlReviewBarExpanded }
                            )
                        }
                    }

                    if (deltaBadgeText != null) {
                        ReaderMetaChip(
                            label = deltaBadgeText,
                            shape = skinTokens.shapes.badge,
                            tokens = tokens
                        )
                    }

                    anchor?.let { version ->
                        ReviewVersionInlineChips(
                            request = request,
                            version = version,
                            open = historyOpen,
                            selected = selectedEvent,
                            available = versionAvailable,
                            tokens = tokens,
                            toggle = { historyOpen = !historyOpen },
                            select = { selectedEvent = it; historyOpen = false; reloadNonce++ },
                            onBookmarkChanged = { bookmarkedEventId = it }
                        )
                    }

                    if (showWrapToggle) {
                        ReaderCompactActionChip(
                            label = stringResource(
                                if (wrapLines) R.string.chat_code_wrap_lines else R.string.chat_code_scroll_lines
                            ),
                            active = wrapLines,
                            tokens = tokens,
                            onClick = { wrapLines = !wrapLines }
                        )
                    }

                    if (onDockToRightSplit != null) {
                        ReaderCompactActionChip(
                            label = "分屏",
                            contentDesc = "右侧分屏",
                            active = true,
                            tokens = tokens,
                            onClick = onDockToRightSplit
                        )
                    }
                }
            }
        }

        anchor?.let { version ->
            if (!htmlImmersiveNow && historyOpen && versionAvailable) {
                Row(modifier = Modifier.fillMaxWidth().padding(horizontal = chromeHorizontalPadding)) {
                    ReviewVersionHistoryDrawer(
                        request = request,
                        version = version,
                        bookmarkedEventId = bookmarkedEventId,
                        tokens = tokens,
                        select = { selectedEvent = it; historyOpen = false; reloadNonce++ }
                    )
                }
            }
        }

        // Main content viewport
        when (val s = loadState) {
            ReaderLoadState.Loading -> {
                ReaderLoadingBody(tokens = tokens, modifier = Modifier.weight(1f))
            }
            is ReaderLoadState.Failed -> {
                ReaderUnavailableBody(
                    reason = s.reason,
                    isDiff = s.isDiff,
                    detail = s.detail,
                    errorCode = s.errorCode,
                    tokens = tokens,
                    onRetry = { reloadNonce++ },
                    modifier = Modifier.weight(1f)
                )
            }
            is ReaderLoadState.DiffLoaded -> {
                val payload = s.payload
                val showRenderedMd = payload.isMarkdown &&
                    !payload.rawMarkdown.isNullOrBlank() &&
                    viewMode == DocumentViewMode.RENDERED
                if (showRenderedMd) {
                    ReaderMarkdownRenderedBody(
                        chunks = s.markdownChunks,
                        stableKey = "reader-diff-md:${request.sessionId}:${payload.fileName}",
                        truncated = payload.truncated,
                        night = tokens.night,
                        tokens = tokens,
                        onOpenExternalLink = { href -> SafeExternalLink.openExternalHttpsLink(ctx, href, onToast) },
                        modifier = Modifier.weight(1f)
                    )
                } else {
                    ReaderDiffBody(
                        prepared = s.prepared,
                        contentKey = "diff:${request.sessionId}:${payload.fileName}:${payload.diffScope}",
                        truncated = payload.truncated,
                        wrapLines = wrapLines,
                        tokens = tokens,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
            is ReaderLoadState.MarkdownLoaded -> {
                val payload = s.payload
                if (payload.content.isBlank()) {
                    ReaderEmptyNote(
                        message = stringResource(R.string.chat_reader_empty_doc),
                        tokens = tokens,
                        modifier = Modifier.weight(1f)
                    )
                } else when (viewMode) {
                    DocumentViewMode.RENDERED -> {
                        var renewedEmbeddedMedia by remember(request, selectedEvent, reloadNonce, payload.revision) {
                            mutableStateOf<Pair<Map<String, PocketModels.RichMediaRef>, List<PocketModels.RichMediaRef>>?>(null)
                        }
                        val baseMedia = payload.embeddedMedia to payload.embeddedMediaGallery
                        val effectiveMedia = renewedEmbeddedMedia ?: baseMedia
                        val docResources = remember(sessionResources, activeMarkdownRequest, selectedEvent) {
                            if (sessionResources == null || activeMarkdownRequest == null) {
                                sessionResources
                            } else {
                                DocumentImageResources(sessionResources) {
                                    val refreshed = refreshMarkdownDocEmbeddedMedia(
                                        ctx.applicationContext,
                                        activeMarkdownRequest,
                                        selectedEvent
                                    )
                                    if (refreshed != null) {
                                        withContext(Dispatchers.Main.immediate) {
                                            renewedEmbeddedMedia = refreshed
                                        }
                                    }
                                    refreshed?.first?.values
                                        ?.distinctBy { it.revision.ifBlank { it.mediaId } }
                                        .orEmpty()
                                }
                            }
                        }
                        val dynamicResolver = remember(
                            request,
                            selectedEvent,
                            reloadNonce,
                            payload.revision,
                            payload.isHtml,
                        ) {
                            if (payload.isHtml && activeMarkdownRequest != null && !isReaderDemoSession(request.sessionId)) {
                                DocumentDynamicMediaResolver(
                                    fetchRef = { relativeTarget ->
                                        fetchDocumentMediaRef(ctx.applicationContext, activeMarkdownRequest, relativeTarget)
                                    },
                                )
                            } else {
                                null
                            }
                        }
                        val mediaHost = remember(
                            request.sessionId,
                            payload.fileName,
                            payload.revision,
                            effectiveMedia,
                            docResources,
                            dynamicResolver,
                        ) {
                            if (docResources != null && (effectiveMedia.first.isNotEmpty() || dynamicResolver != null)) {
                                MarkdownRichMediaHost(
                                    sessionId = request.sessionId,
                                    documentKey = "doc:${payload.fileName}:${payload.revision}",
                                    mediaByTarget = effectiveMedia.first,
                                    gallery = effectiveMedia.second,
                                    resources = docResources,
                                    onOpenLightbox = { openedLightbox = it },
                                    resolveDynamicTarget = dynamicResolver?.let { r -> { target, force -> r.resolve(target, force) } },
                                    dynamicGalleryProvider = dynamicResolver?.let { r -> { r.snapshotGallery() } },
                                )
                            } else {
                                null
                            }
                        }
                        if (payload.isHtml) {
                            ReaderHtmlViewport(
                                rawHtml = payload.content,
                                stableKey = "reader-html:${request.sessionId}:${payload.fileName}:${payload.revision}:${payload.review?.content.orEmpty()}",
                                truncated = payload.truncated,
                                displayPath = payload.displayPath.ifBlank { payload.fileName },
                                viewportMode = htmlViewportMode,
                                textZoomPercent = htmlTextZoom,
                                immersiveFullscreen = htmlImmersiveNow,
                                onExitFullscreen = { htmlImmersiveFullscreen = false },
                                embeddedAssets = payload.embeddedAssets,
                                mediaHost = mediaHost,
                                onOpenExternalLink = { href -> SafeExternalLink.openExternalHttpsLink(ctx, href, onToast) },
                                onSwitchToRaw = {
                                    htmlImmersiveFullscreen = false
                                    viewMode = DocumentViewMode.RAW
                                },
                                modifier = Modifier.weight(1f)
                            )
                        } else {
                            CompositionLocalProvider(LocalMarkdownRichMedia provides mediaHost) {
                                ReaderMarkdownRenderedBody(
                                    chunks = s.markdownChunks,
                                    stableKey = "reader-doc:${request.sessionId}:${payload.fileName}:${payload.revision}",
                                    truncated = payload.truncated,
                                    night = tokens.night,
                                    tokens = tokens,
                                    onOpenExternalLink = { href -> SafeExternalLink.openExternalHttpsLink(ctx, href, onToast) },
                                    jumpToChunkIndex = outlineTargetChunk,
                                    jumpNonce = outlineJumpNonce,
                                    onFirstVisibleChunkChanged = { visibleChunk ->
                                        val matched = s.headings.lastOrNull { it.chunkIndex <= visibleChunk }
                                        if (matched != null) activeHeadingTitle = matched.title
                                    },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                        val activeLightbox = openedLightbox
                        if (activeLightbox != null && docResources != null) {
                            RichMediaLightboxDialog(
                                item = activeLightbox,
                                resources = docResources,
                                onDismiss = { openedLightbox = null }
                            )
                        }
                    }
                    DocumentViewMode.RAW -> {
                        ReaderRawSourceBody(
                            prepared = s.prepared,
                            contentKey = "raw:${request.sessionId}:${payload.fileName}:${payload.revision}",
                            truncated = payload.truncated,
                            wrapLines = wrapLines,
                            tokens = tokens,
                            jumpToLineIndex = outlineTargetLine,
                            jumpNonce = outlineJumpNonce,
                            onFirstVisibleLineChanged = { visibleLine ->
                                val matched = s.headings.lastOrNull { it.lineIndex <= visibleLine }
                                if (matched != null) activeHeadingTitle = matched.title
                            },
                            modifier = Modifier.weight(1f)
                        )
                    }
                    DocumentViewMode.DIFF -> {
                        when (val diff = localDiffState) {
                            MarkdownLocalDiffState.Idle,
                            MarkdownLocalDiffState.Loading -> {
                                ReaderEmptyNote(
                                    message = stringResource(R.string.chat_reader_diff_loading),
                                    tokens = tokens,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            MarkdownLocalDiffState.Unavailable -> {
                                ReaderEmptyNote(
                                    message = stringResource(R.string.chat_reader_diff_unavailable),
                                    tokens = tokens,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            is MarkdownLocalDiffState.Ready -> {
                                Column(
                                    modifier = Modifier.weight(1f).fillMaxWidth(),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(
                                            text = stringResource(
                                                if (diff.isReviewedBookmark) R.string.chat_reader_diff_vs_reviewed
                                                else R.string.chat_reader_diff_vs_previous
                                            ),
                                            fontSize = 11.sp,
                                            color = tokens.inkSecondary
                                        )
                                        if (diff.added > 0 || diff.removed > 0) {
                                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                Text(
                                                    text = "+${diff.added}",
                                                    fontSize = 11.sp,
                                                    fontFamily = FontFamily.Monospace,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = tokens.addedAccent
                                                )
                                                Text(
                                                    text = "-${diff.removed}",
                                                    fontSize = 11.sp,
                                                    fontFamily = FontFamily.Monospace,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = tokens.removedAccent
                                                )
                                            }
                                        }
                                    }
                                    if (diff.prepared.lines.isEmpty()) {
                                        ReaderEmptyNote(
                                            message = stringResource(R.string.chat_reader_diff_no_changes),
                                            tokens = tokens,
                                            modifier = Modifier.weight(1f)
                                        )
                                    } else {
                                        ReaderDiffBody(
                                            prepared = diff.prepared,
                                            contentKey = "md-diff:${request.sessionId}:${payload.fileName}:${payload.revision}",
                                            truncated = payload.truncated,
                                            wrapLines = wrapLines,
                                            tokens = tokens,
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Compact review action bar (always visible for Markdown; toggleable via toolbar chip for HTML to preserve screen real estate)
        val showReviewBar = onSubmitReviewFeedback != null &&
            request is ReaderSheetRequest.MessageMarkdownDoc &&
            loadState is ReaderLoadState.MarkdownLoaded &&
            !htmlImmersiveNow &&
            (!isHtmlDocument || htmlReviewBarExpanded)
        if (showReviewBar) {
            Row(modifier = Modifier.fillMaxWidth().padding(horizontal = chromeHorizontalPadding)) {
                ReaderReviewActionBar(
                    fileName = extractFileBasename(rawDisplayPath).ifBlank { headerFileName },
                    activeSectionTitle = activeHeadingTitle,
                    tokens = tokens,
                    onSubmitFeedback = onSubmitReviewFeedback
                )
            }
        }
    }
}
