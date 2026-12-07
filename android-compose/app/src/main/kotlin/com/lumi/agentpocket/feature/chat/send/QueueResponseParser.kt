package com.lumi.agentpocket

import com.lumi.agentpocket.SessionSendController.Companion.PromoteActionOutcome
import com.lumi.agentpocket.SessionSendController.Companion.PromoteErrorRecovery
import com.lumi.agentpocket.SessionSendController.Companion.RecalledInput
import com.lumi.agentpocket.SessionSendController.Companion.StopOutcome
import java.util.Locale
import org.json.JSONObject

internal object QueueResponseParser {
    private val PROMOTE_FAILURE_STATES = setOf("rejected", "error", "failed")

    internal fun parsePromoteResponse(
        res: JSONObject,
        fallbackText: String,
        fallbackActionOpId: String
    ): PromoteActionOutcome {
        val topOk = res.optBoolean("ok", true)
        val opObj = res.optJSONObject("operation")
        val promotedObj = res.optJSONObject("promoted")
        val recalled = parseRecalledInput(res)
        val opState = opObj?.let {
            firstNonBlankField(it, "receiptState", it, "state", it, "status", it, "queueDisposition")
        }.orEmpty().lowercase(Locale.ROOT)
        val operationCancelled = opState in setOf("cancelled", "promoted", "skipped") ||
            (res.optJSONObject("recalledInput") != null)
        val promotedState = promotedObj?.let {
            firstNonBlankField(it, "receiptState", it, "state", it, "status")
        }.orEmpty().lowercase(Locale.ROOT)
        val promotedExplicitlyFailed = promotedObj != null && (
            !promotedObj.optBoolean("ok", true) ||
                optNonNullString(promotedObj, "error").isNotEmpty() ||
                promotedState in PROMOTE_FAILURE_STATES
            )
        val succeeded = topOk && !promotedExplicitlyFailed && (promotedObj != null || res.optJSONObject("recalledInput") == null)
        val promotedOpId = promotedObj?.let { firstNonBlankField(it, "operationId") }.orEmpty()
            .ifBlank { fallbackActionOpId }
        val promotedMsgId = promotedObj?.let { firstNonBlankField(it, "messageId", it, "id") }.orEmpty()
            .ifBlank { "local-$promotedOpId" }
        val promotedRef = promotedObj?.let { firstNonBlankField(it, "reference") }.orEmpty()
        val promotedText = promotedObj?.let { firstNonBlankField(it, "text") }.orEmpty()
            .ifBlank { fallbackText.trim() }
        val promotedCreatedAt = promotedObj?.let { firstNonBlankField(it, "createdAt") }.orEmpty()
        val detail = listOfNotNull(
            promotedObj?.let { firstNonBlankField(it, "detail", it, "error") }?.takeIf { it.isNotBlank() },
            firstNonBlankField(res, "detail", res, "error").takeIf { it.isNotBlank() }
        ).firstOrNull().orEmpty()
        return PromoteActionOutcome(
            succeeded = succeeded,
            operationCancelled = operationCancelled || succeeded,
            promotedOperationId = promotedOpId,
            promotedMessageId = promotedMsgId,
            promotedState = promotedState.ifBlank { "applied" },
            promotedReference = promotedRef,
            promotedText = promotedText,
            promotedCreatedAt = promotedCreatedAt,
            promotedObj = promotedObj,
            recalledInput = recalled,
            detail = detail
        )
    }

    internal fun parsePromoteErrorRecovery(
        error: PocketHttp.ApiError,
        fallbackText: String
    ): PromoteErrorRecovery? {
        val detail = error.detail
        val opObj = detail.optJSONObject("operation")
        val opState = opObj?.let {
            firstNonBlankField(it, "receiptState", it, "state", it, "status", it, "queueDisposition")
        }.orEmpty().lowercase(Locale.ROOT)
        val hasExplicitRecalled = detail.optJSONObject("recalledInput") != null
        val cancelled = opState in setOf("cancelled", "skipped") || hasExplicitRecalled
        if (!cancelled) return null
        val recalled = parseRecalledInput(detail)
        val text = recalled?.text?.takeIf { it.isNotBlank() } ?: fallbackText.trim()
        val attSource = recalled?.rawPayload ?: opObj?.takeIf { it.has("attachments") }
        if (text.isBlank() && attSource == null) return null
        return PromoteErrorRecovery(recalledText = text, attachmentSource = attSource)
    }

    internal fun parseRecalledInput(res: JSONObject): RecalledInput? {
        val recalled = res.optJSONObject("recalledInput")
        if (recalled != null) {
            val text = recalled.optString("text", "").trim()
            val hasAtts = (recalled.optJSONArray("attachments")?.length() ?: 0) > 0
            if (text.isNotBlank() || hasAtts) {
                return RecalledInput(
                    source = recalled.optString("source", "").trim(),
                    operationId = recalled.optString("operationId", "").trim(),
                    reference = recalled.optString("reference", "").trim(),
                    text = text,
                    rawPayload = recalled
                )
            }
        }
        val op = res.optJSONObject("operation")
        if (op != null) {
            val text = op.optString("text", "").trim()
            val hasAtts = (op.optJSONArray("attachments")?.length() ?: 0) > 0
            if (text.isNotBlank() || hasAtts) {
                return RecalledInput(
                    source = "queued",
                    operationId = op.optString("operationId", "").trim(),
                    reference = op.optString("reference", "").trim(),
                    text = text,
                    rawPayload = op
                )
            }
        }
        return null
    }

    internal fun parseStopResponse(res: JSONObject, isInterrupt: Boolean): StopOutcome {
        val stopped = res.optBoolean("stopped", false)
        val effective = res.optString("effective", "").trim()
        val detail = res.optString("detail", "").trim()
        val cleared = res.optInt("clearedQueueCount", 0)
        val msg = when {
            stopped -> detail.ifBlank {
                if (isInterrupt) "已中断当前轮次" else "紧急中断已生效"
            }
            detail.isNotBlank() -> detail
            effective == "queue_only" && cleared > 0 -> "未中断当前运行，仅清理了 $cleared 条排队消息"
            effective == "queue_only" -> "当前运行未确认停止，请稍后核对状态"
            else -> if (isInterrupt) "未能中断当前轮次，请刷新后重试" else "急停未生效，请刷新后重试"
        }
        return StopOutcome(stopped = stopped, effective = effective, toastMessage = msg)
    }
}
