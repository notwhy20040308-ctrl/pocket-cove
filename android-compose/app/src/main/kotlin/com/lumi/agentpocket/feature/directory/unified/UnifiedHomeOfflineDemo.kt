package com.lumi.agentpocket

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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

@Composable
internal fun UnifiedOfflineDemoEmptyActions(
    onScanQr: () -> Unit,
    onTryDemo: () -> Unit,
    onConnectPc: () -> Unit,
    tokens: UiSkinTokens = LocalUiSkinTokens.current,
    provider: UiSurfaceProvider = LocalUiSurfaceProvider.current,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 44.dp)
                .clip(tokens.shapes.chip)
                .background(tokens.colors.accent)
                .clickable(role = Role.Button, onClick = onScanQr)
                .padding(horizontal = 16.dp, vertical = 11.dp),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                QrScanIcon(tint = tokens.colors.onAccent, size = 16.dp)
                Text(
                    text = stringResource(R.string.qr_scanner_cta_scan),
                    fontSize = 13.sp,
                    lineHeight = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = tokens.colors.onAccent,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val tryDemoMod = with(provider) {
                Modifier
                    .weight(1f)
                    .heightIn(min = 42.dp)
                    .clip(tokens.shapes.chip)
                    .chipSurface(tokens = tokens, tint = tokens.colors.accent, selected = false)
                    .border(0.85.dp, tokens.colors.accent.copy(alpha = 0.45f), tokens.shapes.chip)
                    .clickable(role = Role.Button, onClick = onTryDemo)
                    .padding(horizontal = 14.dp, vertical = 10.dp)
            }
            Box(contentAlignment = Alignment.Center, modifier = tryDemoMod) {
                Text(
                    text = stringResource(R.string.demo_cta_try_offline),
                    fontSize = 12.5.sp,
                    lineHeight = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = tokens.colors.accent,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            val connectPcMod = with(provider) {
                Modifier
                    .weight(1f)
                    .heightIn(min = 42.dp)
                    .clip(tokens.shapes.chip)
                    .chipSurface(tokens = tokens, tint = Color.Unspecified, selected = false)
                    .clickable(role = Role.Button, onClick = onConnectPc)
                    .padding(horizontal = 14.dp, vertical = 10.dp)
            }
            Box(contentAlignment = Alignment.Center, modifier = connectPcMod) {
                Text(
                    text = stringResource(R.string.demo_cta_connect_pc),
                    fontSize = 12.5.sp,
                    lineHeight = 16.sp,
                    fontWeight = FontWeight.Medium,
                    color = tokens.colors.inkPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
