package com.lumi.agentpocket

internal sealed interface PocketIntent {
    data object Back : ControllerIntent
    data object ToggleNight : ControllerIntent
    data object CyclePalette : ControllerIntent
    data object CycleStreamPace : ControllerIntent
    data object ToggleMapMode : ControllerIntent
    data object ToggleLandscape : ControllerIntent
    data object OpenTelemetry : PocketIntent
    data object OpenSettings : PocketIntent
    data object OpenAppUpdate : PocketIntent
    data object Stop : ControllerIntent
    data object ClearGoal : ControllerIntent
    data class Rename(val title: String) : ControllerIntent
    data class PickAttachment(val image: Boolean) : PocketIntent
    data class RetryAttachment(val id: String) : ControllerIntent
    data class RemoveAttachment(val id: String) : ControllerIntent
    data class SelectSendMode(val mode: WorkbenchModels.SendActionKind) : PocketIntent
    data class SessionMenu(val open: Boolean) : PocketIntent
    data class DraftEditor(val open: Boolean) : PocketIntent
    data class Send(val text: String, val mode: String, val operationId: String = java.util.UUID.randomUUID().toString()) : ControllerIntent
    data class UpdateDraft(val text: String) : ControllerIntent
    data object ClearSteerConflict : ControllerIntent
    data object RefreshSession : ControllerIntent
    data class CancelQueuedOp(val id: String) : ControllerIntent
    data class PromoteQueuedOp(val item: QueuedOperationItem) : ControllerIntent
    data class CancelQueuedOnly(val item: QueuedOperationItem) : ControllerIntent
    data class PauseAndEditLastInput(
        val queuedOperationId: String?,
        val fallbackText: String,
        val onRestored: (String) -> Unit = {}
    ) : ControllerIntent
    data class SkipPendingOp(val id: String) : ControllerIntent
    data class EditTurnAndResend(val messageId: String, val text: String) : ControllerIntent
    data object FetchOutline : ControllerIntent
    data class JumpToUnloadedAnchor(val id: String, val complete: (Boolean) -> Unit) : ControllerIntent
    data object FetchModelSettings : ControllerIntent
    data class SaveModelSettings(val model: String, val effort: String, val complete: (Boolean) -> Unit) : ControllerIntent
    data object FetchAiStudioConfig : ControllerIntent
    data class PatchAiStudioConfig(
        val before: AiStudioConfigState,
        val after: AiStudioConfigState,
        val onDone: (Boolean) -> Unit = {}
    ) : ControllerIntent
    data class PerformAiStudioTurnAction(
        val command: AiStudioTurnCommand,
        val onDone: (RemoteTurnReceipt) -> Unit
    ) : ControllerIntent
    data class ReadAiStudioTurnReceipt(
        val command: AiStudioTurnCommand,
        val onDone: (RemoteTurnReceipt) -> Unit
    ) : ControllerIntent
    data class SaveXmlTagRules(val rules: List<XmlTagRule>) : ControllerIntent
    data object ResetXmlTagRules : ControllerIntent
    data object RefreshStatus : ControllerIntent
    data class FetchSessionTelemetry(val scope: String, val force: Boolean) : ControllerIntent
    data object LoadMoreTelemetrySteps : ControllerIntent
    data class SelectFixtureScenario(val scenario: WorkbenchModels.FixtureScenario) : ControllerIntent
    data object EnterOfflineDemo : ControllerIntent
    data object ExitOfflineDemo : ControllerIntent
    data object ResetOfflineDemo : ControllerIntent
    data object OpenConnectionSettings : PocketIntent
    data object OpenQrScanner : PocketIntent
    data object LoadOlder : ControllerIntent
    data object LoadMoreSessions : ControllerIntent
    data class SearchSessions(val query: String) : ControllerIntent
    data class SearchSessionMessages(val query: String, val forceImmediate: Boolean = false) : ControllerIntent
    data class PollReceipt(val id: String) : ControllerIntent
    data object CloseProcess : PocketIntent
    data class OpenProcess(val id: String) : PocketIntent
    data class OpenSubagentSession(val id: String) : PocketIntent
    data class Toast(val message: String) : ControllerIntent
    data class OpenSession(val id: String) : ControllerIntent
    data object Refresh : ControllerIntent
    data object OpenUpdate : PocketIntent
    data class DismissUpdate(val version: Long) : ControllerIntent
    data class OpenCreateSession(val platform: String) : PocketIntent
    data class RequestArchiveSession(val id: String) : PocketIntent
    data class OpenUsageHeatmap(val agent: String?) : PocketIntent
    data class OpenProjectHub(val tab: Int) : PocketIntent
    data object OpenArchitecture : PocketIntent
    data object OpenAntigravityPermissions : PocketIntent
    data object ToggleNotifications : PocketIntent
    data class TaskNotifications(val enabled: Boolean) : PocketIntent
    data object SystemNotifications : PocketIntent
    data object TestNotification : PocketIntent
    data object Connection : PocketIntent
    data object Updates : PocketIntent
    data object Night : ControllerIntent
    data object Palette : ControllerIntent
    data class SelectTheme(val night: Boolean, val palette: String) : ControllerIntent
    data class SelectSkin(val skinId: String) : PocketIntent
    data class PaperJournal(val enabled: Boolean) : PocketIntent
    data class SelectStreamPace(val pace: StreamingRenderPacer.PacePreset) : ControllerIntent
    data class SelectEdgeHandleSide(val left: Boolean) : ControllerIntent
    data class SelectRichMediaCacheQuota(val quotaMb: Int) : ControllerIntent
    data class SelectSessionCacheRetention(val days: Int) : ControllerIntent
    data object ClearRichMediaCache : ControllerIntent
    data object RefreshRichMediaCacheUsage : ControllerIntent
    data object RestorePreviousUiVersion : ControllerIntent
    data object RestoreBuiltinUiVersion : ControllerIntent
    data object FollowStableUiVersion : ControllerIntent
    data class SelectReleaseChannel(val channel: ReleaseChannel) : ControllerIntent
    data object Telemetry : PocketIntent
    data object Fixtures : PocketIntent
    data class ToggleDeveloperArchitecture(val enabled: Boolean) : PocketIntent
    data object Dismiss : PocketIntent
}

internal sealed interface ControllerIntent : PocketIntent

internal typealias PocketDispatch = (PocketIntent) -> Boolean
