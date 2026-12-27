package com.lumi.agentpocket

import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SessionReferenceTest {
    @Test
    fun qualifiedLinkLabelCannotProduceAnExtraLocalJump() {
        val sid = "codex:11111111-2222-4333-8444-555555555555"
        val key = "gateway/ac67927e-6266-46d4-a839-c742f9b63a47/$sid"
        val prefix = "报告\n🧭 "
        val label = "打开 $sid"
        val ref = PocketModels.RichMediaRef(prefix.length, prefix.length + label.length, "link", label,
            "", "", "", 0L, null, "conversation://$key", true)
        val inline = "[$label](conversation://$key)"
        assertEquals(listOf(key), extractInlineSessionMentions(prefix + label, listOf(ref)).map { it.sessionId })
        assertEquals(listOf(key), extractInlineSessionMentions(inline).map { it.sessionId })
        assertEquals(listOf(key, sid), extractInlineSessionMentions("$inline $sid").map { it.sessionId })
        assertEquals(inline, rewriteMarkdownWithRichLinks(inline, emptyList()))
        assertTrue(extractInlineSessionMentions("[$sid](conversation://gateway/W1/$sid)").isEmpty())
    }

    @Test
    fun projectedDeviceLabelUsesTheOriginPaneAndPreservesTheGatewayOnTap() {
        val id = "ac67927e-6266-46d4-a839-c742f9b63a47"
        val home = HostEntry("a", "家里", gatewayId = "other")
        val work = HostEntry("b", "工位", gatewayId = id)
        val hosts = HostIndex("a", listOf(home, work))
        val labels = SessionLinkLabels(hosts, "a")
        val key = "gateway/$id/codex:Known.Id"
        SessionTitleRegistry.put("codex:Known.Id", "本机标题", "a")
        SessionTitleRegistry.put("codex:Known.Id", "工位标题", "b")
        assertEquals("本机标题", labels.title("codex:Known.Id"))
        assertEquals("工位标题", labels.title(key))
        assertNull(labels.title(key.lowercase()))
        assertEquals("检查", SessionLinkLabels(hosts, "b").display(key, "检查"))
        val ref = PocketModels.RichMediaRef(0, 2, "link", "检查", "", "", "", 0L, null, "conversation://$key", true)
        assertEquals("[工位 · 检查](conversation://$key)",
            rewriteMarkdownWithRichLinks("检查", listOf(ref), labels::title, labels))
        assertEquals("工位 · 检查", buildPlainTextWithHttpsLinks(
            "检查", listOf(ref), androidx.compose.ui.graphics.Color.Blue, labels
        ) {}.text)
        SessionTitleRegistry.clear()
    }

    @Test
    fun deviceReferenceKeepsOwnerAcrossRenderingAndSameNativeIds() {
        val key = "gateway/ac67927e-6266-46d4-a839-c742f9b63a47/codex:Known.Id"
        val href = "conversation://$key"
        val text = "[本机](conversation://codex:Known.Id) [工位]($href)"
        assertEquals(key, parseConversationLinkSessionId(href))
        assertNull(parseConversationLinkSessionId("$href/"))
        assertNull(parseConversationLinkSessionId(href.replace("ac67927e-6266-46d4-a839-c742f9b63a47", "W1")))
        assertEquals(listOf("codex:Known.Id", key), extractInlineSessionMentions(text).map { it.sessionId })
    }

    private fun session(id: String) = PocketModels.SessionItem().apply {
        this.id = id
        capabilities.add("read")
        raw = JSONObject()
    }

    @Test
    fun exactTargetAndReturnAnchorSurviveNestedNavigation() = runBlocking {
        val source = session("codex:source")
        val target = session("codex:target")
        val third = session("codex:third")
        var active = source
        val reading = ReadingAnchor("reply", listOf("reply"), null, 0, 7, false)
        val nav = SessionReferenceNavigation(
            { active },
            { 1 },
            { mapOf(target.id to target, third.id to third)[it] },
            { active = it },
            { fail("registered target") }
        )
        nav.follow(source.id, target.id, reading)
        assertSame(target, active)
        nav.follow(target.id, third.id, null)
        assertSame(third, active)
        assertTrue(nav.back())
        assertSame(target, active)
        assertTrue(nav.back())
        assertSame(source, active)
        assertEquals(reading, nav.takeReading(source.id))
        assertNull(nav.takeReading(source.id))
        assertFalse(nav.back())
    }

    @Test
    fun abandonedLookupAndWrongTargetCannotOpenAnotherChat() = runBlocking {
        val source = session("codex:source")
        val target = session("codex:target")
        val wait = CompletableDeferred<PocketModels.SessionItem>()
        val started = CompletableDeferred<Unit>()
        var failures = 0
        val nav = SessionReferenceNavigation(
            { source },
            { 1 },
            { started.complete(Unit); wait.await() },
            { fail("late or incorrect target opened") },
            { failures++ }
        )
        val task = launch { nav.follow(source.id, target.id, null) }
        started.await()
        nav.clear()
        wait.complete(target)
        task.join()
        nav.follow(source.id, "codex:other", null)
        nav.follow("codex:stale", target.id, null)
        assertEquals(1, failures)
        assertFalse(nav.back())
    }

    @Test
    fun referencesSurviveRefreshAndCacheRoundTripWithUtf16LinkOffsets() {
        val text = "🧪图\n\n新会话\n网址"
        val sid = "codex:registered"
        val target = JSONObject().put("kind", "session").put("sessionId", sid).put("label", "新会话")
            .put("start", text.indexOf("新会话")).put("end", text.indexOf("新会话") + 3)
        val link = JSONObject().put("kind", "link").put("label", "网址").put("href", "https://example.org")
            .put("start", text.indexOf("网址")).put("end", text.length)
        val old = JSONObject().put("id", "m").put("role", "assistant").put("status", "final").put("text", "older cached raw text")
        val fresh = JSONObject(old.toString()).put("text", text).put("richRefs", JSONArray().put(target).put(link))
        val saved = historyRefreshPage(listOf(old), listOf(fresh), false, true).messages.single()
        val node = PocketModels.buildMapFromMessages("codex:origin", listOf(JSONObject(saved.toString()))).turns.single()
        val parts = sessionReferenceParts(node.fullText, node.richRefs)
        assertEquals("🧪图", (parts[0] as ReferenceBodyPart.Prose).text)
        assertEquals(sid, (parts[1] as ReferenceBodyPart.Target).ref.sessionId)
        val after = parts[2] as ReferenceBodyPart.Prose
        assertEquals("网址", after.text.substring(after.refs.single().start, after.refs.single().end))
        for (row in listOf(JSONObject(fresh.toString()).put("role", "user"), JSONObject(fresh.toString()).put("status", "streaming"))) {
            assertFalse(PocketModels.buildMapFromMessages("codex:origin", listOf(row)).turns.single().richRefs.any { it.kind == "session" })
        }
        for ((key, value) in listOf("sessionId" to "https://example.org", "label" to "wrong", "start" to 1)) {
            val invalid = JSONObject(target.toString()).put(key, value)
            assertTrue(PocketModels.parseRichRefs(JSONArray().put(invalid), text).isEmpty())
        }
    }

    @Test
    fun fallbackExtractsBareCreatedThreadDirectivesAndPreservesSurroundingLinkOffsets() {
        val uuid = "019D1234-5678-7ABC-8DEF-0123456789AB"
        val raw = "已拆分独立任务处理：\n::created-thread{threadId=\"$uuid\"}\n详见文档"
        val linkStart = raw.indexOf("文档")
        val linkRef = PocketModels.RichMediaRef(
            linkStart,
            raw.length,
            "link",
            "文档",
            "",
            "",
            "",
            0L,
            null,
            "https://example.org/doc",
            true
        )
        val parts = sessionReferenceParts(raw, listOf(linkRef), defaultPlatformPrefix = "codex")
        assertEquals(3, parts.size)

        val before = parts[0] as ReferenceBodyPart.Prose
        assertEquals("已拆分独立任务处理：", before.text)
        assertFalse(before.text.contains("::created-thread"))

        val target = parts[1] as ReferenceBodyPart.Target
        assertTrue(target.isFallbackDirective)
        assertEquals("codex:${uuid.lowercase()}", target.ref.sessionId)
        assertEquals(CREATED_THREAD_DEFAULT_LABEL, target.ref.label)

        val after = parts[2] as ReferenceBodyPart.Prose
        assertEquals("详见文档", after.text)
        val shifted = after.refs.single()
        assertEquals("文档", after.text.substring(shifted.start, shifted.end))
        assertEquals("https://example.org/doc", shifted.href)
    }

    @Test
    fun fallbackRespectsCurrentSessionPlatformPrefixAndAlreadyPrefixedSessionId() {
        val raw = "::created-thread{threadId=\"thread-alpha\"}\n::created-thread{threadId=\"claude:remote-9\"}"
        val parts = sessionReferenceParts(raw, emptyList(), defaultPlatformPrefix = "antigravity")
        assertEquals(2, parts.size)
        assertEquals("antigravity:thread-alpha", (parts[0] as ReferenceBodyPart.Target).ref.sessionId)
        assertEquals("claude:remote-9", (parts[1] as ReferenceBodyPart.Target).ref.sessionId)
        assertEquals("antigravity", resolveSessionPlatformPrefix("antigravity:abc-1", "codex"))
        assertEquals("codex", resolveSessionPlatformPrefix(null, null))
    }

    @Test
    fun fallbackNeverMutatesDirectivesInsideCodeFencesInlineCodeOrBlockquotes() {
        val markdown = buildString {
            appendLine("普通说明")
            appendLine("```markdown")
            appendLine("::created-thread{threadId=\"019d1234-5678-7abc-8def-0123456789ab\"}")
            appendLine("```")
            appendLine("~~~")
            appendLine("::created-thread{threadId=\"019d1234-5678-7abc-8def-0123456789ac\"}")
            appendLine("~~~")
            appendLine("> ::created-thread{threadId=\"019d1234-5678-7abc-8def-0123456789ad\"}")
            appendLine("    ::created-thread{threadId=\"019d1234-5678-7abc-8def-0123456789ae\"}")
            appendLine("行内示例 `::created-thread{threadId=\"019d1234-5678-7abc-8def-0123456789af\"}` 不应被剥离")
        }
        assertTrue(extractFallbackCreatedThreadRefs(markdown).isEmpty())
        assertTrue(sessionReferenceParts(markdown, emptyList()).isEmpty())
    }

    @Test
    fun conversationLinksResolveToAntigravityOrExplicitPlatformAndRewriteSafely() {
        val uuid = "ABCD1234-5678-4ABC-9DEF-0123456789AB"
        assertEquals(
            "antigravity:abcd1234-5678-4abc-9def-0123456789ab",
            parseConversationLinkSessionId("conversation://$uuid")
        )
        assertEquals(
            "codex:01a223b4-1e38-7833-b171-125021d55fb0",
            parseConversationLinkSessionId("conversation://codex:01A223B4-1E38-7833-B171-125021D55FB0")
        )
        assertNull(parseConversationLinkSessionId("conversation://../etc/passwd"))
        assertNull(parseConversationLinkSessionId("conversation://abcd1234-5678-4abc-9def-0123456789ab?x=1"))
        assertNull(parseConversationLinkSessionId("javascript:alert(1)"))
        assertNull(parseConversationLinkSessionId("https://example.com"))

        // Gateway-projected link ref with conversation:// href passes safe-link filter and rewrites into Markdown link
        val label = "AgentPocket 主统筹 · 接班窗口"
        val prose = "- **电脑端直达链接**：$label"
        val start = prose.indexOf(label)
        val convRef = PocketModels.RichMediaRef(
            start,
            start + label.length,
            "link",
            label,
            "",
            "",
            "",
            0L,
            null,
            "conversation://abcd1234-5678-4abc-9def-0123456789ab",
            true
        )
        assertEquals(1, resolveSafeRichLinkRefs(listOf(convRef)).size)
        assertEquals(
            "- **电脑端直达链接**：[$label](conversation://abcd1234-5678-4abc-9def-0123456789ab)",
            rewriteMarkdownWithRichLinks(prose, listOf(convRef))
        )

    }

    @Test
    fun backtickAndBareSessionIdsRewriteToClickableLinksAndExtractDeduplicatedJumpMentions() {
        SessionTitleRegistry.clear()
        val codexId = "codex:01a23d1e-9564-7e01-bd81-c14ca0c7be13"
        val agyUuid = "abcd1234-5678-4abc-9def-0123456789ab"
        val sample = """
            刚查了仓库，主题窗口（`$codexId`）正在推进，详见[接班主窗](conversation://$agyUuid)。
            ```text
            `$codexId`
            antigravity:11111111-2222-3333-4444-555555555555
            ```
            另可看裸引用 antigravity:$agyUuid 与无关串 http:8080。
        """.trimIndent()

        // Without registry title -> friendly platform + short code
        val rewrittenFallback = rewriteMarkdownWithRichLinks(sample, emptyList())
        assertTrue(
            "Backtick codex session ID must become clickable conversation:// link",
            rewrittenFallback.contains("[Codex · 01a23d1e](conversation://$codexId)")
        )
        assertTrue(
            "Fenced code block must keep literal backtick session ID untouched",
            rewrittenFallback.contains("```text\n`$codexId`\nantigravity:11111111-2222-3333-4444-555555555555\n```")
        )
        assertFalse(
            "Unrelated prefix http:8080 must never become a session link",
            rewrittenFallback.contains("conversation://http:8080")
        )

        // With registry title -> friendly session title displayed automatically
        SessionTitleRegistry.put(codexId, "主题架构总控")
        val rewrittenTitled = rewriteMarkdownWithRichLinks(sample, emptyList())
        assertTrue(
            "Backtick session ID must prefer SessionTitleRegistry friendly title",
            rewrittenTitled.contains("[主题架构总控](conversation://$codexId)")
        )

        // Deduplicated jump mentions exclude fenced code block and preserve custom link title
        val mentions = extractInlineSessionMentions(sample)
        assertEquals(2, mentions.size)
        assertEquals(setOf("antigravity:$agyUuid", codexId), mentions.map { it.sessionId }.toSet())
        val agyMention = mentions.first { it.sessionId == "antigravity:$agyUuid" }
        assertEquals("接班主窗", agyMention.customTitle)
        assertEquals("antigravity", agyMention.platform)
        assertEquals("主题架构总控", formatInlineSessionDisplayLabel(codexId))

        // Abbreviated / ellipsis session IDs must never become broken clickable links or jump chips.
        val abbreviated = "先看 `codex:01a23d1e...` 和 `codex:01a23d1e` 与 `antigravity:abcd1234...`。"
        assertNull(parseKnownPlatformSessionId("codex:01a23d1e..."))
        assertNull(parseKnownPlatformSessionId("codex:01a23d1e"))
        assertNull(parseKnownPlatformSessionId("antigravity:abcd1234..."))
        assertNull(parseKnownPlatformSessionId("claude:session..123"))
        assertEquals("claude:session-alpha-01", parseKnownPlatformSessionId("claude:session-alpha-01"))
        assertEquals(abbreviated, rewriteMarkdownWithRichLinks(abbreviated, emptyList()))
        assertTrue(extractInlineSessionMentions(abbreviated).isEmpty())

        // Non-platform tool/skill/command identifiers must never become clickable session links or jump chips.
        val skillSample = "用 `audiogen:generate-audio`、`blender:render-scene` 和 `mcp:list-tools` 生成音效，另含裸串 audiogen:11111111-2222-3333-4444-555555555555。"
        assertNull(parseKnownPlatformSessionId("audiogen:generate-audio"))
        assertNull(parseKnownPlatformSessionId("blender:render-scene"))
        assertNull(parseKnownPlatformSessionId("mcp:list-tools"))
        assertNull(parseKnownPlatformSessionId("audiogen:11111111-2222-3333-4444-555555555555"))
        assertEquals(skillSample, rewriteMarkdownWithRichLinks(skillSample, emptyList()))
        assertTrue(extractInlineSessionMentions(skillSample).isEmpty())

        // Dynamically observed platform prefixes from real directory sessions stay recognized (while still blocking "..").
        SessionTitleRegistry.put("customagent:session-room-01", "自定义代理会话")
        assertEquals("customagent:session-room-01", parseKnownPlatformSessionId("customagent:session-room-01"))
        assertNull(parseKnownPlatformSessionId("customagent:session..123"))

        SessionTitleRegistry.clear()
    }
}
