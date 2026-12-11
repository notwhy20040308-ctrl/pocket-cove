package com.lumi.agentpocket

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.lumi.agentpocket.ui.contract.extension.ChatPlatformExtension
import com.lumi.agentpocket.ui.contract.extension.ExtensionMessagePhase
import com.lumi.agentpocket.ui.contract.extension.ExtensionPlatformBadge
import org.json.JSONObject
import java.util.Locale

/**
 * Platform-differentiated UI rendering strategy layer (`ui/platforms/PlatformRenderer`).
 *
 * Isolates core platform differences (`codex` / `antigravity` + optional [ChatPlatformExtension]s +
 * generic fallback) behind declarative policies & opaque `message.meta` parsing so generic
 * chat/sheet shells never contain hardcoded platform branches.
 */
data class MessageMetaBadge(
    val label: String,
    val tone: BadgeTone = BadgeTone.NEUTRAL,
    @StringRes val labelRes: Int = 0,
    val labelArgs: List<Any> = emptyList(),
) {
    enum class BadgeTone { NEUTRAL, ACCENT, WARN, LIVE, DANGER }
}

@Composable
internal fun MessageMetaBadge.localizedLabel(): String = when {
    labelRes == 0 -> label
    labelArgs.isEmpty() -> stringResource(labelRes)
    else -> stringResource(labelRes, *labelArgs.toTypedArray())
}

enum class StreamMessagePhase { Unspecified, Commentary, FinalAnswer, Other }

data class MessagePlatformPresentation(
    val isCommentaryPhase: Boolean = false,
    val badges: List<MessageMetaBadge> = emptyList(),
    val collapseCommentaryByDefault: Boolean = false,
    val thoughts: String = "",
    val thoughtsStreaming: Boolean = false,
    val phase: StreamMessagePhase? = null,
)

/**
 * Platform-agnostic parsed thought trace from `message.meta`.
 * Keeps shared thought bubbles working even when optional chat platform extensions are absent.
 */
internal data class TurnThoughtsMeta(
    val thoughts: String = "",
    val thoughtsStreaming: Boolean = false,
) {
    val hasThoughts: Boolean get() = thoughts.isNotBlank()
}

internal fun parseTurnThoughts(meta: JSONObject?): TurnThoughtsMeta {
    if (meta == null) return TurnThoughtsMeta()
    val rawThoughts = if (meta.has("thoughts") && !meta.isNull("thoughts")) {
        (meta.opt("thoughts") as? String)?.trim().orEmpty()
    } else {
        ""
    }
    val streaming = readMetaBoolean(meta, "thoughtsStreaming", "thoughts_streaming")
    return TurnThoughtsMeta(thoughts = rawThoughts, thoughtsStreaming = streaming)
}

private fun readMetaBoolean(meta: JSONObject, vararg keys: String): Boolean {
    for (key in keys) {
        if (!meta.has(key) || meta.isNull(key)) continue
        when (val value = meta.opt(key)) {
            is Boolean -> return value
            is String -> when (value.trim().lowercase(Locale.ROOT)) {
                "true" -> return true
                "false" -> return false
            }
        }
    }
    return false
}

internal fun resolvePlatformLabel(
    agent: String?,
    context: Context? = null,
    descriptors: Map<String, PlatformDescriptor> = emptyMap(),
): String {
    val trimmed = agent.orEmpty().trim()
    if (trimmed.isEmpty()) return ""
    val key = trimmed.lowercase(Locale.ROOT)
    val normalized = PocketExtensionRegistry.normalizePlatformAlias(key)
    descriptors[normalized]?.label?.takeIf { it.isNotBlank() }?.let { return it }
    descriptors[key]?.label?.takeIf { it.isNotBlank() }?.let { return it }
    PocketExtensionRegistry.resolvePlatformDisplayName(trimmed, context)?.takeIf { it.isNotBlank() }?.let { return it }
    return when (key) {
        "codex" -> "Codex"
        "antigravity" -> "Antigravity"
        "apm" -> "APM"
        else -> trimmed.replaceFirstChar { it.uppercase(Locale.ROOT) }
    }
}

@Composable
internal fun localizedPlatformLabel(agent: String?): String {
    val context = LocalContext.current
    val descriptors = LocalPlatformDescriptors.current
    return resolvePlatformLabel(agent = agent, context = context, descriptors = descriptors)
}

interface PlatformRenderer {
    val platformId: String
    val phaseAliases: Map<String, StreamMessagePhase> get() = emptyMap()
    fun nativeMessagePhase(node: PocketModels.TurnNode): String = node.messagePhase()
    val showTelemetryTopStrip: Boolean
    val allowsAttachments: Boolean
    val companionBubbleStyle: Boolean
    val hideBucketsTabWhenUnsupported: Boolean

    fun modelScopeHint(scope: String): String

    @StringRes
    fun modelScopeHintRes(scope: String): Int = when (scope.trim().lowercase(Locale.ROOT)) {
        "runtime" -> R.string.platform_scope_global_default
        else -> R.string.platform_scope_current_session
    }

    fun inspectMessage(
        node: PocketModels.TurnNode,
        isUser: Boolean,
    ): MessagePlatformPresentation = inspectSharedMessagePhase(node, isUser)

    fun shouldShowTelemetryStrip(
        capabilities: Collection<String>?,
        hasModelSettings: Boolean,
        hasContextData: Boolean,
        hasModelId: Boolean,
        isFixture: Boolean,
    ): Boolean {
        if (isFixture || hasModelSettings || hasContextData || hasModelId) {
            return showTelemetryTopStrip || hasModelSettings || hasContextData
        }
        return showTelemetryTopStrip || SessionCapabilities.supportsSessionTelemetry(capabilities)
    }

    fun shouldShowBucketsTab(telemetry: SessionTelemetryModels.SessionTelemetrySnapshot?): Boolean {
        if (!hideBucketsTabWhenUnsupported) return true
        val buckets = telemetry?.buckets ?: return telemetry == null
        return buckets.status != WorkbenchModels.ObservationStatus.UNSUPPORTED
    }
}

private fun extractMetaObject(raw: JSONObject?): JSONObject? {
    if (raw == null) return null
    return raw.optJSONObject("meta")
}

internal fun PocketModels.TurnNode.messagePhase(): String =
    meta?.optString("phase").orEmpty().trim()
        .ifBlank { extractMetaObject(raw)?.optString("phase").orEmpty().trim() }
        .ifBlank { raw?.optString("phase").orEmpty().trim() }
        .lowercase(Locale.ROOT)

/** A registered alias or native projection can normalize a platform-specific phase once for all hosts. */
internal fun PlatformRenderer.eventPhase(
    node: PocketModels.TurnNode,
    presentation: MessagePlatformPresentation? = null,
): StreamMessagePhase {
    val wire = nativeMessagePhase(node).trim().lowercase(Locale.ROOT)
    phaseAliases[wire]?.let { return it }
    return when (wire) {
        "commentary" -> StreamMessagePhase.Commentary
        "final_answer" -> StreamMessagePhase.FinalAnswer
        else -> {
            val native = presentation ?: inspectMessage(node, node.role == "user")
            native.phase ?: when {
                native.isCommentaryPhase -> StreamMessagePhase.Commentary
                wire.isEmpty() -> StreamMessagePhase.Unspecified
                else -> StreamMessagePhase.Other
            }
        }
    }
}

internal fun PlatformRenderer.presentStreamMessage(
    node: PocketModels.TurnNode,
    isUser: Boolean,
): MessagePlatformPresentation {
    val native = inspectMessage(node, isUser)
    val phase = eventPhase(node, native)
    val commentary = !isUser && phase == StreamMessagePhase.Commentary
    val badge = R.string.platform_badge_commentary
    val approval = node.hostApprovalBadge()
    val badges = buildList {
        if (commentary && native.badges.none { it.labelRes == badge }) add(MessageMetaBadge("", labelRes = badge))
        if (approval != null) add(approval)
        addAll(native.badges.filterNot { it.labelRes in approvalBadgeResources })
    }
    return native.copy(
        phase = phase,
        isCommentaryPhase = commentary,
        badges = badges,
        collapseCommentaryByDefault = commentary && node.status == "final",
    )
}

private val approvalBadgeResources = setOf(
    R.string.platform_badge_approval_pending,
    R.string.platform_badge_approval_approved,
    R.string.platform_badge_approval_declined,
)

private fun PocketModels.TurnNode.hostApprovalBadge(): MessageMetaBadge? =
    when (streamApprovalState()) {
        StreamApprovalState.PENDING -> MessageMetaBadge(
            "待审批",
            MessageMetaBadge.BadgeTone.WARN,
            R.string.platform_badge_approval_pending,
        )
        StreamApprovalState.APPROVED -> MessageMetaBadge(
            "已批准",
            MessageMetaBadge.BadgeTone.LIVE,
            R.string.platform_badge_approval_approved,
        )
        StreamApprovalState.DECLINED -> MessageMetaBadge(
            "已拒绝",
            MessageMetaBadge.BadgeTone.DANGER,
            R.string.platform_badge_approval_declined,
        )
        null -> null
    }

internal fun inspectSharedMessagePhase(
    node: PocketModels.TurnNode,
    isUser: Boolean,
    extraBadges: List<MessageMetaBadge> = emptyList(),
): MessagePlatformPresentation {
    if (isUser) return MessagePlatformPresentation(badges = extraBadges)
    val meta = extractMetaObject(node.raw)
    val badges = mutableListOf<MessageMetaBadge>()
    val isCommentary = node.messagePhase() == "commentary"
    if (isCommentary) {
        badges.add(MessageMetaBadge("过程播报", MessageMetaBadge.BadgeTone.NEUTRAL, R.string.platform_badge_commentary))
    }
    node.hostApprovalBadge()?.let(badges::add)
    badges.addAll(extraBadges)
    val detail = parseTurnThoughts(node.meta ?: meta)
    return MessagePlatformPresentation(
        isCommentaryPhase = isCommentary,
        badges = badges,
        thoughts = detail.thoughts,
        thoughtsStreaming = detail.thoughtsStreaming,
        collapseCommentaryByDefault = isCommentary && node.status == "final",
    )
}

internal object CodexPlatformRenderer : PlatformRenderer {
    override val platformId: String = "codex"
    override val showTelemetryTopStrip: Boolean = true
    override val allowsAttachments: Boolean = true
    override val companionBubbleStyle: Boolean = false
    override val hideBucketsTabWhenUnsupported: Boolean = true

    override fun modelScopeHint(scope: String): String = when (scope.trim().lowercase(Locale.ROOT)) {
        "runtime" -> "应用于全局默认"
        else -> "应用于当前会话"
    }

    override fun inspectMessage(node: PocketModels.TurnNode, isUser: Boolean): MessagePlatformPresentation =
        inspectSharedMessagePhase(node, isUser)
}

internal object AntigravityPlatformRenderer : PlatformRenderer {
    override val platformId: String = "antigravity"
    override val showTelemetryTopStrip: Boolean = true
    override val allowsAttachments: Boolean = true
    override val companionBubbleStyle: Boolean = false
    override val hideBucketsTabWhenUnsupported: Boolean = false

    override fun modelScopeHint(scope: String): String = when (scope.trim().lowercase(Locale.ROOT)) {
        "runtime" -> "应用于全局默认"
        else -> "应用于当前会话"
    }

    override fun inspectMessage(node: PocketModels.TurnNode, isUser: Boolean): MessagePlatformPresentation {
        if (isUser) return MessagePlatformPresentation()
        val artifactRef = extractMetaObject(node.raw)?.optString("artifactRef", "").orEmpty().trim()
        val extra = if (artifactRef.isNotEmpty()) {
            val shortRef = artifactRef.take(20)
            listOf(
                MessageMetaBadge(
                    "产物 · $shortRef",
                    MessageMetaBadge.BadgeTone.ACCENT,
                    R.string.platform_badge_artifact,
                    listOf(shortRef),
                ),
            )
        } else {
            emptyList()
        }
        return inspectSharedMessagePhase(node, isUser, extra)
    }
}

internal class ExtensionPlatformRendererAdapter(
    private val extension: ChatPlatformExtension,
) : PlatformRenderer {
    override val platformId: String = extension.platformId
    override val phaseAliases: Map<String, StreamMessagePhase> =
        extension.phaseAliases.mapValues { (_, phase) -> phase.toStreamPhase() }
    override val showTelemetryTopStrip: Boolean = extension.showTelemetryTopStrip
    override val allowsAttachments: Boolean = extension.allowsAttachments
    override val companionBubbleStyle: Boolean = extension.companionBubbleStyle
    override val hideBucketsTabWhenUnsupported: Boolean = extension.hideBucketsTabWhenUnsupported

    override fun modelScopeHint(scope: String): String =
        extension.modelScopeHint(scope).ifBlank {
            when (scope.trim().lowercase(Locale.ROOT)) {
                "runtime" -> "应用于全局默认"
                else -> "应用于当前会话"
            }
        }

    override fun modelScopeHintRes(scope: String): Int {
        val extRes = extension.modelScopeHintRes(scope)
        return if (extRes != 0) extRes else super.modelScopeHintRes(scope)
    }

    override fun shouldShowTelemetryStrip(
        capabilities: Collection<String>?,
        hasModelSettings: Boolean,
        hasContextData: Boolean,
        hasModelId: Boolean,
        isFixture: Boolean,
    ): Boolean = extension.shouldShowTelemetryStrip(
        capabilities = capabilities,
        hasModelSettings = hasModelSettings,
        hasContextData = hasContextData,
        hasModelId = hasModelId,
        isFixture = isFixture,
    ) ?: super.shouldShowTelemetryStrip(capabilities, hasModelSettings, hasContextData, hasModelId, isFixture)

    override fun inspectMessage(node: PocketModels.TurnNode, isUser: Boolean): MessagePlatformPresentation {
        val extPresentation = extension.inspectMessage(
            role = node.role.orEmpty(),
            raw = node.raw,
            meta = node.meta,
            isUser = isUser,
        ) ?: return inspectSharedMessagePhase(node, isUser)
        val extraBadges = extPresentation.badges.map { it.toAppBadge() }
        val base = inspectSharedMessagePhase(node, isUser, extraBadges)
        return base.copy(
            isCommentaryPhase = base.isCommentaryPhase || extPresentation.isCommentaryPhase,
            thoughts = extPresentation.thoughts.ifBlank { base.thoughts },
            thoughtsStreaming = extPresentation.thoughtsStreaming || base.thoughtsStreaming,
            phase = extPresentation.phase?.toStreamPhase() ?: base.phase,
        )
    }
}

private fun ExtensionMessagePhase.toStreamPhase(): StreamMessagePhase = when (this) {
    ExtensionMessagePhase.Unspecified -> StreamMessagePhase.Unspecified
    ExtensionMessagePhase.Commentary -> StreamMessagePhase.Commentary
    ExtensionMessagePhase.FinalAnswer -> StreamMessagePhase.FinalAnswer
    ExtensionMessagePhase.Other -> StreamMessagePhase.Other
}

private fun ExtensionPlatformBadge.toAppBadge(): MessageMetaBadge = MessageMetaBadge(
    label = label,
    tone = when (tone) {
        ExtensionPlatformBadge.Tone.NEUTRAL -> MessageMetaBadge.BadgeTone.NEUTRAL
        ExtensionPlatformBadge.Tone.ACCENT -> MessageMetaBadge.BadgeTone.ACCENT
        ExtensionPlatformBadge.Tone.WARN -> MessageMetaBadge.BadgeTone.WARN
        ExtensionPlatformBadge.Tone.LIVE -> MessageMetaBadge.BadgeTone.LIVE
        ExtensionPlatformBadge.Tone.DANGER -> MessageMetaBadge.BadgeTone.DANGER
    },
    labelRes = labelRes,
    labelArgs = labelArgs,
)

internal object GenericFallbackRenderer : PlatformRenderer {
    override val platformId: String = "generic"
    override val showTelemetryTopStrip: Boolean = false
    override val allowsAttachments: Boolean = true
    override val companionBubbleStyle: Boolean = false
    override val hideBucketsTabWhenUnsupported: Boolean = true

    override fun modelScopeHint(scope: String): String = when (scope.trim().lowercase(Locale.ROOT)) {
        "runtime" -> "应用于全局默认"
        else -> "应用于当前会话"
    }

    override fun inspectMessage(node: PocketModels.TurnNode, isUser: Boolean): MessagePlatformPresentation =
        inspectSharedMessagePhase(node, isUser)
}

object PlatformRendererRegistry {
    fun resolve(agent: String?): PlatformRenderer = ChatPlatformRegistry.Native.resolve(agent).renderer
}
