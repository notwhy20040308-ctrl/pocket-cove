package com.lumi.agentpocket

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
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

    if (layoutMode == QuotaLayoutMode.EDITORIAL_LEDGER) {
        Box(modifier = modifier.fillMaxWidth()) {
            JournalPlatformLedgerSection(
                platforms = visiblePlatforms,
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
        }
        return
    }

    val model = remember(visiblePlatforms, accountsByPlatform) {
        resolveUnifiedPlatformQuotaModel(
            visiblePlatforms = visiblePlatforms,
            accountsByPlatform = accountsByPlatform,
        )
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
                    UnifiedPlatformBentoGrid(
                        rows = model.rows,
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
                UnifiedPlatformBentoGrid(
                    rows = model.rows,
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
                        .clickable(role = Role.Button, onClick = onOpenHeatmap)
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Text(
                        text = heatmapLabel ?: stringResource(R.string.pad_shell_home_quota_heatmap),
                        color = uiTokens.colors.accent,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Medium,
                        fontFamily = uiTokens.typography.metaFont,
                    )
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                        contentDescription = null,
                        tint = uiTokens.colors.accent,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
        }

        UnifiedQuotaCardPresentation.BENTO_UNFRAMED -> {
            val heatmapFullDesc = stringResource(R.string.home_cd_usage_heatmap_full)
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
                        .semantics { contentDescription = heatmapFullDesc }
                        .clickable(onClick = onOpenHeatmap)
                        .padding(horizontal = 9.dp, vertical = 4.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        UsageHeatmapGridIcon(uiTokens.colors.accent, 12.5.dp)
                        Text(
                            text = heatmapLabel ?: stringResource(R.string.home_heatmap_recap),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = uiTokens.colors.inkPrimary,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun UnifiedPlatformBentoGrid(
    rows: List<PlatformBentoRow>,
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
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        rows.forEach { row ->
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
