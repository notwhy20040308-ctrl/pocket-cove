package com.lumi.agentpocket

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.components.controls.PocketSectionCard
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.QuotaLayoutMode
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

/**
 * Presentation container style for the single-owner [UnifiedPlatformQuotaCard].
 * Both Phone and Pad share the exact same Bento row solver, ledger delegation, and tile grid.
 */
internal enum class UnifiedQuotaCardPresentation {
    /** Phone home: floating Bento tiles beneath a section header + heatmap chip. */
    BENTO_UNFRAMED,

    /** Pad home: Bento tiles framed inside `:core:ui-components` [PocketSectionCard]. */
    BENTO_SECTION_CARD,
}

@Immutable
internal data class UnifiedPlatformQuotaRowSpec(
    val rows: List<PlatformBentoRow>,
    val visiblePlatforms: List<String>,
)

internal fun resolveUnifiedPlatformQuotaModel(
    visiblePlatforms: List<String>,
    accountsByPlatform: Map<String, List<WorkbenchModels.AccountQuotaOverview>>,
): UnifiedPlatformQuotaRowSpec {
    val normalized = visiblePlatforms.distinct()
    val rows = buildPlatformBentoRows(normalized) { platform ->
        val accounts = accountsByPlatform[platform].orEmpty()
        extractPlatformPoolGauges(accounts.firstOrNull()).size >= 2
    }
    return UnifiedPlatformQuotaRowSpec(
        rows = rows,
        visiblePlatforms = normalized,
    )
}

internal fun resolveUnifiedQuotaLayoutMode(
    pocketTokens: UiSkinTokens,
    uiTokens: UiSkinTokens,
): QuotaLayoutMode {
    if (uiTokens.skinId == pocketTokens.skinId && uiTokens.night == pocketTokens.night) {
        return uiTokens.capabilities.quotaLayout
    }
    return when (pocketTokens.capabilities.quotaLayout) {
        QuotaLayoutMode.BENTO_RINGS -> QuotaLayoutMode.BENTO_RINGS
        QuotaLayoutMode.EDITORIAL_LEDGER -> QuotaLayoutMode.EDITORIAL_LEDGER
    }
}

/**
 * Single-owner Platform & Quota card shared by Phone ([UnifiedHomeScreen]) and Pad ([PadHomeDashboard]).
 *
 * - `QuotaLayoutMode.EDITORIAL_LEDGER` delegates directly to [JournalPlatformLedgerSection].
 * - `QuotaLayoutMode.BENTO_RINGS` renders via `:core:ui-contract` [LocalUiSkinTokens] /
 *   [LocalUiSurfaceProvider] and `:core:ui-components` [PocketSectionCard].
 */
@Composable
internal fun UnifiedPlatformQuotaCard(
    visiblePlatforms: List<String>,
    sessionsByPlatform: Map<String, List<SessionProjection>>,
    accountsByPlatform: Map<String, List<WorkbenchModels.AccountQuotaOverview>>,
    onOpenPlatform: (String) -> Unit,
    onOpenHeatmap: () -> Unit,
    modifier: Modifier = Modifier,
    presentation: UnifiedQuotaCardPresentation = UnifiedQuotaCardPresentation.BENTO_UNFRAMED,
    online: Boolean = true,
    loading: Boolean = false,
    platformCounts: Map<String, Int> = emptyMap(),
    sectionTitle: String? = null,
    heatmapLabel: String? = null,
    onQuickPlatform: (String) -> Unit = onOpenPlatform,
    onHoldPlatform: (String) -> Unit = {},
    onMoveQuick: (Offset) -> Unit = {},
    onReleaseQuick: () -> Unit = {},
    onCancelQuick: () -> Unit = {},
) {
    val uiTokens = LocalUiSkinTokens.current
    val layoutMode = uiTokens.capabilities.quotaLayout
    val partition = remember(visiblePlatforms, sessionsByPlatform, accountsByPlatform, platformCounts) {
        partitionHomePlatforms(
            visiblePlatforms = visiblePlatforms,
            sessionsByPlatform = sessionsByPlatform,
            accountsByPlatform = accountsByPlatform,
            platformCounts = platformCounts,
        )
    }

    if (layoutMode == QuotaLayoutMode.EDITORIAL_LEDGER) {
        Column(
            modifier = modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            JournalPlatformLedgerSection(
                platforms = partition.heroPlatforms,
                byPlatform = sessionsByPlatform,
                accountsByPlatform = accountsByPlatform,
                night = uiTokens.night,
                palette = uiTokens.palette,
                onOpenPlatform = onOpenPlatform,
                onQuick = onQuickPlatform,
                onHold = onHoldPlatform,
                onMove = onMoveQuick,
                onRelease = onReleaseQuick,
                onCancel = onCancelQuick,
                onOpenHeatmap = onOpenHeatmap,
                online = online,
                loading = loading,
                platformCounts = platformCounts,
                sectionTitle = sectionTitle,
                heatmapLabel = heatmapLabel,
                tokens = uiTokens,
                provider = LocalUiSurfaceProvider.current,
            )
            if (partition.idlePlatforms.isNotEmpty()) {
                UnifiedIdlePlatformsStrip(
                    idlePlatforms = partition.idlePlatforms,
                    sessionsByPlatform = sessionsByPlatform,
                    platformCounts = platformCounts,
                    onOpenPlatform = onOpenPlatform,
                    uiTokens = uiTokens,
                )
            }
        }
        return
    }

    when (presentation) {
        UnifiedQuotaCardPresentation.BENTO_SECTION_CARD -> {
            PocketSectionCard(
                modifier = modifier.clip(uiTokens.shapes.card),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    UnifiedQuotaCardHeader(
                        presentation = presentation,
                        uiTokens = uiTokens,
                        sectionTitle = sectionTitle,
                        heatmapLabel = heatmapLabel,
                        onOpenHeatmap = onOpenHeatmap,
                    )
                    UnifiedHeroPlatformBentoGrid(
                        heroPlatforms = partition.heroPlatforms,
                        sessionsByPlatform = sessionsByPlatform,
                        accountsByPlatform = accountsByPlatform,
                        night = uiTokens.night,
                        palette = uiTokens.palette,
                        online = online,
                        loading = loading,
                        platformCounts = platformCounts,
                        onOpenPlatform = onOpenPlatform,
                        onQuickPlatform = onQuickPlatform,
                        onHoldPlatform = onHoldPlatform,
                        onMoveQuick = onMoveQuick,
                        onReleaseQuick = onReleaseQuick,
                        onCancelQuick = onCancelQuick,
                    )
                    if (partition.idlePlatforms.isNotEmpty()) {
                        UnifiedIdlePlatformsStrip(
                            idlePlatforms = partition.idlePlatforms,
                            sessionsByPlatform = sessionsByPlatform,
                            platformCounts = platformCounts,
                            onOpenPlatform = onOpenPlatform,
                            uiTokens = uiTokens,
                        )
                    }
                }
            }
        }

        UnifiedQuotaCardPresentation.BENTO_UNFRAMED -> {
            Column(
                modifier = modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                UnifiedQuotaCardHeader(
                    presentation = presentation,
                    uiTokens = uiTokens,
                    sectionTitle = sectionTitle,
                    heatmapLabel = heatmapLabel,
                    onOpenHeatmap = onOpenHeatmap,
                )
                UnifiedHeroPlatformBentoGrid(
                    heroPlatforms = partition.heroPlatforms,
                    sessionsByPlatform = sessionsByPlatform,
                    accountsByPlatform = accountsByPlatform,
                    night = uiTokens.night,
                    palette = uiTokens.palette,
                    online = online,
                    loading = loading,
                    platformCounts = platformCounts,
                    onOpenPlatform = onOpenPlatform,
                    onQuickPlatform = onQuickPlatform,
                    onHoldPlatform = onHoldPlatform,
                    onMoveQuick = onMoveQuick,
                    onReleaseQuick = onReleaseQuick,
                    onCancelQuick = onCancelQuick,
                )
                if (partition.idlePlatforms.isNotEmpty()) {
                    UnifiedIdlePlatformsStrip(
                        idlePlatforms = partition.idlePlatforms,
                        sessionsByPlatform = sessionsByPlatform,
                        platformCounts = platformCounts,
                        onOpenPlatform = onOpenPlatform,
                        uiTokens = uiTokens,
                    )
                }
            }
        }
    }
}

@Composable
private fun UnifiedQuotaCardHeader(
    presentation: UnifiedQuotaCardPresentation,
    uiTokens: UiSkinTokens,
    sectionTitle: String?,
    heatmapLabel: String?,
    onOpenHeatmap: () -> Unit,
) {
    val uiSurfaceProvider = LocalUiSurfaceProvider.current
    val chipSurfaceMod = with(uiSurfaceProvider) {
        Modifier.chipSurface(
            tokens = uiTokens,
            tint = uiTokens.colors.accent,
            selected = false,
        )
    }
    val heatmapIconDesc = stringResource(R.string.home_heatmap_icon_cd)

    when (presentation) {
        UnifiedQuotaCardPresentation.BENTO_SECTION_CARD -> {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = sectionTitle ?: stringResource(R.string.pad_shell_home_quota_title),
                    color = uiTokens.colors.inkPrimary,
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = uiTokens.typography.titleFont,
                )
                Row(
                    modifier = Modifier
                        .clip(uiTokens.shapes.chip)
                        .then(chipSurfaceMod)
                        .semantics { contentDescription = heatmapIconDesc }
                        .clickable(role = Role.Button, onClick = onOpenHeatmap)
                        .padding(horizontal = 9.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    MiniHeatmapMatrixIcon(tint = uiTokens.colors.accent, size = 14.dp)
                    if (!heatmapLabel.isNullOrBlank()) {
                        Text(
                            text = heatmapLabel,
                            color = uiTokens.colors.accent,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Medium,
                            fontFamily = uiTokens.typography.metaFont,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                        contentDescription = null,
                        tint = uiTokens.colors.inkSecondary,
                        modifier = Modifier.size(13.dp),
                    )
                }
            }
        }

        UnifiedQuotaCardPresentation.BENTO_UNFRAMED -> {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = sectionTitle ?: stringResource(R.string.home_section_platforms_quota),
                    fontSize = 12.5.sp,
                    fontFamily = uiTokens.typography.titleFont,
                    fontWeight = FontWeight.SemiBold,
                    color = uiTokens.colors.inkSecondary,
                    modifier = Modifier.weight(1f),
                )
                Box(
                    modifier = Modifier
                        .clip(uiTokens.shapes.chip)
                        .then(chipSurfaceMod)
                        .semantics { contentDescription = heatmapIconDesc }
                        .clickable(role = Role.Button, onClick = onOpenHeatmap)
                        .padding(horizontal = 9.dp, vertical = 5.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        MiniHeatmapMatrixIcon(tint = uiTokens.colors.accent, size = 14.dp)
                        if (!heatmapLabel.isNullOrBlank()) {
                            Text(
                                text = heatmapLabel,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = uiTokens.colors.inkPrimary,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                            contentDescription = null,
                            tint = uiTokens.colors.inkSecondary,
                            modifier = Modifier.size(13.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MiniHeatmapMatrixIcon(
    tint: Color,
    size: Dp = 14.dp,
) {
    Canvas(modifier = Modifier.size(size)) {
        val cols = 3
        val rows = 3
        val gap = this.size.width * 0.11f
        val cell = (this.size.width - gap * (cols - 1)) / cols
        val radius = CornerRadius(cell * 0.30f, cell * 0.30f)
        val alphas = floatArrayOf(
            0.28f, 0.72f, 0.44f,
            0.86f, 1.00f, 0.62f,
            0.36f, 0.90f, 0.52f,
        )
        var index = 0
        for (row in 0 until rows) {
            for (col in 0 until cols) {
                drawRoundRect(
                    color = tint.copy(alpha = alphas[index++]),
                    topLeft = Offset(col * (cell + gap), row * (cell + gap)),
                    size = Size(cell, cell),
                    cornerRadius = radius,
                )
            }
        }
    }
}

@Composable
private fun UnifiedHeroPlatformBentoGrid(
    heroPlatforms: List<String>,
    sessionsByPlatform: Map<String, List<SessionProjection>>,
    accountsByPlatform: Map<String, List<WorkbenchModels.AccountQuotaOverview>>,
    night: Boolean,
    palette: String,
    online: Boolean,
    loading: Boolean,
    platformCounts: Map<String, Int>,
    onOpenPlatform: (String) -> Unit,
    onQuickPlatform: (String) -> Unit,
    onHoldPlatform: (String) -> Unit,
    onMoveQuick: (Offset) -> Unit,
    onReleaseQuick: () -> Unit,
    onCancelQuick: () -> Unit,
) {
    if (heroPlatforms.isEmpty()) return
    val rowSpec = remember(heroPlatforms, accountsByPlatform) {
        resolveUnifiedPlatformQuotaModel(heroPlatforms, accountsByPlatform)
    }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        rowSpec.rows.forEach { row ->
            when (row) {
                is PlatformBentoRow.Wide -> {
                    val platform = row.platform
                    PlatformQuotaGridTile(
                        platform = platform,
                        sessions = sessionsByPlatform[platform].orEmpty(),
                        accounts = accountsByPlatform[platform].orEmpty(),
                        night = night,
                        palette = palette,
                        wideMode = true,
                        online = online,
                        loading = loading,
                        sessionCountOverride = platformCounts[platform],
                        onOpen = { onOpenPlatform(platform) },
                        onQuick = { onQuickPlatform(platform) },
                        onHold = { onHoldPlatform(platform) },
                        onMove = onMoveQuick,
                        onRelease = onReleaseQuick,
                        onCancel = onCancelQuick,
                        modifier = Modifier.fillMaxWidth(),
                        compactHeroMode = false,
                    )
                }

                is PlatformBentoRow.PairRow -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(IntrinsicSize.Max),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        listOfNotNull(row.left, row.right).forEach { platform ->
                            PlatformQuotaGridTile(
                                platform = platform,
                                sessions = sessionsByPlatform[platform].orEmpty(),
                                accounts = accountsByPlatform[platform].orEmpty(),
                                night = night,
                                palette = palette,
                                wideMode = false,
                                online = online,
                                loading = loading,
                                sessionCountOverride = platformCounts[platform],
                                onOpen = { onOpenPlatform(platform) },
                                onQuick = { onQuickPlatform(platform) },
                                onHold = { onHoldPlatform(platform) },
                                onMove = onMoveQuick,
                                onRelease = onReleaseQuick,
                                onCancel = onCancelQuick,
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight(),
                                compactHeroMode = false,
                            )
                        }
                        if (row.right == null) {
                            Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun UnifiedIdlePlatformsStrip(
    idlePlatforms: List<String>,
    sessionsByPlatform: Map<String, List<SessionProjection>>,
    platformCounts: Map<String, Int>,
    onOpenPlatform: (String) -> Unit,
    uiTokens: UiSkinTokens,
) {
    val surfaceProvider = LocalUiSurfaceProvider.current
    val stripMod = with(surfaceProvider) {
        Modifier
            .fillMaxWidth()
            .heightIn(min = 36.dp)
            .cardSurface(
                tokens = uiTokens,
                elevated = false,
                accentEdge = null,
                shape = uiTokens.shapes.input,
            )
    }
    Row(
        modifier = stripMod
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 11.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = stringResource(R.string.home_platform_idle_label),
            fontSize = 11.sp,
            fontFamily = uiTokens.typography.metaFont,
            fontWeight = FontWeight.Medium,
            color = uiTokens.colors.inkSecondary.copy(alpha = 0.80f),
            maxLines = 1,
            softWrap = false,
        )
        idlePlatforms.forEach { platform ->
            val count = maxOf(sessionsByPlatform[platform].orEmpty().size, platformCounts[platform] ?: 0)
            val pillMod = with(surfaceProvider) {
                Modifier
                    .height(26.dp)
                    .clip(uiTokens.shapes.chip)
                    .chipSurface(
                        tokens = uiTokens,
                        tint = uiTokens.colors.inkSecondary,
                        selected = false,
                    )
                    .clickable(role = Role.Button) { onOpenPlatform(platform) }
                    .padding(horizontal = 8.dp)
            }
            Row(
                modifier = pillMod,
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                PocketRoleTile(roleKey = platform, size = 16.dp, nightMode = uiTokens.night)
                Text(
                    text = localizedPlatformName(platform),
                    fontSize = 11.5.sp,
                    fontFamily = uiTokens.typography.bodyFont,
                    fontWeight = FontWeight.Medium,
                    color = uiTokens.colors.inkPrimary,
                    maxLines = 1,
                    softWrap = false,
                )
                Text(
                    text = "$count",
                    fontSize = 11.sp,
                    fontFamily = uiTokens.typography.metaFont,
                    fontWeight = FontWeight.Medium,
                    color = uiTokens.colors.inkSecondary,
                    style = TabularNumStyle,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}
