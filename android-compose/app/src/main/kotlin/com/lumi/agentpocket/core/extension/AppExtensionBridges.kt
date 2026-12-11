package com.lumi.agentpocket

import android.content.Context
import com.lumi.agentpocket.ui.contract.extension.ExtensionHttpClient
import com.lumi.agentpocket.ui.contract.extension.ExtensionHttpError
import com.lumi.agentpocket.ui.contract.extension.ExtensionKeyValueStore
import com.lumi.agentpocket.ui.contract.extension.ExtensionWriteNotAuthorizedException
import org.json.JSONObject

/**
 * Host implementation of [ExtensionHttpClient] delegating directly to [PocketHttp] while mapping
 * host transport exceptions to the frozen B0 [ExtensionHttpError] / [ExtensionWriteNotAuthorizedException].
 */
internal class AppExtensionHttpClient(
    private val context: Context,
    private val storeProvider: () -> PocketStore,
) : ExtensionHttpClient {

    @Throws(Exception::class)
    override fun request(
        method: String,
        path: String,
        body: JSONObject?,
    ): JSONObject = executeMapped {
        PocketHttp.request(context, storeProvider(), method, path, body)
    }

    @Throws(Exception::class)
    override fun requestGuardedPost(
        path: String,
        body: JSONObject?,
        canWrite: () -> Boolean,
    ): JSONObject = executeMapped {
        PocketHttp.requestGuardedPost(context, storeProvider(), path, body) { canWrite() }
    }

    private inline fun <T> executeMapped(block: () -> T): T = try {
        block()
    } catch (e: PocketHttp.ApiError) {
        throw e.toExtensionHttpError()
    } catch (e: PocketHttp.WriteNotAuthorized) {
        throw ExtensionWriteNotAuthorizedException(e.message ?: "Write authorization changed before sending", e)
    } catch (e: Exception) {
        val preRejected = PocketHttp.wasPreRequestRejected(e)
        val notForwarded = PocketHttp.wasNotForwarded(e)
        if (preRejected || notForwarded) {
            throw ExtensionHttpError(
                status = 0,
                wasPreRequestRejected = preRejected,
                wasNotForwarded = notForwarded,
                confirmedNotForwarded = notForwarded,
                message = e.message,
                cause = e,
            )
        }
        throw e
    }

    internal companion object {
        internal fun PocketHttp.ApiError.toExtensionHttpError(): ExtensionHttpError = ExtensionHttpError(
            status = status,
            code = code.orEmpty(),
            detail = detail ?: JSONObject(),
            channel = channel.orEmpty(),
            hop = hop.orEmpty(),
            upstreamStatus = upstreamStatus,
            upstreamCode = upstreamCode.orEmpty(),
            earlierRouteFailed = earlierRouteFailed,
            confirmedNotForwarded = confirmedNotForwarded,
            beforeRequestStage = PocketHttp.beforeRequestStage(this)?.name,
            wasPreRequestRejected = PocketHttp.wasPreRequestRejected(this),
            wasNotForwarded = PocketHttp.wasNotForwarded(this),
            wasDefinitelyRejected = PocketHttp.wasDefinitelyRejected(this),
            message = message,
            cause = this,
        )
    }
}

/**
 * Host implementation of [ExtensionKeyValueStore] backed by [PocketStore]'s per-host `cache` table.
 */
internal class AppExtensionKvStore(
    private val storeProvider: () -> PocketStore,
) : ExtensionKeyValueStore {
    override val hostId: String
        get() = storeProvider().hostId

    override fun get(key: String, fallback: String): String =
        storeProvider().get(key, fallback)

    override fun put(key: String, value: String) {
        storeProvider().put(key, value)
    }
}
