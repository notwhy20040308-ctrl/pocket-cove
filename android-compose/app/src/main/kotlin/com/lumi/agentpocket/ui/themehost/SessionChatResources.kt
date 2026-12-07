package com.lumi.agentpocket

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.URLEncoder

internal val LocalToolChatResources = androidx.compose.runtime.staticCompositionLocalOf<SessionChatResources?> { null }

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
    override fun camera(): String = store.get("map_cam:$parentSessionId", "")
    override fun saveCamera(value: String) = store.put("map_cam:$parentSessionId", value)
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

    override suspend fun visibleTurnTools(messageId: String): TurnProcessDetail = withContext(Dispatchers.IO) {
        fetchTurnProcessDetail(ctx, store, parentSessionId, messageId)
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
