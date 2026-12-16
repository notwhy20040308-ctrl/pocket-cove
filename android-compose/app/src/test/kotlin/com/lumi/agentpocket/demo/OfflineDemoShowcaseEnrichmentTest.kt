package com.lumi.agentpocket

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Behavior-contract tests for v0.1.12-v0.1.13 Offline Demo Showcase enrichments:
 * 1. Markdown GitHub Alerts + carousel blocks resolving strictly to bundled offline asset images
 * 2. Offline sandboxed `.html` report preview routing (`docKind == ReaderDocumentKind.HTML`)
 * 3. Bilingual pack archived hosts, archived sessions, and read-only archived history messages
 */
class OfflineDemoShowcaseEnrichmentTest {

    @Test
    fun offlineDemoAssetUriResolverAcceptsOnlyBundledOfflineDemoImages() {
        assertEquals(
            "offline-demo/media/liquid-glass-optics.png",
            resolveOfflineDemoAssetPath("file:///android_asset/offline-demo/media/liquid-glass-optics.png"),
        )
        assertEquals(
            "offline-demo/media/perf-frame-time.png",
            resolveOfflineDemoAssetPath("<file:///android_asset/offline-demo/media/perf-frame-time.png> \"Benchmark\""),
        )
        assertEquals(
            "offline-demo/media/architecture-pipeline.png",
            resolveOfflineDemoAssetPath("FILE:///ANDROID_ASSET/offline-demo/media/architecture-pipeline.png?v=1"),
        )

        // Strictly reject traversal, arbitrary local paths, other asset dirs, non-images, and remote URLs
        assertNull(resolveOfflineDemoAssetPath("file:///android_asset/offline-demo/../architecture-reader/reader.html"))
        assertNull(resolveOfflineDemoAssetPath("file:///android_asset/offline-demo/media/../../secret.png"))
        assertNull(resolveOfflineDemoAssetPath("file:///android_asset/offline-demo/pack-en.json"))
        assertNull(resolveOfflineDemoAssetPath("file:///android_asset/other-dir/pic.png"))
        assertNull(resolveOfflineDemoAssetPath("file:///sdcard/DCIM/photo.png"))
        assertNull(resolveOfflineDemoAssetPath("file:///C:/Users/Admin/photo.png"))
        assertNull(resolveOfflineDemoAssetPath("file:///android_asset/offline-demo/media/a%2e%2e/b.png"))
        assertNull(resolveOfflineDemoAssetPath("https://example.com/offline-demo/media/pic.png"))
        assertNull(resolveOfflineDemoAssetPath("relative/pic.png"))
    }

    @Test
    fun bothLocalePacksExposeGithubAlertsAndCarouselResolvingToBundledAssets() {
        val assetRoot = listOf(
            File("src/main/assets"),
            File("app/src/main/assets"),
            File("android-compose/app/src/main/assets"),
        ).firstOrNull { it.isDirectory }
        assertNotNull("Expected Android assets root directory", assetRoot)

        for (isZh in listOf(false, true)) {
            val lang = if (isZh) "ZH" else "EN"

            // 1. Check chat message showcase in Dual-Skin session
            val agyMessages = OfflineDemoPackRepository.messages(WorkbenchFixtures.DEMO_AGY_SESSION_ID, isZh = isZh)
            val showcaseText = agyMessages.firstOrNull { it.optString("id") == "demo-agy-m4" }?.optString("text").orEmpty()
            assertTrue("Expected showcase message in $lang", showcaseText.isNotBlank())

            val quoteBlocks = splitMarkdownIntoRenderBlocks(showcaseText)
                .filter { it.kind == MarkdownBlockKind.BLOCK_QUOTE || it.markdown.contains("[!") }
            val parsedAlertKinds = showcaseText
                .split("\n\n")
                .mapNotNull { parseMarkdownAlertQuote(it)?.kind }
                .toSet()
            assertTrue("Expected NOTE alert in chat message ($lang)", MarkdownAlertKind.NOTE in parsedAlertKinds)
            assertTrue("Expected TIP alert in chat message ($lang)", MarkdownAlertKind.TIP in parsedAlertKinds)
            assertTrue("Expected WARNING alert in chat message ($lang)", MarkdownAlertKind.WARNING in parsedAlertKinds)
            assertTrue("Expected block splitter to retain alert blocks ($lang)", quoteBlocks.isNotEmpty())

            val carouselBlocks = splitMarkdownIntoRenderBlocks(showcaseText)
                .filter { it.kind == MarkdownBlockKind.CODE_FENCE }
                .map { extractCodeBlockFromFenceMarkdown(it.markdown) }
                .filter { it.language.equals("carousel", ignoreCase = true) }
            assertEquals("Expected 1 carousel block in showcase chat message ($lang)", 1, carouselBlocks.size)

            val slides = splitMarkdownCarouselSlides(carouselBlocks.single().code)
            assertTrue("Expected >= 3 carousel slides in chat message ($lang)", slides.size >= 3)
            val assets = extractOfflineDemoCarouselAssets(slides)
            assertEquals("Expected 3 distinct bundled offline asset images in carousel ($lang)", 3, assets.size)
            for (entry in assets) {
                assertTrue("Expected fetchable RichMediaRef for ${entry.assetPath}", entry.ref.isFetchableImage())
                assertTrue(
                    "Bundled asset missing on disk: ${entry.assetPath}",
                    File(assetRoot, entry.assetPath).isFile,
                )
            }

            // 2. Check rich Markdown document ref (`DESIGN_NOTES.md`) also includes Alerts + carousel
            val designDoc = OfflineDemoPackRepository.markdownDoc(
                ReaderSheetRequest.MessageMarkdownDoc(
                    sessionId = WorkbenchFixtures.DEMO_AGY_SESSION_ID,
                    messageId = "demo-agy-m4",
                    refIndex = 1,
                    fileName = "DESIGN_NOTES.md",
                    fallbackPath = "docs/DESIGN_NOTES.md",
                ),
                isZh = isZh,
            )
            assertFalse("DESIGN_NOTES.md must resolve as Markdown, not HTML ($lang)", designDoc.isHtml)
            val docAlertKinds = designDoc.content
                .split("\n\n")
                .mapNotNull { parseMarkdownAlertQuote(it)?.kind }
                .toSet()
            assertTrue("Expected NOTE/TIP/WARNING alerts in DESIGN_NOTES.md ($lang)", docAlertKinds.containsAll(listOf(MarkdownAlertKind.NOTE, MarkdownAlertKind.TIP, MarkdownAlertKind.WARNING)))
            val docCarousel = splitMarkdownIntoRenderBlocks(designDoc.content)
                .filter { it.kind == MarkdownBlockKind.CODE_FENCE }
                .map { extractCodeBlockFromFenceMarkdown(it.markdown) }
                .firstOrNull { it.language.equals("carousel", ignoreCase = true) }
            assertNotNull("Expected carousel block in DESIGN_NOTES.md ($lang)", docCarousel)
            assertEquals(3, extractOfflineDemoCarouselAssets(splitMarkdownCarouselSlides(docCarousel!!.code)).size)
        }
    }

    @Test
    fun bothLocalePacksResolveOfflineHtmlReportsAsHtmlDocumentKindForSandboxedViewer() {
        val expectedReports = listOf(
            WorkbenchFixtures.DEMO_AGY_SESSION_ID to "liquid-glass-optics-report.html",
            WorkbenchFixtures.DEMO_READER_SESSION_ID to "v0.1.13-bench-report.html",
        )
        for (isZh in listOf(false, true)) {
            val lang = if (isZh) "ZH" else "EN"
            for ((sessionId, reportFileName) in expectedReports) {
                val messages = OfflineDemoPackRepository.messages(sessionId, isZh = isZh)
                val mapData = PocketModels.buildMapFromMessages(sessionId, messages)
                val htmlRef = mapData.turns
                    .flatMap { it.documentRefs }
                    .firstOrNull { it.label == reportFileName }
                assertNotNull("Expected clickable HTML documentRef '$reportFileName' in $sessionId ($lang)", htmlRef)
                assertEquals("HTML", formatDocumentRefBadge(htmlRef!!.ext, htmlRef.docKind))

                val request = buildMarkdownDocRequestFromRef(sessionId, "demo-html-msg", htmlRef)
                val payload = OfflineDemoPackRepository.markdownDoc(request, isZh = isZh)
                assertEquals(ReaderDocumentKind.HTML, payload.docKind)
                assertTrue("Expected payload.isHtml == true for $reportFileName ($lang)", payload.isHtml)
                assertEquals("html", payload.ext.lowercase())
                assertTrue("Expected inline SVG chart in $reportFileName ($lang)", payload.content.contains("<svg"))
                assertFalse(
                    "Offline HTML report must not reference external CDN URLs ($reportFileName/$lang)",
                    Regex("""(?:src|href)\s*=\s*["']https?://""", RegexOption.IGNORE_CASE).containsMatchIn(payload.content),
                )

                val prepared = prepareHtmlReportDocument(
                    rawHtml = payload.content,
                    night = true,
                    accentHex = "#2dd4bf",
                    surfaceBgHex = "#0f172a",
                    inkPrimaryHex = "#e2e8f0",
                )
                assertTrue(prepared.contains("""data-pocket-theme="dark""""))
                assertTrue(prepared.contains("<svg"))
            }
        }
    }

    @Test
    fun bothLocalePacksPopulateMultiHostArchivedSessionsWithReadOnlyHistory() {
        for (isZh in listOf(false, true)) {
            val lang = if (isZh) "ZH" else "EN"
            val hosts = OfflineDemoPackRepository.archivedHosts(isZh = isZh)
            assertEquals("Expected 2 mock PCs in archivedHosts ($lang)", 2, hosts.size)
            assertEquals(2, hosts.map { it.hostId }.toSet().size)
            assertEquals(2, hosts.map { it.gatewayId }.toSet().size)

            val archived = OfflineDemoPackRepository.archivedSessions(isZh = isZh)
            assertTrue("Expected >= 3 archived sessions ($lang)", archived.size >= 3)
            assertEquals(setOf("codex", "antigravity"), archived.map { it.projection.agent }.toSet())
            assertEquals(hosts.map { it.hostId }.toSet(), archived.map { it.hostId }.toSet())

            archived.forEach { entry ->
                assertTrue(WorkbenchFixtures.isOfflineDemoSessionId(entry.item.id))
                assertTrue("Archived entry must be marked archived ($lang)", entry.projection.archived)
                assertFalse("Archived entry must be read-only ($lang)", entry.projection.writable)
                assertTrue("Archived entry must advertise unarchive ($lang)", "unarchive" in entry.projection.capabilities)

                val history = OfflineDemoPackRepository.messages(entry.item.id, isZh = isZh)
                assertTrue(
                    "Expected >= 2 read-only history messages for ${entry.item.id} ($lang)",
                    history.size >= 2,
                )
            }
        }
    }
}
