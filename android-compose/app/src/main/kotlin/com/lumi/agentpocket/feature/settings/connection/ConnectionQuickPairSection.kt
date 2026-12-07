@file:JvmName("DialogsKt")
@file:JvmMultifileClass

package com.lumi.agentpocket

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.R

@Composable
internal fun ConnectionQuickPairSection(
    tokens: AdaptiveSheetTokens,
    @Suppress("UNUSED_PARAMETER") editorialStyle: Boolean,
    @Suppress("UNUSED_PARAMETER") night: Boolean,
    pairingInput: String,
    pairingError: String,
    pairingFeedback: String,
    onInputChange: (String) -> Unit,
    onEmptyClipboard: () -> Unit,
    applyQuickPairLink: (String) -> Unit,
    onScan: () -> Unit
) {
    val context = LocalContext.current
    val skinTokens = tokens.skinTokens
    val provider = LocalPocketSurfaceProvider.current
    val ink = skinTokens.inkPrimary
    val muted = skinTokens.inkSecondary
    val accent = skinTokens.accent
    val fieldColors = dialogFieldColors(tokens)
    val fieldShape = skinTokens.inputShape
    val sectionMod = with(provider) {
        Modifier
            .fillMaxWidth()
            .clip(skinTokens.cardShape)
            .cardSurface(tokens = skinTokens)
            .padding(horizontal = 10.dp, vertical = 8.dp)
    }
    Column(
        modifier = sectionMod,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stringResource(R.string.dialog_conn_quick_pair_title),
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = ink,
                modifier = Modifier.weight(1f)
            )
            TextButton(
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                onClick = {
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    val pasted = clipboard?.primaryClip?.takeIf { it.itemCount > 0 }
                        ?.getItemAt(0)?.coerceToText(context)?.toString()?.trim().orEmpty()
                    if (pasted.isEmpty()) {
                        onEmptyClipboard()
                    } else {
                        onInputChange(pasted)
                        applyQuickPairLink(pasted)
                    }
                }
            ) {
                Text(
                    text = stringResource(R.string.dialog_conn_quick_pair_paste),
                    color = accent,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }
        val scanButtonShape = skinTokens.chipShape
        val scanButtonInk = skinTokens.onAccent
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 44.dp)
                .clip(scanButtonShape)
                .background(accent)
                .clickable(role = Role.Button) { onScan() }
                .padding(horizontal = 14.dp, vertical = 10.dp)
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                QrScanIcon(tint = scanButtonInk, size = 16.dp)
                Text(
                    text = stringResource(R.string.dialog_conn_quick_pair_scan),
                    color = scanButtonInk,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Text(
            text = stringResource(R.string.dialog_conn_quick_pair_hint),
            fontSize = 11.5.sp,
            lineHeight = 15.5.sp,
            color = muted
        )
        OutlinedTextField(
            value = pairingInput,
            onValueChange = {
                onInputChange(it)
            },
            modifier = Modifier.fillMaxWidth(),
            placeholder = {
                Text(
                    text = stringResource(R.string.dialog_conn_quick_pair_placeholder),
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            },
            trailingIcon = if (pairingInput.isNotBlank()) {
                {
                    TextButton(
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                        onClick = { applyQuickPairLink(pairingInput) }
                    ) {
                        Text(
                            text = stringResource(R.string.dialog_conn_quick_pair_apply),
                            color = accent,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            } else null,
            singleLine = true,
            shape = fieldShape,
            colors = fieldColors
        )
        if (pairingError.isNotEmpty()) {
            Text(pairingError, fontSize = 11.5.sp, color = skinTokens.danger)
        } else if (pairingFeedback.isNotEmpty()) {
            Text(pairingFeedback, fontSize = 11.5.sp, color = accent)
        }
    }
}
