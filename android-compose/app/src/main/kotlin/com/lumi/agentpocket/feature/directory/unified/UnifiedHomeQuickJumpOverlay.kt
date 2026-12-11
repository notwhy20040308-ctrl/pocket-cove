package com.lumi.agentpocket

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

@Composable
internal fun BoxScope.UnifiedQuickJumpOverlay(
    platform: String,
    latest: List<SessionProjection>,
    quickSelection: String?,
    quickBounds: MutableMap<String, Rect>,
    onClose: () -> Unit,
    onOpenSession: (SessionProjection) -> Unit,
    tokens: UiSkinTokens = LocalUiSkinTokens.current,
) {
    val provider = LocalUiSurfaceProvider.current
    val scrimColor = if (tokens.capabilities.floatingChrome) {
        Color.Black.copy(alpha = if (tokens.night) 0.56f else 0.38f)
    } else {
        Color(0xFF14110E).copy(alpha = if (tokens.night) 0.58f else 0.34f)
    }
    Box(
        Modifier
            .fillMaxSize()
            .background(scrimColor)
            .clickable(onClick = onClose),
    )
    val modalShape = tokens.shapes.dialog
    val panelSurface = with(provider) {
        Modifier
            .align(Alignment.BottomCenter)
            .navigationBarsPadding()
            .padding(start = 16.dp, end = 16.dp, bottom = 86.dp)
            .fillMaxWidth()
            .clip(modalShape)
            .then(
                if (tokens.capabilities.floatingChrome) {
                    Modifier.background(tokens.colors.modalBg.copy(alpha = if (tokens.night) 0.94f else 0.95f))
                } else {
                    Modifier
                },
            )
            .dialogBackdropSurface(
                tokens = tokens,
                shape = modalShape,
                hasWindowBlur = false,
            )
    }
    Column(
        modifier = panelSurface.padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PocketRoleTile(platform, 24.dp, tokens.night)
            Text(
                text = stringResource(R.string.home_quick_jump_title, localizedPlatformName(platform)),
                fontSize = 15.sp,
                fontFamily = tokens.typography.titleFont,
                fontWeight = FontWeight.Bold,
                color = tokens.colors.inkPrimary,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onClose, modifier = Modifier.size(30.dp)) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = stringResource(R.string.common_close),
                    tint = tokens.colors.inkSecondary,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
        HorizontalDivider(
            thickness = if (tokens.capabilities.showEditorialDoubleRules) 0.8.dp else 0.6.dp,
            color = tokens.colors.divider,
        )
        latest.forEachIndexed { index, session ->
            if (index > 0) {
                HorizontalDivider(
                    thickness = 0.5.dp,
                    color = tokens.colors.divider.copy(alpha = 0.72f),
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
            DirectorySessionRow(
                session = session,
                night = tokens.night,
                palette = tokens.palette,
                showPlatform = false,
                grouped = true,
                modifier = Modifier.onGloballyPositioned { quickBounds[session.id] = it.boundsInRoot() },
                selected = quickSelection == session.id,
                onOpen = {
                    onClose()
                    onOpenSession(session)
                },
            )
        }
    }
}
