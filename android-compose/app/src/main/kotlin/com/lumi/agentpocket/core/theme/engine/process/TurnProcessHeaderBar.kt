package com.lumi.agentpocket

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

@Composable
internal fun TurnProcessHeaderBar(
    title: String,
    tokens: PocketSkinTokens,
    provider: PocketSurfaceProvider,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    eyebrow: String? = null,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            if (!eyebrow.isNullOrBlank()) {
                Text(
                    text = eyebrow,
                    fontSize = 9.5.sp,
                    fontFamily = tokens.metaFont,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.2.sp,
                    color = tokens.accent,
                )
            }
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontSize = if (!eyebrow.isNullOrBlank()) 18.sp else MaterialTheme.typography.titleMedium.fontSize,
                fontWeight = FontWeight.Bold,
                color = tokens.inkPrimary,
            )
        }
        provider.SheetCloseButton(tokens = tokens, onClick = onClose)
    }
}
