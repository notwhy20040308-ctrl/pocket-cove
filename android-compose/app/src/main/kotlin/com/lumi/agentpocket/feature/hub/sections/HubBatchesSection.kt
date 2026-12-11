package com.lumi.agentpocket

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

@Composable
internal fun BatchProgressRow(
    batch: BacklogModels.BatchTrainItem,
    theme: UiSkinTokens,
    night: Boolean = false
) {
    val isFailed = batch.status == "failed"
    val barColor = if (isFailed) theme.colors.danger else theme.colors.accent
    val badgeShape = theme.shapes.badge
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            modifier = Modifier
                .clip(badgeShape)
                .background(barColor.copy(alpha = if (night) 0.18f else 0.10f))
                .padding(horizontal = 6.dp, vertical = 2.dp)
        ) {
            Text(
                text = batch.id,
                fontSize = 10.sp,
                lineHeight = 13.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold,
                color = barColor,
                maxLines = 1
            )
        }
        Text(
            text = batch.title,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            fontSize = 12.5.sp,
            lineHeight = 17.sp,
            fontWeight = FontWeight.Medium,
            color = theme.colors.inkPrimary
        )
        LinearProgressIndicator(
            progress = { batch.l1ProgressRatio() },
            modifier = Modifier
                .width(42.dp)
                .height(3.5.dp)
                .clip(CircleShape),
            color = barColor,
            trackColor = hubDividerColor(night, theme)
        )
        Text(
            text = "${batch.l1PassedCount}/${batch.issueIds.size}",
            fontSize = 10.5.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Medium,
            color = theme.colors.inkSecondary
        )
    }
}
