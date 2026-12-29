package com.lumi.agentpocket

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import com.lumi.agentpocket.skin.paper.resolvePaperUiSkinTokens

class SlashCommandsTest {
    @Test fun compactRejectsDelayedCountsAndOrdinaryWaiting() {
        val cmd = SlashCommand("session.compact", "compact", "Compact", kind = "rpc_action", revision = "r1")
        val intent = SlashIntent.create("s", SlashSnapshot("scope", "r1", "tag", listOf(cmd)), cmd, "")
        val base = SlashSessionSignal(compactionCount = 3, nowMs = 10000)
        val receipt = SlashReceipt(intent, "", SlashReceipt.Mode.ACCEPTED, baseline = base, acceptedAtMs = base.nowMs)
        assertEquals(SlashReceiptReconcile.Unchanged, reconcileAcceptedSlashReceipt(receipt, base.copy(compactionCount = 4)))
        val result = reconcileAcceptedSlashReceipt(receipt, base.copy(nowMs = 130000, chatStatus = "waiting"))
        assertEquals(SlashReceipt.Mode.CHECK, (result as SlashReceiptReconcile.Update).receipt.mode)
    }

    private val hint = SlashCatalogHint("codex:a", "scope", "r1", "available")
    private fun page(name: String, revision: String = "r1") = JSONObject()
        .put("schemaVersion", 1).put("scopeId", hint.scope).put("catalogRevision", revision)
        .put("slashCommands", JSONArray().put(JSONObject().put("id", "session.$name").put("name", name)
            .put("executionKind", "rpc_action").put("kind", "rpc_action").put("description", "压缩上下文")
            .put("argsSpec", "none").put("source", "builtin").put("requiresArgs", false)
            .put("confirmNeeded", true).put("entryRevision", "entry-$name")))

    @Test fun fuzzySearchAndMergePreserveDistinctOrigins() {
        val native = SlashCommand.parse(page("compact").getJSONArray("slashCommands").getJSONObject(0))!!
        val workflow = native.copy(id = "workflow.one", source = "workflow")
        val commands = SlashCommand.merged(SlashCommand.builtins + listOf(native, native, workflow))
        assertEquals(4, commands.size)
        assertEquals(listOf(native, workflow), slashMatches(commands, "omp"))
        assertEquals(listOf(native, workflow), slashMatches(commands, "cpt"))
        assertEquals(listOf(native, workflow), slashMatches(commands, "压缩"))
        assertEquals("model", slashMatches(commands, "推理").single().name)
        assertEquals("outline", slashMatches(commands, "OUT").single().name)
        assertNull(slashToken(" /model"))
        assertNull(slashToken("//path"))
    }

    @Test fun publishedCatalogControlsModelNavigationAndReadOnlyWorkflows() {
        val row = page("outline").getJSONArray("slashCommands").getJSONObject(0)
        val outline = SlashCommand.parse(row.put("id", "chat.outline").put("kind", "client_local")
            .put("executionKind", "client_local"))!!
        val workflow = SlashCommand.parse(row.put("id", "workflow.one").put("name", "notes")
            .put("source", "workflow").put("kind", "discovery_only").put("executionKind", "discovery_only"))!!
        assertEquals(listOf("outline", "notes"), SlashCommand.merged(listOf(outline, workflow)).map { it.name })
        assertTrue(outline.local)
        assertFalse(workflow.executable)
        assertEquals("工作流", workflow.badge)
        assertTrue(SlashCommand.merged(emptyList()).isEmpty())
    }

    @Test fun foregroundRevalidatesWithEtagAnd304KeepsCompletePagedCache() {
        val disk = mutableMapOf<String, String>()
        var calls = 0
        val fetch: (String, String) -> SlashPage = { path, tag ->
            calls++
            when {
                tag.isNotEmpty() -> { assertEquals("W/\"abc\"", tag); SlashPage(null, tag) }
                path.endsWith("?cursor=p2") -> SlashPage(page("goal"), "\"p2\"")
                else -> SlashPage(page("compact").put("nextCursor", "p2"), "W/\"abc\"")
            }
        }
        fun store() = SlashCommandCatalogStore({ disk[it].orEmpty() }, { k,v -> disk[k] = v }, fetch)
        val first = store().sync("gateway", hint)!!
        assertEquals(listOf("compact", "goal"), first.rows.map { it.name })
        assertEquals(first, store().sync("gateway", hint))
        assertEquals(3, calls)
        assertEquals(first, store().sync("gateway", hint))
        assertEquals(4, calls)
        assertNull(store().cached("another-gateway", hint))
    }

    @Test fun directoryRevisionCanRecoverScopeBeforeFirstStatus() {
        val disk = mutableMapOf<String, String>()
        var calls = 0
        fun open() = SlashCommandCatalogStore({ disk[it].orEmpty() }, { k,v -> disk[k] = v }) { _,_ ->
            calls++
            SlashPage(page("compact"), "tag")
        }
        val directory = SlashCatalogHint.read(hint.session, JSONObject().put("slashCatalogRevision", "r1"))!!
        assertEquals("scope", open().sync("gw", directory)!!.scope)
        assertEquals("scope", open().sync("gw", directory)!!.scope)
        assertEquals(2, calls)
    }

    @Test fun missingOrForeignHintLoadsEveryPageForTheActiveSession() {
        val requested = mutableListOf<String>()
        val store = SlashCommandCatalogStore({ "" }, { _, _ -> }) { path, _ ->
            requested += path
            val first = !path.contains('?')
            val body = page(if (first) "notes" else "deploy")
            body.getJSONArray("slashCommands").getJSONObject(0)
                .put("source", if (first) "skill" else "workflow")
                .put("aliases", JSONArray().put(if (first) "memo" else "publish"))
            if (first) body.put("nextCursor", "p2")
            SlashPage(body, "tag")
        }
        for ((sid, incoming) in listOf("codex:new" to null, "antigravity:new" to hint)) {
            requested.clear()
            val rows = SlashCommand.merged(store.sync("gateway", SlashCatalogHint.forSession(sid, incoming))!!.rows)
            assertEquals(listOf(slashPath(sid), slashPath(sid) + "?cursor=p2"), requested)
            assertEquals(listOf("notes", "deploy"), slashMatches(rows, "").map { it.name })
            assertEquals("deploy", slashMatches(rows, "publish").single().name)
        }
    }

    @Test fun relaySignsOnlySupportedExecutePaths() {
        assertTrue(PocketRelay.isAllowedPostTarget(slashPath("antigravity:abc.def") + "/execute"))
        assertTrue(PocketRelay.isAllowedPostTarget(slashPath("codex:abc-123") + "/execute"))
        assertFalse(PocketRelay.isAllowedPostTarget(slashPath("codex:abc") + "/execute?extra=1"))
        assertFalse(PocketRelay.isAllowedPostTarget("/other/slash-commands/execute"))
    }

    @Test fun changedPageRestartsAnd404EvictsRemoteCommands() {
        var hits = 0
        val store = SlashCommandCatalogStore({ "" }, { _,_ -> }) { _,_ ->
            when (++hits) {
                1 -> SlashPage(page("old").put("nextCursor", "obsolete"), "a")
                2 -> throw PocketHttp.ApiError(409, JSONObject().put("code", "CATALOG_STALE"))
                3 -> SlashPage(page("plan", "r2"), "b")
                else -> throw PocketHttp.ApiError(404, JSONObject())
            }
        }
        assertEquals("plan", store.sync("gw", hint)!!.rows.single().name)
        assertNull(store.sync("gw", hint))
        assertNull(store.cached("gw", hint))
        assertEquals(listOf("model", "outline"), SlashCommand.merged(null).map { it.name })
        assertNull(SlashCatalogHint.read("old", JSONObject()))
    }

    @Test fun retryReusesExactRequestAndReselectionGetsNewIdentity() {
        val cmd = SlashCommand("session.plan", "plan", "规划", kind = "rpc_action", revision = "r2", args = "text")
        val snapshot = SlashSnapshot("scope", "r1", "tag", listOf(cmd))
        val op = SlashIntent.create("sid", snapshot, cmd, "先写计划")
        assertEquals("scope", op.body.getString("scopeId"))
        assertEquals(cmd.id, op.body.getString("commandId"))
        assertEquals("r1", op.body.getString("expectedCatalogRevision"))
        assertEquals("r2", op.body.getString("expectedEntryRevision"))
        assertEquals("先写计划", op.body.getJSONObject("args").getString("text"))
        val recovered = SlashIntent("sid", "plan", JSONObject(op.body.toString()))
        assertEquals(op.id, recovered.id)
        assertNotEquals(op.id, SlashIntent.create("sid", snapshot, cmd, "先写计划").id)
        assertTrue(PocketHttp.ApiError(409, JSONObject().put("code", "CATALOG_STALE")).catalogStale())
        assertFalse(PocketHttp.ApiError(409, JSONObject().put("code", "OP_CONFLICT")).catalogStale())
    }

    @Test fun pinnedCommandsRankFirstAndCategoryFiltersPartitionCleanly() {
        val alphaSkill = SlashCommand("skill.alpha", "alpha-skill", "技能甲", source = "skill", kind = "rpc_action", revision = "r1")
        val zetaWorkflow = SlashCommand("workflow.zeta", "zeta-flow", "工作流乙", source = "workflow", kind = "rpc_action", revision = "r1")
        val customNative = SlashCommand("session.custom", "custom", "自定义原生", source = "builtin", kind = "rpc_action", revision = "r1")
        val goal = SlashCommand("session.goal", "goal", "目标驱动", source = "builtin", kind = "rpc_action", revision = "r1")
        val boost = SlashCommand("session.boost", "boost", "深度思考", source = "builtin", kind = "rpc_action", revision = "r1")
        val plan = SlashCommand("session.plan", "plan", "先规划后实施", source = "builtin", kind = "rpc_action", revision = "r1")
        val compact = SlashCommand("session.compact", "compact", "压缩上下文", source = "builtin", kind = "rpc_action", revision = "r1")
        val catalog = SlashCommand.merged(
            listOf(alphaSkill, zetaWorkflow, customNative, goal, boost, plan, compact) + SlashCommand.builtins
        )

        val ordered = slashMatches(catalog, "")
        assertEquals(
            listOf("compact", "plan", "model", "outline", "boost", "goal", "custom", "alpha-skill", "zeta-flow"),
            ordered.map { it.name }
        )

        // When searching, match relevance takes precedence and pinned rank breaks ties
        val planPrefixed = SlashCommand("skill.planner", "planner", "计划技能", source = "skill", kind = "rpc_action", revision = "r1")
        val searchResult = slashMatches(listOf(planPrefixed, plan), "pla")
        assertEquals(listOf("plan", "planner"), searchResult.map { it.name })

        val categories = slashAvailableCategories(ordered)
        assertEquals(
            listOf(SlashCategory.ALL, SlashCategory.FREQUENT, SlashCategory.PLATFORM, SlashCategory.LOCAL, SlashCategory.SKILL, SlashCategory.WORKFLOW),
            categories
        )
        assertEquals(listOf("compact", "plan", "model", "outline", "boost", "goal"),
            slashFilterCategory(ordered, SlashCategory.FREQUENT).map { it.name })
        assertEquals(listOf("model", "outline"), slashFilterCategory(ordered, SlashCategory.LOCAL).map { it.name })
        assertEquals(listOf("compact", "plan", "boost", "goal", "custom"),
            slashFilterCategory(ordered, SlashCategory.PLATFORM).map { it.name })
        assertEquals(listOf("alpha-skill"), slashFilterCategory(ordered, SlashCategory.SKILL).map { it.name })
        assertEquals(listOf("zeta-flow"), slashFilterCategory(ordered, SlashCategory.WORKFLOW).map { it.name })

        val prompt = customNative.copy(id = "prompt.notes", name = "server:notes", source = "prompt",
            kind = "discovery_only", aliases = listOf("notes"))
        assertEquals(listOf(prompt), slashFilterCategory(ordered + prompt, SlashCategory.PROMPT))
        assertFalse(prompt.isPlatform || prompt.executable)

        // Single-group fallback (only local builtins) hides filter bar
        assertTrue(slashAvailableCategories(SlashCommand.builtins).isEmpty())
    }

    @Test fun routeUnsupportedErrorsExposeStatusWithoutHidingLocalBuiltins() {
        val disk = mutableMapOf<String, String>()
        var nextError: PocketHttp.ApiError? = null
        val store = SlashCommandCatalogStore({ disk[it].orEmpty() }, { k, v -> disk[k] = v }) { _, _ ->
            nextError?.let { throw it }
            SlashPage(page("compact"), "etag-1")
        }

        val ready = store.syncWithStatus("gw", hint)
        assertEquals(SlashSyncState.READY, ready.status.state)
        assertEquals("compact", ready.snapshot?.rows?.single()?.name)
        assertNull(slashSyncNoticeText(ready.status))

        for ((code, channel) in listOf("PRIVATE_ROUTE" to "私网入口", "RELAY_ROUTE" to "云中继")) {
            nextError = PocketHttp.ApiError(404, JSONObject().put("code", code))
            val outcome = store.syncWithStatus("gw", hint)
            assertEquals(ready.snapshot, outcome.snapshot)
            assertEquals(SlashSyncState.ROUTE_UNSUPPORTED, outcome.status.state)
            assertEquals("${channel}未开放命令目录 · 显示上次同步", slashSyncNoticeText(outcome.status, true))
            val cold = store.syncWithStatus("new-gateway", hint)
            assertNull(cold.snapshot)
            assertEquals("${channel}未开放命令目录", slashSyncNoticeText(cold.status))
        }
        val restarted = SlashCommandCatalogStore({ disk[it].orEmpty() }, { k, v -> disk[k] = v }) { _, tag ->
            assertEquals("etag-1", tag)
            SlashPage(null, tag)
        }
        assertEquals(ready, restarted.syncWithStatus("gw", hint))
        nextError = PocketHttp.ApiError(403, JSONObject().put("code", "FORBIDDEN"))
        val denied = store.syncWithStatus("gw", hint)
        assertEquals(SlashSyncState.ERROR, denied.status.state)
        assertNull(denied.snapshot)
        assertNull(store.cached("gw", hint))

        assertFalse(PocketHttp.ApiError(502, JSONObject().put("code", "UPSTREAM_DOWN")).isSlashRouteUnsupported())
        assertEquals("正在同步平台命令…", slashSyncNoticeText(SlashSyncStatus(SlashSyncState.LOADING)))
        assertEquals("平台命令同步失败", slashSyncNoticeText(SlashSyncStatus(SlashSyncState.ERROR)))
    }

    @Test fun slashQuickTriggerAndViewportHeightFollowMobileErgonomics() {
        assertEquals(SlashTriggerDecision.INSERT_SLASH, resolveSlashTrigger("", paletteVisible = false))
        assertEquals(SlashTriggerDecision.INSERT_SLASH, resolveSlashTrigger("   ", paletteVisible = false))
        assertEquals(SlashTriggerDecision.NO_OP, resolveSlashTrigger("正在写的长文本", paletteVisible = false))
        assertEquals(SlashTriggerDecision.COLLAPSE, resolveSlashTrigger("/", paletteVisible = true))
        assertEquals(SlashTriggerDecision.EXPAND, resolveSlashTrigger("/", paletteVisible = false))
        assertEquals(SlashTriggerDecision.EXPAND, resolveSlashTrigger("/pl", paletteVisible = false))
        assertEquals(SlashTriggerDecision.COLLAPSE, resolveSlashTrigger("/pl", paletteVisible = true))
        assertEquals(SlashTriggerDecision.NO_OP, resolveSlashTrigger("", paletteVisible = false, hasAttachments = true))
        assertEquals(SlashTriggerDecision.NO_OP, resolveSlashTrigger("/", paletteVisible = false, hasBanner = true))

        // Typical phone (860dp tall): keyboard closed reaches 340dp cap; keyboard open (310dp) still yields ~238dp (4-5 rows)
        assertEquals(340f, slashPaletteMaxHeightDp(860f, 0f), 0.01f)
        val keyboardOpenHeight = slashPaletteMaxHeightDp(860f, 310f)
        assertTrue("expected >= 220dp with keyboard open, got $keyboardOpenHeight", keyboardOpenHeight >= 220f)
        assertTrue("expected <= 340dp with keyboard open, got $keyboardOpenHeight", keyboardOpenHeight <= 340f)
        // Tight viewport still keeps minimum 132dp usable height
        assertEquals(132f, slashPaletteMaxHeightDp(400f, 180f), 0.01f)
    }

    @Test fun paperMaterialsStayIsolatedAndPaletteTextMeetsContrast() {
        val hits = mutableListOf<String>()
        val previous = GlassProbe.testTrace
        GlassProbe.testTrace = GlassTrace(hits::add)
        var primaryMinimum = 21f
        var secondaryMinimum = 21f

        try {
            for (paper in listOf(true, false)) for (night in listOf(false, true)) for (palette in listOf("mint","sky","cream")) {
                val s = slashMaterial(paper, night, palette)
                assertEquals(paper, s.usesPaperTexture)
                for (base in listOf(s.containerTopColor, s.containerBottomColor)) {
                    val grain = if (paper) (if (night) 4 else -5) / 255f else 0f
                    val worst = Color((base.red + grain).coerceIn(0f,1f), (base.green + grain).coerceIn(0f,1f),
                        (base.blue + grain).coerceIn(0f,1f))
                    val chipIdle = (if (paper) resolvePaperUiSkinTokens(night = night, palette = palette).colors.cardBg
                        else s.textPrimary.copy(alpha = if (night) 0.06f else 0.045f)).compositeOver(worst)
                    for (bg in listOf(worst, s.pressHighlightColor.compositeOver(worst), chipIdle)) {
                        fun contrast(ink: Color, surface: Color = bg): Float {
                            val x = ink.compositeOver(surface).luminance()
                            val y = surface.luminance()
                            return (maxOf(x,y) + .05f) / (minOf(x,y) + .05f)
                        }
                        val marked = s.accentColor.copy(alpha = .10f).compositeOver(bg)
                        primaryMinimum = minOf(primaryMinimum, contrast(s.textPrimary), contrast(s.accentColor, marked))
                        secondaryMinimum = minOf(secondaryMinimum, contrast(s.textSecondary), contrast(s.accentColor, marked))

                        assertTrue("primary $palette $paper $night $primaryMinimum", primaryMinimum >= 7f)
                        assertTrue("secondary $palette $paper $night $secondaryMinimum", secondaryMinimum >= 4.5f)
                    }
                }
            }
            println("Slash WCAG minima: primary=$primaryMinimum secondary=$secondaryMinimum")
            assertTrue(hits.toString(), hits.isEmpty())
        } finally { GlassProbe.testTrace = previous }
    }

    @Test fun genericReceiptAdvancesThroughExecutionToCompletionAndAutoDismisses() {
        val planCmd = SlashCommand("session.plan", "plan", "计划", kind = "rpc_action", revision = "r1")
        val snapshot = SlashSnapshot("scope", "r1", "tag", listOf(planCmd))
        val intent = SlashIntent.create("antigravity:s1", snapshot, planCmd, "")
        val base = SlashSessionSignal(
            chatStatus = "idle",
            currentTurnId = "t1",
            justSentNonce = 5L,
            lastCompletedRunKey = "t1|completed|2026-11-29T12:55:00Z|",
            compactionCount = 1,
            lastCompactedAt = "2026-11-29T12:00:00Z",
            contextOccupancyPercent = 72.0,
            sessionUpdatedAt = "2026-11-29T12:55:00Z",
            sessionTimestampMs = 1000L,
            nowMs = 10_000L
        )
        val accepted = SlashReceipt(
            intent = intent,
            message = "平台已受理 /plan",
            mode = SlashReceipt.Mode.ACCEPTED,
            accepted = true,
            baseline = base,
            observedRunning = false,
            acceptedAtMs = 10_000L
        )
        assertTrue(accepted.isDismissible)
        assertTrue(accepted.blocksResubmit)

        // 1. Running observed -> "正在执行 /plan…"
        val runningUpdate = reconcileAcceptedSlashReceipt(
            accepted,
            base.copy(chatStatus = "running", currentTurnId = "t2", nowMs = 10_500L)
        ) as SlashReceiptReconcile.Update
        assertTrue(runningUpdate.receipt.observedRunning)
        assertEquals("正在执行 /plan…", runningUpdate.receipt.message)
        assertEquals(SlashReceipt.Mode.ACCEPTED, runningUpdate.receipt.mode)

        // 2. Returned to idle -> COMPLETED ("/plan 已完成"), no longer blocks resubmit
        val completedUpdate = reconcileAcceptedSlashReceipt(
            runningUpdate.receipt,
            base.copy(chatStatus = "idle", currentTurnId = "t2", contextOccupancyPercent = 6.0, nowMs = 12_000L)
        ) as SlashReceiptReconcile.Update
        assertEquals(SlashReceipt.Mode.COMPLETED, completedUpdate.receipt.mode)
        assertEquals("/plan 已完成", completedUpdate.receipt.message)
        assertFalse(completedUpdate.receipt.blocksResubmit)

        // 3. Subsequent user message (justSentNonce > baseline) -> immediate Dismiss
        assertEquals(
            SlashReceiptReconcile.Dismiss,
            reconcileAcceptedSlashReceipt(accepted, base.copy(justSentNonce = 6L, nowMs = 10_800L))
        )

        // 4. Completed run snapshot changed between polls -> COMPLETED
        val runKeyDone = reconcileAcceptedSlashReceipt(
            accepted,
            base.copy(lastCompletedRunKey = "t2|completed|2026-11-29T12:56:10Z|", nowMs = 10_900L)
        ) as SlashReceiptReconcile.Update
        assertEquals(SlashReceipt.Mode.COMPLETED, runKeyDone.receipt.mode)

        // 5. Error terminal state after running -> "/plan 执行异常"
        val errorDone = reconcileAcceptedSlashReceipt(
            runningUpdate.receipt,
            base.copy(chatStatus = "error", nowMs = 12_500L)
        ) as SlashReceiptReconcile.Update
        assertEquals(SlashReceipt.Mode.COMPLETED, errorDone.receipt.mode)
        assertEquals("/plan 执行异常", errorDone.receipt.message)

        // 6. Bounded idle safety timeout -> Dismiss so banner never stays stuck forever
        assertEquals(
            SlashReceiptReconcile.Dismiss,
            reconcileAcceptedSlashReceipt(accepted, base.copy(nowMs = 10_000L + SLASH_ACCEPTED_IDLE_TIMEOUT_MS))
        )
    }

    @Test fun scopeTransitionPreservesBoundCacheAndFetchesNewScopeWithoutStaleEtag() {
        val disk = mutableMapOf<String, String>()
        val sentEtags = mutableListOf<String>()
        var failRoute = false
        var activeScope = "scope-1"
        val store = SlashCommandCatalogStore({ disk[it].orEmpty() }, { k, v -> disk[k] = v }) { _, tag ->
            sentEtags += tag
            if (failRoute) throw PocketHttp.ApiError(404, JSONObject().put("code", "PRIVATE_ROUTE"))
            if (tag == "etag-$activeScope") return@SlashCommandCatalogStore SlashPage(null, tag)
            val body = page("compact", "rev-$activeScope")
                .put("scopeId", activeScope)
                .put("nextCursor", JSONObject.NULL)
            SlashPage(body, "etag-$activeScope")
        }

        val initialHint = SlashCatalogHint("codex:s1", "scope-1", "rev-scope-1", "available")
        val first = store.syncWithStatus("gw", initialHint)
        assertEquals(SlashSyncState.READY, first.status.state)
        assertEquals("scope-1", first.snapshot?.scope)

        // Hint advances to scope-2 (e.g. cold Codex session gains modelSettings):
        // cached() still returns bound scope-1 so UI does not drop to 2 local shortcuts.
        val nextHint = SlashCatalogHint("codex:s1", "scope-2", "rev-scope-2", "available")
        assertEquals(first.snapshot, store.cached("gw", nextHint))

        // While route is temporarily unsupported, bound snapshot stays visible.
        failRoute = true
        val unsupported = store.syncWithStatus("gw", nextHint)
        assertEquals(SlashSyncState.ROUTE_UNSUPPORTED, unsupported.status.state)
        assertEquals(first.snapshot, unsupported.snapshot)
        assertEquals("", sentEtags.last())

        // Once route recovers, sync fetches scope-2 unconditionally (empty ETag), then revalidates with scope-2 ETag.
        failRoute = false
        activeScope = "scope-2"
        val upgraded = store.syncWithStatus("gw", nextHint)
        assertEquals(SlashSyncState.READY, upgraded.status.state)
        assertEquals("scope-2", upgraded.snapshot?.scope)
        assertEquals("", sentEtags.last())

        val revalidated = store.syncWithStatus("gw", nextHint)
        assertEquals(SlashSyncState.READY, revalidated.status.state)
        assertEquals(upgraded.snapshot, revalidated.snapshot)
        assertEquals("etag-scope-2", sentEtags.last())
    }

    @Test fun paletteOpenAutoRetriesOnlyWhenOnlineAndUnsynced() {
        assertTrue(shouldAutoRetrySlashSync(true, online = true, hasSnapshot = false, SlashSyncStatus(SlashSyncState.IDLE)))
        assertTrue(shouldAutoRetrySlashSync(true, online = true, hasSnapshot = false, SlashSyncStatus(SlashSyncState.ERROR, "HTTP 422")))
        assertTrue(shouldAutoRetrySlashSync(true, online = true, hasSnapshot = false, SlashSyncStatus(SlashSyncState.ROUTE_UNSUPPORTED, "私网入口")))
        assertFalse(shouldAutoRetrySlashSync(true, online = true, hasSnapshot = false, SlashSyncStatus(SlashSyncState.LOADING)))
        assertFalse(shouldAutoRetrySlashSync(true, online = true, hasSnapshot = false, SlashSyncStatus(SlashSyncState.READY)))
        assertFalse(shouldAutoRetrySlashSync(true, online = true, hasSnapshot = true, SlashSyncStatus(SlashSyncState.ROUTE_UNSUPPORTED, "私网入口")))
        assertFalse(shouldAutoRetrySlashSync(true, online = false, hasSnapshot = false, SlashSyncStatus(SlashSyncState.ERROR)))
        assertFalse(shouldAutoRetrySlashSync(false, online = true, hasSnapshot = false, SlashSyncStatus(SlashSyncState.ERROR)))
    }

    @Test fun codexCompleteAndLimitedGoalStatusesReconcileCleanly() {
        val goalCmd = SlashCommand("session.goal", "goal", "设置并开始 Codex 目标", source = "builtin", kind = "rpc_action", revision = "r1")
        val snapshot = SlashSnapshot("scope", "r1", "tag", listOf(goalCmd))
        val intent = SlashIntent.create("codex:s1", snapshot, goalCmd, "Ship ISS-401")
        val baseline = SlashSessionSignal(
            chatStatus = "idle",
            currentTurnId = "t1",
            lastCompletedRunKey = "t1|completed|2026-12-13T10:00:00Z|",
            serverGoalId = "goal-prev",
            serverGoalStatus = "complete",
            serverGoalMode = "long_goal",
            nowMs = 50_000L
        )
        val accepted = SlashReceipt(
            intent = intent,
            message = "平台已受理 /goal",
            mode = SlashReceipt.Mode.ACCEPTED,
            accepted = true,
            baseline = baseline,
            observedRunning = false,
            acceptedAtMs = 50_000L
        )

        assertTrue(isGoalReceiptTerminalStatus("complete"))
        assertTrue(isGoalReceiptTerminalStatus(" COMPLETE "))
        assertTrue(isGoalReceiptTerminalStatus("completed"))
        assertTrue(isGoalReceiptActiveStatus("usageLimited"))
        assertTrue(isGoalReceiptActiveStatus("budgetLimited"))
        assertTrue(isGoalReceiptActiveStatus("usage_limited"))
        assertTrue(isGoalReceiptActiveStatus("budget_limited"))

        // Stale prior Codex "complete" goal with same goalId must NOT clear a newly submitted /goal receipt.
        assertEquals(
            SlashReceiptReconcile.Unchanged,
            reconcileAcceptedSlashReceipt(
                accepted,
                baseline.copy(
                    serverGoalId = "goal-prev",
                    serverGoalStatus = "complete",
                    serverGoalUpdatedAtMs = 50_100L,
                    nowMs = 51_000L
                )
            )
        )

        // Codex usageLimited / budgetLimited keep the goal receipt alive past idle grace timeout.
        for (limitedStatus in listOf("usageLimited", "budgetLimited", "usage_limited", "budget_limited")) {
            assertEquals(
                "Expected '$limitedStatus' to keep /goal receipt active",
                SlashReceiptReconcile.Unchanged,
                reconcileAcceptedSlashReceipt(
                    accepted,
                    baseline.copy(
                        serverGoalId = "goal-new",
                        serverGoalStatus = limitedStatus,
                        serverGoalUpdatedAtMs = 55_000L,
                        nowMs = 50_000L + SLASH_GOAL_ACCEPTED_GRACE_TIMEOUT_MS + 30_000L
                    )
                )
            )
        }

        // Fresh Codex "complete" (and mixed-case/whitespace) terminal status dismisses the accepted /goal receipt.
        for (terminalStatus in listOf("complete", " COMPLETE ")) {
            assertEquals(
                "Expected '$terminalStatus' to dismiss /goal receipt",
                SlashReceiptReconcile.Dismiss,
                reconcileAcceptedSlashReceipt(
                    accepted,
                    baseline.copy(
                        serverGoalId = "goal-new",
                        serverGoalStatus = terminalStatus,
                        serverGoalUpdatedAtMs = 60_000L,
                        nowMs = 61_000L
                    )
                )
            )
        }

        // Fallback to lastCompletedGoalStatus == "complete" dismisses when live runProgress clears on idle.
        assertEquals(
            SlashReceiptReconcile.Dismiss,
            reconcileAcceptedSlashReceipt(
                accepted.copy(observedRunning = true),
                baseline.copy(
                    chatStatus = "idle",
                    serverGoalId = null,
                    serverGoalStatus = null,
                    lastCompletedRunKey = "t2|completed|2026-12-13T10:05:00Z|",
                    lastCompletedGoalStatus = "complete",
                    lastCompletedGoalMode = "long_goal",
                    lastCompletedGoalUpdatedAtMs = 62_000L,
                    nowMs = 63_000L
                )
            )
        )
    }

    @Test fun goalSearchRanksNamesAndAliasesWithoutPluginSkillDescriptionNoise() {
        val goal = SlashCommand("session.goal", "goal", "设置并开始 Codex 目标", source = "builtin", kind = "rpc_action", revision = "r1")
        val compact = SlashCommand("session.compact", "compact", "压缩上下文", source = "builtin", kind = "rpc_action", revision = "r1")
        val plan = SlashCommand("session.plan", "plan", "先规划后实施", source = "builtin", kind = "rpc_action", revision = "r1")
        val skillsGoal = SlashCommand("skill.goal", "skills:goal", "Workspace goal helper", source = "skill", kind = "rpc_action", revision = "r1")
        val goalTracker = SlashCommand("skill.goal-tracker", "goal-tracker", "Track session objectives", source = "skill", kind = "rpc_action", revision = "r1")
        val aliasCmd = SlashCommand(
            "workflow.mission",
            "mission",
            "执行阶段任务",
            source = "workflow",
            kind = "rpc_action",
            revision = "r1",
            aliases = listOf("goal-run", "目标任务")
        )
        val pluginSkills = buildList {
            for (i in 1..30) {
                val slug = if (i == 1) "roadmap" else "doc-$i"
                add(
                    SlashCommand(
                        id = "skill.openai-$i",
                        name = "openai-templates:artifact-template-$slug",
                        description = "Create a structured $slug artifact aligning team goals, project goal criteria, and quarterly milestones.",
                        source = "skill",
                        kind = "rpc_action",
                        revision = "r1"
                    )
                )
            }
            for (i in 1..30) {
                val slug = if (i == 1) "generate-onboarding-and-login" else "design-flow-$i"
                add(
                    SlashCommand(
                        id = "skill.figma-$i",
                        name = "figma:$slug",
                        description = "Inspect Figma frames and align UI deliverables with product goals and design plan.",
                        source = "skill",
                        kind = "rpc_action",
                        revision = "r1"
                    )
                )
            }
            for (i in 1..30) {
                val slug = if (i == 1) "generate-operational-audit-log" else "security-check-$i"
                add(
                    SlashCommand(
                        id = "skill.defense-$i",
                        name = "defense-factory:$slug",
                        description = "Run threat modeling and verify security goal coverage across services.",
                        source = "skill",
                        kind = "rpc_action",
                        revision = "r1"
                    )
                )
            }
        }
        val catalog = SlashCommand.merged(
            SlashCommand.builtins + listOf(goal, compact, plan, skillsGoal, goalTracker, aliasCmd) + pluginSkills
        )

        // Searching /goal or /goa ranks exact name -> exact tail -> prefix name -> prefix alias with ZERO plugin noise.
        assertEquals(
            listOf("goal", "skills:goal", "goal-tracker", "mission"),
            slashMatches(catalog, "goal").map { it.name }
        )
        assertEquals(
            listOf("goal", "goal-tracker", "skills:goal", "mission"),
            slashMatches(catalog, "goa").map { it.name }
        )

        // Even when no direct command name matches (e.g. typo /goals), plugin skills do NOT flood from long English descriptions.
        assertTrue(slashMatches(catalog, "goals").isEmpty())

        // Direct plugin name search still finds matching plugin skills cleanly.
        assertEquals(30, slashMatches(catalog, "figma").size)
        assertEquals(
            listOf("openai-templates:artifact-template-roadmap"),
            slashMatches(catalog, "roadmap").map { it.name }
        )

        // Existing Chinese description and subsequence fallback searches keep working cleanly.
        assertEquals(listOf("compact"), slashMatches(catalog, "压缩").map { it.name })
        assertEquals(listOf("compact"), slashMatches(catalog, "cpt").map { it.name })
        assertEquals(listOf("goal"), slashMatches(SlashCommand.builtins + listOf(goal, compact) + pluginSkills, "目标").map { it.name })
    }
}
