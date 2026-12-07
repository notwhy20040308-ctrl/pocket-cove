package com.lumi.agentpocket.ui.contract.catalog

import androidx.compose.runtime.Immutable

/**
 * Semantic tone for dynamic AI-rendered UI catalog blocks.
 * Deliberately excludes raw colors or material choices so active skin plugins control appearance.
 */
public enum class AiSurfaceTone {
    NEUTRAL,
    ACCENT,
    LIVE,
    WARN,
    DANGER,
}

@Immutable
public data class AiSurfaceAction(
    public val actionId: String,
    public val label: String,
    public val tone: AiSurfaceTone = AiSurfaceTone.NEUTRAL,
    public val enabled: Boolean = true,
)

/**
 * Protocol-agnostic semantic UI catalog blocks for AI-driven cards and future A2UI/MCP adapters.
 */
@Immutable
public sealed interface AiSurfaceBlock {
    @Immutable
    public data class StatusBanner(
        public val title: String,
        public val detail: String? = null,
        public val tone: AiSurfaceTone = AiSurfaceTone.NEUTRAL,
    ) : AiSurfaceBlock

    @Immutable
    public data class KeyValueList(
        public val heading: String? = null,
        public val rows: List<Pair<String, String>>,
    ) : AiSurfaceBlock

    @Immutable
    public data class MetricBar(
        public val label: String,
        public val valueText: String,
        public val progress: Float,
        public val tone: AiSurfaceTone = AiSurfaceTone.ACCENT,
    ) : AiSurfaceBlock

    @Immutable
    public data class CodeSnippet(
        public val language: String = "",
        public val code: String,
    ) : AiSurfaceBlock

    @Immutable
    public data class ActionRow(
        public val actions: List<AiSurfaceAction>,
    ) : AiSurfaceBlock

    @Immutable
    public data class SectionCard(
        public val title: String,
        public val subtitle: String? = null,
        public val children: List<AiSurfaceBlock>,
    ) : AiSurfaceBlock
}

/**
 * Render slot payload hosted inside chat streams or inspector panels.
 * Hosts structured native agent cards today and accepts future A2UI/MCP adapters without UI changes.
 */
@Immutable
public data class AiSurfaceSlotSpec(
    public val surfaceId: String,
    public val title: String? = null,
    public val blocks: List<AiSurfaceBlock>,
    public val protocolTag: String = "native",
)

/**
 * Thin translation boundary allowing external declarative UI protocols (e.g. Google A2UI v1.0)
 * to decode into [AiSurfaceSlotSpec] without coupling the client catalog to wire formats.
 */
public interface AiSurfaceAdapter<in Payload> {
    public val protocolId: String
    public fun decode(payload: Payload): AiSurfaceSlotSpec?
}
