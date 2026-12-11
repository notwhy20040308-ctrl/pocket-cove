package com.lumi.agentpocket

import androidx.compose.ui.graphics.Color
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import com.lumi.agentpocket.skin.paper.resolvePaperUiSkinTokens

class FileAndDiffReaderTest {

    @Test
    fun parseUnifiedDiffTracksMultiHunkOldAndNewLineNumbers() {
        val raw = """
            --- a/src/Sample.kt
            +++ b/src/Sample.kt
            @@ -10,4 +10,5 @@ fun alpha() {
             val keepA = 1
            -val oldLine = 2
            +val newLineA = 2
            +val newLineB = 3
             val keepB = 4
            @@ -40,3 +41,2 @@ fun beta() {
             val start = true
            -val removed = false
             val end = true
        """.trimIndent()

        val lines = parseUnifiedDiff(raw)
        assertEquals(DiffLineKind.META, lines[0].kind)
        assertEquals(DiffLineKind.META, lines[1].kind)

        // First hunk
        assertEquals(DiffLineKind.HUNK_HEADER, lines[2].kind)
        assertNull(lines[2].oldLine)
        assertNull(lines[2].newLine)

        assertEquals(ParsedDiffLine(DiffLineKind.CONTEXT, 10, 10, "val keepA = 1"), lines[3])
        assertEquals(ParsedDiffLine(DiffLineKind.REMOVED, 11, null, "val oldLine = 2"), lines[4])
        assertEquals(ParsedDiffLine(DiffLineKind.ADDED, null, 11, "val newLineA = 2"), lines[5])
        assertEquals(ParsedDiffLine(DiffLineKind.ADDED, null, 12, "val newLineB = 3"), lines[6])
        assertEquals(ParsedDiffLine(DiffLineKind.CONTEXT, 12, 13, "val keepB = 4"), lines[7])

        // Second hunk
        assertEquals(DiffLineKind.HUNK_HEADER, lines[8].kind)
        assertEquals(ParsedDiffLine(DiffLineKind.CONTEXT, 40, 41, "val start = true"), lines[9])
        assertEquals(ParsedDiffLine(DiffLineKind.REMOVED, 41, null, "val removed = false"), lines[10])
        assertEquals(ParsedDiffLine(DiffLineKind.CONTEXT, 42, 42, "val end = true"), lines[11])
    }

    @Test
    fun parseUnifiedDiffHandlesAddOnlyDeleteOnlyAndEmptyInput() {
        assertTrue(parseUnifiedDiff("").isEmpty())
        assertTrue(parseUnifiedDiff("   \n\r\n  ").isEmpty())

        val addOnly = """
            --- /dev/null
            +++ b/NewFile.kt
            @@ -0,0 +1,3 @@
            +line 1
            +line 2
            +line 3
        """.trimIndent()
        val addedLines = parseUnifiedDiff(addOnly).filter { it.kind == DiffLineKind.ADDED }
        assertEquals(3, addedLines.size)
        assertEquals(listOf(null, null, null), addedLines.map { it.oldLine })
        assertEquals(listOf(1, 2, 3), addedLines.map { it.newLine })
        assertEquals(listOf("line 1", "line 2", "line 3"), addedLines.map { it.text })

        val deleteOnly = """
            --- a/OldFile.kt
            +++ /dev/null
            @@ -1,2 +0,0 @@
            -gone 1
            -gone 2
        """.trimIndent()
        val removedLines = parseUnifiedDiff(deleteOnly).filter { it.kind == DiffLineKind.REMOVED }
        assertEquals(2, removedLines.size)
        assertEquals(listOf(1, 2), removedLines.map { it.oldLine })
        assertEquals(listOf(null, null), removedLines.map { it.newLine })
        assertEquals(listOf("gone 1", "gone 2"), removedLines.map { it.text })
    }

    @Test
    fun parseUnifiedDiffPreservesAddedTriplePlusOrRemovedTripleMinusInsideHunk() {
        val raw = """
            @@ -1,2 +1,2 @@
            ---- divider
            ++++ heading
             tail
        """.trimIndent()
        val parsed = parseUnifiedDiff(raw)
        assertEquals(DiffLineKind.REMOVED, parsed[1].kind)
        assertEquals("--- divider", parsed[1].text)
        assertEquals(DiffLineKind.ADDED, parsed[2].kind)
        assertEquals("+++ heading", parsed[2].text)
        assertEquals(DiffLineKind.CONTEXT, parsed[3].kind)
    }

    @Test
    fun extractMarkdownFileRefsMatchesLocalMarkdownAndIgnoresExternalHttpsUrls() {
        val message = """
            Please review [Design Spec](file:///D:/project/docs/design.md#L12-L40),
            also see [notes.markdown](docs/notes.markdown) and
            external [Android Docs](https://developer.android.com/jetpack/compose),
            external [GitHub README](https://github.com/example/repo/blob/main/README.md),
            code link [Main.kt](file:///D:/project/src/Main.kt),
            and image ![preview](file:///D:/project/docs/diagram.md).
        """.trimIndent()

        val refs = extractMarkdownFileRefs(message)
        assertEquals(2, refs.size)

        assertEquals(0, refs[0].index)
        assertEquals("design.md", refs[0].fileName)
        assertEquals("D:/project/docs/design.md", refs[0].normalizedPath)

        assertEquals(1, refs[1].index)
        assertEquals("notes.markdown", refs[1].fileName)
        assertEquals("docs/notes.markdown", refs[1].normalizedPath)

        // External https links return null so external browser handling stays untouched
        assertNull(
            resolveMarkdownDocRequest("sid-1", "msg-1", message, "https://developer.android.com/jetpack/compose")
        )
        assertNull(
            resolveMarkdownDocRequest("sid-1", "msg-1", message, "https://github.com/example/repo/blob/main/README.md")
        )
        assertNull(
            resolveMarkdownDocRequest("sid-1", "msg-1", message, "file:///D:/project/src/Main.kt")
        )

        // Local .md links resolve to the exact MessageMarkdownDoc request with matching refIndex
        val resolved = resolveMarkdownDocRequest(
            sessionId = "sid-1",
            messageId = "msg-1",
            messageText = message,
            tappedHref = "docs/notes.markdown"
        )
        assertNotNull(resolved)
        assertEquals("sid-1", resolved?.sessionId)
        assertEquals("msg-1", resolved?.messageId)
        assertEquals(1, resolved?.refIndex)
        assertEquals("notes.markdown", resolved?.fileName)
    }

    @Test
    fun gatewayParsersAndEtagCacheHandleContractShapes() {
        val activityDiffJson = JSONObject(
            """
            {
              "activity": {
                "diff": {
                  "file": "docs/plan.md",
                  "op": "update",
                  "added": 4,
                  "removed": 1,
                  "content": "@@ -1,1 +1,2 @@\n-old\n+new\n+more",
                  "truncated": true,
                  "isMarkdown": true,
                  "rawMarkdown": "# Plan\n\nUpdated details."
                }
              }
            }
            """.trimIndent()
        )
        val parsedDiff = parseFileDiffResponse(activityDiffJson, "fallback.md", "update")
        assertNotNull(parsedDiff)
        assertEquals("docs/plan.md", parsedDiff?.fileName)
        assertEquals(4, parsedDiff?.added)
        assertEquals(1, parsedDiff?.removed)
        assertTrue(parsedDiff?.truncated == true)
        assertTrue(parsedDiff?.isMarkdown == true)
        assertEquals("# Plan\n\nUpdated details.", parsedDiff?.rawMarkdown)
        assertEquals("unified", parsedDiff?.diffScope)

        val snippetDiffJson = JSONObject(
            """
            {
              "activity": {
                "diff": {
                  "file": "src/Patch.kt",
                  "op": "update",
                  "added": 1,
                  "removed": 1,
                  "diffScope": "snippet",
                  "content": "-old()\n+new()"
                }
              }
            }
            """.trimIndent()
        )
        assertEquals("snippet", parseFileDiffResponse(snippetDiffJson, "fallback.kt", "update")?.diffScope)

        val snapshotDiffJson = JSONObject(
            """
            {
              "activity": {
                "diff": {
                  "file": "src/Written.kt",
                  "op": "add",
                  "diffScope": "snapshot",
                  "content": "package demo\n\nfun run() = Unit"
                }
              }
            }
            """.trimIndent()
        )
        val parsedSnapshot = parseFileDiffResponse(snapshotDiffJson, "fallback.kt", "add")
        assertEquals("snapshot", parsedSnapshot?.diffScope)
        assertEquals(listOf("package demo", "", "fun run() = Unit"), extractSnapshotLines(parsedSnapshot!!.unifiedDiff))
        assertEquals(
            listOf("lineA", "lineB"),
            extractSnapshotLines("--- /dev/null\n+++ b/New.kt\n@@ -0,0 +1,2 @@\n+lineA\n+lineB")
        )

        val docJson = JSONObject(
            """
            {
              "document": {
                "file": "docs/guide.md",
                "content": "# Guide\n\nBody text.",
                "truncated": false,
                "revision": "rev-42",
                "sourceKind": "current_file"
              }
            }
            """.trimIndent()
        )
        val parsedDoc = parseMarkdownDocResponse(docJson, "fallback.md")
        assertNotNull(parsedDoc)
        assertEquals("docs/guide.md", parsedDoc?.fileName)
        assertEquals("# Guide\n\nBody text.", parsedDoc?.content)
        assertEquals("rev-42", parsedDoc?.revision)
        assertEquals("current_file", parsedDoc?.sourceKind)

        // Missing sourceKind defaults safely to current_file
        val legacyDocJson = JSONObject("""{"document":{"file":"docs/old.md","content":"# Legacy"}}""")
        assertEquals("current_file", parseMarkdownDocResponse(legacyDocJson, "fallback.md")?.sourceKind)

        MarkdownDocEtagCache.clear()
        MarkdownDocEtagCache.put("s1", "m1", 0, "etag-1", parsedDoc!!)
        assertEquals("etag-1", MarkdownDocEtagCache.getEtag("s1", "m1", 0))
        assertEquals(parsedDoc, MarkdownDocEtagCache.getPayload("s1", "m1", 0))
        assertNull(MarkdownDocEtagCache.getEtag("s1", "m1", 1))
        MarkdownDocEtagCache.clear()

        // Verify ToolActivityChild parses hasDiff and marks file rows inspectable
        val detailResponse = JSONObject().apply {
            put("sessionId", "s1")
            put(
                "activity",
                JSONObject().apply {
                    put("id", "act-1")
                    put(
                        "children",
                        JSONArray().apply {
                            put(
                                JSONObject().apply {
                                    put("id", "c1")
                                    put("kind", "file")
                                    put("op", "update")
                                    put("target", "Sample.kt")
                                    put("hasDiff", true)
                                    put("state", "returned")
                                }
                            )
                            put(
                                JSONObject().apply {
                                    put("id", "c2")
                                    put("kind", "command")
                                    put("command", "pytest")
                                    put("exitCode", 0)
                                }
                            )
                        }
                    )
                }
            )
        }
        val detail = parseToolActivityDetail(detailResponse, "s1", "act-1")
        assertEquals(2, detail.children.size)
        assertTrue(detail.children[0].hasDiff)
        assertTrue(detail.children[0].isDiffInspectable())
        assertFalse(detail.children[1].isDiffInspectable())

        // ISS-358: Antigravity single-file edit/write tools emit top-level hasDiff=true without children[]
        val agTopLevelDiff = JSONObject().apply {
            put("sessionId", "s1")
            put(
                "activity",
                JSONObject().apply {
                    put("id", "ag-42-0")
                    put("input", "android-compose/app/UnifiedChatScreen.kt")
                    put("output", "已返回")
                    put("state", "returned")
                    put("hasDiff", true)
                }
            )
        }
        val agDetail = parseToolActivityDetail(agTopLevelDiff, "s1", "ag-42-0")
        assertEquals(1, agDetail.children.size)
        assertEquals("0", agDetail.children[0].id)
        assertEquals("android-compose/app/UnifiedChatScreen.kt", agDetail.children[0].target)
        assertTrue(agDetail.children[0].hasDiff)
        assertTrue(agDetail.children[0].isDiffInspectable())
    }

    @Test
    fun offlineDemoFixturesProvideRichDiffAndMarkdownWithZeroPersonalLeaks() {
        val codeReq = ReaderSheetRequest.ToolChildDiff(
            sessionId = "fixture:offline-demo-codex",
            activityId = "demo-codex-act-2",
            childId = "codex-file-1",
            fileName = "AuthTokenRefresher.kt",
            op = "update",
            added = 42,
            removed = 18
        )
        val mdDiffReq = ReaderSheetRequest.ToolChildDiff(
            sessionId = "fixture:offline-demo-agy",
            activityId = "demo-agy-act-2",
            childId = "agy-file-3",
            fileName = "DESIGN_NOTES.md",
            op = "update",
            added = 7,
            removed = 1
        )
        val docReq = ReaderSheetRequest.MessageMarkdownDoc(
            sessionId = "fixture:offline-demo-agy",
            messageId = "msg-demo",
            refIndex = 0,
            fileName = "DESIGN_NOTES.md"
        )

        val codeDiff = buildOfflineDemoFileDiff(codeReq)
        val mdDiff = buildOfflineDemoFileDiff(mdDiffReq)
        val demoDoc = buildOfflineDemoMarkdownDoc(docReq)

        assertTrue(parseUnifiedDiff(codeDiff.unifiedDiff).any { it.kind == DiffLineKind.ADDED })
        assertTrue(parseUnifiedDiff(codeDiff.unifiedDiff).any { it.kind == DiffLineKind.REMOVED })
        assertTrue(mdDiff.isMarkdown)
        assertFalse(mdDiff.rawMarkdown.isNullOrBlank())
        assertTrue(demoDoc.content.contains("# "))
        assertTrue(demoDoc.content.contains("```kotlin"))

        val combined = listOf(
            codeDiff.fileName,
            codeDiff.unifiedDiff,
            mdDiff.unifiedDiff,
            mdDiff.rawMarkdown.orEmpty(),
            demoDoc.content
        ).joinToString("\n")
        val forbiddenTokens = listOf("cyberlife", "C:\\Users", "D:/workspace", "@gmail.com", "Admin")
        forbiddenTokens.forEach { token ->
            assertFalse("Offline demo reader content must not leak '$token'", combined.contains(token, ignoreCase = true))
        }
    }

    @Test
    fun dualSkinReaderTokensAndSourceContractsEnforceZeroPaperGlassProbeAndFrostedSheet() {
        // 1. Runtime Paper 0-GlassProbe trace verification across all (night, palette) pairs
        val hits = mutableListOf<String>()
        val prev = GlassProbe.testTrace
        try {
            GlassProbe.testTrace = GlassTrace { hits.add(it) }
            for (night in listOf(false, true)) {
                for (palette in listOf("mint", "sky", "cream", "night")) {
                    val paperTokens = resolveReaderSheetTokens(paper = true, night = night, palette = palette)
                    val skin = resolvePaperUiSkinTokens(night = night, palette = palette)
                    assertEquals(skin.colors.cardBg, paperTokens.viewportBg)
                    assertEquals(Color.Unspecified, paperTokens.glassSheetContainer)
                    assertEquals(skin.colors.live, paperTokens.addedAccent)
                    assertEquals(skin.colors.danger, paperTokens.removedAccent)
                    assertTrue("Paper addedBg must stay distinct from removedBg", paperTokens.addedBg != paperTokens.removedBg)
                    assertTrue("Paper addedBg must remain opaque over cardBg", paperTokens.addedBg.alpha >= 0.99f)
                    assertTrue("Paper removedBg must remain opaque over cardBg", paperTokens.removedBg.alpha >= 0.99f)
                }
            }
            assertEquals("Paper Journal reader tokens must trigger 0 GlassProbe hits", emptyList<String>(), hits)
        } finally {
            GlassProbe.testTrace = prev
        }

        // 2. Verify Liquid Glass diff tints & delegated frosted sheet container (no opaque wall override)
        val glassNight = resolveReaderSheetTokens(paper = false, night = true, palette = "mint")
        val glassDay = resolveReaderSheetTokens(paper = false, night = false, palette = "mint")
        assertEquals(
            "Liquid Glass reader sheet must delegate backdrop frost to AdaptiveBottomSheet (Color.Unspecified)",
            Color.Unspecified,
            glassNight.glassSheetContainer
        )
        assertEquals(
            "Liquid Glass reader sheet must delegate backdrop frost to AdaptiveBottomSheet (Color.Unspecified)",
            Color.Unspecified,
            glassDay.glassSheetContainer
        )
        val dayDenseSpec = resolveGlassSheetOpticalSpec(GlassSheetPreset.DENSE_READER, night = false, palette = "mint")
        assertTrue("Day DENSE_READER sheet veil must stay translucent so blurred backdrop shows through", dayDenseSpec.veilMidAlpha <= 0.70f)
        val dayLightSpec = resolveGlassSheetOpticalSpec(GlassSheetPreset.LIGHT_ACTION, night = false, palette = "mint")
        assertTrue("Day LIGHT_ACTION sheet veil must stay airy and translucent", dayLightSpec.veilMidAlpha <= 0.60f)
        assertTrue("Glass night addedBg must stay distinct from removedBg", glassNight.addedBg != glassNight.removedBg)
        assertTrue("Glass day addedBg must stay distinct from removedBg", glassDay.addedBg != glassDay.removedBg)
        assertTrue("Glass night addedBg must stay distinct from card viewportBg", glassNight.addedBg != glassNight.viewportBg.copy(alpha = 1f))
        assertTrue("Glass day addedBg must stay distinct from card viewportBg", glassDay.addedBg != glassDay.viewportBg.copy(alpha = 1f))

    }

    @Test
    fun flatGatewayDiffContractIncludeDiffAndServerDocumentRefsWithRevWorkWithoutSilentZeroFallback() {
        // 1. Flat top-level Gateway diff JSON (primary live contract)
        val flatJson = JSONObject(
            """
            {
              "diff": "@@ -1,1 +1,2 @@\n-oldVal\n+newVal\n+extra",
              "path": "src/ui/Theme.kt",
              "op": "update",
              "diffScope": "unified",
              "added": 2,
              "removed": 1,
              "truncated": false,
              "byteLength": 42
            }
            """.trimIndent()
        )
        val flat = parseFileDiffResponse(flatJson, "fallback.kt", "edit")
        assertNotNull(flat)
        assertEquals("src/ui/Theme.kt", flat?.fileName)
        assertEquals("src/ui/Theme.kt", flat?.displayPath)
        assertEquals("update", flat?.op)
        assertEquals(2, flat?.added)
        assertEquals(1, flat?.removed)
        assertEquals(42, flat?.byteLength)
        assertEquals("src/ui", extractParentDirPath(flat!!.displayPath))

        // 2. AG single-file tool requests omit childId -> pass &includeDiff=1; Codex multi-file passes &childId=...
        val agReq = ReaderSheetRequest.ToolChildDiff("antigravity:s1", "act-9", "", "Main.kt", "update", 3, 1)
        val codexReq = ReaderSheetRequest.ToolChildDiff("codex:s1", "act-9", "child-2", "Main.kt", "update", 3, 1)
        val agPath = buildToolChildDiffPath(agReq)
        val codexPath = buildToolChildDiffPath(codexReq)
        assertTrue("AG blank childId must use includeDiff=1, got $agPath", agPath.contains("includeDiff=1") && !agPath.contains("childId="))
        assertTrue("Codex childId must pass childId param, got $codexPath", codexPath.contains("childId=child-2") && !codexPath.contains("includeDiff=1"))

        // 3. Markdown response parses title, displayPath, sourceKind, content, truncated, rev
        val gwDocJson = JSONObject(
            """
            {
              "document": {
                "title": "Design Spec",
                "displayPath": "docs/spec/design.md",
                "sourceKind": "current_file",
                "content": "# Design Spec\n\nDetails.",
                "truncated": false,
                "rev": "sha-abc123"
              }
            }
            """.trimIndent()
        )
        val gwDoc = parseMarkdownDocResponse(gwDocJson, "fallback.md")
        assertNotNull(gwDoc)
        assertEquals("Design Spec", gwDoc?.title)
        assertEquals("docs/spec/design.md", gwDoc?.displayPath)
        assertEquals("sha-abc123", gwDoc?.revision)
        assertEquals("current_file", gwDoc?.sourceKind)

        // 4. Server-projected documentRefs bind exact refIndex + rev and pass &rev=... in path
        val msgObj = JSONObject(
            """
            {
              "id": "msg-42",
              "role": "assistant",
              "status": "final",
              "text": "See [first](docs/alpha.md) and [second](docs/beta.md)",
              "documentRefs": [
                { "refIndex": 0, "label": "docs/alpha.md", "ext": ".md", "rev": "r-alpha-1" },
                { "refIndex": 1, "label": "docs/beta.md", "ext": ".md", "rev": "r-beta-9" }
              ]
            }
            """.trimIndent()
        )
        val map = PocketModels.buildMapFromMessages("codex:live-1", listOf(msgObj))
        val node = map.turns.single()
        assertTrue(node.hasServerDocumentRefs)
        assertEquals(2, node.documentRefs.size)
        assertEquals("r-beta-9", node.documentRefs[1].rev)

        val bound = resolveMarkdownDocRequest(
            sessionId = "codex:live-1",
            messageId = node.id,
            messageText = node.fullText,
            tappedHref = "file:///D:/repo/docs/beta.md",
            documentRefs = node.documentRefs,
            hasServerDocumentRefs = node.hasServerDocumentRefs
        )
        assertNotNull(bound)
        assertEquals(1, bound?.refIndex)
        assertEquals("r-beta-9", bound?.rev)
        val docPath = buildMarkdownDocPath(bound!!)
        assertTrue("Markdown doc path must include &rev=, got $docPath", docPath.contains("refIndex=1") && docPath.contains("rev=r-beta-9"))

        // 5. Unmatched href in live session MUST return null (NEVER silently fall back to refIndex = 0!)
        assertNull(
            resolveMarkdownDocRequest(
                sessionId = "codex:live-1",
                messageId = node.id,
                messageText = node.fullText,
                tappedHref = "docs/unprojected-other.md",
                documentRefs = node.documentRefs,
                hasServerDocumentRefs = node.hasServerDocumentRefs
            )
        )
        assertNull(
            resolveMarkdownDocRequest(
                sessionId = "codex:live-1",
                messageId = node.id,
                messageText = node.fullText,
                tappedHref = "docs/alpha.md",
                documentRefs = emptyList(),
                hasServerDocumentRefs = true
            )
        )

        // 6. Offline fixture: demo continues to resolve seamlessly
        val demoResolved = resolveMarkdownDocRequest(
            sessionId = "fixture:offline-demo-agy",
            messageId = "msg-demo",
            messageText = "Open [notes](docs/DESIGN_NOTES.md)",
            tappedHref = "docs/DESIGN_NOTES.md"
        )
        assertNotNull(demoResolved)
        assertEquals(0, demoResolved?.refIndex)
    }

    @Test
    fun sixtyFourKiBSingleLineDiffAndRawSourceStayBoundedWhileCopyPreservesAllChars() {
        val hugeLine = "x".repeat(65_534)
        val hugeDiff = "@@ -1,0 +1,1 @@\n+$hugeLine"
        val payload = FileDiffPayload(
            fileName = "bundle.min.js",
            op = "update",
            added = 1,
            removed = 0,
            unifiedDiff = hugeDiff
        )
        val preparedDiff = prepareDiffDocument(payload)
        assertTrue(
            "Bounded scroll width must stay strictly <= 1200dp (< 2000dp), was ${preparedDiff.boundedScrollWidthDp}",
            preparedDiff.boundedScrollWidthDp <= READER_MAX_SCROLL_VIEWPORT_DP && preparedDiff.boundedScrollWidthDp < 2000f
        )
        assertTrue("64 KiB line must be segmented into continuation rows", preparedDiff.hasLongSegmentedLines)
        val addedRows = preparedDiff.lines.filter { it.kind == DiffLineKind.ADDED }
        assertTrue("Expected > 200 segmented rows for 65534 chars", addedRows.size > 200)
        assertEquals(1, addedRows.first().newLine)
        assertFalse(addedRows.first().isContinuation)
        assertTrue("Continuation rows must keep line numbers blank", addedRows.drop(1).all { it.newLine == null && it.isContinuation })
        assertTrue("Every segment must stay <= READER_MAX_SEGMENT_CHARS", addedRows.all { it.text.length <= READER_MAX_SEGMENT_CHARS })
        assertEquals(hugeLine, addedRows.joinToString("") { it.text })
        assertEquals("Copyable text must preserve full 65,534-char diff without truncation", hugeDiff, preparedDiff.copyableText)

        // Raw source 64 KiB single line
        val preparedSource = prepareSourceDocument(hugeLine)
        assertTrue(preparedSource.boundedScrollWidthDp <= READER_MAX_SCROLL_VIEWPORT_DP)
        assertEquals(1, preparedSource.lines.first().lineNumber)
        assertTrue(preparedSource.lines.drop(1).all { it.lineNumber == null && it.isContinuation })
        assertEquals(65_534, preparedSource.copyableText.length)
        assertEquals(hugeLine, preparedSource.copyableText)
    }

    @Test
    fun byteCappedReaderCacheIsolatesByGatewayScopeAndEvictsByUtf8ByteBudget() {
        val cache = ReaderPayloadByteCache<String>(maxTotalBytes = 1_000)
        val k1 = cache.buildKey("gw-A", "s1", "m1", "0", "r1")
        val k2 = cache.buildKey("gw-B", "s1", "m1", "0", "r1")
        cache.put(k1, "etag-a", "A".repeat(400), 400)
        cache.put(k2, "etag-b", "B".repeat(400), 400)
        assertEquals("etag-a", cache.getEntry(k1)?.etag)
        assertEquals("etag-b", cache.getEntry(k2)?.etag)
        assertEquals(800, cache.totalBytes())

        // Touch k1 so k2 becomes eldest, then insert k3 (450 B) -> k2 evicted while k1 + k3 stay within 1000 B
        cache.getEntry(k1)
        val k3 = cache.buildKey("gw-A", "s1", "m2", "0", "r2")
        cache.put(k3, "etag-c", "C".repeat(450), 450)
        assertNotNull(cache.getEntry(k1))
        assertNull("Eldest entry should be evicted when byte budget exceeded", cache.getEntry(k2))
        assertNotNull(cache.getEntry(k3))
        assertTrue(cache.totalBytes() <= 1_000)
    }

    @Test
    fun classifyReaderExceptionAndPresentationSurfaceExactGatewayErrorsAndRetry() {
        // 1. DOCUMENT_FILE_MISSING
        val missingErr = PocketHttp.ApiError(
            404,
            JSONObject()
                .put("code", "DOCUMENT_FILE_MISSING")
                .put("message", "File does not exist: D:/workspace/plan.md")
        )
        val missingClass = classifyReaderException(missingErr)
        assertEquals(ReaderUnavailableReason.NOT_FOUND_OR_UNSUPPORTED, missingClass.reason)
        assertEquals("DOCUMENT_FILE_MISSING", missingClass.errorCode)
        assertTrue(missingClass.detail.contains("D:/workspace/plan.md"))
        val missingUi = resolveReaderErrorPresentation(
            reason = missingClass.reason,
            errorCode = missingClass.errorCode,
            detail = missingClass.detail,
            isDiff = false
        )
        assertEquals("文档文件不存在", missingUi.title)
        assertTrue(missingUi.detail.contains("D:/workspace/plan.md"))
        assertTrue("Retry must be offered for DOCUMENT_FILE_MISSING", missingUi.showRetry)

        // 2. DOCUMENT_OUTSIDE_ROOT
        val outsideErr = PocketHttp.ApiError(
            403,
            JSONObject()
                .put("code", "DOCUMENT_OUTSIDE_ROOT")
                .put("message", "Document path is outside gateway allowed roots")
        )
        val outsideClass = classifyReaderException(outsideErr)
        assertEquals(ReaderUnavailableReason.NOT_FOUND_OR_UNSUPPORTED, outsideClass.reason)
        assertEquals("DOCUMENT_OUTSIDE_ROOT", outsideClass.errorCode)
        val outsideUi = resolveReaderErrorPresentation(
            reason = outsideClass.reason,
            errorCode = outsideClass.errorCode,
            detail = outsideClass.detail,
            isDiff = false
        )
        assertEquals("文档目录未对网关开放", outsideUi.title)
        assertEquals("Document path is outside gateway allowed roots", outsideUi.detail)
        assertTrue(outsideUi.showRetry)

        // 3. DOCUMENT_NOT_FOUND (via legacy "error" JSON key)
        val notFoundErr = PocketHttp.ApiError(
            404,
            JSONObject()
                .put("error", "DOCUMENT_NOT_FOUND")
                .put("message", "Ref index 2 not found on message m-9")
        )
        val notFoundClass = classifyReaderException(notFoundErr)
        assertEquals(ReaderUnavailableReason.NOT_FOUND_OR_UNSUPPORTED, notFoundClass.reason)
        assertEquals("DOCUMENT_NOT_FOUND", notFoundClass.errorCode)
        val notFoundUi = resolveReaderErrorPresentation(
            reason = notFoundClass.reason,
            errorCode = notFoundClass.errorCode,
            detail = notFoundClass.detail,
            isDiff = false
        )
        assertEquals("当前消息中未找到该文档引用", notFoundUi.title)
        assertEquals("Ref index 2 not found on message m-9", notFoundUi.detail)
        assertTrue(notFoundUi.showRetry)

        // 4. DOCUMENT_UNSUPPORTED_TYPE
        val unsupportedErr = PocketHttp.ApiError(
            400,
            JSONObject()
                .put("code", "DOCUMENT_UNSUPPORTED_TYPE")
                .put("message", "Only .md files can be previewed")
        )
        val unsupportedClass = classifyReaderException(unsupportedErr)
        val unsupportedUi = resolveReaderErrorPresentation(
            reason = unsupportedClass.reason,
            errorCode = unsupportedClass.errorCode,
            detail = unsupportedClass.detail,
            isDiff = false
        )
        assertEquals("仅支持预览 Markdown / HTML 文档", unsupportedUi.title)
        assertEquals("Only .md files can be previewed", unsupportedUi.detail)

        // 5. DOCUMENT_FORBIDDEN / UNAUTHORIZED
        val forbiddenErr = PocketHttp.ApiError(
            403,
            JSONObject()
                .put("code", "DOCUMENT_FORBIDDEN")
                .put("message", "Access denied for session")
        )
        val forbiddenClass = classifyReaderException(forbiddenErr)
        assertEquals(ReaderUnavailableReason.UNAUTHORIZED, forbiddenClass.reason)
        val forbiddenUi = resolveReaderErrorPresentation(
            reason = forbiddenClass.reason,
            errorCode = forbiddenClass.errorCode,
            detail = forbiddenClass.detail,
            isDiff = false
        )
        assertEquals("无权读取该文档", forbiddenUi.title)
        assertEquals("Access denied for session", forbiddenUi.detail)
        assertFalse(forbiddenUi.showRetry)

        // 6. Network timeout
        val timeoutClass = classifyReaderException(java.net.SocketTimeoutException("Read timed out after 5500ms"))
        assertEquals(ReaderUnavailableReason.NETWORK_OR_SERVER, timeoutClass.reason)
        assertEquals("NETWORK_TIMEOUT", timeoutClass.errorCode)
        val timeoutUi = resolveReaderErrorPresentation(
            reason = timeoutClass.reason,
            errorCode = timeoutClass.errorCode,
            detail = timeoutClass.detail,
            isDiff = false
        )
        assertEquals("无法连接网关读取文档", timeoutUi.title)
        assertTrue(timeoutUi.detail.contains("Read timed out"))
        assertTrue(timeoutUi.showRetry)
    }
}
