package com.lumi.agentpocket

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.core.port.HomeEmptyStateMode
import com.lumi.agentpocket.ui.components.controls.PocketButton
import com.lumi.agentpocket.ui.components.controls.PocketButtonTone
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.surface.UiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

@Composable
internal fun UnifiedOfflineDemoActivePill(
    onReset: () -> Unit,
    onExit: () -> Unit,
    tokens: UiSkinTokens = LocalUiSkinTokens.current,
    provider: UiSurfaceProvider = LocalUiSurfaceProvider.current,
) {
    val pillDesc = stringResource(R.string.demo_active_pill_desc)
    val resetDesc = stringResource(R.string.demo_reset_pill_desc)
    val activeChipMod = with(provider) {
        Modifier
            .clip(tokens.shapes.chip)
            .chipSurface(tokens = tokens, tint = tokens.colors.accent, selected = true)
            .semantics { contentDescription = pillDesc }
            .clickable(role = Role.Button, onClick = onExit)
            .padding(horizontal = 12.dp, vertical = 6.dp)
    }
    val resetChipMod = with(provider) {
        Modifier
            .clip(tokens.shapes.chip)
            .chipSurface(tokens = tokens, tint = Color.Unspecified, selected = false)
            .semantics { contentDescription = resetDesc }
            .clickable(role = Role.Button, onClick = onReset)
            .padding(horizontal = 11.dp, vertical = 6.dp)
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
            modifier = activeChipMod,
        ) {
            Box(
                modifier = Modifier
                    .size(6.5.dp)
                    .clip(CircleShape)
                    .background(tokens.colors.accent),
            )
            Text(
                text = stringResource(R.string.demo_active_pill_label),
                fontSize = 11.5.sp,
                lineHeight = 15.sp,
                fontFamily = tokens.typography.metaFont,
                fontWeight = FontWeight.SemiBold,
                color = if (tokens.night) tokens.colors.inkPrimary else tokens.colors.accent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Box(
            contentAlignment = Alignment.Center,
            modifier = resetChipMod,
        ) {
            Text(
                text = stringResource(R.string.demo_reset_pill_label),
                fontSize = 11.5.sp,
                lineHeight = 15.sp,
                fontFamily = tokens.typography.metaFont,
                fontWeight = FontWeight.Medium,
                color = tokens.colors.inkPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Single skin-adaptive Home empty/onboarding hero card shared by Liquid Glass and Paper Journal.
 * Renders via [LocalUiSkinTokens] + [LocalUiSurfaceProvider] with zero glass-on-glass and zero
 * skin-specific branches.
 */
@Composable
internal fun UnifiedHomeEmptyStateCard(
    mode: HomeEmptyStateMode,
    activeHostLabel: String,
    readyPlatforms: List<String>,
    firstReadyPlatform: String,
    onScanQr: () -> Unit,
    onTryDemo: () -> Unit,
    onConnectPc: () -> Unit,
    onRetryConnection: () -> Unit,
    onStartFirstSession: (String) -> Unit,
    onOpenArchived: () -> Unit,
    modifier: Modifier = Modifier,
    tokens: UiSkinTokens = LocalUiSkinTokens.current,
    provider: UiSurfaceProvider = LocalUiSurfaceProvider.current,
) {
    val cardMod = with(provider) {
        modifier
            .fillMaxWidth()
            .cardSurface(tokens = tokens)
            .padding(horizontal = 18.dp, vertical = 22.dp)
    }

    Column(
        modifier = cardMod,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        when (mode) {
            HomeEmptyStateMode.FreshUnpaired -> FreshUnpairedHeroBody(
                onScanQr = onScanQr,
                onTryDemo = onTryDemo,
                onConnectPc = onConnectPc,
                tokens = tokens,
            )

            HomeEmptyStateMode.PairedOffline -> PairedOfflineHeroBody(
                activeHostLabel = activeHostLabel,
                onRetryConnection = onRetryConnection,
                onScanQr = onScanQr,
                onTryDemo = onTryDemo,
                tokens = tokens,
            )

            HomeEmptyStateMode.ConnectedEmpty,
            HomeEmptyStateMode.ActiveSessions -> ConnectedEmptyHeroBody(
                readyPlatforms = readyPlatforms,
                firstReadyPlatform = firstReadyPlatform,
                onStartFirstSession = onStartFirstSession,
                onOpenArchived = onOpenArchived,
                onTryDemo = onTryDemo,
                tokens = tokens,
                provider = provider,
            )
        }
    }
}

@Composable
private fun EmptyHeroEmblem(
    tone: Color,
    tokens: UiSkinTokens,
    content: @Composable () -> Unit,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(42.dp)
            .clip(CircleShape)
            .background(tokens.colors.softTint(tone)),
    ) {
        content()
    }
}

@Composable
private fun FreshUnpairedHeroBody(
    onScanQr: () -> Unit,
    onTryDemo: () -> Unit,
    onConnectPc: () -> Unit,
    tokens: UiSkinTokens,
) {
    EmptyHeroEmblem(tone = tokens.colors.accent, tokens = tokens) {
        QrScanIcon(tint = tokens.colors.accent, size = 20.dp)
    }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Text(
            text = stringResource(R.string.home_onboarding_unpaired_title),
            fontSize = 18.sp,
            lineHeight = 24.sp,
            fontFamily = tokens.typography.titleFont,
            fontWeight = FontWeight.Bold,
            color = tokens.colors.inkPrimary,
            textAlign = TextAlign.Center,
        )
        Text(
            text = stringResource(R.string.home_onboarding_unpaired_subtitle),
            fontSize = 13.sp,
            lineHeight = 18.sp,
            fontFamily = tokens.typography.bodyFont,
            color = tokens.colors.inkSecondary,
            textAlign = TextAlign.Center,
        )
    }
    Spacer(Modifier.height(2.dp))
    PocketButton(
        text = stringResource(R.string.home_onboarding_cta_scan_qr),
        onClick = onScanQr,
        tone = PocketButtonTone.PRIMARY,
        leadingIcon = { tint -> QrScanIcon(tint = tint, size = 16.dp) },
        modifier = Modifier.fillMaxWidth(),
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PocketButton(
            text = stringResource(R.string.home_onboarding_cta_try_demo),
            onClick = onTryDemo,
            tone = PocketButtonTone.SECONDARY,
            accentColor = tokens.colors.accent,
            compact = true,
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 40.dp),
        )
        PocketButton(
            text = stringResource(R.string.home_onboarding_cta_manual_setup),
            onClick = onConnectPc,
            tone = PocketButtonTone.SECONDARY,
            compact = true,
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 40.dp),
        )
    }
    Text(
        text = stringResource(R.string.home_onboarding_unpaired_footer),
        fontSize = 11.5.sp,
        lineHeight = 16.sp,
        fontFamily = tokens.typography.metaFont,
        color = tokens.colors.inkSecondary,
        textAlign = TextAlign.Center,
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 2.dp),
    )
}

@Composable
private fun PairedOfflineHeroBody(
    activeHostLabel: String,
    onRetryConnection: () -> Unit,
    onScanQr: () -> Unit,
    onTryDemo: () -> Unit,
    tokens: UiSkinTokens,
) {
    val subtitle = if (activeHostLabel.isNotBlank()) {
        stringResource(R.string.home_empty_paired_offline_subtitle_named, activeHostLabel)
    } else {
        stringResource(R.string.home_empty_paired_offline_subtitle)
    }
    EmptyHeroEmblem(tone = tokens.colors.warn, tokens = tokens) {
        Icon(
            imageVector = Icons.Rounded.Refresh,
            contentDescription = null,
            tint = tokens.colors.warn,
            modifier = Modifier.size(21.dp),
        )
    }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Text(
            text = stringResource(R.string.home_empty_paired_offline_title),
            fontSize = 17.sp,
            lineHeight = 23.sp,
            fontFamily = tokens.typography.titleFont,
            fontWeight = FontWeight.Bold,
            color = tokens.colors.inkPrimary,
            textAlign = TextAlign.Center,
        )
        Text(
            text = subtitle,
            fontSize = 12.5.sp,
            lineHeight = 18.sp,
            fontFamily = tokens.typography.bodyFont,
            color = tokens.colors.inkSecondary,
            textAlign = TextAlign.Center,
        )
    }
    Spacer(Modifier.height(2.dp))
    PocketButton(
        text = stringResource(R.string.home_empty_cta_retry_connection),
        onClick = onRetryConnection,
        tone = PocketButtonTone.PRIMARY,
        leadingIcon = { tint ->
            Icon(
                imageVector = Icons.Rounded.Refresh,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(16.dp),
            )
        },
        modifier = Modifier.fillMaxWidth(),
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PocketButton(
            text = stringResource(R.string.home_empty_cta_rescan_qr),
            onClick = onScanQr,
            tone = PocketButtonTone.SECONDARY,
            accentColor = tokens.colors.accent,
            compact = true,
            leadingIcon = { tint -> QrScanIcon(tint = tint, size = 14.dp) },
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 40.dp),
        )
        PocketButton(
            text = stringResource(R.string.home_empty_cta_offline_demo),
            onClick = onTryDemo,
            tone = PocketButtonTone.SECONDARY,
            compact = true,
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 40.dp),
        )
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(tokens.shapes.input)
            .background(tokens.colors.insetBg)
            .padding(horizontal = 12.dp, vertical = 9.dp),
    ) {
        Text(
            text = stringResource(R.string.home_empty_paired_offline_tailscale_hint),
            fontSize = 11.5.sp,
            lineHeight = 16.5.sp,
            fontFamily = tokens.typography.bodyFont,
            color = tokens.colors.inkSecondary,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ConnectedEmptyHeroBody(
    readyPlatforms: List<String>,
    firstReadyPlatform: String,
    onStartFirstSession: (String) -> Unit,
    onOpenArchived: () -> Unit,
    onTryDemo: () -> Unit,
    tokens: UiSkinTokens,
    provider: UiSurfaceProvider,
) {
    EmptyHeroEmblem(tone = tokens.colors.connectedAccent, tokens = tokens) {
        Icon(
            imageVector = Icons.Rounded.Check,
            contentDescription = null,
            tint = tokens.colors.connectedAccent,
            modifier = Modifier.size(21.dp),
        )
    }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Text(
            text = stringResource(R.string.home_empty_connected_title),
            fontSize = 17.sp,
            lineHeight = 23.sp,
            fontFamily = tokens.typography.titleFont,
            fontWeight = FontWeight.Bold,
            color = tokens.colors.inkPrimary,
            textAlign = TextAlign.Center,
        )
        Text(
            text = stringResource(R.string.home_empty_connected_subtitle),
            fontSize = 12.5.sp,
            lineHeight = 18.sp,
            fontFamily = tokens.typography.bodyFont,
            color = tokens.colors.inkSecondary,
            textAlign = TextAlign.Center,
        )
    }
    if (readyPlatforms.isNotEmpty()) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            readyPlatforms.forEach { platform ->
                val label = localizedPlatformName(platform)
                val chipMod = with(provider) {
                    Modifier
                        .clip(tokens.shapes.chip)
                        .chipSurface(tokens = tokens, tint = Color.Unspecified, selected = false)
                        .clickable(role = Role.Button) { onStartFirstSession(platform) }
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                }
                Row(
                    modifier = chipMod,
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    PocketRoleTile(
                        roleKey = platform,
                        size = 15.dp,
                        nightMode = tokens.night,
                    )
                    Text(
                        text = label,
                        fontSize = 12.sp,
                        lineHeight = 15.sp,
                        fontFamily = tokens.typography.metaFont,
                        fontWeight = FontWeight.Medium,
                        color = tokens.colors.inkPrimary,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
    Spacer(Modifier.height(2.dp))
    PocketButton(
        text = stringResource(R.string.home_empty_cta_start_first),
        onClick = { onStartFirstSession(firstReadyPlatform) },
        tone = PocketButtonTone.PRIMARY,
        leadingIcon = { tint ->
            Icon(
                imageVector = Icons.Rounded.Add,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(16.dp),
            )
        },
        modifier = Modifier.fillMaxWidth(),
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PocketButton(
            text = stringResource(R.string.home_group_archived),
            onClick = onOpenArchived,
            tone = PocketButtonTone.SECONDARY,
            compact = true,
            leadingIcon = { tint -> ArchivedBoxGlyph(tint = tint, size = 14.dp) },
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 40.dp),
        )
        PocketButton(
            text = stringResource(R.string.home_empty_cta_offline_sample),
            onClick = onTryDemo,
            tone = PocketButtonTone.SECONDARY,
            compact = true,
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 40.dp),
        )
    }
}
