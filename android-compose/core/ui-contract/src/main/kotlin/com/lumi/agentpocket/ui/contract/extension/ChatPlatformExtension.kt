package com.lumi.agentpocket.ui.contract.extension

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject

/**
 * Declarative badge contributed by a [ChatPlatformExtension] when inspecting a turn message.
 */
@Immutable
public data class ExtensionPlatformBadge(
    val label: String = "",
    val tone: Tone = Tone.NEUTRAL,
    @StringRes val labelRes: Int = 0,
    val labelArgs: List<Any> = emptyList(),
) {
    public enum class Tone {
        NEUTRAL,
        ACCENT,
        WARN,
        LIVE,
        DANGER,
    }
}

public enum class ExtensionMessagePhase {
    Unspecified,
    Commentary,
    FinalAnswer,
    Other,
}

@Immutable
public data class ExtensionMessagePresentation(
    val isCommentaryPhase: Boolean = false,
    val badges: List<ExtensionPlatformBadge> = emptyList(),
    val collapseCommentaryByDefault: Boolean = false,
    val thoughts: String = "",
    val thoughtsStreaming: Boolean = false,
    val phase: ExtensionMessagePhase? = null,
)

public enum class ExtensionRemoteTurnAction {
    RERUN,
    EDIT,
    DELETE,
}

public enum class ExtensionRemoteTurnStatus {
    ACCEPTED,
    QUEUED,
    APPLIED,
    COMPLETED,
    FAILED,
    UNKNOWN,
    BLOCKED,
    MISSING,
}

public enum class ExtensionRemoteTurnAdmission {
    UNCONFIRMED,
    NOT_FORWARDED,
    REGISTERED,
}

@Immutable
public data class ExtensionRemoteTurnReceipt(
    val status: ExtensionRemoteTurnStatus,
    val retrySameRequest: Boolean = false,
    @StringRes val failureLabelRes: Int? = null,
    val admission: ExtensionRemoteTurnAdmission = ExtensionRemoteTurnAdmission.UNCONFIRMED,
) {
    public companion object {
        public val NotSent: ExtensionRemoteTurnReceipt = ExtensionRemoteTurnReceipt(
            status = ExtensionRemoteTurnStatus.BLOCKED,
            retrySameRequest = false,
            failureLabelRes = null,
            admission = ExtensionRemoteTurnAdmission.NOT_FORWARDED,
        )
    }
}

/**
 * Immutable remote turn target resolved by a platform extension from a message snapshot.
 */
public interface ExtensionRemoteTurnTarget {
    public val supported: Set<ExtensionRemoteTurnAction>
    public val authorized: Set<ExtensionRemoteTurnAction>
}

public data class ExtensionRemoteTurnRequest(
    val sessionId: String,
    val operationId: String,
    val action: ExtensionRemoteTurnAction,
    val target: ExtensionRemoteTurnTarget,
    val text: String? = null,
    val canWrite: () -> Boolean = { true },
)

@Immutable
public data class ExtensionRemoteModelSummary(
    val modelId: String = "",
    val thinkingLevel: String = "",
    val loading: Boolean = false,
)

/**
 * Frozen B0 policy contract for platform-owned remote turn actions (rerun/edit/delete & receipt polling).
 */
public interface ExtensionRemoteTurnPolicy {
    public val requiresLiveWriteTracking: Boolean
        get() = false

    public val requiresSendCapability: Boolean
        get() = false

    public fun extractTarget(
        messageId: String,
        role: String,
        text: String,
        raw: JSONObject?,
        meta: JSONObject?,
    ): ExtensionRemoteTurnTarget?

    public fun extractTarget(
        messageId: String,
        role: String,
        status: String,
        operationId: String,
        text: String,
        raw: JSONObject?,
        meta: JSONObject?,
    ): ExtensionRemoteTurnTarget? = extractTarget(messageId, role, text, raw, meta)

    public fun matchesTurn(
        target: ExtensionRemoteTurnTarget,
        turns: List<JSONObject>,
        action: ExtensionRemoteTurnAction? = null,
    ): Boolean

    public fun sameWriteIdentity(
        previous: ExtensionRemoteTurnTarget,
        current: ExtensionRemoteTurnTarget,
    ): Boolean = previous == current

    public fun findUniqueRowIndex(
        target: ExtensionRemoteTurnTarget,
        turns: List<JSONObject>,
    ): Int {
        var found = -1
        for ((index, row) in turns.withIndex()) {
            val candidate = extractTarget(
                messageId = row.optString("id", ""),
                role = row.optString("role", ""),
                status = row.optString("status", "final"),
                operationId = row.optString("operationId", ""),
                text = row.optString("text", ""),
                raw = row,
                meta = row.optJSONObject("meta"),
            )
            if (candidate != null && sameOperationTarget(target, candidate)) {
                if (found != -1) return -1
                found = index
            }
        }
        return found
    }

    public fun sameOperationTarget(
        previous: ExtensionRemoteTurnTarget,
        current: ExtensionRemoteTurnTarget,
    ): Boolean = previous == current

    public fun sameReceiptSource(
        previous: ExtensionRemoteTurnTarget,
        current: ExtensionRemoteTurnTarget,
        sameMessageId: Boolean,
    ): Boolean = sameMessageId || sameOperationTarget(previous, current)

    public val canReadReceipt: Boolean
        get() = false

    public fun submit(
        request: ExtensionRemoteTurnRequest,
        onFinished: (ExtensionRemoteTurnReceipt) -> Unit,
    )

    public fun readReceipt(
        request: ExtensionRemoteTurnRequest,
        onFinished: (ExtensionRemoteTurnReceipt) -> Unit,
    ) {
        onFinished(ExtensionRemoteTurnReceipt(ExtensionRemoteTurnStatus.UNKNOWN))
    }
}

/**
 * Frozen B0 chat platform extension contract for optional platform adapters.
 */
public interface ChatPlatformExtension {
    public val platformId: String

    public val aliases: Set<String>
        get() = emptySet()

    public val displayName: String

    @get:StringRes
    public val displayNameRes: Int
        get() = 0

    public val defaultAccentHex: String
        get() = ""

    public val quickJumpPriority: Int
        get() = Int.MAX_VALUE

    public val opensRemoteModelControls: Boolean
        get() = false

    @get:StringRes
    public val remoteModelControlsLabelRes: Int
        get() = 0

    public val declaresGatewayTurnActions: Boolean
        get() = false

    public val showTelemetryTopStrip: Boolean
        get() = true

    public val allowsAttachments: Boolean
        get() = true

    public val companionBubbleStyle: Boolean
        get() = false

    public val hideBucketsTabWhenUnsupported: Boolean
        get() = false

    public val optimisticMessageIdSkipPrefix: String
        get() = ""

    public val suppressesTurnToolTraceFetch: Boolean
        get() = false

    @get:StringRes
    public val unavailableModelHintRes: Int
        get() = 0

    public val defaultAccountRef: String
        get() = ""

    public val phaseAliases: Map<String, ExtensionMessagePhase>
        get() = emptyMap()

    public val remoteTurnPolicy: ExtensionRemoteTurnPolicy?
        get() = null

    public fun matchesSession(agent: String?, sessionId: String?): Boolean =
        agent.equals(platformId, ignoreCase = true) ||
            aliases.any { it.equals(agent, ignoreCase = true) }

    public fun modelScopeHint(scope: String): String = ""

    @StringRes
    public fun modelScopeHintRes(scope: String): Int = 0

    @StringRes
    public fun projectAssignHintRes(sessionId: String): Int = 0

    public fun shouldShowTelemetryStrip(
        capabilities: Collection<String>?,
        hasModelSettings: Boolean,
        hasContextData: Boolean,
        hasModelId: Boolean,
        isFixture: Boolean,
    ): Boolean? = null

    public fun inspectMessage(
        role: String,
        raw: JSONObject?,
        meta: JSONObject?,
        isUser: Boolean,
    ): ExtensionMessagePresentation? = null

    public fun remoteModelSummary(sessionId: String): StateFlow<ExtensionRemoteModelSummary?>? = null

    public fun refreshRemoteModelControls(sessionId: String) {}

    @Composable
    public fun RemoteModelControlsSheet(
        sessionId: String,
        onDismiss: () -> Unit,
        onOpenTagRules: (() -> Unit)? = null,
    ) {}
}
