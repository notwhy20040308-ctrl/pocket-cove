package com.lumi.agentpocket

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.webkit.WebView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.lumi.agentpocket.core.theme.LocalSessionNavigationController
import com.lumi.agentpocket.ui.components.controls.PocketSurface
import com.lumi.agentpocket.ui.components.sheet.PocketBottomSheetHost
import com.lumi.agentpocket.ui.contract.sheet.UiBottomSheetSpec
import com.lumi.agentpocket.ui.contract.sheet.UiSheetPreset
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.surface.UiSurfaceRole
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal sealed interface ReaderLoadState {
    data object Loading : ReaderLoadState
    data class DiffLoaded(
        val payload: FileDiffPayload,
        val prepared: PreparedDiffDocument,
        val markdownChunks: List<String>,
    ) : ReaderLoadState
    data class MarkdownLoaded(
        val payload: MarkdownDocPayload,
        val prepared: PreparedSourceDocument? = null,
        val markdownChunks: List<String>,
        val headings: List<MarkdownHeadingItem> = emptyList(),
    ) : ReaderLoadState
    data class Failed(
        val reason: ReaderUnavailableReason,
        val isDiff: Boolean,
        val detail: String = "",
        val errorCode: String = "",
    ) : ReaderLoadState
}

internal sealed interface MarkdownLocalDiffState {
    data object Idle : MarkdownLocalDiffState
    data object Loading : MarkdownLocalDiffState
    data class Ready(
        val prepared: PreparedDiffDocument,
        val added: Int,
        val removed: Int,
        val isReviewedBookmark: Boolean,
    ) : MarkdownLocalDiffState
    data object Unavailable : MarkdownLocalDiffState
}

internal class ReaderBackPressController {
    var onBackPress: (() -> Unit)? = null
}

/**
 * Skin-agnostic On-Demand Immersive Diff & Markdown Reader Sheet.
 *
 * - Presents through [PocketBottomSheetHost] (or the active auxiliary dock).
 * - Full-bleed frameless reading canvas with floating glass/paper top bar, reading progress hairline,
 *   overflow `···` options menu, auto-tucking bottom dock, and in-place Starred Document switching.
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
    onSwitchRequest: ((ReaderSheetRequest) -> Unit)? = null,
) {
    val dock = if (dockInChat) LocalShellAuxiliaryDock.current else null
    val splitCodeHost = LocalPadSplitCodeHost.current
    val starredHost = LocalStarredDocumentHost.current
    val boardHost = LocalProjectBoardHost.current
    val navController = LocalSessionNavigationController.current
    val toolChatResources = LocalToolChatResources.current
    val sessionResourcesFactory = LocalSessionResourcesFactory.current
    val skinTokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val readerTokens = rememberReaderSheetTokens()
    val backController = remember { ReaderBackPressController() }
    val body = key(request) {
        rememberAuxiliaryContent(docked = dock != null) {
            CompositionLocalProvider(
                LocalPadSplitCodeHost provides splitCodeHost,
                LocalStarredDocumentHost provides starredHost,
                LocalProjectBoardHost provides boardHost,
                LocalSessionNavigationController provides navController,
                LocalToolChatResources provides toolChatResources,
                LocalSessionResourcesFactory provides sessionResourcesFactory,
            ) {
                FileAndDiffReaderContent(
                    request = request,
                    paper = paper,
                    night = night,
                    palette = palette,
                    onToast = onToast,
                    onDismiss = onDismiss,
                    embeddedInDock = dock != null,
                    backController = if (dock == null) backController else null,
                    onSubmitReviewFeedback = onSubmitReviewFeedback,
                    onSwitchRequest = onSwitchRequest,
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
                interceptBackPress = true,
                onBackPress = { backController.onBackPress?.invoke() ?: onDismiss() },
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
    backController: ReaderBackPressController? = null,
    onSubmitReviewFeedback: ((String) -> Unit)? = null,
    onSwitchRequest: ((ReaderSheetRequest) -> Unit)? = null,
) {
    val ctx = LocalContext.current
    val density = LocalDensity.current
    val coroutineScope = rememberCoroutineScope()
    val skinTokens = LocalUiSkinTokens.current
    val splitCodeHost = LocalPadSplitCodeHost.current
    val starredHost = LocalStarredDocumentHost.current
    val boardHost = LocalProjectBoardHost.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val navController = LocalSessionNavigationController.current
    val tokens = rememberReaderSheetTokens()

    var activeRequest by remember(request) { mutableStateOf(request) }
    var htmlPageBackStack by remember(request) { mutableStateOf<List<ReaderSheetRequest>>(emptyList()) }
    val onDockToRightSplit: (() -> Unit)? = splitCodeHost?.let { host ->
        {
            host.openInRightSplit(activeRequest)
            onDismiss?.invoke()
        }
    }

    var loadState by remember(activeRequest) { mutableStateOf<ReaderLoadState>(ReaderLoadState.Loading) }
    var openedLightbox by remember(activeRequest) { mutableStateOf<OpenedRichMediaImage?>(null) }
    val inheritedSessionResources = LocalToolChatResources.current?.takeIf { it.parentSessionId == activeRequest.sessionId }
    val sessionResourcesFactory = LocalSessionResourcesFactory.current
    val sessionResources = remember(inheritedSessionResources, sessionResourcesFactory, activeRequest.sessionId) {
        inheritedSessionResources ?: sessionResourcesFactory?.invoke(activeRequest.sessionId)
    }
    val activeMarkdownRequest = activeRequest as? ReaderSheetRequest.MessageMarkdownDoc
    val activeBoardRequest = activeRequest as? ReaderSheetRequest.ProjectBoard
    var selectedEvent by remember(activeRequest) { mutableStateOf<String?>(null) }
    var historyOpen by remember(activeRequest) { mutableStateOf(false) }
    var anchor by remember(activeRequest) { mutableStateOf<ReaderVersion?>(null) }
    var bookmarkedEventId by remember(activeRequest) { mutableStateOf<String?>(null) }
    var reloadNonce by remember(activeRequest) { mutableIntStateOf(0) }
    var htmlViewportMode by remember(activeRequest) { mutableStateOf(HtmlReportViewportMode.MOBILE_FIT) }
    var htmlTextZoom by remember(activeRequest) { mutableIntStateOf(100) }
    var htmlImmersiveFullscreen by remember(activeRequest) { mutableStateOf(false) }
    var viewMode by remember(activeRequest) {
        mutableStateOf(
            when (activeRequest) {
                is ReaderSheetRequest.MessageMarkdownDoc,
                is ReaderSheetRequest.ProjectBoard -> DocumentViewMode.RENDERED
                is ReaderSheetRequest.ToolChildDiff -> DocumentViewMode.RAW
            },
        )
    }
    // Project Live Board runtime sync & offline state
    var boardEtag by remember(activeRequest) { mutableStateOf<String?>(null) }
    var boardDisplayedRevision by remember(activeRequest) { mutableStateOf("") }
    var boardMtimeMs by remember(activeRequest) { mutableStateOf(0L) }
    var boardTitleOverride by remember(activeRequest) { mutableStateOf("") }
    var boardOfflineSnapshot by remember(activeRequest) { mutableStateOf(false) }
    var boardMissingOfflineMedia by remember(activeRequest) { mutableStateOf(false) }
    var boardChecking by remember(activeRequest) { mutableStateOf(false) }
    var boardLastCheckedMs by remember(activeRequest) { mutableStateOf(0L) }
    var pendingBoardUpdate by remember(activeRequest) { mutableStateOf<PendingProjectBoardUpdate?>(null) }
    var activeHtmlWebViewRef by remember(activeRequest) { mutableStateOf<WebView?>(null) }
    var boardPinBusy by remember(activeRequest) { mutableStateOf(false) }
    val boardListState = boardHost?.controller?.uiState?.collectAsStateWithLifecycle()?.value

    val alreadyLatestToast = stringResource(R.string.project_board_already_latest)
    val truncatedKeepToast = stringResource(R.string.project_board_truncated_keep_snapshot)
    val boardRevokedDetail = stringResource(R.string.project_board_revoked_detail)
    val boardPinnedToastFmt = stringResource(R.string.project_board_pinned_toast)
    val boardUnpinnedToast = stringResource(R.string.project_board_unpinned_toast)
    val boardPinFailedFmt = stringResource(R.string.project_board_pin_failed_toast)
    val boardFeedbackDraftToast = stringResource(R.string.project_board_feedback_draft_ready)
    var wrapLines by remember(activeRequest) { mutableStateOf(true) }
    var justCopied by remember(activeRequest) { mutableStateOf(false) }

    // Heading outline jump, active section tracking, reading progress & auto-tucking bottom dock
    var outlineJumpNonce by remember(activeRequest) { mutableIntStateOf(0) }
    var outlineTargetChunk by remember(activeRequest) { mutableStateOf<Int?>(null) }
    var outlineTargetLine by remember(activeRequest) { mutableStateOf<Int?>(null) }
    var activeHeadingTitle by remember(activeRequest) { mutableStateOf<String?>(null) }
    var scrollProgress by remember(activeRequest, viewMode) { mutableFloatStateOf(0f) }
    var bottomDockVisible by remember(activeRequest) { mutableStateOf(true) }
    var reviewComposerExpanded by remember(activeRequest) { mutableStateOf(false) }
    var bookmarksSheetOpen by remember { mutableStateOf(false) }
    var topBarHeightPx by remember { mutableIntStateOf(0) }

    // Lazy local diff state for MessageMarkdownDoc 3rd tab (`变更`)
    var localDiffState by remember(activeRequest, selectedEvent) {
        mutableStateOf<MarkdownLocalDiffState>(MarkdownLocalDiffState.Idle)
    }

    LaunchedEffect(justCopied) {
        if (justCopied) {
            delay(1_400L)
            justCopied = false
        }
    }

    suspend fun syncProjectBoard(req: ReaderSheetRequest.ProjectBoard, manual: Boolean) {
        if (boardChecking) return
        val controller = boardHost?.controller
        val requestScope = controller?.currentScope()
        val capturedEpoch = if (controller != null && requestScope != null) {
            controller.currentRevocationEpoch(requestScope, req.boardId)
        } else {
            0L
        }
        boardChecking = true
        try {
            val ifNoneMatch = boardEtag?.takeIf { it.isNotBlank() }
            val res = if (controller != null && requestScope != null) {
                controller.fetchDocumentCoalesced(
                    requestScope = requestScope,
                    boardId = req.boardId,
                    subPath = req.subPath,
                    fallbackFileName = req.fileName,
                    ifNoneMatch = ifNoneMatch,
                )
            } else {
                withContext(Dispatchers.IO) {
                    PocketStore(ctx.applicationContext).use { store ->
                        fetchProjectBoardDocument(
                            context = ctx.applicationContext,
                            store = store,
                            boardId = req.boardId,
                            subPath = req.subPath,
                            fallbackFileName = req.fileName,
                            ifNoneMatch = ifNoneMatch,
                        )
                    }
                }
            }
            val latestScope = controller?.currentScope()
            if (requestScope != null && (latestScope == null || latestScope.storageKey != requestScope.storageKey)) {
                return
            }
            if (controller != null && requestScope != null &&
                controller.currentRevocationEpoch(requestScope, req.boardId) != capturedEpoch
            ) {
                return
            }
            boardLastCheckedMs = System.currentTimeMillis()
            when (res) {
                ProjectBoardDocumentResult.NotModified -> {
                    boardOfflineSnapshot = false
                    if (manual) {
                        onToast(alreadyLatestToast)
                    }
                }
                is ProjectBoardDocumentResult.Updated -> {
                    val alreadyShowing = loadState is ReaderLoadState.MarkdownLoaded
                    if (res.payload.truncated && alreadyShowing) {
                        boardOfflineSnapshot = false
                        onToast(truncatedKeepToast)
                        return
                    }
                    boardEtag = res.etag.ifBlank { boardEtag }
                    boardOfflineSnapshot = false
                    if (!alreadyShowing || res.contentRevision == boardDisplayedRevision) {
                        boardDisplayedRevision = res.contentRevision
                        boardMtimeMs = res.mtimeMs
                        if (res.boardTitle.isNotBlank()) boardTitleOverride = res.boardTitle
                        boardMissingOfflineMedia = false
                        pendingBoardUpdate = null
                        loadState = ReaderLoadState.MarkdownLoaded(
                            payload = res.payload,
                            prepared = null,
                            markdownChunks = emptyList(),
                            headings = emptyList(),
                        )
                    } else {
                        pendingBoardUpdate = PendingProjectBoardUpdate(
                            etag = res.etag,
                            contentRevision = res.contentRevision,
                            mtimeMs = res.mtimeMs,
                            payload = res.payload,
                            prepared = null,
                            boardTitle = res.boardTitle,
                        )
                    }
                    // Persist asynchronously AFTER updating UI state so first paint never blocks on disk I/O
                    if (controller != null && requestScope != null) {
                        controller.persistSnapshotAsync(
                            requestScope = requestScope,
                            boardId = req.boardId,
                            subPath = req.subPath,
                            updated = res,
                            capturedEpoch = capturedEpoch,
                        )
                    }
                }
                is ProjectBoardDocumentResult.Revoked -> {
                    pendingBoardUpdate = null
                    boardOfflineSnapshot = false
                    controller?.handleRevoked(req.boardId)
                    loadState = ReaderLoadState.Failed(
                        reason = ReaderUnavailableReason.NOT_FOUND_OR_UNSUPPORTED,
                        isDiff = false,
                        detail = res.detail.ifBlank { boardRevokedDetail },
                        errorCode = res.code,
                    )
                }
                is ProjectBoardDocumentResult.Unavailable -> {
                    if (loadState is ReaderLoadState.MarkdownLoaded) {
                        boardOfflineSnapshot = true
                    } else {
                        loadState = ReaderLoadState.Failed(
                            reason = res.reason,
                            isDiff = false,
                            detail = res.detail,
                            errorCode = res.errorCode,
                        )
                    }
                }
            }
        } finally {
            boardChecking = false
        }
    }

    LaunchedEffect(activeRequest, reloadNonce, selectedEvent) {
        val req = activeRequest
        if (req is ReaderSheetRequest.ProjectBoard) {
            localDiffState = MarkdownLocalDiffState.Idle
            anchor = null
            pendingBoardUpdate = null
            boardMissingOfflineMedia = false
            val controller = boardHost?.controller
            val cached = withContext(Dispatchers.IO) {
                val scope = controller?.currentScope()
                controller?.diskCache?.read(scope, req.boardId, req.subPath, req.fileName)
            }
            if (cached != null) {
                boardEtag = cached.etag.ifBlank { null }
                boardDisplayedRevision = cached.contentRevision
                boardMtimeMs = cached.mtimeMs
                if (cached.payload.title.isNotBlank()) boardTitleOverride = cached.payload.title
                boardOfflineSnapshot = true
                loadState = ReaderLoadState.MarkdownLoaded(
                    payload = cached.payload,
                    prepared = null,
                    markdownChunks = emptyList(),
                    headings = emptyList(),
                )
            } else {
                loadState = ReaderLoadState.Loading
            }
            syncProjectBoard(req, manual = false)
            return@LaunchedEffect
        }
        loadState = ReaderLoadState.Loading
        localDiffState = MarkdownLocalDiffState.Idle
        if (selectedEvent == null) anchor = null
        loadState = when (req) {
            is ReaderSheetRequest.ToolChildDiff -> {
                when (val res = fetchToolChildDiff(ctx.applicationContext, req, selectedEvent)) {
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
                            markdownChunks = mdChunks,
                        )
                    }
                    is DiffFetchResult.Unavailable -> ReaderLoadState.Failed(
                        reason = res.reason,
                        isDiff = true,
                        detail = res.detail,
                        errorCode = res.errorCode,
                    )
                }
            }
            is ReaderSheetRequest.MessageMarkdownDoc -> {
                when (val res = fetchMessageMarkdownDoc(ctx.applicationContext, req, selectedEvent)) {
                    is MarkdownDocFetchResult.Success -> {
                        anchor = res.payload.review
                        if (res.payload.isHtml) {
                            activeHeadingTitle = null
                            ReaderLoadState.MarkdownLoaded(
                                payload = res.payload,
                                prepared = null,
                                markdownChunks = emptyList(),
                                headings = emptyList(),
                            )
                        } else {
                            val (prepared, mdChunks, headings) = withContext(Dispatchers.Default) {
                                val sourceDoc = prepareSourceDocument(res.payload.content)
                                val (chunks, extractedHeadings) = splitMarkdownChunksWithOutline(res.payload.content)
                                Triple(sourceDoc, chunks, extractedHeadings)
                            }
                            activeHeadingTitle = headings.firstOrNull()?.title
                            ReaderLoadState.MarkdownLoaded(
                                payload = res.payload,
                                prepared = prepared,
                                markdownChunks = mdChunks,
                                headings = headings,
                            )
                        }
                    }
                    is MarkdownDocFetchResult.Unavailable -> ReaderLoadState.Failed(
                        reason = res.reason,
                        isDiff = false,
                        detail = res.detail,
                        errorCode = res.errorCode,
                    )
                }
            }
            is ReaderSheetRequest.ProjectBoard -> loadState
        }
    }

    // Lazily prepare RAW source lines ONLY when the user actually opens the RAW tab for HTML docs
    LaunchedEffect(activeRequest, viewMode, (loadState as? ReaderLoadState.MarkdownLoaded)?.payload?.content) {
        if (viewMode != DocumentViewMode.RAW) return@LaunchedEffect
        val loaded = loadState as? ReaderLoadState.MarkdownLoaded ?: return@LaunchedEffect
        if (loaded.prepared != null || loaded.payload.content.isBlank()) return@LaunchedEffect
        val prepared = withContext(Dispatchers.Default) {
            prepareSourceDocument(loaded.payload.content)
        }
        val current = loadState as? ReaderLoadState.MarkdownLoaded
        if (current != null && current.payload.content == loaded.payload.content && current.prepared == null) {
            loadState = current.copy(prepared = prepared)
        }
    }

    // Coalesced foreground RESUMED live sync (ON_RESUME + 30s interval, zero polling while backgrounded)
    LaunchedEffect(activeBoardRequest, lifecycleOwner) {
        val req = activeBoardRequest ?: return@LaunchedEffect
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            if (boardLastCheckedMs > 0L && System.currentTimeMillis() - boardLastCheckedMs >= 5_000L) {
                syncProjectBoard(req, manual = false)
            }
            while (true) {
                delay(30_000L)
                syncProjectBoard(req, manual = false)
            }
        }
    }

    // Load review bookmark for version history / mark-reviewed state
    LaunchedEffect(activeRequest, anchor) {
        val version = anchor
        if (version == null) {
            bookmarkedEventId = null
            return@LaunchedEffect
        }
        bookmarkedEventId = try {
            readerBookmark(ctx, version, false)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            null
        }
    }

    // Passively observe opened Markdown/HTML documents so cross-session opens attach as Executor & update lastOpenedAtMs
    LaunchedEffect(activeRequest, loadState, starredHost) {
        val host = starredHost ?: return@LaunchedEffect
        val mdReq = activeRequest as? ReaderSheetRequest.MessageMarkdownDoc ?: return@LaunchedEffect
        val loaded = loadState as? ReaderLoadState.MarkdownLoaded ?: return@LaunchedEffect
        val display = loaded.payload.displayPath
            .ifBlank { mdReq.fallbackPath }
            .ifBlank { loaded.payload.fileName }
            .ifBlank { mdReq.fileName }
        val name = extractFileBasename(display).ifBlank { mdReq.fileName }
        val docKey = buildStarredDocKey(display, name, mdReq.sessionId)
        val content = loaded.payload.content
        val hasMermaid = content.contains("```mermaid", ignoreCase = true) ||
            content.contains("```mmd", ignoreCase = true)
        val sessionTitle = if (mdReq.sessionId == navController.activeSessionId && navController.activeSessionTitle.isNotBlank()) {
            navController.activeSessionTitle
        } else {
            host.sessionTitleResolver(mdReq.sessionId)
        }
        host.store.observeMention(
            mention = SessionDocumentMention(
                docKey = docKey,
                fileName = name,
                displayPath = display,
                docKind = if (loaded.payload.isHtml) "html" else "markdown",
                sessionId = mdReq.sessionId,
                sessionTitle = sessionTitle,
                projectKey = navController.activeProjectKey,
                messageId = mdReq.messageId,
                refIndex = mdReq.refIndex,
                timestampMs = System.currentTimeMillis(),
            ),
            hasMermaid = hasMermaid,
            markOpened = true,
        )
    }

    val diffBaseTarget = remember(activeRequest, loadState, bookmarkedEventId) {
        val mdState = loadState as? ReaderLoadState.MarkdownLoaded
        if (activeRequest is ReaderSheetRequest.MessageMarkdownDoc && mdState != null) {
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
    LaunchedEffect(activeRequest, loadState, viewMode, diffBaseTarget) {
        if (viewMode != DocumentViewMode.DIFF) return@LaunchedEffect
        val mdReq = activeRequest as? ReaderSheetRequest.MessageMarkdownDoc ?: return@LaunchedEffect
        val mdState = loadState as? ReaderLoadState.MarkdownLoaded ?: return@LaunchedEffect
        val currentVersion = mdState.payload.review ?: return@LaunchedEffect
        val target = diffBaseTarget ?: return@LaunchedEffect

        localDiffState = MarkdownLocalDiffState.Loading
        val baseText = fetchMarkdownDiffBaseText(
            context = ctx.applicationContext,
            request = mdReq,
            currentVersion = currentVersion,
            baseTarget = target,
        )
        if (baseText == null) {
            localDiffState = MarkdownLocalDiffState.Unavailable
            return@LaunchedEffect
        }
        val (diffRes, preparedDiff) = withContext(Dispatchers.Default) {
            val built = UnifiedDiffBuilder.build(
                oldText = baseText,
                newText = mdState.payload.content,
                fileName = extractFileBasename(mdState.payload.fileName).ifBlank { mdReq.fileName },
            )
            val payload = FileDiffPayload(
                fileName = mdState.payload.fileName,
                op = "update",
                added = built.added,
                removed = built.removed,
                unifiedDiff = built.unifiedDiff,
                diffScope = "unified",
            )
            built to prepareDiffDocument(payload)
        }
        localDiffState = MarkdownLocalDiffState.Ready(
            prepared = preparedDiff,
            added = diffRes.added,
            removed = diffRes.removed,
            isReviewedBookmark = target.isReviewedBookmark,
        )
    }

    val rawDisplayPath = remember(activeRequest, loadState) {
        when (val s = loadState) {
            is ReaderLoadState.DiffLoaded -> s.payload.displayPath.ifBlank { s.payload.fileName }.ifBlank { activeRequest.fileName }
            is ReaderLoadState.MarkdownLoaded -> s.payload.displayPath.ifBlank { s.payload.fileName }.ifBlank { activeRequest.fileName }
            else -> when (val req = activeRequest) {
                is ReaderSheetRequest.MessageMarkdownDoc -> req.fallbackPath.ifBlank { req.fileName }
                is ReaderSheetRequest.ProjectBoard -> req.displayPath.ifBlank { req.fileName }
                is ReaderSheetRequest.ToolChildDiff -> req.fileName
            }
        }
    }

    val headerFileName = remember(rawDisplayPath, activeRequest, loadState, boardTitleOverride) {
        val candidate = when (val req = activeRequest) {
            is ReaderSheetRequest.ProjectBoard -> boardTitleOverride
                .ifBlank { req.boardTitle }
                .ifBlank { (loadState as? ReaderLoadState.MarkdownLoaded)?.payload?.title.orEmpty() }
                .ifBlank { extractFileBasename(rawDisplayPath) }
            else -> when (val s = loadState) {
                is ReaderLoadState.MarkdownLoaded -> s.payload.title.ifBlank { extractFileBasename(rawDisplayPath) }
                else -> extractFileBasename(rawDisplayPath)
            }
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

    val starredRecords = starredHost?.store?.records?.value.orEmpty()
    val currentDocKey = remember(activeMarkdownRequest, rawDisplayPath, headerFileName) {
        activeMarkdownRequest?.let { req ->
            buildStarredDocKey(
                displayPath = rawDisplayPath.ifBlank { req.fallbackPath },
                fileName = extractFileBasename(rawDisplayPath).ifBlank { req.fileName },
                sessionId = req.sessionId,
            )
        }
    }
    val currentStarredRecord = remember(starredRecords, currentDocKey, rawDisplayPath) {
        if (currentDocKey == null) null
        else StarredDocumentReducer.findByKeyOrPath(starredRecords, currentDocKey, rawDisplayPath)
    }
    val isCurrentDocStarred = currentStarredRecord != null
    val currentHostSessionId = navController.activeSessionId?.takeIf { it.isNotBlank() }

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
                    (s.prepared?.copyableText ?: s.payload.content).takeIf { it.isNotEmpty() }
                }
            }
            else -> null
        }
    }

    val copiedDiffToast = stringResource(R.string.chat_reader_copied_diff_toast)
    val copiedDocToast = stringResource(R.string.chat_reader_copied_doc_toast)
    val starredToast = stringResource(R.string.chat_reader_starred_toast)
    val unstarredToast = stringResource(R.string.chat_reader_unstarred_toast)
    val markFailedToast = stringResource(R.string.file_review_mark_failed)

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
            DocumentViewMode.RAW -> s.prepared?.lines?.isNotEmpty() == true || s.payload.content.isNotBlank()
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

    fun handleReaderFallbackBack(allowDismissSheet: Boolean) {
        if (htmlImmersiveNow) {
            htmlImmersiveFullscreen = false
            return
        }
        val previous = htmlPageBackStack.lastOrNull()
        if (previous != null) {
            htmlPageBackStack = htmlPageBackStack.dropLast(1)
            activeRequest = previous
            return
        }
        if (allowDismissSheet) {
            onDismiss?.invoke()
        }
    }

    fun handleReaderSystemBack(allowDismissSheet: Boolean) {
        if (openedLightbox != null) {
            openedLightbox = null
            return
        }
        if (ActiveChildLightboxTracker.isOpenOrRecentlyDismissed()) {
            return
        }
        if (bookmarksSheetOpen) {
            bookmarksSheetOpen = false
            return
        }
        if (historyOpen) {
            historyOpen = false
            return
        }
        if (reviewComposerExpanded) {
            reviewComposerExpanded = false
            return
        }
        val webView = if (isHtmlRenderedActive) activeHtmlWebViewRef else null
        if (webView != null) {
            coroutineScope.launch(Dispatchers.Main.immediate) {
                val closedInnerOverlay = tryCloseHtmlOverlayInWebView(webView)
                if (!closedInnerOverlay) {
                    handleReaderFallbackBack(allowDismissSheet = allowDismissSheet)
                }
            }
            return
        }
        handleReaderFallbackBack(allowDismissSheet = allowDismissSheet)
    }

    if (backController != null) {
        SideEffect {
            backController.onBackPress = { handleReaderSystemBack(allowDismissSheet = true) }
        }
        DisposableEffect(backController) {
            onDispose {
                backController.onBackPress = null
            }
        }
    } else {
        BackHandler(
            enabled = openedLightbox != null ||
                bookmarksSheetOpen ||
                historyOpen ||
                reviewComposerExpanded ||
                htmlImmersiveNow ||
                htmlPageBackStack.isNotEmpty(),
        ) {
            handleReaderSystemBack(allowDismissSheet = false)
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

    // Only expose review feedback when viewing a Markdown doc owned by the active session
    val reviewSessionOwnerId = currentHostSessionId ?: request.sessionId
    val effectiveReviewFeedback: ((String) -> Unit)? = onSubmitReviewFeedback?.takeIf {
        activeRequest is ReaderSheetRequest.MessageMarkdownDoc &&
            loadState is ReaderLoadState.MarkdownLoaded &&
            activeRequest.sessionId == reviewSessionOwnerId
    }
    val reviewFileName = remember(rawDisplayPath, headerFileName) {
        extractFileBasename(rawDisplayPath).ifBlank { headerFileName }
    }

    val jumpToSession: (String) -> Unit = { targetSessionId ->
        val jumped = starredHost?.onJumpToSession?.invoke(targetSessionId) == true ||
            navController.onOpenSessionById(targetSessionId)
        if (jumped) {
            onDismiss?.invoke()
        }
    }

    val plannerJumpTarget = currentStarredRecord?.plannerSession?.takeIf { planner ->
        planner.sessionId != currentHostSessionId
    }
    val plannerJumpLabel = remember(plannerJumpTarget, starredHost) {
        if (plannerJumpTarget == null) {
            null
        } else {
            starredHost?.sessionTitleResolver?.invoke(plannerJumpTarget.sessionId)
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: plannerJumpTarget.sessionTitle.trim().takeIf { it.isNotEmpty() }
        }
    }

    val currentBoardSummary = remember(activeBoardRequest, boardListState, boardTitleOverride, boardMtimeMs, boardDisplayedRevision) {
        val req = activeBoardRequest ?: return@remember null
        boardListState?.boards?.firstOrNull { it.boardId == req.boardId }
            ?: ProjectBoardSummary(
                boardId = req.boardId,
                projectId = req.projectId,
                title = boardTitleOverride.ifBlank { req.boardTitle },
                displayPath = req.displayPath,
                sourceSessionId = req.sourceSessionId,
                feedbackSessionId = req.feedbackSessionId,
                pinned = true,
                available = true,
                reason = "",
                truncated = false,
                mtimeMs = boardMtimeMs,
                byteLength = 0L,
                contentRevision = boardDisplayedRevision,
                bindingGeneration = 1,
                coverMedia = null,
                updatedAtMs = boardMtimeMs,
            )
    }
    val matchedBoardForDoc = remember(activeMarkdownRequest, rawDisplayPath, boardListState) {
        if (activeMarkdownRequest == null) null
        else boardHost?.controller?.findBoardByDisplayPath(rawDisplayPath)
    }
    val canPinAsBoard = boardHost != null && (
        activeBoardRequest != null ||
            (activeMarkdownRequest != null && isHtmlDocument && !isReaderDemoSession(activeMarkdownRequest.sessionId))
        )
    val isPinnedAsBoard = activeBoardRequest != null || matchedBoardForDoc != null
    val boardFeedbackTarget = remember(currentBoardSummary, boardHost) {
        currentBoardSummary?.let { boardHost?.resolveFeedbackTarget?.invoke(it) }
    }
    val boardStatusSubtitle = if (activeBoardRequest != null) {
        val ts = formatBoardShortTimestamp(boardMtimeMs)
        when {
            boardChecking && loadState !is ReaderLoadState.MarkdownLoaded ->
                stringResource(R.string.project_board_checking_update)
            boardOfflineSnapshot && boardMissingOfflineMedia && ts.isNotEmpty() ->
                stringResource(R.string.project_board_offline_partial_media, ts)
            boardOfflineSnapshot && ts.isNotEmpty() ->
                stringResource(R.string.project_board_offline_snapshot, ts)
            ts.isNotEmpty() ->
                stringResource(R.string.project_board_updated_at, ts)
            else -> null
        }
    } else {
        null
    }

    val canShowBottomDock = !htmlImmersiveNow && (
        activeBoardRequest != null ||
            starredHost != null ||
            plannerJumpTarget != null ||
            effectiveReviewFeedback != null
        )

    val topBarClearanceDp = remember(topBarHeightPx, density, htmlImmersiveNow) {
        when {
            htmlImmersiveNow -> 0.dp
            topBarHeightPx > 0 -> with(density) { topBarHeightPx.toDp() } + 8.dp
            else -> 66.dp
        }
    }
    val bottomDockClearanceDp = if (canShowBottomDock) 82.dp else 16.dp
    val showHeadingSubtitle = scrollProgress > 0.015f ||
        (activeHeadingTitle != null && activeHeadingTitle != activeHeadings.firstOrNull()?.title)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .fillMaxHeight(),
    ) {
        // Layer 1: Full-bleed reading canvas
        when (val s = loadState) {
            ReaderLoadState.Loading -> {
                ReaderLoadingBody(
                    tokens = tokens,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(top = topBarClearanceDp, bottom = 12.dp, start = 12.dp, end = 12.dp),
                )
            }
            is ReaderLoadState.Failed -> {
                ReaderUnavailableBody(
                    reason = s.reason,
                    isDiff = s.isDiff,
                    detail = s.detail,
                    errorCode = s.errorCode,
                    tokens = tokens,
                    onRetry = { reloadNonce++ },
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(top = topBarClearanceDp, bottom = 12.dp, start = 12.dp, end = 12.dp),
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
                        stableKey = "reader-diff-md:${activeRequest.sessionId}:${payload.fileName}",
                        truncated = payload.truncated,
                        night = tokens.night,
                        tokens = tokens,
                        onOpenExternalLink = { href -> SafeExternalLink.openExternalHttpsLink(ctx, href, onToast) },
                        topPadding = topBarClearanceDp,
                        bottomPadding = bottomDockClearanceDp,
                        onScrollProgressChanged = { scrollProgress = it },
                        onVerticalScrollDirectionChanged = { scrollingDown ->
                            if (!reviewComposerExpanded) bottomDockVisible = !scrollingDown
                        },
                        onCanvasTap = { bottomDockVisible = true },
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    ReaderDiffBody(
                        prepared = s.prepared,
                        contentKey = "diff:${activeRequest.sessionId}:${payload.fileName}:${payload.diffScope}",
                        truncated = payload.truncated,
                        wrapLines = wrapLines,
                        tokens = tokens,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(top = topBarClearanceDp, bottom = 10.dp, start = 10.dp, end = 10.dp),
                    )
                }
            }
            is ReaderLoadState.MarkdownLoaded -> {
                val payload = s.payload
                if (payload.content.isBlank()) {
                    ReaderEmptyNote(
                        message = stringResource(R.string.chat_reader_empty_doc),
                        tokens = tokens,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(top = topBarClearanceDp, bottom = 12.dp),
                    )
                } else when (viewMode) {
                    DocumentViewMode.RENDERED -> {
                        var renewedEmbeddedMedia by remember(activeRequest, selectedEvent, reloadNonce, payload.revision) {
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
                                        selectedEvent,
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
                            activeRequest,
                            selectedEvent,
                            reloadNonce,
                            payload.revision,
                            payload.isHtml,
                        ) {
                            when {
                                payload.isHtml && activeBoardRequest != null -> {
                                    val bReq = activeBoardRequest
                                    DocumentDynamicMediaResolver(
                                        fetchRef = { relativeTarget ->
                                            PocketStore(ctx.applicationContext).use { store ->
                                                fetchProjectBoardMediaRef(
                                                    context = ctx.applicationContext,
                                                    store = store,
                                                    boardId = bReq.boardId,
                                                    relativeTarget = relativeTarget,
                                                    subPath = bReq.subPath,
                                                )
                                            }
                                        },
                                    )
                                }
                                payload.isHtml && activeMarkdownRequest != null && !isReaderDemoSession(activeRequest.sessionId) -> {
                                    DocumentDynamicMediaResolver(
                                        fetchRef = { relativeTarget ->
                                            fetchDocumentMediaRef(ctx.applicationContext, activeMarkdownRequest, relativeTarget)
                                        },
                                    )
                                }
                                else -> null
                            }
                        }
                        val mediaHost = remember(
                            activeRequest.sessionId,
                            payload.fileName,
                            payload.revision,
                            effectiveMedia,
                            docResources,
                            dynamicResolver,
                        ) {
                            if (docResources != null && (effectiveMedia.first.isNotEmpty() || dynamicResolver != null)) {
                                MarkdownRichMediaHost(
                                    sessionId = activeRequest.sessionId,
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
                            val activeSubPath = activeMarkdownRequest?.subPath
                                ?: activeBoardRequest?.subPath
                                ?: ""
                            val effectiveHtmlRevision = payload.revision.ifBlank { boardDisplayedRevision }
                            ReaderHtmlViewport(
                                rawHtml = payload.content,
                                stableKey = "reader-html:${activeRequest.sessionId}:${payload.fileName}:$activeSubPath:$effectiveHtmlRevision:${payload.review?.content.orEmpty()}",
                                truncated = payload.truncated,
                                displayPath = payload.displayPath.ifBlank { payload.fileName },
                                viewportMode = htmlViewportMode,
                                textZoomPercent = htmlTextZoom,
                                immersiveFullscreen = htmlImmersiveNow,
                                onExitFullscreen = { htmlImmersiveFullscreen = false },
                                embeddedAssets = payload.embeddedAssets,
                                mediaHost = mediaHost,
                                onWebViewChanged = { wv -> activeHtmlWebViewRef = wv },
                                onContentRendered = if (activeBoardRequest != null && effectiveHtmlRevision.isNotBlank()) {
                                    {
                                        boardHost?.controller?.markDisplayed(
                                            activeBoardRequest.boardId,
                                            effectiveHtmlRevision,
                                        )
                                    }
                                } else {
                                    null
                                },
                                onMediaAssetMissing = if (activeBoardRequest != null) {
                                    { _ ->
                                        if (boardOfflineSnapshot) {
                                            boardMissingOfflineMedia = true
                                        }
                                    }
                                } else {
                                    null
                                },
                                onOpenDocumentPage = when {
                                    activeBoardRequest != null -> {
                                        val bReq = activeBoardRequest
                                        { relativeTarget: String ->
                                            val nextSubPath = combineHtmlSubPath(
                                                currentSubPath = bReq.subPath,
                                                relativeTarget = relativeTarget,
                                            )
                                            if (nextSubPath != null) {
                                                val nextReq = bReq.copy(
                                                    subPath = normalizeBoardSubPath(nextSubPath),
                                                    fileName = extractFileBasename(nextSubPath).ifBlank { relativeTarget },
                                                )
                                                if (nextReq != bReq) {
                                                    htmlPageBackStack = (htmlPageBackStack + bReq).takeLast(12)
                                                    activeRequest = nextReq
                                                }
                                            }
                                        }
                                    }
                                    activeMarkdownRequest != null && !isReaderDemoSession(activeRequest.sessionId) -> {
                                        { relativeTarget: String ->
                                            val nextSubPath = combineHtmlSubPath(
                                                currentSubPath = activeMarkdownRequest.subPath,
                                                relativeTarget = relativeTarget,
                                            )
                                            if (nextSubPath != null) {
                                                val nextReq = activeMarkdownRequest.copy(
                                                    subPath = nextSubPath,
                                                    fileName = extractFileBasename(nextSubPath).ifBlank { relativeTarget },
                                                )
                                                if (nextReq != activeMarkdownRequest) {
                                                    htmlPageBackStack = (htmlPageBackStack + activeMarkdownRequest).takeLast(12)
                                                    activeRequest = nextReq
                                                }
                                            }
                                        }
                                    }
                                    else -> null
                                },
                                onOpenExternalLink = { href -> SafeExternalLink.openExternalHttpsLink(ctx, href, onToast) },
                                onSwitchToRaw = {
                                    htmlImmersiveFullscreen = false
                                    viewMode = DocumentViewMode.RAW
                                },
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(top = topBarClearanceDp),
                            )
                        } else {
                            CompositionLocalProvider(LocalMarkdownRichMedia provides mediaHost) {
                                ReaderMarkdownRenderedBody(
                                    chunks = s.markdownChunks,
                                    stableKey = "reader-doc:${activeRequest.sessionId}:${payload.fileName}:${payload.revision}",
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
                                    topPadding = topBarClearanceDp,
                                    bottomPadding = bottomDockClearanceDp,
                                    onScrollProgressChanged = { scrollProgress = it },
                                    onVerticalScrollDirectionChanged = { scrollingDown ->
                                        if (!reviewComposerExpanded) bottomDockVisible = !scrollingDown
                                    },
                                    onCanvasTap = { bottomDockVisible = true },
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }
                        }
                        val activeLightbox = openedLightbox
                        if (activeLightbox != null && docResources != null) {
                            RichMediaLightboxDialog(
                                item = activeLightbox,
                                resources = docResources,
                                onDismiss = { openedLightbox = null },
                            )
                        }
                    }
                    DocumentViewMode.RAW -> {
                        val preparedRaw = s.prepared
                        if (preparedRaw == null) {
                            ReaderLoadingBody(
                                tokens = tokens,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(top = topBarClearanceDp, bottom = 10.dp, start = 10.dp, end = 10.dp),
                            )
                        } else {
                            ReaderRawSourceBody(
                                prepared = preparedRaw,
                                contentKey = "raw:${activeRequest.sessionId}:${payload.fileName}:${payload.revision}",
                                truncated = payload.truncated,
                                wrapLines = wrapLines,
                                tokens = tokens,
                                jumpToLineIndex = outlineTargetLine,
                                jumpNonce = outlineJumpNonce,
                                onFirstVisibleLineChanged = { visibleLine ->
                                    val matched = s.headings.lastOrNull { it.lineIndex <= visibleLine }
                                    if (matched != null) activeHeadingTitle = matched.title
                                },
                                topPadding = 6.dp,
                                bottomPadding = if (canShowBottomDock) 72.dp else 10.dp,
                                onScrollProgressChanged = { scrollProgress = it },
                                onVerticalScrollDirectionChanged = { scrollingDown ->
                                    if (!reviewComposerExpanded) bottomDockVisible = !scrollingDown
                                },
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(top = topBarClearanceDp, bottom = 10.dp, start = 10.dp, end = 10.dp),
                            )
                        }
                    }
                    DocumentViewMode.DIFF -> {
                        when (val diff = localDiffState) {
                            MarkdownLocalDiffState.Idle,
                            MarkdownLocalDiffState.Loading -> {
                                ReaderEmptyNote(
                                    message = stringResource(R.string.chat_reader_diff_loading),
                                    tokens = tokens,
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(top = topBarClearanceDp),
                                )
                            }
                            MarkdownLocalDiffState.Unavailable -> {
                                ReaderEmptyNote(
                                    message = stringResource(R.string.chat_reader_diff_unavailable),
                                    tokens = tokens,
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(top = topBarClearanceDp),
                                )
                            }
                            is MarkdownLocalDiffState.Ready -> {
                                Column(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(top = topBarClearanceDp, bottom = 10.dp, start = 10.dp, end = 10.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 2.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Text(
                                            text = stringResource(
                                                if (diff.isReviewedBookmark) R.string.chat_reader_diff_vs_reviewed
                                                else R.string.chat_reader_diff_vs_previous,
                                            ),
                                            fontSize = 11.sp,
                                            color = tokens.inkSecondary,
                                        )
                                        if (diff.added > 0 || diff.removed > 0) {
                                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                Text(
                                                    text = "+${diff.added}",
                                                    fontSize = 11.sp,
                                                    fontFamily = FontFamily.Monospace,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = tokens.addedAccent,
                                                )
                                                Text(
                                                    text = "-${diff.removed}",
                                                    fontSize = 11.sp,
                                                    fontFamily = FontFamily.Monospace,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = tokens.removedAccent,
                                                )
                                            }
                                        }
                                    }
                                    if (diff.prepared.lines.isEmpty()) {
                                        ReaderEmptyNote(
                                            message = stringResource(R.string.chat_reader_diff_no_changes),
                                            tokens = tokens,
                                            modifier = Modifier.weight(1f),
                                        )
                                    } else {
                                        ReaderDiffBody(
                                            prepared = diff.prepared,
                                            contentKey = "md-diff:${activeRequest.sessionId}:${payload.fileName}:${payload.revision}",
                                            truncated = payload.truncated,
                                            wrapLines = wrapLines,
                                            tokens = tokens,
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Layer 2: Single-row floating glass/paper top bar + expandable version history drawer
        if (!htmlImmersiveNow) {
            Column(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .padding(
                        start = 10.dp,
                        end = 10.dp,
                        top = if (embeddedInDock) 6.dp else 2.dp,
                    ),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                ReaderFloatingTopBar(
                    fileName = headerFileName,
                    parentDirSubtitle = parentDirSubtitle,
                    onNavigateBack = if (htmlPageBackStack.isNotEmpty()) {
                        {
                            val previous = htmlPageBackStack.lastOrNull()
                            if (previous != null) {
                                htmlPageBackStack = htmlPageBackStack.dropLast(1)
                                activeRequest = previous
                            }
                        }
                    } else {
                        null
                    },
                    activeHeadingTitle = activeHeadingTitle,
                    scrollProgress = scrollProgress,
                    showHeadingSubtitle = showHeadingSubtitle,
                    request = activeRequest,
                    loadState = loadState,
                    tokens = tokens,
                    canStar = activeMarkdownRequest != null && starredHost != null,
                    isStarred = isCurrentDocStarred,
                    onToggleStar = {
                        val host = starredHost ?: return@ReaderFloatingTopBar
                        val mdReq = activeMarkdownRequest ?: return@ReaderFloatingTopBar
                        val loaded = loadState as? ReaderLoadState.MarkdownLoaded
                        val display = rawDisplayPath.ifBlank { mdReq.fallbackPath }.ifBlank { mdReq.fileName }
                        val name = extractFileBasename(display).ifBlank { mdReq.fileName }
                        val key = buildStarredDocKey(display, name, mdReq.sessionId)
                        val hasMermaid = loaded?.payload?.content?.let {
                            it.contains("```mermaid", ignoreCase = true) || it.contains("```mmd", ignoreCase = true)
                        } ?: false
                        val title = if (mdReq.sessionId == navController.activeSessionId && navController.activeSessionTitle.isNotBlank()) {
                            navController.activeSessionTitle
                        } else {
                            host.sessionTitleResolver(mdReq.sessionId)
                        }
                        val mention = SessionDocumentMention(
                            docKey = key,
                            fileName = name,
                            displayPath = display,
                            docKind = if (loaded?.payload?.isHtml == true || isHtmlFileName(name)) "html" else "markdown",
                            sessionId = mdReq.sessionId,
                            sessionTitle = title,
                            projectKey = navController.activeProjectKey,
                            messageId = mdReq.messageId,
                            refIndex = mdReq.refIndex,
                            timestampMs = System.currentTimeMillis(),
                        )
                        val nowStarred = host.store.toggleStar(mention = mention, hasMermaid = hasMermaid)
                        onToast(if (nowStarred) starredToast else unstarredToast)
                    },
                    headings = activeHeadings,
                    onJumpToHeading = { heading ->
                        activeHeadingTitle = heading.title
                        outlineTargetChunk = heading.chunkIndex
                        outlineTargetLine = heading.lineIndex
                        outlineJumpNonce++
                    },
                    viewMode = viewMode,
                    showModeSwitcher = showModeSwitcher,
                    showDiffTab = showDiffTab,
                    onSelectViewMode = { nextMode ->
                        viewMode = nextMode
                        if (nextMode != DocumentViewMode.RENDERED) {
                            htmlImmersiveFullscreen = false
                        }
                    },
                    version = anchor,
                    versionAvailable = versionAvailable,
                    historyOpen = historyOpen,
                    selectedEvent = selectedEvent,
                    isVersionReviewed = anchor != null && bookmarkedEventId == anchor?.event,
                    onToggleHistory = { historyOpen = !historyOpen },
                    onMarkReviewed = {
                        val version = anchor ?: return@ReaderFloatingTopBar
                        if (bookmarkedEventId == version.event) return@ReaderFloatingTopBar
                        coroutineScope.launch {
                            try {
                                bookmarkedEventId = readerBookmark(ctx, version, true)
                            } catch (cancel: CancellationException) {
                                throw cancel
                            } catch (_: Exception) {
                                onToast(markFailedToast)
                            }
                        }
                    },
                    onSelectLatestVersion = {
                        selectedEvent = null
                        historyOpen = false
                        reloadNonce++
                    },
                    copyEnabled = copyableText != null,
                    justCopied = justCopied,
                    onCopy = {
                        val text = copyableText ?: return@ReaderFloatingTopBar
                        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cm?.setPrimaryClip(ClipData.newPlainText(headerFileName, text))
                        justCopied = true
                        val isDocCopy = (loadState is ReaderLoadState.MarkdownLoaded && viewMode != DocumentViewMode.DIFF) ||
                            (loadState is ReaderLoadState.DiffLoaded && viewMode == DocumentViewMode.RENDERED)
                        onToast(if (isDocCopy) copiedDocToast else copiedDiffToast)
                    },
                    showWrapToggle = showWrapToggle,
                    wrapLines = wrapLines,
                    onToggleWrapLines = { wrapLines = !wrapLines },
                    onApprovePlan = effectiveReviewFeedback?.let { submit ->
                        { submit(formatReviewApprovalMessage(reviewFileName)) }
                    },
                    onDockToRightSplit = onDockToRightSplit,
                    isHtmlRenderedActive = isHtmlRenderedActive,
                    htmlViewportMode = htmlViewportMode,
                    htmlTextZoom = htmlTextZoom,
                    onToggleHtmlViewport = {
                        htmlViewportMode = if (htmlViewportMode == HtmlReportViewportMode.DESKTOP_PANORAMA) {
                            HtmlReportViewportMode.MOBILE_FIT
                        } else {
                            HtmlReportViewportMode.DESKTOP_PANORAMA
                        }
                    },
                    onCycleHtmlTextZoom = {
                        htmlTextZoom = nextHtmlReportTextZoom(htmlTextZoom)
                    },
                    onEnterHtmlFullscreen = {
                        htmlImmersiveFullscreen = true
                    },
                    deltaBadgeText = deltaBadgeText,
                    statusSubtitleOverride = boardStatusSubtitle,
                    onRefreshBoard = activeBoardRequest?.let { bReq ->
                        {
                            coroutineScope.launch {
                                syncProjectBoard(bReq, manual = true)
                            }
                        }
                    },
                    isRefreshingBoard = boardChecking,
                    canPinAsBoard = canPinAsBoard,
                    isPinnedAsBoard = isPinnedAsBoard,
                    boardPinBusy = boardPinBusy,
                    onTogglePinAsBoard = if (canPinAsBoard && boardHost != null) {
                        {
                            coroutineScope.launch {
                                boardPinBusy = true
                                try {
                                    val unbindTargetId = activeBoardRequest?.boardId ?: matchedBoardForDoc?.boardId
                                    if (unbindTargetId != null) {
                                        boardHost.controller.unbindBoard(unbindTargetId)
                                            .onSuccess {
                                                onToast(boardUnpinnedToast)
                                                if (activeBoardRequest != null) {
                                                    onDismiss?.invoke()
                                                }
                                            }
                                            .onFailure { err ->
                                                onToast(String.format(boardPinFailedFmt, err.message ?: ""))
                                            }
                                    } else if (activeMarkdownRequest != null) {
                                        boardHost.controller.bindFromDocument(
                                            request = activeMarkdownRequest,
                                            title = headerFileName,
                                        ).onSuccess { bound ->
                                            onToast(String.format(boardPinnedToastFmt, bound.title))
                                        }.onFailure { err ->
                                            onToast(String.format(boardPinFailedFmt, err.message ?: ""))
                                        }
                                    }
                                } finally {
                                    boardPinBusy = false
                                }
                            }
                        }
                    } else {
                        null
                    },
                    onDismiss = onDismiss.takeIf { !embeddedInDock },
                    modifier = Modifier.onSizeChanged { sz ->
                        if (sz.height > 0 && sz.height != topBarHeightPx) {
                            topBarHeightPx = sz.height
                        }
                    },
                )

                anchor?.let { version ->
                    if (historyOpen && versionAvailable) {
                        PocketSurface(
                            role = UiSurfaceRole.CHROME,
                            shape = skinTokens.shapes.card,
                            tint = skinTokens.colors.accent,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Box(modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)) {
                                ReviewVersionHistoryDrawer(
                                    request = activeRequest,
                                    version = version,
                                    bookmarkedEventId = bookmarkedEventId,
                                    tokens = tokens,
                                    select = {
                                        selectedEvent = it
                                        historyOpen = false
                                        reloadNonce++
                                    },
                                )
                            }
                        }
                    }
                }

                val pendingUpdate = pendingBoardUpdate
                if (activeBoardRequest != null && pendingUpdate != null) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        ProjectBoardPendingUpdatePill(
                            visible = true,
                            mtimeMs = pendingUpdate.mtimeMs,
                            onApplyUpdate = {
                                boardEtag = pendingUpdate.etag.ifBlank { boardEtag }
                                boardDisplayedRevision = pendingUpdate.contentRevision
                                boardMtimeMs = pendingUpdate.mtimeMs
                                if (pendingUpdate.boardTitle.isNotBlank()) {
                                    boardTitleOverride = pendingUpdate.boardTitle
                                }
                                boardOfflineSnapshot = false
                                boardMissingOfflineMedia = false
                                loadState = ReaderLoadState.MarkdownLoaded(
                                    payload = pendingUpdate.payload,
                                    prepared = pendingUpdate.prepared,
                                    markdownChunks = emptyList(),
                                    headings = emptyList(),
                                )
                                pendingBoardUpdate = null
                            },
                        )
                    }
                }
            }
        }

        // Layer 3: Auto-tucking floating glass/paper bottom pill
        if (canShowBottomDock) {
            if (activeBoardRequest != null) {
                ProjectBoardFloatingBottomDock(
                    visible = bottomDockVisible,
                    feedbackTarget = boardFeedbackTarget,
                    onJumpFeedback = if (currentBoardSummary != null && boardFeedbackTarget != null && boardHost != null) {
                        {
                            coroutineScope.launch {
                                val extracted = extractBoardFeedbackContextFromWebView(activeHtmlWebViewRef)
                                val fbCtx = BoardFeedbackContext(
                                    boardTitle = headerFileName,
                                    projectId = currentBoardSummary.projectId,
                                    contentRevision = boardDisplayedRevision.ifBlank { currentBoardSummary.contentRevision },
                                    anchorTitle = extracted.anchorTitle,
                                    mediaTitle = extracted.mediaTitle,
                                    mediaTimeSec = extracted.mediaTimeSec,
                                )
                                val opened = boardHost.onOpenFeedbackDraft(
                                    currentBoardSummary,
                                    boardFeedbackTarget,
                                    fbCtx,
                                )
                                if (opened) {
                                    onToast(boardFeedbackDraftToast)
                                    onDismiss?.invoke()
                                }
                            }
                        }
                    } else {
                        null
                    },
                    onEnterFullscreen = if (isHtmlRenderedActive) {
                        { htmlImmersiveFullscreen = true }
                    } else {
                        null
                    },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 12.dp),
                )
            } else {
                ReaderFloatingBottomDock(
                    visible = bottomDockVisible,
                    fileName = reviewFileName,
                    activeSectionTitle = activeHeadingTitle,
                    tokens = tokens,
                    starredCount = starredRecords.size,
                    onOpenBookmarks = if (starredHost != null) {
                        { bookmarksSheetOpen = true }
                    } else {
                        null
                    },
                    plannerSessionTitle = plannerJumpLabel,
                    onJumpToPlanner = plannerJumpTarget?.let { planner ->
                        { jumpToSession(planner.sessionId) }
                    },
                    onSubmitFeedback = effectiveReviewFeedback,
                    onComposerExpandedChanged = { expanded ->
                        reviewComposerExpanded = expanded
                        if (expanded) bottomDockVisible = true
                    },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 12.dp),
                )
            }
        }

        // Layer 4: In-place Starred Documents quick-switch modal sheet
        if (bookmarksSheetOpen && starredHost != null) {
            StarredDocumentsModalSheet(
                activeDocKey = currentStarredRecord?.docKey ?: currentDocKey,
                activeSessionId = currentHostSessionId,
                onOpenDoc = { nextDoc ->
                    bookmarksSheetOpen = false
                    if (nextDoc != activeRequest) {
                        htmlPageBackStack = emptyList()
                        activeRequest = nextDoc
                        onSwitchRequest?.invoke(nextDoc)
                    }
                },
                onJumpToSession = { targetSessionId ->
                    bookmarksSheetOpen = false
                    jumpToSession(targetSessionId)
                },
                onDismiss = { bookmarksSheetOpen = false },
                onToast = onToast,
            )
        }
    }
}
