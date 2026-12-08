package com.lumi.agentpocket

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import com.lumi.agentpocket.core.theme.PocketDialog
import com.lumi.agentpocket.core.theme.ProvideAppLanguageLocals
import com.lumi.agentpocket.ui.components.layout.PocketMasterDetailLayoutMode
import com.lumi.agentpocket.ui.components.layout.PocketMasterDetailScaffold
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

internal data class TurnProcessProjection(
    val sessionId: String,
    val detail: TurnProcessDetail?,
    val night: Boolean,
    val palette: String,
    val contentId: String = "",
    val thoughts: String = "",
    val processEntries: List<PocketModels.TurnNode> = emptyList(),
    val resources: ChatResources? = null,
    val renderer: PlatformRenderer = GenericFallbackRenderer,
    val xmlTagRules: List<XmlTagRule> = RichTagParser.DEFAULT_RULES,
)

internal enum class TurnProcessPresentation {
    Sheet, Page;

    companion object {
        fun fromWire(value: String?): TurnProcessPresentation = if (value == "page") Page else Sheet
    }
}

@Composable
private fun ProvideTurnProcessHostTheme(
    hostTheme: TurnProcessHostTheme,
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(
        LocalPocketSurfaceProvider provides hostTheme.surfaceProvider,
        LocalPocketSkinTokens provides hostTheme.tokens,
        LocalUiSkinTokens provides hostTheme.uiTokens,
        LocalUiSurfaceProvider provides hostTheme.uiSurfaceProvider,
        content = content,
    )
}

@Composable
internal fun TurnProcessPackSurface(
    state: TurnProcessProjection,
    hostTheme: TurnProcessHostTheme,
    onClose: () -> Unit,
    content: @Composable (fullPage: Boolean) -> Unit,
) {
    val tokens = hostTheme.tokens
    val reduceMotion = LocalReduceMotion.current
    val sheetBody: @Composable () -> Unit = { content(false) }
    when {
        hostTheme.isEditorialPaper -> JournalBottomSheet(
            onDismissRequest = onClose,
            night = state.night,
            palette = state.palette,
            animateEntrance = !reduceMotion,
        ) { sheetBody() }
        else -> StableGlassBottomSheet(
            onDismissRequest = onClose,
            night = state.night,
            palette = state.palette,
            contentColor = tokens.inkPrimary,
            animateEntrance = !reduceMotion,
            highLegibility = true,
            preset = GlassSheetPreset.DENSE_READER,
            padMaxWidthDp = 940.dp,
        ) { sheetBody() }
    }
}

internal class TurnProcessReading(val list: LazyListState) {
    var reader by mutableStateOf<ReaderSheetRequest?>(null)
    var attachment by mutableStateOf<SharedAttachment?>(null)
    var richMedia by mutableStateOf<OpenedRichMediaImage?>(null)
    var selectedStepId by mutableStateOf<String?>(null)

    fun selectStep(stepId: String) {
        selectedStepId = stepId
    }

    fun openToolChildDiff(sessionId: String, activityId: String, child: ToolActivityChild) {
        reader = ReaderSheetRequest.ToolChildDiff(
            sessionId = sessionId,
            activityId = activityId,
            childId = child.id,
            fileName = child.target.orEmpty().ifBlank { child.id },
            op = child.fileOpWireValue(),
            added = child.added,
            removed = child.removed,
        )
    }

    fun dismissReader() {
        reader = null
    }
}

internal val LocalProcessReading = staticCompositionLocalOf<TurnProcessReading?> { null }

@Composable
internal fun ProvideTurnProcessReading(sessionId: String, messageId: String, content: @Composable () -> Unit) {
    key(sessionId, messageId) {
        val list = rememberLazyListState()
        val reading = remember(list) { TurnProcessReading(list) }
        CompositionLocalProvider(LocalProcessReading provides reading, content = content)
    }
}

@Composable
internal fun TurnProcessReader(
    state: TurnProcessProjection,
    hostTheme: TurnProcessHostTheme = rememberTurnProcessHostTheme(night = state.night, palette = state.palette),
    onToast: (String) -> Unit,
    onClose: () -> Unit,
    content: @Composable (Boolean, LazyListState, (String, ToolActivityChild) -> Unit) -> Unit,
) {
    val reading = LocalProcessReading.current ?: key(state.sessionId, state.contentId) {
        val list = rememberLazyListState()
        remember(list) { TurnProcessReading(list) }
    }
    ProvideTurnProcessHostTheme(hostTheme) {
        TurnProcessPackSurface(state, hostTheme, onClose) { fullPage ->
            CompositionLocalProvider(LocalProcessReading provides reading) {
                content(fullPage, reading.list) { activityId, child ->
                    reading.openToolChildDiff(state.sessionId, activityId, child)
                }
            }
        }
        reading.reader?.let { request ->
            FileAndDiffReaderSheet(
                request = request,
                paper = hostTheme.isEditorialPaper,
                night = state.night,
                palette = state.palette,
                onToast = onToast,
                onDismiss = { reading.dismissReader() },
            )
        }
        state.resources?.let { resources ->
            reading.attachment?.let { AttachmentPreview(it, resources::attachment) { reading.attachment = null } }
            reading.richMedia?.let { RichMediaLightboxDialog(it, resources) { reading.richMedia = null } }
        }
    }
}

@Composable
internal fun TurnProcessPage(
    state: TurnProcessProjection,
    onToast: (String) -> Unit = {},
    hostTheme: TurnProcessHostTheme = rememberTurnProcessHostTheme(night = state.night, palette = state.palette),
    onClose: () -> Unit,
) {
    val tokens = hostTheme.tokens
    val provider = hostTheme.surfaceProvider
    val editorial = tokens.showEditorialDoubleRules
    TurnProcessReader(state, hostTheme = hostTheme, onToast = onToast, onClose = onClose) { fullPage, listState, openDiff ->
        Column(
            modifier = (if (fullPage) Modifier.fillMaxSize().padding(top = 12.dp) else Modifier.fillMaxWidth())
                .padding(horizontal = if (editorial) 18.dp else 20.dp)
                .padding(bottom = 26.dp),
            verticalArrangement = if (editorial) Arrangement.spacedBy(12.dp) else Arrangement.Top,
        ) {
            TurnProcessHeaderBar(
                title = stringResource(R.string.chat_paper_turn_process_title),
                tokens = tokens,
                provider = provider,
                onClose = onClose,
                eyebrow = if (editorial) "PROCESS LOG" else null,
            )
            if (editorial) {
                HorizontalDivider(thickness = 1.dp, color = tokens.divider)
                val folioCardMod = with(provider) {
                    Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .cardSurface(tokens = tokens)
                        .drawBehind {
                            drawLine(
                                color = tokens.sealAccent.copy(alpha = 0.65f),
                                start = Offset(10.dp.toPx(), 10.dp.toPx()),
                                end = Offset(10.dp.toPx(), size.height - 10.dp.toPx()),
                                strokeWidth = 2.dp.toPx(),
                            )
                        }
                        .padding(start = 20.dp, end = 14.dp, top = 12.dp, bottom = 14.dp)
                }
                Box(modifier = folioCardMod) {
                    TurnProcessContent(
                        state = state,
                        listState = listState,
                        hostTheme = hostTheme,
                        loading = stringResource(R.string.chat_paper_turn_process_loading),
                        onOpenFileDiff = openDiff,
                        onToast = onToast,
                    )
                }
            } else {
                Spacer(Modifier.height(10.dp))
                TurnProcessContent(
                    state = state,
                    listState = listState,
                    hostTheme = hostTheme,
                    loading = stringResource(R.string.chat_paper_turn_process_loading),
                    modifier = Modifier.weight(1f, fill = false),
                    onOpenFileDiff = openDiff,
                    onToast = onToast,
                )
            }
        }
    }
}

@Composable
internal fun TurnProcessContent(
    state: TurnProcessProjection,
    listState: LazyListState,
    loading: String,
    modifier: Modifier = Modifier,
    hostTheme: TurnProcessHostTheme = rememberTurnProcessHostTheme(night = state.night, palette = state.palette),
    onOpenFileDiff: ((String, ToolActivityChild) -> Unit)? = null,
    onToast: (String) -> Unit = {},
) {
    val reading = LocalProcessReading.current
    val tokens = hostTheme.tokens
    val ink = hostTheme.uiTokens.colors.inkPrimary
    val muted = hostTheme.uiTokens.colors.inkSecondary
    val accent = hostTheme.uiTokens.colors.accent
    val paper = hostTheme.isEditorialPaper
    val resources = state.resources
    val query = remember(state.sessionId, state.contentId, resources, state.detail) { TurnToolQuery(state.detail) }
    var attempt by remember(query) { mutableIntStateOf(0) }
    LaunchedEffect(query, attempt) {
        if (attempt > 0 && resources != null) query.read { resources.visibleTurnTools(state.contentId) }
    }
    val detail = query.detail
    val tools = detail?.tools.orEmpty()
    val allowImplicitOrdinals = detail?.availability != TurnToolAvailability.Partial
    val indexedSteps = remember(tools, allowImplicitOrdinals) {
        buildChronologicalSteps(tools, allowImplicitOrdinals = allowImplicitOrdinals)
    }
    val text = detail?.text ?: loading
    val error = turnToolReadError(query)
    val showRetry = resources != null && query.retryable
    val showSummary = text.isNotBlank() || error.isNotBlank() || showRetry
    val processTitle = stringResource(R.string.chat_paper_turn_process_title)
    val policy = currentStreamPolicy()
    val showThoughts = policy.process == StreamPolicy.Process.DETAIL && state.thoughts.isNotBlank()
    val entries = state.processEntries.takeIf { policy.process == StreamPolicy.Process.DETAIL }.orEmpty()
    val stepOffset = entries.size + (if (showThoughts) 1 else 0) +
        (if (showRetry) 1 else 0) + (if (indexedSteps.isNotEmpty()) 1 else 0)
    val totalRows = stepOffset + indexedSteps.size + (if (showSummary && !showRetry) 1 else 0)
    val toolSummary: @Composable () -> Unit = {
        Column {
            if (text.isNotBlank()) {
                SelectionContainer {
                    Text(
                        text = text,
                        style = MaterialTheme.typography.bodyMedium,
                        color = muted,
                        modifier = Modifier.padding(top = if (!showRetry && indexedSteps.isNotEmpty()) 8.dp else 0.dp),
                    )
                }
            }
            if (error.isNotBlank()) Text(error, style = MaterialTheme.typography.bodyMedium, color = muted)
            if (showRetry) TurnToolRetry(query) { attempt++ }
        }
    }
    val showRail by remember(listState, totalRows) {
        derivedStateOf { listState.showOverflowFastScroller(totalRows, minItems = 3) }
    }

    var localSelectedStepId by remember(state.sessionId, state.contentId) {
        mutableStateOf<String?>(null)
    }
    val persistedStepId = reading?.selectedStepId ?: localSelectedStepId
    val selectedStep = remember(indexedSteps, persistedStepId) {
        resolveTurnProcessSelectedStep(indexedSteps, persistedStepId)
    }
    val onSelectStep: (String) -> Unit = { stepId ->
        localSelectedStepId = stepId
        reading?.selectStep(stepId)
    }

    ProvideTurnProcessHostTheme(hostTheme) {
        BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
            val layoutMode = resolveTurnProcessLayoutMode(
                availableWidthDp = maxWidth.value,
                hasSteps = indexedSteps.isNotEmpty(),
            )
            val isTwoPane = layoutMode == PocketMasterDetailLayoutMode.TWO_PANE
            if (selectedStep != null) {
                PocketMasterDetailScaffold(
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(if (isTwoPane) Modifier.heightIn(min = 320.dp, max = 560.dp) else Modifier),
                    minTwoPaneWidthDp = TURN_PROCESS_TWO_PANE_MIN_WIDTH_DP.dp,
                    masterWeight = TURN_PROCESS_MASTER_WEIGHT,
                    paneSpacing = TURN_PROCESS_PANE_SPACING_DP.dp,
                    showDetailInSinglePane = false,
                    master = {
                        TurnProcessStepListPane(
                            state = state,
                            entries = entries,
                            indexedSteps = indexedSteps,
                            showThoughts = showThoughts,
                            showRetry = showRetry,
                            showSummary = showSummary,
                            stepOffset = stepOffset,
                            totalRows = totalRows,
                            listState = listState,
                            showRail = showRail,
                            twoPane = isTwoPane,
                            selectedStepId = selectedStep.activity.id,
                            onSelectStep = onSelectStep,
                            paper = paper,
                            ink = ink,
                            muted = muted,
                            accent = accent,
                            processTitle = processTitle,
                            policy = policy,
                            toolSummary = toolSummary,
                            onOpenFileDiff = onOpenFileDiff,
                            onToast = onToast,
                            modifier = if (isTwoPane) Modifier.fillMaxSize() else Modifier.fillMaxWidth(),
                        )
                    },
                    detail = {
                        TurnProcessStepDetailPane(
                            step = selectedStep,
                            sessionId = state.sessionId,
                            ink = ink,
                            muted = muted,
                            night = state.night,
                            palette = state.palette,
                            paper = paper,
                            onOpenFileDiff = onOpenFileDiff,
                            modifier = Modifier.fillMaxSize(),
                        )
                    },
                )
            } else {
                TurnProcessStepListPane(
                    state = state,
                    entries = entries,
                    indexedSteps = indexedSteps,
                    showThoughts = showThoughts,
                    showRetry = showRetry,
                    showSummary = showSummary,
                    stepOffset = stepOffset,
                    totalRows = totalRows,
                    listState = listState,
                    showRail = showRail,
                    twoPane = false,
                    selectedStepId = null,
                    onSelectStep = {},
                    paper = paper,
                    ink = ink,
                    muted = muted,
                    accent = accent,
                    processTitle = processTitle,
                    policy = policy,
                    toolSummary = toolSummary,
                    onOpenFileDiff = onOpenFileDiff,
                    onToast = onToast,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

internal fun resolveTurnProcessDocument(
    sessionId: String,
    child: PocketModels.TurnNode,
    href: String,
): ReaderSheetRequest.MessageMarkdownDoc? = resolveMarkdownDocRequest(
    sessionId = sessionId,
    messageId = child.id,
    messageText = child.fullText,
    tappedHref = href,
    documentRefs = child.documentRefs,
    hasServerDocumentRefs = child.hasServerDocumentRefs,
)
