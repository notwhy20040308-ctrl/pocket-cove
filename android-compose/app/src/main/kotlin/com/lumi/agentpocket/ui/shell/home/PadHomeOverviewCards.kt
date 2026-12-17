package com.lumi.agentpocket

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lumi.agentpocket.core.port.HomeHeadlessPresenter
import com.lumi.agentpocket.ui.components.controls.PocketSectionCard
import com.lumi.agentpocket.ui.contract.surface.UiSurfaceRole
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

@Composable
internal fun PadHomeBentoRightColumn(
    directorySlice: StateFlow<DirectorySlice>,
    modalsHubSlice: StateFlow<ModalsHubSlice>,
    effectiveHubEnabled: Boolean,
    selectedPlatform: String?,
    onSelectPlatform: (String) -> Unit,
    onOpenHeatmap: (String?) -> Unit,
    onOpenProjectHub: (Int) -> Unit,
    modifier: Modifier = Modifier,
    onOpenArchitecture: () -> Unit = {},
    onRefreshDirectory: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
    onDismissModal: (() -> Unit)? = null,
    onOpenTopology: (() -> Unit)? = null,
    onCreateSession: (String) -> Unit = {},
    topContentPadding: Dp = 0.dp,
    bottomContentPadding: Dp = 0.dp,
    onScrollInProgressChanged: ((Boolean) -> Unit)? = null,
) {
    val widgetContext = remember(
        directorySlice,
        modalsHubSlice,
        effectiveHubEnabled,
        selectedPlatform,
        onSelectPlatform,
        onOpenHeatmap,
        onOpenProjectHub,
        onOpenArchitecture,
        onRefreshDirectory,
        onOpenSettings,
        onDismissModal,
        onOpenTopology,
        onCreateSession,
    ) {
        HomeBentoWidgetContext(
            directorySlice = directorySlice,
            modalsHubSlice = modalsHubSlice,
            actions = HomeBentoActions(
                onRefreshDirectory = onRefreshDirectory,
                onSelectPlatform = onSelectPlatform,
                onOpenHeatmap = onOpenHeatmap,
                onOpenProjectHub = onOpenProjectHub,
                onOpenSettings = onOpenSettings,
                onDismissModal = onDismissModal,
                onOpenArchitecture = onOpenArchitecture,
                onOpenTopology = onOpenTopology,
                onCreateSession = onCreateSession,
            ),
            selectedPlatform = selectedPlatform,
            effectiveHubEnabled = effectiveHubEnabled,
        )
    }

    PadHomeScrollColumn(
        modifier = modifier,
        topContentPadding = topContentPadding,
        bottomContentPadding = bottomContentPadding,
        onScrollInProgressChanged = onScrollInProgressChanged,
    ) {
        PadHomeBentoWidgetDeck(
            widgetContext = widgetContext,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
internal fun PadHomeBentoWidgetDeck(
    widgetContext: HomeBentoWidgetContext,
    modifier: Modifier = Modifier,
) {
    remember { HomeBentoBuiltInWidgets.ensureRegistered() }
    val registryRevision by HomeBentoRegistry.revision.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val tokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current

    var layoutState by remember(context) {
        mutableStateOf(HomeBentoLayoutPrefs.load(context))
    }
    var editMode by rememberSaveable { mutableStateOf(false) }

    val eligibleWidgets = remember(registryRevision, widgetContext.effectiveHubEnabled) {
        HomeBentoRegistry.registeredWidgets().filter { descriptor ->
            widgetContext.effectiveHubEnabled || descriptor.id != HomeBentoBuiltInWidgets.ID_PROJECT_HUB
        }
    }
    val orderedAllWidgets = remember(eligibleWidgets, layoutState) {
        resolveOrderedHomeWidgets(eligibleWidgets, layoutState, includeHidden = true)
    }
    val visibleWidgets = remember(eligibleWidgets, layoutState) {
        resolveOrderedHomeWidgets(eligibleWidgets, layoutState, includeHidden = false)
    }
    val packedRows = remember(visibleWidgets) {
        packHomeBentoRows(visibleWidgets, maxColumns = 2)
    }

    val persistLayout: (HomeBentoLayoutState) -> Unit = { next ->
        layoutState = next
        HomeBentoLayoutPrefs.save(context, next)
    }
    val resetLayout: () -> Unit = {
        layoutState = HomeBentoLayoutState()
        HomeBentoLayoutPrefs.reset(context)
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = if (editMode) Arrangement.SpaceBetween else Arrangement.End,
        ) {
            if (editMode) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "首页积木编排",
                        color = tokens.colors.inkPrimary,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = tokens.typography.titleFont,
                        maxLines = 1,
                    )
                    val resetPillMod = with(surfaceProvider) {
                        Modifier.surfaceRole(
                            role = UiSurfaceRole.INSET,
                            tokens = tokens,
                            shape = CircleShape,
                            tint = Color.Unspecified,
                            active = false,
                        )
                    }
                    Row(
                        modifier = Modifier
                            .then(resetPillMod)
                            .clickable(role = Role.Button, onClick = resetLayout)
                            .padding(horizontal = 9.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = null,
                            tint = tokens.colors.inkSecondary,
                            modifier = Modifier.size(12.dp),
                        )
                        Text(
                            text = "恢复默认",
                            color = tokens.colors.inkSecondary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            fontFamily = tokens.typography.metaFont,
                            maxLines = 1,
                        )
                    }
                }
            }

            val editPillMod = with(surfaceProvider) {
                Modifier.surfaceRole(
                    role = UiSurfaceRole.INSET,
                    tokens = tokens,
                    shape = CircleShape,
                    tint = if (editMode) tokens.colors.accent else Color.Unspecified,
                    active = editMode,
                )
            }
            Row(
                modifier = Modifier
                    .then(editPillMod)
                    .clickable(role = Role.Button) { editMode = !editMode }
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(
                    imageVector = if (editMode) Icons.Rounded.Check else Icons.Rounded.Edit,
                    contentDescription = null,
                    tint = if (editMode) tokens.colors.accent else tokens.colors.inkSecondary,
                    modifier = Modifier.size(12.5.dp),
                )
                Text(
                    text = if (editMode) "完成" else "编排积木",
                    color = if (editMode) tokens.colors.accent else tokens.colors.inkSecondary,
                    fontSize = 11.5.sp,
                    fontWeight = if (editMode) FontWeight.SemiBold else FontWeight.Medium,
                    fontFamily = tokens.typography.metaFont,
                    maxLines = 1,
                )
            }
        }

        if (editMode) {
            val allIds = orderedAllWidgets.map { it.id }
            val eligibleIdSet = allIds.toSet()
            val effectiveHidden = eligibleWidgets
                .filter { isHomeWidgetHidden(it, layoutState) }
                .map { it.id }
                .toSet()

            orderedAllWidgets.forEachIndexed { index, descriptor ->
                val hidden = isHomeWidgetHidden(descriptor, layoutState)
                PadHomeBentoEditRowCard(
                    descriptor = descriptor,
                    hidden = hidden,
                    canMoveUp = index > 0,
                    canMoveDown = index < orderedAllWidgets.lastIndex,
                    onMoveUp = {
                        val nextOrdered = moveHomeWidget(
                            orderedIds = allIds,
                            allIds = allIds,
                            widgetId = descriptor.id,
                            delta = -1,
                        )
                        persistLayout(
                            mergeHomeBentoLayout(
                                previous = layoutState,
                                visibleOrderedIds = nextOrdered,
                                visibleHiddenIds = effectiveHidden,
                                eligibleIds = eligibleIdSet,
                            )
                        )
                    },
                    onMoveDown = {
                        val nextOrdered = moveHomeWidget(
                            orderedIds = allIds,
                            allIds = allIds,
                            widgetId = descriptor.id,
                            delta = 1,
                        )
                        persistLayout(
                            mergeHomeBentoLayout(
                                previous = layoutState,
                                visibleOrderedIds = nextOrdered,
                                visibleHiddenIds = effectiveHidden,
                                eligibleIds = eligibleIdSet,
                            )
                        )
                    },
                    onToggleVisibility = {
                        val nextHidden = toggleHomeWidgetVisibility(
                            hiddenIds = effectiveHidden,
                            widgetId = descriptor.id,
                            removable = descriptor.removable,
                        )
                        persistLayout(
                            mergeHomeBentoLayout(
                                previous = layoutState,
                                visibleOrderedIds = allIds,
                                visibleHiddenIds = nextHidden,
                                eligibleIds = eligibleIdSet,
                            )
                        )
                    },
                )
            }
        } else if (packedRows.isEmpty()) {
            PocketSectionCard(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "已隐藏全部首页积木",
                        color = tokens.colors.inkSecondary,
                        fontSize = 13.sp,
                        fontFamily = tokens.typography.metaFont,
                    )
                    val restoreMod = with(surfaceProvider) {
                        Modifier.surfaceRole(
                            role = UiSurfaceRole.INSET,
                            tokens = tokens,
                            shape = CircleShape,
                            tint = tokens.colors.accent,
                            active = true,
                        )
                    }
                    Box(
                        modifier = Modifier
                            .then(restoreMod)
                            .clickable(role = Role.Button, onClick = resetLayout)
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                    ) {
                        Text(
                            text = "恢复默认",
                            color = tokens.colors.accent,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFamily = tokens.typography.metaFont,
                        )
                    }
                }
            }
        } else {
            packedRows.forEach { rowWidgets ->
                if (rowWidgets.size == 1) {
                    PadHomeBentoWidgetSlot(
                        descriptor = rowWidgets.first(),
                        widgetContext = widgetContext,
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        rowWidgets.forEach { descriptor ->
                            Box(modifier = Modifier.weight(1f)) {
                                PadHomeBentoWidgetSlot(
                                    descriptor = descriptor,
                                    widgetContext = widgetContext,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PadHomeBentoWidgetSlot(
    descriptor: HomeBentoWidgetDescriptor,
    widgetContext: HomeBentoWidgetContext,
    modifier: Modifier = Modifier,
) {
    val portRenderer = descriptor.portContent
    if (portRenderer != null) {
        Box(modifier = modifier) {
            portRenderer(widgetContext)
        }
    } else {
        PocketSectionCard(modifier = modifier) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
            ) {
                descriptor.content()
            }
        }
    }
}

@Composable
private fun PadHomeBentoEditRowCard(
    descriptor: HomeBentoWidgetDescriptor,
    hidden: Boolean,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onToggleVisibility: () -> Unit,
) {
    val tokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val spanLabel = if (descriptor.columnSpan >= 2) "通栏" else "半宽"
    val badgeShape = RoundedCornerShape(8.dp)

    PocketSectionCard(
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (hidden) 0.56f else 1f),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = descriptor.title,
                    color = tokens.colors.inkPrimary,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = tokens.typography.titleFont,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Box(
                    modifier = Modifier
                        .clip(badgeShape)
                        .background(tokens.colors.insetBg)
                        .border(0.75.dp, tokens.colors.divider, badgeShape)
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = spanLabel,
                        color = tokens.colors.inkSecondary,
                        fontSize = 10.5.sp,
                        fontFamily = tokens.typography.metaFont,
                        maxLines = 1,
                    )
                }
                if (hidden) {
                    Text(
                        text = "已隐藏",
                        color = tokens.colors.inkSecondary,
                        fontSize = 11.sp,
                        fontFamily = tokens.typography.metaFont,
                        maxLines = 1,
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val upMod = with(surfaceProvider) {
                    Modifier.surfaceRole(
                        role = UiSurfaceRole.INSET,
                        tokens = tokens,
                        shape = CircleShape,
                        tint = Color.Unspecified,
                        active = false,
                    )
                }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(28.dp)
                        .alpha(if (canMoveUp) 1f else 0.35f)
                        .then(upMod)
                        .semantics { contentDescription = "上移 ${descriptor.title}" }
                        .clickable(enabled = canMoveUp, role = Role.Button, onClick = onMoveUp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.KeyboardArrowUp,
                        contentDescription = null,
                        tint = tokens.colors.inkPrimary,
                        modifier = Modifier.size(16.dp),
                    )
                }

                val downMod = with(surfaceProvider) {
                    Modifier.surfaceRole(
                        role = UiSurfaceRole.INSET,
                        tokens = tokens,
                        shape = CircleShape,
                        tint = Color.Unspecified,
                        active = false,
                    )
                }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(28.dp)
                        .alpha(if (canMoveDown) 1f else 0.35f)
                        .then(downMod)
                        .semantics { contentDescription = "下移 ${descriptor.title}" }
                        .clickable(enabled = canMoveDown, role = Role.Button, onClick = onMoveDown),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.KeyboardArrowDown,
                        contentDescription = null,
                        tint = tokens.colors.inkPrimary,
                        modifier = Modifier.size(16.dp),
                    )
                }

                val toggleMod = with(surfaceProvider) {
                    Modifier.surfaceRole(
                        role = UiSurfaceRole.INSET,
                        tokens = tokens,
                        shape = CircleShape,
                        tint = if (!hidden) tokens.colors.accent else Color.Unspecified,
                        active = !hidden,
                    )
                }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .then(toggleMod)
                        .alpha(if (descriptor.removable) 1f else 0.45f)
                        .clickable(
                            enabled = descriptor.removable,
                            role = Role.Button,
                            onClick = onToggleVisibility,
                        )
                        .padding(horizontal = 9.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = when {
                            !descriptor.removable -> "固定"
                            hidden -> "显示"
                            else -> "隐藏"
                        },
                        color = if (!hidden) tokens.colors.accent else tokens.colors.inkSecondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = tokens.typography.metaFont,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
internal fun PadHomeScrollColumn(
    modifier: Modifier,
    topContentPadding: Dp = 0.dp,
    bottomContentPadding: Dp = 0.dp,
    onScrollInProgressChanged: ((Boolean) -> Unit)? = null,
    fastScrollerSide: FastScrollerSide = LocalFastScrollerSide.current,
    content: @Composable ColumnScope.() -> Unit,
) {
    val scrollState = rememberScrollState()
    val hasScrollObserver = onScrollInProgressChanged != null
    val latestOnScrollChanged by rememberUpdatedState(onScrollInProgressChanged)
    LaunchedEffect(scrollState, hasScrollObserver) {
        if (!hasScrollObserver) return@LaunchedEffect
        try {
            snapshotFlow { scrollState.isScrollInProgress }
                .distinctUntilChanged()
                .collect { scrolling ->
                    latestOnScrollChanged?.invoke(scrolling)
                }
        } finally {
            latestOnScrollChanged?.invoke(false)
        }
    }
    val overflows by remember(scrollState) {
        derivedStateOf { scrollState.maxValue in 1 until Int.MAX_VALUE }
    }
    val tokens = LocalUiSkinTokens.current
    val placement = resolveFastScrollerPlacement(fastScrollerSide)
    val railGutter = if (overflows) PixelFastScrollGutter else 0.dp
    Box(modifier) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(scrollState)
                .padding(
                    top = topContentPadding,
                    bottom = bottomContentPadding,
                    start = placement.startEdgePadding(railGutter),
                    end = placement.endEdgePadding(railGutter),
                ),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            content = content,
        )
        if (overflows) {
            ScrollStateFastScroller(
                scrollState = scrollState,
                description = stringResource(R.string.home_fast_scroll),
                paper = !tokens.capabilities.floatingChrome,
                night = tokens.night,
                secondary = tokens.colors.inkSecondary,
                accent = tokens.colors.accent,
                modifier = Modifier.matchParentSize(),
                hitWidth = PixelFastScrollGutter,
                side = fastScrollerSide,
            )
        }
    }
}

/**
 * Narrow [DirectorySlice] collector feeding the single-owner [UnifiedPlatformQuotaCard]
 * shared between Phone and Pad homes.
 */
@Immutable
private data class PadHomeQuotaView(
    val sessions: List<SessionProjection>,
    val platformSessionsByAgent: Map<String, List<SessionProjection>>,
    val platformCounts: Map<String, Int>,
    val directoryAccounts: Map<String, WorkbenchModels.AccountQuotaOverview>,
    val online: Boolean,
    val loading: Boolean,
)

@Composable
internal fun PadHomeQuotaSection(
    directorySlice: StateFlow<DirectorySlice>,
    @Suppress("UNUSED_PARAMETER") selectedPlatform: String?,
    onSelectPlatform: (String) -> Unit,
    onOpenHeatmap: (String?) -> Unit,
) {
    val quotaFlow = remember(directorySlice) {
        directorySlice.map {
            val offline = HomeHeadlessPresenter.isOffline(stale = it.connMeta.stale, online = it.connMeta.online)
            val loading = HomeHeadlessPresenter.isDirectorySyncing(statusLine = it.statusLine, offline = offline)
            PadHomeQuotaView(
                sessions = it.sessions,
                platformSessionsByAgent = it.platformSessionsByAgent,
                platformCounts = it.platformCounts,
                directoryAccounts = it.directoryAccounts,
                online = !offline,
                loading = loading,
            )
        }.distinctUntilChanged()
    }
    val initialOffline = HomeHeadlessPresenter.isOffline(
        stale = directorySlice.value.connMeta.stale,
        online = directorySlice.value.connMeta.online,
    )
    val initialLoading = HomeHeadlessPresenter.isDirectorySyncing(
        statusLine = directorySlice.value.statusLine,
        offline = initialOffline,
    )
    val view = quotaFlow.collectAsStateWithLifecycle(
        initialValue = PadHomeQuotaView(
            sessions = directorySlice.value.sessions,
            platformSessionsByAgent = directorySlice.value.platformSessionsByAgent,
            platformCounts = directorySlice.value.platformCounts,
            directoryAccounts = directorySlice.value.directoryAccounts,
            online = !initialOffline,
            loading = initialLoading,
        )
    ).value

    val sessionsByPlatform = remember(view.sessions, view.platformSessionsByAgent) {
        HomeHeadlessPresenter.mergePlatformSessions(
            base = HomeHeadlessPresenter.groupSessionsByPlatform(view.sessions),
            perPlatform = view.platformSessionsByAgent,
        )
    }
    val descriptors = LocalPlatformDescriptors.current
    val platforms = remember(descriptors, view.directoryAccounts, sessionsByPlatform, view.platformCounts) {
        HomeHeadlessPresenter.resolveVisiblePlatforms(
            sessionsByPlatform = sessionsByPlatform,
            descriptors = descriptors,
            accountPlatforms = view.directoryAccounts.values.map { it.platform },
            platformCounts = view.platformCounts,
        )
    }
    val accountsByPlatform = remember(platforms, view.directoryAccounts, sessionsByPlatform) {
        platforms.associateWith { platform ->
            HomeHeadlessPresenter.resolveDirectoryAccounts(
                directoryAccounts = view.directoryAccounts,
                fixtureScenario = WorkbenchModels.FixtureScenario.LIVE,
                platform = platform,
                platformSessions = sessionsByPlatform[platform].orEmpty(),
            )
        }
    }

    UnifiedPlatformQuotaCard(
        visiblePlatforms = platforms,
        sessionsByPlatform = sessionsByPlatform,
        accountsByPlatform = accountsByPlatform,
        onOpenPlatform = onSelectPlatform,
        onOpenHeatmap = { onOpenHeatmap(null) },
        presentation = UnifiedQuotaCardPresentation.BENTO_UNFRAMED,
        online = view.online,
        loading = view.loading,
        platformCounts = view.platformCounts,
    )
}

@Composable
internal fun PadHomeProjectHubCard(
    modalsHubSlice: StateFlow<ModalsHubSlice>,
    onOpenProjectHub: (Int) -> Unit,
    onOpenArchitecture: () -> Unit = {},
) {
    val tokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val hubFlow = remember(modalsHubSlice) {
        modalsHubSlice.map { it.projectHub to it.architecture.developerEnabled }.distinctUntilChanged()
    }
    val (projectHub, showArchitecture) = hubFlow.collectAsStateWithLifecycle(
        initialValue = modalsHubSlice.value.projectHub to modalsHubSlice.value.architecture.developerEnabled
    ).value
    val summary = remember(projectHub) { projectHub.summary() }

    PocketSectionCard(
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ProjectPerspectiveIcon(tint = tokens.colors.accent, size = 18.dp)
                    Text(
                        text = stringResource(R.string.pad_shell_home_hub_title),
                        color = tokens.colors.inkPrimary,
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = tokens.typography.titleFont,
                    )
                    if (projectHub.loading) {
                        Text(
                            text = stringResource(R.string.pad_shell_home_hub_syncing),
                            color = tokens.colors.inkSecondary,
                            fontSize = 11.sp,
                            fontFamily = tokens.typography.metaFont,
                        )
                    } else if (!projectHub.remoteAvailable) {
                        Text(
                            text = stringResource(R.string.pad_shell_home_hub_offline),
                            color = tokens.colors.warn,
                            fontSize = 11.sp,
                            fontFamily = tokens.typography.metaFont,
                        )
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (showArchitecture) {
                        val archDesc = stringResource(R.string.hub_home_cd_open_arch)
                        val archMod = with(surfaceProvider) {
                            Modifier.controlPillSurface(
                                tokens = tokens,
                                shape = tokens.shapes.chip,
                                active = true,
                                tint = tokens.colors.accent,
                            )
                        }
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .then(archMod)
                                .semantics { contentDescription = archDesc }
                                .clickable(role = Role.Button, onClick = onOpenArchitecture)
                                .padding(horizontal = 9.dp, vertical = 4.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.hub_home_arch),
                                color = tokens.colors.accent,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                fontFamily = tokens.typography.metaFont,
                                maxLines = 1,
                            )
                        }
                    }
                    val openMod = with(surfaceProvider) {
                        Modifier.chipSurface(tokens = tokens, tint = tokens.colors.accent, selected = false)
                    }
                    Row(
                        modifier = Modifier
                            .then(openMod)
                            .clickable(role = Role.Button) { onOpenProjectHub(0) }
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.pad_shell_home_hub_open),
                            color = tokens.colors.accent,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Medium,
                            fontFamily = tokens.typography.metaFont,
                        )
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                            contentDescription = null,
                            tint = tokens.colors.accent,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                PadHubMetricTile(
                    label = stringResource(R.string.pad_shell_home_hub_issues),
                    value = summary.openIssues,
                    accent = if (summary.p0Issues > 0) tokens.colors.warn else tokens.colors.accent,
                    onClick = { onOpenProjectHub(0) },
                    modifier = Modifier.weight(1f),
                )
                PadHubMetricTile(
                    label = stringResource(R.string.pad_shell_home_hub_ideas),
                    value = summary.activeIdeas,
                    accent = tokens.colors.accent,
                    onClick = { onOpenProjectHub(1) },
                    modifier = Modifier.weight(1f),
                )
                PadHubMetricTile(
                    label = stringResource(R.string.pad_shell_home_hub_batches),
                    value = summary.activeBatches,
                    accent = tokens.colors.live,
                    onClick = { onOpenProjectHub(2) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun PadHubMetricTile(
    label: String,
    value: Int,
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalUiSkinTokens.current
    Column(
        modifier = modifier
            .clip(tokens.shapes.input)
            .background(tokens.colors.insetBg)
            .border(0.75.dp, padShellDividerColor(tokens), tokens.shapes.input)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = value.toString(),
            color = accent,
            fontSize = 22.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = tokens.typography.titleFont,
            style = TabularNumStyle,
            maxLines = 1,
        )
        Text(
            text = label,
            color = tokens.colors.inkSecondary,
            fontSize = 11.5.sp,
            fontFamily = tokens.typography.metaFont,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun PadHomeCustomWidgetsSection() {
    val registryRevision by HomeBentoRegistry.revision.collectAsStateWithLifecycle()
    val widgets = remember(registryRevision) {
        HomeBentoRegistry.registeredWidgets().filter { it.portContent == null }
    }
    if (widgets.isEmpty()) return
    val tokens = LocalUiSkinTokens.current

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = stringResource(R.string.pad_shell_home_widgets_title),
            color = tokens.colors.inkSecondary,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold,
            fontFamily = tokens.typography.metaFont,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
        packHomeBentoRows(widgets, maxColumns = 2).forEach { rowWidgets ->
            if (rowWidgets.size == 1) {
                PocketSectionCard(
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                    ) {
                        rowWidgets.first().content()
                    }
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    rowWidgets.forEach { descriptor ->
                        Box(modifier = Modifier.weight(1f)) {
                            PocketSectionCard(
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(14.dp),
                                ) {
                                    descriptor.content()
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
