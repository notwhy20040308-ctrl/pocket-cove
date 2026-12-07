package com.lumi.agentpocket

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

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
        val markdownChunks: List<String>
    ) : ReaderLoadState
    data class Failed(val reason: ReaderUnavailableReason, val isDiff: Boolean) : ReaderLoadState
}

/**
 * Skin-agnostic On-Demand Diff & Markdown Reader Sheet (P3).
 *
 * - Presents through [LocalPocketSurfaceProvider.AdaptiveBottomSheet] (or the active auxiliary dock).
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
) {
    val dock = if (dockInChat) LocalShellAuxiliaryDock.current else null
    val splitCodeHost = LocalPadSplitCodeHost.current
    val skinTokens = LocalPocketSkinTokens.current
    val surfaceProvider = LocalPocketSurfaceProvider.current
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
                )
            }
        }
    }

    if (dock != null) {
        dock.Present(ShellAuxiliaryKind.Reader, onDismiss, body)
    } else {
        surfaceProvider.AdaptiveBottomSheet(
            onDismiss = onDismiss,
            tokens = skinTokens,
            contentColor = readerTokens.inkPrimary,
            preset = GlassSheetPreset.DENSE_READER,
            containerColor = readerTokens.glassSheetContainer,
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
) {
    val ctx = LocalContext.current
    val skinTokens = LocalPocketSkinTokens.current
    val surfaceProvider = LocalPocketSurfaceProvider.current
    val splitCodeHost = LocalPadSplitCodeHost.current
    val tokens = rememberReaderSheetTokens()
    val onDockToRightSplit: (() -> Unit)? = splitCodeHost?.let { host ->
        {
            host.openInRightSplit(request)
            onDismiss?.invoke()
        }
    }

    var loadState by remember(request) { mutableStateOf<ReaderLoadState>(ReaderLoadState.Loading) }
    var selectedEvent by remember(request) { mutableStateOf<String?>(null) }
    var historyOpen by remember(request) { mutableStateOf(false) }
    var anchor by remember(request) { mutableStateOf<ReaderVersion?>(null) }
    var reloadNonce by remember(request) { mutableIntStateOf(0) }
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

    LaunchedEffect(justCopied) {
        if (justCopied) {
            delay(1_400L)
            justCopied = false
        }
    }

    LaunchedEffect(request, reloadNonce, selectedEvent) {
        loadState = ReaderLoadState.Loading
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
                    is DiffFetchResult.Unavailable -> ReaderLoadState.Failed(res.reason, isDiff = true)
                }
            }
            is ReaderSheetRequest.MessageMarkdownDoc -> {
                when (val res = fetchMessageMarkdownDoc(ctx.applicationContext, request, selectedEvent)) {
                    is MarkdownDocFetchResult.Success -> {
                        anchor = res.payload.review
                        val (prepared, mdChunks) = withContext(Dispatchers.Default) {
                            prepareSourceDocument(res.payload.content) to
                                splitMarkdownIntoRenderChunks(res.payload.content)
                        }
                        ReaderLoadState.MarkdownLoaded(
                            payload = res.payload,
                            prepared = prepared,
                            markdownChunks = mdChunks
                        )
                    }
                    is MarkdownDocFetchResult.Unavailable -> ReaderLoadState.Failed(res.reason, isDiff = false)
                }
            }
        }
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

    val copyableText: String? = remember(loadState, viewMode) {
        when (val s = loadState) {
            is ReaderLoadState.DiffLoaded -> {
                if (viewMode == DocumentViewMode.RENDERED && !s.payload.rawMarkdown.isNullOrBlank()) {
                    s.payload.rawMarkdown
                } else {
                    s.prepared.copyableText.takeIf { it.isNotEmpty() }
                }
            }
            is ReaderLoadState.MarkdownLoaded -> s.prepared.copyableText.takeIf { it.isNotEmpty() }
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
        is ReaderLoadState.MarkdownLoaded -> viewMode == DocumentViewMode.RAW && s.prepared.lines.isNotEmpty()
        else -> false
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .fillMaxHeight(if (embeddedInDock) 1f else 0.86f)
            .padding(horizontal = 16.dp)
            .padding(top = if (embeddedInDock) 8.dp else 2.dp, bottom = 18.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Header row: generous basename space (>= 200dp on 360dp) + subtle parent dir + 42dp hit actions
        ReaderHeaderRow(
            fileName = headerFileName,
            parentDirSubtitle = parentDirSubtitle,
            request = request,
            loadState = loadState,
            tokens = tokens,
            copyEnabled = copyableText != null,
            justCopied = justCopied,
            showWrapToggle = showWrapToggle,
            wrapLines = wrapLines,
            onToggleWrap = { wrapLines = !wrapLines },
            onCopy = {
                val text = copyableText ?: return@ReaderHeaderRow
                val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cm?.setPrimaryClip(ClipData.newPlainText(headerFileName, text))
                justCopied = true
                val isDocCopy = loadState is ReaderLoadState.MarkdownLoaded ||
                    (loadState is ReaderLoadState.DiffLoaded && viewMode == DocumentViewMode.RENDERED)
                onToast(if (isDocCopy) copiedDocToast else copiedDiffToast)
            },
            onDockToRightSplit = onDockToRightSplit,
            onDismiss = onDismiss.takeIf { !embeddedInDock }
        )

        surfaceProvider.ChromeDivider(skinTokens)

        anchor?.let { version ->
            ReviewVersionControls(request, version, historyOpen, selectedEvent, loadState is ReaderLoadState.MarkdownLoaded || loadState is ReaderLoadState.DiffLoaded, tokens,
                toggle = { historyOpen = !historyOpen },
                select = { selectedEvent = it; historyOpen = false; reloadNonce++ })
        }

        // Compact 2-segment mode switcher ONLY when applicable (Rendered | Raw)
        if (showModeSwitcher) {
            ReaderViewModeSegmentedBar(
                selectedMode = viewMode,
                tokens = tokens,
                onSelect = { viewMode = it }
            )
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
                } else if (viewMode == DocumentViewMode.RENDERED) {
                    ReaderMarkdownRenderedBody(
                        chunks = s.markdownChunks,
                        stableKey = "reader-doc:${request.sessionId}:${payload.fileName}:${payload.revision}",
                        truncated = payload.truncated,
                        night = tokens.night,
                        tokens = tokens,
                        onOpenExternalLink = { href -> SafeExternalLink.openExternalHttpsLink(ctx, href, onToast) },
                        modifier = Modifier.weight(1f)
                    )
                } else {
                    ReaderRawSourceBody(
                        prepared = s.prepared,
                        contentKey = "raw:${request.sessionId}:${payload.fileName}:${payload.revision}",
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
