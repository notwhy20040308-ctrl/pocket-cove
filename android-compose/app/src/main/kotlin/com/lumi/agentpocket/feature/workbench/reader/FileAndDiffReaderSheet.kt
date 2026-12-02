package com.lumi.agentpocket

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.rememberScrollableState
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.capsule.ContinuousCapsule
import com.kyant.capsule.ContinuousRoundedRectangle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Immutable
internal data class ReaderSheetVisualTokens(
    val paper: Boolean,
    val night: Boolean,
    val inkPrimary: Color,
    val inkSecondary: Color,
    val accent: Color,
    val hairlineBorder: Color,
    val viewportBg: Color,
    val gutterBg: Color,
    val gutterInk: Color,
    val badgeBg: Color,
    val badgeBorder: Color,
    val addedBg: Color,
    val addedAccent: Color,
    val removedBg: Color,
    val removedAccent: Color,
    val hunkBg: Color,
    val hunkInk: Color,
    val segmentTrackBg: Color,
    val segmentTrackBorder: Color,
    val segmentActiveBg: Color,
    val segmentActiveBorder: Color,
    val segmentActiveInk: Color,
    val actionButtonBg: Color,
    val glassSheetContainer: Color
)

/**
 * Pure dual-skin token resolver for [FileAndDiffReaderSheet].
 * Paper Journal path strictly uses [JournalPaper] tokens and triggers 0 GlassProbe hits.
 * Liquid Glass path derives its opaque frosted container from [GlassMaterialTier.FROSTED_SHEET].
 */
internal fun resolveReaderSheetTokens(
    paper: Boolean,
    night: Boolean,
    palette: String
): ReaderSheetVisualTokens {
    if (paper) {
        val ink = JournalPaper.ink(night)
        val inkMuted = JournalPaper.inkMuted(night)
        val rule = JournalPaper.rule(night)
        val stamp = JournalPaper.stamp(palette, night)
        val pine = JournalPaper.pine(night)
        val margin = JournalPaper.margin(night)
        return ReaderSheetVisualTokens(
            paper = true,
            night = night,
            inkPrimary = ink,
            inkSecondary = inkMuted,
            accent = stamp,
            hairlineBorder = rule,
            viewportBg = JournalPaper.card(night),
            gutterBg = JournalPaper.inset(night).copy(alpha = if (night) 0.72f else 0.52f),
            gutterInk = inkMuted.copy(alpha = if (night) 0.92f else 0.94f),
            badgeBg = JournalPaper.inset(night),
            badgeBorder = rule,
            addedBg = if (night) Color(0xFF1F3B2E) else Color(0xFFEAF6EE),
            addedAccent = pine,
            removedBg = if (night) Color(0xFF3E2226) else Color(0xFFFCECEC),
            removedAccent = margin,
            hunkBg = JournalPaper.inset(night),
            hunkInk = inkMuted,
            segmentTrackBg = JournalPaper.inset(night),
            segmentTrackBorder = rule,
            segmentActiveBg = JournalPaper.card(night),
            segmentActiveBorder = stamp,
            segmentActiveInk = stamp,
            actionButtonBg = JournalPaper.card(night),
            glassSheetContainer = Color.Unspecified
        )
    }

    val frostedSpec = resolveGlassMaterialSpec(
        tier = GlassMaterialTier.FROSTED_SHEET,
        night = night,
        palette = palette
    )
    val ink = DreamColors.inkPrimary(night, palette)
    val inkSub = DreamColors.inkSecondary(night, palette)
    val accent = frostedSpec.accentTint
    val border = DreamColors.glassBorder(night)
    val dayBase = Color.White.copy(alpha = 0.88f)
    val frostedContainer = frostedSpec.sheetVeilTop.copy(alpha = if (night) 0.95f else 0.96f)
    return ReaderSheetVisualTokens(
        paper = false,
        night = night,
        inkPrimary = ink,
        inkSecondary = inkSub,
        accent = accent,
        hairlineBorder = border,
        viewportBg = if (night) Color(0xFF0A101D).copy(alpha = 0.54f) else Color.White.copy(alpha = 0.62f),
        gutterBg = if (night) Color.White.copy(alpha = 0.04f) else ink.copy(alpha = 0.035f),
        gutterInk = inkSub.copy(alpha = if (night) 0.90f else 0.92f),
        badgeBg = frostedSpec.inlayFill,
        badgeBorder = border.copy(alpha = if (night) 0.75f else 0.85f),
        addedBg = if (night) Color(0xFF1E5E44).copy(alpha = 0.28f) else Color(0xFFDCFCE7).copy(alpha = 0.80f),
        addedAccent = if (night) Color(0xFF6EE7B7) else Color(0xFF15803D),
        removedBg = if (night) Color(0xFF6B242A).copy(alpha = 0.30f) else Color(0xFFFEE2E2).copy(alpha = 0.80f),
        removedAccent = if (night) Color(0xFFFCA5A5) else Color(0xFFB91C1C),
        hunkBg = if (night) accent.copy(alpha = 0.12f) else accent.copy(alpha = 0.08f),
        hunkInk = if (night) inkSub else inkSub.copy(alpha = 0.92f),
        segmentTrackBg = frostedSpec.inlayFill,
        segmentTrackBorder = border,
        segmentActiveBg = if (night) {
            frostedSpec.inlayActiveFill
        } else {
            accent.copy(alpha = 0.13f).compositeOver(dayBase)
        },
        segmentActiveBorder = accent.copy(alpha = if (night) 0.56f else 0.44f),
        segmentActiveInk = accent,
        actionButtonBg = DreamColors.glassPillIdle(night),
        glassSheetContainer = frostedContainer
    )
}

private sealed interface ReaderLoadState {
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
 * Ultra-restrained dual-skin On-Demand Diff & Markdown Reader Sheet (P3).
 *
 * - Liquid Glass: [StableGlassBottomSheet] backed by [GlassMaterialTier.FROSTED_SHEET] tokens.
 * - Paper Journal: [JournalBottomSheet] on warm cotton paper (strictly 0 GlassProbe, 0 emoji).
 * - Zero prefetch: fetches strictly on demand when opened, and prepares segmented lines off-thread.
 */
@Composable
internal fun FileAndDiffReaderSheet(
    request: ReaderSheetRequest,
    paper: Boolean,
    night: Boolean,
    palette: String,
    onToast: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val ctx = LocalContext.current
    val tokens = remember(paper, night, palette) {
        resolveReaderSheetTokens(paper = paper, night = night, palette = palette)
    }

    var loadState by remember(request) { mutableStateOf<ReaderLoadState>(ReaderLoadState.Loading) }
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

    LaunchedEffect(request, reloadNonce) {
        loadState = ReaderLoadState.Loading
        loadState = when (request) {
            is ReaderSheetRequest.ToolChildDiff -> {
                when (val res = fetchToolChildDiff(ctx.applicationContext, request)) {
                    is DiffFetchResult.Success -> {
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
                when (val res = fetchMessageMarkdownDoc(ctx.applicationContext, request)) {
                    is MarkdownDocFetchResult.Success -> {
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

    val sheetContent: @Composable ColumnScope.() -> Unit = {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.86f)
                .padding(horizontal = 16.dp)
                .padding(top = 2.dp, bottom = 18.dp),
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
                onDismiss = onDismiss
            )

            if (paper) {
                HorizontalDivider(thickness = 0.85.dp, color = tokens.hairlineBorder)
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
                            night = night,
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
                            night = night,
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

    if (paper) {
        JournalBottomSheet(
            onDismissRequest = onDismiss,
            night = night,
            palette = palette,
            content = sheetContent
        )
    } else {
        StableGlassBottomSheet(
            onDismissRequest = onDismiss,
            night = night,
            palette = palette,
            contentColor = tokens.inkPrimary,
            highLegibility = true,
            containerColor = tokens.glassSheetContainer,
            content = sheetContent
        )
    }
}

@Composable
private fun ReaderHeaderRow(
    fileName: String,
    parentDirSubtitle: String,
    request: ReaderSheetRequest,
    loadState: ReaderLoadState,
    tokens: ReaderSheetVisualTokens,
    copyEnabled: Boolean,
    justCopied: Boolean,
    showWrapToggle: Boolean,
    wrapLines: Boolean,
    onToggleWrap: () -> Unit,
    onCopy: () -> Unit,
    onDismiss: () -> Unit
) {
    val badgeShape: Shape = if (tokens.paper) RoundedCornerShape(5.dp) else ContinuousCapsule
    val visualBtnSize = if (tokens.paper) 30.dp else 32.dp
    val btnShape: Shape = if (tokens.paper) RoundedCornerShape(6.dp) else CircleShape
    val copyDesc = stringResource(
        if (justCopied) R.string.chat_reader_copied_content_desc else R.string.chat_reader_copy_content_desc
    )
    val closeDesc = stringResource(R.string.common_close_panel)

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(1.dp)
            ) {
                Text(
                    text = fileName,
                    fontSize = 15.5.sp,
                    fontFamily = if (tokens.paper) FontFamily.Serif else FontFamily.Default,
                    fontWeight = FontWeight.SemiBold,
                    color = tokens.inkPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (parentDirSubtitle.isNotEmpty()) {
                    Text(
                        text = parentDirSubtitle,
                        fontSize = 10.5.sp,
                        lineHeight = 13.sp,
                        fontFamily = FontFamily.Monospace,
                        color = tokens.inkSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Spacer(Modifier.width(4.dp))

            // 42dp touch target around crisp 30/32dp visual copy orb
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(42.dp)
                    .semantics { contentDescription = copyDesc }
                    .clickable(enabled = copyEnabled, role = Role.Button, onClick = onCopy)
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(visualBtnSize)
                        .clip(btnShape)
                        .background(tokens.actionButtonBg)
                        .border(0.85.dp, tokens.hairlineBorder, btnShape)
                ) {
                    val copyTint = when {
                        justCopied -> tokens.addedAccent
                        copyEnabled -> tokens.inkPrimary
                        else -> tokens.inkSecondary.copy(alpha = 0.42f)
                    }
                    val iconDp = if (tokens.paper) 15.dp else 15.5.dp
                    if (justCopied) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = null,
                            tint = copyTint,
                            modifier = Modifier.size(iconDp)
                        )
                    } else {
                        ReaderCopyVectorIcon(
                            tint = copyTint,
                            modifier = Modifier.size(iconDp)
                        )
                    }
                }
            }

            // 42dp touch target around crisp 30/32dp visual close orb
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(42.dp)
                    .semantics { contentDescription = closeDesc }
                    .clickable(role = Role.Button, onClick = onDismiss)
            ) {
                if (tokens.paper) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(30.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .journalIconButton(tokens.night, cornerRadius = 6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = null,
                            tint = JournalPaper.ink(tokens.night),
                            modifier = Modifier.size(15.dp)
                        )
                    }
                } else {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(32.dp)
                            .clip(CircleShape)
                            .background(tokens.actionButtonBg)
                            .border(0.85.dp, tokens.hairlineBorder, CircleShape)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = null,
                            tint = tokens.inkPrimary,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        }

        // Secondary meta row: badges + wrap/scroll toggle (keeps filename spacious on 360dp)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            when {
                loadState is ReaderLoadState.DiffLoaded -> {
                    val scope = normalizeDiffScope(loadState.payload.diffScope)
                    if (scope == "snapshot") {
                        ReaderMetaChip(
                            label = stringResource(R.string.chat_reader_badge_write_snapshot),
                            shape = badgeShape,
                            tokens = tokens
                        )
                    } else {
                        ReaderDiffStatsBadge(
                            added = loadState.payload.added,
                            removed = loadState.payload.removed,
                            shape = badgeShape,
                            tokens = tokens
                        )
                        if (scope == "snippet") {
                            ReaderMetaChip(
                                label = stringResource(R.string.chat_reader_badge_snippet_diff),
                                shape = badgeShape,
                                tokens = tokens
                            )
                        }
                    }
                }
                request is ReaderSheetRequest.ToolChildDiff && (request.added != null || request.removed != null) -> {
                    ReaderDiffStatsBadge(
                        added = request.added ?: 0,
                        removed = request.removed ?: 0,
                        shape = badgeShape,
                        tokens = tokens
                    )
                }
                request is ReaderSheetRequest.MessageMarkdownDoc || loadState is ReaderLoadState.MarkdownLoaded -> {
                    ReaderMetaChip(
                        label = stringResource(R.string.chat_reader_badge_md),
                        shape = badgeShape,
                        tokens = tokens,
                        monospace = true
                    )
                    val isCurrentFile = loadState !is ReaderLoadState.MarkdownLoaded ||
                        normalizeMarkdownSourceKind(loadState.payload.sourceKind) == "current_file"
                    if (isCurrentFile) {
                        ReaderMetaChip(
                            label = stringResource(R.string.chat_reader_badge_current_file),
                            shape = badgeShape,
                            tokens = tokens
                        )
                    }
                }
            }

            Spacer(Modifier.weight(1f))

            if (showWrapToggle) {
                val toggleLabel = stringResource(
                    if (wrapLines) R.string.chat_code_wrap_lines else R.string.chat_code_scroll_lines
                )
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .heightIn(min = 28.dp)
                        .clip(badgeShape)
                        .background(if (wrapLines) tokens.segmentActiveBg else tokens.badgeBg)
                        .border(
                            0.85.dp,
                            if (wrapLines) tokens.segmentActiveBorder else tokens.badgeBorder,
                            badgeShape
                        )
                        .clickable(role = Role.Button, onClick = onToggleWrap)
                        .padding(horizontal = 9.dp, vertical = 3.dp)
                ) {
                    Text(
                        text = toggleLabel,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (wrapLines) tokens.segmentActiveInk else tokens.inkSecondary,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }
    }
}

@Composable
private fun ReaderCopyVectorIcon(
    tint: Color,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val sw = 1.4.dp.toPx()
        val r = 2.dp.toPx()
        val frontLeft = size.width * 0.30f
        val frontTop = size.height * 0.28f
        val frontW = size.width * 0.56f
        val frontH = size.height * 0.60f
        drawRoundRect(
            color = tint,
            topLeft = Offset(frontLeft, frontTop),
            size = Size(frontW, frontH),
            cornerRadius = CornerRadius(r, r),
            style = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
        val backPath = Path().apply {
            val bl = size.width * 0.14f
            val bt = size.height * 0.12f
            val br = size.width * 0.66f
            val bb = size.height * 0.68f
            moveTo(frontLeft - sw * 0.6f, bb)
            lineTo(bl + r, bb)
            quadraticTo(bl, bb, bl, bb - r)
            lineTo(bl, bt + r)
            quadraticTo(bl, bt, bl + r, bt)
            lineTo(br - r, bt)
            quadraticTo(br, bt, br, bt + r)
            lineTo(br, frontTop - sw * 0.6f)
        }
        drawPath(
            path = backPath,
            color = tint,
            style = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
    }
}

@Composable
private fun ReaderMetaChip(
    label: String,
    shape: Shape,
    tokens: ReaderSheetVisualTokens,
    monospace: Boolean = false
) {
    Box(
        modifier = Modifier
            .clip(shape)
            .background(tokens.badgeBg)
            .border(0.8.dp, tokens.badgeBorder, shape)
            .padding(horizontal = 6.dp, vertical = 2.dp)
    ) {
        Text(
            text = label,
            fontSize = 10.sp,
            fontFamily = if (monospace) FontFamily.Monospace else FontFamily.Default,
            fontWeight = FontWeight.SemiBold,
            color = tokens.inkSecondary,
            maxLines = 1,
            softWrap = false
        )
    }
}

@Composable
private fun ReaderDiffStatsBadge(
    added: Int,
    removed: Int,
    shape: Shape,
    tokens: ReaderSheetVisualTokens
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .clip(shape)
            .background(tokens.badgeBg)
            .border(0.8.dp, tokens.badgeBorder, shape)
            .padding(horizontal = 6.5.dp, vertical = 2.dp)
    ) {
        Text(
            text = "+$added",
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.SemiBold,
            color = tokens.addedAccent,
            style = TextStyle(fontFeatureSettings = "tnum"),
            maxLines = 1,
            softWrap = false
        )
        Text(
            text = "-$removed",
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.SemiBold,
            color = tokens.removedAccent,
            style = TextStyle(fontFeatureSettings = "tnum"),
            maxLines = 1,
            softWrap = false
        )
    }
}

@Composable
private fun ReaderViewModeSegmentedBar(
    selectedMode: DocumentViewMode,
    tokens: ReaderSheetVisualTokens,
    onSelect: (DocumentViewMode) -> Unit
) {
    val trackShape: Shape = if (tokens.paper) RoundedCornerShape(7.dp) else ContinuousRoundedRectangle(12.dp)
    val pillShape: Shape = if (tokens.paper) RoundedCornerShape(5.dp) else ContinuousRoundedRectangle(9.dp)
    val options = listOf(
        DocumentViewMode.RENDERED to stringResource(R.string.chat_reader_mode_rendered),
        DocumentViewMode.RAW to stringResource(R.string.chat_reader_mode_raw)
    )

    Row(
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clip(trackShape)
            .background(tokens.segmentTrackBg)
            .border(0.85.dp, tokens.segmentTrackBorder, trackShape)
            .padding(3.dp)
            .selectableGroup()
    ) {
        options.forEach { (mode, label) ->
            val isSelected = selectedMode == mode
            val segMod = if (tokens.paper) {
                if (isSelected) {
                    Modifier.journalStamp(
                        night = tokens.night,
                        tint = tokens.accent,
                        selected = true,
                        cornerRadius = 5.dp
                    )
                } else {
                    Modifier.clip(pillShape)
                }
            } else {
                if (isSelected) {
                    Modifier
                        .clip(pillShape)
                        .background(tokens.segmentActiveBg)
                        .border(0.95.dp, tokens.segmentActiveBorder, pillShape)
                } else {
                    Modifier.clip(pillShape)
                }
            }
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 32.dp)
                    .then(segMod)
                    .semantics { selected = isSelected }
                    .clickable(role = Role.RadioButton) { onSelect(mode) }
                    .padding(horizontal = 8.dp, vertical = 5.dp)
            ) {
                Text(
                    text = label,
                    fontSize = 12.sp,
                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                    color = if (isSelected) tokens.segmentActiveInk else tokens.inkSecondary,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun ReaderDiffBody(
    prepared: PreparedDiffDocument,
    contentKey: String,
    truncated: Boolean,
    wrapLines: Boolean,
    tokens: ReaderSheetVisualTokens,
    modifier: Modifier = Modifier
) {
    if (prepared.lines.isEmpty()) {
        ReaderEmptyNote(
            message = stringResource(R.string.chat_reader_empty_diff),
            tokens = tokens,
            modifier = modifier
        )
        return
    }

    val density = LocalDensity.current
    val fontScale = density.fontScale.coerceAtLeast(1f)
    val digits = remember(prepared.maxLineNumber) {
        maxOf(2, prepared.maxLineNumber.toString().length)
    }
    val numColWidthDp: Dp = remember(digits, fontScale) {
        ((digits * 7.5f + 9f) * fontScale).dp
    }
    val signColWidthDp: Dp = if (prepared.isSnapshot) 0.dp else (13f * fontScale).dp
    val gutterTotalWidthDp: Dp = if (prepared.isSnapshot) {
        numColWidthDp
    } else {
        numColWidthDp * 2 + signColWidthDp
    }
    val boundedCodeWidthDp: Dp = remember(prepared.boundedScrollWidthDp, fontScale) {
        (prepared.boundedScrollWidthDp * fontScale)
            .coerceIn(READER_MIN_SCROLL_VIEWPORT_DP, READER_MAX_SCROLL_VIEWPORT_DP)
            .dp
    }
    val viewportShape: Shape = if (tokens.paper) RoundedCornerShape(6.dp) else ContinuousRoundedRectangle(14.dp)

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .clip(viewportShape)
                .background(tokens.viewportBg)
                .border(if (tokens.paper) 1.dp else 0.85.dp, tokens.hairlineBorder, viewportShape)
        ) {
            val availableCodeWidthDp = (maxWidth - gutterTotalWidthDp).coerceAtLeast(120.dp)
            val effectiveCodeWidthDp = maxOf(availableCodeWidthDp, boundedCodeWidthDp)
            val maxHScrollPx = with(density) { (effectiveCodeWidthDp - availableCodeWidthDp).toPx().coerceAtLeast(0f) }
            var hScrollPx by remember(contentKey, wrapLines) { mutableFloatStateOf(0f) }
            LaunchedEffect(maxHScrollPx) {
                if (hScrollPx > maxHScrollPx) hScrollPx = maxHScrollPx
            }
            val hScrollableState = rememberScrollableState { delta ->
                if (maxHScrollPx <= 0f) {
                    0f
                } else {
                    val next = (hScrollPx - delta).coerceIn(0f, maxHScrollPx)
                    val consumed = hScrollPx - next
                    hScrollPx = next
                    consumed
                }
            }
            val panMod = if (!wrapLines && maxHScrollPx > 0f) {
                Modifier
                    .scrollable(state = hScrollableState, orientation = Orientation.Horizontal)
                    .systemGestureExclusion { coords ->
                        val w = coords.size.width.toFloat()
                        val h = coords.size.height.toFloat()
                        Rect(0f, h * 0.12f, w, h * 0.88f)
                    }
            } else {
                Modifier
            }

            val diffListState = rememberLazyListState()
            val palette = LocalThemePalette.current
            val showDiffRail by remember(diffListState, prepared.lines.size) {
                derivedStateOf { diffListState.showOverflowFastScroller(prepared.lines.size, minItems = 4) }
            }
            LazyColumn(
                state = diffListState,
                modifier = Modifier
                    .fillMaxSize()
                    .then(panMod),
                contentPadding = PaddingValues(top = 4.dp, end = if (showDiffRail) 12.dp else 0.dp, bottom = 4.dp)
            ) {
                itemsIndexed(
                    items = prepared.lines,
                    key = { index, _ -> index }
                ) { _, line ->
                    DiffViewportLine(
                        line = line,
                        isSnapshot = prepared.isSnapshot,
                        numColWidth = numColWidthDp,
                        signColWidth = signColWidthDp,
                        effectiveCodeWidth = effectiveCodeWidthDp,
                        wrapLines = wrapLines,
                        hScrollOffsetProvider = { hScrollPx },
                        tokens = tokens
                    )
                }
            }
            if (showDiffRail && prepared.lines.isNotEmpty()) {
                ListFastScroller(
                    rowCount = prepared.lines.size,
                    description = stringResource(R.string.common_fast_scroll),
                    previewAt = { idx ->
                        prepared.lines.getOrNull(idx)?.let { ln ->
                            val lineNum = ln.newLine ?: ln.oldLine ?: (idx + 1)
                            FastScrollPreview(
                                position = "L$lineNum",
                                title = ln.text.trim().ifBlank { "${idx + 1} / ${prepared.lines.size}" }
                            )
                        }
                    },
                    listState = diffListState,
                    hasHeaderRow = false,
                    paper = tokens.paper,
                    night = tokens.night,
                    palette = palette,
                    ink = tokens.inkPrimary,
                    secondary = tokens.inkSecondary,
                    accent = tokens.accent,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
        if (truncated) {
            ReaderTruncatedFootnote(tokens = tokens)
        }
    }
}

@Composable
private fun DiffViewportLine(
    line: PreparedDiffLine,
    isSnapshot: Boolean,
    numColWidth: Dp,
    signColWidth: Dp,
    effectiveCodeWidth: Dp,
    wrapLines: Boolean,
    hScrollOffsetProvider: () -> Float,
    tokens: ReaderSheetVisualTokens
) {
    if (line.kind == DiffLineKind.HUNK_HEADER) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 2.dp)
                .background(tokens.hunkBg)
                .padding(horizontal = 10.dp, vertical = 4.dp)
        ) {
            SelectionContainer {
                Text(
                    text = line.text,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Medium,
                    color = tokens.hunkInk,
                    softWrap = true,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        return
    }

    if (line.kind == DiffLineKind.META) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 1.5.dp)
        ) {
            SelectionContainer {
                Text(
                    text = line.text,
                    fontSize = 10.5.sp,
                    lineHeight = 15.sp,
                    fontFamily = FontFamily.Monospace,
                    color = tokens.inkSecondary.copy(alpha = 0.86f),
                    softWrap = true,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        return
    }

    val rowBg = when (line.kind) {
        DiffLineKind.ADDED -> tokens.addedBg
        DiffLineKind.REMOVED -> tokens.removedBg
        else -> Color.Transparent
    }
    val signGlyph = when {
        line.isContinuation -> " "
        line.kind == DiffLineKind.ADDED -> "+"
        line.kind == DiffLineKind.REMOVED -> "-"
        else -> " "
    }
    val signColor = when {
        line.isContinuation -> Color.Transparent
        line.kind == DiffLineKind.ADDED -> tokens.addedAccent
        line.kind == DiffLineKind.REMOVED -> tokens.removedAccent
        else -> Color.Transparent
    }
    val dividerColor = tokens.hairlineBorder.copy(alpha = if (tokens.paper) 0.70f else 0.50f)
    // Only paint gutterBg on neutral rows to avoid double-alpha darkening on added/removed lines
    val gutterBgMod = if (rowBg == Color.Transparent) Modifier.background(tokens.gutterBg) else Modifier

    Row(
        verticalAlignment = Alignment.Top,
        modifier = Modifier
            .fillMaxWidth()
            .background(rowBg)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = gutterBgMod
                .drawBehind {
                    val strokePx = 0.6.dp.toPx()
                    drawLine(
                        color = dividerColor,
                        start = Offset(size.width - strokePx * 0.5f, 0f),
                        end = Offset(size.width - strokePx * 0.5f, size.height),
                        strokeWidth = strokePx
                    )
                }
                .padding(vertical = 1.5.dp)
        ) {
            if (!isSnapshot) {
                Text(
                    text = line.oldLine?.toString().orEmpty(),
                    fontSize = 10.5.sp,
                    lineHeight = 18.sp,
                    fontFamily = FontFamily.Monospace,
                    color = tokens.gutterInk,
                    textAlign = TextAlign.End,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier
                        .width(numColWidth)
                        .padding(end = 4.dp)
                )
            }
            Text(
                text = line.newLine?.toString().orEmpty(),
                fontSize = 10.5.sp,
                lineHeight = 18.sp,
                fontFamily = FontFamily.Monospace,
                color = tokens.gutterInk,
                textAlign = TextAlign.End,
                style = TextStyle(fontFeatureSettings = "tnum"),
                maxLines = 1,
                softWrap = false,
                modifier = Modifier
                    .width(numColWidth)
                    .padding(end = 5.dp)
            )
            if (!isSnapshot) {
                Text(
                    text = signGlyph,
                    fontSize = 11.5.sp,
                    lineHeight = 18.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    color = signColor,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.width(signColWidth)
                )
            }
        }

        if (wrapLines) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = 1.5.dp)
            ) {
                SelectionContainer {
                    Text(
                        text = line.text.ifEmpty { " " },
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                        fontFamily = FontFamily.Monospace,
                        color = tokens.inkPrimary,
                        softWrap = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 6.dp, end = 10.dp)
                    )
                }
            }
        } else {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clipToBounds()
                    .padding(vertical = 1.5.dp)
            ) {
                SelectionContainer {
                    Text(
                        text = line.text.ifEmpty { " " },
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                        fontFamily = FontFamily.Monospace,
                        color = tokens.inkPrimary,
                        softWrap = false,
                        maxLines = 1,
                        modifier = Modifier
                            .wrapContentWidth(align = Alignment.Start, unbounded = true)
                            .width(effectiveCodeWidth)
                            .graphicsLayer { translationX = -hScrollOffsetProvider() }
                            .padding(start = 6.dp, end = 12.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun ReaderMarkdownRenderedBody(
    chunks: List<String>,
    stableKey: String,
    truncated: Boolean,
    night: Boolean,
    tokens: ReaderSheetVisualTokens,
    onOpenExternalLink: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val viewportShape: Shape = if (tokens.paper) RoundedCornerShape(6.dp) else ContinuousRoundedRectangle(14.dp)
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .clip(viewportShape)
                .background(tokens.viewportBg)
                .border(if (tokens.paper) 1.dp else 0.85.dp, tokens.hairlineBorder, viewportShape)
        ) {
            val mdListState = rememberLazyListState()
            val palette = LocalThemePalette.current
            val showMdRail by remember(mdListState, chunks.size) {
                derivedStateOf { mdListState.showOverflowFastScroller(chunks.size, minItems = 2) }
            }
            LazyColumn(
                state = mdListState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 14.dp, top = 12.dp, end = if (showMdRail) 24.dp else 14.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                itemsIndexed(
                    items = chunks,
                    key = { index, _ -> "$stableKey#$index" }
                ) { index, chunk ->
                    CompositionLocalProvider(LocalContentColor provides tokens.inkPrimary) {
                        SelectionContainer {
                            ChatMarkdown(
                                content = chunk,
                                modifier = Modifier.fillMaxWidth(),
                                nightMode = night,
                                accent = tokens.accent,
                                onAccentSurface = false,
                                stableKey = "$stableKey#$index",
                                isStreaming = false,
                                onOpenExternalLink = onOpenExternalLink
                            )
                        }
                    }
                }
            }
            if (showMdRail && chunks.isNotEmpty()) {
                ListFastScroller(
                    rowCount = chunks.size,
                    description = stringResource(R.string.common_fast_scroll),
                    previewAt = { idx ->
                        chunks.getOrNull(idx)?.let { ch ->
                            val firstLine = ch.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
                            FastScrollPreview(
                                position = "${idx + 1} / ${chunks.size}",
                                title = firstLine.ifBlank { "#${idx + 1}" }
                            )
                        }
                    },
                    listState = mdListState,
                    hasHeaderRow = false,
                    paper = tokens.paper,
                    night = night,
                    palette = palette,
                    ink = tokens.inkPrimary,
                    secondary = tokens.inkSecondary,
                    accent = tokens.accent,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
        if (truncated) {
            ReaderTruncatedFootnote(tokens = tokens)
        }
    }
}

@Composable
private fun ReaderRawSourceBody(
    prepared: PreparedSourceDocument,
    contentKey: String,
    truncated: Boolean,
    wrapLines: Boolean,
    tokens: ReaderSheetVisualTokens,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val fontScale = density.fontScale.coerceAtLeast(1f)
    val digits = remember(prepared.maxLineNumber) {
        maxOf(2, prepared.maxLineNumber.toString().length)
    }
    val numColWidthDp: Dp = remember(digits, fontScale) {
        ((digits * 7.5f + 12f) * fontScale).dp
    }
    val boundedCodeWidthDp: Dp = remember(prepared.boundedScrollWidthDp, fontScale) {
        (prepared.boundedScrollWidthDp * fontScale)
            .coerceIn(READER_MIN_SCROLL_VIEWPORT_DP, READER_MAX_SCROLL_VIEWPORT_DP)
            .dp
    }
    val viewportShape: Shape = if (tokens.paper) RoundedCornerShape(6.dp) else ContinuousRoundedRectangle(14.dp)
    val dividerColor = tokens.hairlineBorder.copy(alpha = if (tokens.paper) 0.70f else 0.50f)

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .clip(viewportShape)
                .background(tokens.viewportBg)
                .border(if (tokens.paper) 1.dp else 0.85.dp, tokens.hairlineBorder, viewportShape)
        ) {
            val availableCodeWidthDp = (maxWidth - numColWidthDp).coerceAtLeast(120.dp)
            val effectiveCodeWidthDp = maxOf(availableCodeWidthDp, boundedCodeWidthDp)
            val maxHScrollPx = with(density) { (effectiveCodeWidthDp - availableCodeWidthDp).toPx().coerceAtLeast(0f) }
            var hScrollPx by remember(contentKey, wrapLines) { mutableFloatStateOf(0f) }
            LaunchedEffect(maxHScrollPx) {
                if (hScrollPx > maxHScrollPx) hScrollPx = maxHScrollPx
            }
            val hScrollableState = rememberScrollableState { delta ->
                if (maxHScrollPx <= 0f) {
                    0f
                } else {
                    val next = (hScrollPx - delta).coerceIn(0f, maxHScrollPx)
                    val consumed = hScrollPx - next
                    hScrollPx = next
                    consumed
                }
            }
            val panMod = if (!wrapLines && maxHScrollPx > 0f) {
                Modifier
                    .scrollable(state = hScrollableState, orientation = Orientation.Horizontal)
                    .systemGestureExclusion { coords ->
                        val w = coords.size.width.toFloat()
                        val h = coords.size.height.toFloat()
                        Rect(0f, h * 0.12f, w, h * 0.88f)
                    }
            } else {
                Modifier
            }

            val rawListState = rememberLazyListState()
            val palette = LocalThemePalette.current
            val showRawRail by remember(rawListState, prepared.lines.size) {
                derivedStateOf { rawListState.showOverflowFastScroller(prepared.lines.size, minItems = 4) }
            }
            LazyColumn(
                state = rawListState,
                modifier = Modifier
                    .fillMaxSize()
                    .then(panMod),
                contentPadding = PaddingValues(top = 6.dp, end = if (showRawRail) 12.dp else 0.dp, bottom = 6.dp)
            ) {
                itemsIndexed(
                    items = prepared.lines,
                    key = { index, _ -> index }
                ) { _, line ->
                    Row(
                        verticalAlignment = Alignment.Top,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = line.lineNumber?.toString().orEmpty(),
                            fontSize = 10.5.sp,
                            lineHeight = 18.5.sp,
                            fontFamily = FontFamily.Monospace,
                            color = tokens.gutterInk,
                            textAlign = TextAlign.End,
                            style = TextStyle(fontFeatureSettings = "tnum"),
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier
                                .width(numColWidthDp)
                                .background(tokens.gutterBg)
                                .drawBehind {
                                    val strokePx = 0.6.dp.toPx()
                                    drawLine(
                                        color = dividerColor,
                                        start = Offset(size.width - strokePx * 0.5f, 0f),
                                        end = Offset(size.width - strokePx * 0.5f, size.height),
                                        strokeWidth = strokePx
                                    )
                                }
                                .padding(end = 6.dp, top = 1.dp, bottom = 1.dp)
                        )
                        if (wrapLines) {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(vertical = 1.dp)
                            ) {
                                SelectionContainer {
                                    Text(
                                        text = line.text.ifEmpty { " " },
                                        fontSize = 12.sp,
                                        lineHeight = 18.5.sp,
                                        fontFamily = FontFamily.Monospace,
                                        color = tokens.inkPrimary,
                                        softWrap = true,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(start = 8.dp, end = 10.dp)
                                    )
                                }
                            }
                        } else {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clipToBounds()
                                    .padding(vertical = 1.dp)
                            ) {
                                SelectionContainer {
                                    Text(
                                        text = line.text.ifEmpty { " " },
                                        fontSize = 12.sp,
                                        lineHeight = 18.5.sp,
                                        fontFamily = FontFamily.Monospace,
                                        color = tokens.inkPrimary,
                                        softWrap = false,
                                        maxLines = 1,
                                        modifier = Modifier
                                            .wrapContentWidth(align = Alignment.Start, unbounded = true)
                                            .width(effectiveCodeWidthDp)
                                            .graphicsLayer { translationX = -hScrollPx }
                                            .padding(start = 8.dp, end = 12.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
            if (showRawRail && prepared.lines.isNotEmpty()) {
                ListFastScroller(
                    rowCount = prepared.lines.size,
                    description = stringResource(R.string.common_fast_scroll),
                    previewAt = { idx ->
                        prepared.lines.getOrNull(idx)?.let { ln ->
                            val lineNum = ln.lineNumber ?: (idx + 1)
                            FastScrollPreview(
                                position = "L$lineNum",
                                title = ln.text.trim().ifBlank { "${idx + 1} / ${prepared.lines.size}" }
                            )
                        }
                    },
                    listState = rawListState,
                    hasHeaderRow = false,
                    paper = tokens.paper,
                    night = tokens.night,
                    palette = palette,
                    ink = tokens.inkPrimary,
                    secondary = tokens.inkSecondary,
                    accent = tokens.accent,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
        if (truncated) {
            ReaderTruncatedFootnote(tokens = tokens)
        }
    }
}

@Composable
private fun ReaderTruncatedFootnote(tokens: ReaderSheetVisualTokens) {
    Text(
        text = stringResource(R.string.chat_reader_truncated_footnote),
        fontSize = 11.sp,
        lineHeight = 15.sp,
        color = tokens.inkSecondary,
        modifier = Modifier.padding(horizontal = 2.dp)
    )
}

@Composable
private fun ReaderLoadingBody(
    tokens: ReaderSheetVisualTokens,
    modifier: Modifier = Modifier
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp)
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(15.dp),
                strokeWidth = 1.8.dp,
                color = tokens.accent
            )
            Text(
                text = stringResource(R.string.chat_reader_loading),
                fontSize = 12.5.sp,
                color = tokens.inkSecondary
            )
        }
    }
}

@Composable
private fun ReaderEmptyNote(
    message: String,
    tokens: ReaderSheetVisualTokens,
    modifier: Modifier = Modifier
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier.fillMaxWidth()
    ) {
        Text(
            text = message,
            fontSize = 12.5.sp,
            color = tokens.inkSecondary,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 20.dp)
        )
    }
}

@Composable
private fun ReaderUnavailableBody(
    reason: ReaderUnavailableReason,
    isDiff: Boolean,
    tokens: ReaderSheetVisualTokens,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier
) {
    val messageRes = when (reason) {
        ReaderUnavailableReason.UNAUTHORIZED -> R.string.chat_reader_unavailable_auth
        ReaderUnavailableReason.NOT_FOUND_OR_UNSUPPORTED ->
            if (isDiff) R.string.chat_reader_unavailable_diff else R.string.chat_reader_unavailable_doc
        ReaderUnavailableReason.NETWORK_OR_SERVER -> R.string.chat_reader_unavailable_network
    }
    val boxShape: Shape = if (tokens.paper) RoundedCornerShape(6.dp) else ContinuousRoundedRectangle(12.dp)
    val retryShape: Shape = if (tokens.paper) RoundedCornerShape(5.dp) else ContinuousCapsule

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier
                .fillMaxWidth()
                .clip(boxShape)
                .background(tokens.viewportBg)
                .border(0.85.dp, tokens.hairlineBorder, boxShape)
                .padding(horizontal = 16.dp, vertical = 18.dp)
        ) {
            Text(
                text = stringResource(messageRes),
                fontSize = 12.5.sp,
                lineHeight = 18.sp,
                color = tokens.inkSecondary,
                textAlign = TextAlign.Center
            )
            if (reason == ReaderUnavailableReason.NETWORK_OR_SERVER) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .heightIn(min = 40.dp)
                        .clip(retryShape)
                        .clickable(role = Role.Button, onClick = onRetry)
                        .padding(horizontal = 14.dp, vertical = 8.dp)
                ) {
                    Text(
                        text = stringResource(R.string.common_retry),
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = tokens.accent
                    )
                }
            }
        }
    }
}
