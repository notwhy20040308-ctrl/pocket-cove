package com.lumi.agentpocket

/** Lives with the controller across view replacement. Only accepted gestures consume an ID. */
internal class ThemeDeliveries {
    private val accepted = mutableSetOf<String>()

    @Synchronized
    fun once(operationId: String, submit: () -> Boolean): Boolean {
        if (!accepted.add(operationId)) return false
        var submitted = false
        try {
            submitted = submit()
            return submitted
        } finally {
            if (!submitted) accepted.remove(operationId)
        }
    }
}
