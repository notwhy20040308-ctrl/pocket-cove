package com.lumi.agentpocket

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import java.util.concurrent.atomic.AtomicBoolean

internal data class MermaidSandboxCallbacks(
    val onRendered: (renderedWidthCss: Int, renderedHeightCss: Int, naturalWidth: Int, naturalHeight: Int) -> Unit,
    val onError: (String) -> Unit,
)

private class PocketMermaidJsBridge(
    private val callbacksProvider: () -> MermaidSandboxCallbacks?,
) {
    private val mainHandler = Handler(Looper.getMainLooper())

    @JavascriptInterface
    fun onRendered(renderedWidthCss: Int, renderedHeightCss: Int, naturalWidth: Int, naturalHeight: Int) {
        mainHandler.post {
            callbacksProvider()?.onRendered?.invoke(renderedWidthCss, renderedHeightCss, naturalWidth, naturalHeight)
        }
    }

    @JavascriptInterface
    fun onError(message: String?) {
        val clean = message.orEmpty().take(260)
        mainHandler.post {
            callbacksProvider()?.onError?.invoke(clean)
        }
    }
}

private class OfflineSandboxWebViewClient(
    private val appContext: Context,
    private val profile: SandboxProfile,
    private val documentHtml: String,
    private val mainDocumentUrl: String,
    private val allowedDocumentAssetsProvider: () -> Set<String>,
    private val allowedDocumentMediaProvider: () -> Set<String>,
    private val allowDynamicDocumentMediaProvider: () -> Boolean,
    private val allowDocumentPageNavigationProvider: () -> Boolean,
    private val onLoadDocumentAsset: ((String, String?) -> WebResourceResponse?)?,
    private val onOpenDocumentMedia: ((String) -> Unit)?,
    private val onOpenDocumentPage: ((String) -> Unit)?,
    private val onExternalLinkClick: ((String) -> Unit)?,
    private val onPageFinished: (() -> Unit)?,
    private val onRenderFailure: () -> Unit,
) : WebViewClient() {
    private val failureReported = AtomicBoolean(false)
    private val pageFinishedReported = AtomicBoolean(false)

    private fun reportFailureOnce() {
        if (failureReported.compareAndSet(false, true)) {
            onRenderFailure()
        }
    }

    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
        return when (
            val decision = resolveSandboxNavigation(
                profile = profile,
                targetUrl = request.url?.toString(),
                isForMainFrame = request.isForMainFrame,
                allowedDocumentMedia = allowedDocumentMediaProvider(),
                mainDocumentUrl = mainDocumentUrl,
                allowDynamicDocumentMedia = allowDynamicDocumentMediaProvider(),
                allowDocumentPageNavigation = allowDocumentPageNavigationProvider(),
            )
        ) {
            SandboxNavigationDecision.AllowInPageFragment -> false
            is SandboxNavigationDecision.OpenDocumentAsset -> {
                onOpenDocumentMedia?.invoke(decision.relativeTarget)
                true
            }
            is SandboxNavigationDecision.OpenDocumentPage -> {
                onOpenDocumentPage?.invoke(decision.relativeTarget)
                true
            }
            is SandboxNavigationDecision.DelegateExternalHttps -> {
                onExternalLinkClick?.invoke(decision.href)
                true
            }
            SandboxNavigationDecision.Block -> true
        }
    }

    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
        val decision = resolveSandboxRequest(
            profile = profile,
            method = request.method,
            url = request.url?.toString(),
            isForMainFrame = request.isForMainFrame,
            mainDocumentHtml = documentHtml,
            allowedDocumentAssets = allowedDocumentAssetsProvider(),
            mainDocumentUrl = mainDocumentUrl,
            allowDynamicDocumentMedia = allowDynamicDocumentMediaProvider(),
        )
        return when (decision) {
            is SandboxRequestDecision.ServeMainDocument -> WebResourceResponse(
                decision.mimeType,
                decision.encoding,
                200,
                "OK",
                decision.responseHeaders,
                decision.html.byteInputStream(Charsets.UTF_8),
            )
            is SandboxRequestDecision.ServeLocalAsset -> try {
                val stream = appContext.assets.open(decision.assetPath)
                WebResourceResponse(
                    decision.mimeType,
                    decision.encoding,
                    200,
                    "OK",
                    decision.responseHeaders,
                    stream,
                )
            } catch (_: Exception) {
                forbiddenSandboxResponse()
            }
            is SandboxRequestDecision.ServeInlineScript -> WebResourceResponse(
                decision.mimeType,
                decision.encoding,
                200,
                "OK",
                decision.responseHeaders,
                decision.scriptBody.byteInputStream(Charsets.UTF_8),
            )
            is SandboxRequestDecision.ServeDocumentAsset -> {
                val rangeHeader = request.requestHeaders?.entries
                    ?.firstOrNull { it.key.equals("Range", ignoreCase = true) }
                    ?.value
                onLoadDocumentAsset?.invoke(decision.relativeTarget, rangeHeader) ?: notFoundSandboxResponse()
            }
            is SandboxRequestDecision.DenyForbidden -> forbiddenSandboxResponse()
        }
    }

    override fun onPageFinished(view: WebView, url: String?) {
        if (!failureReported.get() && !url.isNullOrBlank() && pageFinishedReported.compareAndSet(false, true)) {
            onPageFinished?.invoke()
        }
    }

    override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
        if (request.isForMainFrame) {
            reportFailureOnce()
        }
    }

    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
        runCatching {
            (view.parent as? ViewGroup)?.removeView(view)
            view.stopLoading()
            view.destroy()
        }
        reportFailureOnce()
        return true
    }

    private fun forbiddenSandboxResponse(): WebResourceResponse =
        WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden", emptyMap(), null)

    private fun notFoundSandboxResponse(): WebResourceResponse =
        WebResourceResponse(
            "text/plain",
            "UTF-8",
            404,
            "Not Found",
            mapOf("Cache-Control" to "no-store"),
            null,
        )
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun OfflineSandboxWebView(
    profile: SandboxProfile,
    documentHtml: String,
    stableKey: Any,
    backgroundColorArgb: Int,
    modifier: Modifier = Modifier,
    enablePinchZoom: Boolean = false,
    useWideViewPort: Boolean = false,
    loadWithOverviewMode: Boolean = false,
    textZoomPercent: Int = 100,
    mainDocumentUrl: String = REPORT_MAIN_URL,
    allowedDocumentAssets: Set<String> = emptySet(),
    allowedDocumentMedia: Set<String> = emptySet(),
    allowDynamicDocumentMedia: Boolean = false,
    onLoadDocumentAsset: ((String, String?) -> WebResourceResponse?)? = null,
    onOpenDocumentMedia: ((String) -> Unit)? = null,
    onOpenDocumentPage: ((String) -> Unit)? = null,
    onExternalLinkClick: ((String) -> Unit)? = null,
    interactiveTouch: Boolean = true,
    mermaidCallbacks: MermaidSandboxCallbacks? = null,
    onWebViewChanged: ((WebView?) -> Unit)? = null,
    onPageFinished: (() -> Unit)? = null,
    onRenderFailure: () -> Unit,
) {
    val currentAllowedAssets by rememberUpdatedState(allowedDocumentAssets)
    val currentAllowedMedia by rememberUpdatedState(allowedDocumentMedia)
    val currentAllowDynamicMedia by rememberUpdatedState(allowDynamicDocumentMedia)
    val currentLoadDocumentAsset by rememberUpdatedState(onLoadDocumentAsset)
    val currentOpenDocumentMedia by rememberUpdatedState(onOpenDocumentMedia)
    val currentOpenDocumentPage by rememberUpdatedState(onOpenDocumentPage)
    val currentExternalClick by rememberUpdatedState(onExternalLinkClick)
    val currentMermaidCallbacks by rememberUpdatedState(mermaidCallbacks)
    val currentWebViewChanged by rememberUpdatedState(onWebViewChanged)
    val currentPageFinished by rememberUpdatedState(onPageFinished)
    val currentRenderFailure by rememberUpdatedState(onRenderFailure)
    val clampedTextZoom = textZoomPercent.coerceIn(70, 160)
    val entryUrl = when (profile) {
        SandboxProfile.ARCHITECTURE_CHAPTER -> ARCHITECTURE_MAIN_URL
        SandboxProfile.HTML_REPORT -> mainDocumentUrl
        SandboxProfile.MERMAID_DIAGRAM -> MERMAID_MAIN_URL
    }

    key(profile, stableKey) {
        AndroidView(
            modifier = modifier,
            factory = { context ->
                WebView(context).apply {
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    )
                    configureZeroNetworkSandboxSettings(
                        webView = this,
                        enablePinchZoom = enablePinchZoom,
                        useWideViewPort = useWideViewPort,
                        loadWithOverviewMode = loadWithOverviewMode,
                        textZoomPercent = clampedTextZoom,
                        backgroundColorArgb = backgroundColorArgb,
                    )
                    if (!interactiveTouch) {
                        isVerticalScrollBarEnabled = false
                        isHorizontalScrollBarEnabled = false
                        isClickable = false
                        isFocusable = false
                        isFocusableInTouchMode = false
                        setOnTouchListener { _, _ -> false }
                    }
                    if (profile == SandboxProfile.MERMAID_DIAGRAM) {
                        addJavascriptInterface(
                            PocketMermaidJsBridge { currentMermaidCallbacks },
                            "PocketMermaidBridge",
                        )
                    }
                    webViewClient = OfflineSandboxWebViewClient(
                        appContext = context.applicationContext,
                        profile = profile,
                        documentHtml = documentHtml,
                        mainDocumentUrl = entryUrl,
                        allowedDocumentAssetsProvider = { currentAllowedAssets },
                        allowedDocumentMediaProvider = { currentAllowedMedia },
                        allowDynamicDocumentMediaProvider = { currentAllowDynamicMedia },
                        allowDocumentPageNavigationProvider = { currentOpenDocumentPage != null },
                        onLoadDocumentAsset = { target, range -> currentLoadDocumentAsset?.invoke(target, range) },
                        onOpenDocumentMedia = { target -> currentOpenDocumentMedia?.invoke(target) },
                        onOpenDocumentPage = { target -> currentOpenDocumentPage?.invoke(target) },
                        onExternalLinkClick = { href -> currentExternalClick?.invoke(href) },
                        onPageFinished = { currentPageFinished?.invoke() },
                        onRenderFailure = { currentRenderFailure() },
                    )
                    loadUrl(entryUrl)
                    currentWebViewChanged?.invoke(this)
                }
            },
            update = { webView ->
                webView.setBackgroundColor(backgroundColorArgb)
                if (webView.settings.textZoom != clampedTextZoom) {
                    webView.settings.textZoom = clampedTextZoom
                }
            },
            onRelease = { webView ->
                currentWebViewChanged?.invoke(null)
                runCatching {
                    if (profile == SandboxProfile.MERMAID_DIAGRAM) {
                        webView.removeJavascriptInterface("PocketMermaidBridge")
                    }
                    webView.stopLoading()
                    webView.webViewClient = WebViewClient()
                    webView.destroy()
                }
            },
        )
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Suppress("DEPRECATION")
private fun configureZeroNetworkSandboxSettings(
    webView: WebView,
    enablePinchZoom: Boolean,
    useWideViewPort: Boolean,
    loadWithOverviewMode: Boolean,
    textZoomPercent: Int,
    backgroundColorArgb: Int,
) {
    webView.settings.apply {
        javaScriptEnabled = true
        allowFileAccess = false
        allowContentAccess = false
        blockNetworkLoads = true
        allowUniversalAccessFromFileURLs = false
        allowFileAccessFromFileURLs = false
        saveFormData = false
        databaseEnabled = false
        domStorageEnabled = false
        setSupportMultipleWindows(false)
        javaScriptCanOpenWindowsAutomatically = false
        setSupportZoom(enablePinchZoom)
        builtInZoomControls = enablePinchZoom
        displayZoomControls = false
        this.useWideViewPort = useWideViewPort
        this.loadWithOverviewMode = loadWithOverviewMode
        this.textZoom = textZoomPercent
    }
    runCatching {
        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(false)
        cookieManager.setAcceptThirdPartyCookies(webView, false)
    }
    webView.setBackgroundColor(backgroundColorArgb)
}
