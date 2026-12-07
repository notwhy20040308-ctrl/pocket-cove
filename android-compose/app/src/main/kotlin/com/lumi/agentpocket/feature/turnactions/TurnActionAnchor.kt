package com.lumi.agentpocket

import java.net.URLEncoder
import org.json.JSONObject

/** Native turn identity and, for one of several inputs, the selected message within that turn. */
internal data class TurnActionAnchor(val turnId: String? = null, val messageId: String? = null) {
    init {
        require(turnId == null || turnId.isTurnActionId())
        require(messageId == null || messageId.isTurnActionId())
    }

    val isLatest: Boolean get() = turnId == null && messageId == null

    fun queryString(): String {
        val fields = listOfNotNull(
            turnId?.let { "turnId=" + URLEncoder.encode(it, "UTF-8") },
            messageId?.let { "messageId=" + URLEncoder.encode(it, "UTF-8") }
        )
        return if (fields.isEmpty()) "" else fields.joinToString("&", prefix = "?")
    }

    fun putInto(body: JSONObject): JSONObject = body.apply {
        turnId?.let { put("turnId", it) }
        messageId?.let { put("messageId", it) }
    }

    companion object {
        fun fromConfirmation(choice: JSONObject) = TurnActionAnchor(
            turnId = if (choice.isNull("turnId")) null else choice.get("turnId") as String,
            messageId = if (choice.isNull("messageId")) null else choice.get("messageId") as String
        )
    }
}

internal fun String.isTurnActionId(): Boolean = isNotBlank() && length <= 256 && none { it < ' ' }
