package com.lumi.agentpocket

internal enum class ComposerBannerKind { RE_EDIT, INPLACE_EDIT, QUOTE }

internal data class ComposerBanner(
    val sessionId: String,
    val kind: ComposerBannerKind,
    val turn: PocketModels.TurnNode
)

internal sealed class ComposerSubmitPlan {
    data class Reject(val toast: String) : ComposerSubmitPlan()
    data class InPlaceEdit(val turnId: String, val text: String) : ComposerSubmitPlan()
    data class SendMessage(val text: String, val wireMode: String) : ComposerSubmitPlan()
}

internal object ComposerBannerLogic {
    fun activeBannerForSession(banner: ComposerBanner?, currentSessionId: String): ComposerBanner? =
        banner?.takeIf { it.sessionId == currentSessionId }

    fun editedTurnReady(banner: ComposerBanner?, currentSessionId: String, rawText: String): Boolean {
        val active = activeBannerForSession(banner, currentSessionId)
        val turn = active?.takeIf { it.kind == ComposerBannerKind.RE_EDIT }?.turn ?: return true
        return WorkbenchModels.canSubmitEditedTurn(
            turn.fullText,
            rawText,
            alreadySent = turn.status !in setOf("rejected", "cancelled")
        )
    }

    fun buildSubmitPlan(
        banner: ComposerBanner?,
        currentSessionId: String,
        rawText: String,
        wireMode: String
    ): ComposerSubmitPlan {
        val active = activeBannerForSession(banner, currentSessionId)
        val trimmed = rawText.trim()
        if (!editedTurnReady(active, currentSessionId, trimmed)) {
            return ComposerSubmitPlan.Reject("这条已发送，修改后再发")
        }
        return when (active?.kind) {
            ComposerBannerKind.INPLACE_EDIT -> ComposerSubmitPlan.InPlaceEdit(active.turn.id, trimmed)
            ComposerBannerKind.QUOTE -> {
                val quoted = PocketModels.truncate(active.turn.fullText.replace('\n', ' '), 60)
                val finalText = if (trimmed.isEmpty()) "" else "> 引用：$quoted\n\n$trimmed"
                ComposerSubmitPlan.SendMessage(finalText, wireMode)
            }
            else -> ComposerSubmitPlan.SendMessage(rawText, wireMode)
        }
    }
}
