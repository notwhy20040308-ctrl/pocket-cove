package com.lumi.agentpocket

import android.content.Context
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.Color
import com.lumi.agentpocket.ui.contract.tokens.UiVisualPolicy
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.PublicKey
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.time.OffsetDateTime
import java.util.Base64
import java.util.Locale

/**
 * Canonical top-level sections of the Platform Home screen across both Liquid Glass and Paper Journal.
 * Default order strictly preserves the established design: Sessions -> Platforms & Quota -> Project Hub.
 */
enum class HomeLayoutSection(val wireId: String, val testTag: String) {
    SESSIONS("sessions", "home_section_sessions"),
    PLATFORMS_QUOTA("platforms_quota", "home_section_platforms_quota"),
    PROJECT_HUB("project_hub", "home_section_project_hub");

    companion object {
        val DEFAULT_ORDER: List<HomeLayoutSection> = listOf(SESSIONS, PLATFORMS_QUOTA, PROJECT_HUB)
        private val byWireId = entries.associateBy { it.wireId }

        fun fromWireId(raw: String?): HomeLayoutSection? = byWireId[raw?.trim()?.lowercase(Locale.ROOT)]

        /**
         * Resolves a remote section ordering safely:
         * - Unknown IDs are ignored.
         * - Duplicates keep first occurrence only.
         * - Any missing canonical section is appended in default order so core content is never lost.
         * - Null or empty input returns [DEFAULT_ORDER].
         */
        fun normalizeOrder(rawIds: List<String>?): List<HomeLayoutSection> {
            if (rawIds.isNullOrEmpty()) return DEFAULT_ORDER
            val seen = LinkedHashSet<HomeLayoutSection>()
            for (raw in rawIds) {
                fromWireId(raw)?.let { seen.add(it) }
            }
            if (seen.isEmpty()) return DEFAULT_ORDER
            for (section in DEFAULT_ORDER) {
                seen.add(section)
            }
            return seen.toList()
        }
    }
}

/**
 * Signed pointer embedded inside `config.layout.themeFile` (ISS-175 / P-151).
 * References an immutable UTF-8 JSON theme document fetched from `/api/app/themes/{sha256}.json`
 * (with `?channel=dev` on dev) and verified against raw byte length and SHA-256 before activation.
 */
data class UiThemeFileRef(
    val schemaVersion: Int,
    val sha256: String,
    val bytes: Int
) {
    val isSupported: Boolean
        get() = schemaVersion == SUPPORTED_SCHEMA_VERSION &&
            sha256.matches(SHA256_REGEX) &&
            bytes in 1..MAX_BYTES

    fun toJson(): JSONObject = JSONObject().apply {
        put("schemaVersion", schemaVersion)
        put("sha256", sha256)
        put("bytes", bytes)
    }

    sealed class ParseResult {
        data object Absent : ParseResult()
        data class Valid(val ref: UiThemeFileRef) : ParseResult()
        data class Invalid(val reason: String) : ParseResult()
    }

    companion object {
        const val SUPPORTED_SCHEMA_VERSION: Int = 1
        const val MAX_BYTES: Int = 65_536
        private val SHA256_REGEX = Regex("^[0-9a-f]{64}$")

        fun parseField(layoutObj: JSONObject?): ParseResult {
            if (layoutObj == null || !layoutObj.has("themeFile") || layoutObj.isNull("themeFile")) {
                return ParseResult.Absent
            }
            val raw = layoutObj.opt("themeFile") as? JSONObject
                ?: return ParseResult.Invalid("layout.themeFile must be a JSON object")
            val schemaVal = readStrictInt(raw.opt("schemaVersion"))
                ?: return ParseResult.Invalid("layout.themeFile.schemaVersion must be an integer")
            val sha = raw.opt("sha256") as? String
                ?: return ParseResult.Invalid("layout.themeFile.sha256 must be a string")
            val byteLen = readStrictInt(raw.opt("bytes"))
                ?: return ParseResult.Invalid("layout.themeFile.bytes must be an integer")
            if (schemaVal != SUPPORTED_SCHEMA_VERSION) {
                return ParseResult.Invalid("unsupported themeFile schemaVersion=$schemaVal")
            }
            if (!sha.matches(SHA256_REGEX)) {
                return ParseResult.Invalid("invalid themeFile sha256")
            }
            if (byteLen !in 1..MAX_BYTES) {
                return ParseResult.Invalid("themeFile bytes out of bounds: $byteLen")
            }
            return ParseResult.Valid(UiThemeFileRef(schemaVersion = schemaVal, sha256 = sha, bytes = byteLen))
        }

        fun fromJson(raw: JSONObject?): UiThemeFileRef? =
            (parseField(raw?.let { JSONObject().put("themeFile", it) }) as? ParseResult.Valid)?.ref

        private fun readStrictInt(value: Any?): Int? = when (value) {
            is Int -> value
            is Long -> if (value in Int.MIN_VALUE..Int.MAX_VALUE) value.toInt() else null
            is Short -> value.toInt()
            is Byte -> value.toInt()
            else -> null
        }
    }
}

/**
 * Per-skin day/night color overrides parsed from `layout.skinTokenOverrides.<skinId>.<day|night>`
 * (v3.1 B0). Real skin IDs: `"liquid_glass"`, `"paper_journal"`, `"brushed_metal"`.
 */
data class UiSkinTokenColorOverrides(
    val inkPrimary: Long? = null,
    val inkSecondary: Long? = null,
    val accent: Long? = null,
    val cardBg: Long? = null,
    val insetBg: Long? = null,
    val divider: Long? = null,
) {
    val isEmpty: Boolean
        get() = inkPrimary == null && inkSecondary == null && accent == null &&
            cardBg == null && insetBg == null && divider == null
}

/**
 * Hot-reloadable signed UI configuration pushed from the gateway (`GET /api/app/ui-config`,
 * embedded in `GET /api/app/updates/current`, and live-broadcast over SSE `event: uiConfig`).
 *
 * Separates content identity ([uiVersion], [contentSha256], [label], [summary]) from the monotonic
 * channel publish sequence ([revision]), and declares host capability / component compatibility so
 * devices can verify, apply in-place, and roll back offline without rebuilding or reinstalling an APK.
 */
data class UiRemoteConfig(
    val revision: Long = 0L,
    val publishedAt: String = "",
    // Versioned content identity (separate from publish revision)
    val uiVersion: String = BUILTIN_UI_VERSION,
    val label: String = "APK 内置默认",
    val summary: String = "随应用内置的默认界面布局",
    val contentSha256: String = "",
    val rollbackOf: String? = null,
    // Host compatibility requirements
    val minAppVersionCode: Long = 0L,
    val maxAppVersionCode: Long? = null,
    val layoutSchema: Int = 1,
    val minHostCapabilities: Set<String> = emptySet(),
    val requiredComponents: Set<String> = emptySet(),
    // Layout arrangement (default strictly matches existing home screen design)
    val homeSectionOrder: List<HomeLayoutSection> = HomeLayoutSection.DEFAULT_ORDER,
    val edgeSlots: List<ChatEdgeSlot> = emptyList(),
    // Signed content-addressed theme file pointer (ISS-175 / P-151)
    val themeFile: UiThemeFileRef? = null,
    val hasInvalidThemeFile: Boolean = false,
    // Hot-reloadable visual policy & per-skin token overrides (v3.1 B0, stored inside `layout` so canonical SHA covers them)
    val visualPolicy: UiVisualPolicy = UiVisualPolicy.DEFAULT,
    val skinTokenOverrides: Map<String, UiSkinTokenColorOverrides> = emptyMap(),
    // Copy / terminology overrides
    val sendModeQueue: String = "等待",
    val sendModeSteer: String = "即时",
    val queueHint: String = "等当前回复完成后发送",
    val steerIdleHint: String = "回复进行时可使用即时（插队）",
    val steerActiveHint: String = "让接下来的回复即时接住新输入",
    val steerTextOnlyHint: String = "即时（插队）支持文字消息",
    // Liquid Glass & dark micro-glow optical parameters (hot-reloaded live via LocalUiConfig, zero APK rebuild)
    val nightCardAlpha: Float = 0.46f,
    val nightDockAlpha: Float = 0.36f,
    val nightHighlightAlpha: Float = 0.64f,
    val nightGlowScale: Float = 1.0f,
    val blurScale: Float = 1.0f,
    val refractionScale: Float = 1.0f,
    val dayBlurDp: Float? = null,
    val dayBrightness: Float? = null,
    val dayContrast: Float? = null,
    val daySaturation: Float? = null,
    val dayCoreAlpha: Float? = null,
    val dayLensAmountDp: Float? = null,
    val overlayBlurDp: Float? = null,
    val overlayBrightness: Float? = null,
    val overlayContrast: Float? = null,
    val overlayCoreAlpha: Float? = null,
    val nightBlurDp: Float? = null,
    val nightContrast: Float? = null,
    val nightSaturation: Float? = null,
    val nightCoreAlpha: Float? = null,
    val dayLensHeightDp: Float? = null,
    val overlayLensHeightDp: Float? = null,
    val chromaticAberration: Boolean? = null,
    val depthEffect: Boolean? = null,
    val rimPeakAlpha: Float? = null,
    val sheenAlpha: Float? = null,
    // Layout & presentation toggles
    val collapseSubagentSessions: Boolean = true,
    val collapseAccountPanelByDefault: Boolean = true,
    // Quota palette ARGB overrides (parsed from signed `colors` hex strings; null falls back to defaults)
    val quotaPaper5hDay: Long? = null,
    val quotaPaper5hNight: Long? = null,
    val quotaPaper7dDay: Long? = null,
    val quotaPaper7dNight: Long? = null,
    val quotaGlass5hDay: Long? = null,
    val quotaGlass5hNight: Long? = null,
    val quotaGlass7dDay: Long? = null,
    val quotaGlass7dNight: Long? = null
) {
    val isBuiltin: Boolean
        get() = revision <= 0L || uiVersion == BUILTIN_UI_VERSION

    fun paperQuotaShortColor(night: Boolean, fallback: Color): Color =
        (if (night) quotaPaper5hNight else quotaPaper5hDay)?.let(::Color) ?: fallback

    fun paperQuotaLongColor(night: Boolean, fallback: Color): Color =
        (if (night) quotaPaper7dNight else quotaPaper7dDay)?.let(::Color) ?: fallback

    fun glassQuotaShortColor(night: Boolean, fallback: Color): Color =
        (if (night) quotaGlass5hNight else quotaGlass5hDay)?.let(::Color) ?: fallback

    fun glassQuotaLongColor(night: Boolean, fallback: Color): Color =
        (if (night) quotaGlass7dNight else quotaGlass7dDay)?.let(::Color) ?: fallback

    fun skinColorOverrides(skinId: String, night: Boolean): UiSkinTokenColorOverrides? =
        skinTokenOverrides["${skinId.trim().lowercase(Locale.ROOT)}:${if (night) "night" else "day"}"]

    companion object {
        const val BUILTIN_UI_VERSION = "builtin"
    }
}

/**
 * Dynamic CompositionLocal so live hot-pushes only recompose consumers without tearing down
 * unrelated navigation subtrees, scroll positions, tab selections, or chat drafts.
 */
val LocalUiConfig = compositionLocalOf { UiRemoteConfig() }

sealed class UiConfigVerificationResult {
    data class Verified(
        val config: UiRemoteConfig,
        val rawEnvelopeJson: String,
        val channel: String
    ) : UiConfigVerificationResult()

    data class Rejected(
        val code: String,
        val reason: String,
        val revision: Long? = null,
        val uiVersion: String? = null,
        val label: String? = null,
        val summary: String? = null,
        val publishedAt: String? = null,
        val contentSha256: String? = null
    ) : UiConfigVerificationResult()
}

object UiConfigStore {
    const val SUPPORTED_LAYOUT_SCHEMA: Int = 1
    val SUPPORTED_OVERRIDE_SKIN_IDS: Set<String> = setOf("liquid_glass", "paper_journal", "brushed_metal")
    val LEGACY_HOST_CAPABILITIES: Set<String> = setOf("home_layout_v1", "ui_release_v1", "project_ideas_edge_v1", "theme_file_v1")
    val HOST_CAPABILITIES: Set<String> = LEGACY_HOST_CAPABILITIES + setOf(UiVisualPolicy.CAPABILITY_ID, "skin_brushed_metal")
    val REGISTERED_HOME_COMPONENTS: Set<String> = HomeLayoutSection.entries.map { it.wireId }.toSet() + ChatEdgeSlots.COMPONENT.lowercase(Locale.ROOT)

    private val b64 = Regex("[a-zA-Z0-9_-]+")
    private val hexColor = Regex("^#([0-9a-fA-F]{6}|[0-9a-fA-F]{8})$")
    private val sha256Hex = Regex("^[0-9a-f]{64}$")

    internal fun parseHexColorOrNull(raw: String?): Long? {
        val text = raw?.trim().orEmpty()
        val match = hexColor.matchEntire(text) ?: return null
        val hex = match.groupValues[1]
        val parsed = hex.toLongOrNull(16) ?: return null
        return if (hex.length == 6) (0xFF000000L or parsed) else parsed
    }

    fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val out = StringBuilder(digest.size * 2)
        for (b in digest) {
            out.append(String.format(Locale.US, "%02x", b.toInt() and 0xFF))
        }
        return out.toString()
    }

    /**
     * Produces a deterministic, cross-language canonical JSON string matching
     * `publish_ui_config.py`'s `canonical_json_bytes(...)` (sorted object keys, ASCII-escaped strings,
     * minimal decimal number representation, compact separators).
     */
    internal fun canonicalJson(value: Any?): String = buildString {
        appendCanonical(this, value)
    }

    private fun appendCanonical(sb: StringBuilder, value: Any?) {
        when (value) {
            null, JSONObject.NULL -> sb.append("null")
            is Boolean -> sb.append(if (value) "true" else "false")
            is Int, is Long, is Short, is Byte -> sb.append(value.toString())
            is Number -> {
                val d = value.toDouble()
                if (d.isNaN() || d.isInfinite()) {
                    sb.append("null")
                } else {
                    val bd = BigDecimal.valueOf(d).stripTrailingZeros()
                    if (bd.scale() <= 0) {
                        sb.append(bd.toBigInteger().toString())
                    } else {
                        sb.append(bd.toPlainString())
                    }
                }
            }
            is String -> appendCanonicalString(sb, value)
            is JSONArray -> {
                sb.append('[')
                for (i in 0 until value.length()) {
                    if (i > 0) sb.append(',')
                    appendCanonical(sb, value.opt(i))
                }
                sb.append(']')
            }
            is JSONObject -> {
                sb.append('{')
                val keys = mutableListOf<String>()
                val it = value.keys()
                while (it.hasNext()) keys.add(it.next())
                keys.sort()
                keys.forEachIndexed { idx, key ->
                    if (idx > 0) sb.append(',')
                    appendCanonicalString(sb, key)
                    sb.append(':')
                    appendCanonical(sb, value.opt(key))
                }
                sb.append('}')
            }
            else -> appendCanonicalString(sb, value.toString())
        }
    }

    private fun appendCanonicalString(sb: StringBuilder, text: String) {
        sb.append('"')
        for (ch in text) {
            when (ch) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> {
                    val code = ch.code
                    if (code < 0x20 || code > 0x7E) {
                        sb.append(String.format(Locale.US, "\\u%04x", code))
                    } else {
                        sb.append(ch)
                    }
                }
            }
        }
        sb.append('"')
    }

    /**
     * Computes the canonical SHA-256 content fingerprint of a signed UI config descriptor.
     * Covers renderable content and compatibility constraints (`strings`, `glass`, `flags`,
     * `colors`, `layout`, `compatibility`) while excluding publish-sequence metadata (`revision`,
     * `publishedAt`) so A -> B -> A rollbacks preserve identical content identity.
     */
    fun computeDescriptorContentSha256(signed: JSONObject): String {
        val canonicalObj = JSONObject()
        canonicalObj.put("strings", signed.optJSONObject("strings") ?: JSONObject())
        canonicalObj.put("glass", signed.optJSONObject("glass") ?: JSONObject())
        canonicalObj.put("flags", signed.optJSONObject("flags") ?: JSONObject())
        signed.optJSONObject("colors")?.let { canonicalObj.put("colors", it) }
        signed.optJSONObject("layout")?.let { canonicalObj.put("layout", it) }
        signed.optJSONObject("compatibility")?.let { canonicalObj.put("compatibility", it) }
        return sha256Hex(canonicalJson(canonicalObj).toByteArray(Charsets.UTF_8))
    }

    private fun decode(s: String, maxLength: Int): ByteArray {
        require(s.length in 1..maxLength && b64.matches(s))
        return Base64.getUrlDecoder().decode(s)
    }

    private fun publicKey(value: String): PublicKey = KeyFactory.getInstance("EC")
        .generatePublic(X509EncodedKeySpec(decode(value.trim(), 256)))

    private fun verified(key: PublicKey, envelope: JSONObject, maxLength: Int): JSONObject {
        val data = decode(envelope.getString("payload"), maxLength)
        val signature = decode(envelope.getString("signature"), 220)
        val verifier = Signature.getInstance(UpdateDelta.ecdsaAlgorithmFor(key))
        verifier.initVerify(key)
        verifier.update(data)
        require(verifier.verify(signature))
        return JSONObject(data.toString(Charsets.UTF_8))
    }

    private fun verifiedWithAnyRoot(roots: String, envelope: JSONObject, maxLength: Int): JSONObject {
        val keys = roots.lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
        require(keys.isNotEmpty())
        var lastError: Throwable? = null
        for (rawKey in keys) {
            try {
                return verified(publicKey(rawKey), envelope, maxLength)
            } catch (e: Throwable) {
                lastError = e
            }
        }
        throw lastError ?: IllegalArgumentException("Signature verification failed")
    }

    fun readEmbeddedRootKey(context: Context): String =
        context.assets.open("agent-pocket-update-root.txt").bufferedReader().use {
            it.readText().lineSequence().map(String::trim).filter(String::isNotEmpty).joinToString("\n")
        }

    fun rootKeyFingerprint(rootPublicKey: String): String =
        sha256Hex(rootPublicKey.trim().toByteArray(Charsets.UTF_8)).take(16)

    fun verifyEnvelope(
        context: Context,
        envelope: JSONObject,
        minRevision: Long = 0L,
        expectedChannel: String = "stable",
        hostAppVersionCode: Long? = null,
        hostCapabilities: Set<String> = HOST_CAPABILITIES,
        registeredComponents: Set<String> = REGISTERED_HOME_COMPONENTS,
        nowMs: Long = System.currentTimeMillis()
    ): UiConfigVerificationResult {
        val root = runCatching { readEmbeddedRootKey(context) }.getOrDefault("")
        if (root.isBlank()) {
            return UiConfigVerificationResult.Rejected("MISSING_TRUST_ROOT", "缺少内置更新签名信任根")
        }
        return verifyEnvelope(
            rootPublicKey = root,
            envelope = envelope,
            minRevision = minRevision,
            expectedChannel = expectedChannel,
            hostAppVersionCode = hostAppVersionCode,
            hostCapabilities = hostCapabilities,
            registeredComponents = registeredComponents,
            nowMs = nowMs
        )
    }

    fun verifyEnvelope(
        rootPublicKey: String,
        envelope: JSONObject,
        minRevision: Long = 0L,
        expectedChannel: String = "stable",
        hostAppVersionCode: Long? = null,
        hostCapabilities: Set<String> = HOST_CAPABILITIES,
        registeredComponents: Set<String> = REGISTERED_HOME_COMPONENTS,
        nowMs: Long = System.currentTimeMillis()
    ): UiConfigVerificationResult {
        val grant = runCatching {
            verifiedWithAnyRoot(rootPublicKey, envelope.getJSONObject("grant"), 2048)
        }.getOrElse {
            return UiConfigVerificationResult.Rejected("INVALID_SIGNATURE", "发布授权签名校验失败")
        }
        val grantSchema = grant.optInt("schema", -1)
        val grantPkg = grant.optString("packageName", "")
        val grantChannel = grant.optString("channel", "")
        if (grantSchema != 1 || grantPkg != "com.lumi.agentpocket" || grantChannel != expectedChannel) {
            return UiConfigVerificationResult.Rejected("INVALID_SCHEMA", "发布授权包名或频道不匹配")
        }
        val expiresAtMs = runCatching {
            OffsetDateTime.parse(grant.getString("expiresAt")).toInstant().toEpochMilli()
        }.getOrDefault(0L)
        if (expiresAtMs <= nowMs) {
            return UiConfigVerificationResult.Rejected("EXPIRED_GRANT", "发布授权证书已过期")
        }

        val signed = runCatching {
            verified(publicKey(grant.getString("publicKey")), envelope.getJSONObject("config"), 32_768)
        }.getOrElse {
            return UiConfigVerificationResult.Rejected("INVALID_SIGNATURE", "界面配置签名校验失败")
        }
        val cfgSchema = signed.optInt("schema", -1)
        val cfgPkg = signed.optString("packageName", "")
        val cfgChannel = signed.optString("channel", "")
        if (cfgSchema != 1 || cfgPkg != "com.lumi.agentpocket" || cfgChannel != expectedChannel) {
            return UiConfigVerificationResult.Rejected("INVALID_SCHEMA", "界面配置包名或频道不匹配")
        }

        val rev = signed.optLong("revision", 0L)
        val publishedAt = signed.optString("publishedAt", "")
        val releaseObj = signed.optJSONObject("release")
        val computedSha = computeDescriptorContentSha256(signed)
        val declaredSha = (releaseObj?.optString("contentSha256", "")?.takeIf { it.isNotBlank() }
            ?: signed.optString("contentSha256", "")).trim().lowercase(Locale.ROOT)
        val uiVersion = (releaseObj?.optString("version", "")?.takeIf { it.isNotBlank() }
            ?: signed.optString("uiVersion", "")).trim().ifBlank { "r$rev" }
        val label = (releaseObj?.optString("label", "")?.takeIf { it.isNotBlank() }
            ?: signed.optString("label", "")).trim().ifBlank { "界面 $uiVersion" }
        val summary = (releaseObj?.optString("summary", "")?.takeIf { it.isNotBlank() }
            ?: signed.optString("summary", "")).trim()
        val rollbackOf = releaseObj?.let {
            if (it.has("rollbackOf") && !it.isNull("rollbackOf")) it.optString("rollbackOf", "").trim().ifBlank { null } else null
        }

        if (declaredSha.isNotEmpty()) {
            if (!sha256Hex.matches(declaredSha) || declaredSha != computedSha) {
                return UiConfigVerificationResult.Rejected(
                    code = "CONTENT_HASH_MISMATCH",
                    reason = "内容指纹与签名内容不一致",
                    revision = rev,
                    uiVersion = uiVersion,
                    label = label,
                    summary = summary,
                    publishedAt = publishedAt,
                    contentSha256 = declaredSha
                )
            }
        }
        val effectiveSha = declaredSha.ifEmpty { computedSha }

        if (rev <= 0L || rev < minRevision) {
            return UiConfigVerificationResult.Rejected(
                code = "STALE_REVISION",
                reason = "发布序号 r$rev 低于当前水位 r$minRevision",
                revision = rev,
                uiVersion = uiVersion,
                label = label,
                summary = summary,
                publishedAt = publishedAt,
                contentSha256 = effectiveSha
            )
        }

        val compat = signed.optJSONObject("compatibility")
        val minAppVc = compat?.optLong("minAppVersionCode", 0L)?.coerceAtLeast(0L) ?: 0L
        val maxAppVc = if (compat != null && compat.has("maxAppVersionCode") && !compat.isNull("maxAppVersionCode")) {
            compat.optLong("maxAppVersionCode", 0L).takeIf { it > 0L }
        } else null
        val layoutSchema = if (compat != null && compat.has("layoutSchema") && !compat.isNull("layoutSchema")) {
            compat.optInt("layoutSchema", 1)
        } else 1

        val minCaps = readStringSet(compat?.optJSONArray("minHostCapabilities"))
        val reqComponents = readStringSet(compat?.optJSONArray("requiredComponents"))

        val layoutObj = signed.optJSONObject("layout")
        val rawOrder = readStringList(layoutObj?.optJSONArray("homeSectionOrder"))
        val invalidLayoutComponents = rawOrder.orEmpty()
            .map { it.trim().lowercase(Locale.ROOT) }
            .filter { it.isNotEmpty() && (it !in registeredComponents || HomeLayoutSection.entries.none { section -> section.wireId == it }) }
        val missingRequiredComponents = (reqComponents.filter { it !in registeredComponents } + invalidLayoutComponents).distinct()

        if (layoutSchema !in 1..SUPPORTED_LAYOUT_SCHEMA) {
            return UiConfigVerificationResult.Rejected(
                code = "UNSUPPORTED_LAYOUT_SCHEMA",
                reason = "当前宿主仅支持 layoutSchema <= $SUPPORTED_LAYOUT_SCHEMA（收到 $layoutSchema）",
                revision = rev,
                uiVersion = uiVersion,
                label = label,
                summary = summary,
                publishedAt = publishedAt,
                contentSha256 = effectiveSha
            )
        }
        if (hostAppVersionCode != null && minAppVc > 0L && hostAppVersionCode < minAppVc) {
            return UiConfigVerificationResult.Rejected(
                code = "INCOMPATIBLE_APP_VERSION",
                reason = "需要宿主 APK >= $minAppVc（当前 $hostAppVersionCode）",
                revision = rev,
                uiVersion = uiVersion,
                label = label,
                summary = summary,
                publishedAt = publishedAt,
                contentSha256 = effectiveSha
            )
        }
        if (hostAppVersionCode != null && maxAppVc != null && hostAppVersionCode > maxAppVc) {
            return UiConfigVerificationResult.Rejected(
                code = "INCOMPATIBLE_APP_VERSION",
                reason = "仅适配宿主 APK <= $maxAppVc（当前 $hostAppVersionCode）",
                revision = rev,
                uiVersion = uiVersion,
                label = label,
                summary = summary,
                publishedAt = publishedAt,
                contentSha256 = effectiveSha
            )
        }
        val missingCaps = minCaps.filter { it !in hostCapabilities }
        if (missingCaps.isNotEmpty()) {
            return UiConfigVerificationResult.Rejected(
                code = "MISSING_HOST_CAPABILITY",
                reason = "当前宿主缺少能力：${missingCaps.joinToString(", ")}",
                revision = rev,
                uiVersion = uiVersion,
                label = label,
                summary = summary,
                publishedAt = publishedAt,
                contentSha256 = effectiveSha
            )
        }
        if (missingRequiredComponents.isNotEmpty()) {
            return UiConfigVerificationResult.Rejected(
                code = "MISSING_COMPONENT",
                reason = "当前宿主未注册组件：${missingRequiredComponents.joinToString(", ")}",
                revision = rev,
                uiVersion = uiVersion,
                label = label,
                summary = summary,
                publishedAt = publishedAt,
                contentSha256 = effectiveSha
            )
        }

        val defaults = UiRemoteConfig()
        val strings = signed.optJSONObject("strings")
        val glass = signed.optJSONObject("glass")
        val flags = signed.optJSONObject("flags")
        val colors = signed.optJSONObject("colors")

        fun str(key: String, fallback: String): String =
            strings?.optString(key, "")?.trim()?.takeIf { it.isNotEmpty() } ?: fallback

        fun flt(key: String, fallback: Float, minV: Float, maxV: Float): Float {
            if (glass == null || !glass.has(key) || glass.isNull(key)) return fallback
            val v = glass.optDouble(key, fallback.toDouble()).toFloat()
            return if (v.isNaN() || v.isInfinite()) fallback else v.coerceIn(minV, maxV)
        }

        fun optFlt(key: String, minV: Float, maxV: Float): Float? {
            if (glass == null || !glass.has(key) || glass.isNull(key)) return null
            val v = glass.optDouble(key, Double.NaN).toFloat()
            return if (v.isNaN() || v.isInfinite()) null else v.coerceIn(minV, maxV)
        }

        fun optBool(key: String): Boolean? {
            if (glass == null || !glass.has(key) || glass.isNull(key)) return null
            return glass.opt(key) as? Boolean
        }

        fun col(key: String): Long? {
            if (colors == null || !colors.has(key) || colors.isNull(key)) return null
            return parseHexColorOrNull(colors.opt(key) as? String)
        }

        val themeFileParse = UiThemeFileRef.parseField(layoutObj)
        val parsedThemeFile = (themeFileParse as? UiThemeFileRef.ParseResult.Valid)?.ref
        val hasInvalidThemeFile = themeFileParse is UiThemeFileRef.ParseResult.Invalid
        val parsedVisualPolicy = parseVisualPolicy(layoutObj?.optJSONObject("visualPolicy"))
        val parsedSkinTokenOverrides = parseSkinTokenOverrides(layoutObj?.optJSONObject("skinTokenOverrides"))

        val parsed = UiRemoteConfig(
            revision = rev,
            publishedAt = publishedAt,
            uiVersion = uiVersion,
            label = label,
            summary = summary,
            contentSha256 = effectiveSha,
            rollbackOf = rollbackOf,
            minAppVersionCode = minAppVc,
            maxAppVersionCode = maxAppVc,
            layoutSchema = layoutSchema,
            minHostCapabilities = minCaps,
            requiredComponents = reqComponents,
            homeSectionOrder = HomeLayoutSection.normalizeOrder(rawOrder),
            edgeSlots = ChatEdgeSlots.decode(layoutObj, registeredComponents),
            themeFile = parsedThemeFile,
            hasInvalidThemeFile = hasInvalidThemeFile,
            visualPolicy = parsedVisualPolicy,
            skinTokenOverrides = parsedSkinTokenOverrides,
            sendModeQueue = str("sendModeQueue", defaults.sendModeQueue),
            sendModeSteer = str("sendModeSteer", defaults.sendModeSteer),
            queueHint = str("queueHint", defaults.queueHint),
            steerIdleHint = str("steerIdleHint", defaults.steerIdleHint),
            steerActiveHint = str("steerActiveHint", defaults.steerActiveHint),
            steerTextOnlyHint = str("steerTextOnlyHint", defaults.steerTextOnlyHint),
            nightCardAlpha = flt("nightCardAlpha", defaults.nightCardAlpha, 0.16f, 0.85f),
            nightDockAlpha = flt("nightDockAlpha", defaults.nightDockAlpha, 0.14f, 0.80f),
            nightHighlightAlpha = flt("nightHighlightAlpha", defaults.nightHighlightAlpha, 0.20f, 1.0f),
            nightGlowScale = flt("nightGlowScale", defaults.nightGlowScale, 0.25f, 2.0f),
            blurScale = flt("blurScale", defaults.blurScale, 0.35f, 2.0f),
            refractionScale = flt("refractionScale", defaults.refractionScale, 0.35f, 2.0f),
            dayBlurDp = optFlt("dayBlurDp", 4f, 24f),
            dayBrightness = optFlt("dayBrightness", -0.20f, 0.30f),
            dayContrast = optFlt("dayContrast", 0.40f, 1.40f),
            daySaturation = optFlt("daySaturation", 0.50f, 1.80f),
            dayCoreAlpha = optFlt("dayCoreAlpha", 0.0f, 0.45f),
            dayLensAmountDp = optFlt("dayLensAmountDp", 0f, 32f),
            overlayBlurDp = optFlt("overlayBlurDp", 4f, 24f),
            overlayBrightness = optFlt("overlayBrightness", -0.20f, 0.30f),
            overlayContrast = optFlt("overlayContrast", 0.40f, 1.40f),
            overlayCoreAlpha = optFlt("overlayCoreAlpha", 0.0f, 0.45f),
            nightBlurDp = optFlt("nightBlurDp", 4f, 24f),
            nightContrast = optFlt("nightContrast", 0.50f, 1.40f),
            nightSaturation = optFlt("nightSaturation", 0.50f, 1.80f),
            nightCoreAlpha = optFlt("nightCoreAlpha", 0.05f, 0.65f),
            dayLensHeightDp = optFlt("dayLensHeightDp", 2f, 28f),
            overlayLensHeightDp = optFlt("overlayLensHeightDp", 2f, 28f),
            chromaticAberration = optBool("chromaticAberration"),
            depthEffect = optBool("depthEffect"),
            rimPeakAlpha = optFlt("rimPeakAlpha", 0.0f, 1.0f),
            sheenAlpha = optFlt("sheenAlpha", 0.0f, 1.0f),
            collapseSubagentSessions = flags?.optBoolean("collapseSubagentSessions", defaults.collapseSubagentSessions)
                ?: defaults.collapseSubagentSessions,
            collapseAccountPanelByDefault = flags?.optBoolean("collapseAccountPanelByDefault", defaults.collapseAccountPanelByDefault)
                ?: defaults.collapseAccountPanelByDefault,
            quotaPaper5hDay = col("quotaPaper5hDay"),
            quotaPaper5hNight = col("quotaPaper5hNight"),
            quotaPaper7dDay = col("quotaPaper7dDay"),
            quotaPaper7dNight = col("quotaPaper7dNight"),
            quotaGlass5hDay = col("quotaGlass5hDay"),
            quotaGlass5hNight = col("quotaGlass5hNight"),
            quotaGlass7dDay = col("quotaGlass7dDay"),
            quotaGlass7dNight = col("quotaGlass7dNight")
        )
        return UiConfigVerificationResult.Verified(
            config = parsed,
            rawEnvelopeJson = envelope.toString(),
            channel = cfgChannel
        )
    }

    private fun parseVisualPolicy(raw: JSONObject?): UiVisualPolicy {
        if (raw == null) return UiVisualPolicy.DEFAULT
        val defaults = UiVisualPolicy.DEFAULT
        val suppressedRaw = readStringSet(raw.optJSONArray("suppressedAlertCodes"))
        val suppressed = if (raw.has("suppressedAlertCodes") && !raw.isNull("suppressedAlertCodes")) {
            suppressedRaw.map { it.lowercase(Locale.ROOT) }.toSet()
        } else {
            defaults.suppressedAlertCodes
        }
        val maxAccents = if (raw.has("maxAccentRolesPerSheet") && !raw.isNull("maxAccentRolesPerSheet")) {
            raw.optInt("maxAccentRolesPerSheet", defaults.maxAccentRolesPerSheet).coerceIn(0, 2)
        } else {
            defaults.maxAccentRolesPerSheet
        }
        return UiVisualPolicy(
            contextNeutralOnly = raw.optBoolean("contextNeutralOnly", defaults.contextNeutralOnly),
            monochromeTelemetryMetrics = raw.optBoolean("monochromeTelemetryMetrics", defaults.monochromeTelemetryMetrics),
            suppressedAlertCodes = suppressed,
            maxAccentRolesPerSheet = maxAccents,
        )
    }

    private fun parseSkinTokenOverrides(raw: JSONObject?): Map<String, UiSkinTokenColorOverrides> {
        if (raw == null) return emptyMap()
        val out = LinkedHashMap<String, UiSkinTokenColorOverrides>()
        for (skinId in SUPPORTED_OVERRIDE_SKIN_IDS) {
            val skinObj = raw.optJSONObject(skinId) ?: continue
            for (mode in listOf("day", "night")) {
                val modeObj = skinObj.optJSONObject(mode) ?: continue
                val parsed = UiSkinTokenColorOverrides(
                    inkPrimary = parseHexColorOrNull(modeObj.opt("inkPrimary") as? String),
                    inkSecondary = parseHexColorOrNull(modeObj.opt("inkSecondary") as? String),
                    accent = parseHexColorOrNull(modeObj.opt("accent") as? String),
                    cardBg = parseHexColorOrNull(modeObj.opt("cardBg") as? String),
                    insetBg = parseHexColorOrNull(modeObj.opt("insetBg") as? String),
                    divider = parseHexColorOrNull(modeObj.opt("divider") as? String),
                )
                if (!parsed.isEmpty) {
                    out["$skinId:$mode"] = parsed
                }
            }
        }
        return out
    }

    private fun readStringList(array: JSONArray?): List<String>? {
        if (array == null) return null
        val out = ArrayList<String>(array.length())
        for (i in 0 until array.length()) {
            val s = array.optString(i, "").trim()
            if (s.isNotEmpty()) out.add(s)
        }
        return out
    }

    private fun readStringSet(array: JSONArray?): Set<String> {
        val list = readStringList(array) ?: return emptySet()
        return list.map { it.lowercase(Locale.ROOT) }.toSet()
    }

    fun verifyAndParse(context: Context, envelope: JSONObject, minRevision: Long = 0L): UiRemoteConfig? =
        (verifyEnvelope(context, envelope, minRevision) as? UiConfigVerificationResult.Verified)?.config

    fun verifyAndParse(
        rootPublicKey: String,
        envelope: JSONObject,
        minRevision: Long = 0L,
        nowMs: Long = System.currentTimeMillis()
    ): UiRemoteConfig? =
        (verifyEnvelope(rootPublicKey, envelope, minRevision = minRevision, nowMs = nowMs) as? UiConfigVerificationResult.Verified)?.config
}
