package com.lumi.agentpocket

internal interface ChatResources {
    fun initialMode(canSteer: Boolean): WorkbenchModels.SendActionKind
    fun browserFrame(sessionId: String, etag: String?): BrowserFrame? = null
    /** Read recorded events for a completed, visible reply in this resource's host session. */
    suspend fun visibleTurnTools(messageId: String): TurnProcessDetail? = null
    suspend fun searchHistory(query: String): ChatRemoteSearchState? = null
    fun camera(): String
    fun saveCamera(value: String)
    val attachmentHostId: String? get() = null
    fun thumbnail(url: String): android.graphics.Bitmap?
    fun attachment(url: String): java.io.File
    fun children(): List<PocketModels.SessionItem>
    fun childDetail(id: String): SubagentInspectorModels.SubagentDetailView

    fun cachedRichMediaThumb(ref: PocketModels.RichMediaRef): android.graphics.Bitmap? = null
    suspend fun richMediaThumb(messageId: String, ref: PocketModels.RichMediaRef): Pair<android.graphics.Bitmap?, RichMediaOutcome> =
        null to RichMediaOutcome.Failed("未配置富媒体通道")
    suspend fun richMediaFull(messageId: String, ref: PocketModels.RichMediaRef): Pair<android.graphics.Bitmap?, RichMediaOutcome> =
        null to RichMediaOutcome.Failed("未配置富媒体通道")
    suspend fun richMediaFullFile(messageId: String, ref: PocketModels.RichMediaRef): RichMediaOutcome =
        RichMediaOutcome.Failed("未配置富媒体通道")
    fun openRichClip(sessionId: String, ref: PocketModels.RichMediaRef): ClipRangeReader? = null
    suspend fun richMediaClipFile(messageId: String, ref: PocketModels.RichMediaRef): RichMediaOutcome? = null
    suspend fun richMediaAudioFile(messageId: String, ref: PocketModels.RichMediaRef): RichMediaOutcome? = null
    suspend fun richMediaLossless(messageId: String, ref: PocketModels.RichMediaRef): Pair<android.graphics.Bitmap?, RichMediaOutcome> =
        null to RichMediaOutcome.Failed("Unavailable format")
    fun pinRichMedia(ref: PocketModels.RichMediaRef, variant: RichMediaVariant) {}
    fun unpinRichMedia(ref: PocketModels.RichMediaRef, variant: RichMediaVariant) {}
    fun hasShownBubbleSideTuckHint(): Boolean = true
    fun markBubbleSideTuckHintShown() {}
}
