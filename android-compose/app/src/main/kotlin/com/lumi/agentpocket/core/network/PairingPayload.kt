package com.lumi.agentpocket

import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Locale

internal const val PAIRING_URI_SCHEME = "agentpocket"
internal const val PAIRING_URI_ALT_SCHEME = "pocketcove"
internal val PAIRING_URI_SCHEMES = setOf(PAIRING_URI_SCHEME, PAIRING_URI_ALT_SCHEME)
internal const val PAIRING_URI_HOST = "pair"
internal const val PAIRING_MIN_APP_KEY_LENGTH = 16
private const val PAIRING_MAX_HOST_LABEL_LENGTH = 80
private val VALID_PAIRING_MODES = setOf("auto", "lan", "public")

enum class PairingErrorCode {
    EMPTY,
    BAD_SCHEME,
    UNSUPPORTED_VERSION,
    INVALID_LAN_URL,
    INVALID_PUBLIC_URL,
    INVALID_KEY,
    INVALID_MODE,
    MISSING_FIELDS,
    MALFORMED
}

data class AgentPocketPairingPayload(
    val version: String = "1",
    val lanBase: String = "",
    val publicBase: String = "",
    val appKey: String = "",
    val mode: String = "auto",
    val hostLabel: String = "",
    val tailscaleUrl: String = "",
    val relayBase: String = "",
    val relayInvite: String = "",
    val gatewayId: String = ""
) {
    fun maskedKey(): String {
        if (appKey.isEmpty()) return ""
        if (appKey.length <= 8) return "••••"
        return "${appKey.take(4)}••••${appKey.takeLast(4)}"
    }

    override fun toString(): String =
        "AgentPocketPairingPayload(version=$version, mode=$mode, hostLabel=$hostLabel, lanBase=$lanBase, publicBase=$publicBase, relayBase=$relayBase, gatewayId=$gatewayId, appKey=${maskedKey()})"
}

sealed class PairingParseResult {
    data class Valid(val payload: AgentPocketPairingPayload) : PairingParseResult()
    data class Invalid(
        val reason: String,
        val reasonCode: PairingErrorCode = PairingErrorCode.MALFORMED
    ) : PairingParseResult()
}

fun isAgentPocketPairingUri(raw: String?): Boolean {
    val trimmed = raw?.trim().orEmpty()
    if (trimmed.isEmpty()) return false
    return PAIRING_URI_SCHEMES.any { scheme ->
        val prefix = "$scheme://$PAIRING_URI_HOST"
        trimmed.regionMatches(
            thisOffset = 0,
            other = prefix,
            otherOffset = 0,
            length = prefix.length,
            ignoreCase = true
        )
    }
}

fun parseAgentPocketPairingUri(raw: String): PairingParseResult {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) {
        return PairingParseResult.Invalid("Pairing link is empty", PairingErrorCode.EMPTY)
    }
    if (trimmed.any { it.isISOControl() || it == '\n' || it == '\r' }) {
        return PairingParseResult.Invalid("Pairing link contains invalid control characters", PairingErrorCode.MALFORMED)
    }

    val uri = runCatching { URI(trimmed) }.getOrElse {
        return PairingParseResult.Invalid("Malformed pairing URI", PairingErrorCode.MALFORMED)
    }
    val scheme = uri.scheme?.lowercase(Locale.ROOT).orEmpty()
    val host = uri.host?.lowercase(Locale.ROOT).orEmpty()
    val path = uri.rawPath.orEmpty()
    if (scheme !in PAIRING_URI_SCHEMES || host != PAIRING_URI_HOST || (path.isNotEmpty() && path != "/")) {
        return PairingParseResult.Invalid(
            "Expected $PAIRING_URI_SCHEME://$PAIRING_URI_HOST or $PAIRING_URI_ALT_SCHEME://$PAIRING_URI_HOST pairing link",
            PairingErrorCode.BAD_SCHEME
        )
    }

    val params = parseQueryParams(uri.rawQuery)

    val version = params["v"]?.trim().orEmpty().ifEmpty { "1" }
    if (version != "1") {
        return PairingParseResult.Invalid(
            "Unsupported pairing link version: $version",
            PairingErrorCode.UNSUPPORTED_VERSION
        )
    }

    val rawLan = params["lan"]?.trim().orEmpty()
    val lanBase = if (rawLan.isEmpty()) {
        ""
    } else {
        normalizePairingEndpointUrl(rawLan, httpsOnly = false)
            ?: return PairingParseResult.Invalid(
                "Invalid LAN/Tailscale URL (must be http:// or https://)",
                PairingErrorCode.INVALID_LAN_URL
            )
    }

    val rawPub = params["pub"]?.trim().orEmpty()
    val publicBase = if (rawPub.isEmpty()) {
        ""
    } else {
        normalizePairingEndpointUrl(rawPub, httpsOnly = true)
            ?: return PairingParseResult.Invalid(
                "Invalid Public URL (must be https://)",
                PairingErrorCode.INVALID_PUBLIC_URL
            )
    }

    val tailscaleUrl = (params["tailscale"] ?: params["ts"])?.takeIf { it.isNotBlank() }?.let {
        normalizePairingEndpointUrl(it, httpsOnly = false)
            ?: return PairingParseResult.Invalid("Invalid Tailscale URL", PairingErrorCode.INVALID_LAN_URL)
    }.orEmpty()
    val relayBase = params["relay"]?.takeIf { it.isNotBlank() }?.let {
        normalizePairingEndpointUrl(it, httpsOnly = true)
            ?: return PairingParseResult.Invalid("Invalid Relay URL (must be https://)", PairingErrorCode.INVALID_PUBLIC_URL)
    }.orEmpty()
    val relayInvite = (params["invite"] ?: params["relay_invite"])
        ?.trim()
        ?.takeIf { it.isNotEmpty() && !it.any { c -> c.isWhitespace() || c.isISOControl() } }
        .orEmpty()
    val gatewayId = (params["gid"] ?: params["gateway_id"])
        ?.trim()
        ?.filter { !it.isWhitespace() && !it.isISOControl() }
        ?.take(64)
        .orEmpty()
    val rawKey = params["key"]
    val appKey = if (rawKey == null) {
        ""
    } else {
        val candidate = rawKey.trim()
        if (candidate.isEmpty()) {
            ""
        } else {
            if (candidate.any { it.isWhitespace() || it.isISOControl() }) {
                return PairingParseResult.Invalid(
                    "App key cannot contain whitespace or control characters",
                    PairingErrorCode.INVALID_KEY
                )
            }
            if (candidate.length < PAIRING_MIN_APP_KEY_LENGTH) {
                return PairingParseResult.Invalid(
                    "App key must be at least $PAIRING_MIN_APP_KEY_LENGTH characters",
                    PairingErrorCode.INVALID_KEY
                )
            }
            candidate
        }
    }

    if (lanBase.isEmpty() && publicBase.isEmpty() && tailscaleUrl.isEmpty() && relayBase.isEmpty() && appKey.isEmpty()) {
        return PairingParseResult.Invalid(
            "Pairing link must include at least one of lan, pub, relay, or key",
            PairingErrorCode.MISSING_FIELDS
        )
    }

    val rawMode = params["mode"]?.trim()?.lowercase(Locale.ROOT).orEmpty()
    val mode = if (rawMode.isEmpty()) {
        val lanIsPrivate = lanBase.isNotEmpty() && PocketHttp.isPrivateLanUrl(lanBase)
        val tsIsRealRemote = tailscaleUrl.isNotEmpty() && tailscaleUrl != lanBase && !PocketHttp.isPrivateLanUrl(tailscaleUrl)
        val pubIsRealRemote = publicBase.isNotEmpty() && !PocketHttp.isPrivateLanUrl(publicBase)
        val hasRealRemote = tsIsRealRemote || pubIsRealRemote || relayBase.isNotEmpty()
        when {
            lanIsPrivate && hasRealRemote -> "auto"
            (lanBase.isNotEmpty() || tailscaleUrl.isNotEmpty()) && (pubIsRealRemote || relayBase.isNotEmpty()) -> "auto"
            lanBase.isNotEmpty() || tailscaleUrl.isNotEmpty() -> "lan"
            publicBase.isNotEmpty() || relayBase.isNotEmpty() -> "public"
            else -> "auto"
        }
    } else {
        if (rawMode !in VALID_PAIRING_MODES) {
            return PairingParseResult.Invalid(
                "Unsupported route mode: $rawMode",
                PairingErrorCode.INVALID_MODE
            )
        }
        rawMode
    }

    val hostLabel = params["host"]
        ?.trim()
        ?.filter { !it.isISOControl() }
        ?.take(PAIRING_MAX_HOST_LABEL_LENGTH)
        .orEmpty()

    return PairingParseResult.Valid(
        AgentPocketPairingPayload(
            version = version,
            lanBase = lanBase,
            publicBase = publicBase,
            appKey = appKey,
            mode = mode,
            tailscaleUrl = tailscaleUrl,
            hostLabel = hostLabel,
            relayBase = relayBase,
            relayInvite = relayInvite,
            gatewayId = gatewayId
        )
    )
}

fun buildAgentPocketPairingSummary(payload: AgentPocketPairingPayload): String {
    val lines = mutableListOf<String>()
    if (payload.hostLabel.isNotEmpty()) {
        lines += "Host: ${payload.hostLabel}"
    }
    if (payload.lanBase.isNotEmpty()) {
        lines += "LAN: ${payload.lanBase}"
    }
    if (payload.tailscaleUrl.isNotEmpty() && payload.tailscaleUrl != payload.lanBase) {
        lines += "Tailscale: ${payload.tailscaleUrl}"
    }
    if (payload.publicBase.isNotEmpty()) {
        lines += "Public: ${payload.publicBase}"
    }
    if (payload.appKey.isNotEmpty()) {
        lines += "Key: ${payload.maskedKey()}"
    }
    lines += "Mode: ${payload.mode}"
    return lines.joinToString("\n")
}

internal fun normalizePairingEndpointUrl(raw: String, httpsOnly: Boolean): String? {
    val cleaned = raw.trim().replace(Regex("/+$"), "")
    if (cleaned.isEmpty()) return null
    if (cleaned.any { it.isWhitespace() || it.isISOControl() }) return null
    if (cleaned.contains("YOUR_SUBDOMAIN")) return null
    val uri = runCatching { URI(cleaned) }.getOrNull() ?: return null
    val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
    val schemeAllowed = if (httpsOnly) scheme == "https" else (scheme == "http" || scheme == "https")
    if (!schemeAllowed) return null
    if (uri.host.isNullOrBlank()) return null
    if (uri.port != -1 && uri.port !in 1..65535) return null
    if (uri.userInfo != null || uri.rawQuery != null || uri.rawFragment != null) return null
    val rawPath = uri.rawPath.orEmpty()
    if (rawPath.contains("..")) return null
    return cleaned
}

private fun parseQueryParams(rawQuery: String?): Map<String, String> {
    if (rawQuery.isNullOrEmpty()) return emptyMap()
    val result = linkedMapOf<String, String>()
    for (pair in rawQuery.split('&')) {
        if (pair.isEmpty()) continue
        val eq = pair.indexOf('=')
        val rawKey = if (eq >= 0) pair.substring(0, eq) else pair
        val rawVal = if (eq >= 0) pair.substring(eq + 1) else ""
        val key = decodeQueryComponent(rawKey).lowercase(Locale.ROOT)
        if (key.isNotEmpty()) {
            result[key] = decodeQueryComponent(rawVal)
        }
    }
    return result
}

private fun decodeQueryComponent(value: String): String =
    runCatching { URLDecoder.decode(value, StandardCharsets.UTF_8.name()) }.getOrDefault(value)
