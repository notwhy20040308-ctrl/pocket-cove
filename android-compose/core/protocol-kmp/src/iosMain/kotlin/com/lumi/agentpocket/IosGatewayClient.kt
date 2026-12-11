package com.lumi.agentpocket

data class IosHealthResult(
    val statusCode: Int,
    val notModified: Boolean = false,
    val etag: String? = null,
    val payload: GatewayHealth? = null,
)

data class IosSessionListResult(
    val statusCode: Int,
    val notModified: Boolean = false,
    val etag: String? = null,
    val payload: SessionListResponse? = null,
)

data class IosSessionMessagesResult(
    val statusCode: Int,
    val notModified: Boolean = false,
    val etag: String? = null,
    val payload: SessionMessagesResponse? = null,
)

data class IosSendMessageResult(
    val statusCode: Int,
    val receipt: SendMessageReceipt? = null,
)

data class IosMarkdownDocumentResult(
    val statusCode: Int,
    val notModified: Boolean = false,
    val etag: String? = null,
    val payload: MarkdownDocumentPayload? = null,
)

/**
 * Concrete non-generic Swift-friendly facade over [PocketGatewayClient] so Swift callers never
 * need runtime Objective-C generic downcasts on `GatewayRead<T>`.
 */
class IosGatewayClient(
    gatewayOrigin: String,
    appKey: String,
    timeoutMillis: Long = 15_000,
) {
    private val client = PocketGatewayClient.createWithAppKey(
        gatewayOrigin = gatewayOrigin,
        appKey = appKey,
        timeoutMillis = timeoutMillis,
    )

    suspend fun health(etag: String?): IosHealthResult = when (val result = client.health(etag)) {
        is GatewayRead.Found -> IosHealthResult(statusCode = 200, etag = result.etag, payload = result.value)
        is GatewayRead.NotModified -> IosHealthResult(statusCode = 304, notModified = true, etag = result.etag)
        is GatewayRead.Failed -> IosHealthResult(statusCode = result.status)
    }

    suspend fun listSessions(limit: Int, agent: String, query: String?, etag: String?): IosSessionListResult =
        when (val result = client.listSessions(limit = limit, agent = agent, query = query, etag = etag)) {
            is GatewayRead.Found -> IosSessionListResult(statusCode = 200, etag = result.etag, payload = result.value)
            is GatewayRead.NotModified -> IosSessionListResult(statusCode = 304, notModified = true, etag = result.etag)
            is GatewayRead.Failed -> IosSessionListResult(statusCode = result.status)
        }

    suspend fun fetchMessages(sessionId: String, limit: Int, before: String?, etag: String?): IosSessionMessagesResult =
        when (val result = client.fetchMessages(sessionId = sessionId, limit = limit, before = before, etag = etag)) {
            is GatewayRead.Found -> IosSessionMessagesResult(statusCode = 200, etag = result.etag, payload = result.value)
            is GatewayRead.NotModified -> IosSessionMessagesResult(statusCode = 304, notModified = true, etag = result.etag)
            is GatewayRead.Failed -> IosSessionMessagesResult(statusCode = result.status)
        }

    suspend fun sendMessage(sessionId: String, text: String, operationId: String?): IosSendMessageResult {
        val opId = operationId?.takeIf { it.isNotBlank() } ?: PocketGatewayClient.generateOperationId(prefix = "ios")
        return when (val result = client.sendMessage(sessionId = sessionId, text = text, operationId = opId)) {
            is GatewayRead.Found -> IosSendMessageResult(statusCode = 202, receipt = result.value)
            is GatewayRead.NotModified -> IosSendMessageResult(statusCode = 304)
            is GatewayRead.Failed -> IosSendMessageResult(statusCode = result.status)
        }
    }

    suspend fun fetchMarkdownDocument(
        sessionId: String,
        messageId: String,
        refIndex: Int,
        rev: String,
        etag: String?,
    ): IosMarkdownDocumentResult = when (
        val result = client.fetchMarkdownDocument(
            sessionId = sessionId,
            messageId = messageId,
            refIndex = refIndex,
            rev = rev,
            etag = etag,
        )
    ) {
        is GatewayRead.Found -> IosMarkdownDocumentResult(statusCode = 200, etag = result.etag, payload = result.value)
        is GatewayRead.NotModified -> IosMarkdownDocumentResult(statusCode = 304, notModified = true, etag = result.etag)
        is GatewayRead.Failed -> IosMarkdownDocumentResult(statusCode = result.status)
    }

    fun close() = client.close()
}
