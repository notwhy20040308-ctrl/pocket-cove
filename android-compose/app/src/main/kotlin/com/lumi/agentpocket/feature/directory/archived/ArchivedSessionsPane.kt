package com.lumi.agentpocket

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lumi.agentpocket.core.theme.AppLanguageStore
import com.lumi.agentpocket.ui.components.controls.PocketButton
import com.lumi.agentpocket.ui.components.controls.PocketButtonTone
import com.lumi.agentpocket.ui.components.controls.PocketTextField
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.surface.UiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun ArchivedBoxGlyph(
    tint: Color,
    size: Dp = 15.dp,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier.size(size)) {
        val stroke = Stroke(width = 1.65.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        val w = this.size.width
        val h = this.size.height
        val pad = w * 0.10f
        val lidHeight = h * 0.24f
        drawRoundRect(
            color = tint,
            topLeft = Offset(pad, h * 0.14f),
            size = Size(w - pad * 2f, lidHeight),
            cornerRadius = CornerRadius(w * 0.08f, w * 0.08f),
            style = stroke,
        )
        drawRoundRect(
            color = tint,
            topLeft = Offset(pad + w * 0.05f, h * 0.14f + lidHeight),
            size = Size(w - (pad + w * 0.05f) * 2f, h * 0.48f),
            cornerRadius = CornerRadius(w * 0.08f, w * 0.08f),
            style = stroke,
        )
        drawLine(
            color = tint,
            start = Offset(w * 0.38f, h * 0.56f),
            end = Offset(w * 0.62f, h * 0.56f),
            strokeWidth = 1.65.dp.toPx(),
            cap = StrokeCap.Round,
        )
    }
}

@Composable
internal fun RestoreSessionGlyph(
    tint: Color,
    size: Dp = 14.dp,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier.size(size)) {
        val sw = 1.65.dp.toPx()
        val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val w = this.size.width
        val h = this.size.height
        val arcPath = Path().apply {
            moveTo(w * 0.24f, h * 0.36f)
            cubicTo(w * 0.36f, h * 0.14f, w * 0.72f, h * 0.14f, w * 0.82f, h * 0.42f)
            cubicTo(w * 0.90f, h * 0.66f, w * 0.72f, h * 0.88f, w * 0.46f, h * 0.84f)
            cubicTo(w * 0.30f, h * 0.82f, w * 0.18f, h * 0.70f, w * 0.16f, h * 0.56f)
        }
        drawPath(path = arcPath, color = tint, style = stroke)
        drawLine(
            color = tint,
            start = Offset(w * 0.22f, h * 0.18f),
            end = Offset(w * 0.22f, h * 0.38f),
            strokeWidth = sw,
            cap = StrokeCap.Round,
        )
        drawLine(
            color = tint,
            start = Offset(w * 0.22f, h * 0.38f),
            end = Offset(w * 0.42f, h * 0.38f),
            strokeWidth = sw,
            cap = StrokeCap.Round,
        )
    }
}

@Composable
internal fun ArchivedSessionsPane(
    modifier: Modifier = Modifier,
    topPadding: Dp = 0.dp,
    bottomPadding: Dp = 96.dp,
    embeddedInPad: Boolean = false,
    externalQuery: String? = null,
    onExternalQueryChange: ((String) -> Unit)? = null,
    refreshNonce: Int = 0,
    onSessionOpened: () -> Unit = {},
    tokens: UiSkinTokens = LocalUiSkinTokens.current,
    provider: UiSurfaceProvider = LocalUiSurfaceProvider.current,
) {
    val context = LocalContext.current
    val deskPool = LocalDeskPool.current
    val hostIndex = LocalHostHubController.current.index
    val scope = rememberCoroutineScope()
    val activeHostId by if (deskPool != null) {
        deskPool.activeHostId.collectAsStateWithLifecycle()
    } else {
        remember { mutableStateOf("") }
    }
    val activeRuntime = remember(deskPool, activeHostId) { deskPool?.activeRuntime() }
    val activeUiState = activeRuntime?.state?.collectAsStateWithLifecycle()?.value
    val isOfflineDemo = deskPool == null || activeUiState?.offlineDemoMode == true
    val demoResetNonce by OfflineDemoArchivedSessionStore.shared.resetNonce.collectAsStateWithLifecycle()
    val appLanguage by AppLanguageStore.languageFlow.collectAsStateWithLifecycle()

    val hostSignature = remember(hostIndex, isOfflineDemo, appLanguage) {
        if (isOfflineDemo) {
            "offline-demo:${appLanguage.name}"
        } else {
            hostIndex.hosts.joinToString("|") { "${it.hostId}:${it.gatewayId}:${it.alias}:${it.shortCode}" } +
                "#${hostIndex.active}"
        }
    }
    val cache = remember(deskPool, isOfflineDemo) {
        if (isOfflineDemo) {
            ArchivedSessionsCache.offlineDemoShared
        } else {
            deskPool.archivedSessionsCache
        }
    }

    val controller = remember(deskPool, context, isOfflineDemo, cache) {
        val gateway: ArchivedSessionsGateway = if (isOfflineDemo) {
            OfflineDemoArchivedGateway(context = context)
        } else {
            PocketArchivedSessionsGateway(context, deskPool)
        }
        ArchivedSessionsController(
            scope = scope,
            gateway = gateway,
            cache = cache,
            initialHostSignature = hostSignature,
            onRestored = { restored ->
                if (deskPool != null) {
                    if (isOfflineDemo) {
                        withContext(Dispatchers.Main.immediate) {
                            val toast = context.localizedString(
                                R.string.home_archived_toast_restored,
                                restored.projection.displayTitle,
                                restored.deviceName,
                            )
                            deskPool.showActiveToast(toast)
                        }
                    } else {
                        val owner = resolveArchivedSessionOwner(deskPool.hosts.index(), restored)
                        val ownerHostId = owner?.hostId ?: restored.hostId
                        withContext(Dispatchers.Main.immediate) {
                            deskPool.refreshHostDirectoryAfterUnarchive(
                                hostId = ownerHostId,
                                restoredTimestampMs = restored.projection.timestampMs,
                            )
                            val toast = context.localizedString(
                                R.string.home_archived_toast_restored,
                                restored.projection.displayTitle,
                                restored.deviceName,
                            )
                            deskPool.showActiveToast(toast)
                        }
                    }
                }
            },
        )
    }

    var lastObservedRefreshNonce by remember(controller) { mutableIntStateOf(refreshNonce) }
    var lastObservedDemoResetNonce by remember(controller) { mutableIntStateOf(demoResetNonce) }
    LaunchedEffect(controller, hostSignature, refreshNonce, demoResetNonce) {
        val forcedByRefresh = refreshNonce != lastObservedRefreshNonce
        val forcedByDemoReset = demoResetNonce != lastObservedDemoResetNonce
        lastObservedRefreshNonce = refreshNonce
        lastObservedDemoResetNonce = demoResetNonce
        if (forcedByDemoReset && isOfflineDemo) {
            cache.clear()
        }
        controller.loadForHost(
            hostSignature = hostSignature,
            forceRefresh = forcedByRefresh || forcedByDemoReset,
        )
    }
    LaunchedEffect(controller, externalQuery) {
        if (externalQuery != null) {
            controller.updateQuery(externalQuery)
        }
    }

    val state by controller.state.collectAsStateWithLifecycle()
    val queryValue = externalQuery ?: state.query
    val onQueryChange: (String) -> Unit = { next ->
        if (onExternalQueryChange != null) {
            onExternalQueryChange(next)
        }
        controller.updateQuery(next)
    }

    val onInspect: (ArchivedSessionEntry) -> Unit = { entry ->
        if (deskPool != null) {
            val opened = deskPool.inspectArchivedSession(entry)
            if (opened) {
                onSessionOpened()
            } else {
                deskPool.showActiveToast(context.getString(R.string.home_archived_err_device_mismatch))
            }
        }
    }

    ArchivedSessionsPaneContent(
        state = state,
        query = queryValue,
        embeddedInPad = embeddedInPad,
        showInlineSearch = externalQuery == null,
        topPadding = topPadding,
        bottomPadding = bottomPadding,
        onQueryChange = onQueryChange,
        onSelectHost = controller::selectHost,
        onRetry = controller::refresh,
        onInspect = onInspect,
        onRestore = controller::restore,
        modifier = modifier,
        tokens = tokens,
        provider = provider,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ArchivedSessionsPaneContent(
    state: ArchivedSessionsState,
    query: String,
    embeddedInPad: Boolean,
    showInlineSearch: Boolean,
    topPadding: Dp,
    bottomPadding: Dp,
    onQueryChange: (String) -> Unit,
    onSelectHost: (String?) -> Unit,
    onRetry: () -> Unit,
    onInspect: (ArchivedSessionEntry) -> Unit,
    onRestore: (ArchivedSessionEntry) -> Unit,
    modifier: Modifier = Modifier,
    tokens: UiSkinTokens = LocalUiSkinTokens.current,
    provider: UiSurfaceProvider = LocalUiSurfaceProvider.current,
) {
    val visibleItems = remember(state) { state.visibleItems }
    val horizontalPad = if (embeddedInPad) 12.dp else 16.dp

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(top = topPadding),
    ) {
        if (showInlineSearch) {
            PocketTextField(
                value = query,
                onValueChange = onQueryChange,
                singleLine = true,
                placeholder = stringResource(R.string.home_archived_search_placeholder),
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = null,
                        tint = tokens.colors.inkSecondary,
                        modifier = Modifier.size(16.dp),
                    )
                },
                trailingIcon = {
                    when {
                        state.searchingRemote -> CircularProgressIndicator(
                            strokeWidth = 1.8.dp,
                            color = tokens.colors.accent,
                            modifier = Modifier.size(16.dp),
                        )

                        query.isNotEmpty() -> {
                            val clearDesc = stringResource(R.string.home_archived_cd_clear_search)
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(24.dp)
                                    .clip(CircleShape)
                                    .semantics { contentDescription = clearDesc }
                                    .clickable(role = Role.Button) { onQueryChange("") },
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = null,
                                    tint = tokens.colors.inkSecondary,
                                    modifier = Modifier.size(15.dp),
                                )
                            }
                        }
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = horizontalPad, vertical = 6.dp),
            )
        }

        if (state.hasDeviceFilter) {
            ArchivedDeviceFilterStrip(
                hosts = state.hosts,
                selectedHostId = state.selectedHostId,
                countForHost = state::countForHost,
                totalCount = state.entries.size,
                onSelectHost = onSelectHost,
                horizontalPad = horizontalPad,
                tokens = tokens,
                provider = provider,
            )
        }

        if (state.phase == ArchivedListPhase.CONTENT && state.scopedHostErrors.isNotEmpty()) {
            ArchivedPartialErrorBanner(
                errors = state.scopedHostErrors,
                onRetry = onRetry,
                horizontalPad = horizontalPad,
                tokens = tokens,
                provider = provider,
            )
        }

        PullToRefreshBox(
            isRefreshing = state.loading && state.phase != ArchivedListPhase.LOADING,
            onRefresh = onRetry,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            when (state.phase) {
                ArchivedListPhase.LOADING -> ArchivedLoadingState(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = horizontalPad, vertical = 24.dp),
                    tokens = tokens,
                )

                ArchivedListPhase.ERROR -> ArchivedLoadErrorState(
                    errors = state.scopedHostErrors,
                    onRetry = onRetry,
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = horizontalPad, vertical = 16.dp),
                    tokens = tokens,
                    provider = provider,
                )

                ArchivedListPhase.EMPTY -> ArchivedEmptyState(
                    title = stringResource(R.string.home_archived_empty_title),
                    subtitle = stringResource(R.string.home_archived_empty_subtitle),
                    actionLabel = null,
                    onAction = null,
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = horizontalPad, vertical = 16.dp),
                    tokens = tokens,
                    provider = provider,
                )

                ArchivedListPhase.CONTENT -> {
                    if (visibleItems.isEmpty()) {
                        ArchivedEmptyState(
                            title = stringResource(R.string.home_archived_search_empty_title),
                            subtitle = stringResource(R.string.home_archived_search_empty_subtitle),
                            actionLabel = if (query.isNotBlank()) stringResource(R.string.home_archived_clear_search) else null,
                            onAction = if (query.isNotBlank()) { { onQueryChange("") } } else null,
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState())
                                .padding(horizontal = horizontalPad, vertical = 16.dp),
                            tokens = tokens,
                            provider = provider,
                        )
                    } else {
                        val countText = if (query.isNotBlank()) {
                            stringResource(R.string.home_archived_search_count_fmt, visibleItems.size)
                        } else {
                            stringResource(R.string.home_archived_count_fmt, visibleItems.size)
                        }
                        Column(modifier = Modifier.fillMaxSize()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = horizontalPad, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = countText,
                                    fontSize = 11.sp,
                                    fontFamily = tokens.typography.metaFont,
                                    fontWeight = FontWeight.Medium,
                                    color = tokens.colors.inkSecondary,
                                    style = TabularNumStyle,
                                )
                                if (state.loading || state.searchingRemote) {
                                    CircularProgressIndicator(
                                        strokeWidth = 1.6.dp,
                                        color = tokens.colors.accent,
                                        modifier = Modifier.size(13.dp),
                                    )
                                }
                            }

                            LazyColumn(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth(),
                                contentPadding = PaddingValues(
                                    start = horizontalPad,
                                    end = horizontalPad,
                                    top = 4.dp,
                                    bottom = bottomPadding,
                                ),
                                verticalArrangement = Arrangement.spacedBy(if (embeddedInPad) 0.dp else 8.dp),
                            ) {
                                itemsIndexed(
                                    items = visibleItems,
                                    key = { _, entry -> entry.compositeKey },
                                ) { idx, entry ->
                                    if (embeddedInPad && idx > 0) {
                                        Box(modifier = Modifier.padding(start = 42.dp, end = 6.dp)) {
                                            provider.ChromeDivider(tokens = tokens)
                                        }
                                    }
                                    ArchivedSessionRow(
                                        entry = entry,
                                        isRestoring = entry.target in state.restoringTargets,
                                        restoreError = state.restoreErrors[entry.target],
                                        embeddedInPad = embeddedInPad,
                                        onInspect = { onInspect(entry) },
                                        onRestore = { onRestore(entry) },
                                        tokens = tokens,
                                        provider = provider,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ArchivedDeviceFilterStrip(
    hosts: List<ArchivedHostDescriptor>,
    selectedHostId: String?,
    countForHost: (String) -> Int,
    totalCount: Int,
    onSelectHost: (String?) -> Unit,
    horizontalPad: Dp,
    tokens: UiSkinTokens,
    provider: UiSurfaceProvider,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = horizontalPad, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val allLabel = stringResource(R.string.home_archived_all_devices)
        ArchivedDeviceFilterChip(
            label = if (totalCount > 0) "$allLabel · $totalCount" else allLabel,
            active = selectedHostId == null,
            onClick = { onSelectHost(null) },
            tokens = tokens,
            provider = provider,
        )
        hosts.forEach { host ->
            val count = countForHost(host.hostId)
            val label = if (count > 0) "${host.displayLabel} · $count" else host.displayLabel
            ArchivedDeviceFilterChip(
                label = label,
                active = selectedHostId == host.hostId,
                onClick = { onSelectHost(host.hostId) },
                tokens = tokens,
                provider = provider,
            )
        }
    }
}

@Composable
private fun ArchivedDeviceFilterChip(
    label: String,
    active: Boolean,
    onClick: () -> Unit,
    tokens: UiSkinTokens,
    provider: UiSurfaceProvider,
) {
    val tint = if (active) tokens.colors.accent else tokens.colors.inkSecondary
    val chipMod = with(provider) {
        Modifier
            .clip(tokens.shapes.chip)
            .chipSurface(tokens = tokens, tint = tokens.colors.accent, selected = active)
            .semantics {
                contentDescription = label
                selected = active
            }
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp)
    }
    Box(modifier = chipMod, contentAlignment = Alignment.Center) {
        Text(
            text = label,
            fontSize = 11.5.sp,
            fontFamily = tokens.typography.metaFont,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
            color = tint,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ArchivedPartialErrorBanner(
    errors: List<ArchivedHostError>,
    onRetry: () -> Unit,
    horizontalPad: Dp,
    tokens: UiSkinTokens,
    provider: UiSurfaceProvider,
) {
    val summary = errors.joinToString("；") { "${it.deviceLabel}（${it.message}）" }
    val containerMod = with(provider) {
        Modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalPad, vertical = 4.dp)
            .cardSurface(tokens = tokens)
            .border(0.85.dp, tokens.colors.warn.copy(alpha = 0.45f), tokens.shapes.card)
            .padding(horizontal = 12.dp, vertical = 8.dp)
    }
    Row(
        modifier = containerMod,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = Icons.Rounded.Warning,
            contentDescription = null,
            tint = tokens.colors.warn,
            modifier = Modifier.size(16.dp),
        )
        Text(
            text = stringResource(R.string.home_archived_partial_error_banner, summary),
            fontSize = 11.5.sp,
            lineHeight = 16.sp,
            fontFamily = tokens.typography.bodyFont,
            color = tokens.colors.inkPrimary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        PocketButton(
            text = stringResource(R.string.home_archived_retry),
            onClick = onRetry,
            tone = PocketButtonTone.SECONDARY,
            accentColor = tokens.colors.warn,
            compact = true,
        )
    }
}

@Composable
private fun ArchivedLoadingState(
    modifier: Modifier,
    tokens: UiSkinTokens,
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        CircularProgressIndicator(
            strokeWidth = 2.2.dp,
            color = tokens.colors.accent,
            modifier = Modifier.size(26.dp),
        )
        Spacer(Modifier.height(12.dp))
        Text(
            text = stringResource(R.string.home_archived_loading),
            fontSize = 13.sp,
            fontFamily = tokens.typography.bodyFont,
            color = tokens.colors.inkSecondary,
        )
    }
}

@Composable
private fun ArchivedLoadErrorState(
    errors: List<ArchivedHostError>,
    onRetry: () -> Unit,
    modifier: Modifier,
    tokens: UiSkinTokens,
    provider: UiSurfaceProvider,
) {
    val cardMod = with(provider) {
        Modifier
            .fillMaxWidth()
            .cardSurface(tokens = tokens)
            .padding(horizontal = 18.dp, vertical = 20.dp)
    }
    Box(modifier = modifier, contentAlignment = Alignment.TopCenter) {
        Column(
            modifier = cardMod,
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Warning,
                contentDescription = null,
                tint = tokens.colors.danger,
                modifier = Modifier.size(24.dp),
            )
            Text(
                text = stringResource(R.string.home_archived_load_error_title),
                fontSize = 14.5.sp,
                fontFamily = tokens.typography.titleFont,
                fontWeight = FontWeight.SemiBold,
                color = tokens.colors.inkPrimary,
                textAlign = TextAlign.Center,
            )
            errors.take(3).forEach { err ->
                Text(
                    text = "${err.deviceLabel}：${err.message}",
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    fontFamily = tokens.typography.bodyFont,
                    color = tokens.colors.inkSecondary,
                    textAlign = TextAlign.Center,
                )
            }
            Spacer(Modifier.height(4.dp))
            PocketButton(
                text = stringResource(R.string.home_archived_retry),
                onClick = onRetry,
                tone = PocketButtonTone.PRIMARY,
                compact = true,
                leadingIcon = { tint ->
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = null,
                        tint = tint,
                        modifier = Modifier.size(14.dp),
                    )
                },
            )
        }
    }
}

@Composable
private fun ArchivedEmptyState(
    title: String,
    subtitle: String,
    actionLabel: String?,
    onAction: (() -> Unit)?,
    modifier: Modifier,
    tokens: UiSkinTokens,
    provider: UiSurfaceProvider,
) {
    val cardMod = with(provider) {
        Modifier
            .fillMaxWidth()
            .cardSurface(tokens = tokens)
            .padding(horizontal = 18.dp, vertical = 22.dp)
    }
    Box(modifier = modifier, contentAlignment = Alignment.TopCenter) {
        Column(
            modifier = cardMod,
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            ArchivedBoxGlyph(tint = tokens.colors.inkSecondary, size = 24.dp)
            Spacer(Modifier.height(2.dp))
            Text(
                text = title,
                fontSize = 14.5.sp,
                fontFamily = tokens.typography.titleFont,
                fontWeight = FontWeight.SemiBold,
                color = tokens.colors.inkPrimary,
                textAlign = TextAlign.Center,
            )
            Text(
                text = subtitle,
                fontSize = 12.sp,
                lineHeight = 17.sp,
                fontFamily = tokens.typography.bodyFont,
                color = tokens.colors.inkSecondary,
                textAlign = TextAlign.Center,
            )
            if (actionLabel != null && onAction != null) {
                Spacer(Modifier.height(6.dp))
                PocketButton(
                    text = actionLabel,
                    onClick = onAction,
                    tone = PocketButtonTone.SECONDARY,
                    compact = true,
                )
            }
        }
    }
}

@Composable
private fun ArchivedSessionRow(
    entry: ArchivedSessionEntry,
    isRestoring: Boolean,
    restoreError: String?,
    embeddedInPad: Boolean,
    onInspect: () -> Unit,
    onRestore: () -> Unit,
    tokens: UiSkinTokens,
    provider: UiSurfaceProvider,
) {
    val timeLabel = SessionDisplayFormatters.localizedCompactRelativeTime(entry.archivedTimestampMs)
    val platformLabel = localizedPlatformName(entry.projection.agent)
    val rowMod = if (embeddedInPad) {
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onInspect)
            .padding(horizontal = 6.dp, vertical = 10.dp)
    } else {
        with(provider) {
            Modifier
                .fillMaxWidth()
                .cardSurface(tokens = tokens)
                .clip(tokens.shapes.card)
                .clickable(role = Role.Button, onClick = onInspect)
                .padding(horizontal = 12.dp, vertical = 11.dp)
        }
    }

    Row(
        modifier = rowMod,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        PocketRoleTile(
            roleKey = entry.projection.agent,
            size = 30.dp,
            nightMode = tokens.night,
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = entry.projection.displayTitle,
                fontSize = 14.sp,
                lineHeight = 19.sp,
                fontFamily = tokens.typography.titleFont,
                fontWeight = FontWeight.SemiBold,
                color = tokens.colors.inkPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = platformLabel,
                    fontSize = 11.sp,
                    fontFamily = tokens.typography.metaFont,
                    fontWeight = FontWeight.Medium,
                    color = tokens.colors.inkSecondary,
                    maxLines = 1,
                    softWrap = false,
                )
                Box(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .clip(tokens.shapes.badge)
                        .background(
                            tokens.colors.accent.copy(alpha = if (tokens.night) 0.18f else 0.11f),
                        )
                        .padding(horizontal = 6.dp, vertical = 1.5.dp),
                ) {
                    Text(
                        text = entry.displayDeviceIdentity,
                        fontSize = 10.5.sp,
                        fontFamily = tokens.typography.metaFont,
                        fontWeight = FontWeight.SemiBold,
                        color = tokens.colors.accent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (timeLabel.isNotEmpty()) {
                    Text(
                        text = timeLabel,
                        fontSize = 10.5.sp,
                        fontFamily = tokens.typography.metaFont,
                        color = tokens.colors.inkSecondary,
                        style = TabularNumStyle,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
            if (!restoreError.isNullOrBlank()) {
                Text(
                    text = restoreError,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    fontFamily = tokens.typography.bodyFont,
                    color = tokens.colors.danger,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        val restoreDesc = stringResource(
            R.string.home_archived_cd_restore_session,
            entry.projection.displayTitle,
        )
        PocketButton(
            text = when {
                isRestoring -> stringResource(R.string.home_archived_action_restoring)
                !restoreError.isNullOrBlank() -> stringResource(R.string.home_archived_retry)
                else -> stringResource(R.string.home_archived_action_restore)
            },
            onClick = onRestore,
            enabled = !isRestoring,
            tone = if (!restoreError.isNullOrBlank()) PocketButtonTone.DANGER else PocketButtonTone.SECONDARY,
            accentColor = if (!restoreError.isNullOrBlank()) null else tokens.colors.accent,
            compact = true,
            leadingIcon = if (isRestoring) {
                {
                    CircularProgressIndicator(
                        strokeWidth = 1.6.dp,
                        color = tokens.colors.accent,
                        modifier = Modifier.size(12.dp),
                    )
                }
            } else {
                { tint -> RestoreSessionGlyph(tint = tint, size = 13.dp) }
            },
            modifier = Modifier.semantics { contentDescription = restoreDesc },
        )
    }
}
