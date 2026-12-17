package com.lumi.agentpocket

import java.net.URI
import java.net.URLDecoder
import java.util.Locale

internal const val ARCHITECTURE_SANDBOX_HOST = "architecture.invalid"
internal const val ARCHITECTURE_SANDBOX_ORIGIN = "https://architecture.invalid/"
internal const val ARCHITECTURE_MAIN_URL = "https://architecture.invalid/chapter"

internal const val REPORT_SANDBOX_HOST = "report.invalid"
internal const val REPORT_SANDBOX_ORIGIN = "https://report.invalid/"
internal const val REPORT_MAIN_URL = "https://report.invalid/report"

internal const val REPORT_ASSET_TAILWIND_PATH = "/__assets/tailwind-browser.min.js"
internal const val REPORT_ASSET_MERMAID_PATH = "/__assets/mermaid.min.js"
internal const val REPORT_ASSET_MERMAID_ESM_PATH = "/__assets/mermaid.esm.mjs"
internal const val REPORT_ASSET_ENHANCER_PATH = "/__assets/report-enhancer.js"

internal const val REPORT_TAILWIND_ASSET_URL = "https://report.invalid$REPORT_ASSET_TAILWIND_PATH"
internal const val REPORT_MERMAID_ASSET_URL = "https://report.invalid$REPORT_ASSET_MERMAID_PATH"
internal const val REPORT_MERMAID_ESM_URL = "https://report.invalid$REPORT_ASSET_MERMAID_ESM_PATH"
internal const val REPORT_ENHANCER_ASSET_URL = "https://report.invalid$REPORT_ASSET_ENHANCER_PATH"

internal const val ASSET_TAILWIND_BROWSER_JS = "architecture-reader/tailwind-browser.min.js"
internal const val ASSET_MERMAID_JS = "architecture-reader/mermaid.min.js"
internal const val ASSET_REPORT_ENHANCER_JS = "architecture-reader/report-enhancer.js"

internal const val HTML_REPORT_CSP =
    "default-src 'none'; " +
        "script-src 'self' 'unsafe-inline'; " +
        "style-src 'self' 'unsafe-inline'; " +
        "img-src 'self' data: blob:; " +
        "media-src 'self' data: blob:; " +
        "font-src 'self' data:; " +
        "connect-src 'none'; " +
        "frame-src 'none'; " +
        "object-src 'none'; " +
        "base-uri 'none'; " +
        "form-action 'none'"

internal const val MERMAID_ESM_BRIDGE_SCRIPT =
    "if (!globalThis.mermaid) {\n" +
        "  globalThis.__pocketMermaidPromise = globalThis.__pocketMermaidPromise || new Promise((resolve, reject) => {\n" +
        "    const script = document.createElement('script');\n" +
        "    script.src = '$REPORT_MERMAID_ASSET_URL';\n" +
        "    script.onload = () => resolve(globalThis.mermaid);\n" +
        "    script.onerror = (err) => reject(err);\n" +
        "    (document.head || document.documentElement).appendChild(script);\n" +
        "  });\n" +
        "  await globalThis.__pocketMermaidPromise;\n" +
        "}\n" +
        "const m = window.mermaid;\n" +
        "if (document.readyState === 'complete' && m && typeof m.contentLoaded === 'function') {\n" +
        "  queueMicrotask(() => m.contentLoaded());\n" +
        "}\n" +
        "export default m;\n" +
        "export { m as mermaid };\n"

internal enum class SandboxProfile {
    ARCHITECTURE_CHAPTER,
    HTML_REPORT,
}

internal enum class HtmlReportViewportMode {
    MOBILE_FIT,
    DESKTOP_PANORAMA,
}

internal val HTML_REPORT_TEXT_ZOOM_STEPS = listOf(100, 115, 130, 85)

internal fun nextHtmlReportTextZoom(currentPercent: Int): Int {
    val idx = HTML_REPORT_TEXT_ZOOM_STEPS.indexOf(currentPercent)
    return if (idx < 0) HTML_REPORT_TEXT_ZOOM_STEPS.first()
    else HTML_REPORT_TEXT_ZOOM_STEPS[(idx + 1) % HTML_REPORT_TEXT_ZOOM_STEPS.size]
}

internal enum class SupportedCdnAsset {
    TAILWIND,
    MERMAID_CLASSIC,
    MERMAID_ESM,
}

internal sealed interface SandboxRequestDecision {
    data class ServeMainDocument(
        val html: String,
        val mimeType: String = "text/html",
        val encoding: String = "UTF-8",
        val responseHeaders: Map<String, String> = emptyMap(),
    ) : SandboxRequestDecision

    data class ServeLocalAsset(
        val assetPath: String,
        val mimeType: String,
        val encoding: String = "UTF-8",
        val responseHeaders: Map<String, String> = emptyMap(),
    ) : SandboxRequestDecision

    data class ServeInlineScript(
        val scriptBody: String,
        val mimeType: String = "text/javascript",
        val encoding: String = "UTF-8",
        val responseHeaders: Map<String, String> = emptyMap(),
    ) : SandboxRequestDecision

    data class ServeDocumentAsset(
        val assetKey: String,
        val responseHeaders: Map<String, String> = emptyMap(),
    ) : SandboxRequestDecision

    data class DenyForbidden(
        val reason: String,
    ) : SandboxRequestDecision
}

internal sealed interface SandboxNavigationDecision {
    data object AllowInPageFragment : SandboxNavigationDecision
    data class OpenDocumentAsset(val assetKey: String) : SandboxNavigationDecision
    data class DelegateExternalHttps(val href: String) : SandboxNavigationDecision
    data object Block : SandboxNavigationDecision
}

internal enum class HtmlSandboxRenderPhase {
    RENDERING,
    FAILED,
}

internal data class HtmlSandboxViewportState(
    val phase: HtmlSandboxRenderPhase = HtmlSandboxRenderPhase.RENDERING,
    val attempt: Int = 0,
    val lastFailureReason: String = "",
)

internal sealed interface HtmlSandboxViewportAction {
    data class RenderFailed(val reason: String = "render_error") : HtmlSandboxViewportAction
    data object Retry : HtmlSandboxViewportAction
    data object SwitchToRaw : HtmlSandboxViewportAction
}

internal data class HtmlSandboxViewportTransition(
    val state: HtmlSandboxViewportState,
    val shouldSwitchToRaw: Boolean = false,
)

internal fun reduceHtmlSandboxViewportState(
    current: HtmlSandboxViewportState,
    action: HtmlSandboxViewportAction,
): HtmlSandboxViewportTransition = when (action) {
    is HtmlSandboxViewportAction.RenderFailed -> HtmlSandboxViewportTransition(
        state = current.copy(
            phase = HtmlSandboxRenderPhase.FAILED,
            lastFailureReason = action.reason,
        ),
        shouldSwitchToRaw = false,
    )
    HtmlSandboxViewportAction.Retry -> HtmlSandboxViewportTransition(
        state = HtmlSandboxViewportState(
            phase = HtmlSandboxRenderPhase.RENDERING,
            attempt = current.attempt + 1,
            lastFailureReason = "",
        ),
        shouldSwitchToRaw = false,
    )
    HtmlSandboxViewportAction.SwitchToRaw -> HtmlSandboxViewportTransition(
        state = current,
        shouldSwitchToRaw = true,
    )
}

private val ARCHITECTURE_ALLOWED_ASSETS = setOf(
    "/reader.js",
    "/mermaid.min.js",
    "/markdown-it.min.js",
    "/reader.css",
)

private val SUPPORTED_PACKAGE_CDN_HOSTS = setOf(
    "cdn.jsdelivr.net",
    "unpkg.com",
    "cdnjs.cloudflare.com",
    "esm.sh",
)

private val HEX_COLOR_REGEX = Regex("""^#(?:[0-9a-fA-F]{3}|[0-9a-fA-F]{6}|[0-9a-fA-F]{8})$""")
private val URL_CANDIDATE_REGEX = Regex("""https?://[^\s"'<>`)\];]+""", RegexOption.IGNORE_CASE)
private val REWRITTEN_SCRIPT_TAG_REGEX = Regex(
    """<script\b[^>]*https://report\.invalid/__assets/[^>]*>""",
    setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
)
private val INTEGRITY_ATTR_REGEX = Regex(
    """\s+integrity\s*=\s*(?:"[^"]*"|'[^']*'|[^\s>]+)""",
    RegexOption.IGNORE_CASE,
)
private val HTML_OPEN_TAG_REGEX = Regex("""<html\b[^>]*>""", RegexOption.IGNORE_CASE)
private val DATA_POCKET_THEME_ATTR_REGEX = Regex(
    """\bdata-pocket-theme\s*=\s*(?:"[^"]*"|'[^']*'|[^\s>]+)""",
    RegexOption.IGNORE_CASE,
)
private val DATA_POCKET_VIEWPORT_ATTR_REGEX = Regex(
    """\bdata-pocket-viewport\s*=\s*(?:"[^"]*"|'[^']*'|[^\s>]+)""",
    RegexOption.IGNORE_CASE,
)
private val HEAD_OPEN_TAG_REGEX = Regex("""<head\b[^>]*>""", RegexOption.IGNORE_CASE)
private val BODY_OPEN_TAG_REGEX = Regex("""<body\b[^>]*>""", RegexOption.IGNORE_CASE)
private val VIEWPORT_META_TAG_REGEX = Regex(
    """<meta\b[^>]*\bname\s*=\s*["']viewport["'][^>]*>""",
    setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
)

internal const val HTML_MOBILE_GUARDRAILS_CSS =
    "html,body{max-width:100vw!important;overflow-x:clip!important;margin:0;-webkit-text-size-adjust:100%;}" +
        "main,article,section,header,footer{max-width:100%!important;box-sizing:border-box;}" +
        "code,.font-mono,kbd,samp{overflow-wrap:anywhere!important;word-break:break-word!important;}" +
        "pre{max-width:100%!important;overflow-x:auto!important;-webkit-overflow-scrolling:touch;}" +
        "img,svg,canvas,video{max-width:100%!important;height:auto!important;}" +
        ".mermaid{max-width:100%!important;overflow-x:auto!important;}" +
        "@media (max-width:640px){" +
        "main{padding:14px 12px 84px!important;}" +
        "article{padding:14px!important;border-radius:14px!important;}" +
        "main *{min-width:0;}" +
        "main .flex{flex-wrap:wrap;}" +
        "main .h-11,main .h-12{height:auto!important;min-height:2.75rem;padding-top:6px!important;padding-bottom:6px!important;}" +
        "}"

private val REPORT_MAIN_HEADERS = mapOf(
    "Content-Security-Policy" to HTML_REPORT_CSP,
    "X-Content-Type-Options" to "nosniff",
    "Referrer-Policy" to "no-referrer",
)

private val LOCAL_SCRIPT_HEADERS = mapOf(
    "X-Content-Type-Options" to "nosniff",
)

private val CORS_SCRIPT_HEADERS = mapOf(
    "Access-Control-Allow-Origin" to "https://$REPORT_SANDBOX_HOST",
    "X-Content-Type-Options" to "nosniff",
)

internal val DOCUMENT_ASSET_HEADERS = mapOf(
    "X-Content-Type-Options" to "nosniff",
    "Cache-Control" to "private, max-age=300",
)

private val FORBIDDEN_ENCODED_PATH_REGEX = Regex("""%(?:00|2e|2f|5c)""", RegexOption.IGNORE_CASE)

/**
 * Normalizes a strictly relative document asset path or same-origin sandbox URL path
 * into a lowercase canonical key (e.g. `"/shots/Shot%201.png"` -> `"shots/shot 1.png"`).
 * Rejects traversal, backslashes, encoded slashes/dots, control chars, and reserved sandbox paths.
 */
internal fun normalizeSandboxDocumentAssetKey(rawPath: String?): String? {
    val trimmed = rawPath?.trim().orEmpty()
    if (trimmed.isEmpty() || trimmed.length > 512) return null
    val withoutFragmentOrQuery = trimmed.substringBefore('#').substringBefore('?').trim()
    if (withoutFragmentOrQuery.isEmpty()) return null
    if (withoutFragmentOrQuery.contains('\u0000') ||
        withoutFragmentOrQuery.contains('\\') ||
        withoutFragmentOrQuery.contains("..") ||
        FORBIDDEN_ENCODED_PATH_REGEX.containsMatchIn(withoutFragmentOrQuery)
    ) {
        return null
    }
    var rel = withoutFragmentOrQuery.trimStart('/')
    while (rel.startsWith("./")) {
        rel = rel.substring(2)
    }
    if (rel.isEmpty()) return null
    val decoded = runCatching {
        if ('%' in rel) URLDecoder.decode(rel.replace("+", "%2B"), "UTF-8") else rel
    }.getOrNull()?.trim() ?: return null
    if (decoded.isEmpty()) return null
    val segments = decoded.split('/')
    if (segments.any { seg ->
            seg.isEmpty() ||
                seg == "." ||
                seg == ".." ||
                seg.contains('\\') ||
                seg.contains(':') ||
                seg.any { ch -> ch.code < 0x20 || ch.code == 0x7F }
        }
    ) {
        return null
    }
    val lower = decoded.lowercase(Locale.ROOT)
    if (lower == "report" || lower == "__assets" || lower.startsWith("__assets/")) return null
    return lower
}

internal fun detectCachedMediaMimeType(headerBytes: ByteArray, assetKey: String): String {
    if (headerBytes.size >= 12 &&
        headerBytes[0] == 'R'.code.toByte() &&
        headerBytes[1] == 'I'.code.toByte() &&
        headerBytes[2] == 'F'.code.toByte() &&
        headerBytes[3] == 'F'.code.toByte() &&
        headerBytes[8] == 'W'.code.toByte() &&
        headerBytes[9] == 'E'.code.toByte() &&
        headerBytes[10] == 'B'.code.toByte() &&
        headerBytes[11] == 'P'.code.toByte()
    ) {
        return "image/webp"
    }
    if (headerBytes.size >= 8 &&
        headerBytes[0] == 0x89.toByte() &&
        headerBytes[1] == 'P'.code.toByte() &&
        headerBytes[2] == 'N'.code.toByte() &&
        headerBytes[3] == 'G'.code.toByte()
    ) {
        return "image/png"
    }
    if (headerBytes.size >= 3 &&
        headerBytes[0] == 0xFF.toByte() &&
        headerBytes[1] == 0xD8.toByte() &&
        headerBytes[2] == 0xFF.toByte()
    ) {
        return "image/jpeg"
    }
    if (headerBytes.size >= 6 &&
        headerBytes[0] == 'G'.code.toByte() &&
        headerBytes[1] == 'I'.code.toByte() &&
        headerBytes[2] == 'F'.code.toByte() &&
        headerBytes[3] == '8'.code.toByte()
    ) {
        return "image/gif"
    }
    if (headerBytes.size >= 8 &&
        headerBytes[4] == 'f'.code.toByte() &&
        headerBytes[5] == 't'.code.toByte() &&
        headerBytes[6] == 'y'.code.toByte() &&
        headerBytes[7] == 'p'.code.toByte()
    ) {
        return "video/mp4"
    }
    val lower = assetKey.lowercase(Locale.ROOT)
    return when {
        lower.endsWith(".mp4") -> "video/mp4"
        lower.endsWith(".svg") -> "image/svg+xml"
        lower.endsWith(".png") -> "image/png"
        lower.endsWith(".jpg") || lower.endsWith(".jpeg") -> "image/jpeg"
        lower.endsWith(".gif") -> "image/gif"
        lower.endsWith(".bmp") -> "image/bmp"
        else -> "image/webp"
    }
}

internal fun classifySupportedCdnUrl(rawUrl: String?): SupportedCdnAsset? {
    val trimmed = rawUrl?.trim().orEmpty()
    if (trimmed.isEmpty()) return null
    val decodedAmp = trimmed.replace("&amp;", "&")
    val uri = try {
        URI(decodedAmp)
    } catch (_: Exception) {
        return null
    }
    val scheme = uri.scheme?.lowercase(Locale.ROOT).orEmpty()
    if (scheme != "https" && scheme != "http") return null
    if (uri.rawUserInfo != null) return null
    if (uri.port != -1 && uri.port != 443 && uri.port != 80) return null

    val host = uri.host?.lowercase(Locale.ROOT).orEmpty()
    if (host.isEmpty()) return null
    val path = uri.path.orEmpty().lowercase(Locale.ROOT)
    val rawPath = uri.rawPath.orEmpty().lowercase(Locale.ROOT)
    if (rawPath.contains("..") || path.contains("..")) return null

    if (host == "cdn.tailwindcss.com") {
        return SupportedCdnAsset.TAILWIND
    }
    if (host !in SUPPORTED_PACKAGE_CDN_HOSTS) return null

    if (path.contains("@tailwindcss/browser")) {
        return SupportedCdnAsset.TAILWIND
    }

    if (path.contains("mermaid")) {
        val isEsm = path.endsWith(".mjs") ||
            path.contains(".esm.") ||
            (host == "esm.sh" && !path.endsWith(".js"))
        if (isEsm) return SupportedCdnAsset.MERMAID_ESM
        if (path.endsWith(".js")) return SupportedCdnAsset.MERMAID_CLASSIC
    }

    return null
}

private fun sanitizeCssHex(raw: String, fallback: String): String {
    val trimmed = raw.trim()
    return if (HEX_COLOR_REGEX.matches(trimmed)) trimmed else fallback
}

private fun rewriteKnownCdnUrls(rawHtml: String): String {
    val rewritten = URL_CANDIDATE_REGEX.replace(rawHtml) { match ->
        val candidate = match.value
        when (classifySupportedCdnUrl(candidate)) {
            SupportedCdnAsset.TAILWIND -> REPORT_TAILWIND_ASSET_URL
            SupportedCdnAsset.MERMAID_CLASSIC -> REPORT_MERMAID_ASSET_URL
            SupportedCdnAsset.MERMAID_ESM -> REPORT_MERMAID_ESM_URL
            null -> candidate
        }
    }
    return REWRITTEN_SCRIPT_TAG_REGEX.replace(rewritten) { match ->
        INTEGRITY_ATTR_REGEX.replace(match.value, "")
    }
}

internal fun prepareHtmlReportDocument(
    rawHtml: String,
    night: Boolean,
    accentHex: String,
    surfaceBgHex: String,
    inkPrimaryHex: String,
    viewportMode: HtmlReportViewportMode = HtmlReportViewportMode.MOBILE_FIT,
): String {
    val themeName = if (night) "dark" else "light"
    val viewportName = if (viewportMode == HtmlReportViewportMode.DESKTOP_PANORAMA) "desktop" else "mobile"
    val safeBg = sanitizeCssHex(surfaceBgHex, if (night) "#0f172a" else "#f8fafc")
    val safeInk = sanitizeCssHex(inkPrimaryHex, if (night) "#e2e8f0" else "#0f172a")
    val safeAccent = sanitizeCssHex(accentHex, "#188668")

    val rewritten = VIEWPORT_META_TAG_REGEX.replace(rewriteKnownCdnUrls(rawHtml), "")
    val viewportTag = when (viewportMode) {
        HtmlReportViewportMode.MOBILE_FIT ->
            """<meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=5,user-scalable=yes">"""
        HtmlReportViewportMode.DESKTOP_PANORAMA ->
            """<meta name="viewport" content="width=1024,initial-scale=0.38,minimum-scale=0.25,maximum-scale=5,user-scalable=yes">"""
    }

    val bridgeBlock = buildString {
        append(viewportTag)
        append('\n')
        append("""<style id="pocket-theme-bridge">""")
        append(":root{color-scheme:")
        append(themeName)
        append(";--pocket-bg:")
        append(safeBg)
        append(";--pocket-ink:")
        append(safeInk)
        append(";--pocket-accent:")
        append(safeAccent)
        append(";}")
        append("@layer base{html,body{background-color:var(--pocket-bg);color:var(--pocket-ink);}}")
        append("</style>\n")
        if (viewportMode == HtmlReportViewportMode.MOBILE_FIT) {
            append("""<style id="pocket-mobile-guardrails">""")
            append(HTML_MOBILE_GUARDRAILS_CSS)
            append("</style>\n")
        }
        append("""<script id="pocket-tailwind-compat">window.tailwind=window.tailwind||{config:{}};</script>""")
        append('\n')
        append("""<script defer id="pocket-report-enhancer" src="$REPORT_ENHANCER_ASSET_URL"></script>""")
    }

    val hasHtmlTag = HTML_OPEN_TAG_REGEX.containsMatchIn(rewritten)
    if (!hasHtmlTag) {
        return "<!doctype html>\n" +
            """<html data-pocket-theme="$themeName" data-pocket-viewport="$viewportName">""" + "\n" +
            "<head>\n" +
            """<meta charset="utf-8">""" + "\n" +
            bridgeBlock + "\n" +
            "</head>\n" +
            "<body>\n" +
            rewritten + "\n" +
            "</body>\n" +
            "</html>"
    }

    val firstHtmlTag = HTML_OPEN_TAG_REGEX.find(rewritten)
    val withThemeAttr = if (firstHtmlTag != null) {
        val tag = firstHtmlTag.value
        val withTheme = if (DATA_POCKET_THEME_ATTR_REGEX.containsMatchIn(tag)) {
            DATA_POCKET_THEME_ATTR_REGEX.replace(tag, """data-pocket-theme="$themeName"""")
        } else {
            tag.dropLast(1) + """ data-pocket-theme="$themeName">"""
        }
        val updatedTag = if (DATA_POCKET_VIEWPORT_ATTR_REGEX.containsMatchIn(withTheme)) {
            DATA_POCKET_VIEWPORT_ATTR_REGEX.replace(withTheme, """data-pocket-viewport="$viewportName"""")
        } else {
            withTheme.dropLast(1) + """ data-pocket-viewport="$viewportName">"""
        }
        rewritten.substring(0, firstHtmlTag.range.first) + updatedTag + rewritten.substring(firstHtmlTag.range.last + 1)
    } else {
        rewritten
    }

    val headMatch = HEAD_OPEN_TAG_REGEX.find(withThemeAttr)
    if (headMatch != null) {
        val insertAt = headMatch.range.last + 1
        return withThemeAttr.substring(0, insertAt) + "\n" + bridgeBlock + "\n" + withThemeAttr.substring(insertAt)
    }

    val bodyMatch = BODY_OPEN_TAG_REGEX.find(withThemeAttr)
    if (bodyMatch != null) {
        val insertAt = bodyMatch.range.first
        return withThemeAttr.substring(0, insertAt) + "<head>\n" + bridgeBlock + "\n</head>\n" + withThemeAttr.substring(insertAt)
    }

    val htmlMatch = HTML_OPEN_TAG_REGEX.find(withThemeAttr)
    if (htmlMatch != null) {
        val insertAt = htmlMatch.range.last + 1
        return withThemeAttr.substring(0, insertAt) + "\n<head>\n" + bridgeBlock + "\n</head>\n" + withThemeAttr.substring(insertAt)
    }

    return bridgeBlock + "\n" + withThemeAttr
}

internal fun resolveSandboxRequest(
    profile: SandboxProfile,
    method: String?,
    url: String?,
    isForMainFrame: Boolean,
    mainDocumentHtml: String,
    allowedDocumentAssets: Set<String> = emptySet(),
): SandboxRequestDecision {
    val cleanMethod = method?.trim().orEmpty()
    if (!cleanMethod.equals("GET", ignoreCase = true)) {
        return SandboxRequestDecision.DenyForbidden("Disallowed HTTP method: $cleanMethod")
    }
    val rawUrl = url?.trim().orEmpty()
    if (rawUrl.isEmpty()) {
        return SandboxRequestDecision.DenyForbidden("Empty URL")
    }
    val uri = try {
        URI(rawUrl)
    } catch (_: Exception) {
        return SandboxRequestDecision.DenyForbidden("Malformed URL")
    }
    val scheme = uri.scheme?.lowercase(Locale.ROOT).orEmpty()
    if (scheme != "https") {
        return SandboxRequestDecision.DenyForbidden("Disallowed scheme: $scheme")
    }
    if (uri.rawUserInfo != null) {
        return SandboxRequestDecision.DenyForbidden("Userinfo forbidden")
    }
    if (uri.port != -1 && uri.port != 443) {
        return SandboxRequestDecision.DenyForbidden("Disallowed port: ${uri.port}")
    }

    val host = uri.host?.lowercase(Locale.ROOT).orEmpty()
    val path = uri.path.orEmpty()
    val rawPath = uri.rawPath.orEmpty()
    if (host.isEmpty()) {
        return SandboxRequestDecision.DenyForbidden("Invalid host or path")
    }

    return when (profile) {
        SandboxProfile.ARCHITECTURE_CHAPTER -> {
            if (rawPath != path || path.contains("..")) {
                return SandboxRequestDecision.DenyForbidden("Invalid host or path")
            }
            resolveArchitectureRequest(
                host = host,
                path = path,
                isForMainFrame = isForMainFrame,
                mainDocumentHtml = mainDocumentHtml,
            )
        }
        SandboxProfile.HTML_REPORT -> resolveHtmlReportRequest(
            rawUrl = rawUrl,
            host = host,
            path = path,
            rawPath = rawPath,
            isForMainFrame = isForMainFrame,
            mainDocumentHtml = mainDocumentHtml,
            allowedDocumentAssets = allowedDocumentAssets,
        )
    }
}

private fun resolveArchitectureRequest(
    host: String,
    path: String,
    isForMainFrame: Boolean,
    mainDocumentHtml: String,
): SandboxRequestDecision {
    if (host != ARCHITECTURE_SANDBOX_HOST) {
        return SandboxRequestDecision.DenyForbidden("Host outside architecture sandbox: $host")
    }
    if (isForMainFrame && path == "/chapter") {
        return SandboxRequestDecision.ServeMainDocument(html = mainDocumentHtml)
    }
    if (path in ARCHITECTURE_ALLOWED_ASSETS) {
        val mime = if (path == "/reader.css") "text/css" else "text/javascript"
        return SandboxRequestDecision.ServeLocalAsset(
            assetPath = "architecture-reader$path",
            mimeType = mime,
            responseHeaders = LOCAL_SCRIPT_HEADERS,
        )
    }
    return SandboxRequestDecision.DenyForbidden("Unlisted architecture asset: $path")
}

private fun resolveHtmlReportRequest(
    rawUrl: String,
    host: String,
    path: String,
    rawPath: String,
    isForMainFrame: Boolean,
    mainDocumentHtml: String,
    allowedDocumentAssets: Set<String>,
): SandboxRequestDecision {
    if (host == REPORT_SANDBOX_HOST) {
        if (rawPath == path && !path.contains("..")) {
            if (isForMainFrame && (path == "/report" || path == "/report/")) {
                return SandboxRequestDecision.ServeMainDocument(
                    html = mainDocumentHtml,
                    responseHeaders = REPORT_MAIN_HEADERS,
                )
            }
            when (path) {
                REPORT_ASSET_TAILWIND_PATH -> return SandboxRequestDecision.ServeLocalAsset(
                    assetPath = ASSET_TAILWIND_BROWSER_JS,
                    mimeType = "text/javascript",
                    responseHeaders = LOCAL_SCRIPT_HEADERS,
                )
                REPORT_ASSET_MERMAID_PATH -> return SandboxRequestDecision.ServeLocalAsset(
                    assetPath = ASSET_MERMAID_JS,
                    mimeType = "text/javascript",
                    responseHeaders = LOCAL_SCRIPT_HEADERS,
                )
                REPORT_ASSET_MERMAID_ESM_PATH -> return SandboxRequestDecision.ServeInlineScript(
                    scriptBody = MERMAID_ESM_BRIDGE_SCRIPT,
                    mimeType = "text/javascript",
                    responseHeaders = CORS_SCRIPT_HEADERS,
                )
                REPORT_ASSET_ENHANCER_PATH -> return SandboxRequestDecision.ServeLocalAsset(
                    assetPath = ASSET_REPORT_ENHANCER_JS,
                    mimeType = "text/javascript",
                    responseHeaders = LOCAL_SCRIPT_HEADERS,
                )
            }
        }
        if (!isForMainFrame && allowedDocumentAssets.isNotEmpty()) {
            val assetKey = normalizeSandboxDocumentAssetKey(rawPath)
            if (assetKey != null && assetKey in allowedDocumentAssets) {
                return SandboxRequestDecision.ServeDocumentAsset(
                    assetKey = assetKey,
                    responseHeaders = DOCUMENT_ASSET_HEADERS,
                )
            }
        }
        return SandboxRequestDecision.DenyForbidden("Unlisted report sandbox path: $rawPath")
    }

    if (rawPath != path || path.contains("..")) {
        return SandboxRequestDecision.DenyForbidden("Invalid host or path")
    }

    return when (classifySupportedCdnUrl(rawUrl)) {
        SupportedCdnAsset.TAILWIND -> SandboxRequestDecision.ServeLocalAsset(
            assetPath = ASSET_TAILWIND_BROWSER_JS,
            mimeType = "text/javascript",
            responseHeaders = CORS_SCRIPT_HEADERS,
        )
        SupportedCdnAsset.MERMAID_CLASSIC -> SandboxRequestDecision.ServeLocalAsset(
            assetPath = ASSET_MERMAID_JS,
            mimeType = "text/javascript",
            responseHeaders = CORS_SCRIPT_HEADERS,
        )
        SupportedCdnAsset.MERMAID_ESM -> SandboxRequestDecision.ServeInlineScript(
            scriptBody = MERMAID_ESM_BRIDGE_SCRIPT,
            mimeType = "text/javascript",
            responseHeaders = CORS_SCRIPT_HEADERS,
        )
        null -> SandboxRequestDecision.DenyForbidden("Blocked external URL: $rawUrl")
    }
}

internal fun resolveSandboxNavigation(
    profile: SandboxProfile,
    targetUrl: String?,
    isForMainFrame: Boolean,
    allowedDocumentMedia: Set<String> = emptySet(),
): SandboxNavigationDecision {
    if (profile != SandboxProfile.HTML_REPORT || !isForMainFrame) {
        return SandboxNavigationDecision.Block
    }
    val trimmed = targetUrl?.trim().orEmpty()
    if (trimmed.isEmpty()) return SandboxNavigationDecision.Block
    if (trimmed.startsWith("$REPORT_MAIN_URL#", ignoreCase = false)) {
        return SandboxNavigationDecision.AllowInPageFragment
    }
    if (allowedDocumentMedia.isNotEmpty()) {
        val uri = runCatching { URI(trimmed) }.getOrNull()
        val scheme = uri?.scheme?.lowercase(Locale.ROOT)
        val host = uri?.host?.lowercase(Locale.ROOT)
        if (uri != null &&
            scheme == "https" &&
            host == REPORT_SANDBOX_HOST &&
            uri.rawUserInfo == null &&
            (uri.port == -1 || uri.port == 443)
        ) {
            val assetKey = normalizeSandboxDocumentAssetKey(uri.rawPath)
            if (assetKey != null && assetKey in allowedDocumentMedia) {
                return SandboxNavigationDecision.OpenDocumentAsset(assetKey)
            }
        }
    }
    val validHttps = SafeExternalLink.validateHttpsUrl(trimmed) ?: return SandboxNavigationDecision.Block
    if (validHttps.asciiHost == REPORT_SANDBOX_HOST || validHttps.asciiHost == ARCHITECTURE_SANDBOX_HOST) {
        return SandboxNavigationDecision.Block
    }
    return SandboxNavigationDecision.DelegateExternalHttps(validHttps.originalHref)
}
