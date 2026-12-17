package com.lumi.agentpocket.ext.aistudio

import com.lumi.agentpocket.ui.contract.extension.ExtensionHostServices
import com.lumi.agentpocket.ui.contract.extension.ExtensionHttpClient
import com.lumi.agentpocket.ui.contract.extension.ExtensionHttpError
import com.lumi.agentpocket.ui.contract.extension.ExtensionRemoteModelSummary
import com.lumi.agentpocket.ui.contract.extension.ExtensionRemoteTurnAdmission
import com.lumi.agentpocket.ui.contract.extension.ExtensionRemoteTurnReceipt
import com.lumi.agentpocket.ui.contract.extension.ExtensionRemoteTurnStatus
import com.lumi.agentpocket.ui.contract.extension.ExtensionWriteNotAuthorizedException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Natural user-facing copy helpers for AI Studio settings and turn actions.
 */
internal object AiStudioCopy {
    const val OFFLINE_NOT_WRITABLE = "电脑端网页暂未在线，稍后再试"
    const val CONFIG_UNCHANGED = "未修改任何设置"
    const val CONFIG_SAVED = "设置已保存"
    const val INVALID_TURN = "未找到对应轮次"
    const val EMPTY_EDIT_CONTENT = "修改内容不能为空"

    fun fetchConfigFailed(reason: String): String = "暂无法读取页面设置：$reason"

    fun saveConfigFailed(reason: String): String = "保存设置失败：$reason"

    fun turnActionSuccess(action: AiStudioTurnAction): String = when (action) {
        AiStudioTurnAction.RERUN -> "正在重新生成"
        AiStudioTurnAction.DELETE -> "已删除该轮"
        AiStudioTurnAction.EDIT -> "已更新内容"
    }

    fun turnActionFailed(action: AiStudioTurnAction, reason: String): String = when (action) {
        AiStudioTurnAction.RERUN -> "重新生成失败：$reason"
        AiStudioTurnAction.DELETE -> "删除失败：$reason"
        AiStudioTurnAction.EDIT -> "更新内容失败：$reason"
    }

    fun offlineNotWritable(host: ExtensionHostServices): String = host.localizedString(R.string.aistudio_err_offline)
    fun configUnchanged(host: ExtensionHostServices): String = host.localizedString(R.string.aistudio_toast_unchanged)
    fun configSaved(host: ExtensionHostServices): String = host.localizedString(R.string.aistudio_toast_saved)
    fun invalidTurn(host: ExtensionHostServices): String = host.localizedString(R.string.aistudio_err_invalid_turn)
    fun emptyEditContent(host: ExtensionHostServices): String = host.localizedString(R.string.aistudio_err_empty_edit)
    fun fetchConfigFailed(host: ExtensionHostServices, reason: String): String =
        host.localizedString(R.string.aistudio_err_fetch_failed, reason)
    fun saveConfigFailed(host: ExtensionHostServices, reason: String): String =
        host.localizedString(R.string.aistudio_err_save_failed, reason)

    fun turnActionSuccess(host: ExtensionHostServices, action: AiStudioTurnAction): String = host.localizedString(
        when (action) {
            AiStudioTurnAction.RERUN -> R.string.aistudio_turn_rerunning
            AiStudioTurnAction.DELETE -> R.string.aistudio_turn_deleted
            AiStudioTurnAction.EDIT -> R.string.aistudio_turn_edited
        },
    )

    fun turnActionFailed(host: ExtensionHostServices, action: AiStudioTurnAction, reason: String): String =
        host.localizedString(
            when (action) {
                AiStudioTurnAction.RERUN -> R.string.aistudio_turn_rerun_failed
                AiStudioTurnAction.DELETE -> R.string.aistudio_turn_delete_failed
                AiStudioTurnAction.EDIT -> R.string.aistudio_turn_edit_failed
            },
            reason,
        )
}

internal data class AiStudioSessionUiState(
    val sessionId: String = "",
    val config: AiStudioConfigState? = null,
    val loading: Boolean = false,
    val saving: Boolean = false,
)

/**
 * Extension-owned controller for AI Studio live Run Settings / System Instructions sync
 * and per-turn remote actions (rerun, delete, in-place edit).
 */
internal class AiStudioController(
    private val host: ExtensionHostServices,
) {
    private val turnClient = AiStudioTurnClient(host.http)
    private val sessionStates = ConcurrentHashMap<String, MutableStateFlow<AiStudioSessionUiState>>()
    private val summaryStates = ConcurrentHashMap<String, MutableStateFlow<ExtensionRemoteModelSummary?>>()

    fun sessionState(sessionId: String): StateFlow<AiStudioSessionUiState> =
        sessionStateFlow(sessionId).asStateFlow()

    fun summaryState(sessionId: String): StateFlow<ExtensionRemoteModelSummary?> =
        summaryFlow(sessionId).asStateFlow()

    fun clearSessions() {
        sessionStates.clear()
        summaryStates.clear()
    }

    private fun sessionStateFlow(sessionId: String): MutableStateFlow<AiStudioSessionUiState> =
        sessionStates.computeIfAbsent(sessionId) { MutableStateFlow(AiStudioSessionUiState(sessionId = it)) }

    private fun summaryFlow(sessionId: String): MutableStateFlow<ExtensionRemoteModelSummary?> =
        summaryStates.computeIfAbsent(sessionId) { MutableStateFlow(null) }

    private fun publishSummary(sessionId: String, st: AiStudioSessionUiState) {
        val cfg = st.config
        summaryFlow(sessionId).value = if (cfg != null || st.loading) {
            ExtensionRemoteModelSummary(
                modelId = cfg?.modelId.orEmpty(),
                thinkingLevel = cfg?.thinkingLevel.orEmpty(),
                loading = st.loading,
            )
        } else {
            null
        }
    }

    fun fetchStudioConfig(
        sessionId: String,
        onLoaded: (AiStudioConfigState?) -> Unit = {},
    ) {
        val sid = sessionId.trim()
        if (sid.isEmpty()) {
            host.scope.launch(Dispatchers.Main) { onLoaded(null) }
            return
        }
        val flow = sessionStateFlow(sid)
        flow.update { it.copy(loading = true) }
        publishSummary(sid, flow.value)
        host.scope.launch(Dispatchers.IO) {
            try {
                val encoded = URLEncoder.encode(sid, "UTF-8")
                val res = host.http.request(
                    "GET",
                    "/api/agents/sessions/$encoded/studio-config",
                    null,
                )
                val parsed = parseStudioConfig(res, sid)
                withContext(Dispatchers.Main) {
                    flow.update { it.copy(config = parsed, loading = false) }
                    publishSummary(sid, flow.value)
                    onLoaded(parsed)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val msg = host.formatError(e, scene = "aistudio_config")
                withContext(Dispatchers.Main) {
                    flow.update { it.copy(loading = false) }
                    publishSummary(sid, flow.value)
                    host.showToast(AiStudioCopy.fetchConfigFailed(host, msg))
                    onLoaded(null)
                }
            }
        }
    }

    fun patchStudioConfig(
        sessionId: String,
        before: AiStudioConfigState,
        after: AiStudioConfigState,
        onDone: (Boolean) -> Unit = {},
    ) {
        val sid = sessionId.trim()
        if (sid.isEmpty()) {
            host.scope.launch(Dispatchers.Main) { onDone(false) }
            return
        }
        if (!before.writable) {
            host.scope.launch(Dispatchers.Main) {
                host.showToast(AiStudioCopy.offlineNotWritable(host))
                onDone(false)
            }
            return
        }
        val opId = "op-" + UUID.randomUUID().toString()
        val body = buildStudioConfigPatchBody(opId, before, after)
        if (body.length() <= 1) {
            host.scope.launch(Dispatchers.Main) {
                host.showToast(AiStudioCopy.configUnchanged(host))
                onDone(true)
            }
            return
        }
        val flow = sessionStateFlow(sid)
        flow.update { it.copy(saving = true) }
        host.scope.launch(Dispatchers.IO) {
            try {
                val encoded = URLEncoder.encode(sid, "UTF-8")
                host.http.request(
                    "PATCH",
                    "/api/agents/sessions/$encoded/studio-config",
                    body,
                )
                withContext(Dispatchers.Main) {
                    flow.update { it.copy(config = after, saving = false) }
                    publishSummary(sid, flow.value)
                    host.showToast(AiStudioCopy.configSaved(host))
                    onDone(true)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val msg = host.formatError(e, scene = "aistudio_config")
                withContext(Dispatchers.Main) {
                    flow.update { it.copy(saving = false) }
                    host.showToast(AiStudioCopy.saveConfigFailed(host, msg))
                    onDone(false)
                }
            }
        }
    }

    fun performTurnAction(
        command: AiStudioTurnCommand,
        canSubmit: () -> Boolean,
        onDone: (ExtensionRemoteTurnReceipt) -> Unit,
    ) {
        if (!canSubmit()) {
            onDone(ExtensionRemoteTurnReceipt.NotSent)
            return
        }
        runTurnRequest(command, onDone) { turnClient.submit(command, canSubmit) }
    }

    fun readTurnReceipt(
        command: AiStudioTurnCommand,
        onDone: (ExtensionRemoteTurnReceipt) -> Unit,
    ) = runTurnRequest(command, onDone) { turnClient.readReceipt(command) }

    private fun runTurnRequest(
        command: AiStudioTurnCommand,
        onDone: (ExtensionRemoteTurnReceipt) -> Unit,
        request: () -> ExtensionRemoteTurnReceipt,
    ) = host.scope.launch(Dispatchers.IO) {
        val receipt = request()
        withContext(Dispatchers.Main) {
            onDone(receipt)
            if (receipt.status == ExtensionRemoteTurnStatus.APPLIED ||
                receipt.status == ExtensionRemoteTurnStatus.COMPLETED
            ) {
                host.notifySessionMutated(command.sessionId)
            }
        }
    }
}

internal class AiStudioTurnClient(
    private val post: (String, JSONObject, () -> Boolean) -> JSONObject,
    private val read: (String) -> JSONObject,
) {
    constructor(http: ExtensionHttpClient) : this(
        { path, body, canWrite -> http.requestGuardedPost(path, body, canWrite) },
        { path -> http.request("GET", path, null) },
    )

    constructor(request: (String, String, JSONObject?) -> JSONObject) : this(
        { path, body, _ -> request("POST", path, body) },
        { path -> request("GET", path, null) },
    )

    fun submit(command: AiStudioTurnCommand, canSubmit: () -> Boolean = { true }): ExtensionRemoteTurnReceipt {
        if (!canSubmit()) return ExtensionRemoteTurnReceipt.NotSent
        val path = "/api/agents/sessions/${encode(command.sessionId)}/turn-action"
        val body = buildTurnActionBody(command.operationId, command.action, command.target.nativeIndex, command.text)
        return try {
            parseReceipt(command, post(path, body, canSubmit))
        } catch (e: CancellationException) {
            throw e
        } catch (_: ExtensionWriteNotAuthorizedException) {
            ExtensionRemoteTurnReceipt.NotSent
        } catch (e: ExtensionHttpError) {
            if (e.beforeRequestStage != null || e.status == 0) {
                return when {
                    e.wasPreRequestRejected -> failedReceipt(e.code.ifBlank { null })
                    e.wasNotForwarded -> beforeAdmissionFailure()
                    else -> ExtensionRemoteTurnReceipt(ExtensionRemoteTurnStatus.UNKNOWN)
                }
            }
            val attached = e.detail.optJSONObject("operationReceipt")?.let { parseReceipt(command, it) }
            when {
                attached?.admission == ExtensionRemoteTurnAdmission.REGISTERED -> attached
                e.code == "SESSION_CHANGE_UNCERTAIN" -> ExtensionRemoteTurnReceipt(
                    status = ExtensionRemoteTurnStatus.UNKNOWN,
                    retrySameRequest = false,
                    failureLabelRes = null,
                    admission = ExtensionRemoteTurnAdmission.REGISTERED,
                )
                e.code == "OP_CONFLICT" -> ExtensionRemoteTurnReceipt(ExtensionRemoteTurnStatus.UNKNOWN)
                !e.earlierRouteFailed && (
                    e.status == 401 || e.status == 407 ||
                        (e.status == 403 && e.wasDefinitelyRejected)
                    ) -> failedReceipt(e.code)
                e.wasNotForwarded || (
                    !e.earlierRouteFailed &&
                        e.status == 503 && e.code == "SESSION_WRITES_HELD" && e.isFromGateway()
                    ) -> beforeAdmissionFailure()
                e.wasDefinitelyRejected -> failedReceipt(e.code)
                else -> ExtensionRemoteTurnReceipt(ExtensionRemoteTurnStatus.UNKNOWN)
            }
        } catch (_: Exception) {
            ExtensionRemoteTurnReceipt(ExtensionRemoteTurnStatus.UNKNOWN)
        }
    }

    fun readReceipt(command: AiStudioTurnCommand): ExtensionRemoteTurnReceipt = try {
        parseReceipt(command, read("/api/operations/${encode(command.operationId)}"))
    } catch (e: CancellationException) {
        throw e
    } catch (e: ExtensionHttpError) {
        val missing = e.status == 404 &&
            e.code == "OPERATION_NOT_FOUND" &&
            e.beforeRequestStage == null &&
            e.isFromGateway() &&
            !e.confirmedNotForwarded &&
            !e.earlierRouteFailed &&
            (e.detail.isNull("operationId") || e.detail.optString("operationId") == command.operationId)
        ExtensionRemoteTurnReceipt(
            if (missing) ExtensionRemoteTurnStatus.MISSING else ExtensionRemoteTurnStatus.UNKNOWN,
        )
    } catch (_: Exception) {
        ExtensionRemoteTurnReceipt(ExtensionRemoteTurnStatus.UNKNOWN)
    }

    private fun ExtensionHttpError.isFromGateway(): Boolean =
        (hop.isEmpty() || hop == "gateway") &&
            (upstreamStatus == 0 || upstreamStatus == status) &&
            (upstreamCode.isEmpty() || upstreamCode == code)

    private fun beforeAdmissionFailure(): ExtensionRemoteTurnReceipt = ExtensionRemoteTurnReceipt(
        status = ExtensionRemoteTurnStatus.UNKNOWN,
        retrySameRequest = true,
        failureLabelRes = null,
        admission = ExtensionRemoteTurnAdmission.NOT_FORWARDED,
    )

    private fun parseReceipt(command: AiStudioTurnCommand, wire: JSONObject): ExtensionRemoteTurnReceipt {
        val detail = wire.optJSONObject("result") ?: wire
        if (wire.optString("operationId") != command.operationId ||
            listOf(wire, detail).any { !it.isNull("sessionId") && it.optString("sessionId") != command.sessionId }
        ) return ExtensionRemoteTurnReceipt(ExtensionRemoteTurnStatus.UNKNOWN)
        val outer = wire.optString("receiptState")
        if (outer == "rejected") {
            return failedReceipt(wire.optString("error")).copy(admission = ExtensionRemoteTurnAdmission.REGISTERED)
        }
        if (outer == "accepted" && detail === wire) {
            return registeredReceipt(ExtensionRemoteTurnStatus.ACCEPTED)
        }
        val recorded = outer in setOf("accepted", "uncertain", "completed", "queued", "applied")
        val unconfirmed = ExtensionRemoteTurnReceipt(
            status = ExtensionRemoteTurnStatus.UNKNOWN,
            retrySameRequest = false,
            failureLabelRes = null,
            admission = if (recorded) ExtensionRemoteTurnAdmission.REGISTERED else ExtensionRemoteTurnAdmission.UNCONFIRMED,
        )
        if (detail.optString("operationId") != command.operationId ||
            detail.optString("action") != command.action.wireName ||
            detail.optInt("turnIndex", -1) != command.target.nativeIndex
        ) return unconfirmed
        return when (detail.optString("state")) {
            "queued" -> registeredReceipt(ExtensionRemoteTurnStatus.QUEUED)
            "applied" -> registeredReceipt(ExtensionRemoteTurnStatus.APPLIED)
            "completed" -> registeredReceipt(ExtensionRemoteTurnStatus.COMPLETED)
            "failed", "rejected" -> failedReceipt(detail.optString("error")).copy(
                admission = ExtensionRemoteTurnAdmission.REGISTERED,
            )
            else -> unconfirmed
        }
    }

    private fun registeredReceipt(status: ExtensionRemoteTurnStatus): ExtensionRemoteTurnReceipt =
        ExtensionRemoteTurnReceipt(
            status = status,
            retrySameRequest = false,
            failureLabelRes = null,
            admission = ExtensionRemoteTurnAdmission.REGISTERED,
        )

    private fun failedReceipt(code: String?): ExtensionRemoteTurnReceipt {
        val label = when (code) {
            "STUDIO_TURN_CHANGED" -> R.string.aistudio_remote_turn_failure_turn_changed
            "STUDIO_WORKER_CHANGED" -> R.string.aistudio_remote_turn_failure_worker_changed
            else -> null
        }
        return ExtensionRemoteTurnReceipt(
            status = ExtensionRemoteTurnStatus.FAILED,
            retrySameRequest = false,
            failureLabelRes = label,
        )
    }

    private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8")
}
