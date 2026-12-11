package com.lumi.agentpocket

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

@Composable
internal fun JournalMetaStamp(
    badge: MessageMetaBadge,
    night: Boolean,
    stamp: Color,
    inkMuted: Color
) {
    val activeTokens = LocalUiSkinTokens.current
    val provider = LocalUiSurfaceProvider.current
    val tokens = remember(activeTokens, provider, night) {
        if (activeTokens.night == night) activeTokens
        else provider.resolveTokens(night = night, palette = activeTokens.palette)
    }
    val col = when (badge.tone) {
        MessageMetaBadge.BadgeTone.ACCENT -> stamp
        MessageMetaBadge.BadgeTone.WARN -> tokens.colors.warn
        MessageMetaBadge.BadgeTone.LIVE -> tokens.colors.live
        MessageMetaBadge.BadgeTone.DANGER -> tokens.colors.sealAccent
        MessageMetaBadge.BadgeTone.NEUTRAL -> inkMuted
    }
    val fill = col.copy(alpha = if (night) 0.07f else 0.045f)
        .compositeOver(tokens.colors.cardBg.copy(alpha = 0.90f))
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(3.dp))
            .background(fill)
            .border(0.65.dp, col.copy(alpha = 0.55f), RoundedCornerShape(3.dp))
            .padding(horizontal = 5.dp, vertical = 1.dp)
    ) {
        Text(
            badge.localizedLabel(),
            fontSize = 9.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            color = ContrastGuard.badgeInk(col, fill, night),
            maxLines = 1
        )
    }
}
