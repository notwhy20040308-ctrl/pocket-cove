package com.lumi.agentpocket

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

/**
 * Editorial list of recently advanced sessions inside a single four-state HubGroupCard
 * with HubInsetDivider separation (replacing nested boxes) and cleaned model labels.
 */
@Composable
internal fun RecapSessionsCard(
    sessions: List<RecapSessionItem>,
    night: Boolean,
    theme: UiSkinTokens,
    onOpenSession: (String) -> Unit
) {
    if (sessions.isEmpty()) return
    val tnum = remember { TextStyle(fontFeatureSettings = "tnum") }
    val headingFont = theme.typography.titleFont

    HubGroupCard(night = night, theme = theme) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stringResource(R.string.recap_active_sessions),
                fontSize = 13.5.sp,
                fontFamily = headingFont,
                fontWeight = FontWeight.Bold,
                color = theme.colors.inkPrimary
            )
            Spacer(Modifier.weight(1f))
            Text(
                text = "Top ${sessions.size}",
                fontSize = 10.5.sp,
                color = theme.colors.inkSecondary,
                style = tnum
            )
        }

        sessions.forEachIndexed { idx, session ->
            HubInsetDivider(
                night = night,
                theme = theme,
                startInset = if (idx == 0) 14.dp else 30.dp,
                endInset = 14.dp
            )
            val tint = RecapPalette.agentColor(session.agent, theme)
            val meta = localizedRecapSessionMeta(session)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onOpenSession(session.sessionId) }
                    .padding(horizontal = 14.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(9.dp)
            ) {
                Box(Modifier.size(7.dp).clip(CircleShape).background(tint))
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = session.title,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = theme.colors.inkPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = meta,
                        fontSize = 10.5.sp,
                        color = theme.colors.inkSecondary,
                        style = tnum,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    contentDescription = stringResource(R.string.recap_open_session_cd),
                    tint = theme.colors.inkSecondary.copy(alpha = 0.58f),
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}
