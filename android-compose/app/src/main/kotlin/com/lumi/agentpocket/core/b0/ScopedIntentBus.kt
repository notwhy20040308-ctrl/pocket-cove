package com.lumi.agentpocket

/**
 * Scope-bound, idempotent B0 UiIntentBus implementation.
 * Validates current Scope and draft revision at commit time to prevent cross-session leaks.
 */
internal class ScopedUiIntentBus(
    private val boundScope: B0Scope,
    private val currentScope: () -> B0Scope,
    private val canInsertDraft: () -> Boolean,
    private val currentDraftText: () -> String,
    private val onInsertText: (String) -> Boolean,
    private val onQuickCaptureIdea: ((project: String, title: String, notes: String, tags: String) -> Boolean)? = null
) : UiIntentBus {
    private val ledger = LinkedHashMap<String, Pair<B0Intent, B0Receipt>>()

    override fun submit(id: B0RequestId, intent: B0Intent): B0Receipt {
        val reqKey = id.value.trim()
        if (reqKey.isEmpty()) return B0Receipt.Rejected(B0Refusal.INVALID)

        val prior = ledger[reqKey]
        if (prior != null) {
            return if (prior.first == intent) prior.second else B0Receipt.Rejected(B0Refusal.CONFLICT)
        }

        val liveScope = currentScope()
        if (liveScope != boundScope) {
            return B0Receipt.Rejected(B0Refusal.STALE_SCOPE)
        }

        val receipt: B0Receipt = when (intent) {
            is B0Intent.Insert -> {
                if (!canInsertDraft()) {
                    B0Receipt.Rejected(B0Refusal.DENIED)
                } else if (currentDraftText() != intent.expectedDraftSnapshot) {
                    B0Receipt.Rejected(B0Refusal.STALE_DRAFT)
                } else {
                    val text = when (val payload = intent.payload) {
                        is B0Payload.Text -> payload.value
                        is B0Payload.Quote -> payload.preview
                        is B0Payload.Media -> ""
                    }
                    if (text.isBlank()) {
                        B0Receipt.Rejected(B0Refusal.INVALID)
                    } else if (onInsertText(text)) {
                        B0Receipt.Applied(id)
                    } else {
                        B0Receipt.Rejected(B0Refusal.NO_TARGET)
                    }
                }
            }
            is B0Intent.QuickCaptureIdea -> {
                val cleanTitle = intent.title.trim()
                val capture = onQuickCaptureIdea
                when {
                    cleanTitle.isEmpty() -> B0Receipt.Rejected(B0Refusal.INVALID)
                    boundScope.project.isBlank() -> B0Receipt.Rejected(B0Refusal.NO_TARGET)
                    capture == null -> B0Receipt.Rejected(B0Refusal.DENIED)
                    capture(boundScope.project, cleanTitle, intent.notes.trim(), intent.tags.trim()) -> B0Receipt.Applied(id)
                    else -> B0Receipt.Rejected(B0Refusal.DENIED)
                }
            }
            is B0Intent.Inspect -> {
                if (intent.entityId.isBlank()) B0Receipt.Rejected(B0Refusal.INVALID)
                else B0Receipt.Applied(id)
            }
        }

        if (receipt is B0Receipt.Applied) {
            ledger[reqKey] = intent to receipt
            if (ledger.size > 64) {
                val oldest = ledger.keys.firstOrNull()
                if (oldest != null) ledger.remove(oldest)
            }
        }
        return receipt
    }
}
