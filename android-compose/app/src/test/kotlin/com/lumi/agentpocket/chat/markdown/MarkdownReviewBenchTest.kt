package com.lumi.agentpocket

import kotlinx.coroutines.runBlocking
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

class MarkdownReviewBenchTest {

    // -------------------------------------------------------------------------
    // 1. pocket-doc://ref/<n> inline link parsing & safety
    // -------------------------------------------------------------------------

    @Test
    fun pocketDocRefLinkResolvesToExactServerDocumentRefAndRejectsInvalidOrMissingRefs() {
        val serverRefs = listOf(
            PocketModels.DocumentRef(0, "docs/architecture.md", ".md", "rev-arch-1"),
            PocketModels.DocumentRef(2, "plans/p3b3-review.md", ".md", "rev-plan-2"),
        )
        val messageText = "请先审阅 [architecture.md](pocket-doc://ref/0) 和 [p3b3-review.md](pocket-doc://ref/2)。"

        assertEquals(0, parsePocketDocRefIndex("pocket-doc://ref/0"))
        assertEquals(2, parsePocketDocRefIndex("POCKET-DOC://REF/2"))
        assertEquals(12, parsePocketDocRefIndex("<pocket-doc://ref/12>"))
        assertNull(parsePocketDocRefIndex("pocket-doc://ref/-1"))
        assertNull(parsePocketDocRefIndex("pocket-doc://ref/abc"))
        assertNull(parsePocketDocRefIndex("pocket-doc://other/0"))
        assertNull(parsePocketDocRefIndex("https://example.com/ref/0"))
        assertNull(parsePocketDocRefIndex("javascript:alert(1)"))

        assertTrue(isInAppMarkdownHref("pocket-doc://ref/0"))
        assertTrue(isInAppMarkdownHref("pocket-doc://ref/999"))
        assertTrue(isInAppMarkdownHref("pocket-doc://evil/0"))
        assertFalse(isInAppMarkdownHref("https://example.com/plan.md"))
        assertFalse(isInAppMarkdownHref("javascript:alert(1)"))

        val req2 = resolveMarkdownDocRequest(
            sessionId = "codex:live-9",
            messageId = "msg-99",
            messageText = messageText,
            tappedHref = "pocket-doc://ref/2",
            documentRefs = serverRefs,
            hasServerDocumentRefs = true
        )
        assertNotNull(req2)
        assertEquals("codex:live-9", req2?.sessionId)
        assertEquals("msg-99", req2?.messageId)
        assertEquals(2, req2?.refIndex)
        assertEquals("p3b3-review.md", req2?.fileName)
        assertEquals("plans/p3b3-review.md", req2?.fallbackPath)
        assertEquals("rev-plan-2", req2?.rev)

        // Non-matching refIndex MUST return null (never silently fall back to refIndex = 0)
        assertNull(
            resolveMarkdownDocRequest(
                sessionId = "codex:live-9",
                messageId = "msg-99",
                messageText = messageText,
                tappedHref = "pocket-doc://ref/1",
                documentRefs = serverRefs,
                hasServerDocumentRefs = true
            )
        )
        // Disallowed or malformed schemes MUST return null
        assertNull(
            resolveMarkdownDocRequest(
                sessionId = "codex:live-9",
                messageId = "msg-99",
                messageText = messageText,
                tappedHref = "pocket-doc://evil/0",
                documentRefs = serverRefs,
                hasServerDocumentRefs = true
            )
        )
        assertNull(
            resolveMarkdownDocRequest(
                sessionId = "codex:live-9",
                messageId = "msg-99",
                messageText = messageText,
                tappedHref = "javascript:alert(1)",
                documentRefs = serverRefs,
                hasServerDocumentRefs = true
            )
        )

        // Markdown syntax detector treats rewritten pocket-doc links as Markdown AST
        assertTrue(hasMarkdownSyntax(messageText))
        val docChipReq = buildMarkdownDocRequestFromRef("codex:live-9", "msg-99", serverRefs[0])
        assertEquals(0, docChipReq.refIndex)
        assertEquals("architecture.md", docChipReq.fileName)
        assertEquals("rev-arch-1", docChipReq.rev)
        assertEquals("MD", formatDocumentRefBadge(".md"))
        assertEquals("MD", formatDocumentRefBadge("markdown"))
    }

    // -------------------------------------------------------------------------
    // 2. LineDeltaPatcher byte-for-byte round-trip & integrity checks
    // -------------------------------------------------------------------------

    @Test
    fun lineDeltaPatcherRoundTripsLfCrlfMissingTrailingNewlineAndCjk() {
        // Known NIST/standard SHA-256 test vector to guarantee exact single-pass UTF-8 SHA-256
        assertEquals(
            "5891b5b522d5df086d0ff0b110fbd9d21bb4fc7163af34d08286a2e846f6be03",
            LineDeltaPatcher.sha256Hex("hello\n")
        )

        // Case A: LF + CJK + insertions & deletions
        val baseLf = "# 架构方案\n第一段说明\n旧实现细节\n结尾行\n"
        val targetLf = "# 架构方案\n第一段说明\n新实现细节 A\n新实现细节 B\n结尾行\n"
        val opsLf = JSONArray()
            .put(JSONArray().put("eq").put(2))
            .put(JSONArray().put("del").put(1))
            .put(JSONArray().put("ins").put(JSONArray().put("新实现细节 A\n").put("新实现细节 B\n")))
            .put(JSONArray().put("eq").put(1))
        val patchedLf = LineDeltaPatcher.apply(baseLf, opsLf, LineDeltaPatcher.sha256Hex(targetLf))
        assertEquals(targetLf, patchedLf)

        // Case B: CRLF exact preservation
        val baseCrlf = "line1\r\nline2\r\nline3\r\n"
        val targetCrlf = "line1\r\nline2-edited\r\nline3\r\nline4\r\n"
        val opsCrlf = JSONArray()
            .put(JSONArray().put("eq").put(1))
            .put(JSONArray().put("del").put(1))
            .put(JSONArray().put("ins").put(JSONArray().put("line2-edited\r\n")))
            .put(JSONArray().put("eq").put(1))
            .put(JSONArray().put("ins").put(JSONArray().put("line4\r\n")))
        val patchedCrlf = LineDeltaPatcher.apply(baseCrlf, opsCrlf, LineDeltaPatcher.sha256Hex(targetCrlf))
        assertEquals(targetCrlf, patchedCrlf)

        // Case C: Missing trailing newline preserved accurately
        val baseNoEol = "alpha\nbeta"
        val targetNoEol = "alpha\ngamma"
        val opsNoEol = JSONArray()
            .put(JSONArray().put("eq").put(1))
            .put(JSONArray().put("del").put(1))
            .put(JSONArray().put("ins").put(JSONArray().put("gamma")))
        assertEquals(listOf("alpha\n", "beta"), LineDeltaPatcher.splitLinesPreservingEndings(baseNoEol))
        assertEquals(baseNoEol, LineDeltaPatcher.splitLinesPreservingEndings(baseNoEol).joinToString(""))
        val patchedNoEol = LineDeltaPatcher.apply(baseNoEol, opsNoEol, LineDeltaPatcher.sha256Hex(targetNoEol))
        assertEquals(targetNoEol, patchedNoEol)

        // Case D: Empty base -> inserted content
        val targetFromEmpty = "hello\nworld"
        val opsFromEmpty = JSONArray()
            .put(JSONArray().put("ins").put(JSONArray().put("hello\n").put("world")))
        assertEquals(
            targetFromEmpty,
            LineDeltaPatcher.apply("", opsFromEmpty, LineDeltaPatcher.sha256Hex(targetFromEmpty))
        )
    }

    @Test
    fun lineDeltaPatcherReturnsNullOnShaMismatchOrMalformedOps() {
        val base = "a\nb\nc\n"
        val target = "a\nB\nc\n"
        val validOps = JSONArray()
            .put(JSONArray().put("eq").put(1))
            .put(JSONArray().put("del").put(1))
            .put(JSONArray().put("ins").put(JSONArray().put("B\n")))
            .put(JSONArray().put("eq").put(1))

        // Wrong SHA-256 -> null
        val wrongSha = "0".repeat(64)
        assertNull(LineDeltaPatcher.apply(base, validOps, wrongSha))

        // Unconsumed trailing line -> null
        val shortOps = JSONArray().put(JSONArray().put("eq").put(2))
        assertNull(LineDeltaPatcher.apply(base, shortOps, LineDeltaPatcher.sha256Hex("a\nb\n")))

        // Out-of-bounds eq count -> null
        val overflowOps = JSONArray().put(JSONArray().put("eq").put(9))
        assertNull(LineDeltaPatcher.apply(base, overflowOps, LineDeltaPatcher.sha256Hex(base)))

        // Unknown op name -> null
        val badOp = JSONArray().put(JSONArray().put("replace").put(1))
        assertNull(LineDeltaPatcher.apply(base, badOp, LineDeltaPatcher.sha256Hex(target)))

        // Negative del count -> null
        val negOp = JSONArray().put(JSONArray().put("del").put(-1))
        assertNull(LineDeltaPatcher.apply(base, negOp, LineDeltaPatcher.sha256Hex(target)))
    }

    // -------------------------------------------------------------------------
    // 3. AuthorizedReviewLoader delta transport + automatic fallback to full fetch
    // -------------------------------------------------------------------------

    private class InMemoryReviewBodyCache : ReviewBodyCache {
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
    fun authorizedReviewLoaderReconstructsDeltaFromCachedBaseWithoutFullDownload() = runBlocking {
        val loader = AuthorizedReviewLoader()
        val cache = InMemoryReviewBodyCache()
        val gatewayId = "8366302a-0c55-417b-9d22-ad63266f98c1"
        val fileId = "f".repeat(64)
        val eventV1 = "8366302a-0c55-417b-9d22-ad63266f9811"
        val eventV2 = "8366302a-0c55-417b-9d22-ad63266f9822"
        val contentIdV1 = "1".repeat(64)
        val contentIdV2 = "2".repeat(64)

        val textV1 = "# Plan\n" + (1..40).joinToString("") { "Paragraph line $it stays unchanged.\n" }
        val textV2 = "# Plan\n" +
            (1..20).joinToString("") { "Paragraph line $it stays unchanged.\n" } +
            "Paragraph line 21 UPDATED.\n" +
            (22..40).joinToString("") { "Paragraph line $it stays unchanged.\n" }
        val shaV1 = LineDeltaPatcher.sha256Hex(textV1)
        val shaV2 = LineDeltaPatcher.sha256Hex(textV2)

        // Seed v1 into local cache via normal initial fetch
        val routes = CopyOnWriteArrayList<String>()
        val resV1 = loader.load("/doc?", "content", null, "auth-1", null, { cache }) { route, _ ->
            routes.add(route)
            val rev = JSONObject()
                .put("eventId", eventV1)
                .put("contentId", contentIdV1)
                .put("fileId", fileId)
                .put("gatewayId", gatewayId)
                .put("observedAt", 1_000L)
                .put("platform", "codex")
            val payload = JSONObject().put("contentSha256", shaV1).put("review", rev)
            if (route.contains("review=body")) payload.put("content", textV1)
            PocketHttp.ConditionalResult(false, "", payload)
        }
        assertEquals(textV1, resV1.body?.getString("content"))

        // Now request v2 -> loader detects cached v1 and sends &baseContentId=contentIdV1
        routes.clear()
        val deltaOps = JSONArray()
            .put(JSONArray().put("eq").put(21))
            .put(JSONArray().put("del").put(1))
            .put(JSONArray().put("ins").put(JSONArray().put("Paragraph line 21 UPDATED.\n")))
            .put(JSONArray().put("eq").put(19))

        val resV2 = loader.load("/doc?", "content", null, "auth-1", null, { cache }) { route, _ ->
            routes.add(route)
            val rev = JSONObject()
                .put("eventId", eventV2)
                .put("contentId", contentIdV2)
                .put("fileId", fileId)
                .put("gatewayId", gatewayId)
                .put("observedAt", 2_000L)
                .put("platform", "codex")
                .put("previousEventId", eventV1)
                .put("previousContentId", contentIdV1)
                .put("previousSha256", shaV1)
            val payload = JSONObject().put("contentSha256", shaV2).put("review", rev)
            if (route.contains("review=body")) {
                assertTrue("Expected baseContentId query param, got $route", route.contains("baseContentId=$contentIdV1"))
                rev.put("transfer", "delta")
                payload.put(
                    "delta",
                    JSONObject()
                        .put("format", "line-ops-v1")
                        .put("baseContentId", contentIdV1)
                        .put("ops", deltaOps)
                )
            }
            PocketHttp.ConditionalResult(false, "", payload)
        }

        assertEquals(2, routes.size) // 1 meta + 1 delta body (zero fallback full fetch)
        assertEquals(textV2, resV2.body?.getString("content"))
        val parsedVersion = ReaderVersion.from(resV2.body?.optJSONObject("review"))
        assertNotNull(parsedVersion)
        assertEquals("delta", parsedVersion?.transfer)
        assertTrue((parsedVersion?.deltaSavedBytes ?: 0) > 0)
        assertEquals(eventV1, parsedVersion?.previousEvent)
        assertEquals(contentIdV1, parsedVersion?.previousContent)

        // Verify v2 full text was cached locally so subsequent load hits 0 body transfers!
        routes.clear()
        val resV2Again = loader.load("/doc?", "content", null, "auth-1", null, { cache }) { route, _ ->
            routes.add(route)
            val rev = JSONObject()
                .put("eventId", eventV2)
                .put("contentId", contentIdV2)
                .put("fileId", fileId)
                .put("gatewayId", gatewayId)
                .put("observedAt", 2_000L)
                .put("platform", "codex")
            PocketHttp.ConditionalResult(false, "", JSONObject().put("contentSha256", shaV2).put("review", rev))
        }
        assertEquals(1, routes.size) // meta only!
        assertEquals(textV2, resV2Again.body?.getString("content"))
    }

    @Test
    fun authorizedReviewLoaderFallsBackToFullFetchWhenDeltaIsCorrupted() = runBlocking {
        val loader = AuthorizedReviewLoader()
        val cache = InMemoryReviewBodyCache()
        val gatewayId = "8366302a-0c55-417b-9d22-ad63266f98c1"
        val fileId = "e".repeat(64)
        val eventV2 = "8366302a-0c55-417b-9d22-ad63266f9833"
        val contentIdV1 = "3".repeat(64)
        val contentIdV2 = "4".repeat(64)

        val textV1 = "line 1\nline 2\n"
        val textV2 = "line 1\nline 2 changed\n"
        val shaV2 = LineDeltaPatcher.sha256Hex(textV2)

        // Seed v1 via latestForFile (without previousContentId in meta)
        val fileScope = privateReaderHash(gatewayId, "auth-1", "content", fileId)
        val keyV1 = privateReaderHash(gatewayId, "auth-1", "content", contentIdV1)
        cache.writeWithFile(keyV1, textV1, fileScope, contentIdV1)

        val requestedBodyRoutes = CopyOnWriteArrayList<String>()
        val res = loader.load("/doc?", "content", null, "auth-1", null, { cache }) { route, _ ->
            val rev = JSONObject()
                .put("eventId", eventV2)
                .put("contentId", contentIdV2)
                .put("fileId", fileId)
                .put("gatewayId", gatewayId)
                .put("observedAt", 3_000L)
                .put("platform", "codex")
            val payload = JSONObject().put("contentSha256", shaV2).put("review", rev)
            if (route.contains("review=body")) {
                requestedBodyRoutes.add(route)
                if (route.contains("baseContentId=")) {
                    // Corrupted delta -> wrong content fails SHA-256 verification
                    rev.put("transfer", "delta")
                    payload.put(
                        "delta",
                        JSONObject()
                            .put("format", "line-ops-v1")
                            .put("ops", JSONArray().put(JSONArray().put("eq").put(1)).put(JSONArray().put("del").put(1)).put(JSONArray().put("ins").put(JSONArray().put("CORRUPTED\n"))))
                    )
                } else {
                    // Fallback full body
                    payload.put("content", textV2)
                }
            }
            PocketHttp.ConditionalResult(false, "", payload)
        }

        assertEquals(2, requestedBodyRoutes.size)
        assertTrue(requestedBodyRoutes[0].contains("baseContentId=$contentIdV1"))
        assertFalse(requestedBodyRoutes[1].contains("baseContentId="))
        assertEquals(textV2, res.body?.getString("content"))
    }

    // -------------------------------------------------------------------------
    // 4. UnifiedDiffBuilder & MarkdownOutline extraction
    // -------------------------------------------------------------------------

    @Test
    fun unifiedDiffBuilderComputesAccurateSingleAndMultiHunkDiffs() {
        // Identical -> empty diff
        val same = UnifiedDiffBuilder.build("a\nb\n", "a\r\nb\r\n", "plan.md")
        assertEquals("", same.unifiedDiff)
        assertEquals(0, same.added)
        assertEquals(0, same.removed)

        // Multi-hunk distant edits with 3 context lines
        val oldLines = (1..20).map { "line $it" }.toMutableList()
        val newLines = oldLines.toMutableList()
        newLines[1] = "line 2 edited"
        newLines.add(2, "line 2.5 inserted")
        newLines.removeAt(18) // removes original line 18

        val result = UnifiedDiffBuilder.build(
            oldText = oldLines.joinToString("\n"),
            newText = newLines.joinToString("\n"),
            fileName = "plan.md",
            contextLines = 3
        )
        assertEquals(2, result.added)
        assertEquals(2, result.removed)

        val parsed = parseUnifiedDiff(result.unifiedDiff)
        val hunks = parsed.filter { it.kind == DiffLineKind.HUNK_HEADER }
        assertEquals(2, hunks.size)
        assertTrue(parsed.any { it.kind == DiffLineKind.REMOVED && it.text == "line 2" })
        assertTrue(parsed.any { it.kind == DiffLineKind.ADDED && it.text == "line 2 edited" })
        assertTrue(parsed.any { it.kind == DiffLineKind.ADDED && it.text == "line 2.5 inserted" })
        assertTrue(parsed.any { it.kind == DiffLineKind.REMOVED && it.text == "line 18" })

        val prepared = prepareDiffDocument(
            FileDiffPayload(
                fileName = "plan.md",
                op = "update",
                added = result.added,
                removed = result.removed,
                unifiedDiff = result.unifiedDiff
            )
        )
        assertTrue(prepared.lines.isNotEmpty())
    }

    @Test
    fun markdownOutlineExtractorSkipsFencedCodeBlocksAndMapsChunkIndices() {
        val md = """
            # Overview

            Intro paragraph.

            ```bash
            # Not a heading inside backtick fence
            ## Still inside fence
            echo "ok"
            ```

            ## Architecture Design

            Details with [Link](https://example.com).

            ~~~markdown
            ### Not a heading inside tilde fence
            ~~~

            ### Delta Transport ###

            Final notes.

            #### Level 4 Ignored
            #NoSpaceIgnored
        """.trimIndent()

        val headings = extractMarkdownHeadings(md)
        assertEquals(3, headings.size)
        assertEquals(1 to "Overview", headings[0].level to headings[0].title)
        assertEquals(0, headings[0].lineIndex)
        assertEquals(2 to "Architecture Design", headings[1].level to headings[1].title)
        assertEquals(3 to "Delta Transport", headings[2].level to headings[2].title)

        val (chunks, mapped) = splitMarkdownChunksWithOutline(md)
        assertEquals(3, mapped.size)
        assertTrue("Expected heading-aligned chunks", chunks.size >= 3)
        assertTrue(chunks[mapped[0].chunkIndex].startsWith("# Overview"))
        assertTrue(chunks[mapped[1].chunkIndex].startsWith("## Architecture Design"))
        assertTrue(chunks[mapped[2].chunkIndex].startsWith("### Delta Transport"))
    }

    @Test
    fun reviewFeedbackFormattingAndDiffBaseTargetResolutionWorkCleanly() {
        assertEquals(
            "【文档审阅 · 通过】plan.md：已审阅通过，请按此方案继续推进。",
            formatReviewApprovalMessage("docs/plans/plan.md")
        )
        assertEquals(
            "【文档审阅 · 修改意见】plan.md（架构设计）：请补充降级路径",
            formatReviewCommentMessage("docs/plans/plan.md", "架构设计", "  请补充降级路径 ")
        )
        assertEquals(
            "【文档审阅 · 修改意见】plan.md：整体可读性很好",
            formatReviewCommentMessage("plan.md", null, "整体可读性很好")
        )

        val current = ReaderVersion(
            event = "8366302a-0c55-417b-9d22-ad63266f9822",
            content = "2".repeat(64),
            file = "f".repeat(64),
            gateway = "8366302a-0c55-417b-9d22-ad63266f98c1",
            seenAt = 2_000L,
            platform = "codex",
            changedAt = null,
            previousEvent = "8366302a-0c55-417b-9d22-ad63266f9811",
            previousContent = "1".repeat(64),
            previousSha256 = "a".repeat(64)
        )
        val bookmarkTarget = resolveMarkdownDiffBaseTarget(current, "8366302a-0c55-417b-9d22-ad63266f9800")
        assertNotNull(bookmarkTarget)
        assertTrue(bookmarkTarget!!.isReviewedBookmark)
        assertEquals("8366302a-0c55-417b-9d22-ad63266f9800", bookmarkTarget.eventId)

        // When bookmark == current event, fall back to previousEvent / previousContent
        val prevTarget = resolveMarkdownDiffBaseTarget(current, current.event)
        assertNotNull(prevTarget)
        assertFalse(prevTarget!!.isReviewedBookmark)
        assertEquals(current.previousEvent, prevTarget.eventId)
        assertEquals(current.previousContent, prevTarget.contentId)
    }
}
