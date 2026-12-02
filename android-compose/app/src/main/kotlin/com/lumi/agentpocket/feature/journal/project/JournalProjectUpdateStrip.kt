package com.lumi.agentpocket

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.R

@Composable
internal fun JournalProjectUpdateStrip(
    update: AppUpdater.AppUpdateUiState,
    night: Boolean,
    onOpen: () -> Unit,
    onDismiss: (Long) -> Unit
) {
    val rel = update.availableRelease ?: return
    val ink = JournalPaper.ink(night)
    val inkMuted = JournalPaper.inkMuted(night)
    val seal = JournalPaper.margin(night)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .journalCard(night = night, cornerRadius = 5.dp, note = true, accentEdge = seal)
            .clickable(onClick = onOpen)
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(9.dp)
    ) {
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(3.dp))
                .background(seal)
                .padding(horizontal = 6.dp, vertical = 2.dp)
        ) {
            Text(stringResource(R.string.home_update_badge_new), fontSize = 10.sp, fontWeight = FontWeight.Bold, color = JournalPaper.onSeal(night))
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(
                    if (update.downloading) R.string.home_update_downloading else R.string.home_update_available,
                    rel.versionName
                ),
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Bold,
                color = ink
            )
            if (rel.notes.isNotBlank()) {
                Text(rel.notes, fontSize = 11.sp, color = inkMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Text(
            text = stringResource(R.string.home_action_dismiss),
            fontSize = 11.sp,
            color = inkMuted,
            modifier = Modifier.clickable { onDismiss(rel.versionCode) }.padding(horizontal = 4.dp, vertical = 2.dp)
        )
    }
}
