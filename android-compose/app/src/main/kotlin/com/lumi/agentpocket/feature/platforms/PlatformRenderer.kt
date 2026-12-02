package com.lumi.agentpocket

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import org.json.JSONObject
import java.util.Locale

/**
 * Platform-differentiated UI rendering strategy layer (`ui/platforms/PlatformRenderer`).
 *
 * Isolates Agent platform differences (`codex` / `antigravity` / `aistudio` + generic fallback)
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

data class MessagePlatformPresentation(
    val isCommentaryPhase: Boolean = false,
    val badges: List<MessageMetaBadge> = emptyList(),
    val collapseCommentaryByDefault: Boolean = false
)

interface PlatformRenderer {
    val platformId: String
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

internal fun inspectSharedMessagePhase(
    node: PocketModels.TurnNode,
    isUser: Boolean,
    extraBadges: List<MessageMetaBadge> = emptyList()
): MessagePlatformPresentation {
    if (isUser) return MessagePlatformPresentation(badges = extraBadges)
    val meta = extractMetaObject(node.raw)
    val approval = meta?.optString("approval", "").orEmpty().trim().lowercase(Locale.ROOT)
    val badges = mutableListOf<MessageMetaBadge>()
    val isCommentary = node.messagePhase() == "commentary"
    if (isCommentary) {
        badges.add(MessageMetaBadge("过程播报", MessageMetaBadge.BadgeTone.NEUTRAL, R.string.platform_badge_commentary))
    }
    when (approval) {
        "pending" -> badges.add(MessageMetaBadge("待审批", MessageMetaBadge.BadgeTone.WARN, R.string.platform_badge_approval_pending))
        "approved" -> badges.add(MessageMetaBadge("已批准", MessageMetaBadge.BadgeTone.LIVE, R.string.platform_badge_approval_approved))
        "declined" -> badges.add(MessageMetaBadge("已拒绝", MessageMetaBadge.BadgeTone.DANGER, R.string.platform_badge_approval_declined))
    }
    badges.addAll(extraBadges)
    return MessagePlatformPresentation(
        isCommentaryPhase = isCommentary,
        badges = badges,
        collapseCommentaryByDefault = isCommentary && node.status == "final"
    )
}

private object CodexPlatformRenderer : PlatformRenderer {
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

private object AntigravityPlatformRenderer : PlatformRenderer {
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

private object AiStudioPlatformRenderer : PlatformRenderer {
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

private object GenericFallbackRenderer : PlatformRenderer {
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
    private val renderers: Map<String, PlatformRenderer> = mapOf(
        CodexPlatformRenderer.platformId to CodexPlatformRenderer,
        AntigravityPlatformRenderer.platformId to AntigravityPlatformRenderer,
        AiStudioPlatformRenderer.platformId to AiStudioPlatformRenderer
    )

    fun resolve(agent: String?): PlatformRenderer {
        val key = agent?.trim()?.lowercase(Locale.ROOT).orEmpty()
        return renderers[key] ?: GenericFallbackRenderer
    }
}
