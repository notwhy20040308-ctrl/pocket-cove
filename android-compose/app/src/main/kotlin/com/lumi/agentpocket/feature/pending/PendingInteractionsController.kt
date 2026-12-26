package com.lumi.agentpocket

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/** Global pending feed. UI actions carry the displayed scope/revision; receipt actions carry the original operation ID. */
class PendingInteractionsController internal constructor(
    private val scope: CoroutineScope,
    private val cache: PendingCache,
    private val connect: () -> PendingEndpoint,
    private val lastScope: () -> String,
    private val rememberScope: (String) -> Unit,
    private val notifications: PendingNotifications? = null
) {
    private val mutable = MutableStateFlow(PendingInteractionsState())
    val state: StateFlow<PendingInteractionsState> = mutable.asStateFlow()
    private val serial = Mutex()
    private val receiptWake = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    @Volatile private var generation = 0L
    @Volatile private var active = false
    @Volatile private var offlineDemoMode = false
    @Volatile private var handle: PocketStreamClient.StreamHandle? = null
    private var job: Job? = null
    private var draftPersistJob: Job? = null
    @Volatile private var machine = newMachine()

    private fun newMachine(customCache: PendingCache = cache): PendingInteractionsMachine {
        val version = generation
        return PendingInteractionsMachine(customCache, {
            if (generation == version) {
                mutable.value = if (active || offlineDemoMode) it else it.copy(ready = false)
                if (!offlineDemoMode) notifications?.reconcile(it)
            }
        },
            { generation == version })
    }

    @Synchronized internal fun enterOfflineDemo(
        cards: List<PendingInteraction>,
        onAnswered: ((PendingInteraction) -> Unit)? = null
    ) {
        offlineDemoMode = true
        generation++
        handle?.close()
        job?.cancel()
        val version = generation
        val demoMachine = newMachine(NoopPendingCache)
        machine = demoMachine
        val endpoint = OfflineDemoPendingEndpoint(cards, onAnswered)
        scope.launch(Dispatchers.IO) {
            serial.withLock {
                if (generation != version || !offlineDemoMode) return@withLock
                demoMachine.snapshot(endpoint)
                cards.forEach { card ->
                    if (generation == version && offlineDemoMode) {
                        demoMachine.detail(card.interactionId)
                    }
                }
            }
        }
    }

    @Synchronized internal fun exitOfflineDemo() {
        if (!offlineDemoMode) return
        offlineDemoMode = false
        connectionChanged()
    }

    @Synchronized internal fun resume() {
        if (active) return
        active = true
        if (!offlineDemoMode) start()
    }
    @Synchronized internal fun pause() {
        active = false
        handle?.close()
        job?.cancel()
        draftPersistJob?.cancel()
        val engine = machine
        if (!offlineDemoMode) {
            scope.launch(Dispatchers.IO) {
                runCatching { engine.flushPersist() }
            }
            mutable.value = mutable.value.copy(ready = false)
        }
    }
    @Synchronized internal fun close() {
        offlineDemoMode = false
        pause()
        connectionChanged()
    }

    @Synchronized internal fun connectionChanged() {
        if (offlineDemoMode) return
        generation++
        handle?.close()
        job?.cancel()
        machine = newMachine()
        mutable.value = PendingInteractionsState()
        if (active) start()
    }
    @Synchronized fun refresh() {
        if (offlineDemoMode) return
        if (active) {
            handle?.close()
            job?.cancel()
            start()
        }
    }

    private fun start() {
        val version = generation
        val engine = machine
        job = scope.launch(Dispatchers.IO) {
            var backoff = 1500L
            while (isActive && version == generation) {
                try {
                    val ep = serial.withLock {
                        if (engine.state.scopeId.isEmpty()) lastScope().takeIf { it.isNotEmpty() }?.let(engine::restore)
                        engine.offline("SYNCING")
                        val next = connect()
                        if (!isActive || generation != version) throw CancellationException()
                        engine.snapshot(next)
                        rememberScope(next.scopeId)
                        next
                    }
                    backoff = 1500L
                    listen(version, engine, ep)
                } catch (cancel: CancellationException) { throw cancel }
                catch (e: Exception) {
                    if (!isActive || version != generation) return@launch
                    serial.withLock { engine.offline((e as? PocketHttp.ApiError)?.code ?: "PENDING_UNAVAILABLE") }
                }
                delay(backoff)
                backoff = (backoff * 2).coerceAtMost(30_000L)
            }
        }
    }

    private suspend fun listen(version: Long, engine: PendingInteractionsMachine, ep: PendingEndpoint) = coroutineScope {
        val stream = PocketStreamClient.StreamHandle()
        synchronized(this@PendingInteractionsController) {
            if (!isActive || !active || generation != version) throw CancellationException()
            handle = stream
        }
        val receipts = launch {
            var intervalMs = 600L
            while (isActive && version == generation) {
                if (engine.state.data.operations.none { !it.value.conflict }) {
                    intervalMs = 600L
                    receiptWake.first()
                    continue
                }
                serial.withLock {
                    for ((id, op) in engine.state.data.operations) {
                        if (!isActive || version != generation) return@launch
                        if (op.conflict) continue
                        try {
                            engine.readReceipt(id, op.operationId)
                        } catch (cancel: CancellationException) { throw cancel }
                        catch (e: Exception) { stream.close(); return@launch }
                    }
                }
                if (engine.state.data.operations.none { !it.value.conflict }) {
                    intervalMs = 600L
                    continue
                }
                withTimeoutOrNull(intervalMs) { receiptWake.first() }
                intervalMs = (intervalMs + 400L).coerceAtMost(2500L)
            }
        }
        try {
            val cursor = engine.state.data.let { "${it.feedId}:${it.seq}" }
            ep.stream(cursor, stream, object : PocketStreamClient.SseListener {
                override fun onEvent(eventType: String, id: String, payload: JSONObject) {
                    val accepted = runBlocking {
                        serial.withLock { !stream.isClosed && generation == version && engine.event(eventType, id, payload) }
                    }
                    if (!accepted) stream.close()
                }
                override fun onHttpStatusReset(status: Int, latest: String, source: String): Boolean = true
                override fun onCursorExpired(latest: String) = Unit
                override fun onStatus(text: String) = Unit
                override fun onError(message: String) = Unit
            })
        } finally {
            receipts.cancel()
            stream.close()
            if (generation == version && isActive) serial.withLock { engine.offline("RECONNECTING") }
        }
    }

    private fun action(scopeId: String, saveDraft: Boolean = false, operation: (PendingInteractionsMachine) -> Unit): Job {
        val engine = machine
        return scope.launch(start = CoroutineStart.UNDISPATCHED) {
            serial.withLock {
                withContext(Dispatchers.IO) {
                    if (machine !== engine || (!active && !offlineDemoMode && !saveDraft) || scopeId != engine.state.scopeId) return@withContext
                    try { operation(engine) }
                    catch (cancel: CancellationException) { throw cancel }
                    catch (e: Exception) {
                        if (machine === engine && !offlineDemoMode) {
                            engine.offline((e as? PocketHttp.ApiError)?.code ?: "PENDING_UNAVAILABLE")
                            refresh()
                        }
                    }
                }
            }
        }
    }

    private fun scheduleDraftPersist(engine: PendingInteractionsMachine) {
        if (offlineDemoMode) return
        synchronized(this) {
            draftPersistJob?.cancel()
            draftPersistJob = scope.launch(Dispatchers.IO) {
                delay(250L)
                if (machine === engine && !offlineDemoMode) {
                    runCatching { engine.flushPersist() }
                }
            }
        }
    }

    private fun editDraft(scopeId: String, operation: (PendingInteractionsMachine) -> Unit): Job {
        val engine = machine
        if (scopeId == engine.state.scopeId) {
            operation(engine)
            scheduleDraftPersist(engine)
        }
        return CompletableDeferred(Unit)
    }

    fun openDetail(id: String, scopeId: String = state.value.scopeId) = action(scopeId) { it.detail(id) }
    fun selectDecision(ref: PendingCardRef, decisionId: String) = editDraft(ref.scopeId) { engine ->
        engine.edit(ref, persistNow = false) { card, draft ->
            draft.copy(decision = decisionId).takeIf { card.decisions.any { it.id == decisionId } }
        }
    }
    private fun editField(ref: PendingCardRef, questionId: String, edit: (PendingField) -> PendingField) =
        editDraft(ref.scopeId) { engine ->
            engine.edit(ref, persistNow = false) { card, draft ->
                if (card.question?.items?.any { it.id == questionId && !it.sensitive } != true) null
                else draft.copy(fields = draft.fields + (questionId to edit(draft.fields[questionId] ?: PendingField())))
            }
        }
    fun selectQuestionOptions(
        ref: PendingCardRef,
        questionId: String,
        optionIds: List<String>,
        clearCustomText: Boolean = false
    ): Job {
        val selected = optionIds.toList()
        return editField(ref, questionId) {
            it.copy(
                optionIds = selected,
                customText = if (clearCustomText) "" else it.customText,
                skipped = false
            )
        }
    }
    fun updateQuestionText(
        ref: PendingCardRef,
        questionId: String,
        customText: String,
        clearOptions: Boolean = false
    ): Job = editField(ref, questionId) {
        it.copy(
            optionIds = if (clearOptions) emptyList() else it.optionIds,
            customText = customText,
            skipped = false
        )
    }
    fun setOptions(ref: PendingCardRef, questionId: String, optionIds: List<String>): Job =
        selectQuestionOptions(ref, questionId, optionIds)
    fun setCustomText(ref: PendingCardRef, questionId: String, customText: String): Job =
        updateQuestionText(ref, questionId, customText)
    fun setSkipped(ref: PendingCardRef, questionId: String, skipped: Boolean) =
        editField(ref, questionId) { if (skipped) PendingField(skipped = true) else it.copy(skipped = false) }

    fun reopenAfterConflict(ref: PendingCardRef, operationId: String) = action(ref.scopeId) { it.reopenAfterConflict(ref, operationId) }
    fun submit(ref: PendingCardRef) = action(ref.scopeId) { engine ->
        engine.submit(ref)
        if (engine.state.data.operations.any { !it.value.conflict }) receiptWake.tryEmit(Unit)
    }
    fun dismiss(ref: PendingCardRef, mode: PendingDismissMode) = action(ref.scopeId) { engine ->
        engine.submit(ref, mode)
        if (engine.state.data.operations.any { !it.value.conflict }) receiptWake.tryEmit(Unit)
    }
    fun retry(ref: PendingCardRef, operationId: String) = action(ref.scopeId) { engine ->
        engine.retry(ref.interactionId, operationId)
        if (engine.state.data.operations.any { !it.value.conflict }) receiptWake.tryEmit(Unit)
    }
    fun readReceipt(ref: PendingCardRef, operationId: String) = action(ref.scopeId) { it.readReceipt(ref.interactionId, operationId) }
}

internal fun phonePendingInteractions(context: Context, store: PocketStore, scope: CoroutineScope): PendingInteractionsController {
    fun key() = "pending_last_scope_" + pendingScope(PocketHttp.knownGatewayId(store, PocketHttp.activeEndpoint(store)),
        PocketHttp.activeAppKey(store), store.get("relay_invite", ""),
        store.get("lan_base", BuildConfigLocal.LAN_BASE_URL), store.get("public_base", BuildConfigLocal.PUBLIC_BASE_URL),
        store.get("relay_base", ""), store.get("net_mode", "auto"))
    return PendingInteractionsController(scope, PendingFiles(context), PhonePendingTransport(context, store)::connect,
        { store.get(key(), "") }, { store.put(key(), it) }, PendingNotifications(context.applicationContext, store))
}

private object NoopPendingCache : PendingCache {
    override fun restore(scopeId: String): PendingProjection = PendingProjection()
    override fun store(scopeId: String, data: PendingProjection) = Unit
}

private class OfflineDemoPendingEndpoint(
    initialCards: List<PendingInteraction>,
    private val onAnswered: ((PendingInteraction) -> Unit)?
) : PendingEndpoint {
    private val cards = LinkedHashMap<String, PendingInteraction>().apply {
        initialCards.forEach { put(it.interactionId, it) }
    }
    private val receipts = LinkedHashMap<String, JSONObject>()

    override val scopeId: String = pendingScope("offline-demo", "sandbox-v1")
    override val first: PendingPage = PendingPage(
        feed = "demo-feed-1",
        seq = 1L,
        rows = initialCards.map { it.summaryOnly() },
        next = null
    )
    override val access: Map<Pair<String, String>, PendingAccess> = mapOf(
        ("codex" to "approval") to PendingAccess(observe = true, answer = true),
        ("codex" to "question") to PendingAccess(observe = true, answer = true),
        ("antigravity" to "approval") to PendingAccess(observe = true, answer = true),
        ("antigravity" to "question") to PendingAccess(observe = true, answer = true)
    )

    override fun page(cursor: String?): PendingPage = first.copy(rows = cards.values.map { it.summaryOnly() })

    @Synchronized
    override fun detail(id: String): PendingInteraction =
        cards[id] ?: throw PocketHttp.ApiError(404, JSONObject().put("code", "INTERACTION_NOT_FOUND").put("message", "Not found"))

    @Synchronized
    override fun dismiss(id: String, envelope: String): JSONObject {
        val req = JSONObject(envelope)
        val op = req.getString("operationId")
        receipts[op]?.let { return it }
        val card = cards.getValue(id)
        require(card.kind == "question" && card.revision == req.getLong("expectedRevision"))
        val mode = PendingDismissMode.entries.first { it.wire == req.getString("mode") }
        val result = card.summaryOnly().copy(state = mode.terminal, revision = card.revision + 1, canAnswer = false)
        cards.remove(id)
        return JSONObject().put("ok", true).put("operationId", op)
            .put("interaction", JSONObject(pendingJson.encodeToString(PendingInteraction.serializer(), result)))
            .also { receipts[op] = it }
    }

    @Synchronized
    override fun answer(id: String, envelope: String): JSONObject {
        val req = JSONObject(envelope)
        val opId = req.getString("operationId")
        val existing = cards[id] ?: throw PocketHttp.ApiError(404, JSONObject().put("code", "INTERACTION_GONE").put("message", "Gone"))
        val answered = existing.copy(
            revision = existing.revision + 1L,
            state = "answered",
            canAnswer = false
        )
        cards.remove(id)
        val cardJson = JSONObject(pendingJson.encodeToString(PendingInteraction.serializer(), answered))
        val res = JSONObject().apply {
            put("ok", true)
            put("operationId", opId)
            put("interaction", cardJson)
        }
        receipts[opId] = res
        onAnswered?.invoke(answered)
        return res
    }

    @Synchronized
    override fun receipt(operationId: String): JSONObject =
        receipts[operationId] ?: throw PocketHttp.ApiError(404, JSONObject().put("code", "OPERATION_NOT_FOUND").put("message", "Not found"))

    override fun stream(cursor: String, handle: PocketStreamClient.StreamHandle, listener: PocketStreamClient.SseListener) = Unit
}
