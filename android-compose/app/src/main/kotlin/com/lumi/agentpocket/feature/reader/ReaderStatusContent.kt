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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun ReaderTruncatedFootnote(tokens: ReaderSheetVisualTokens) {
    Text(
        text = stringResource(R.string.chat_reader_truncated_footnote),
        fontSize = 11.sp,
        lineHeight = 15.sp,
        color = tokens.inkSecondary,
        modifier = Modifier.padding(horizontal = 2.dp)
    )
}

@Composable
internal fun ReaderLoadingBody(
    tokens: ReaderSheetVisualTokens,
    modifier: Modifier = Modifier
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp)
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(15.dp),
                strokeWidth = 1.8.dp,
                color = tokens.accent
            )
            Text(
                text = stringResource(R.string.chat_reader_loading),
                fontSize = 12.5.sp,
                color = tokens.inkSecondary
            )
        }
    }
}

@Composable
internal fun ReaderEmptyNote(
    message: String,
    tokens: ReaderSheetVisualTokens,
    modifier: Modifier = Modifier
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier.fillMaxWidth()
    ) {
        Text(
            text = message,
            fontSize = 12.5.sp,
            color = tokens.inkSecondary,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 20.dp)
        )
    }
}

@Composable
internal fun ReaderUnavailableBody(
    reason: ReaderUnavailableReason,
    isDiff: Boolean,
    tokens: ReaderSheetVisualTokens,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier
) {
    val messageRes = when (reason) {
        ReaderUnavailableReason.UNAUTHORIZED -> R.string.chat_reader_unavailable_auth
        ReaderUnavailableReason.NOT_FOUND_OR_UNSUPPORTED ->
            if (isDiff) R.string.chat_reader_unavailable_diff else R.string.chat_reader_unavailable_doc
        ReaderUnavailableReason.NETWORK_OR_SERVER -> R.string.chat_reader_unavailable_network
    }
    val skinTokens = LocalPocketSkinTokens.current
    val boxShape: Shape = skinTokens.cardShape
    val retryShape: Shape = skinTokens.chipShape

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier
                .fillMaxWidth()
                .clip(boxShape)
                .background(tokens.viewportBg)
                .border(0.85.dp, tokens.hairlineBorder, boxShape)
                .padding(horizontal = 16.dp, vertical = 18.dp)
        ) {
            Text(
                text = stringResource(messageRes),
                fontSize = 12.5.sp,
                lineHeight = 18.sp,
                color = tokens.inkSecondary,
                textAlign = TextAlign.Center
            )
            if (reason == ReaderUnavailableReason.NETWORK_OR_SERVER) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .heightIn(min = 40.dp)
                        .clip(retryShape)
                        .clickable(role = Role.Button, onClick = onRetry)
                        .padding(horizontal = 14.dp, vertical = 8.dp)
                ) {
                    Text(
                        text = stringResource(R.string.common_retry),
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = tokens.accent
                    )
                }
            }
        }
    }
}
