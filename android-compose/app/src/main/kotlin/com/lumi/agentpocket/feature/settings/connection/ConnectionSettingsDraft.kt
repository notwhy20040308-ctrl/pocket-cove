@file:JvmName("DialogsKt")
@file:JvmMultifileClass

package com.lumi.agentpocket

import android.content.Context
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import com.lumi.agentpocket.R
import java.io.ByteArrayOutputStream

internal const val MAX_MTLS_CERT_BYTES = 256 * 1024

internal data class ConnectionSettingsDraft(
    val mode: String,
    val publicBase: String,
    val lanBase: String,
    val relayBase: String,
    val invite: String,
    val appKey: String = "",
    val tailscaleBase: String = ""
) {
    val relayPaired: Boolean
        get() = PocketRelay.validOrigin(relayBase.trim()) && PocketRelay.validInvite(invite.trim())

    val hasEndpoint: Boolean
        get() = validConnectionAddress(publicBase, httpsOnly = true) ||
            validConnectionAddress(lanBase, httpsOnly = false) ||
            validConnectionAddress(tailscaleBase, httpsOnly = false) || relayPaired

    fun accepted(previous: ConnectionSettingsDraft): ConnectionSettingsDraft {
        val relayCleared = relayBase.isBlank() && invite.isBlank()
        val acceptRelay = relayCleared || relayPaired
        val trimmedKey = appKey.trim()
        val acceptKey = trimmedKey.isEmpty() || isValidRuntimeAppKey(trimmedKey)
        val acceptTailscale = tailscaleBase.isBlank() || validConnectionAddress(tailscaleBase, false)
        return ConnectionSettingsDraft(
            mode = mode,
            publicBase = if (validConnectionAddress(publicBase, true)) PocketHttp.cleanUrl(publicBase) else previous.publicBase,
            lanBase = if (validConnectionAddress(lanBase, false)) PocketHttp.cleanUrl(lanBase) else previous.lanBase,
            relayBase = if (acceptRelay) PocketHttp.cleanUrl(relayBase) else previous.relayBase,
            invite = if (acceptRelay) invite.trim() else previous.invite,
            appKey = if (acceptKey) trimmedKey else previous.appKey,
            tailscaleBase = if (acceptTailscale) PocketHttp.cleanUrl(tailscaleBase) else previous.tailscaleBase
        )
    }
}

internal fun isValidRuntimeAppKey(raw: String): Boolean {
    val trimmed = raw.trim()
    return trimmed.length >= PAIRING_MIN_APP_KEY_LENGTH &&
        trimmed.none { it.isWhitespace() || it.isISOControl() }
}

private fun validConnectionAddress(raw: String, httpsOnly: Boolean): Boolean {
    val normalized = normalizePairingEndpointUrl(raw, httpsOnly = httpsOnly) ?: return false
    return PocketHttp.isEndpointTransportPermitted(if (httpsOnly) "direct_mtls" else "lan", normalized)
}

internal fun pairingErrorMessage(context: Context, code: PairingErrorCode): String {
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

internal fun readBoundedUriBytes(context: Context, uri: Uri, maxBytes: Int): ByteArray? {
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
