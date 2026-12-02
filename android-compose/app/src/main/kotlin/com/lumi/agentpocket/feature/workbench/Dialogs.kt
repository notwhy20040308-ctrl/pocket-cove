package com.lumi.agentpocket

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.capsule.ContinuousCapsule
import com.kyant.capsule.ContinuousRoundedRectangle
import com.lumi.agentpocket.R
import com.lumi.agentpocket.core.theme.LocalizedAlertDialog
import java.io.ByteArrayOutputStream
import java.util.*
import kotlinx.coroutines.delay

@Composable
private fun dialogFieldColors(tokens: AdaptiveSheetTokens): TextFieldColors =
    if (tokens.paper) {
        OutlinedTextFieldDefaults.colors(
            focusedBorderColor = tokens.accent,
            unfocusedBorderColor = tokens.edge,
            focusedContainerColor = tokens.cardBg,
            unfocusedContainerColor = tokens.cardBg,
            focusedTextColor = tokens.inkMain,
            unfocusedTextColor = tokens.inkMain,
            focusedLabelColor = tokens.accent,
            unfocusedLabelColor = tokens.inkSub,
            cursorColor = tokens.accent
        )
    } else {
        OutlinedTextFieldDefaults.colors()
    }

@Composable
private fun DialogChoiceChip(
    label: String,
    selected: Boolean,
    enabled: Boolean = true,
    tokens: AdaptiveSheetTokens,
    night: Boolean,
    onClick: () -> Unit
) {
    if (tokens.paper) {
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(5.dp))
                .journalStamp(night = night, tint = tokens.accent, selected = selected, cornerRadius = 5.dp)
                .clickable(enabled = enabled, onClick = onClick)
                .padding(horizontal = 10.dp, vertical = 6.dp)
        ) {
            Text(
                text = label,
                fontSize = 11.5.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                color = when {
                    !enabled -> tokens.inkSub.copy(alpha = 0.45f)
                    selected -> tokens.accent
                    else -> tokens.inkMain
                }
            )
        }
    } else {
        FilterChip(
            selected = selected,
            enabled = enabled,
            onClick = onClick,
            label = { Text(label, fontSize = 11.5.sp) }
        )
    }
}

@Composable
fun TelemetryDialog(
    state: AgentPocketUiState,
    store: PocketStore,
    onFetchMetrics: ((String) -> Unit) -> Unit,
    onDismiss: () -> Unit,
    embedded: Boolean = false
) {
    val loadingMetricsText = stringResource(R.string.dialog_telemetry_loading)
    var gwMetrics by remember(loadingMetricsText) { mutableStateOf(loadingMetricsText) }
    LaunchedEffect(Unit) {
        onFetchMetrics { gwMetrics = it }
    }
    val ep = PocketHttp.activeEndpoint(store)
    val night = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val tokens = rememberAdaptiveSheetTokens(night, "cream")
    val sectionColor = if (tokens.paper) tokens.accent else MaterialTheme.colorScheme.primary
    val bodyInk = if (tokens.paper) tokens.inkMain else MaterialTheme.colorScheme.onSurface
    val channelText = ep?.channel ?: stringResource(R.string.dialog_telemetry_not_configured)
    val rttText = if (PocketHttp.lastRttMs > 0) "${PocketHttp.lastRttMs} ms" else stringResource(R.string.dialog_telemetry_rtt_pending)
    val content: @Composable () -> Unit = {
    Column(
        modifier = Modifier.verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(stringResource(R.string.dialog_telemetry_channel_storage), fontWeight = FontWeight.Bold, color = sectionColor)
        Text(
            text = stringResource(
                R.string.dialog_telemetry_channel_summary,
                channelText,
                rttText,
                PocketStreamClient.sseReconnects.get()
            ),
            fontSize = 12.5.sp
        )
        state.lastTelemetry?.let { t ->
            Text(stringResource(R.string.dialog_telemetry_stream_section), fontWeight = FontWeight.Bold, color = sectionColor)
            Text(
                text = stringResource(
                    R.string.dialog_telemetry_stream_summary,
                    t.optLong("ttfbMs", 0),
                    t.optDouble("charsPerSec", 0.0),
                    t.optDouble("chunkRateHz", 0.0),
                    t.optInt("coalesceMs", 180),
                    t.optInt("queueDepth", 0),
                    t.optInt("droppedChunks", 0)
                ),
                fontSize = 12.5.sp
            )
        }
        Text(stringResource(R.string.dialog_telemetry_pc_metrics), fontWeight = FontWeight.Bold, color = sectionColor)
        Text(gwMetrics, fontSize = 12.5.sp)
    }
    }
    if (embedded) {
        Box(Modifier.fillMaxSize().padding(horizontal = 18.dp, vertical = 10.dp)) { content() }
        return
    }
    LocalizedAlertDialog(
        onDismissRequest = onDismiss,
        containerColor = if (tokens.paper) JournalPaper.page(night) else AlertDialogDefaults.containerColor,
        titleContentColor = if (tokens.paper) tokens.inkMain else AlertDialogDefaults.titleContentColor,
        textContentColor = bodyInk,
        shape = if (tokens.paper) RoundedCornerShape(8.dp) else AlertDialogDefaults.shape,
        title = {
            Text(
                text = stringResource(R.string.dialog_telemetry_title),
                fontFamily = if (tokens.paper) FontFamily.Serif else FontFamily.Default,
                fontWeight = if (tokens.paper) FontWeight.Bold else FontWeight.Normal
            )
        },
        text = content,
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.common_close), color = if (tokens.paper) tokens.accent else Color.Unspecified, fontWeight = if (tokens.paper) FontWeight.Bold else FontWeight.Normal)
            }
        }
    )
}

private const val MAX_MTLS_CERT_BYTES = 256 * 1024

internal data class ConnectionSettingsDraft(
    val mode: String,
    val publicBase: String,
    val lanBase: String,
    val relayBase: String,
    val invite: String,
    val appKey: String = ""
) {
    val relayPaired: Boolean
        get() = PocketRelay.validOrigin(relayBase.trim()) && PocketRelay.validInvite(invite.trim())

    val hasEndpoint: Boolean
        get() = validConnectionAddress(publicBase, httpsOnly = true) ||
            validConnectionAddress(lanBase, httpsOnly = false) || relayPaired

    fun accepted(previous: ConnectionSettingsDraft): ConnectionSettingsDraft {
        val relayCleared = relayBase.isBlank() && invite.isBlank()
        val acceptRelay = relayCleared || relayPaired
        val trimmedKey = appKey.trim()
        val acceptKey = trimmedKey.isEmpty() || isValidRuntimeAppKey(trimmedKey)
        return ConnectionSettingsDraft(
            mode = mode,
            publicBase = if (validConnectionAddress(publicBase, true)) PocketHttp.cleanUrl(publicBase) else previous.publicBase,
            lanBase = if (validConnectionAddress(lanBase, false)) PocketHttp.cleanUrl(lanBase) else previous.lanBase,
            relayBase = if (acceptRelay) PocketHttp.cleanUrl(relayBase) else previous.relayBase,
            invite = if (acceptRelay) invite.trim() else previous.invite,
            appKey = if (acceptKey) trimmedKey else previous.appKey
        )
    }
}

private fun isValidRuntimeAppKey(raw: String): Boolean {
    val trimmed = raw.trim()
    return trimmed.length >= PAIRING_MIN_APP_KEY_LENGTH &&
        trimmed.none { it.isWhitespace() || it.isISOControl() }
}

private fun validConnectionAddress(raw: String, httpsOnly: Boolean): Boolean {
    val normalized = normalizePairingEndpointUrl(raw, httpsOnly = httpsOnly) ?: return false
    return PocketHttp.isEndpointTransportPermitted(if (httpsOnly) "direct_mtls" else "lan", normalized)
}

private fun pairingErrorMessage(context: Context, code: PairingErrorCode): String {
    val resId = when (code) {
        PairingErrorCode.EMPTY -> R.string.dialog_pair_err_empty
        PairingErrorCode.BAD_SCHEME -> R.string.dialog_pair_err_bad_scheme
        PairingErrorCode.UNSUPPORTED_VERSION -> R.string.dialog_pair_err_version
        PairingErrorCode.INVALID_LAN_URL -> R.string.dialog_pair_err_lan
        PairingErrorCode.INVALID_PUBLIC_URL -> R.string.dialog_pair_err_pub
        PairingErrorCode.INVALID_KEY -> R.string.dialog_pair_err_key
        PairingErrorCode.INVALID_MODE -> R.string.dialog_pair_err_mode
        PairingErrorCode.MISSING_FIELDS -> R.string.dialog_pair_err_missing
        PairingErrorCode.MALFORMED -> R.string.dialog_pair_err_malformed
    }
    return context.getString(resId)
}

private fun readBoundedUriBytes(context: Context, uri: Uri, maxBytes: Int): ByteArray? {
    context.contentResolver.openInputStream(uri)?.use { input ->
        val out = ByteArrayOutputStream()
        val buf = ByteArray(4096)
        var total = 0
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > maxBytes) return null
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }
    return ByteArray(0)
}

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
    val isPaper = LocalChatSurfaces.current.isPaperSurface || tokens.paper
    val ink = if (isPaper) tokens.inkMain else MaterialTheme.colorScheme.onSurface
    val muted = if (isPaper) tokens.inkSub else MaterialTheme.colorScheme.onSurfaceVariant
    val accent = if (isPaper) tokens.accent else MaterialTheme.colorScheme.primary
    val cardShape = if (isPaper) RoundedCornerShape(6.dp) else ContinuousRoundedRectangle(12.dp)
    val cardBg = if (isPaper) tokens.cardBg else MaterialTheme.colorScheme.surfaceContainerHigh
    val cardBorder = if (isPaper) tokens.edge else MaterialTheme.colorScheme.outlineVariant

    var verifying by remember(rawUri) { mutableStateOf(false) }
    var probeReport by remember(rawUri) { mutableStateOf<ConnectionProbe?>(null) }

    LocalizedAlertDialog(
        onDismissRequest = { if (!verifying) onDismiss() },
        containerColor = if (isPaper) JournalPaper.page(night) else AlertDialogDefaults.containerColor,
        titleContentColor = ink,
        textContentColor = ink,
        shape = if (isPaper) RoundedCornerShape(8.dp) else AlertDialogDefaults.shape,
        title = {
            Text(
                text = stringResource(R.string.dialog_pair_confirm_title),
                fontFamily = if (isPaper) FontFamily.Serif else FontFamily.Default,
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
                            color = MaterialTheme.colorScheme.error,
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
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(cardShape)
                                .background(cardBg, cardShape)
                                .border(0.8.dp, cardBorder, cardShape)
                                .padding(horizontal = 12.dp, vertical = 10.dp),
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
                                    color = MaterialTheme.colorScheme.error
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
                            fontWeight = if (isPaper) FontWeight.Bold else FontWeight.Medium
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
                            fontWeight = if (isPaper) FontWeight.Bold else FontWeight.SemiBold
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

@Composable
internal fun ConnectionDialog(
    store: PocketStore,
    appUpdate: AppUpdater.AppUpdateUiState,
    connection: ConnectionProjection,
    onSave: (mode: String, pub: String, lan: String, relay: String, invite: String, appKey: String) -> Unit,
    onProbe: ((ConnectionProbe) -> Unit) -> Unit,
    onDismiss: () -> Unit,
    embedded: Boolean = false
) {
    val initial = remember {
        ConnectionSettingsDraft(
            mode = store.get("net_mode", "auto"),
            publicBase = store.get("public_base", BuildConfigLocal.PUBLIC_BASE_URL),
            lanBase = store.get("lan_base", BuildConfigLocal.LAN_BASE_URL),
            relayBase = store.get("relay_base", ""),
            invite = store.get("relay_invite", ""),
            appKey = store.get("app_key", "")
        )
    }
    var saved by remember { mutableStateOf(initial) }
    var draft by remember { mutableStateOf(initial) }
    var advanced by remember { mutableStateOf(false) }
    var report by remember { mutableStateOf<ConnectionProbe?>(null) }
    var probing by remember { mutableStateOf(false) }
    var copied by remember { mutableStateOf(false) }
    var showAppKey by remember { mutableStateOf(false) }
    var pairingInput by remember { mutableStateOf("") }
    var pairingFeedback by remember { mutableStateOf("") }
    var pairingError by remember { mutableStateOf("") }
    var showQrScanner by remember { mutableStateOf(false) }
    val context = LocalContext.current

    var hasImportedCert by remember { mutableStateOf(PocketHttp.hasImportedMtlsCert(context)) }
    val hasBuiltInCert = remember { PocketHttp.hasBuiltInMtlsCert(context) }
    var pendingCertBytes by remember { mutableStateOf<ByteArray?>(null) }
    var certPassword by remember { mutableStateOf("") }
    var certImportError by remember { mutableStateOf("") }
    var certStatusMessage by remember { mutableStateOf("") }

    val p12Picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        certStatusMessage = ""
        certImportError = ""
        runCatching { readBoundedUriBytes(context, uri, MAX_MTLS_CERT_BYTES) }
            .onSuccess { bytes ->
                when {
                    bytes == null -> {
                        certStatusMessage = context.getString(R.string.dialog_conn_mtls_too_large)
                    }
                    bytes.isEmpty() -> {
                        certStatusMessage = context.getString(R.string.dialog_conn_mtls_read_failed)
                    }
                    else -> {
                        pendingCertBytes = bytes
                        certPassword = ""
                    }
                }
            }
            .onFailure {
                certStatusMessage = context.getString(R.string.dialog_conn_mtls_read_failed)
            }
    }

    fun save(input: ConnectionSettingsDraft) {
        val next = input.accepted(saved)
        if (next == saved) return
        onSave(next.mode, next.publicBase, next.lanBase, next.relayBase, next.invite, next.appKey)
        saved = next
    }

    fun runProbeNow() {
        report = null
        copied = false
        probing = true
        onProbe {
            report = it
            probing = false
        }
    }

    fun applyQuickPairLink(raw: String) {
        when (val result = parseAgentPocketPairingUri(raw)) {
            is PairingParseResult.Invalid -> {
                pairingError = pairingErrorMessage(context, result.reasonCode)
                pairingFeedback = ""
            }
            is PairingParseResult.Valid -> {
                val payload = result.payload
                val next = draft.copy(
                    mode = payload.mode,
                    lanBase = payload.lanBase.ifEmpty { draft.lanBase },
                    publicBase = payload.publicBase.ifEmpty { draft.publicBase },
                    appKey = payload.appKey.ifEmpty { draft.appKey }
                )
                draft = next
                save(next)
                pairingInput = ""
                pairingError = ""
                pairingFeedback = if (payload.hostLabel.isNotEmpty()) {
                    context.getString(R.string.dialog_conn_quick_pair_applied_host, payload.hostLabel)
                } else {
                    context.getString(R.string.dialog_conn_quick_pair_applied)
                }
                runProbeNow()
            }
        }
    }

    LaunchedEffect(draft) {
        delay(400)
        save(draft)
    }
    val flushDraft by rememberUpdatedState { save(draft) }
    DisposableEffect(Unit) {
        onDispose { flushDraft() }
    }
    val finish: () -> Unit = { save(draft); onDismiss() }

    val night = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val palette = LocalThemePalette.current
    val tokens = rememberAdaptiveSheetTokens(night, palette)
    val isPaper = LocalChatSurfaces.current.isPaperSurface || tokens.paper
    val ink = if (isPaper) tokens.inkMain else MaterialTheme.colorScheme.onSurface
    val muted = if (isPaper) tokens.inkSub else MaterialTheme.colorScheme.onSurfaceVariant
    val accent = if (isPaper) tokens.accent else MaterialTheme.colorScheme.primary
    val fieldColors = dialogFieldColors(tokens)
    val fieldShape = if (isPaper) RoundedCornerShape(6.dp) else OutlinedTextFieldDefaults.shape
    val sectionShape = if (isPaper) RoundedCornerShape(6.dp) else ContinuousRoundedRectangle(12.dp)
    val sectionBg = if (isPaper) tokens.cardBg else MaterialTheme.colorScheme.surfaceContainerHigh
    val sectionBorder = if (isPaper) tokens.edge else MaterialTheme.colorScheme.outlineVariant
    val mode = draft.mode
    val configured = saved.hasEndpoint
    val showFields = mode != "auto" || advanced || !configured
    val transport = when (connection.via) {
        "lan" -> stringResource(R.string.dialog_conn_transport_lan)
        "direct_mtls" -> stringResource(R.string.dialog_conn_transport_public)
        "relay" -> stringResource(R.string.dialog_conn_transport_relay)
        else -> ""
    }
    val modeChoices = listOf(
        "auto" to stringResource(R.string.dialog_conn_mode_auto),
        "public" to stringResource(R.string.dialog_conn_transport_public),
        "lan" to stringResource(R.string.dialog_conn_transport_lan),
        "relay" to stringResource(R.string.dialog_conn_mode_relay)
    )
    val builtInKeyPresent = remember { BuildConfigLocal.APP_KEY.trim().isNotEmpty() }

    if (showQrScanner) {
        PairingQrScannerOverlay(
            onScannedPairingUri = { rawUri ->
                showQrScanner = false
                applyQuickPairLink(rawUri)
            },
            onFallbackPaste = { showQrScanner = false },
            onDismiss = { showQrScanner = false }
        )
    }

    pendingCertBytes?.let { bytes ->
        LocalizedAlertDialog(
            onDismissRequest = {
                pendingCertBytes = null
                certPassword = ""
                certImportError = ""
            },
            containerColor = if (isPaper) JournalPaper.page(night) else AlertDialogDefaults.containerColor,
            titleContentColor = ink,
            textContentColor = ink,
            shape = if (isPaper) RoundedCornerShape(8.dp) else AlertDialogDefaults.shape,
            title = {
                Text(
                    text = stringResource(R.string.dialog_conn_mtls_pass_title),
                    fontFamily = if (isPaper) FontFamily.Serif else FontFamily.Default,
                    fontWeight = FontWeight.SemiBold
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = certPassword,
                        onValueChange = {
                            certPassword = it
                            certImportError = ""
                        },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(stringResource(R.string.dialog_conn_mtls_pass_label)) },
                        placeholder = { Text(stringResource(R.string.dialog_conn_mtls_pass_hint), fontSize = 12.sp) },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        shape = fieldShape,
                        colors = fieldColors
                    )
                    if (certImportError.isNotEmpty()) {
                        Text(certImportError, color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    runCatching {
                        PocketHttp.importMtlsCert(context, store, bytes, certPassword)
                    }.onSuccess {
                        hasImportedCert = true
                        pendingCertBytes = null
                        certPassword = ""
                        certImportError = ""
                        certStatusMessage = context.getString(R.string.dialog_conn_mtls_imported_ok)
                    }.onFailure {
                        certImportError = context.getString(R.string.dialog_conn_mtls_invalid)
                    }
                }) {
                    Text(
                        text = stringResource(R.string.dialog_conn_mtls_import_confirm),
                        color = accent,
                        fontWeight = if (isPaper) FontWeight.Bold else FontWeight.SemiBold
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    pendingCertBytes = null
                    certPassword = ""
                    certImportError = ""
                }) {
                    Text(stringResource(R.string.common_cancel), color = muted)
                }
            }
        )
    }

    val content: @Composable () -> Unit = {
    Column(
        modifier = Modifier.verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Quick Pair (Paste Pairing Link) section
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(sectionShape)
                .background(sectionBg, sectionShape)
                .border(0.75.dp, sectionBorder, sectionShape)
                .padding(horizontal = 10.dp, vertical = 8.dp),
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
                            pairingError = context.getString(R.string.dialog_conn_quick_pair_clipboard_empty)
                            pairingFeedback = ""
                        } else {
                            pairingInput = pasted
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
            val scanButtonShape = if (isPaper) RoundedCornerShape(6.dp) else ContinuousCapsule
            val scanButtonInk = if (isPaper) JournalPaper.onSeal(night) else Color.White
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 44.dp)
                    .clip(scanButtonShape)
                    .background(accent)
                    .clickable(role = Role.Button) { showQrScanner = true }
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
                    pairingInput = it
                    pairingError = ""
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
                Text(pairingError, fontSize = 11.5.sp, color = MaterialTheme.colorScheme.error)
            } else if (pairingFeedback.isNotEmpty()) {
                Text(pairingFeedback, fontSize = 11.5.sp, color = accent)
            }
        }

        Text(
            if (connection.online && !connection.stale && transport.isNotEmpty()) {
                stringResource(R.string.dialog_conn_current_route, transport)
            } else if (connection.stale) {
                stringResource(R.string.dialog_conn_offline_cache)
            } else {
                stringResource(R.string.dialog_conn_waiting)
            },
            color = ink, fontWeight = FontWeight.SemiBold
        )
        if (mode == "auto") Text(stringResource(R.string.dialog_conn_auto_enabled), fontSize = 12.sp, color = muted)
        Row(
            modifier = Modifier.fillMaxWidth().selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            modeChoices.forEach { (key, label) ->
                    val selected = mode == key
                    Box(
                        modifier = Modifier.weight(1f).heightIn(min = 44.dp).clip(ContinuousCapsule)
                            .background(if (selected) accent.copy(alpha = 0.16f) else
                                if (isPaper) tokens.insetBg else MaterialTheme.colorScheme.surfaceContainerHigh)
                            .selectable(selected, role = Role.RadioButton) {
                                draft = draft.copy(mode = key)
                                advanced = false
                                report = null
                                save(draft)
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(label, color = ink, fontSize = 12.sp, maxLines = 1, softWrap = false)
                    }
                }
        }
        if (mode == "auto" && configured) {
            TextButton(onClick = { advanced = !advanced }) {
                Text(
                    stringResource(if (advanced) R.string.dialog_conn_hide_advanced else R.string.dialog_conn_show_advanced),
                    color = accent
                )
            }
        }
        if (showFields && (mode == "auto" || mode == "public")) {
            OutlinedTextField(draft.publicBase, { draft = draft.copy(publicBase = it) },
                modifier = Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.dialog_conn_public_url)) },
                singleLine = true, shape = fieldShape, colors = fieldColors)
        }
        if (showFields && (mode == "auto" || mode == "lan")) {
            val lanTrimmed = draft.lanBase.trim()
            val lanPublicHttpBlocked = lanTrimmed.startsWith("http://", ignoreCase = true) &&
                normalizePairingEndpointUrl(lanTrimmed, httpsOnly = false) != null &&
                !PocketHttp.isCleartextEndpointPermitted(lanTrimmed)
            OutlinedTextField(draft.lanBase, { draft = draft.copy(lanBase = it) },
                modifier = Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.dialog_conn_lan_url)) },
                isError = lanPublicHttpBlocked,
                singleLine = true, shape = fieldShape, colors = fieldColors)
            if (lanPublicHttpBlocked) {
                Text(
                    text = stringResource(R.string.dialog_conn_cleartext_public_warn),
                    fontSize = 11.5.sp,
                    lineHeight = 15.5.sp,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
        if (showFields && (mode == "auto" || mode == "lan" || mode == "public")) {
            Text(
                text = stringResource(R.string.dialog_conn_cleartext_hint),
                fontSize = 11.5.sp,
                lineHeight = 15.5.sp,
                color = muted
            )
        }
        if (showFields && (mode == "auto" || mode == "lan" || mode == "public")) {
            val trimmedKey = draft.appKey.trim()
            val keyTooShort = trimmedKey.isNotEmpty() && !isValidRuntimeAppKey(trimmedKey)
            OutlinedTextField(
                value = draft.appKey,
                onValueChange = { draft = draft.copy(appKey = it) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.dialog_conn_app_key_label)) },
                placeholder = {
                    Text(
                        text = stringResource(
                            if (builtInKeyPresent) R.string.dialog_conn_app_key_placeholder_default
                            else R.string.dialog_conn_app_key_placeholder_required
                        ),
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                visualTransformation = if (showAppKey) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    TextButton(
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                        onClick = { showAppKey = !showAppKey }
                    ) {
                        Text(
                            text = stringResource(
                                if (showAppKey) R.string.dialog_conn_app_key_hide else R.string.dialog_conn_app_key_show
                            ),
                            color = accent,
                            fontSize = 11.5.sp
                        )
                    }
                },
                singleLine = true,
                shape = fieldShape,
                colors = fieldColors
            )
            if (keyTooShort) {
                Text(
                    text = stringResource(R.string.dialog_conn_app_key_short_hint),
                    fontSize = 11.5.sp,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
        if (showFields && (mode == "auto" || mode == "public")) {
            val certStatusText = when {
                hasImportedCert -> stringResource(R.string.dialog_conn_mtls_status_imported)
                hasBuiltInCert -> stringResource(R.string.dialog_conn_mtls_status_builtin)
                else -> stringResource(R.string.dialog_conn_mtls_status_none)
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(sectionShape)
                    .background(sectionBg, sectionShape)
                    .border(0.75.dp, sectionBorder, sectionShape)
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.dialog_conn_mtls_title),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = certStatusText,
                            fontSize = 11.5.sp,
                            color = if (hasImportedCert) accent else muted
                        )
                    }
                    TextButton(
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        onClick = {
                            p12Picker.launch(
                                arrayOf(
                                    "application/x-pkcs12",
                                    "application/pkcs12",
                                    "application/octet-stream",
                                    "*/*"
                                )
                            )
                        }
                    ) {
                        Text(
                            text = stringResource(
                                if (hasImportedCert) R.string.dialog_conn_mtls_replace else R.string.dialog_conn_mtls_import
                            ),
                            color = accent,
                            fontSize = 12.sp
                        )
                    }
                    if (hasImportedCert) {
                        TextButton(
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                            onClick = {
                                PocketHttp.clearImportedMtlsCert(context, store)
                                hasImportedCert = false
                                certStatusMessage = context.getString(R.string.dialog_conn_mtls_cleared_ok)
                            }
                        ) {
                            Text(
                                text = stringResource(R.string.dialog_conn_mtls_clear),
                                color = muted,
                                fontSize = 12.sp
                            )
                        }
                    }
                }
                if (certStatusMessage.isNotEmpty()) {
                    Text(certStatusMessage, fontSize = 11.5.sp, color = muted)
                }
            }
        }
        if (showFields && (mode == "auto" || mode == "relay")) {
            OutlinedTextField(draft.relayBase, { draft = draft.copy(relayBase = it) },
                modifier = Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.dialog_conn_relay_url)) },
                singleLine = true, shape = fieldShape, colors = fieldColors)
            OutlinedTextField(draft.invite, { draft = draft.copy(invite = it) },
                modifier = Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.dialog_conn_pairing_code)) },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true, shape = fieldShape, colors = fieldColors)
        }
        if (probing) Text(stringResource(R.string.dialog_conn_probing), fontSize = 12.sp, color = muted)
        report?.let { result ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(result.summary(context), modifier = Modifier.weight(1f), fontSize = 12.sp, color = muted)
                TextButton(onClick = {
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText(context.getString(R.string.dialog_conn_clip_label),
                        result.copyText(context, appUpdate.currentVersionName, appUpdate.currentVersionCode.toInt())))
                    copied = true
                }) { Text(stringResource(if (copied) R.string.common_copied else R.string.common_copy), color = accent) }
            }
        }
    }
    }
    val recheck: @Composable () -> Unit = {
    TextButton(enabled = !probing, onClick = {
        save(draft)
        runProbeNow()
    }) { Text(stringResource(R.string.dialog_conn_recheck), color = accent) }
    }
    if (embedded) {
        Column(Modifier.fillMaxSize().padding(horizontal = 18.dp)) {
            Box(Modifier.weight(1f).padding(top = 10.dp)) { content() }
            Row(Modifier.align(Alignment.End).padding(vertical = 6.dp)) {
                recheck()
                TextButton(onClick = finish) { Text(stringResource(R.string.common_done), color = accent) }
            }
        }
        return
    }
    LocalizedAlertDialog(
        onDismissRequest = finish,
        containerColor = if (isPaper) JournalPaper.page(night) else AlertDialogDefaults.containerColor,
        titleContentColor = ink,
        textContentColor = ink,
        shape = if (isPaper) RoundedCornerShape(8.dp) else AlertDialogDefaults.shape,
        title = { Text(stringResource(R.string.settings_dest_connection), fontWeight = FontWeight.SemiBold) },
        text = content,
        confirmButton = { TextButton(onClick = finish) { Text(stringResource(R.string.common_done), color = accent) } },
        dismissButton = {
            recheck()
        }
    )
}

@Composable
internal fun SettingsAppUpdatePage(
    update: AppUpdater.AppUpdateUiState,
    night: Boolean,
    palette: String,
    onCheck: () -> Unit,
    onInstall: () -> Unit,
    onOpenPermissionSettings: () -> Unit
) {
    val tokens = rememberAdaptiveSheetTokens(night, palette)
    val release = update.availableRelease
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.dialog_update_current_version, update.currentVersionName), Modifier.weight(1f),
                color = tokens.inkMain, fontWeight = FontWeight.SemiBold
            )
            TextButton(enabled = !update.checking && !update.downloading, onClick = onCheck) {
                Text(
                    stringResource(if (update.checking) R.string.dialog_update_checking else R.string.dialog_update_check),
                    color = tokens.accent
                )
            }
        }
        if (release != null) {
            SettingsCardGroup(night, tokens.edge) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        stringResource(R.string.dialog_update_available, release.versionName),
                        color = tokens.inkMain,
                        fontWeight = FontWeight.Bold
                    )
                    val bytes = AppUpdater.formatBytes(update.delta?.bytes ?: release.bytes)
                    Text(
                        stringResource(R.string.dialog_update_download_info, bytes),
                        fontSize = 12.sp,
                        color = tokens.inkSub
                    )
                    if (release.notes.isNotBlank()) {
                        Text(release.notes, fontSize = 12.5.sp, color = tokens.inkMain, lineHeight = 19.sp)
                    }
                }
            }
        }
        if (update.downloading && update.totalBytes > 0) {
            LinearProgressIndicator(
                progress = { (update.downloadedBytes.toFloat() / update.totalBytes).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth(),
                color = tokens.accent
            )
            Text(
                "${AppUpdater.formatBytes(update.downloadedBytes)} / ${AppUpdater.formatBytes(update.totalBytes)}",
                color = tokens.inkSub, fontSize = 12.sp
            )
        }
        val status = update.errorMessage.ifBlank { update.statusMessage }
        if (status.isNotBlank()) Text(status, color = tokens.inkSub, fontSize = 12.sp)
        if (update.needsInstallPermission) {
            TextButton(onClick = onOpenPermissionSettings) {
                Text(stringResource(R.string.dialog_update_allow_install), color = tokens.accent)
            }
        }
        if (release != null) {
            Button(
                onClick = onInstall,
                enabled = !update.downloading,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = tokens.accent,
                    contentColor = if (tokens.paper) JournalPaper.onSeal(night) else Color.White
                )
            ) {
                Text(
                    stringResource(
                        when {
                            update.downloading -> R.string.dialog_update_downloading
                            update.readyToInstall -> R.string.dialog_update_install_now
                            else -> R.string.dialog_update_download_install
                        }
                    )
                )
            }
        }
    }
}

@Composable
private fun CodexPolicyChoiceChip(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    style: CodexPolicySectionStyleSpec,
    night: Boolean,
    onClick: () -> Unit
) {
    if (style.paper) {
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(5.dp))
                .journalStamp(night = night, tint = style.accentInk, selected = selected, cornerRadius = 5.dp)
                .clickable(enabled = enabled, onClick = onClick)
                .padding(horizontal = 9.dp, vertical = 5.dp)
        ) {
            Text(
                text = label,
                fontSize = 11.5.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                color = when {
                    !enabled -> style.subInk.copy(alpha = 0.45f)
                    selected -> style.chipSelectedInk
                    else -> style.chipIdleInk
                },
                maxLines = 1,
                softWrap = false
            )
        }
    } else {
        val fill = if (selected) style.chipSelectedFill else style.chipIdleFill
        val borderColor = if (selected) style.chipSelectedBorder else style.chipIdleBorder
        Box(
            modifier = Modifier
                .clip(ContinuousCapsule)
                .glassInlay(fill = fill, shape = ContinuousCapsule)
                .border(
                    width = if (selected) 1.dp else 0.6.dp,
                    color = borderColor,
                    shape = ContinuousCapsule
                )
                .clickable(enabled = enabled, onClick = onClick)
                .padding(horizontal = 10.dp, vertical = 5.dp)
        ) {
            Text(
                text = label,
                fontSize = 11.5.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = when {
                    !enabled -> style.subInk.copy(alpha = 0.45f)
                    selected -> style.chipSelectedInk
                    else -> style.chipIdleInk
                },
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

@Composable
private fun CodexCreateSessionPolicySection(
    approvalPolicy: CodexApprovalPolicyOption,
    sandbox: CodexSandboxOption,
    expanded: Boolean,
    enabled: Boolean,
    tokens: AdaptiveSheetTokens,
    night: Boolean,
    palette: String,
    onToggleExpanded: () -> Unit,
    onSelectApprovalPolicy: (CodexApprovalPolicyOption) -> Unit,
    onSelectSandbox: (CodexSandboxOption) -> Unit
) {
    val style = remember(tokens.paper, night, palette) {
        resolveCodexPolicySectionStyle(paper = tokens.paper, night = night, palette = palette)
    }
    val summary = formatCodexPolicySummaryLocalized(approvalPolicy, sandbox)
    val customized = approvalPolicy != CodexApprovalPolicyOption.DEFAULT ||
        sandbox != CodexSandboxOption.DEFAULT
    val highRisk = isHighRiskCodexPolicyCombination(approvalPolicy.wireValue, sandbox.wireValue)
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(durationMillis = 180),
        label = "codex_policy_chevron"
    )

    val containerShape = if (style.paper) RoundedCornerShape(6.dp) else ContinuousRoundedRectangle(12.dp)
    val containerModifier = if (style.paper) {
        Modifier
            .fillMaxWidth()
            .clip(containerShape)
            .background(style.containerFill, containerShape)
            .border(0.9.dp, style.containerBorder, containerShape)
    } else {
        Modifier
            .fillMaxWidth()
            .clip(containerShape)
            .glassInlay(fill = style.containerFill, shape = containerShape)
            .border(0.75.dp, style.containerBorder, containerShape)
    }

    Column(modifier = containerModifier) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 40.dp)
                .clickable(enabled = enabled, onClick = onToggleExpanded)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = stringResource(R.string.dialog_codex_policy_title),
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = style.headerInk,
                maxLines = 1,
                softWrap = false
            )
            Text(
                text = summary,
                fontSize = 11.5.sp,
                fontWeight = if (customized) FontWeight.Medium else FontWeight.Normal,
                color = if (customized) style.accentInk else style.subInk,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Icon(
                imageVector = Icons.Rounded.KeyboardArrowDown,
                contentDescription = stringResource(
                    if (expanded) R.string.dialog_codex_policy_collapse_desc else R.string.dialog_codex_policy_expand_desc
                ),
                tint = style.subInk,
                modifier = Modifier
                    .size(18.dp)
                    .rotate(chevronRotation)
            )
        }

        AnimatedVisibility(visible = expanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 12.dp, bottom = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                HorizontalDivider(thickness = 0.5.dp, color = style.containerBorder)

                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.dialog_codex_approval_label),
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = style.headerInk
                        )
                        Text(
                            text = stringResource(approvalPolicy.descriptionRes),
                            fontSize = 11.sp,
                            color = style.subInk,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        CodexApprovalPolicyOption.entries.forEach { option ->
                            CodexPolicyChoiceChip(
                                label = stringResource(option.labelRes),
                                selected = approvalPolicy == option,
                                enabled = enabled,
                                style = style,
                                night = night,
                                onClick = { onSelectApprovalPolicy(option) }
                            )
                        }
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.dialog_codex_sandbox_label),
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = style.headerInk
                        )
                        Text(
                            text = stringResource(sandbox.descriptionRes),
                            fontSize = 11.sp,
                            color = style.subInk,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        CodexSandboxOption.entries.forEach { option ->
                            CodexPolicyChoiceChip(
                                label = stringResource(option.labelRes),
                                selected = sandbox == option,
                                enabled = enabled,
                                style = style,
                                night = night,
                                onClick = { onSelectSandbox(option) }
                            )
                        }
                    }
                }
            }
        }

        if (highRisk) {
            Text(
                text = stringResource(codexHighRiskPolicyWarningRes),
                fontSize = 11.sp,
                lineHeight = 15.sp,
                color = style.warnInk,
                modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 10.dp)
            )
        }
    }
}

@Composable
fun CreateSessionDialog(
    initialAgent: String,
    workspaces: List<String>,
    creating: Boolean,
    onCreate: (
        agent: String,
        cwd: String,
        title: String,
        initialMessage: String,
        approvalPolicy: String,
        sandbox: String,
        onError: (String) -> Unit
    ) -> Unit,
    onDismiss: () -> Unit
) {
    var agent by remember(initialAgent) {
        mutableStateOf(if (initialAgent == "antigravity") "antigravity" else "codex")
    }
    var cwd by remember { mutableStateOf(workspaces.firstOrNull().orEmpty()) }
    var title by remember { mutableStateOf("") }
    var initialMessage by remember { mutableStateOf("") }
    var approvalPolicy by remember { mutableStateOf(CodexApprovalPolicyOption.DEFAULT) }
    var sandbox by remember { mutableStateOf(CodexSandboxOption.DEFAULT) }
    var policyExpanded by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf("") }
    val needMessage = agent == "antigravity"
    val supportsPolicy = supportsCreateSessionPermissionPolicy(agent)
    val canSubmit = !creating && (!needMessage || initialMessage.trim().isNotEmpty())

    val night = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val palette = LocalThemePalette.current
    val tokens = rememberAdaptiveSheetTokens(night, palette)
    val mutedCol = if (tokens.paper) tokens.inkSub else MaterialTheme.colorScheme.onSurfaceVariant
    val sealCol = if (tokens.paper) tokens.accent else Color.Unspecified
    val fieldColors = dialogFieldColors(tokens)
    val fieldShape = if (tokens.paper) RoundedCornerShape(6.dp) else OutlinedTextFieldDefaults.shape

    LocalizedAlertDialog(
        onDismissRequest = { if (!creating) onDismiss() },
        containerColor = if (tokens.paper) JournalPaper.page(night) else AlertDialogDefaults.containerColor,
        titleContentColor = if (tokens.paper) tokens.inkMain else AlertDialogDefaults.titleContentColor,
        textContentColor = if (tokens.paper) tokens.inkMain else AlertDialogDefaults.textContentColor,
        shape = if (tokens.paper) RoundedCornerShape(8.dp) else AlertDialogDefaults.shape,
        title = {
            Text(
                text = stringResource(R.string.dialog_create_session_title),
                fontFamily = if (tokens.paper) FontFamily.Serif else FontFamily.Default,
                fontWeight = if (tokens.paper) FontWeight.Bold else FontWeight.Normal
            )
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("codex" to "Codex", "antigravity" to "Antigravity").forEach { (key, label) ->
                        DialogChoiceChip(
                            label = label,
                            selected = agent == key,
                            enabled = !creating,
                            tokens = tokens,
                            night = night
                        ) {
                            agent = key
                            errorMsg = ""
                        }
                    }
                }

                if (workspaces.isNotEmpty()) {
                    Text(stringResource(R.string.dialog_create_recent_workspaces), fontSize = 12.sp, fontWeight = FontWeight.Medium, color = mutedCol)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(workspaces) { dir ->
                            val shortName = dir.trimEnd('/', '\\').substringAfterLast('/').substringAfterLast('\\').ifBlank { dir }
                            DialogChoiceChip(
                                label = shortName,
                                selected = cwd.trim().equals(dir, ignoreCase = true),
                                enabled = !creating,
                                tokens = tokens,
                                night = night
                            ) {
                                cwd = dir
                                errorMsg = ""
                            }
                        }
                    }
                }

                OutlinedTextField(
                    value = cwd,
                    onValueChange = { cwd = it; errorMsg = "" },
                    enabled = !creating,
                    label = { Text(stringResource(R.string.dialog_create_cwd_label)) },
                    singleLine = true,
                    shape = fieldShape,
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it; errorMsg = "" },
                    enabled = !creating,
                    label = { Text(stringResource(R.string.dialog_create_title_label)) },
                    singleLine = true,
                    shape = fieldShape,
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = initialMessage,
                    onValueChange = { initialMessage = it; errorMsg = "" },
                    enabled = !creating,
                    label = {
                        Text(
                            stringResource(
                                if (needMessage) R.string.dialog_create_first_msg_required
                                else R.string.dialog_create_first_msg_optional
                            )
                        )
                    },
                    placeholder = {
                        Text(
                            stringResource(
                                if (needMessage) R.string.dialog_create_agy_placeholder
                                else R.string.dialog_create_codex_placeholder
                            ),
                            fontSize = 12.sp
                        )
                    },
                    minLines = 2,
                    maxLines = 4,
                    shape = fieldShape,
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth()
                )

                if (supportsPolicy) {
                    CodexCreateSessionPolicySection(
                        approvalPolicy = approvalPolicy,
                        sandbox = sandbox,
                        expanded = policyExpanded,
                        enabled = !creating,
                        tokens = tokens,
                        night = night,
                        palette = palette,
                        onToggleExpanded = { policyExpanded = !policyExpanded },
                        onSelectApprovalPolicy = {
                            approvalPolicy = it
                            errorMsg = ""
                        },
                        onSelectSandbox = {
                            sandbox = it
                            errorMsg = ""
                        }
                    )
                }

                if (creating) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = if (tokens.paper) tokens.accent else ProgressIndicatorDefaults.circularColor)
                        Text(
                            stringResource(
                                if (agent == "antigravity") R.string.dialog_create_agy_progress
                                else R.string.dialog_create_codex_progress
                            ),
                            fontSize = 12.sp,
                            color = mutedCol
                        )
                    }
                }

                if (errorMsg.isNotEmpty()) {
                    Text(errorMsg, fontSize = 12.sp, color = DreamColors.Danger)
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = canSubmit,
                onClick = {
                    errorMsg = ""
                    onCreate(
                        agent,
                        cwd.trim(),
                        title.trim(),
                        initialMessage.trim(),
                        if (supportsPolicy) approvalPolicy.wireValue else "",
                        if (supportsPolicy) sandbox.wireValue else ""
                    ) { err ->
                        errorMsg = err
                    }
                }
            ) {
                Text(
                    stringResource(if (creating) R.string.dialog_creating else R.string.dialog_create_action),
                    color = if (canSubmit) sealCol else mutedCol,
                    fontWeight = if (tokens.paper) FontWeight.Bold else FontWeight.Normal
                )
            }
        },
        dismissButton = {
            TextButton(enabled = !creating, onClick = onDismiss) {
                Text(stringResource(R.string.common_cancel), color = mutedCol)
            }
        }
    )
}

@Composable
fun ArchiveSessionConfirmDialog(
    session: PocketModels.SessionItem,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    val detail = stringResource(
        if (session.agent == "codex") R.string.dialog_archive_detail_codex
        else R.string.dialog_archive_detail_other
    )
    val night = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val tokens = rememberAdaptiveSheetTokens(night, "cream")
    val mutedCol = if (tokens.paper) tokens.inkSub else MaterialTheme.colorScheme.onSurfaceVariant
    LocalizedAlertDialog(
        onDismissRequest = onDismiss,
        containerColor = if (tokens.paper) JournalPaper.page(night) else AlertDialogDefaults.containerColor,
        titleContentColor = if (tokens.paper) tokens.inkMain else AlertDialogDefaults.titleContentColor,
        textContentColor = if (tokens.paper) tokens.inkMain else AlertDialogDefaults.textContentColor,
        shape = if (tokens.paper) RoundedCornerShape(8.dp) else AlertDialogDefaults.shape,
        title = {
            Text(
                text = stringResource(R.string.dialog_archive_title),
                fontFamily = if (tokens.paper) FontFamily.Serif else FontFamily.Default,
                fontWeight = if (tokens.paper) FontWeight.Bold else FontWeight.Normal
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(session.displayTitle, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                Text(detail, fontSize = 12.5.sp, color = mutedCol)
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(stringResource(R.string.dialog_archive_confirm), color = DreamColors.Danger, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel), color = mutedCol) }
        }
    )
}
