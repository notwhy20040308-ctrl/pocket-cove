package com.lumi.agentpocket

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lumi.agentpocket.ui.components.controls.PocketSectionCard
import com.lumi.agentpocket.ui.contract.surface.UiSurfaceRole
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import androidx.compose.ui.graphics.Color
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

internal object HomeBentoBuiltInWidgets {
    const val ID_PLATFORM_QUOTA: String = "platform_quota"
    const val ID_PROJECT_HUB: String = "project_hub"
    const val ID_QUICK_TOOLS: String = "quick_tools"

    private val builtInDescriptors: List<HomeBentoWidgetDescriptor> = listOf(
        HomeBentoWidgetDescriptor(
            id = ID_PLATFORM_QUOTA,
            title = "平台与额度",
            columnSpan = 2,
            order = 10,
            defaultVisible = true,
            removable = true,
            portContent = { ctx -> PadHomePlatformQuotaWidget(ctx) },
        ),
        HomeBentoWidgetDescriptor(
            id = ID_PROJECT_HUB,
            title = "工程中枢",
            columnSpan = 2,
            order = 20,
            defaultVisible = true,
            removable = true,
            portContent = { ctx -> PadHomeProjectHubWidget(ctx) },
        ),
        HomeBentoWidgetDescriptor(
            id = ID_QUICK_TOOLS,
            title = "快捷入口",
            columnSpan = 1,
            order = 30,
            defaultVisible = false,
            removable = true,
            portContent = { ctx -> PadHomeQuickToolsWidget(ctx) },
        ),
    )

    fun ensureRegistered() {
        for (descriptor in builtInDescriptors) {
            if (HomeBentoRegistry.resolve(descriptor.id) == null) {
                HomeBentoRegistry.register(descriptor)
            }
        }
    }
}

internal object HomeBentoLayoutPrefs {
    private const val PREFS_NAME = "pad_home_bento_layout_prefs"
    private const val KEY_ORDERED_IDS = "ordered_ids"
    private const val KEY_HIDDEN_IDS = "hidden_ids"

    fun load(context: Context): HomeBentoLayoutState = runCatching {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        deserializeHomeBentoLayout(
            orderedRaw = prefs.getString(KEY_ORDERED_IDS, null),
            hiddenRaw = prefs.getString(KEY_HIDDEN_IDS, null),
        )
    }.getOrDefault(HomeBentoLayoutState())

    fun save(context: Context, state: HomeBentoLayoutState) {
        runCatching {
            val (orderedRaw, hiddenRaw) = serializeHomeBentoLayout(state)
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_ORDERED_IDS, orderedRaw)
                .putString(KEY_HIDDEN_IDS, hiddenRaw)
                .apply()
        }
    }

    fun reset(context: Context) {
        runCatching {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .remove(KEY_ORDERED_IDS)
                .remove(KEY_HIDDEN_IDS)
                .apply()
        }
    }
}

@Composable
internal fun PadHomePlatformQuotaWidget(ctx: HomeBentoWidgetContext) {
    PadHomeQuotaSection(
        directorySlice = ctx.directorySlice,
        selectedPlatform = ctx.selectedPlatform,
        onSelectPlatform = ctx.actions.onSelectPlatform,
        onOpenHeatmap = ctx.actions.onOpenHeatmap,
    )
}

@Composable
internal fun PadHomeProjectHubWidget(ctx: HomeBentoWidgetContext) {
    if (!ctx.effectiveHubEnabled) return
    PadHomeProjectHubCard(
        modalsHubSlice = ctx.modalsHubSlice,
        onOpenProjectHub = ctx.actions.onOpenProjectHub,
        onOpenArchitecture = ctx.actions.onOpenArchitecture,
    )
}

@Composable
internal fun PadHomeQuickToolsWidget(ctx: HomeBentoWidgetContext) {
    val tokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val extensionHost = LocalPocketExtensionHost.current
    val extensionQuickEntries = remember(extensionHost) {
        extensionHost?.homeEntries.orEmpty().filter { it.showInPadQuickTools }
    }
    val extensionBadges = extensionQuickEntries.map { entry ->
        val count by entry.badgeCount.collectAsStateWithLifecycle()
        val label = stringResource(entry.labelRes)
        Triple(entry, count, label)
    }
    val archFlow = remember(ctx.modalsHubSlice) {
        ctx.modalsHubSlice
            .map { it.architecture.developerEnabled }
            .distinctUntilChanged()
    }
    val showArchitecture by archFlow.collectAsStateWithLifecycle(
        initialValue = ctx.modalsHubSlice.value.architecture.developerEnabled,
    )

    val entries = buildList {
        if (showArchitecture) {
            add(
                QuickToolTileSpec(
                    label = stringResource(R.string.hub_home_arch),
                    badge = null,
                    onClick = ctx.actions.onOpenArchitecture,
                    icon = { tint ->
                        Icon(
                            imageVector = Icons.Rounded.Build,
                            contentDescription = null,
                            tint = tint,
                            modifier = Modifier.size(15.dp),
                        )
                    },
                ),
            )
        }
        extensionBadges.forEach { (extEntry, badgeCount, label) ->
            add(
                QuickToolTileSpec(
                    label = label,
                    badge = badgeCount.takeIf { it > 0 }?.coerceAtMost(99)?.toString(),
                    onClick = {
                        ctx.actions.onDismissModal?.invoke()
                        extEntry.open()
                    },
                    icon = { tint ->
                        extEntry.Icon(tint = tint, size = 15.dp)
                    },
                ),
            )
        }
        ctx.actions.onOpenTopology?.let { openTopology ->
            add(
                QuickToolTileSpec(
                    label = stringResource(R.string.pad_cmd_topology),
                    badge = null,
                    onClick = openTopology,
                    icon = { tint ->
                        PadTopologyGraphGlyph(tint = tint, size = 15.dp)
                    },
                ),
            )
        }
        add(
            QuickToolTileSpec(
                label = stringResource(R.string.pad_shell_nav_settings),
                badge = null,
                onClick = ctx.actions.onOpenSettings,
                icon = { tint ->
                    Icon(
                        imageVector = Icons.Rounded.Settings,
                        contentDescription = null,
                        tint = tint,
                        modifier = Modifier.size(15.dp),
                    )
                },
            ),
        )
        add(
            QuickToolTileSpec(
                label = stringResource(R.string.pad_shell_home_refresh),
                badge = null,
                onClick = ctx.actions.onRefreshDirectory,
                icon = { tint ->
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = null,
                        tint = tint,
                        modifier = Modifier.size(15.dp),
                    )
                },
            ),
        )
        add(
            QuickToolTileSpec(
                label = stringResource(R.string.pad_home_new_session),
                badge = null,
                onClick = { ctx.actions.onCreateSession(ctx.selectedPlatform ?: "codex") },
                icon = { tint ->
                    Icon(
                        imageVector = Icons.Rounded.Add,
                        contentDescription = null,
                        tint = tint,
                        modifier = Modifier.size(15.dp),
                    )
                },
            ),
        )
    }

    val tileShape = RoundedCornerShape(10.dp)
    PocketSectionCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "快捷入口",
                color = tokens.colors.inkPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = tokens.typography.titleFont,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            entries.chunked(2).forEach { pair ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    pair.forEach { item ->
                        val insetMod = with(surfaceProvider) {
                            Modifier.surfaceRole(
                                role = UiSurfaceRole.INSET,
                                tokens = tokens,
                                shape = tileShape,
                                tint = Color.Unspecified,
                                active = false,
                            )
                        }
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .then(insetMod)
                                .clickable(role = Role.Button, onClick = item.onClick)
                                .padding(horizontal = 10.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(7.dp),
                        ) {
                            item.icon(tokens.colors.accent)
                            Text(
                                text = item.label,
                                color = tokens.colors.inkPrimary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                fontFamily = tokens.typography.metaFont,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (item.badge != null) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(tokens.colors.accent)
                                        .padding(horizontal = 5.dp, vertical = 1.dp),
                                ) {
                                    Text(
                                        text = item.badge,
                                        color = tokens.colors.onAccent,
                                        fontSize = 9.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        fontFamily = tokens.typography.metaFont,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }
                    if (pair.size == 1) {
                        Box(modifier = Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

private data class QuickToolTileSpec(
    val label: String,
    val badge: String?,
    val onClick: () -> Unit,
    val icon: @Composable (androidx.compose.ui.graphics.Color) -> Unit,
)
