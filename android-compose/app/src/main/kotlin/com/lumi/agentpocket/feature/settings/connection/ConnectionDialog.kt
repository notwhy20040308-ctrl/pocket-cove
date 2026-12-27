@file:JvmName("DialogsKt")
@file:JvmMultifileClass

package com.lumi.agentpocket

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.R
import com.lumi.agentpocket.core.theme.LocalizedAlertDialog
import com.lumi.agentpocket.ui.components.controls.PocketTextField
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import kotlinx.coroutines.delay

@Composable
internal fun ConnectionDialog(
    store: PocketStore,
    appUpdate: AppUpdater.AppUpdateUiState,
    connection: ConnectionProjection,
    onSave: (mode: String, pub: String, lan: String, tailscale: String, relay: String, invite: String, appKey: String) -> Unit,
    onProbe: ((ConnectionProbe) -> Unit) -> Unit,
    onDismiss: () -> Unit,
    embedded: Boolean = false
) {
    val initial = remember {
        PocketHttp.migrateLegacyTailscaleInLanBase(store)
        val defaultPub = if (store.hostId == HostIndex.DEFAULT) BuildConfigLocal.PUBLIC_BASE_URL else ""
        val defaultLan = if (store.hostId == HostIndex.DEFAULT) BuildConfigLocal.LAN_BASE_URL else ""
        ConnectionSettingsDraft(
            mode = store.get("net_mode", "auto"),
            publicBase = store.get("public_base", defaultPub),
            lanBase = store.get("lan_base", defaultLan),
            relayBase = store.get("relay_base", ""),
            invite = store.get("relay_invite", ""),
            appKey = store.get("app_key", ""),
            tailscaleBase = store.get("tailscale_base", "")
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
        onSave(next.mode, next.publicBase, next.lanBase, next.tailscaleBase, next.relayBase, next.invite, next.appKey)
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

    val importPairing = LocalPairingImport.current
    fun applyQuickPairLink(raw: String) {
        if (importPairing != null) {
            importPairing(raw)
            return
        }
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
                    tailscaleBase = payload.tailscaleUrl.ifEmpty { draft.tailscaleBase },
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
    val tokens = rememberUiSkinTokens(night, palette)
    val skinTokens = tokens
    val provider = LocalUiSurfaceProvider.current
    val ink = skinTokens.colors.inkPrimary
    val muted = skinTokens.colors.inkSecondary
    val accent = skinTokens.colors.accent
    val danger = skinTokens.colors.danger
    val fieldColors = dialogFieldColors(tokens)
    val fieldShape = skinTokens.shapes.input
    val sectionShape = skinTokens.shapes.card
    val mode = draft.mode
    val configured = saved.hasEndpoint
    val showFields = mode != "auto" || advanced || !configured
    val lanBypassedOverVpn = remember(connection, report) {
        connection.via == "lan" && PocketHttp.isActiveLanBypassedOverVpn(context, store)
    }
    val transport = when (connection.via) {
        "lan" -> if (lanBypassedOverVpn) {
            stringResource(R.string.dialog_conn_transport_lan_bypass)
        } else {
            stringResource(R.string.dialog_conn_transport_lan)
        }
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
        val certDialogMod = with(provider) {
            Modifier.dialogBackdropSurface(
                tokens = skinTokens,
                shape = skinTokens.shapes.dialog,
                hasWindowBlur = false,
            )
        }
        LocalizedAlertDialog(
            onDismissRequest = {
                pendingCertBytes = null
                certPassword = ""
                certImportError = ""
            },
            modifier = certDialogMod,
            containerColor = Color.Transparent,
            tonalElevation = 0.dp,
            titleContentColor = ink,
            textContentColor = ink,
            shape = skinTokens.shapes.dialog,
            title = {
                Text(
                    text = stringResource(R.string.dialog_conn_mtls_pass_title),
                    fontFamily = skinTokens.typography.titleFont,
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
                        Text(certImportError, color = danger, fontSize = 12.sp)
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
                        fontWeight = FontWeight.SemiBold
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
        ConnectionQuickPairSection(
            tokens, !skinTokens.capabilities.floatingChrome, night, pairingInput, pairingError, pairingFeedback,
            onInputChange = {
                pairingInput = it
                pairingError = ""
            },
            onEmptyClipboard = {
                pairingError = context.getString(R.string.dialog_conn_quick_pair_clipboard_empty)
                pairingFeedback = ""
            },
            applyQuickPairLink = ::applyQuickPairLink,
            onScan = { showQrScanner = true }
        )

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
                    val choiceMod = with(provider) {
                        Modifier
                            .weight(1f)
                            .heightIn(min = 44.dp)
                            .controlPillSurface(
                                tokens = skinTokens,
                                shape = skinTokens.shapes.chip,
                                active = selected,
                                tint = accent,
                            )
                            .selectable(selected, role = Role.RadioButton) {
                                draft = draft.copy(mode = key)
                                advanced = false
                                report = null
                                save(draft)
                            }
                    }
                    Box(
                        modifier = choiceMod,
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = label,
                            color = ink,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            fontSize = 12.sp,
                            maxLines = 1,
                            softWrap = false
                        )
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
            val lanIsTailscale = PocketHttp.isTailscaleUrl(lanTrimmed)
            OutlinedTextField(draft.lanBase, { draft = draft.copy(lanBase = it) },
                modifier = Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.dialog_conn_lan_url)) },
                isError = lanPublicHttpBlocked,
                singleLine = true, shape = fieldShape, colors = fieldColors)
            if (lanPublicHttpBlocked) {
                Text(
                    text = stringResource(R.string.dialog_conn_cleartext_public_warn),
                    fontSize = 11.5.sp,
                    lineHeight = 15.5.sp,
                    color = danger
                )
            } else if (lanIsTailscale) {
                Text(
                    text = stringResource(R.string.dialog_conn_lan_tailscale_hint),
                    fontSize = 11.5.sp,
                    lineHeight = 15.5.sp,
                    color = muted
                )
            }
            val tailTrimmed = draft.tailscaleBase.trim()
            val tailPublicHttpBlocked = tailTrimmed.startsWith("http://", ignoreCase = true) &&
                normalizePairingEndpointUrl(tailTrimmed, httpsOnly = false) != null &&
                !PocketHttp.isCleartextEndpointPermitted(tailTrimmed)
            PocketTextField(
                value = draft.tailscaleBase,
                onValueChange = { draft = draft.copy(tailscaleBase = it) },
                modifier = Modifier.fillMaxWidth(),
                label = stringResource(R.string.dialog_conn_tailscale_url),
                placeholder = stringResource(R.string.dialog_conn_tailscale_placeholder),
                isError = tailPublicHttpBlocked,
                singleLine = true,
            )
            if (tailPublicHttpBlocked) {
                Text(
                    text = stringResource(R.string.dialog_conn_cleartext_public_warn),
                    fontSize = 11.5.sp,
                    lineHeight = 15.5.sp,
                    color = danger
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
                    color = danger
                )
            }
        }
        if (showFields && (mode == "auto" || mode == "public")) {
            val certStatusText = when {
                hasImportedCert -> stringResource(R.string.dialog_conn_mtls_status_imported)
                hasBuiltInCert -> stringResource(R.string.dialog_conn_mtls_status_builtin)
                else -> stringResource(R.string.dialog_conn_mtls_status_none)
            }
            val certSectionMod = with(provider) {
                Modifier
                    .fillMaxWidth()
                    .clip(sectionShape)
                    .cardSurface(tokens = skinTokens)
                    .padding(horizontal = 10.dp, vertical = 8.dp)
            }
            Column(
                modifier = certSectionMod,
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
    val dialogBackdropMod = with(provider) {
        Modifier.dialogBackdropSurface(
            tokens = skinTokens,
            shape = skinTokens.shapes.dialog,
            hasWindowBlur = false,
        )
    }
    LocalizedAlertDialog(
        onDismissRequest = finish,
        modifier = dialogBackdropMod,
        containerColor = Color.Transparent,
        tonalElevation = 0.dp,
        titleContentColor = ink,
        textContentColor = ink,
        shape = skinTokens.shapes.dialog,
        title = {
            Text(
                text = stringResource(R.string.settings_dest_connection),
                fontFamily = skinTokens.typography.titleFont,
                fontWeight = FontWeight.SemiBold
            )
        },
        text = content,
        confirmButton = { TextButton(onClick = finish) { Text(stringResource(R.string.common_done), color = accent) } },
        dismissButton = {
            recheck()
        }
    )
}
