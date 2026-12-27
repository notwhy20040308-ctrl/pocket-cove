package com.lumi.agentpocket

import android.content.Context
import java.net.URLEncoder
import kotlinx.coroutines.sync.withPermit

internal val LocalToolChatResources = androidx.compose.runtime.staticCompositionLocalOf<SessionChatResources?> { null }
internal val LocalSessionResourcesFactory = androidx.compose.runtime.staticCompositionLocalOf<((String) -> SessionChatResources?)?> { null }

internal class SessionTurnToolReads(private val load: suspend (String) -> TurnProcessDetail) {
    private val recentTraces = android.util.LruCache<String, TurnProcessDetail>(24)
    private val permits = kotlinx.coroutines.sync.Semaphore(2)

    suspend fun read(messageId: String): TurnProcessDetail {
        recentTraces.get(messageId)?.let { return it }
        return permits.withPermit {
            recentTraces.get(messageId)?.let { return@withPermit it }
            val trace = load(messageId)
            synchronized(recentTraces) {
                recentTraces.get(messageId) ?: trace.also {
                    if (it.cacheable) recentTraces.put(messageId, it)
                }
            }
        }
    }
}

internal class SessionChatResources(
    private val ctx: Context,
    private val store: PocketStore,
    val parentSessionId: String,
    private val agent: String,
    private val richMediaClient: RichMediaClient? = null
) : ChatResources {
    override fun initialMode(canSteer: Boolean) = WorkbenchModels.resolveInitialSendMode(
        store.get("send_mode:$parentSessionId", ""),
        store.get("send_mode_agent:$agent", ""),
        store.get("send_mode_default", ""),
        canSteer
    )
    fun saveMode(mode: WorkbenchModels.SendActionKind) {
        store.put("send_mode:$parentSessionId", mode.wireMode)
        store.put("send_mode_agent:$agent", mode.wireMode)
        store.put("send_mode_default", mode.wireMode)
    }
    override fun browserFrame(sessionId: String, etag: String?): BrowserFrame? {
        require(sessionId == parentSessionId)
        return fetchBrowserFrame(ctx, store, sessionId, etag)
    }
    private val traceReads = SessionTurnToolReads { messageId ->
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            readTurnProcess(ctx, store, parentSessionId, messageId)
        }
    }

    override suspend fun visibleTurnTools(messageId: String): TurnProcessDetail = traceReads.read(messageId)

    override suspend fun searchHistory(query: String): ChatRemoteSearchState? =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            when {
                WorkbenchFixtures.isOfflineDemoSessionId(parentSessionId) ->
                    WorkbenchFixtures.offlineDemoSearchMessages(parentSessionId, query, context = ctx)
                parentSessionId.startsWith("fixture:") -> null
                else -> readSessionMessageSearch(ctx, store, parentSessionId, query)
            }
        }

    override fun camera(): String = store.get("map_cam:$parentSessionId", "")
    override fun saveCamera(value: String) = store.put("map_cam:$parentSessionId", value)
    override val attachmentHostId: String get() = store.hostId
    override fun thumbnail(url: String): android.graphics.Bitmap? {
        val uri = java.net.URI(url)
        require(Regex("/api/attachments/[a-zA-Z0-9_-]{1,128}").matches(uri.rawPath))
        val path = uri.rawPath + (uri.rawQuery?.let { "?$it" } ?: "")
        return PocketAttachmentClient.fetchBitmap(ctx, store, path, 640)
    }
    override fun attachment(url: String) = PocketAttachmentClient.fetchAttachment(ctx, store, url)
    override fun cachedRichMediaThumb(ref: PocketModels.RichMediaRef): android.graphics.Bitmap? =
        richMediaClient?.getCachedThumbBitmapMemoryOnly(parentSessionId, ref, 640)

    override suspend fun richMediaThumb(
        messageId: String,
        ref: PocketModels.RichMediaRef
    ): Pair<android.graphics.Bitmap?, RichMediaOutcome> {
        val client = richMediaClient ?: return null to RichMediaOutcome.Failed(ctx.localizedString(R.string.rich_media_channel_not_ready))
        return client.loadThumbBitmap(parentSessionId, messageId, ref, 640)
    }

    override suspend fun richMediaFull(
        messageId: String,
        ref: PocketModels.RichMediaRef
    ): Pair<android.graphics.Bitmap?, RichMediaOutcome> {
        val client = richMediaClient ?: return null to RichMediaOutcome.Failed(ctx.localizedString(R.string.rich_media_channel_not_ready))
        return client.loadFullBitmap(parentSessionId, messageId, ref, 2560)
    }

    override suspend fun richMediaFullFile(
        messageId: String,
        ref: PocketModels.RichMediaRef
    ): RichMediaOutcome {
        val client = richMediaClient ?: return RichMediaOutcome.Failed(ctx.localizedString(R.string.rich_media_channel_not_ready))
        return if (ref.supportsVariant(RichMediaVariant.FULL)) {
            client.fetchFull(parentSessionId, messageId, ref)
        } else {
            client.fetchThumb(parentSessionId, messageId, ref)
        }
    }

    override fun openRichClip(sessionId: String, ref: PocketModels.RichMediaRef): ClipRangeReader? =
        if (parentSessionId == sessionId) richMediaClient?.openClip(sessionId, ref) else null

    override suspend fun richMediaClipFile(messageId: String, ref: PocketModels.RichMediaRef): RichMediaOutcome {
        val client = richMediaClient ?: return RichMediaOutcome.Failed(ctx.localizedString(R.string.rich_media_channel_not_ready))
        return client.loadClipFile(parentSessionId, messageId, ref)
    }

    override suspend fun richMediaAudioFile(messageId: String, ref: PocketModels.RichMediaRef): RichMediaOutcome {
        val client = richMediaClient ?: return RichMediaOutcome.Failed(ctx.localizedString(R.string.rich_media_channel_not_ready))
        return client.loadAudioFile(parentSessionId, messageId, ref)
    }

    override suspend fun richMediaLossless(messageId: String, ref: PocketModels.RichMediaRef): Pair<android.graphics.Bitmap?, RichMediaOutcome> {
        val client = richMediaClient ?: return null to RichMediaOutcome.Failed(ctx.localizedString(R.string.rich_media_channel_not_ready))
        return client.loadFullBitmap(parentSessionId, messageId, ref, 0, RichMediaVariant.LOSSLESS)
    }

    override fun pinRichMedia(ref: PocketModels.RichMediaRef, variant: RichMediaVariant) {
        richMediaClient?.pin(parentSessionId, ref, variant)
    }

    override fun unpinRichMedia(ref: PocketModels.RichMediaRef, variant: RichMediaVariant) {
        richMediaClient?.unpin(parentSessionId, ref, variant)
    }

    override fun hasShownBubbleSideTuckHint(): Boolean =
        store.get(MessageSideTuckHintSpec.STORE_KEY, "") == "1"

    override fun markBubbleSideTuckHintShown() {
        store.put(MessageSideTuckHintSpec.STORE_KEY, "1")
    }
    @Volatile private var loadedChildren: Map<String, PocketModels.SessionItem> = emptyMap()
    fun child(id: String) = loadedChildren[id]

    override fun children(): List<PocketModels.SessionItem> {
        if (WorkbenchFixtures.isOfflineDemoSessionId(parentSessionId)) {
            return WorkbenchFixtures.offlineDemoSubagentSessions(parentSessionId, ctx)
                .also { items -> loadedChildren = items.associateBy { it.id } }
        }
        val encoded = URLEncoder.encode(parentSessionId, "UTF-8")
        val json = PocketHttp.request(
            ctx,
            store,
            "GET",
            "/api/agents/sessions?parentSessionId=$encoded&includeSubagents=true&limit=50",
            null
        )
        val arr = json.optJSONArray("sessions")
        return buildList<PocketModels.SessionItem> {
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { add(PocketModels.parseSession(it, store)) }
                }
            }
        }.also { items -> loadedChildren = items.associateBy { it.id } }
    }
    override fun childDetail(id: String): SubagentInspectorModels.SubagentDetailView {
        if (WorkbenchFixtures.isOfflineDemoSessionId(id) || WorkbenchFixtures.isOfflineDemoSessionId(parentSessionId)) {
            return SubagentInspectorModels.extractDetailView(WorkbenchFixtures.offlineDemoMessages(id, ctx))
        }
        require(id in loadedChildren)
        val encoded = URLEncoder.encode(id, "UTF-8")
        val json = PocketHttp.request(ctx, store, "GET", "/api/agents/sessions/$encoded/messages?limit=40", null)
        val arr = json.optJSONArray("messages")
        val list = buildList<org.json.JSONObject> {
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let(::add)
                }
            }
        }
        return SubagentInspectorModels.extractDetailView(list)
    }
}
