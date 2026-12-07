package com.lumi.agentpocket

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.URLEncoder
import java.util.function.BooleanSupplier
import java.util.UUID
import org.json.JSONObject

/**
 * Natural user-facing copy helpers for AI Studio settings and turn actions,
 * avoiding internal pipeline or browser-bridge jargon.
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

    fun offlineNotWritable(ctx: Context): String = ctx.localizedString(R.string.aistudio_err_offline)
    fun configUnchanged(ctx: Context): String = ctx.localizedString(R.string.aistudio_toast_unchanged)
    fun configSaved(ctx: Context): String = ctx.localizedString(R.string.aistudio_toast_saved)
    fun invalidTurn(ctx: Context): String = ctx.localizedString(R.string.aistudio_err_invalid_turn)
    fun emptyEditContent(ctx: Context): String = ctx.localizedString(R.string.aistudio_err_empty_edit)

    fun fetchConfigFailed(ctx: Context, reason: String): String = ctx.localizedString(R.string.aistudio_err_fetch_failed, reason)

    fun saveConfigFailed(ctx: Context, reason: String): String = ctx.localizedString(R.string.aistudio_err_save_failed, reason)

    fun turnActionSuccess(ctx: Context, action: AiStudioTurnAction): String = ctx.localizedString(
        when (action) {
            AiStudioTurnAction.RERUN -> R.string.aistudio_turn_rerunning
            AiStudioTurnAction.DELETE -> R.string.aistudio_turn_deleted
            AiStudioTurnAction.EDIT -> R.string.aistudio_turn_edited
        }
    )

    fun turnActionFailed(ctx: Context, action: AiStudioTurnAction, reason: String): String = ctx.localizedString(
        when (action) {
            AiStudioTurnAction.RERUN -> R.string.aistudio_turn_rerun_failed
            AiStudioTurnAction.DELETE -> R.string.aistudio_turn_delete_failed
            AiStudioTurnAction.EDIT -> R.string.aistudio_turn_edit_failed
        },
        reason
    )
}

/**
 * Domain controller for AI Studio live Run Settings / System Instructions sync
 * and per-turn remote actions (rerun, delete, in-place edit).
 */
class AiStudioController(
    private val appContext: Context,
    private val store: PocketStore,
    private val scope: CoroutineScope,
    private val showToast: (String) -> Unit
) {
    private val turnClient = AiStudioTurnClient(appContext, store)

    /**
     * Fetches the current AI Studio Run Settings snapshot for [sessionId].
     */
    fun fetchStudioConfig(
        sessionId: String,
        onLoaded: (AiStudioConfigState?) -> Unit
    ) {
        val sid = sessionId.trim()
        if (sid.isEmpty()) {
            scope.launch(Dispatchers.Main) { onLoaded(null) }
            return
        }
        scope.launch(Dispatchers.IO) {
            try {
                val encoded = URLEncoder.encode(sid, "UTF-8")
                val res = PocketHttp.request(
                    appContext,
                    store,
                    "GET",
                    "/api/agents/sessions/$encoded/studio-config",
                    null
                )
                val parsed = parseStudioConfig(res, sid)
                withContext(Dispatchers.Main) {
                    onLoaded(parsed)
                }
            } catch (e: Exception) {
                val msg = PocketErrorHumanizer.format(e, context = appContext)
                withContext(Dispatchers.Main) {
                    showToast(AiStudioCopy.fetchConfigFailed(appContext, msg))
                    onLoaded(null)
                }
            }
        }
    }

    /**
     * Sends a minimal PATCH diff of changed Run Settings / System Instructions to the live AI Studio page.
     */
    fun patchStudioConfig(
        sessionId: String,
        before: AiStudioConfigState,
        after: AiStudioConfigState,
        onDone: (Boolean) -> Unit
    ) {
        val sid = sessionId.trim()
        if (sid.isEmpty()) {
            scope.launch(Dispatchers.Main) { onDone(false) }
            return
        }
        if (!before.writable) {
            scope.launch(Dispatchers.Main) {
                showToast(AiStudioCopy.offlineNotWritable(appContext))
                onDone(false)
            }
            return
        }
        val opId = "op-" + UUID.randomUUID().toString()
        val body = buildStudioConfigPatchBody(opId, before, after)
        if (body.length() <= 1) {
            scope.launch(Dispatchers.Main) {
                showToast(AiStudioCopy.configUnchanged(appContext))
                onDone(true)
            }
            return
        }
        scope.launch(Dispatchers.IO) {
            try {
                val encoded = URLEncoder.encode(sid, "UTF-8")
                PocketHttp.request(
                    appContext,
                    store,
                    "PATCH",
                    "/api/agents/sessions/$encoded/studio-config",
                    body
                )
                withContext(Dispatchers.Main) {
                    showToast(AiStudioCopy.configSaved(appContext))
                    onDone(true)
                }
            } catch (e: Exception) {
                val msg = PocketErrorHumanizer.format(e, context = appContext)
                withContext(Dispatchers.Main) {
                    showToast(AiStudioCopy.saveConfigFailed(appContext, msg))
                    onDone(false)
                }
            }
        }
    }

    internal fun performTurnAction(
        command: AiStudioTurnCommand,
        canSubmit: () -> Boolean,
        onDone: (RemoteTurnReceipt) -> Unit
    ) = runTurnRequest(onDone) { turnClient.submit(command, canSubmit) }

    internal fun readTurnReceipt(command: AiStudioTurnCommand, onDone: (RemoteTurnReceipt) -> Unit) =
        runTurnRequest(onDone) { turnClient.readReceipt(command) }

    private fun runTurnRequest(onDone: (RemoteTurnReceipt) -> Unit, request: () -> RemoteTurnReceipt) =
        scope.launch(Dispatchers.IO) {
            val receipt = request()
            withContext(Dispatchers.Main) { onDone(receipt) }
        }
}

internal class AiStudioTurnClient(
    private val post: (String, JSONObject, () -> Boolean) -> JSONObject,
    private val read: (String) -> JSONObject
) {
    constructor(context: Context, store: PocketStore) : this(
        { path, body, canWrite -> PocketHttp.requestGuardedPost(context, store, path, body, BooleanSupplier(canWrite)) },
        { path -> PocketHttp.request(context, store, "GET", path, null) }
    )

    constructor(request: (String, String, JSONObject?) -> JSONObject) : this(
        { path, body, _ -> request("POST", path, body) },
        { path -> request("GET", path, null) }
    )

    fun submit(command: AiStudioTurnCommand, canSubmit: () -> Boolean = { true }): RemoteTurnReceipt {
        val allowed = { command.authorization?.revokedReason == null && canSubmit() }
        if (!allowed()) return RemoteTurnReceipt.notSent
        val path = "/api/agents/sessions/${encode(command.sessionId)}/turn-action"
        val body = buildTurnActionBody(command.operationId, command.action, command.target.nativeIndex, command.text)
        return try {
            parseReceipt(command, post(path, body, allowed))
        } catch (e: CancellationException) {
            throw e
        } catch (_: PocketHttp.WriteNotAuthorized) {
            RemoteTurnReceipt.notSent
        } catch (e: PocketHttp.ApiError) {
            if (PocketHttp.beforeRequestStage(e) != null) {
                return when {
                    PocketHttp.wasPreRequestRejected(e) -> failedReceipt(e.code)
                    PocketHttp.wasNotForwarded(e) -> beforeAdmissionFailure()
                    else -> RemoteTurnReceipt(RemoteTurnStatus.UNKNOWN)
                }
            }
            val attached = e.detail.optJSONObject("operationReceipt")?.let { parseReceipt(command, it) }
            when {
                attached?.admission == RemoteTurnAdmission.REGISTERED -> attached
                e.code == "SESSION_CHANGE_UNCERTAIN" -> RemoteTurnReceipt(
                    RemoteTurnStatus.UNKNOWN, false, null, RemoteTurnAdmission.REGISTERED
                )
                e.code == "OP_CONFLICT" -> RemoteTurnReceipt(RemoteTurnStatus.UNKNOWN)
                !e.earlierRouteFailed && (e.status == 401 || e.status == 407 ||
                    e.status == 403 && PocketHttp.wasDefinitelyRejected(e)) -> failedReceipt(e.code)
                PocketHttp.wasNotForwarded(e) || !e.earlierRouteFailed &&
                    e.status == 503 && e.code == "SESSION_WRITES_HELD" && e.isFromGateway() ->
                    beforeAdmissionFailure()
                PocketHttp.wasDefinitelyRejected(e) -> failedReceipt(e.code)
                else -> RemoteTurnReceipt(RemoteTurnStatus.UNKNOWN)
            }
        } catch (e: Exception) {
            when {
                PocketHttp.wasPreRequestRejected(e) -> failedReceipt(null)
                PocketHttp.wasNotForwarded(e) -> beforeAdmissionFailure()
                else -> RemoteTurnReceipt(RemoteTurnStatus.UNKNOWN)
            }
        }
    }

    fun readReceipt(command: AiStudioTurnCommand): RemoteTurnReceipt = try {
        parseReceipt(command, read("/api/operations/${encode(command.operationId)}"))
    } catch (e: CancellationException) {
        throw e
    } catch (e: PocketHttp.ApiError) {
        val missing = e.status == 404 && e.code == "OPERATION_NOT_FOUND" &&
            PocketHttp.beforeRequestStage(e) == null && e.isFromGateway() && !e.confirmedNotForwarded && !e.earlierRouteFailed &&
            (e.detail.isNull("operationId") || e.detail.optString("operationId") == command.operationId)
        RemoteTurnReceipt(if (missing) RemoteTurnStatus.MISSING else RemoteTurnStatus.UNKNOWN)
    } catch (_: Exception) {
        RemoteTurnReceipt(RemoteTurnStatus.UNKNOWN)
    }

    private fun PocketHttp.ApiError.isFromGateway(): Boolean =
        (hop.isEmpty() || hop == "gateway") && (upstreamStatus == 0 || upstreamStatus == status) &&
            (upstreamCode.isEmpty() || upstreamCode == code)

    private fun beforeAdmissionFailure() = RemoteTurnReceipt(
        RemoteTurnStatus.UNKNOWN, true, null, RemoteTurnAdmission.NOT_FORWARDED
    )

    private fun parseReceipt(command: AiStudioTurnCommand, wire: JSONObject): RemoteTurnReceipt {
        val detail = wire.optJSONObject("result") ?: wire
        if (wire.optString("operationId") != command.operationId ||
            listOf(wire, detail).any { !it.isNull("sessionId") && it.optString("sessionId") != command.sessionId }
        ) return RemoteTurnReceipt(RemoteTurnStatus.UNKNOWN)
        val outer = wire.optString("receiptState")
        if (outer == "rejected") return failedReceipt(wire.optString("error")).copy(admission = RemoteTurnAdmission.REGISTERED)
        if (outer == "accepted" && detail === wire) return registeredReceipt(RemoteTurnStatus.ACCEPTED)
        // The parent write can be registered while the browser action is still queued or unknown.
        val recorded = outer in setOf("accepted", "uncertain", "completed", "queued", "applied")
        val unconfirmed = RemoteTurnReceipt(
            RemoteTurnStatus.UNKNOWN, false, null,
            if (recorded) RemoteTurnAdmission.REGISTERED else RemoteTurnAdmission.UNCONFIRMED
        )
        if (detail.optString("operationId") != command.operationId ||
            detail.optString("action") != command.action.wireName ||
            detail.optInt("turnIndex", -1) != command.target.nativeIndex
        ) return unconfirmed
        return when (detail.optString("state")) {
            "queued" -> registeredReceipt(RemoteTurnStatus.QUEUED)
            "applied" -> registeredReceipt(RemoteTurnStatus.APPLIED)
            "completed" -> registeredReceipt(RemoteTurnStatus.COMPLETED)
            "failed", "rejected" -> failedReceipt(detail.optString("error")).copy(admission = RemoteTurnAdmission.REGISTERED)
            else -> unconfirmed
        }
    }

    private fun registeredReceipt(status: RemoteTurnStatus) =
        RemoteTurnReceipt(status, false, null, RemoteTurnAdmission.REGISTERED)

    private fun failedReceipt(code: String?): RemoteTurnReceipt {
        val label = when (code) {
            "STUDIO_TURN_CHANGED" -> R.string.remote_turn_failure_turn_changed
            "STUDIO_WORKER_CHANGED" -> R.string.remote_turn_failure_worker_changed
            else -> null
        }
        return RemoteTurnReceipt(RemoteTurnStatus.FAILED, retrySameRequest = false, failureLabel = label)
    }

    private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8")
}
