@file:JvmName("DialogsKt")
@file:JvmMultifileClass

package com.lumi.agentpocket

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.R
import com.lumi.agentpocket.core.theme.LocalizedAlertDialog

@Composable
internal fun PairingConfirmationDialog(
    rawUri: String,
    onConfirm: (AgentPocketPairingPayload) -> Unit,
    onProbe: ((ConnectionProbe) -> Unit) -> Unit,
    onVerifiedToast: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val parsed = remember(rawUri) { parseAgentPocketPairingUri(rawUri) }
    val night = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val palette = LocalThemePalette.current
    val tokens = rememberAdaptiveSheetTokens(night, palette)
    val skinTokens = tokens.skinTokens
    val provider = LocalPocketSurfaceProvider.current
    val ink = skinTokens.inkPrimary
    val muted = skinTokens.inkSecondary
    val accent = skinTokens.accent
    val danger = skinTokens.danger

    var verifying by remember(rawUri) { mutableStateOf(false) }
    var probeReport by remember(rawUri) { mutableStateOf<ConnectionProbe?>(null) }

    val dialogBackdropMod = with(provider) {
        Modifier.dialogBackdropSurface(
            tokens = skinTokens,
            shape = skinTokens.dialogShape,
        )
    }

    LocalizedAlertDialog(
        onDismissRequest = { if (!verifying) onDismiss() },
        modifier = dialogBackdropMod,
        containerColor = Color.Transparent,
        tonalElevation = 0.dp,
        titleContentColor = ink,
        textContentColor = ink,
        shape = skinTokens.dialogShape,
        title = {
            Text(
                text = stringResource(R.string.dialog_pair_confirm_title),
                fontFamily = skinTokens.titleFont,
                fontWeight = FontWeight.SemiBold
            )
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                when (parsed) {
                    is PairingParseResult.Invalid -> {
                        Text(
                            text = pairingErrorMessage(context, parsed.reasonCode),
                            color = danger,
                            fontSize = 13.sp
                        )
                    }
                    is PairingParseResult.Valid -> {
                        val payload = parsed.payload
                        val modeLabel = when (payload.mode) {
                            "lan" -> stringResource(R.string.dialog_conn_transport_lan)
                            "public" -> stringResource(R.string.dialog_conn_transport_public)
                            else -> stringResource(R.string.dialog_conn_mode_auto)
                        }
                        Text(
                            text = stringResource(R.string.dialog_pair_confirm_subtitle),
                            fontSize = 12.5.sp,
                            color = muted
                        )
                        val summaryCardMod = with(provider) {
                            Modifier
                                .fillMaxWidth()
                                .clip(skinTokens.cardShape)
                                .cardSurface(tokens = skinTokens)
                                .padding(horizontal = 12.dp, vertical = 10.dp)
                        }
                        Column(
                            modifier = summaryCardMod,
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            if (payload.hostLabel.isNotEmpty()) {
                                PairingSummaryRow(
                                    label = stringResource(R.string.dialog_pair_label_host),
                                    value = payload.hostLabel,
                                    ink = ink,
                                    muted = muted
                                )
                            }
                            if (payload.lanBase.isNotEmpty()) {
                                PairingSummaryRow(
                                    label = stringResource(R.string.dialog_pair_label_lan),
                                    value = payload.lanBase,
                                    ink = ink,
                                    muted = muted
                                )
                            }
                            if (payload.publicBase.isNotEmpty()) {
                                PairingSummaryRow(
                                    label = stringResource(R.string.dialog_pair_label_public),
                                    value = payload.publicBase,
                                    ink = ink,
                                    muted = muted
                                )
                            }
                            PairingSummaryRow(
                                label = stringResource(R.string.dialog_pair_label_mode),
                                value = modeLabel,
                                ink = ink,
                                muted = muted
                            )
                            if (payload.appKey.isNotEmpty()) {
                                PairingSummaryRow(
                                    label = stringResource(R.string.dialog_pair_label_key),
                                    value = payload.maskedKey(),
                                    ink = ink,
                                    muted = muted
                                )
                            }
                        }
                        Text(
                            text = stringResource(R.string.dialog_pair_cleartext_note),
                            fontSize = 11.5.sp,
                            color = muted,
                            lineHeight = 15.5.sp
                        )
                        if (verifying) {
                            Text(
                                text = stringResource(R.string.dialog_conn_probing),
                                fontSize = 12.sp,
                                color = muted
                            )
                        }
                        probeReport?.let { result ->
                            if (!result.isConnected) {
                                Text(
                                    text = stringResource(R.string.dialog_pair_verify_failed_hint),
                                    fontSize = 12.sp,
                                    color = danger
                                )
                            }
                            Text(
                                text = result.summary(context),
                                fontSize = 11.5.sp,
                                color = muted
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            when (parsed) {
                is PairingParseResult.Invalid -> {
                    TextButton(onClick = onDismiss) {
                        Text(
                            text = stringResource(R.string.common_close),
                            color = accent,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
                is PairingParseResult.Valid -> {
                    val payload = parsed.payload
                    TextButton(
                        enabled = !verifying,
                        onClick = {
                            verifying = true
                            probeReport = null
                            onConfirm(payload)
                            onProbe { result ->
                                verifying = false
                                probeReport = result
                                if (result.isConnected) {
                                    val toastText = if (payload.hostLabel.isNotEmpty()) {
                                        context.getString(R.string.dialog_pair_verified_host_toast, payload.hostLabel)
                                    } else {
                                        context.getString(R.string.dialog_pair_verified_toast)
                                    }
                                    onVerifiedToast(toastText)
                                    onDismiss()
                                }
                            }
                        }
                    ) {
                        Text(
                            text = stringResource(R.string.dialog_pair_connect_verify),
                            color = accent,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        },
        dismissButton = {
            if (parsed is PairingParseResult.Valid) {
                TextButton(enabled = !verifying, onClick = onDismiss) {
                    Text(stringResource(R.string.common_cancel), color = muted)
                }
            }
        }
    )
}

@Composable
private fun PairingSummaryRow(
    label: String,
    value: String,
    ink: Color,
    muted: Color
) {
    Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
        Text(
            text = label,
            fontSize = 11.sp,
            color = muted
        )
        Text(
            text = value,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.Medium,
            color = ink,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}
