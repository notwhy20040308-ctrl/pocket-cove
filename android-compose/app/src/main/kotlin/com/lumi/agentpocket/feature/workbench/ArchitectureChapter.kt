package com.lumi.agentpocket

import android.annotation.SuppressLint
import android.content.Context
import android.text.TextUtils
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView

private const val readerHost = "architecture.invalid"
private const val readerOrigin = "https://architecture.invalid/"
private val scripts = setOf("/reader.js", "/mermaid.min.js", "/markdown-it.min.js")

private class ChapterClient(
    private val context: Context,
    private val chapterHtml: String,
    private val onFailure: () -> Unit
) : WebViewClient() {
    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true

    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
        val url = request.url
        val path = url.path.orEmpty()
        if (request.isForMainFrame && url.toString() == readerOrigin + "chapter") {
            return WebResourceResponse("text/html", "UTF-8", chapterHtml.byteInputStream())
        }
        if (url.scheme == "https" && url.authority == readerHost && request.method == "GET" &&
            (path in scripts || path == "/reader.css")
        ) {
            val type = if (path == "/reader.css") "text/css" else "text/javascript"
            val input = context.assets.open("architecture-reader" + path)
            return WebResourceResponse(type, "UTF-8", input)
        }
        return WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden", emptyMap(), null)
    }

    override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
        if (request.isForMainFrame) onFailure()
    }

    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
        onFailure()
        return true
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun ArchitectureChapter(
    content: ArchitectureModels.SectionContent,
    night: Boolean,
    palette: String = "mint",
    modifier: Modifier,
    onFailure: () -> Unit
) {
    val paletteClass = when (palette) {
        "sky" -> "pal-sky"
        "cream" -> "pal-cream"
        else -> "pal-mint"
    }
    val bgColor = when {
        night -> 0xff0c1218.toInt()
        palette == "sky" -> 0xfff2f6fc.toInt()
        palette == "cream" -> 0xfffbf7f2.toInt()
        else -> 0xfff3f7f6.toInt()
    }
    key(content.section.id, content.computedSha256, night, paletteClass) {
        AndroidView(
            modifier = modifier,
            factory = { context ->
                WebView(context).apply {
                    settings.javaScriptEnabled = true
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    settings.blockNetworkLoads = true
                    // Keep article typography crisp 1:1; Mermaid diagrams use their own fullscreen pan/zoom/rotate lightbox.
                    settings.setSupportZoom(false)
                    settings.builtInZoomControls = false
                    settings.displayZoomControls = false
                    settings.useWideViewPort = false
                    setBackgroundColor(bgColor)
                    val template = context.assets.open("architecture-reader/reader.html")
                        .bufferedReader().use { it.readText() }
                    val html = template
                        .replace("READER_THEME", if (night) "dark" else "light")
                        .replace("READER_PALETTE", paletteClass)
                        .replace("READER_MARKDOWN", TextUtils.htmlEncode(content.markdown))
                    webViewClient = ChapterClient(context.applicationContext, html, onFailure)
                    loadUrl(readerOrigin + "chapter")
                }
            },
            onRelease = { it.destroy() }
        )
    }
}
