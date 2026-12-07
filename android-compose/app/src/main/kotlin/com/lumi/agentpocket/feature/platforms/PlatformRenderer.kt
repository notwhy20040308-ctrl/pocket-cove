package com.lumi.agentpocket

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import org.json.JSONObject
import java.util.Locale

/**
 * Platform-differentiated UI rendering strategy layer (`ui/platforms/PlatformRenderer`).
 *
 * Isolates all 4 Agent platform differences (`codex` / `antigravity` / `lumi` / `aistudio` + generic fallback)
 * behind declarative policies & opaque `message.meta` extension parsing so generic chat/sheet shells
 * never contain hardcoded `if (agent == ...)` branches.
 */
data class MessageMetaBadge(
    val label: String,
    val tone: BadgeTone = BadgeTone.NEUTRAL,
    @StringRes val labelRes: Int = 0,
    val labelArgs: List<Any> = emptyList()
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
    val phase: StreamMessagePhase? = null
)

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
        isUser: Boolean
    ): MessagePlatformPresentation = inspectSharedMessagePhase(node, isUser)

    fun shouldShowTelemetryStrip(
        capabilities: Collection<String>?,
        hasModelSettings: Boolean,
        hasContextData: Boolean,
        hasModelId: Boolean,
        isFixture: Boolean
    ): Boolean {
        if (isFixture || hasModelSettings || hasContextData || hasModelId) return showTelemetryTopStrip || hasModelSettings || hasContextData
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
    node: PocketModels.TurnNode, presentation: MessagePlatformPresentation? = null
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

internal fun PlatformRenderer.presentStreamMessage(node: PocketModels.TurnNode, isUser: Boolean): MessagePlatformPresentation {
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
    return native.copy(phase = phase, isCommentaryPhase = commentary, badges = badges,
        collapseCommentaryByDefault = commentary && node.status == "final")
}

private val approvalBadgeResources = setOf(
    R.string.platform_badge_approval_pending, R.string.platform_badge_approval_approved, R.string.platform_badge_approval_declined
)

private fun PocketModels.TurnNode.hostApprovalBadge(): MessageMetaBadge? {
    return when (streamApprovalState()) {
        StreamApprovalState.PENDING -> MessageMetaBadge("待审批", MessageMetaBadge.BadgeTone.WARN, R.string.platform_badge_approval_pending)
        StreamApprovalState.APPROVED -> MessageMetaBadge("已批准", MessageMetaBadge.BadgeTone.LIVE, R.string.platform_badge_approval_approved)
        StreamApprovalState.DECLINED -> MessageMetaBadge("已拒绝", MessageMetaBadge.BadgeTone.DANGER, R.string.platform_badge_approval_declined)
        null -> null
    }
}

internal fun inspectSharedMessagePhase(
    node: PocketModels.TurnNode,
    isUser: Boolean,
    extraBadges: List<MessageMetaBadge> = emptyList()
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
    val detail = parseTurnMeta(node.meta ?: meta)
    return MessagePlatformPresentation(
        isCommentaryPhase = isCommentary,
        badges = badges,
        thoughts = detail.thoughts,
        thoughtsStreaming = detail.thoughtsStreaming,
        collapseCommentaryByDefault = isCommentary && node.status == "final"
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
            listOf(MessageMetaBadge("产物 · $shortRef", MessageMetaBadge.BadgeTone.ACCENT, R.string.platform_badge_artifact, listOf(shortRef)))
        } else emptyList()
        return inspectSharedMessagePhase(node, isUser, extra)
    }
}

internal object LumiPlatformRenderer : PlatformRenderer {
    override val platformId: String = "lumi"
    override val showTelemetryTopStrip: Boolean = true
    override val allowsAttachments: Boolean = true
    override val companionBubbleStyle: Boolean = true
    override val hideBucketsTabWhenUnsupported: Boolean = false

    override fun modelScopeHint(scope: String): String = when (scope.trim().lowercase(Locale.ROOT)) {
        "runtime" -> "应用于露米网页与 QQ"
        else -> "应用于当前会话"
    }

    override fun modelScopeHintRes(scope: String): Int = when (scope.trim().lowercase(Locale.ROOT)) {
        "runtime" -> R.string.platform_scope_lumi_runtime
        else -> R.string.platform_scope_current_session
    }

    override fun inspectMessage(node: PocketModels.TurnNode, isUser: Boolean): MessagePlatformPresentation {
        val meta = extractMetaObject(node.raw)
        val rawChannel = meta?.optString("sourceChannel", "")?.trim()?.lowercase(Locale.ROOT).orEmpty()
            .ifBlank { node.raw?.optString("sourceChannel", "")?.trim()?.lowercase(Locale.ROOT).orEmpty() }
            .ifBlank { node.raw?.optString("channel", "")?.trim()?.lowercase(Locale.ROOT).orEmpty() }
        val badges = mutableListOf<MessageMetaBadge>()
        when (rawChannel) {
            "qq" -> badges.add(MessageMetaBadge("QQ 私信", MessageMetaBadge.BadgeTone.ACCENT, R.string.platform_badge_qq))
            "web" -> badges.add(MessageMetaBadge("网页端", MessageMetaBadge.BadgeTone.NEUTRAL, R.string.platform_badge_web))
            "timer", "schedule", "proactive" -> badges.add(MessageMetaBadge("主动提醒", MessageMetaBadge.BadgeTone.LIVE, R.string.platform_badge_proactive))
            "pocket" -> if (!isUser) badges.add(MessageMetaBadge("手机", MessageMetaBadge.BadgeTone.NEUTRAL, R.string.platform_badge_pocket))
        }
        val segIdx = meta?.optInt("segmentIndex", -1) ?: -1
        val segTotal = meta?.optInt("segmentTotal", 0) ?: 0
        if (!isUser && segIdx >= 0 && segTotal > 1) {
            badges.add(MessageMetaBadge("${segIdx + 1}/$segTotal 段", MessageMetaBadge.BadgeTone.NEUTRAL, R.string.platform_badge_segment, listOf(segIdx + 1, segTotal)))
        }
        return inspectSharedMessagePhase(node, isUser, badges)
    }
}

internal object AiStudioPlatformRenderer : PlatformRenderer {
    override val platformId: String = "aistudio"
    override val showTelemetryTopStrip: Boolean = false
    override val allowsAttachments: Boolean = false
    override val companionBubbleStyle: Boolean = false
    override val hideBucketsTabWhenUnsupported: Boolean = true

    override fun modelScopeHint(scope: String): String = "请在 AI Studio 网页端切换"
    override fun modelScopeHintRes(scope: String): Int = R.string.platform_scope_aistudio_web

    override fun shouldShowTelemetryStrip(
        capabilities: Collection<String>?,
        hasModelSettings: Boolean,
        hasContextData: Boolean,
        hasModelId: Boolean,
        isFixture: Boolean
    ): Boolean = isFixture || hasModelSettings || hasContextData
}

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
