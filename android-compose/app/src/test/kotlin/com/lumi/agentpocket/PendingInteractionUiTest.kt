package com.lumi.agentpocket

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class PendingInteractionUiTest {

    private fun repoRoot(): File =
        generateSequence(File("").absoluteFile) { it.parentFile }
            .first { File(it, "android-compose/app/src/main/kotlin").isDirectory }

    private fun approvalCard(
        id: String = "pi_approval_1",
        rev: Long = 3L,
        sessionId: String = "codex:sess_1",
        platform: String = "codex",
        decisions: List<PendingDecision> = listOf(
            PendingDecision("allow_once", "允许这一次"),
            PendingDecision("deny", "拒绝"),
            PendingDecision("allow_session", "本会话允许", scopeLabel = "仅限当前会话的测试命令"),
            PendingDecision("allow_always", "始终允许", scopeLabel = "仅适用于当前项目的格式检查命令")
        ),
        command: String? = "npm run lint",
        cwd: String? = "/workspace/demo-project",
        preview: String? = "complete",
        changes: List<PendingFileChange>? = listOf(
            PendingFileChange(
                path = "src/App.kt",
                kind = PendingChangeKind(type = "update", movePath = "src/AppMain.kt"),
                diff = "@@ -1,2 +1,2 @@\n-old\n+new"
            )
        ),
        availability: String = "available",
        canAnswer: Boolean = true
    ): PendingInteraction = PendingInteraction(
        schemaVersion = 1,
        interactionId = id,
        revision = rev,
        sessionId = sessionId,
        platform = platform,
        kind = "approval",
        state = "pending",
        summary = "运行格式检查",
        availability = availability,
        canAnswer = canAnswer,
        approval = PendingApproval(
            subject = "运行项目格式检查",
            reason = "此工具请求执行本地命令。",
            decisions = decisions,
            command = command,
            cwd = cwd,
            preview = preview,
            changes = changes
        )
    )

    private fun questionCard(
        id: String = "pi_question_1",
        rev: Long = 2L,
        sessionId: String = "antigravity:sess_2",
        platform: String = "antigravity",
        questions: List<PendingQuestion> = listOf(
            PendingQuestion(
                id = "format",
                prompt = "希望以哪种形式整理输出？",
                mode = "single",
                textPolicy = "supplement",
                skippable = false,
                sensitive = false,
                options = listOf(
                    PendingOption("opt_list", "清晰要点列表", recommended = true, description = "按优先级分点展示"),
                    PendingOption("opt_table", "结构化对比表格", description = "横向对比各项参数")
                ),
                header = "输出格式"
            )
        )
    ): PendingInteraction = PendingInteraction(
        schemaVersion = 1,
        interactionId = id,
        revision = rev,
        sessionId = sessionId,
        platform = platform,
        kind = "question",
        state = "pending",
        summary = "请选择输出格式",
        availability = "available",
        canAnswer = true,
        question = PendingQuestions(items = questions)
    )

    private fun readyState(
        cards: List<PendingInteraction>,
        drafts: Map<String, PendingDraft> = emptyMap(),
        operations: Map<String, PendingOperation> = emptyMap(),
        outcomes: Map<String, PendingOutcome> = emptyMap(),
        answerAllowed: Boolean = true,
        ready: Boolean = true,
        issue: String? = null
    ): PendingInteractionsState {
        val access = cards.map { it.platform to it.kind }.distinct()
            .associateWith { PendingAccess(observe = true, answer = answerAllowed) }
        return PendingInteractionsState(
            scopeId = "scope_test",
            data = PendingProjection(
                feedId = "feed_1",
                seq = 5L,
                cards = cards.associateBy { it.interactionId },
                drafts = drafts,
                operations = operations
            ),
            access = access,
            ready = ready,
            issue = issue,
            outcomes = outcomes
        )
    }

    @Test
    fun approvalCardRendersDynamicDecisionsExposesScopeLabelBeforeSelectionAndSeparatesDraftFromSubmit() {
        val card = approvalCard()
        val initialState = readyState(listOf(card))

        // Before selecting any decision: canSubmit must be false, and scopeLabels must ALREADY be visible!
        assertFalse(initialState.canSubmit(card))
        val initialPresentation = buildPendingApprovalPresentation(card, initialState.data.drafts[card.interactionId])!!
        assertEquals(listOf("allow_once", "deny", "allow_session", "allow_always"), initialPresentation.decisions.map { it.id })
        assertTrue(initialPresentation.decisions.none { it.selected })
        assertEquals("仅限当前会话的测试命令", initialPresentation.decisions.first { it.id == "allow_session" }.scopeLabel)
        assertEquals("仅适用于当前项目的格式检查命令", initialPresentation.decisions.first { it.id == "allow_always" }.scopeLabel)
        assertTrue(initialPresentation.hasExpandableDetail)
        assertFalse(initialPresentation.hasUnreviewableChanges)
        assertEquals("移动/修改", pendingChangeKindLabel(initialPresentation.changes.single().kind))

        // Select allow_always in local draft -> only then canSubmit becomes true
        val draftedState = readyState(
            cards = listOf(card),
            drafts = mapOf(card.interactionId to PendingDraft(revision = card.revision, decision = "allow_always"))
        )
        assertTrue(draftedState.canSubmit(card))
        val draftedPresentation = buildPendingApprovalPresentation(card, draftedState.data.drafts[card.interactionId])!!
        assertEquals("allow_always", draftedPresentation.selectedDecisionId)
        assertEquals("确认始终允许", draftedPresentation.confirmButtonLabel)
        assertFalse(draftedPresentation.confirmIsDanger)
        assertTrue(draftedPresentation.decisions.first { it.id == "allow_always" }.selected)

        // Unknown change kind restricts native decisions to deny only -> UI follows card.decisions dynamically
        val unknownChangeCard = approvalCard(
            changes = listOf(PendingFileChange(path = "a.txt", kind = PendingChangeKind(type = "future"), diff = "+x"))
        )
        val unknownPres = buildPendingApprovalPresentation(unknownChangeCard, null)!!
        assertEquals(listOf("deny"), unknownPres.decisions.map { it.id })
        assertTrue(unknownPres.hasUnreviewableChanges)
    }

    @Test
    fun questionCardSupportsSingleMultiAndAllThreeSupplementCombinations() {
        val card = questionCard()
        val q = card.question!!.items.single()
        val textSpec = resolveQuestionTextInputSpec(q)
        assertTrue(textSpec.visible)
        assertFalse(textSpec.required)
        assertFalse(textSpec.mutuallyExclusiveWithOptions)

        // 1) Only option selected -> canSubmit true
        val pickPlan = computeOptionTogglePlan(q, PendingField(), "opt_list")!!
        assertEquals(listOf("opt_list"), pickPlan.nextOptionIds)
        assertFalse(pickPlan.clearCustomText)
        val onlyOptionState = readyState(
            cards = listOf(card),
            drafts = mapOf(card.interactionId to PendingDraft(card.revision, fields = mapOf(q.id to PendingField(optionIds = pickPlan.nextOptionIds))))
        )
        assertTrue(onlyOptionState.canSubmit(card))
        assertEquals("已选 1 项", buildPendingQuestionGroupSummary(card.question.items, onlyOptionState.data.drafts[card.interactionId], 0).activeQuestionSummary)

        // 2) Only custom free-text opinion -> canSubmit true
        val onlyTextState = readyState(
            cards = listOf(card),
            drafts = mapOf(card.interactionId to PendingDraft(card.revision, fields = mapOf(q.id to PendingField(customText = "按时间轴展示"))))
        )
        assertTrue(onlyTextState.canSubmit(card))
        assertEquals("已填自定义看法", buildPendingQuestionGroupSummary(card.question.items, onlyTextState.data.drafts[card.interactionId], 0).activeQuestionSummary)

        // 3) Option + supplemental custom opinion -> canSubmit true
        val bothState = readyState(
            cards = listOf(card),
            drafts = mapOf(card.interactionId to PendingDraft(card.revision, fields = mapOf(q.id to PendingField(optionIds = listOf("opt_table"), customText = "保留原始单位"))))
        )
        assertTrue(bothState.canSubmit(card))
        assertEquals("已选 1 项 · 已填看法", buildPendingQuestionGroupSummary(card.question.items, bothState.data.drafts[card.interactionId], 0).activeQuestionSummary)

        // Single-select tapping already-selected option toggles off when minSelections == 0
        val toggleOff = computeOptionTogglePlan(q, PendingField(optionIds = listOf("opt_list")), "opt_list")!!
        assertTrue(toggleOff.nextOptionIds.isEmpty())

        // Multi-select respects maxSelections and toggles cleanly
        val multiQ = q.copy(mode = "multi", maxSelections = 2, options = listOf(
            PendingOption("a", "A"), PendingOption("b", "B"), PendingOption("c", "C")
        ))
        val step1 = computeOptionTogglePlan(multiQ, PendingField(optionIds = listOf("a")), "b")!!
        assertEquals(listOf("a", "b"), step1.nextOptionIds)
        val stepClamped = computeOptionTogglePlan(multiQ, PendingField(optionIds = listOf("a", "b")), "c")!!
        assertEquals(listOf("a", "b"), stepClamped.nextOptionIds)
        val stepRemove = computeOptionTogglePlan(multiQ, PendingField(optionIds = listOf("a", "b")), "a")!!
        assertEquals(listOf("b"), stepRemove.nextOptionIds)
    }

    @Test
    fun questionTextPolicyHandlesAlternativeNoneAndRequiredCorrectly() {
        val base = questionCard().question!!.items.single()

        // alternative: selecting option clears custom text; typing text clears options
        val altQ = base.copy(textPolicy = "alternative")
        val altSpec = resolveQuestionTextInputSpec(altQ)
        assertTrue(altSpec.visible)
        assertTrue(altSpec.mutuallyExclusiveWithOptions)
        val optOverText = computeOptionTogglePlan(altQ, PendingField(customText = "我的看法"), "opt_list")!!
        assertEquals(listOf("opt_list"), optOverText.nextOptionIds)
        assertTrue(optOverText.clearCustomText)
        val textOverOpt = computeCustomTextEditPlan(altQ, PendingField(optionIds = listOf("opt_list")), "改用自定义")
        assertEquals("改用自定义", textOverOpt.nextText)
        assertTrue(textOverOpt.clearOptions)

        // none: hides free-text box
        val noneQ = base.copy(textPolicy = "none")
        assertFalse(resolveQuestionTextInputSpec(noneQ).visible)

        // required / text mode: requires non-blank text
        val reqQ = base.copy(mode = "text", textPolicy = "required", options = emptyList())
        val reqSpec = resolveQuestionTextInputSpec(reqQ)
        assertTrue(reqSpec.visible)
        assertTrue(reqSpec.required)
    }

    @Test
    fun multiQuestionGroupTracksProgressAndGatesSubmitUntilAllAnswered() {
        val q1 = PendingQuestion("q1", "第一题", "single", "supplement", false, false, listOf(PendingOption("a", "选项A")))
        val q2 = PendingQuestion("q2", "第二题", "single", "supplement", false, false, listOf(PendingOption("b", "选项B")))
        val card = questionCard(questions = listOf(q1, q2))

        val partialDraft = PendingDraft(card.revision, fields = mapOf("q1" to PendingField(optionIds = listOf("a"))))
        val partialState = readyState(listOf(card), drafts = mapOf(card.interactionId to partialDraft))
        assertFalse(partialState.canSubmit(card))
        val partialSummary = buildPendingQuestionGroupSummary(listOf(q1, q2), partialDraft, 1)
        assertEquals(2, partialSummary.totalQuestions)
        assertEquals(1, partialSummary.answeredQuestions)
        assertEquals("已完成 1/2 题", partialSummary.activeQuestionSummary)

        val completeDraft = PendingDraft(
            card.revision,
            fields = mapOf(
                "q1" to PendingField(optionIds = listOf("a")),
                "q2" to PendingField(customText = "直接按默认继续")
            )
        )
        val completeState = readyState(listOf(card), drafts = mapOf(card.interactionId to completeDraft))
        assertTrue(completeState.canSubmit(card))
        assertEquals(2, buildPendingQuestionGroupSummary(listOf(q1, q2), completeDraft, 1).answeredQuestions)
    }

    @Test
    fun handlesDesktopSettledEmptyListReadOnlyVersionChangeConflictAndRetryStates() {
        val card = approvalCard()

        // Empty list hides both chat focus card and home banner
        assertNull(resolveFocusedPendingCard(emptyList(), null))
        assertNull(buildPendingHomeBannerModel(emptyList(), emptyList()))

        // Desktop answered first -> automatic card removal notice
        assertEquals(
            "桌面端已处理，待办卡片已自动收起",
            detectSettledPendingInteractionNotice(card, emptyList(), emptyMap())
        )
        assertEquals(
            "已提交确认",
            detectSettledPendingInteractionNotice(card, emptyList(), mapOf(card.interactionId to PendingOutcome("ANSWERED", "op1", "answered")))
        )

        // Revision updated on server -> version changed notice
        val updatedCard = card.copy(revision = card.revision + 1)
        assertEquals(
            "待办内容已更新，请核对最新选项",
            detectSettledPendingInteractionNotice(card, listOf(updatedCard), emptyMap())
        )

        // Read-only (e.g. legacy bridge without answer capability)
        val readOnlyState = readyState(listOf(card), answerAllowed = false)
        val readOnlyStatus = resolvePendingCardStatus(readOnlyState, card)
        assertEquals(PendingCardPhase.READ_ONLY, readOnlyStatus.phase)
        assertFalse(readOnlyStatus.canEdit)
        assertFalse(readOnlyStatus.canSubmit)
        assertTrue(readOnlyStatus.statusLine!!.contains("只读"))

        // Reconciling / in-flight operation keeps operationId for receipt check
        val reconcilingOp = PendingOperation("op_123", card.revision, "{}")
        val reconcilingState = readyState(
            cards = listOf(card),
            operations = mapOf(card.interactionId to reconcilingOp),
            outcomes = mapOf(card.interactionId to PendingOutcome("RECONCILING", "op_123"))
        )
        val reconcilingStatus = resolvePendingCardStatus(reconcilingState, card)
        assertEquals(PendingCardPhase.SUBMITTING, reconcilingStatus.phase)
        assertEquals("op_123", reconcilingStatus.operationId)
        assertTrue(reconcilingStatus.canCheckReceipt)

        // Authoritative missing receipt -> retryable failure
        val retryState = readyState(
            cards = listOf(card),
            operations = mapOf(card.interactionId to reconcilingOp),
            outcomes = mapOf(card.interactionId to PendingOutcome("OPERATION_NOT_FOUND", "op_123"))
        )
        val retryStatus = resolvePendingCardStatus(retryState, card)
        assertEquals(PendingCardPhase.RETRYABLE_FAILURE, retryStatus.phase)
        assertTrue(retryStatus.canRetry)

        // Conflict operation -> conflict reopen action
        val conflictOp = PendingOperation("op_123", card.revision, "{}", conflict = true)
        val conflictState = readyState(
            cards = listOf(card),
            operations = mapOf(card.interactionId to conflictOp),
            outcomes = mapOf(card.interactionId to PendingOutcome("OPERATION_CONFLICT", "op_123"))
        )
        val conflictStatus = resolvePendingCardStatus(conflictState, card)
        assertEquals(PendingCardPhase.CONFLICT, conflictStatus.phase)
        assertTrue(conflictStatus.canReopenConflict)

        // Home banner model matches session display title & count
        val session = SessionProjection(
            id = card.sessionId,
            agent = card.platform,
            displayTitle = "主工程会话",
            preview = "",
            status = "running",
            updatedAt = "",
            accountRef = "",
            runHeadline = "",
            turnStartedAt = "",
            sessionKind = "primary",
            modelId = "",
            timestampMs = 0L,
            writable = true,
            capabilities = emptySet(),
            subagentCount = 0,
            activeSubagentCount = 0,
            projectId = "",
            projectName = ""
        )
        val banner = buildPendingHomeBannerModel(listOf(card, questionCard()), listOf(session))!!
        assertEquals(2, banner.totalCount)
        assertEquals("待你确认 · 2 项", banner.badgeTitle)
        assertEquals("主工程会话", banner.sessionTitle)
        assertEquals(session, banner.matchedSession)
    }

    @Test
    fun paperRenderPathHasZeroGlassProbeHitsAndSourceRespectsP1HzArchitectureGuardrails() {
        val hits = mutableListOf<String>()
        val prev = GlassProbe.testTrace
        try {
            GlassProbe.testTrace = GlassTrace { hits.add(it) }
            for (night in listOf(false, true)) {
                for (palette in listOf("mint", "sky", "cream")) {
                    val paperSpec = resolvePendingInteractionSurfaceSpec(paper = true, night = night, palette = palette)
                    assertEquals(PendingSurfaceKind.PAPER_STATIONERY, paperSpec.surfaceKind)
                    assertNull("Paper surface must never select a Liquid Glass tier", paperSpec.cardGlassTier)
                    assertNull("Paper home banner must never select a Liquid Glass tier", paperSpec.homeBannerGlassTier)
                    assertNull("Paper options must never select a Liquid Glass tier", paperSpec.optionGlassTier)
                    assertTrue(paperSpec.usesSerifTitle)

                    val glassSpec = resolvePendingInteractionSurfaceSpec(paper = false, night = night, palette = palette)
                    assertEquals(PendingSurfaceKind.LIQUID_GLASS, glassSpec.surfaceKind)
                    assertEquals(GlassMaterialTier.FLOATING_GEM, glassSpec.cardGlassTier)
                    assertEquals(GlassMaterialTier.CONTENT_CARD, glassSpec.homeBannerGlassTier)
                    assertEquals(GlassMaterialTier.INLAY_CONTROL, glassSpec.optionGlassTier)
                }
            }
            assertEquals("Paper pending surface resolution must trigger 0 GlassProbe hits", emptyList<String>(), hits)
        } finally {
            GlassProbe.testTrace = prev
        }

        val root = repoRoot()
        val glassCall = Regex("""\b(liquidGlass\w*|glassInlay|drawBackdrop|GlassProbe\.hit|StableGlassBottomSheet)\s*\(""")
        val paperIsolatedFiles = listOf(
            "android-compose/app/src/main/kotlin/com/lumi/agentpocket/feature/pending/PendingInteractionCardModels.kt",
            "android-compose/app/src/main/kotlin/com/lumi/agentpocket/feature/pending/PendingInteractionPaperSurfaces.kt"
        )
        for (rel in paperIsolatedFiles) {
            val src = File(root, rel).readText()
            assertFalse("$rel must have strictly 0 LiquidGlass / GlassProbe calls", glassCall.containsMatchIn(src))
        }

        val allNewUiFiles = listOf(
            "android-compose/app/src/main/kotlin/com/lumi/agentpocket/feature/pending/PendingInteractionCardModels.kt",
            "android-compose/app/src/main/kotlin/com/lumi/agentpocket/feature/pending/PendingInteractionPaperSurfaces.kt",
            "android-compose/app/src/main/kotlin/com/lumi/agentpocket/feature/pending/PendingInteractionGlassSurfaces.kt",
            "android-compose/app/src/main/kotlin/com/lumi/agentpocket/feature/pending/PendingInteractionCard.kt"
        )
        val emojiPattern = Regex("""[\uD83C-\uDBFF][\uDC00-\uDFFF]|[\u2600-\u27BF]""")
        for (rel in allNewUiFiles) {
            val src = File(root, rel).readText()
            val codeOnly = src.replace(Regex("""/\*[\s\S]*?\*/"""), "").replace(Regex("""//.*"""), "")
            assertFalse("$rel must never read LocalPaperJournal.current (P-1HZ)", codeOnly.contains("LocalPaperJournal.current"))
            assertFalse("$rel must never use MaterialTheme.colorScheme.surfaceVariant", codeOnly.contains("surfaceVariant"))
            assertFalse("$rel must never contain emoji icons", emojiPattern.containsMatchIn(codeOnly))
        }

        // Verify untouched JournalDirectoryScreen & JournalChatComposer remain free of LocalPaperJournal.current
        for (rel in listOf(
            "android-compose/app/src/main/kotlin/com/lumi/agentpocket/feature/journal/JournalDirectoryScreen.kt",
            "android-compose/app/src/main/kotlin/com/lumi/agentpocket/feature/journal/chat/JournalChatComposer.kt"
        )) {
            val src = File(root, rel).readText()
            assertFalse("$rel must not introduce LocalPaperJournal.current", src.contains("LocalPaperJournal.current"))
        }
    }
}
