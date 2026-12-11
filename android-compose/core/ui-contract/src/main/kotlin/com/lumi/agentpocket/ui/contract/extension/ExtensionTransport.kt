package com.lumi.agentpocket.ui.contract.extension

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.CoroutineScope
import org.json.JSONObject
import java.io.IOException

/**
 * Structured HTTP error surfaced across the B0 extension boundary, preserving route, hop,
 * upstream, and pre-request rejection semantics from the host transport layer.
 */
public class ExtensionHttpError(
    public val status: Int,
    public val code: String = "",
    public val detail: JSONObject = JSONObject(),
    public val channel: String = "",
    public val hop: String = "",
    public val upstreamStatus: Int = 0,
    public val upstreamCode: String = "",
    public val earlierRouteFailed: Boolean = false,
    public val confirmedNotForwarded: Boolean = false,
    public val beforeRequestStage: String? = null,
    public val wasPreRequestRejected: Boolean = false,
    public val wasNotForwarded: Boolean = false,
    public val wasDefinitelyRejected: Boolean = false,
    message: String? = null,
    cause: Throwable? = null,
) : Exception(
    message?.takeIf { it.isNotBlank() }
        ?: detail.optString("message", "").trim().ifBlank { "Request failed ($status)" },
    cause,
)

/**
 * Thrown when live write authorization is withdrawn before an extension's guarded POST body is written.
 */
public class ExtensionWriteNotAuthorizedException(
    message: String = "Write authorization changed before sending",
    cause: Throwable? = null,
) : IOException(message, cause)

/**
 * Host-provided transport facade for optional feature extensions.
 * Implementations delegate to the host's mTLS / LAN / Relay routing without leaking host classes.
 */
public interface ExtensionHttpClient {
    @Throws(Exception::class)
    public fun request(
        method: String,
        path: String,
        body: JSONObject? = null,
    ): JSONObject

    @Throws(Exception::class)
    public fun requestGuardedPost(
        path: String,
        body: JSONObject? = null,
        canWrite: () -> Boolean,
    ): JSONObject
}

/**
 * Host-scoped persistent key-value storage bound to the active paired host [hostId].
 */
public interface ExtensionKeyValueStore {
    public val hostId: String

    public fun get(key: String, fallback: String = ""): String

    public fun put(key: String, value: String)
}

/**
 * Diagnostic route registration mapping a request path prefix to an opt-in diagnostics action & labels.
 */
@Immutable
public data class ExtensionDiagnosticRoute(
    val pathPrefix: String,
    val action: String,
    @StringRes val uiLabelRes: Int = 0,
    @StringRes val networkLabelRes: Int = 0,
) {
    init {
        require(pathPrefix.isNotBlank()) { "ExtensionDiagnosticRoute.pathPrefix must not be blank" }
        require(action.isNotBlank()) { "ExtensionDiagnosticRoute.action must not be blank" }
    }
}

/**
 * Authoritative host capability surface injected into every [PocketFeatureExtension] runtime.
 */
public interface ExtensionHostServices {
    public val appContext: Context
    public val scope: CoroutineScope
    public val http: ExtensionHttpClient
    public val kvStore: ExtensionKeyValueStore

    public fun showToast(message: String)

    public fun localizedString(@StringRes resId: Int, vararg args: Any): String

    public fun formatError(error: Throwable?, scene: String = "general"): String

    public fun notifySessionMutated(sessionId: String? = null)

    public fun registerDiagnosticRoute(
        pathPrefix: String,
        action: String,
        @StringRes uiLabelRes: Int = 0,
        @StringRes networkLabelRes: Int = 0,
    )

    public fun registerDiagnosticCode(code: String) {}
}

/**
 * Process-wide bootstrap bridge allowing Android background components inside optional extensions
 * (such as `JobService` sync workers) to borrow scoped [ExtensionHostServices] without importing `:app`.
 */
public object PocketExtensionBootstrap {
    public interface BackgroundHostRunner {
        @Throws(Exception::class)
        public fun <T> run(context: Context, block: (ExtensionHostServices) -> T): T
    }

    @Volatile
    private var backgroundRunner: BackgroundHostRunner? = null

    public fun install(runner: BackgroundHostRunner) {
        backgroundRunner = runner
    }

    public fun clearForTest() {
        backgroundRunner = null
    }

    public val isInstalled: Boolean
        get() = backgroundRunner != null

    @Throws(Exception::class)
    public fun <T> runWithBackgroundHost(
        context: Context,
        block: (ExtensionHostServices) -> T,
    ): T? {
        val runner = backgroundRunner ?: return null
        return runner.run(context.applicationContext, block)
    }
}
