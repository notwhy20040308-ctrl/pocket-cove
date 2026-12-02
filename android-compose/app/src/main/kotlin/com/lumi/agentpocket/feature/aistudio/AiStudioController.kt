package com.lumi.agentpocket

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.URLEncoder
import java.util.UUID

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

    /**
     * Dispatches a turn-level action (`rerun`, `delete`, or `edit`) to the live AI Studio page.
     */
    fun performTurnAction(
        sessionId: String,
        action: AiStudioTurnAction,
        turnIndex: Int,
        text: String? = null,
        onDone: (Boolean) -> Unit = {}
    ) {
        val sid = sessionId.trim()
        if (sid.isEmpty() || turnIndex < 0) {
            scope.launch(Dispatchers.Main) {
                showToast(AiStudioCopy.invalidTurn(appContext))
                onDone(false)
            }
            return
        }
        if (action == AiStudioTurnAction.EDIT && text.isNullOrBlank()) {
            scope.launch(Dispatchers.Main) {
                showToast(AiStudioCopy.emptyEditContent(appContext))
                onDone(false)
            }
            return
        }
        val opId = "op-" + UUID.randomUUID().toString()
        val body = buildTurnActionBody(opId, action, turnIndex, text)
        scope.launch(Dispatchers.IO) {
            try {
                val encoded = URLEncoder.encode(sid, "UTF-8")
                PocketHttp.request(
                    appContext,
                    store,
                    "POST",
                    "/api/agents/sessions/$encoded/turn-action",
                    body
                )
                withContext(Dispatchers.Main) {
                    showToast(AiStudioCopy.turnActionSuccess(appContext, action))
                    onDone(true)
                }
            } catch (e: Exception) {
                val msg = PocketErrorHumanizer.format(e, context = appContext)
                withContext(Dispatchers.Main) {
                    showToast(AiStudioCopy.turnActionFailed(appContext, action, msg))
                    onDone(false)
                }
            }
        }
    }
}
