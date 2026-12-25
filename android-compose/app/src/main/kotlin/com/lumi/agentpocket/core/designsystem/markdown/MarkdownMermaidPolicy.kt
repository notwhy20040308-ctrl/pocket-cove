package com.lumi.agentpocket

import java.util.Locale

internal enum class MermaidDiagramKind {
    FLOWCHART,
    SEQUENCE,
    STATE,
    CLASS,
    ER,
    GANTT,
    PIE,
    MINDMAP,
    TIMELINE,
    GITGRAPH,
    GENERIC,
}

internal enum class MermaidRenderMode(val attrValue: String) {
    INLINE("inline"),
    LIGHTBOX("lightbox"),
}

internal data class MermaidPaletteHex(
    val bg: String,
    val surface: String,
    val ink: String,
    val inkSoft: String,
    val accent: String,
    val accentSoft: String,
    val accentBorder: String,
    val nodeFill: String,
    val nodeStroke: String,
    val edgeStroke: String,
    val clusterBg: String,
    val clusterBorder: String,
    val edgeLabelBg: String,
    val rule: String,
)

private val MERMAID_HEX_COLOR_REGEX = Regex("""^#[0-9a-fA-F]{6}$""")
private val MERMAID_INLINE_MIN_HEIGHT_DP = 116f
private val MERMAID_INLINE_MAX_HEIGHT_DP = 460f
private val MERMAID_INLINE_DEFAULT_HEIGHT_DP = 200f

internal fun isMermaidCodeFence(language: String, code: String): Boolean {
    if (code.isBlank()) return false
    val token = language.trim()
        .substringBefore(' ')
        .substringBefore('\t')
        .substringBefore('{')
        .lowercase(Locale.ROOT)
    return token == "mermaid" || token == "mmd"
}

internal fun detectMermaidDiagramKind(code: String): MermaidDiagramKind {
    val lines = code.replace("\r\n", "\n").replace('\r', '\n').split('\n')
    var idx = 0
    while (idx < lines.size && lines[idx].trim().isEmpty()) idx++
    if (idx < lines.size && lines[idx].trim() == "---") {
        idx++
        while (idx < lines.size && lines[idx].trim() != "---") idx++
        if (idx < lines.size && lines[idx].trim() == "---") idx++
    }
    var firstDirective = ""
    while (idx < lines.size) {
        val trimmed = lines[idx].trim()
        idx++
        if (trimmed.isEmpty() || trimmed.startsWith("%%")) continue
        firstDirective = trimmed
        break
    }
    if (firstDirective.isEmpty()) return MermaidDiagramKind.GENERIC
    val lower = firstDirective.lowercase(Locale.ROOT)
    return when {
        lower.startsWith("flowchart") || lower.startsWith("graph ") || lower == "graph" -> MermaidDiagramKind.FLOWCHART
        lower.startsWith("sequencediagram") -> MermaidDiagramKind.SEQUENCE
        lower.startsWith("statediagram") -> MermaidDiagramKind.STATE
        lower.startsWith("classdiagram") -> MermaidDiagramKind.CLASS
        lower.startsWith("erdiagram") -> MermaidDiagramKind.ER
        lower.startsWith("gantt") -> MermaidDiagramKind.GANTT
        lower.startsWith("pie") -> MermaidDiagramKind.PIE
        lower.startsWith("mindmap") -> MermaidDiagramKind.MINDMAP
        lower.startsWith("timeline") -> MermaidDiagramKind.TIMELINE
        lower.startsWith("gitgraph") -> MermaidDiagramKind.GITGRAPH
        else -> MermaidDiagramKind.GENERIC
    }
}

internal fun escapeMermaidPreHtml(raw: String): String {
    if (raw.isEmpty()) return ""
    val sb = StringBuilder(raw.length + 32)
    for (ch in raw) {
        when (ch) {
            '&' -> sb.append("&amp;")
            '<' -> sb.append("&lt;")
            '>' -> sb.append("&gt;")
            '"' -> sb.append("&quot;")
            '\'' -> sb.append("&#39;")
            else -> sb.append(ch)
        }
    }
    return sb.toString()
}

private fun sanitizeMermaidHex(raw: String, fallback: String): String {
    val trimmed = raw.trim()
    return if (MERMAID_HEX_COLOR_REGEX.matches(trimmed)) trimmed else fallback
}

internal fun prepareMermaidDiagramHtml(
    templateHtml: String,
    sourceCode: String,
    mode: MermaidRenderMode,
    night: Boolean,
    lang: String,
    palette: MermaidPaletteHex,
): String {
    val safeLang = if (lang.lowercase(Locale.ROOT).startsWith("zh")) "zh" else "en"
    val themeName = if (night) "dark" else "light"
    val replacements = mapOf(
        "{{MERMAID_LANG}}" to safeLang,
        "{{MERMAID_THEME}}" to themeName,
        "{{MERMAID_MODE}}" to mode.attrValue,
        "{{MERMAID_BG}}" to sanitizeMermaidHex(palette.bg, if (night) "#101822" else "#f6faf8"),
        "{{MERMAID_SURFACE}}" to sanitizeMermaidHex(palette.surface, if (night) "#15202e" else "#ffffff"),
        "{{MERMAID_INK}}" to sanitizeMermaidHex(palette.ink, if (night) "#edf3f8" else "#16221e"),
        "{{MERMAID_INK_SOFT}}" to sanitizeMermaidHex(palette.inkSoft, if (night) "#c5d4e2" else "#455851"),
        "{{MERMAID_ACCENT}}" to sanitizeMermaidHex(palette.accent, if (night) "#58d5a8" else "#188668"),
        "{{MERMAID_ACCENT_SOFT}}" to sanitizeMermaidHex(palette.accentSoft, if (night) "#1b2e35" else "#e5f3ee"),
        "{{MERMAID_ACCENT_BORDER}}" to sanitizeMermaidHex(palette.accentBorder, if (night) "#356f66" else "#7ebba8"),
        "{{MERMAID_NODE_FILL}}" to sanitizeMermaidHex(palette.nodeFill, if (night) "#192636" else "#ffffff"),
        "{{MERMAID_NODE_STROKE}}" to sanitizeMermaidHex(palette.nodeStroke, if (night) "#58d5a8" else "#188668"),
        "{{MERMAID_EDGE_STROKE}}" to sanitizeMermaidHex(palette.edgeStroke, if (night) "#8aa5be" else "#5b7970"),
        "{{MERMAID_CLUSTER_BG}}" to sanitizeMermaidHex(palette.clusterBg, if (night) "#131f2c" else "#edf5f2"),
        "{{MERMAID_CLUSTER_BORDER}}" to sanitizeMermaidHex(palette.clusterBorder, if (night) "#36556e" else "#8eb8aa"),
        "{{MERMAID_EDGE_LABEL_BG}}" to sanitizeMermaidHex(palette.edgeLabelBg, if (night) "#162230" else "#f2f7f5"),
        "{{MERMAID_RULE}}" to sanitizeMermaidHex(palette.rule, if (night) "#243242" else "#d8e3df"),
        "{{MERMAID_SOURCE}}" to escapeMermaidPreHtml(sourceCode),
    )
    var out = templateHtml
    for ((token, value) in replacements) {
        out = out.replace(token, value)
    }
    return out
}

internal fun clampInlineMermaidHeightDp(
    reportedHeightCss: Int,
    naturalWidth: Int,
    naturalHeight: Int,
    availableWidthDp: Float,
): Float {
    val safeAvail = availableWidthDp.coerceAtLeast(180f)
    val raw = when {
        reportedHeightCss > 0 -> reportedHeightCss.toFloat()
        naturalWidth > 0 && naturalHeight > 0 -> {
            val aspectH = (safeAvail - 16f) * (naturalHeight.toFloat() / naturalWidth.toFloat())
            aspectH + 20f
        }
        else -> MERMAID_INLINE_DEFAULT_HEIGHT_DP
    }
    return raw.coerceIn(MERMAID_INLINE_MIN_HEIGHT_DP, MERMAID_INLINE_MAX_HEIGHT_DP)
}

internal object MermaidMeasuredHeightCache {
    private const val MAX_ENTRIES = 96
    private val map = object : LinkedHashMap<String, Float>(MAX_ENTRIES, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Float>?): Boolean =
            size > MAX_ENTRIES
    }

    private fun keyOf(code: String, night: Boolean, widthBucketDp: Int): String =
        "${code.length}:${code.hashCode()}:$night:$widthBucketDp"

    @Synchronized
    fun get(code: String, night: Boolean, widthBucketDp: Int): Float? =
        map[keyOf(code, night, widthBucketDp)]

    @Synchronized
    fun put(code: String, night: Boolean, widthBucketDp: Int, heightDp: Float) {
        map[keyOf(code, night, widthBucketDp)] = heightDp
    }

    @Synchronized
    fun clear() {
        map.clear()
    }
}
