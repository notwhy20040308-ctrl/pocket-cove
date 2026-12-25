package com.lumi.agentpocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownMermaidTest {

    @Test
    fun recognizesMermaidAndMmdFencesOnlyWhenNonBlank() {
        assertTrue(isMermaidCodeFence("mermaid", "flowchart TD\nA-->B"))
        assertTrue(isMermaidCodeFence("MERMAID", "sequenceDiagram\nA->>B: Hi"))
        assertTrue(isMermaidCodeFence("mermaid theme=dark", "graph LR\nA-->B"))
        assertTrue(isMermaidCodeFence("mmd", "pie\n\"A\": 60"))

        assertFalse(isMermaidCodeFence("mermaid", "   \n  "))
        assertFalse(isMermaidCodeFence("kotlin", "flowchart TD\nA-->B"))
        assertFalse(isMermaidCodeFence("carousel", "slide 1"))
        assertFalse(isMermaidCodeFence("", "flowchart TD\nA-->B"))
    }

    @Test
    fun detectsMermaidDiagramKindsAcrossCommentsAndFrontmatter() {
        assertEquals(
            MermaidDiagramKind.FLOWCHART,
            detectMermaidDiagramKind(
                """
                %% comment line
                flowchart TD
                    M1["A"] --> M2["B"]
                """.trimIndent()
            )
        )
        assertEquals(
            MermaidDiagramKind.FLOWCHART,
            detectMermaidDiagramKind(
                """
                ---
                title: Architecture
                ---
                graph LR
                    A --> B
                """.trimIndent()
            )
        )
        assertEquals(MermaidDiagramKind.SEQUENCE, detectMermaidDiagramKind("sequenceDiagram\nA->>B: ping"))
        assertEquals(MermaidDiagramKind.STATE, detectMermaidDiagramKind("stateDiagram-v2\n[*] --> Idle"))
        assertEquals(MermaidDiagramKind.CLASS, detectMermaidDiagramKind("classDiagram\nclass Foo"))
        assertEquals(MermaidDiagramKind.ER, detectMermaidDiagramKind("erDiagram\nUSER ||--o{ ORDER : places"))
        assertEquals(MermaidDiagramKind.GANTT, detectMermaidDiagramKind("gantt\nsection A"))
        assertEquals(MermaidDiagramKind.PIE, detectMermaidDiagramKind("pie title Pets\n\"Dogs\" : 386"))
        assertEquals(MermaidDiagramKind.MINDMAP, detectMermaidDiagramKind("mindmap\n  root((Idea))"))
        assertEquals(MermaidDiagramKind.TIMELINE, detectMermaidDiagramKind("timeline\n  2026 : Launch"))
        assertEquals(MermaidDiagramKind.GITGRAPH, detectMermaidDiagramKind("gitGraph\n  commit"))
        assertEquals(MermaidDiagramKind.GENERIC, detectMermaidDiagramKind("sankey-beta\nA,B,10"))
    }

    @Test
    fun preparesMermaidHtmlSafelyWithoutPrefixCollisionOrPreBreakout() {
        val template = """
            <html lang="{{MERMAID_LANG}}" data-theme="{{MERMAID_THEME}}" data-mode="{{MERMAID_MODE}}">
            <style>:root{--a:{{MERMAID_ACCENT}};--as:{{MERMAID_ACCENT_SOFT}};--ab:{{MERMAID_ACCENT_BORDER}};--i:{{MERMAID_INK}};--is:{{MERMAID_INK_SOFT}};}</style>
            <pre id="mermaid-source" hidden>{{MERMAID_SOURCE}}</pre>
            </html>
        """.trimIndent()
        val palette = MermaidPaletteHex(
            bg = "#101822",
            surface = "#15202e",
            ink = "#edf3f8",
            inkSoft = "#c5d4e2",
            accent = "#58d5a8",
            accentSoft = "#1b2e35",
            accentBorder = "#356f66",
            nodeFill = "#192636",
            nodeStroke = "#58d5a8",
            edgeStroke = "#8aa5be",
            clusterBg = "#131f2c",
            clusterBorder = "#36556e",
            edgeLabelBg = "#162230",
            rule = "#243242",
        )
        val adversarialCode = "flowchart TD\nM3[\"Scenes/<SceneName>/\"]\n</pre><script>alert(1)</script>"

        val html = prepareMermaidDiagramHtml(
            templateHtml = template,
            sourceCode = adversarialCode,
            mode = MermaidRenderMode.INLINE,
            night = true,
            lang = "zh-CN",
            palette = palette,
        )

        assertTrue(html.contains("--a:#58d5a8;--as:#1b2e35;--ab:#356f66;--i:#edf3f8;--is:#c5d4e2;"))
        assertFalse(html.contains("</pre><script>"))
        assertTrue(html.contains("&lt;/pre&gt;&lt;script&gt;alert(1)&lt;/script&gt;"))
        assertTrue(html.contains("&lt;SceneName&gt;"))
        assertTrue(html.contains("""data-mode="inline""""))
        assertTrue(html.contains("""data-theme="dark""""))
    }

    @Test
    fun clampsInlineMermaidHeightToReadableMobileBounds() {
        assertEquals(116f, clampInlineMermaidHeightDp(60, 1200, 100, 340f), 0.01f)
        assertEquals(460f, clampInlineMermaidHeightDp(920, 400, 1200, 340f), 0.01f)
        assertEquals(210f, clampInlineMermaidHeightDp(210, 800, 500, 340f), 0.01f)
        // Fallback to aspect ratio when reportedHeightCss is missing
        val aspect = clampInlineMermaidHeightDp(0, 1000, 500, 340f)
        assertTrue("Expected aspect height around 182dp, got $aspect", aspect in 170f..195f)
    }

    @Test
    fun mermaidSandboxProfileServesOnlyLocalDiagramAndBundledScripts() {
        val mainDecision = resolveSandboxRequest(
            profile = SandboxProfile.MERMAID_DIAGRAM,
            method = "GET",
            url = MERMAID_MAIN_URL,
            isForMainFrame = true,
            mainDocumentHtml = "<html>ok</html>",
        )
        assertTrue(mainDecision is SandboxRequestDecision.ServeMainDocument)
        val mainHeaders = (mainDecision as SandboxRequestDecision.ServeMainDocument).responseHeaders
        assertNotNull(mainHeaders["Content-Security-Policy"])

        val mermaidJs = resolveSandboxRequest(
            profile = SandboxProfile.MERMAID_DIAGRAM,
            method = "GET",
            url = "https://$MERMAID_SANDBOX_HOST/mermaid.min.js",
            isForMainFrame = false,
            mainDocumentHtml = "",
        )
        assertEquals(
            "architecture-reader/mermaid.min.js",
            (mermaidJs as SandboxRequestDecision.ServeLocalAsset).assetPath,
        )

        val cardJs = resolveSandboxRequest(
            profile = SandboxProfile.MERMAID_DIAGRAM,
            method = "GET",
            url = "https://$MERMAID_SANDBOX_HOST/mermaid-card.js",
            isForMainFrame = false,
            mainDocumentHtml = "",
        )
        assertEquals(
            "architecture-reader/mermaid-card.js",
            (cardJs as SandboxRequestDecision.ServeLocalAsset).assetPath,
        )

        val blockedExternal = resolveSandboxRequest(
            profile = SandboxProfile.MERMAID_DIAGRAM,
            method = "GET",
            url = "https://cdn.jsdelivr.net/npm/mermaid/dist/mermaid.min.js",
            isForMainFrame = false,
            mainDocumentHtml = "",
        )
        assertTrue(blockedExternal is SandboxRequestDecision.DenyForbidden)

        val blockedTraversal = resolveSandboxRequest(
            profile = SandboxProfile.MERMAID_DIAGRAM,
            method = "GET",
            url = "https://$MERMAID_SANDBOX_HOST/../release-changelog.json",
            isForMainFrame = false,
            mainDocumentHtml = "",
        )
        assertTrue(blockedTraversal is SandboxRequestDecision.DenyForbidden)

        val blockedNav = resolveSandboxNavigation(
            profile = SandboxProfile.MERMAID_DIAGRAM,
            targetUrl = "https://example.com/",
            isForMainFrame = true,
        )
        assertEquals(SandboxNavigationDecision.Block, blockedNav)
    }

    @Test
    fun measuredHeightCacheStoresAndRetrievesPerThemeAndWidthBucket() {
        MermaidMeasuredHeightCache.clear()
        MermaidMeasuredHeightCache.put("flowchart TD\nA-->B", night = true, widthBucketDp = 336, heightDp = 248f)
        assertEquals(248f, MermaidMeasuredHeightCache.get("flowchart TD\nA-->B", night = true, widthBucketDp = 336))
        assertEquals(null, MermaidMeasuredHeightCache.get("flowchart TD\nA-->B", night = false, widthBucketDp = 336))
    }
}
