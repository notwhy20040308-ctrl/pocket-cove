package com.lumi.agentpocket

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.R

@Composable
internal fun BoxScope.JournalDirectoryQuickJump(
    platform: String,
    latest: List<SessionProjection>,
    quickSelection: String?,
    quickBounds: MutableMap<String, Rect>,
    night: Boolean,
    palette: String,
    closeQuick: () -> Unit,
    onOpenSession: (SessionProjection) -> Unit
) {
    val ink = JournalPaper.ink(night)
    val rule = JournalPaper.rule(night)
    val stamp = JournalPaper.stamp(palette, night)
    Box(
        Modifier
            .fillMaxSize()
            .background(Color(0xFF14110E).copy(alpha = if (night) 0.56f else 0.30f))
            .clickable { closeQuick() }
    )
    Surface(
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .navigationBarsPadding()
            .padding(start = 16.dp, end = 16.dp, bottom = 78.dp)
            .fillMaxWidth()
            .journalCard(night = night, cornerRadius = 6.dp, accentEdge = stamp),
        shape = RoundedCornerShape(6.dp),
        color = Color.Transparent,
        shadowElevation = 0.dp
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                PocketRoleTile(platform, 22.dp, night)
                Text(
                    text = stringResource(R.string.home_quick_jump_title, localizedPlatformName(platform)),
                    fontSize = 14.5.sp,
                    fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.Bold,
                    color = ink,
                    modifier = Modifier.weight(1f)
                )
                JournalCloseButton(night = night, onClick = closeQuick)
            }
            HorizontalDivider(thickness = 0.8.dp, color = rule)
            latest.forEach { session ->
                DirectorySessionRow(
                    session = session,
                    night = night,
                    palette = palette,
                    showPlatform = false,
                    grouped = false,
                    modifier = Modifier.onGloballyPositioned { quickBounds[session.id] = it.boundsInRoot() },
                    selected = quickSelection == session.id,
                    onOpen = { closeQuick(); onOpenSession(session) }
                )
            }
        }
    }
}
