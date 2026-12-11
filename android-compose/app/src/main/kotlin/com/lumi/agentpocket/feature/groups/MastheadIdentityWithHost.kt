package com.lumi.agentpocket

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun MastheadIdentityWithHost(
    night: Boolean, palette: String, modifier: Modifier = Modifier,
    identity: @Composable () -> Unit,
) {
    val deck = LocalSessionDeck.current
    val hostHub = LocalHostHubController.current
    // When the unified Device Hub capsule is wired into the brand masthead,
    // never render a second inline host-switcher pill next to it (prevents squeezing the brand title).
    if (hostHub.wired || deck == null || deck.hostCount <= 1) {
        Box(modifier, contentAlignment = Alignment.CenterStart) {
            identity()
        }
        return
    }
    BoxWithConstraints(modifier, contentAlignment = Alignment.CenterStart) {
        val tokens = rememberUiSkinTokens(night, palette)
        val shape = tokens.shapes.chip
        val status = stringResource(if (deck.online) R.string.groups_host_online else R.string.groups_host_offline)
        val description = stringResource(R.string.groups_computers) + " · " + deck.host + " · " + status
        val chipWidth = (maxWidth - 110.dp).coerceIn(44.dp, 96.dp)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Box(Modifier.weight(1f, fill = false)) { identity() }
            Box(Modifier.widthIn(max = chipWidth).heightIn(min = 36.dp)
                .clickable(role = Role.Button, onClick = deck.hosts)
                .semantics { contentDescription = description }, contentAlignment = Alignment.CenterStart) {
                Row(Modifier.clip(shape).background(tokens.colors.pillIdleBg).border(0.5.dp, tokens.colors.divider, shape)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(deck.host, Modifier.weight(1f, fill = false), color = tokens.colors.inkPrimary, fontSize = 11.sp,
                        lineHeight = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Canvas(Modifier.size(7.dp)) {
                        val mid = Offset(size.width * .5f, size.height * .68f)
                        drawLine(tokens.colors.inkSecondary, Offset(0f, size.height * .28f), mid, 1.dp.toPx(), StrokeCap.Round)
                        drawLine(tokens.colors.inkSecondary, mid, Offset(size.width, size.height * .28f), 1.dp.toPx(), StrokeCap.Round)
                    }
                }
            }
        }
    }
}
