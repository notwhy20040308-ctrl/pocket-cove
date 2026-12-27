package com.lumi.agentpocket

import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.net.URI
import java.net.URLDecoder
import java.util.Locale

internal const val ARCHITECTURE_SANDBOX_HOST = "architecture.invalid"
internal const val ARCHITECTURE_SANDBOX_ORIGIN = "https://architecture.invalid/"
internal const val ARCHITECTURE_MAIN_URL = "https://architecture.invalid/chapter"

internal const val MERMAID_SANDBOX_HOST = "mermaid.invalid"
internal const val MERMAID_MAIN_URL = "https://mermaid.invalid/diagram"

internal const val REPORT_SANDBOX_HOST = "report.invalid"
internal const val REPORT_SANDBOX_ORIGIN = "https://report.invalid/"
internal const val REPORT_MAIN_URL = "https://report.invalid/report"
internal const val REPORT_DOC_VIRTUAL_PREFIX = "/__doc/"
private const val REPORT_DOC_ANCHOR_PREFIX = "/__doc/a/b/c/d/e/f/g/h/"
private const val MAX_SANDBOX_PARENT_DEPTH = 12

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
    MERMAID_DIAGRAM,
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
        val relativeTarget: String = assetKey,
    ) : SandboxRequestDecision

    data class DenyForbidden(
        val reason: String,
    ) : SandboxRequestDecision
}

internal sealed interface SandboxNavigationDecision {
    data object AllowInPageFragment : SandboxNavigationDecision
    data class OpenDocumentAsset(
        val assetKey: String,
        val relativeTarget: String = assetKey,
    ) : SandboxNavigationDecision
    data class OpenDocumentPage(
        val assetKey: String,
        val relativeTarget: String = assetKey,
    ) : SandboxNavigationDecision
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

private val MERMAID_ALLOWED_ASSETS = setOf(
    "/mermaid.min.js",
    "/mermaid-card.js",
)

internal const val MERMAID_DIAGRAM_CSP =
    "default-src 'none'; script-src 'self'; style-src 'self' 'unsafe-inline'; img-src data:; base-uri 'none'; form-action 'none'"

private val MERMAID_MAIN_HEADERS = mapOf(
    "Content-Security-Policy" to MERMAID_DIAGRAM_CSP,
    "X-Content-Type-Options" to "nosniff",
    "Referrer-Policy" to "no-referrer",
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
private val CSP_META_TAG_REGEX = Regex(
    """<meta\b[^>]*\bhttp-equiv\s*=\s*["']?content-security-policy["']?[^>]*>""",
    setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
)

internal const val HTML_MOBILE_GUARDRAILS_CSS =
    "html,body{max-width:100vw!important;overflow-x:clip!important;margin:0;-webkit-text-size-adjust:100%;}" +
        "main,article,section,header,footer{max-width:100%!important;box-sizing:border-box;}" +
        "code,.font-mono,kbd,samp{overflow-wrap:anywhere!important;word-break:break-word!important;}" +
        "pre{max-width:100%!important;overflow-x:auto!important;-webkit-overflow-scrolling:touch;}" +
        "@layer base{img,svg,canvas,video{max-width:100%;height:auto;}}" +
        ".mermaid{max-width:100%!important;overflow-x:auto!important;}" +
        "@layer base{@media (max-width:640px){" +
        "main *{min-width:0;}" +
        "main .flex{flex-wrap:wrap;}" +
        "main .h-11,main .h-12{height:auto;min-height:2.75rem;padding-top:6px;padding-bottom:6px;}" +
        "}}"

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
    "Cache-Control" to "no-store",
)

internal sealed interface LocalByteRangeResult {
    data object None : LocalByteRangeResult
    data class Satisfiable(val start: Long, val end: Long) : LocalByteRangeResult {
        val length: Long get() = end - start + 1L
    }
    data object Unsatisfiable : LocalByteRangeResult
}

internal fun parseLocalByteRange(rangeHeader: String?, totalBytes: Long): LocalByteRangeResult {
    if (totalBytes <= 0L) return LocalByteRangeResult.Unsatisfiable
    val raw = rangeHeader?.trim().orEmpty()
    if (raw.isEmpty()) return LocalByteRangeResult.None
    if (!raw.startsWith("bytes=", ignoreCase = true)) return LocalByteRangeResult.Unsatisfiable
    val spec = raw.substring(6).trim()
    if (spec.isEmpty() || spec.contains(',')) return LocalByteRangeResult.Unsatisfiable
    val dashIdx = spec.indexOf('-')
    if (dashIdx < 0 || spec.indexOf('-', dashIdx + 1) >= 0) return LocalByteRangeResult.Unsatisfiable
    val startPart = spec.substring(0, dashIdx).trim()
    val endPart = spec.substring(dashIdx + 1).trim()
    if (startPart.isEmpty() && endPart.isEmpty()) return LocalByteRangeResult.Unsatisfiable

    if (startPart.isEmpty()) {
        val suffix = endPart.toLongOrNull() ?: return LocalByteRangeResult.Unsatisfiable
        if (suffix <= 0L) return LocalByteRangeResult.Unsatisfiable
        val start = (totalBytes - suffix).coerceAtLeast(0L)
        return LocalByteRangeResult.Satisfiable(start = start, end = totalBytes - 1L)
    }

    val start = startPart.toLongOrNull() ?: return LocalByteRangeResult.Unsatisfiable
    if (start < 0L || start >= totalBytes) return LocalByteRangeResult.Unsatisfiable
    val end = if (endPart.isEmpty()) {
        totalBytes - 1L
    } else {
        val parsedEnd = endPart.toLongOrNull() ?: return LocalByteRangeResult.Unsatisfiable
        if (parsedEnd < start) return LocalByteRangeResult.Unsatisfiable
        parsedEnd.coerceAtMost(totalBytes - 1L)
    }
    return LocalByteRangeResult.Satisfiable(start = start, end = end)
}

internal class BoundedRandomAccessInputStream(
    file: File,
    start: Long,
    length: Long,
) : InputStream() {
    private val raf = RandomAccessFile(file, "r")
    private var remaining = length.coerceAtLeast(0L)
    private var closed = false

    init {
        try {
            if (start > 0L) raf.seek(start)
        } catch (t: Throwable) {
            runCatching { raf.close() }
            throw t
        }
    }

    override fun read(): Int {
        if (closed || remaining <= 0L) return -1
        val b = raf.read()
        if (b >= 0) remaining--
        return b
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (closed || remaining <= 0L) return -1
        if (len <= 0) return 0
        val toRead = minOf(len.toLong(), remaining).toInt()
        val n = raf.read(b, off, toRead)
        if (n > 0) remaining -= n.toLong()
        return n
    }

    override fun available(): Int =
        if (closed || remaining <= 0L) 0 else remaining.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()

    override fun close() {
        if (!closed) {
            closed = true
            remaining = 0L
            raf.close()
        }
    }
}

private val FORBIDDEN_ENCODED_PATH_REGEX = Regex("""%(?:00|2e|2f|5c)""", RegexOption.IGNORE_CASE)
private val DYNAMIC_HTML_IMAGE_EXTS = listOf(".png", ".jpg", ".jpeg", ".webp", ".gif", ".bmp")
private val DYNAMIC_HTML_MEDIA_EXTS = DYNAMIC_HTML_IMAGE_EXTS + listOf(".mp4", ".mp3")
private val DOCUMENT_HTML_PAGE_EXTS = listOf(".html", ".htm")

internal fun isSupportedDynamicHtmlImageKey(assetKey: String): Boolean {
    val lower = assetKey.lowercase(Locale.ROOT)
    if (lower.startsWith("__assets/") || lower.startsWith("__pocket_inline/")) return false
    return DYNAMIC_HTML_IMAGE_EXTS.any { lower.endsWith(it) }
}

internal fun isSupportedDynamicHtmlMediaKey(assetKey: String): Boolean {
    val lower = assetKey.lowercase(Locale.ROOT)
    if (lower.startsWith("__assets/") || lower.startsWith("__pocket_inline/")) return false
    return DYNAMIC_HTML_MEDIA_EXTS.any { lower.endsWith(it) }
}

internal fun isSupportedDocumentHtmlPageKey(assetKey: String): Boolean {
    val lower = assetKey.lowercase(Locale.ROOT)
    if (lower.startsWith("__assets/") || lower.startsWith("__pocket_inline/")) return false
    return DOCUMENT_HTML_PAGE_EXTS.any { lower.endsWith(it) }
}

/**
 * Combines the current HTML document's workspace-relative [currentSubPath] (empty for root)
 * with a newly navigated [relativeTarget] (e.g. `moon.html` or `../other/index.html`) into a
 * single normalized relative path rooted at the original message document's directory.
 */
internal fun combineHtmlSubPath(
    currentSubPath: String,
    relativeTarget: String,
): String? {
    val cleanRel = normalizeRelativeTargetPreservingCase(relativeTarget, allowParent = true) ?: return null
    val lowerRel = cleanRel.lowercase(Locale.ROOT)
    if (!isSupportedDocumentHtmlPageKey(lowerRel)) return null
    val base = normalizeRelativeTargetPreservingCase(currentSubPath, allowParent = true)
    val baseDirSegments = if (base == null) {
        emptyList()
    } else {
        val parts = base.split('/')
        if (parts.size <= 1) emptyList() else parts.dropLast(1)
    }
    val combinedRaw = (baseDirSegments + cleanRel.split('/')).joinToString("/")
    val normalized = normalizeRelativeTargetPreservingCase(combinedRaw, allowParent = true) ?: return null
    return normalized.takeIf { isSupportedDocumentHtmlPageKey(it.lowercase(Locale.ROOT)) }
}

private fun encodeSandboxPathSegment(segment: String): String {
    val bytes = segment.toByteArray(Charsets.UTF_8)
    val sb = StringBuilder(bytes.size)
    for (b in bytes) {
        val c = b.toInt() and 0xFF
        val unreserved = (c in 'a'.code..'z'.code) ||
            (c in 'A'.code..'Z'.code) ||
            (c in '0'.code..'9'.code) ||
            c == '-'.code || c == '.'.code || c == '_'.code || c == '~'.code
        if (unreserved) {
            sb.append(c.toChar())
        } else {
            sb.append('%')
            sb.append(String.format(Locale.ROOT, "%02X", c))
        }
    }
    return sb.toString()
}

/**
 * Builds a virtual same-origin sandbox URL reflecting the HTML document's workspace-relative
 * directory depth with bounded parent padding so Chromium resolves `../` relative media URLs
 * without RFC 3986 root clamping, while never exposing host paths.
 */
internal fun buildHtmlReportMainUrl(displayPath: String?): String {
    val raw = displayPath?.trim().orEmpty().replace('\\', '/').trimStart('/')
    if (raw.isEmpty() || raw.length > 512) return REPORT_MAIN_URL
    val clean = raw.substringBefore('#').substringBefore('?').trim()
    if (clean.isEmpty() || clean.contains('\u0000') || clean.contains(':')) return REPORT_MAIN_URL
    val rawSegments = clean.split('/').filter { it.isNotEmpty() }
    if (rawSegments.isEmpty()) return REPORT_MAIN_URL
    if (rawSegments.any { seg ->
            seg == "." || seg == ".." || seg.any { ch -> ch.code < 0x20 || ch.code == 0x7F }
        }
    ) {
        return REPORT_MAIN_URL
    }
    val encoded = rawSegments.joinToString("/") { encodeSandboxPathSegment(it) }
    return "https://$REPORT_SANDBOX_HOST$REPORT_DOC_ANCHOR_PREFIX$encoded"
}

private fun decodeAndValidateSandboxPathSegments(rawPath: String): List<String>? {
    if (rawPath.isEmpty() || rawPath.length > 1024) return null
    val withoutQuery = rawPath.substringBefore('#').substringBefore('?').trim()
    if (withoutQuery.isEmpty() ||
        withoutQuery.contains('\u0000') ||
        withoutQuery.contains('\\') ||
        FORBIDDEN_ENCODED_PATH_REGEX.containsMatchIn(withoutQuery)
    ) {
        return null
    }
    val trimmed = withoutQuery.trimStart('/')
    if (trimmed.isEmpty()) return null
    val rawParts = trimmed.split('/')
    val decoded = ArrayList<String>(rawParts.size)
    for (part in rawParts) {
        if (part.isEmpty()) return null
        val dec = runCatching {
            if ('%' in part) URLDecoder.decode(part.replace("+", "%2B"), "UTF-8") else part
        }.getOrNull()?.trim() ?: return null
        if (dec.isEmpty() ||
            dec == "." ||
            dec == ".." ||
            dec.contains('/') ||
            dec.contains('\\') ||
            dec.contains(':') ||
            dec.any { ch -> ch.code < 0x20 || ch.code == 0x7F }
        ) {
            return null
        }
        decoded.add(dec)
    }
    return decoded
}

private fun normalizeRelativeTargetPreservingCase(rawPath: String?, allowParent: Boolean): String? {
    val trimmed = rawPath?.trim().orEmpty()
    if (trimmed.isEmpty() || trimmed.length > 512) return null
    val withoutFragmentOrQuery = trimmed.substringBefore('#').substringBefore('?').trim()
    if (withoutFragmentOrQuery.isEmpty()) return null
    if (withoutFragmentOrQuery.contains('\u0000') ||
        withoutFragmentOrQuery.contains('\\') ||
        FORBIDDEN_ENCODED_PATH_REGEX.containsMatchIn(withoutFragmentOrQuery)
    ) {
        return null
    }
    if (!allowParent && withoutFragmentOrQuery.contains("..")) return null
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
    if (!allowParent) {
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
        return decoded
    }
    val stack = ArrayList<String>(segments.size)
    var parentCount = 0
    for (seg in segments) {
        if (seg.isEmpty() ||
            seg.contains('\\') ||
            seg.contains(':') ||
            seg.any { ch -> ch.code < 0x20 || ch.code == 0x7F }
        ) {
            return null
        }
        when (seg) {
            "." -> continue
            ".." -> {
                if (stack.isNotEmpty() && stack.last() != "..") {
                    stack.removeAt(stack.lastIndex)
                } else {
                    parentCount++
                    if (parentCount > MAX_SANDBOX_PARENT_DEPTH) return null
                    stack.add("..")
                }
            }
            else -> stack.add(seg)
        }
    }
    if (stack.isEmpty() || stack.all { it == ".." }) return null
    val normalized = stack.joinToString("/")
    val lower = normalized.lowercase(Locale.ROOT)
    if (lower == "report" || lower == "__assets" || lower.startsWith("__assets/")) return null
    return normalized
}

/**
 * Normalizes a relative document asset path or same-origin sandbox URL path into a lowercase
 * canonical key (e.g. `"/shots/Shot%201.png"` -> `"shots/shot 1.png"`).
 * When [allowParent] is false (default), strictly rejects any `..` segments; when true,
 * preserves bounded leading `../` segments for workspace-relative HTML reports.
 */
internal fun normalizeSandboxDocumentAssetKey(
    rawPath: String?,
    allowParent: Boolean = false,
): String? = normalizeRelativeTargetPreservingCase(rawPath, allowParent)?.lowercase(Locale.ROOT)

/**
 * Resolves an intercepted same-origin subresource path against [mainDocumentUrl] into
 * `(canonicalLowerKey, originalCaseRelativeTarget)` relative to the HTML document's directory.
 */
internal fun resolveRelativeDocumentAssetFromUrl(
    mainDocumentUrl: String,
    requestRawPath: String?,
): Pair<String, String>? {
    val rawReq = requestRawPath?.trim().orEmpty()
    if (rawReq.isEmpty() || rawReq.contains("..")) return null
    val mainRawPath = runCatching { URI(mainDocumentUrl).rawPath }.getOrNull().orEmpty()
    if (mainRawPath.startsWith(REPORT_DOC_VIRTUAL_PREFIX)) {
        if (!rawReq.startsWith(REPORT_DOC_VIRTUAL_PREFIX)) return null
        val mainSegments = decodeAndValidateSandboxPathSegments(mainRawPath) ?: return null
        val reqSegments = decodeAndValidateSandboxPathSegments(rawReq) ?: return null
        if (mainSegments.size < 2 || reqSegments.size < 2) return null
        val baseDir = mainSegments.dropLast(1)
        var common = 0
        val limit = minOf(baseDir.size, reqSegments.size)
        while (common < limit && baseDir[common] == reqSegments[common]) {
            common++
        }
        val upCount = baseDir.size - common
        if (upCount > MAX_SANDBOX_PARENT_DEPTH) return null
        val tail = reqSegments.subList(common, reqSegments.size)
        if (tail.isEmpty()) return null
        val relParts = ArrayList<String>(upCount + tail.size)
        repeat(upCount) { relParts.add("..") }
        relParts.addAll(tail)
        val relTarget = relParts.joinToString("/")
        if (relTarget.length > 512) return null
        val lower = relTarget.lowercase(Locale.ROOT)
        if (lower == "report" || lower == "__assets" || lower.startsWith("__assets/")) return null
        return lower to relTarget
    }
    val preserved = normalizeRelativeTargetPreservingCase(rawReq, allowParent = false) ?: return null
    return preserved.lowercase(Locale.ROOT) to preserved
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
    if (headerBytes.size >= 3 &&
        headerBytes[0] == 'I'.code.toByte() &&
        headerBytes[1] == 'D'.code.toByte() &&
        headerBytes[2] == '3'.code.toByte()
    ) {
        return "audio/mpeg"
    }
    if (headerBytes.size >= 3 &&
        (headerBytes[0].toInt() and 0xFF) == 0xFF &&
        (headerBytes[1].toInt() and 0xE0) == 0xE0 &&
        (headerBytes[1].toInt() and 0x18) != 0x08 &&
        (headerBytes[1].toInt() and 0x06) != 0x00 &&
        (headerBytes[2].toInt() and 0xF0) != 0xF0 &&
        (headerBytes[2].toInt() and 0x0C) != 0x0C
    ) {
        return "audio/mpeg"
    }
    val lower = assetKey.lowercase(Locale.ROOT)
    return when {
        lower.endsWith(".mp4") -> "video/mp4"
        lower.endsWith(".mp3") -> "audio/mpeg"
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

private val LOADING_ATTR_REGEX = Regex("""\bloading\s*=""", RegexOption.IGNORE_CASE)
private const val HEAD_META_SCAN_LIMIT = 16 * 1024

private fun rewriteKnownCdnUrls(rawHtml: String): String {
    if (!rawHtml.contains("http://", ignoreCase = true) &&
        !rawHtml.contains("https://", ignoreCase = true)
    ) {
        return rawHtml
    }
    val rewritten = URL_CANDIDATE_REGEX.replace(rawHtml) { match ->
        val candidate = match.value
        when (classifySupportedCdnUrl(candidate)) {
            SupportedCdnAsset.TAILWIND -> REPORT_TAILWIND_ASSET_URL
            SupportedCdnAsset.MERMAID_CLASSIC -> REPORT_MERMAID_ASSET_URL
            SupportedCdnAsset.MERMAID_ESM -> REPORT_MERMAID_ESM_URL
            null -> candidate
        }
    }
    if (!rewritten.contains(REPORT_SANDBOX_HOST, ignoreCase = true)) {
        return rewritten
    }
    return REWRITTEN_SCRIPT_TAG_REGEX.replace(rewritten) { match ->
        INTEGRITY_ATTR_REGEX.replace(match.value, "")
    }
}

private fun stripViewportAndCspMetaInHead(html: String): String {
    val headEndIdx = html.indexOf("</head>", ignoreCase = true)
    val scanEnd = when {
        headEndIdx in 0..HEAD_META_SCAN_LIMIT -> headEndIdx + 7
        else -> minOf(html.length, HEAD_META_SCAN_LIMIT)
    }
    val prefix = html.substring(0, scanEnd)
    if (!prefix.contains("<meta", ignoreCase = true)) return html
    val cleanedPrefix = CSP_META_TAG_REGEX.replace(
        VIEWPORT_META_TAG_REGEX.replace(prefix, ""),
        "",
    )
    return if (cleanedPrefix.length == prefix.length && cleanedPrefix == prefix) {
        html
    } else {
        cleanedPrefix + html.substring(scanEnd)
    }
}

private fun isTagBoundary(html: String, index: Int): Boolean {
    if (index >= html.length) return true
    val ch = html[index]
    return ch.isWhitespace() || ch == '>' || ch == '/'
}

private fun findRawTextCloseTagEnd(html: String, fromIndex: Int, tagName: String): Int {
    val needle = "</$tagName"
    var idx = fromIndex
    while (idx < html.length) {
        val found = html.indexOf(needle, idx, ignoreCase = true)
        if (found < 0) return html.length
        var end = found + needle.length
        while (end < html.length && html[end].isWhitespace()) end++
        if (end < html.length && html[end] == '>') return end + 1
        idx = found + 2
    }
    return html.length
}

/**
 * Adds `loading="lazy"` to real offscreen `<img>` tags (index >= [eagerCount]) that do not already
 * declare an explicit `loading=` attribute. Strictly skips comments, `<script>`, `<style>`, and
 * `<template>` blocks without full-document regex matching.
 */
internal fun injectLazyLoadingForOffscreenImages(
    html: String,
    eagerCount: Int = 2,
): String {
    if (!html.contains("<img", ignoreCase = true)) return html
    val n = html.length
    val out = StringBuilder(n + 128)
    var i = 0
    var imgSeen = 0
    var mutated = false

    while (i < n) {
        val lt = html.indexOf('<', i)
        if (lt < 0) {
            if (mutated) out.append(html, i, n)
            break
        }
        if (lt > i) out.append(html, i, lt)

        // HTML comment
        if (html.startsWith("<!--", lt)) {
            val endComment = html.indexOf("-->", lt + 4)
            val next = if (endComment >= 0) endComment + 3 else n
            out.append(html, lt, next)
            i = next
            continue
        }

        // Raw-text / inert containers (<script>, <style>, <template>)
        val rawTag = when {
            html.regionMatches(lt + 1, "script", 0, 6, ignoreCase = true) && isTagBoundary(html, lt + 7) -> "script"
            html.regionMatches(lt + 1, "style", 0, 5, ignoreCase = true) && isTagBoundary(html, lt + 6) -> "style"
            html.regionMatches(lt + 1, "template", 0, 8, ignoreCase = true) && isTagBoundary(html, lt + 9) -> "template"
            else -> null
        }
        if (rawTag != null) {
            val openEnd = html.indexOf('>', lt + 1 + rawTag.length)
            if (openEnd < 0) {
                out.append(html, lt, n)
                break
            }
            val blockEnd = findRawTextCloseTagEnd(html, openEnd + 1, rawTag)
            out.append(html, lt, blockEnd)
            i = blockEnd
            continue
        }

        // Real <img> element
        if (html.regionMatches(lt + 1, "img", 0, 3, ignoreCase = true) && isTagBoundary(html, lt + 4)) {
            var pos = lt + 4
            var quote = '\u0000'
            while (pos < n) {
                val ch = html[pos]
                if (quote != '\u0000') {
                    if (ch == quote) quote = '\u0000'
                } else if (ch == '"' || ch == '\'') {
                    quote = ch
                } else if (ch == '>') {
                    break
                }
                pos++
            }
            if (pos >= n) {
                out.append(html, lt, n)
                break
            }
            val tagEnd = pos + 1
            val tag = html.substring(lt, tagEnd)
            imgSeen++
            if (imgSeen > eagerCount && !LOADING_ATTR_REGEX.containsMatchIn(tag)) {
                mutated = true
                val insertPos = if (tag.length >= 2 && tag[tag.length - 2] == '/') tag.length - 2 else tag.length - 1
                out.append(tag, 0, insertPos)
                out.append(""" loading="lazy"""")
                out.append(tag, insertPos, tag.length)
            } else {
                out.append(tag)
            }
            i = tagEnd
            continue
        }

        out.append('<')
        i = lt + 1
    }

    return if (mutated) out.toString() else html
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

    val rewritten = injectLazyLoadingForOffscreenImages(
        stripViewportAndCspMetaInHead(rewriteKnownCdnUrls(rawHtml)),
    )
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
        append("@layer base{body{background-color:var(--pocket-bg);color:var(--pocket-ink);}}")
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
    mainDocumentUrl: String = REPORT_MAIN_URL,
    allowDynamicDocumentMedia: Boolean = false,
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
            mainDocumentUrl = mainDocumentUrl,
            allowDynamicDocumentMedia = allowDynamicDocumentMedia,
        )
        SandboxProfile.MERMAID_DIAGRAM -> {
            if (rawPath != path || path.contains("..")) {
                return SandboxRequestDecision.DenyForbidden("Invalid host or path")
            }
            resolveMermaidDiagramRequest(
                host = host,
                path = path,
                isForMainFrame = isForMainFrame,
                mainDocumentHtml = mainDocumentHtml,
            )
        }
    }
}

private fun resolveMermaidDiagramRequest(
    host: String,
    path: String,
    isForMainFrame: Boolean,
    mainDocumentHtml: String,
): SandboxRequestDecision {
    if (host != MERMAID_SANDBOX_HOST) {
        return SandboxRequestDecision.DenyForbidden("Host outside mermaid sandbox: $host")
    }
    if (isForMainFrame && path == "/diagram") {
        return SandboxRequestDecision.ServeMainDocument(
            html = mainDocumentHtml,
            responseHeaders = MERMAID_MAIN_HEADERS,
        )
    }
    if (path in MERMAID_ALLOWED_ASSETS) {
        return SandboxRequestDecision.ServeLocalAsset(
            assetPath = "architecture-reader$path",
            mimeType = "text/javascript",
            responseHeaders = LOCAL_SCRIPT_HEADERS,
        )
    }
    return SandboxRequestDecision.DenyForbidden("Unlisted mermaid asset: $path")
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

private fun isMatchingReportMainPath(mainDocumentUrl: String, path: String, rawPath: String): Boolean {
    if (path.contains("..") || rawPath.contains("..") || FORBIDDEN_ENCODED_PATH_REGEX.containsMatchIn(rawPath)) {
        return false
    }
    if (mainDocumentUrl == REPORT_MAIN_URL) {
        return rawPath == path && (path == "/report" || path == "/report/")
    }
    val mainUri = runCatching { URI(mainDocumentUrl) }.getOrNull() ?: return false
    val mainRaw = mainUri.rawPath.orEmpty()
    val mainDecoded = mainUri.path.orEmpty()
    return (mainRaw.isNotEmpty() && rawPath == mainRaw) || (mainDecoded.isNotEmpty() && path == mainDecoded)
}

private fun resolveHtmlReportRequest(
    rawUrl: String,
    host: String,
    path: String,
    rawPath: String,
    isForMainFrame: Boolean,
    mainDocumentHtml: String,
    allowedDocumentAssets: Set<String>,
    mainDocumentUrl: String,
    allowDynamicDocumentMedia: Boolean,
): SandboxRequestDecision {
    if (host == REPORT_SANDBOX_HOST) {
        if (isForMainFrame && isMatchingReportMainPath(mainDocumentUrl, path, rawPath)) {
            return SandboxRequestDecision.ServeMainDocument(
                html = mainDocumentHtml,
                responseHeaders = REPORT_MAIN_HEADERS,
            )
        }
        if (rawPath == path && !path.contains("..")) {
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
        if (!isForMainFrame && (allowedDocumentAssets.isNotEmpty() || allowDynamicDocumentMedia)) {
            val resolved = resolveRelativeDocumentAssetFromUrl(mainDocumentUrl, rawPath)
            if (resolved != null) {
                val (assetKey, relativeTarget) = resolved
                if (assetKey in allowedDocumentAssets ||
                    (allowDynamicDocumentMedia && isSupportedDynamicHtmlMediaKey(assetKey))
                ) {
                    val useOriginalCase = mainDocumentUrl != REPORT_MAIN_URL || allowDynamicDocumentMedia
                    return SandboxRequestDecision.ServeDocumentAsset(
                        assetKey = assetKey,
                        responseHeaders = DOCUMENT_ASSET_HEADERS,
                        relativeTarget = if (useOriginalCase) relativeTarget else assetKey,
                    )
                }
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
    mainDocumentUrl: String = REPORT_MAIN_URL,
    allowDynamicDocumentMedia: Boolean = false,
    allowDocumentPageNavigation: Boolean = false,
): SandboxNavigationDecision {
    if (profile != SandboxProfile.HTML_REPORT || !isForMainFrame) {
        return SandboxNavigationDecision.Block
    }
    val trimmed = targetUrl?.trim().orEmpty()
    if (trimmed.isEmpty()) return SandboxNavigationDecision.Block
    if (trimmed.startsWith("$mainDocumentUrl#", ignoreCase = false) ||
        trimmed.startsWith("$REPORT_MAIN_URL#", ignoreCase = false)
    ) {
        return SandboxNavigationDecision.AllowInPageFragment
    }
    if (allowedDocumentMedia.isNotEmpty() || allowDynamicDocumentMedia || allowDocumentPageNavigation) {
        val uri = runCatching { URI(trimmed) }.getOrNull()
        val scheme = uri?.scheme?.lowercase(Locale.ROOT)
        val host = uri?.host?.lowercase(Locale.ROOT)
        if (uri != null &&
            scheme == "https" &&
            host == REPORT_SANDBOX_HOST &&
            uri.rawUserInfo == null &&
            (uri.port == -1 || uri.port == 443)
        ) {
            val resolved = resolveRelativeDocumentAssetFromUrl(mainDocumentUrl, uri.rawPath)
            if (resolved != null) {
                val (assetKey, relativeTarget) = resolved
                if (assetKey in allowedDocumentMedia ||
                    (allowDynamicDocumentMedia && isSupportedDynamicHtmlImageKey(assetKey))
                ) {
                    val useOriginalCase = mainDocumentUrl != REPORT_MAIN_URL || allowDynamicDocumentMedia
                    return SandboxNavigationDecision.OpenDocumentAsset(
                        assetKey = assetKey,
                        relativeTarget = if (useOriginalCase) relativeTarget else assetKey,
                    )
                }
                if (allowDocumentPageNavigation && isSupportedDocumentHtmlPageKey(assetKey)) {
                    val mainPath = runCatching { URI(mainDocumentUrl).rawPath }.getOrNull()
                    if (mainPath != uri.rawPath) {
                        return SandboxNavigationDecision.OpenDocumentPage(
                            assetKey = assetKey,
                            relativeTarget = relativeTarget,
                        )
                    }
                }
            }
        }
    }
    val validHttps = SafeExternalLink.validateHttpsUrl(trimmed) ?: return SandboxNavigationDecision.Block
    if (validHttps.asciiHost == REPORT_SANDBOX_HOST || validHttps.asciiHost == ARCHITECTURE_SANDBOX_HOST) {
        return SandboxNavigationDecision.Block
    }
    return SandboxNavigationDecision.DelegateExternalHttps(validHttps.originalHref)
}
