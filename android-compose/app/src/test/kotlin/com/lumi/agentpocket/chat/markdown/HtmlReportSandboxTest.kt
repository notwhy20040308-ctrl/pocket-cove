package com.lumi.agentpocket

import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.runBlocking
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.ast.getTextInNode
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

class HtmlReportSandboxTest {

    // -------------------------------------------------------------------------
    // 1. Main document theme injection & strict CSP response header
    // -------------------------------------------------------------------------

    @Test
    fun mainDocumentInjectsThemeBridgeAndServesStrictCspHeader() {
        val rawHtml = """
            <!doctype html>
            <html lang="zh-CN">
            <head>
              <meta charset="utf-8">
              <title>Architecture Review</title>
            </head>
            <body class="bg-slate-950 text-slate-100">
              <main>Candidate Comparison</main>
            </body>
            </html>
        """.trimIndent()

        val nightDoc = prepareHtmlReportDocument(
            rawHtml = rawHtml,
            night = true,
            accentHex = "#2abaaa",
            surfaceBgHex = "#0c1218",
            inkPrimaryHex = "#eaf2f6",
        )
        assertTrue(nightDoc.contains("""data-pocket-theme="dark""""))
        assertTrue(nightDoc.contains("""data-pocket-viewport="mobile""""))
        assertTrue(nightDoc.contains("color-scheme:dark"))
        assertTrue(nightDoc.contains("--pocket-bg:#0c1218"))
        assertTrue(nightDoc.contains("--pocket-ink:#eaf2f6"))
        assertTrue(nightDoc.contains("--pocket-accent:#2abaaa"))
        assertTrue(nightDoc.contains("@layer base{body{background-color:var(--pocket-bg);color:var(--pocket-ink);}}"))
        assertFalse(nightDoc.contains("html,body{background-color:var(--pocket-bg)"))
        assertTrue(nightDoc.contains("""id="pocket-mobile-guardrails""""))
        assertTrue(nightDoc.contains("""<meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=5,user-scalable=yes">"""))
        assertTrue(nightDoc.contains("window.tailwind=window.tailwind||{config:{}};"))
        assertTrue(nightDoc.contains(REPORT_ENHANCER_ASSET_URL))

        val dayDoc = prepareHtmlReportDocument(
            rawHtml = """<div class="p-4">Bare fragment</div>""",
            night = false,
            accentHex = "invalid;injection",
            surfaceBgHex = "#f6f8fa",
            inkPrimaryHex = "#0e1b24",
        )
        assertTrue(dayDoc.contains("""data-pocket-theme="light""""))
        assertTrue(dayDoc.contains("--pocket-bg:#f6f8fa"))
        assertTrue(dayDoc.contains("--pocket-ink:#0e1b24"))
        assertFalse("Invalid hex color must be sanitized", dayDoc.contains("injection"))
        assertTrue(dayDoc.contains("Bare fragment"))

        val decision = resolveSandboxRequest(
            profile = SandboxProfile.HTML_REPORT,
            method = "GET",
            url = REPORT_MAIN_URL,
            isForMainFrame = true,
            mainDocumentHtml = nightDoc,
        )
        assertTrue(decision is SandboxRequestDecision.ServeMainDocument)
        val main = decision as SandboxRequestDecision.ServeMainDocument
        assertEquals("text/html", main.mimeType)
        assertEquals("UTF-8", main.encoding)
        assertEquals(nightDoc, main.html)
        assertEquals(HTML_REPORT_CSP, main.responseHeaders["Content-Security-Policy"])
        assertEquals("nosniff", main.responseHeaders["X-Content-Type-Options"])
        assertEquals("no-referrer", main.responseHeaders["Referrer-Policy"])

        // Architecture chapter sandbox stays isolated on architecture.invalid
        val archMain = resolveSandboxRequest(
            profile = SandboxProfile.ARCHITECTURE_CHAPTER,
            method = "GET",
            url = ARCHITECTURE_MAIN_URL,
            isForMainFrame = true,
            mainDocumentHtml = "<html>arch</html>",
        )
        assertTrue(archMain is SandboxRequestDecision.ServeMainDocument)
        val archCss = resolveSandboxRequest(
            profile = SandboxProfile.ARCHITECTURE_CHAPTER,
            method = "GET",
            url = "https://architecture.invalid/reader.css",
            isForMainFrame = false,
            mainDocumentHtml = "",
        )
        assertEquals(
            SandboxRequestDecision.ServeLocalAsset(
                assetPath = "architecture-reader/reader.css",
                mimeType = "text/css",
                responseHeaders = mapOf("X-Content-Type-Options" to "nosniff"),
            ),
            archCss,
        )
        assertTrue(
            resolveSandboxRequest(
                profile = SandboxProfile.ARCHITECTURE_CHAPTER,
                method = "GET",
                url = REPORT_MAIN_URL,
                isForMainFrame = true,
                mainDocumentHtml = "",
            ) is SandboxRequestDecision.DenyForbidden,
        )
    }

    // -------------------------------------------------------------------------
    // 2. Tailwind & Mermaid classic/ESM CDN rewrite and local asset intercept
    // -------------------------------------------------------------------------

    @Test
    fun tailwindAndMermaidCdnUrlsRewriteAndInterceptToBundledLocalAssets() {
        val rawReport = """
            <!doctype html>
            <html>
            <head>
              <script src="https://cdn.tailwindcss.com?plugins=typography"></script>
              <script src="https://cdn.jsdelivr.net/npm/@tailwindcss/browser@4"></script>
              <script src="https://cdnjs.cloudflare.com/ajax/libs/mermaid/11.4.0/mermaid.min.js" integrity="sha512-fakehash" crossorigin="anonymous"></script>
              <script type="module">
                import mermaid from 'https://cdn.jsdelivr.net/npm/mermaid@11/dist/mermaid.esm.min.mjs';
                mermaid.initialize({ startOnLoad: true });
              </script>
            </head>
            <body><div class="mermaid">graph TD; A-->B;</div></body>
            </html>
        """.trimIndent()

        val prepared = prepareHtmlReportDocument(
            rawHtml = rawReport,
            night = false,
            accentHex = "#137a5e",
            surfaceBgHex = "#ffffff",
            inkPrimaryHex = "#0e1b24",
        )

        assertFalse("Tailwind Play CDN URL should be rewritten", prepared.contains("cdn.tailwindcss.com"))
        assertFalse("Tailwind browser CDN URL should be rewritten", prepared.contains("@tailwindcss/browser"))
        assertFalse("Classic Mermaid CDN URL should be rewritten", prepared.contains("cdnjs.cloudflare.com"))
        assertFalse("ESM Mermaid CDN URL should be rewritten", prepared.contains("cdn.jsdelivr.net"))
        assertFalse("SRI integrity attr should be stripped from rewritten script tag", prepared.contains("sha512-fakehash"))
        assertTrue(prepared.contains(REPORT_TAILWIND_ASSET_URL))
        assertTrue(prepared.contains(REPORT_MERMAID_ASSET_URL))
        assertTrue(prepared.contains(REPORT_MERMAID_ESM_URL))

        // Local virtual asset URLs resolve cleanly to bundled assets / ESM bridge
        val twLocal = resolveSandboxRequest(
            profile = SandboxProfile.HTML_REPORT,
            method = "GET",
            url = REPORT_TAILWIND_ASSET_URL,
            isForMainFrame = false,
            mainDocumentHtml = "",
        ) as SandboxRequestDecision.ServeLocalAsset
        assertEquals(ASSET_TAILWIND_BROWSER_JS, twLocal.assetPath)
        assertEquals("text/javascript", twLocal.mimeType)

        val mermaidLocal = resolveSandboxRequest(
            profile = SandboxProfile.HTML_REPORT,
            method = "GET",
            url = REPORT_MERMAID_ASSET_URL,
            isForMainFrame = false,
            mainDocumentHtml = "",
        ) as SandboxRequestDecision.ServeLocalAsset
        assertEquals(ASSET_MERMAID_JS, mermaidLocal.assetPath)
        assertEquals("text/javascript", mermaidLocal.mimeType)

        val mermaidEsmLocal = resolveSandboxRequest(
            profile = SandboxProfile.HTML_REPORT,
            method = "GET",
            url = REPORT_MERMAID_ESM_URL,
            isForMainFrame = false,
            mainDocumentHtml = "",
        ) as SandboxRequestDecision.ServeInlineScript
        assertEquals("text/javascript", mermaidEsmLocal.mimeType)
        assertEquals("https://report.invalid", mermaidEsmLocal.responseHeaders["Access-Control-Allow-Origin"])
        assertTrue(mermaidEsmLocal.scriptBody.contains(REPORT_MERMAID_ASSET_URL))
        assertTrue(mermaidEsmLocal.scriptBody.contains("export default m;"))
        assertTrue(mermaidEsmLocal.scriptBody.contains("export { m as mermaid };"))
        assertTrue(mermaidEsmLocal.scriptBody.contains("document.readyState === 'complete'"))
        assertFalse("ESM bridge must not use fetch() under connect-src 'none'", mermaidEsmLocal.scriptBody.contains("fetch("))

        // Direct CDN fallback interception also maps to offline local assets
        val directTailwind = resolveSandboxRequest(
            profile = SandboxProfile.HTML_REPORT,
            method = "GET",
            url = "https://cdn.tailwindcss.com/3.4.17",
            isForMainFrame = false,
            mainDocumentHtml = "",
        ) as SandboxRequestDecision.ServeLocalAsset
        assertEquals(ASSET_TAILWIND_BROWSER_JS, directTailwind.assetPath)
        assertEquals("text/javascript", directTailwind.mimeType)

        val directTailwindUnpkg = resolveSandboxRequest(
            profile = SandboxProfile.HTML_REPORT,
            method = "GET",
            url = "https://unpkg.com/@tailwindcss/browser@4",
            isForMainFrame = false,
            mainDocumentHtml = "",
        ) as SandboxRequestDecision.ServeLocalAsset
        assertEquals(ASSET_TAILWIND_BROWSER_JS, directTailwindUnpkg.assetPath)

        val directMermaidClassic = resolveSandboxRequest(
            profile = SandboxProfile.HTML_REPORT,
            method = "GET",
            url = "https://cdn.jsdelivr.net/npm/mermaid@11/dist/mermaid.min.js",
            isForMainFrame = false,
            mainDocumentHtml = "",
        ) as SandboxRequestDecision.ServeLocalAsset
        assertEquals(ASSET_MERMAID_JS, directMermaidClassic.assetPath)

        val directMermaidEsm = resolveSandboxRequest(
            profile = SandboxProfile.HTML_REPORT,
            method = "GET",
            url = "https://unpkg.com/mermaid@11/dist/mermaid.esm.min.mjs",
            isForMainFrame = false,
            mainDocumentHtml = "",
        ) as SandboxRequestDecision.ServeInlineScript
        assertEquals("text/javascript", directMermaidEsm.mimeType)
        assertEquals("https://report.invalid", directMermaidEsm.responseHeaders["Access-Control-Allow-Origin"])
    }

    // -------------------------------------------------------------------------
    // 3. Unlisted external URLs, file://, content://, non-GET -> 403 DenyForbidden
    // -------------------------------------------------------------------------

    @Test
    fun unlistedExternalUrlsDangerousSchemesTraversalAndNonGetMethodsAreDenied() {
        val blockedUrls = listOf(
            "https://evil.example.com/exfil?secret=1",
            "https://cdn.jsdelivr.net/npm/axios/dist/axios.min.js",
            "https://cdn.tailwindcss.com.evil.com/index.js",
            "https://evil.com/mermaid.min.js",
            "https://user:pass@cdn.tailwindcss.com/",
            "https://cdn.tailwindcss.com:8443/",
            "http://cdn.tailwindcss.com/",
            "file:///etc/passwd",
            "file:///android_asset/architecture-reader/mermaid.min.js",
            "content://com.lumi.agentpocket.provider/db",
            "javascript:alert(1)",
            "data:text/html,<script>alert(1)</script>",
            "https://report.invalid/__assets/..%2freader.js",
            "https://report.invalid/__assets/../reader.js",
            "https://report.invalid/unknown",
        )
        for (url in blockedUrls) {
            if (!url.startsWith("http://cdn.tailwindcss.com")) {
                assertNull("Expected classifySupportedCdnUrl null for $url", classifySupportedCdnUrl(url))
            }
            val res = resolveSandboxRequest(
                profile = SandboxProfile.HTML_REPORT,
                method = "GET",
                url = url,
                isForMainFrame = false,
                mainDocumentHtml = "<html></html>",
            )
            assertTrue("Expected DenyForbidden for $url, got $res", res is SandboxRequestDecision.DenyForbidden)
        }

        // Subframe attempt to load /report must be denied
        val subframeReport = resolveSandboxRequest(
            profile = SandboxProfile.HTML_REPORT,
            method = "GET",
            url = REPORT_MAIN_URL,
            isForMainFrame = false,
            mainDocumentHtml = "<html></html>",
        )
        assertTrue(subframeReport is SandboxRequestDecision.DenyForbidden)

        // Non-GET HTTP methods must be denied even for main document and valid assets
        for (method in listOf("POST", "PUT", "DELETE", "PATCH", "HEAD", "")) {
            val mainRes = resolveSandboxRequest(
                profile = SandboxProfile.HTML_REPORT,
                method = method,
                url = REPORT_MAIN_URL,
                isForMainFrame = true,
                mainDocumentHtml = "<html></html>",
            )
            assertTrue("Expected DenyForbidden for method=$method", mainRes is SandboxRequestDecision.DenyForbidden)
            val assetRes = resolveSandboxRequest(
                profile = SandboxProfile.HTML_REPORT,
                method = method,
                url = REPORT_TAILWIND_ASSET_URL,
                isForMainFrame = false,
                mainDocumentHtml = "",
            )
            assertTrue("Expected DenyForbidden for asset method=$method", assetRes is SandboxRequestDecision.DenyForbidden)
        }

        // Navigation policy: allow only in-page fragment jumps; delegate https externally; block everything else
        assertEquals(
            SandboxNavigationDecision.AllowInPageFragment,
            resolveSandboxNavigation(SandboxProfile.HTML_REPORT, "$REPORT_MAIN_URL#candidate-2", isForMainFrame = true),
        )
        assertEquals(
            SandboxNavigationDecision.DelegateExternalHttps("https://example.org/docs/arch"),
            resolveSandboxNavigation(SandboxProfile.HTML_REPORT, "https://example.org/docs/arch", isForMainFrame = true),
        )
        assertEquals(
            SandboxNavigationDecision.Block,
            resolveSandboxNavigation(SandboxProfile.HTML_REPORT, "http://example.org/insecure", isForMainFrame = true),
        )
        assertEquals(
            SandboxNavigationDecision.Block,
            resolveSandboxNavigation(SandboxProfile.HTML_REPORT, "file:///etc/hosts", isForMainFrame = true),
        )
        assertEquals(
            SandboxNavigationDecision.Block,
            resolveSandboxNavigation(SandboxProfile.HTML_REPORT, "javascript:alert(1)", isForMainFrame = true),
        )
        assertEquals(
            SandboxNavigationDecision.Block,
            resolveSandboxNavigation(SandboxProfile.HTML_REPORT, "https://report.invalid/other", isForMainFrame = true),
        )
        assertEquals(
            SandboxNavigationDecision.Block,
            resolveSandboxNavigation(SandboxProfile.HTML_REPORT, "https://example.org/docs", isForMainFrame = false),
        )
        assertEquals(
            SandboxNavigationDecision.Block,
            resolveSandboxNavigation(SandboxProfile.ARCHITECTURE_CHAPTER, "https://example.org/docs", isForMainFrame = true),
        )
    }

    // -------------------------------------------------------------------------
    // 4. HTML document parsing, routing, local diff & line-ops-v1 delta + fallback
    // -------------------------------------------------------------------------

    @Test
    fun htmlDocumentRefsRoutingPayloadParsingAndUnsupportedTypeCopyWorkEndToEnd() {
        val msgObj = JSONObject(
            """
            {
              "id": "msg-html-1",
              "role": "assistant",
              "status": "final",
              "text": "请查看 [架构评审报告](pocket-doc://ref/0) 与 [设计文档](docs/plan.md) 及 [本地报告](file:///tmp/architecture-review-2026.html)",
              "documentRefs": [
                { "refIndex": 0, "label": "architecture-review-2026.html", "ext": ".html", "docKind": "html", "rev": "rev-html-1" },
                { "refIndex": 1, "label": "docs/plan.md", "ext": ".md", "docKind": "markdown", "rev": "rev-md-1" }
              ]
            }
            """.trimIndent(),
        )
        val map = PocketModels.buildMapFromMessages("codex:live-html", listOf(msgObj))
        val turn = map.turns.single()
        assertEquals(2, turn.documentRefs.size)
        assertEquals("html", turn.documentRefs[0].docKind)
        assertEquals(".html", turn.documentRefs[0].ext)
        assertEquals("markdown", turn.documentRefs[1].docKind)

        // 4-arg legacy DocumentRef constructor stays backward-compatible
        val legacyRef = PocketModels.DocumentRef(0, "report.html", ".html", "r1")
        assertEquals("", legacyRef.docKind)

        assertEquals("HTML", formatDocumentRefBadge(".html", "html"))
        assertEquals("HTML", formatDocumentRefBadge(".htm", "html"))
        assertEquals("HTML", formatDocumentRefBadge("", "html"))
        assertEquals("MD", formatDocumentRefBadge(".md", "markdown"))

        // Filename & href classification: isMarkdownFileName stays Markdown-only; local doc helpers accept .html/.htm
        assertFalse(isMarkdownFileName("architecture-review-2026.html"))
        assertTrue(isHtmlFileName("architecture-review-2026.html"))
        assertTrue(isHtmlFileName("summary.HTM#top"))
        assertTrue(isLocalMarkdownHref("file:///tmp/architecture-review-2026.html"))
        assertTrue(isLocalMarkdownHref("artifacts/report.htm"))
        assertTrue(isInAppMarkdownHref("artifacts/report.html"))
        assertFalse(isLocalMarkdownHref("https://example.com/report.html"))
        assertFalse(isInAppMarkdownHref("https://example.com/report.html"))

        val extractedRefs = extractMarkdownFileRefs(
            "See [Report](file:///tmp/architecture-review-2026.html) and [Spec](docs/spec.md) and [Web](https://example.com/index.html)",
        )
        assertEquals(2, extractedRefs.size)
        assertEquals("architecture-review-2026.html", extractedRefs[0].fileName)
        assertEquals("spec.md", extractedRefs[1].fileName)

        // Resolve pocket-doc://ref/0 to HTML report request
        val htmlReq = resolveMarkdownDocRequest(
            sessionId = "codex:live-html",
            messageId = turn.id,
            messageText = turn.fullText,
            tappedHref = "pocket-doc://ref/0",
            documentRefs = turn.documentRefs,
            hasServerDocumentRefs = turn.hasServerDocumentRefs,
        )
        assertNotNull(htmlReq)
        assertEquals(0, htmlReq?.refIndex)
        assertEquals("architecture-review-2026.html", htmlReq?.fileName)
        assertEquals("rev-html-1", htmlReq?.rev)

        // Parse gateway response with explicit docKind + ext
        val explicitHtmlJson = JSONObject(
            """
            {
              "document": {
                "title": "Architecture Review",
                "displayPath": "architecture-review-2026.html",
                "docKind": "html",
                "ext": ".html",
                "content": "<!doctype html><html><body><h1>Report</h1></body></html>",
                "truncated": false,
                "rev": "rev-html-1"
              }
            }
            """.trimIndent(),
        )
        val parsedHtml = parseMarkdownDocResponse(explicitHtmlJson, "fallback.html")
        assertNotNull(parsedHtml)
        assertEquals(ReaderDocumentKind.HTML, parsedHtml?.docKind)
        assertTrue(parsedHtml?.isHtml == true)
        assertEquals(".html", parsedHtml?.ext)

        // Backward compat: older gateway omitting docKind falls back to ext / filename
        val compatHtmlJson = JSONObject(
            """
            {
              "document": {
                "title": "Legacy Report",
                "displayPath": "reports/summary.htm",
                "content": "<html><body>Legacy</body></html>"
              }
            }
            """.trimIndent(),
        )
        val parsedCompat = parseMarkdownDocResponse(compatHtmlJson, "summary.htm")
        assertEquals(ReaderDocumentKind.HTML, parsedCompat?.docKind)
        assertTrue(parsedCompat?.isHtml == true)

        // Local diff builder works cleanly on HTML revisions
        val diff = UnifiedDiffBuilder.build(
            oldText = "<html>\n<body>\n<h1>V1</h1>\n</body>\n</html>\n",
            newText = "<html>\n<body>\n<h1>V2</h1>\n<p>Added note</p>\n</body>\n</html>\n",
            fileName = "architecture-review-2026.html",
        )
        assertEquals(2, diff.added)
        assertEquals(1, diff.removed)
        assertTrue(diff.unifiedDiff.contains("+<h1>V2</h1>"))
        assertTrue(diff.unifiedDiff.contains("-<h1>V1</h1>"))

        // Error presentation reflects Markdown & HTML support
        val unsupportedUi = resolveReaderErrorPresentation(
            reason = ReaderUnavailableReason.NOT_FOUND_OR_UNSUPPORTED,
            errorCode = "DOCUMENT_UNSUPPORTED_TYPE",
            detail = "",
            isDiff = false,
        )
        assertTrue(unsupportedUi.title.contains("Markdown"))
        assertTrue(unsupportedUi.title.contains("HTML"))
        assertTrue(unsupportedUi.detail.contains(".html"))
    }

    private class InMemoryHtmlReviewCache : ReviewBodyCache {
        val byKey = ConcurrentHashMap<String, String>()
        val latestByFile = ConcurrentHashMap<String, CachedReviewBody>()

        override fun read(key: String): String? = byKey[key]
        override fun write(key: String, text: String) {
            byKey[key] = text
        }

        override fun writeWithFile(key: String, text: String, fileScope: String, contentId: String) {
            byKey[key] = text
            if (fileScope.isNotEmpty() && contentId.isNotEmpty()) {
                latestByFile[fileScope] = CachedReviewBody(contentId, text)
            }
        }

        override fun latestForFile(fileScope: String): CachedReviewBody? = latestByFile[fileScope]
    }

    @Test
    fun htmlReportDeltaSyncReconstructsAndFallsBackToFullFetchOnShaMismatch() = runBlocking {
        val loader = AuthorizedReviewLoader()
        val cache = InMemoryHtmlReviewCache()
        val gatewayId = "8366302a-0c55-417b-9d22-ad63266f98c1"
        val fileId = "a".repeat(64)
        val eventV1 = "8366302a-0c55-417b-9d22-ad63266f98a1"
        val eventV2 = "8366302a-0c55-417b-9d22-ad63266f98a2"
        val eventV3 = "8366302a-0c55-417b-9d22-ad63266f98a3"
        val contentV1 = "1".repeat(64)
        val contentV2 = "2".repeat(64)
        val contentV3 = "3".repeat(64)

        val sharedSections = (1..30).joinToString("") { "  <section id=\"s$it\"><p>Stable analysis block $it</p></section>\n" }
        val htmlV1 = "<!doctype html>\n<html>\n<body>\n  <h1>Report v1</h1>\n$sharedSections</body>\n</html>\n"
        val htmlV2 = "<!doctype html>\n<html>\n<body>\n  <h1>Report v2</h1>\n$sharedSections</body>\n</html>\n"
        val htmlV3 = "<!doctype html>\n<html>\n<body>\n  <h1>Report v3</h1>\n$sharedSections</body>\n</html>\n"
        val shaV1 = LineDeltaPatcher.sha256Hex(htmlV1)
        val shaV2 = LineDeltaPatcher.sha256Hex(htmlV2)
        val shaV3 = LineDeltaPatcher.sha256Hex(htmlV3)

        // 1. Seed V1 into local review cache
        val resV1 = loader.load("/doc?", "content", null, "auth-html", null, { cache }) { route, _ ->
            val rev = JSONObject()
                .put("eventId", eventV1)
                .put("contentId", contentV1)
                .put("fileId", fileId)
                .put("gatewayId", gatewayId)
                .put("observedAt", 1_000L)
                .put("platform", "antigravity")
            val body = JSONObject()
                .put("docKind", "html")
                .put("ext", ".html")
                .put("contentSha256", shaV1)
                .put("review", rev)
            if (route.contains("review=body")) body.put("content", htmlV1)
            PocketHttp.ConditionalResult(false, "", body)
        }
        val parsedV1 = parseMarkdownDocResponse(resV1.body!!, "report.html")
        assertTrue(parsedV1?.isHtml == true)
        assertEquals(htmlV1, parsedV1?.content)

        // 2. Fetch V2 via line-ops-v1 delta -> zero full download, exact SHA-256 reconstruction
        val v2Routes = CopyOnWriteArrayList<String>()
        val deltaOpsV2 = JSONArray()
            .put(JSONArray().put("eq").put(3))
            .put(JSONArray().put("del").put(1))
            .put(JSONArray().put("ins").put(JSONArray().put("  <h1>Report v2</h1>\n")))
            .put(JSONArray().put("eq").put(32))
        val resV2 = loader.load("/doc?", "content", null, "auth-html", null, { cache }) { route, _ ->
            v2Routes.add(route)
            val rev = JSONObject()
                .put("eventId", eventV2)
                .put("contentId", contentV2)
                .put("fileId", fileId)
                .put("gatewayId", gatewayId)
                .put("observedAt", 2_000L)
                .put("platform", "antigravity")
                .put("previousEventId", eventV1)
                .put("previousContentId", contentV1)
                .put("previousSha256", shaV1)
            val body = JSONObject()
                .put("docKind", "html")
                .put("ext", ".html")
                .put("contentSha256", shaV2)
                .put("review", rev)
            if (route.contains("review=body")) {
                rev.put("transfer", "delta")
                body.put(
                    "delta",
                    JSONObject()
                        .put("format", "line-ops-v1")
                        .put("baseContentId", contentV1)
                        .put("targetSha256", shaV2)
                        .put("ops", deltaOpsV2),
                )
            }
            PocketHttp.ConditionalResult(false, "", body)
        }
        assertEquals(2, v2Routes.size)
        assertTrue(v2Routes[1].contains("baseContentId=$contentV1"))
        val parsedV2 = parseMarkdownDocResponse(resV2.body!!, "report.html")
        assertTrue(parsedV2?.isHtml == true)
        assertEquals(htmlV2, parsedV2?.content)
        assertEquals("delta", parsedV2?.review?.transfer)
        assertTrue((parsedV2?.review?.deltaSavedBytes ?: 0) > 0)

        // 3. Fetch V3 with corrupted delta -> SHA-256 mismatch triggers clean fallback to full body
        val v3BodyRoutes = CopyOnWriteArrayList<String>()
        val resV3 = loader.load("/doc?", "content", null, "auth-html", null, { cache }) { route, _ ->
            val rev = JSONObject()
                .put("eventId", eventV3)
                .put("contentId", contentV3)
                .put("fileId", fileId)
                .put("gatewayId", gatewayId)
                .put("observedAt", 3_000L)
                .put("platform", "antigravity")
                .put("previousEventId", eventV2)
                .put("previousContentId", contentV2)
                .put("previousSha256", shaV2)
            val body = JSONObject()
                .put("docKind", "html")
                .put("ext", ".html")
                .put("contentSha256", shaV3)
                .put("review", rev)
            if (route.contains("review=body")) {
                v3BodyRoutes.add(route)
                if (route.contains("baseContentId=")) {
                    rev.put("transfer", "delta")
                    body.put(
                        "delta",
                        JSONObject()
                            .put("format", "line-ops-v1")
                            .put("baseContentId", contentV2)
                            .put(
                                "ops",
                                JSONArray()
                                    .put(JSONArray().put("eq").put(3))
                                    .put(JSONArray().put("del").put(1))
                                    .put(JSONArray().put("ins").put(JSONArray().put("  <h1>TAMPERED</h1>\n")))
                                    .put(JSONArray().put("eq").put(32)),
                            ),
                    )
                } else {
                    body.put("content", htmlV3)
                }
            }
            PocketHttp.ConditionalResult(false, "", body)
        }
        assertEquals(2, v3BodyRoutes.size)
        assertTrue(v3BodyRoutes[0].contains("baseContentId=$contentV2"))
        assertFalse(v3BodyRoutes[1].contains("baseContentId="))
        val parsedV3 = parseMarkdownDocResponse(resV3.body!!, "report.html")
        assertTrue(parsedV3?.isHtml == true)
        assertEquals(htmlV3, parsedV3?.content)
    }

    // -------------------------------------------------------------------------
    // 5. Render crash / error fallback transitions to SwitchToRaw & Retry
    // -------------------------------------------------------------------------

    @Test
    fun renderCrashAndErrorFallbackTransitionsCleanlyToSwitchToRawAndRetry() {
        val initial = HtmlSandboxViewportState()
        assertEquals(HtmlSandboxRenderPhase.RENDERING, initial.phase)
        assertEquals(0, initial.attempt)

        val failed = reduceHtmlSandboxViewportState(
            current = initial,
            action = HtmlSandboxViewportAction.RenderFailed("render_process_gone"),
        )
        assertEquals(HtmlSandboxRenderPhase.FAILED, failed.state.phase)
        assertEquals("render_process_gone", failed.state.lastFailureReason)
        assertFalse(failed.shouldSwitchToRaw)

        val switchRaw = reduceHtmlSandboxViewportState(
            current = failed.state,
            action = HtmlSandboxViewportAction.SwitchToRaw,
        )
        assertTrue(switchRaw.shouldSwitchToRaw)
        assertEquals(HtmlSandboxRenderPhase.FAILED, switchRaw.state.phase)

        val retried = reduceHtmlSandboxViewportState(
            current = failed.state,
            action = HtmlSandboxViewportAction.Retry,
        )
        assertFalse(retried.shouldSwitchToRaw)
        assertEquals(HtmlSandboxRenderPhase.RENDERING, retried.state.phase)
        assertEquals(1, retried.state.attempt)
        assertEquals("", retried.state.lastFailureReason)

        val failedAgain = reduceHtmlSandboxViewportState(
            current = retried.state,
            action = HtmlSandboxViewportAction.RenderFailed("main_frame_error"),
        )
        val retriedAgain = reduceHtmlSandboxViewportState(
            current = failedAgain.state,
            action = HtmlSandboxViewportAction.Retry,
        )
        assertEquals(2, retriedAgain.state.attempt)
        assertEquals(HtmlSandboxRenderPhase.RENDERING, retriedAgain.state.phase)

        // Verify RGB hex formatting helper used by ReaderHtmlViewport
        assertEquals("#137a5e", composeColorToRgbHex(Color(0xFF137A5E)))
        assertEquals("#0c1218", composeColorToRgbHex(Color(0x800C1218)))
    }

    // -------------------------------------------------------------------------
    // 6. HTML Reader V2 viewport modes, enhancer asset, zoom cycle & blue links
    // -------------------------------------------------------------------------

    @Test
    fun htmlReaderV2MobileGuardrailsDesktopPanoramaEnhancerAndLinkCacheSafety() {
        val reportWithViewport = """
            <!doctype html>
            <html>
            <head>
              <meta name="viewport" content="width=device-width, initial-scale=1" />
              <title>Architecture Review</title>
            </head>
            <body><main><article><p class="font-mono">android-compose/app/.../PocketToUiBridge.kt</p></article></main></body>
            </html>
        """.trimIndent()

        val mobileHtml = prepareHtmlReportDocument(
            rawHtml = reportWithViewport,
            night = false,
            accentHex = "#137a5e",
            surfaceBgHex = "#ffffff",
            inkPrimaryHex = "#0f172a",
            viewportMode = HtmlReportViewportMode.MOBILE_FIT,
        )
        assertTrue(mobileHtml.contains("""data-pocket-viewport="mobile""""))
        assertTrue(mobileHtml.contains("""id="pocket-mobile-guardrails""""))
        assertTrue(mobileHtml.contains("overflow-x:clip!important"))
        assertTrue(mobileHtml.contains("overflow-wrap:anywhere!important"))
        assertTrue(mobileHtml.contains(REPORT_ENHANCER_ASSET_URL))
        assertEquals(
            "Pre-existing viewport meta must be replaced rather than duplicated",
            1,
            Regex("""<meta\b[^>]*name\s*=\s*["']viewport["']""", RegexOption.IGNORE_CASE).findAll(mobileHtml).count(),
        )

        val desktopHtml = prepareHtmlReportDocument(
            rawHtml = reportWithViewport,
            night = false,
            accentHex = "#137a5e",
            surfaceBgHex = "#ffffff",
            inkPrimaryHex = "#0f172a",
            viewportMode = HtmlReportViewportMode.DESKTOP_PANORAMA,
        )
        assertTrue(desktopHtml.contains("""data-pocket-viewport="desktop""""))
        assertTrue(desktopHtml.contains("width=1024"))
        assertFalse("Desktop panorama mode must not inject mobile CSS overrides", desktopHtml.contains("""id="pocket-mobile-guardrails""""))
        assertTrue(desktopHtml.contains(REPORT_ENHANCER_ASSET_URL))

        val enhancerDecision = resolveSandboxRequest(
            profile = SandboxProfile.HTML_REPORT,
            method = "GET",
            url = REPORT_ENHANCER_ASSET_URL,
            isForMainFrame = false,
            mainDocumentHtml = "",
        ) as SandboxRequestDecision.ServeLocalAsset
        assertEquals(ASSET_REPORT_ENHANCER_JS, enhancerDecision.assetPath)
        assertEquals("text/javascript", enhancerDecision.mimeType)

        // Font zoom step cycle
        assertEquals(115, nextHtmlReportTextZoom(100))
        assertEquals(130, nextHtmlReportTextZoom(115))
        assertEquals(85, nextHtmlReportTextZoom(130))
        assertEquals(100, nextHtmlReportTextZoom(85))

        // Crisp blue link color & cross-message annotated-string cache bypass for links
        val sampleInk = Color(0xFF102026)
        assertEquals(POCKET_LINK_BLUE_DAY, resolveMarkdownLinkColor(nightMode = false, onAccentSurface = false, ink = sampleInk))
        assertEquals(POCKET_LINK_BLUE_NIGHT, resolveMarkdownLinkColor(nightMode = true, onAccentSurface = false, ink = sampleInk))
        assertEquals(sampleInk, resolveMarkdownLinkColor(nightMode = false, onAccentSurface = true, ink = sampleInk))

        assertTrue(isMarkdownAnnotatedCacheable("普通中文段落，包含 **加粗** 和 `inlineCode` 但不含链接。"))
        assertFalse(isMarkdownAnnotatedCacheable("已纳入 [mobile-html-report-preview.md](pocket-doc://ref/2)"))
        assertFalse(isMarkdownAnnotatedCacheable("访问 https://example.com 查看详情"))
        assertFalse(isMarkdownAnnotatedCacheable("回读 [architecture-review-20261210-1720.html](pocket-doc://ref/6) 通过"))

        // Real Chinese bullet line with pocket-doc links parses cleanly into INLINE_LINK AST nodes
        val chineseBullet = "- **规格与文档同步**：已纳入 [mobile-html-report-preview.md](pocket-doc://ref/2)，并对齐 [architecture-review-20261210-1720.html](pocket-doc://ref/6)。"
        val astState = parseChatMarkdown(chineseBullet, isStreaming = false)
        val destinations = mutableListOf<String>()
        fun collectLinks(node: ASTNode) {
            if (node.type == MarkdownElementTypes.LINK_DESTINATION) {
                destinations.add(node.getTextInNode(chineseBullet).toString())
            }
            for (child in node.children) collectLinks(child)
        }
        collectLinks(astState.node)
        assertEquals(listOf("pocket-doc://ref/2", "pocket-doc://ref/6"), destinations)
    }

    // -------------------------------------------------------------------------
    // 7. ISS-450: HTML embedded local media & companion text assets in sandbox
    // -------------------------------------------------------------------------

    @Test
    fun htmlDocumentEmbeddedMediaAndCompanionAssetsFollowStrictAllowlistAndLightboxPolicy() {
        assertEquals("p03_specimen_noon.png", normalizeSandboxDocumentAssetKey("/P03_Specimen_Noon.png"))
        assertEquals("shots/shot 1.png", normalizeSandboxDocumentAssetKey("./shots/Shot%201.png?v=2#top"))
        assertEquals("花瓣.png", normalizeSandboxDocumentAssetKey("/%E8%8A%B1%E7%93%A3.png"))
        assertNull(normalizeSandboxDocumentAssetKey("../secret.png"))
        assertNull(normalizeSandboxDocumentAssetKey("/sub/..%2fsecret.png"))
        assertNull(normalizeSandboxDocumentAssetKey("/%2e%2e/secret.png"))
        assertNull(normalizeSandboxDocumentAssetKey("/sub\\secret.png"))
        assertNull(normalizeSandboxDocumentAssetKey("/report"))
        assertNull(normalizeSandboxDocumentAssetKey("/__assets/tailwind-browser.min.js"))

        val allowedAssets = setOf("p03_specimen_noon.png", "shots/shot 1.png", "styles/theme.css")
        val allowedMedia = setOf("p03_specimen_noon.png", "shots/shot 1.png")

        val imgDecision = resolveSandboxRequest(
            profile = SandboxProfile.HTML_REPORT,
            method = "GET",
            url = "https://report.invalid/P03_Specimen_Noon.png",
            isForMainFrame = false,
            mainDocumentHtml = "",
            allowedDocumentAssets = allowedAssets,
        )
        assertEquals(
            SandboxRequestDecision.ServeDocumentAsset(
                assetKey = "p03_specimen_noon.png",
                responseHeaders = DOCUMENT_ASSET_HEADERS,
            ),
            imgDecision,
        )

        val encodedSpaceDecision = resolveSandboxRequest(
            profile = SandboxProfile.HTML_REPORT,
            method = "GET",
            url = "https://report.invalid/shots/Shot%201.png",
            isForMainFrame = false,
            mainDocumentHtml = "",
            allowedDocumentAssets = allowedAssets,
        )
        assertEquals(
            SandboxRequestDecision.ServeDocumentAsset(
                assetKey = "shots/shot 1.png",
                responseHeaders = DOCUMENT_ASSET_HEADERS,
            ),
            encodedSpaceDecision,
        )

        // Main-frame loads, unlisted files, traversal and non-GET requests stay denied
        assertTrue(
            resolveSandboxRequest(
                profile = SandboxProfile.HTML_REPORT,
                method = "GET",
                url = "https://report.invalid/P03_Specimen_Noon.png",
                isForMainFrame = true,
                mainDocumentHtml = "",
                allowedDocumentAssets = allowedAssets,
            ) is SandboxRequestDecision.DenyForbidden,
        )
        assertTrue(
            resolveSandboxRequest(
                profile = SandboxProfile.HTML_REPORT,
                method = "GET",
                url = "https://report.invalid/unlisted.png",
                isForMainFrame = false,
                mainDocumentHtml = "",
                allowedDocumentAssets = allowedAssets,
            ) is SandboxRequestDecision.DenyForbidden,
        )
        assertTrue(
            resolveSandboxRequest(
                profile = SandboxProfile.HTML_REPORT,
                method = "GET",
                url = "https://report.invalid/shots/..%2fsecret.png",
                isForMainFrame = false,
                mainDocumentHtml = "",
                allowedDocumentAssets = allowedAssets,
            ) is SandboxRequestDecision.DenyForbidden,
        )
        assertTrue(
            resolveSandboxRequest(
                profile = SandboxProfile.HTML_REPORT,
                method = "POST",
                url = "https://report.invalid/P03_Specimen_Noon.png",
                isForMainFrame = false,
                mainDocumentHtml = "",
                allowedDocumentAssets = allowedAssets,
            ) is SandboxRequestDecision.DenyForbidden,
        )

        // Navigation: allowlisted image href opens native lightbox; unlisted same-origin stays blocked
        assertEquals(
            SandboxNavigationDecision.OpenDocumentAsset("p03_specimen_noon.png"),
            resolveSandboxNavigation(
                profile = SandboxProfile.HTML_REPORT,
                targetUrl = "https://report.invalid/P03_Specimen_Noon.png",
                isForMainFrame = true,
                allowedDocumentMedia = allowedMedia,
            ),
        )
        assertEquals(
            SandboxNavigationDecision.OpenDocumentAsset("shots/shot 1.png"),
            resolveSandboxNavigation(
                profile = SandboxProfile.HTML_REPORT,
                targetUrl = "https://report.invalid/shots/Shot%201.png",
                isForMainFrame = true,
                allowedDocumentMedia = allowedMedia,
            ),
        )
        assertEquals(
            SandboxNavigationDecision.Block,
            resolveSandboxNavigation(
                profile = SandboxProfile.HTML_REPORT,
                targetUrl = "https://report.invalid/styles/theme.css",
                isForMainFrame = true,
                allowedDocumentMedia = allowedMedia,
            ),
        )

        // Payload parser keeps safe companion assets and strips traversal / disallowed MIME
        val payloadJson = JSONObject(
            """
            {
              "document": {
                "title": "index.html",
                "displayPath": "preview/index.html",
                "docKind": "html",
                "ext": ".html",
                "content": "<html><body><img src='P03_Specimen_Noon.png'></body></html>",
                "embeddedAssets": [
                  { "target": "styles/theme.css", "mime": "text/css", "content": "body{color:#fff}" },
                  { "target": "icons/badge.svg", "mime": "image/svg+xml", "content": "<svg/>" },
                  { "target": "../escape.css", "mime": "text/css", "content": "bad" },
                  { "target": "evil.html", "mime": "text/html", "content": "<script>1</script>" }
                ]
              }
            }
            """.trimIndent(),
        )
        val parsed = parseMarkdownDocResponse(payloadJson, "index.html")
        assertNotNull(parsed)
        assertEquals(setOf("styles/theme.css", "icons/badge.svg"), parsed?.embeddedAssets?.keys)
        assertEquals("text/css", parsed?.embeddedAssets?.get("styles/theme.css")?.mime)

        // Magic byte MIME sniffing for streamed cached media files
        assertEquals("image/webp", detectCachedMediaMimeType("RIFF1234WEBP".toByteArray(), "a.png"))
        assertEquals("image/png", detectCachedMediaMimeType(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A), "a.bin"))
        assertEquals("image/jpeg", detectCachedMediaMimeType(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()), "a.bin"))
        assertEquals("video/mp4", detectCachedMediaMimeType(byteArrayOf(0, 0, 0, 24, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte()), "clip.mp4"))
    }

    // -------------------------------------------------------------------------
    // 8. ISS-468: Virtual document base URL, parent-relative & dynamic HTML media
    // -------------------------------------------------------------------------

    @Test
    fun virtualDocumentBaseUrlResolvesParentRelativeAndDynamicMediaWithoutClampingOrEscape() = runBlocking {
        val mainUrl = buildHtmlReportMainUrl(".evidence/coordination/VisualT4/review.html")
        assertTrue(mainUrl.startsWith("https://report.invalid/__doc/"))
        assertTrue(mainUrl.endsWith("/.evidence/coordination/VisualT4/review.html"))
        assertEquals(REPORT_MAIN_URL, buildHtmlReportMainUrl(""))
        assertEquals(REPORT_MAIN_URL, buildHtmlReportMainUrl("../escape/review.html"))

        // CJK / space filenames encode cleanly and serve main document
        val cjkMainUrl = buildHtmlReportMainUrl("设计/对比 1.html")
        assertTrue(cjkMainUrl.contains("%E8%AE%BE%E8%AE%A1"))
        assertTrue(
            resolveSandboxRequest(
                profile = SandboxProfile.HTML_REPORT,
                method = "GET",
                url = cjkMainUrl,
                isForMainFrame = true,
                mainDocumentHtml = "<html>cjk</html>",
                mainDocumentUrl = cjkMainUrl,
            ) is SandboxRequestDecision.ServeMainDocument,
        )

        // Simulate Chromium RFC 3986 resolution of `../../../.worktrees/.../EntryHall.png` against virtual mainUrl
        val resolvedDynamicUrl = java.net.URI(mainUrl)
            .resolve("../../../.worktrees/worker-b/art/walk/EntryHall.png")
            .toString()
        val dynamicDecision = resolveSandboxRequest(
            profile = SandboxProfile.HTML_REPORT,
            method = "GET",
            url = resolvedDynamicUrl,
            isForMainFrame = false,
            mainDocumentHtml = "",
            allowedDocumentAssets = emptySet(),
            mainDocumentUrl = mainUrl,
            allowDynamicDocumentMedia = true,
        ) as SandboxRequestDecision.ServeDocumentAsset
        assertEquals("../../../.worktrees/worker-b/art/walk/entryhall.png", dynamicDecision.assetKey)
        assertEquals("../../../.worktrees/worker-b/art/walk/EntryHall.png", dynamicDecision.relativeTarget)

        // Same-directory relative image resolves cleanly without `../`
        val siblingUrl = java.net.URI(mainUrl).resolve("P03_Specimen_Noon.png").toString()
        val siblingDecision = resolveSandboxRequest(
            profile = SandboxProfile.HTML_REPORT,
            method = "GET",
            url = siblingUrl,
            isForMainFrame = false,
            mainDocumentHtml = "",
            allowedDocumentAssets = setOf("p03_specimen_noon.png"),
            mainDocumentUrl = mainUrl,
            allowDynamicDocumentMedia = false,
        ) as SandboxRequestDecision.ServeDocumentAsset
        assertEquals("p03_specimen_noon.png", siblingDecision.assetKey)
        assertEquals("P03_Specimen_Noon.png", siblingDecision.relativeTarget)

        // Excessive parent traversal climbs above `/__doc/` -> denied
        val escapedUrl = java.net.URI(mainUrl)
            .resolve("../../../../../../../../../../../../../../etc/secret.png")
            .toString()
        assertFalse(escapedUrl.contains("/__doc/"))
        assertTrue(
            resolveSandboxRequest(
                profile = SandboxProfile.HTML_REPORT,
                method = "GET",
                url = escapedUrl,
                isForMainFrame = false,
                mainDocumentHtml = "",
                mainDocumentUrl = mainUrl,
                allowDynamicDocumentMedia = true,
            ) is SandboxRequestDecision.DenyForbidden,
        )

        // Dynamic mode strictly rejects non-media extensions & encoded traversal
        for (blockedRel in listOf("../../../README.md", "../../../wharf-credits.html", "theme.css", "__pocket_inline/a.webp")) {
            val u = java.net.URI(mainUrl).resolve(blockedRel).toString()
            assertTrue(
                "Expected DenyForbidden for dynamic non-media $blockedRel",
                resolveSandboxRequest(
                    profile = SandboxProfile.HTML_REPORT,
                    method = "GET",
                    url = u,
                    isForMainFrame = false,
                    mainDocumentHtml = "",
                    mainDocumentUrl = mainUrl,
                    allowDynamicDocumentMedia = true,
                ) is SandboxRequestDecision.DenyForbidden,
            )
        }

        // In-page fragment & dynamic image navigation (`打开原图 ↗`) work on virtual mainUrl
        assertEquals(
            SandboxNavigationDecision.AllowInPageFragment,
            resolveSandboxNavigation(
                profile = SandboxProfile.HTML_REPORT,
                targetUrl = "$mainUrl#tavern",
                isForMainFrame = true,
                mainDocumentUrl = mainUrl,
                allowDynamicDocumentMedia = true,
            ),
        )
        assertEquals(
            SandboxNavigationDecision.OpenDocumentAsset(
                assetKey = "../../../.worktrees/worker-b/art/walk/entryhall.png",
                relativeTarget = "../../../.worktrees/worker-b/art/walk/EntryHall.png",
            ),
            resolveSandboxNavigation(
                profile = SandboxProfile.HTML_REPORT,
                targetUrl = resolvedDynamicUrl,
                isForMainFrame = true,
                mainDocumentUrl = mainUrl,
                allowDynamicDocumentMedia = true,
            ),
        )

        // Mobile guardrails keep responsive img/main/article overrides inside @layer base without destructive !important
        assertTrue(HTML_MOBILE_GUARDRAILS_CSS.contains("@layer base{img,svg,canvas,video{max-width:100%;height:auto;}}"))
        assertFalse(HTML_MOBILE_GUARDRAILS_CSS.contains("main{padding:14px"))
        assertFalse(HTML_MOBILE_GUARDRAILS_CSS.contains("article{padding:14px"))
        assertFalse(HTML_MOBILE_GUARDRAILS_CSS.contains("img,svg,canvas,video{max-width:100%!important"))

        // DocumentDynamicMediaResolver coalesces concurrent requests & refreshes on demand
        var fetchCount = 0
        var nowMs = 1_000L
        val resolver = DocumentDynamicMediaResolver(
            fetchRef = { target ->
                fetchCount++
                PocketModels.RichMediaRef(
                    0, 1, "image", target, "media-id-$fetchCount-000000", "rev-$fetchCount",
                    "2099-01-01T00:00:00Z", 10_000L, 1.5f, "", true,
                )
            },
            clock = { nowMs },
        )
        val first = resolver.resolve("../../../.worktrees/worker-b/art/walk/EntryHall.png")
        val cached = resolver.resolve("../../../.worktrees/worker-b/art/walk/entryhall.png")
        assertEquals(1, fetchCount)
        assertEquals(first?.mediaId, cached?.mediaId)
        assertEquals(1, resolver.snapshotGallery().size)
        val refreshed = resolver.resolve("../../../.worktrees/worker-b/art/walk/EntryHall.png", forceRefresh = true)
        assertEquals(2, fetchCount)
        assertEquals("media-id-2-000000", refreshed?.mediaId)
    }

    @Test
    fun htmlSandboxStripsMetaCspAndResolvesSiblingHtmlPageNavigation() {
        val albumHtml = """
            <!doctype html>
            <html lang="zh-CN">
            <head>
              <meta charset="utf-8">
              <meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover">
              <meta http-equiv="Content-Security-Policy" content="default-src 'none'; img-src 'self' file:; style-src 'unsafe-inline'; script-src 'unsafe-inline'">
              <title>夜渡</title>
            </head>
            <body><main><a href="moon.html">月径对照</a></main></body>
            </html>
        """.trimIndent()

        val prepared = prepareHtmlReportDocument(
            rawHtml = albumHtml,
            night = true,
            accentHex = "#188668",
            surfaceBgHex = "#101010",
            inkPrimaryHex = "#eaf2f6",
        )
        assertFalse("Embedded meta CSP must be stripped so HTTP HTML_REPORT_CSP is authoritative", prepared.contains("Content-Security-Policy"))
        assertTrue(prepared.contains("""<a href="moon.html">月径对照</a>"""))

        val mainUrl = buildHtmlReportMainUrl(".evidence/Span/PrintStreet/Authoring/Night/Album/Pilot01/index.html")
        val moonUrl = java.net.URI(mainUrl).resolve("moon.html").toString()
        assertEquals(
            SandboxNavigationDecision.OpenDocumentPage(assetKey = "moon.html", relativeTarget = "moon.html"),
            resolveSandboxNavigation(
                profile = SandboxProfile.HTML_REPORT,
                targetUrl = moonUrl,
                isForMainFrame = true,
                mainDocumentUrl = mainUrl,
                allowDynamicDocumentMedia = true,
                allowDocumentPageNavigation = true,
            ),
        )
        assertEquals(
            SandboxNavigationDecision.Block,
            resolveSandboxNavigation(
                profile = SandboxProfile.HTML_REPORT,
                targetUrl = moonUrl,
                isForMainFrame = true,
                mainDocumentUrl = mainUrl,
                allowDocumentPageNavigation = false,
            ),
        )
        assertEquals(
            SandboxNavigationDecision.Block,
            resolveSandboxNavigation(
                profile = SandboxProfile.HTML_REPORT,
                targetUrl = mainUrl,
                isForMainFrame = true,
                mainDocumentUrl = mainUrl,
                allowDocumentPageNavigation = true,
            ),
        )
        assertEquals(
            SandboxNavigationDecision.Block,
            resolveSandboxNavigation(
                profile = SandboxProfile.HTML_REPORT,
                targetUrl = java.net.URI(mainUrl).resolve("notes.md").toString(),
                isForMainFrame = true,
                mainDocumentUrl = mainUrl,
                allowDocumentPageNavigation = true,
            ),
        )

        assertEquals("moon.html", combineHtmlSubPath("", "moon.html"))
        assertEquals("sub/b.html", combineHtmlSubPath("sub/a.html", "b.html"))
        assertEquals("index.html", combineHtmlSubPath("sub/a.html", "../index.html"))
        assertEquals("../Other/index.html", combineHtmlSubPath("", "../Other/index.html"))
        assertNull(combineHtmlSubPath("", "notes.md"))

        val req = ReaderSheetRequest.MessageMarkdownDoc(
            sessionId = "codex:s1",
            messageId = "msg-1",
            refIndex = 0,
            fileName = "moon.html",
            rev = "abc12345",
            subPath = "moon.html",
        )
        assertTrue(buildMarkdownDocPath(req).contains("subPath=moon.html"))
        assertTrue(buildDocumentMediaPath(req, "frames/moon-1-1.png").contains("subPath=moon.html"))
    }

    @Test
    fun parseLocalByteRangeAndBoundedStreamSupport206Clamping416AndNoStore() {
        assertEquals("no-store", DOCUMENT_ASSET_HEADERS["Cache-Control"])
        assertEquals(LocalByteRangeResult.None, parseLocalByteRange(null, 100L))
        assertEquals(LocalByteRangeResult.None, parseLocalByteRange("", 100L))
        assertEquals(LocalByteRangeResult.Satisfiable(0L, 15L), parseLocalByteRange("bytes=0-15", 100L))
        assertEquals(LocalByteRangeResult.Satisfiable(90L, 99L), parseLocalByteRange("bytes=90-", 100L))
        assertEquals(LocalByteRangeResult.Satisfiable(92L, 99L), parseLocalByteRange("bytes=-8", 100L))
        assertEquals(LocalByteRangeResult.Satisfiable(0L, 99L), parseLocalByteRange("bytes=-999", 100L))
        assertEquals(LocalByteRangeResult.Satisfiable(80L, 99L), parseLocalByteRange("bytes=80-9999", 100L))

        assertEquals(LocalByteRangeResult.Unsatisfiable, parseLocalByteRange("bytes=100-120", 100L))
        assertEquals(LocalByteRangeResult.Unsatisfiable, parseLocalByteRange("bytes=50-40", 100L))
        assertEquals(LocalByteRangeResult.Unsatisfiable, parseLocalByteRange("bytes=-0", 100L))
        assertEquals(LocalByteRangeResult.Unsatisfiable, parseLocalByteRange("bytes=0-1,2-3", 100L))
        assertEquals(LocalByteRangeResult.Unsatisfiable, parseLocalByteRange("items=0-10", 100L))

        val tmp = java.nio.file.Files.createTempFile("local-range-", ".bin").toFile()
        try {
            tmp.writeBytes((0 until 64).map { it.toByte() }.toByteArray())
            val slice = BoundedRandomAccessInputStream(tmp, start = 10L, length = 12L).use { it.readBytes() }
            assertEquals(12, slice.size)
            assertEquals(10.toByte(), slice.first())
            assertEquals(21.toByte(), slice.last())
        } finally {
            tmp.delete()
        }
    }

    @Test
    fun injectLazyLoadingForOffscreenImagesSkipsScriptStyleTemplateAndPreservesExplicitLoading() {
        val raw = """
            <!doctype html>
            <html>
            <head>
              <style>.x::after { content: "<img src='fake.png'>"; }</style>
            </head>
            <body>
              <!-- <img src="comment.png"> -->
              <img src="cover1.webp" alt="1">
              <img src="cover2.webp" alt="2">
              <img src="card3.webp" alt="3">
              <img src="card4.webp" loading="eager" alt="4">
              <img src="card5.webp" />
              <template><img src="tpl.webp"></template>
              <script>const html = '<img src="js.webp">';</script>
            </body>
            </html>
        """.trimIndent()
        val out = injectLazyLoadingForOffscreenImages(raw, eagerCount = 2)
        assertTrue(out.contains("""<img src="cover1.webp" alt="1">"""))
        assertTrue(out.contains("""<img src="cover2.webp" alt="2">"""))
        assertTrue(out.contains("""<img src="card3.webp" alt="3" loading="lazy">"""))
        assertTrue(out.contains("""<img src="card4.webp" loading="eager" alt="4">"""))
        assertTrue(out.contains("""<img src="card5.webp"  loading="lazy"/>""") || out.contains("""<img src="card5.webp" loading="lazy"/>"""))
        assertTrue(out.contains("""<template><img src="tpl.webp"></template>"""))
        assertTrue(out.contains("""const html = '<img src="js.webp">';"""))
        assertTrue(out.contains("""<!-- <img src="comment.png"> -->"""))
    }
}
