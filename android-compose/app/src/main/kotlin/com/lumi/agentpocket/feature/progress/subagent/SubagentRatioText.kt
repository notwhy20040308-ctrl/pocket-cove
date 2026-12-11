package com.lumi.agentpocket

import android.content.Context
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.sin
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

internal enum class SubagentRatioTone {
    ACTIVE,
    IDLE
}

/**
 * Hierarchy tier for the F2 stacked-wing starburst subagent badge (ISS-203):
 * - [PRIMARY]: Main session — one large central front star flanked by two smaller rear wing stars.
 * - [SECONDARY]: Subagent / secondary session — three equal-sized tightly stacked starbursts.
 */
internal enum class SubagentIconHierarchy {
    PRIMARY,
    SECONDARY
}

internal data class SubagentStarNodeGeometry(
    val cx: Float,
    val cy: Float,
    val rx: Float,
    val ry: Float
)

internal data class SubagentClusterGeometry(
    val viewBoxWidth: Float,
    val viewBoxHeight: Float,
    val leftBack: SubagentStarNodeGeometry,
    val rightBack: SubagentStarNodeGeometry,
    val centerFront: SubagentStarNodeGeometry
)

internal data class SubagentStarLightState(
    val alpha: Float,
    val scale: Float = 1f
)

internal data class SubagentLightFlowState(
    val left: SubagentStarLightState,
    val center: SubagentStarLightState,
    val right: SubagentStarLightState
)

internal data class SubagentClusterPalette(
    val left: Color,
    val center: Color,
    val right: Color
)

internal const val SUBAGENT_LIGHT_FLOW_PERIOD_MS = 1800

internal fun resolveSubagentIconHierarchy(isSecondarySession: Boolean): SubagentIconHierarchy =
    if (isSecondarySession) SubagentIconHierarchy.SECONDARY else SubagentIconHierarchy.PRIMARY

internal fun resolveSubagentIconHierarchy(session: SessionProjection?): SubagentIconHierarchy =
    resolveSubagentIconHierarchy(session?.isSecondarySession() == true)

internal fun resolveSubagentClusterGeometry(hierarchy: SubagentIconHierarchy): SubagentClusterGeometry =
    when (hierarchy) {
        SubagentIconHierarchy.PRIMARY -> SubagentClusterGeometry(
            viewBoxWidth = SubagentRatioDisplay.CLUSTER_VIEWBOX_WIDTH,
            viewBoxHeight = SubagentRatioDisplay.CLUSTER_VIEWBOX_HEIGHT,
            leftBack = SubagentStarNodeGeometry(cx = 10.0f, cy = 15.6f, rx = 8.0f, ry = 7.8f),
            rightBack = SubagentStarNodeGeometry(cx = 24.0f, cy = 15.6f, rx = 8.0f, ry = 7.8f),
            centerFront = SubagentStarNodeGeometry(cx = 17.0f, cy = 13.0f, rx = 11.4f, ry = 11.4f)
        )
        SubagentIconHierarchy.SECONDARY -> SubagentClusterGeometry(
            viewBoxWidth = SubagentRatioDisplay.CLUSTER_VIEWBOX_WIDTH,
            viewBoxHeight = SubagentRatioDisplay.CLUSTER_VIEWBOX_HEIGHT,
            leftBack = SubagentStarNodeGeometry(cx = 9.8f, cy = 14.6f, rx = 7.6f, ry = 7.6f),
            rightBack = SubagentStarNodeGeometry(cx = 24.2f, cy = 14.6f, rx = 7.6f, ry = 7.6f),
            centerFront = SubagentStarNodeGeometry(cx = 17.0f, cy = 13.4f, rx = 7.6f, ry = 7.6f)
        )
    }

internal fun resolveSubagentClusterPalette(tokens: UiSkinTokens): SubagentClusterPalette =
    when {
        !tokens.capabilities.floatingChrome && tokens.night -> SubagentClusterPalette(
            left = Color(0xFF7DAAD4),
            center = Color(0xFF78C7AC),
            right = Color(0xFFA198DA)
        )
        !tokens.capabilities.floatingChrome -> SubagentClusterPalette(
            left = Color(0xFF35628C),
            center = Color(0xFF1F634F),
            right = Color(0xFF5E5694)
        )
        tokens.night -> SubagentClusterPalette(
            left = Color(0xFF38BDF8),
            center = Color(0xFF6EE7B7),
            right = Color(0xFF818CF8)
        )
        else -> SubagentClusterPalette(
            left = Color(0xFF0EA5E9),
            center = Color(0xFF059669),
            right = Color(0xFF6366F1)
        )
    }

internal fun resolveSubagentClusterPalette(night: Boolean, paper: Boolean): SubagentClusterPalette =
    resolveSubagentClusterPalette(
        BuiltInSkinsBootstrap.resolveSkinTokens(editorialSurface = paper, night = night)
    )

/**
 * Pure deterministic zero-scale light-flow state for the three F2 starburst nodes (ISS-203).
 * Strict invariant: every node's [SubagentStarLightState.scale] is ALWAYS exactly `1f`.
 */
internal fun resolveSubagentLightFlow(
    hierarchy: SubagentIconHierarchy,
    active: Boolean,
    phaseRadians: Float,
    reduceMotion: Boolean = false
): SubagentLightFlowState {
    if (!active) {
        val backAlpha = when (hierarchy) {
            SubagentIconHierarchy.PRIMARY -> 0.30f
            SubagentIconHierarchy.SECONDARY -> 0.38f
        }
        return SubagentLightFlowState(
            left = SubagentStarLightState(alpha = backAlpha, scale = 1f),
            center = SubagentStarLightState(alpha = 1f, scale = 1f),
            right = SubagentStarLightState(alpha = backAlpha, scale = 1f)
        )
    }
    if (reduceMotion) {
        val wingAlpha = when (hierarchy) {
            SubagentIconHierarchy.PRIMARY -> 0.72f
            SubagentIconHierarchy.SECONDARY -> 0.76f
        }
        return SubagentLightFlowState(
            left = SubagentStarLightState(alpha = wingAlpha, scale = 1f),
            center = SubagentStarLightState(alpha = 1f, scale = 1f),
            right = SubagentStarLightState(alpha = wingAlpha, scale = 1f)
        )
    }
    return when (hierarchy) {
        SubagentIconHierarchy.PRIMARY -> {
            val leftWave = (0.5 + 0.5 * sin(phaseRadians.toDouble())).toFloat()
            val rightWave = (0.5 + 0.5 * sin(phaseRadians.toDouble() + PI)).toFloat()
            SubagentLightFlowState(
                left = SubagentStarLightState(alpha = 0.42f + 0.54f * leftWave, scale = 1f),
                center = SubagentStarLightState(alpha = 1f, scale = 1f),
                right = SubagentStarLightState(alpha = 0.42f + 0.54f * rightWave, scale = 1f)
            )
        }
        SubagentIconHierarchy.SECONDARY -> {
            val phaseStep = 2.0 * PI / 3.0
            val wLeft = (0.5 + 0.5 * sin(phaseRadians.toDouble())).toFloat()
            val wCenter = (0.5 + 0.5 * sin(phaseRadians.toDouble() - phaseStep)).toFloat()
            val wRight = (0.5 + 0.5 * sin(phaseRadians.toDouble() - 2.0 * phaseStep)).toFloat()
            SubagentLightFlowState(
                left = SubagentStarLightState(alpha = 0.45f + 0.55f * wLeft, scale = 1f),
                center = SubagentStarLightState(alpha = 0.45f + 0.55f * wCenter, scale = 1f),
                right = SubagentStarLightState(alpha = 0.45f + 0.55f * wRight, scale = 1f)
            )
        }
    }
}

internal data class SubagentRatioTextSpec(
    val tone: SubagentRatioTone,
    val inMenu: Boolean,
    val showIcon: Boolean,
    val iconActive: Boolean,
    val iconColor: Color,
    val iconSizeDp: Float,
    val showPulseDot: Boolean,
    val prefix: String,
    val activeText: String,
    val activeSuffix: String,
    val totalText: String,
    val prefixColor: Color,
    val prefixFontSizeSp: Float,
    val prefixFontWeight: FontWeight,
    val activeColor: Color,
    val activeFontSizeSp: Float,
    val activeFontWeight: FontWeight,
    val activeSuffixColor: Color,
    val activeSuffixFontSizeSp: Float,
    val activeSuffixFontWeight: FontWeight,
    val totalColor: Color,
    val totalFontSizeSp: Float,
    val totalFontWeight: FontWeight,
    val dotColor: Color,
    val dotHaloColor: Color,
    val dotCoreDp: Float,
    val dotHaloDp: Float,
    val showDotHalo: Boolean,
    val contentDescription: String,
    val iconWidthDp: Float = SubagentRatioDisplay.CLUSTER_ICON_WIDTH_DP,
    val iconHeightDp: Float = SubagentRatioDisplay.CLUSTER_ICON_HEIGHT_DP,
    val hierarchy: SubagentIconHierarchy = SubagentIconHierarchy.PRIMARY
)

internal data class SubagentRatioSurfaceSpec(
    val tone: SubagentRatioTone,
    val hasActiveEmphasis: Boolean,
    val containerFill: Color,
    val borderColor: Color,
    val borderWidthDp: Float
)

internal object SubagentRatioDisplay {
    const val CLUSTER_VIEWBOX_WIDTH = 34f
    const val CLUSTER_VIEWBOX_HEIGHT = 28f
    const val CLUSTER_ICON_WIDTH_DP = 20f
    const val CLUSTER_ICON_HEIGHT_DP = 16.5f
    const val CLUSTER_ICON_SIZE_DP = CLUSTER_ICON_WIDTH_DP
    const val CLUSTER_IDLE_STROKE_UNIT = 1.45f
    const val CLUSTER_ACTIVE_OCCLUSION_UNIT = 2.2f

    // Liquid Glass live emerald palette (Translucent Tint-Fill Inlay, zero glass-on-glass white stroke)
    val GLASS_ACTIVE_DAY_INK = Color(0xFF03664A)
    val GLASS_ACTIVE_DAY_DOT = Color(0xFF0E9F6E)
    val GLASS_ACTIVE_DAY_FILL = Color(0xFF0E9F6E).copy(alpha = 0.12f)
    val GLASS_ACTIVE_DAY_BORDER = Color(0xFF0E9F6E).copy(alpha = 0.24f)

    val GLASS_ACTIVE_NIGHT_INK = Color(0xFF6EE7B7)
    val GLASS_ACTIVE_NIGHT_DOT = Color(0xFF34D399)
    val GLASS_ACTIVE_NIGHT_FILL = Color(0xFF34D399).copy(alpha = 0.16f)
    val GLASS_ACTIVE_NIGHT_BORDER = Color(0xFF34D399).copy(alpha = 0.30f)

    // Paper Journal archival botanical ink palette (pure stationery wash, zero GlassProbe hits)
    val PAPER_ACTIVE_DAY_INK = Color(0xFF1B5E42)
    val PAPER_ACTIVE_DAY_DOT = Color(0xFF237A55)
    val PAPER_ACTIVE_DAY_FILL = Color(0xFF28644A).copy(alpha = 0.11f)
    val PAPER_ACTIVE_DAY_BORDER = Color(0xFF28644A).copy(alpha = 0.28f)

    val PAPER_ACTIVE_NIGHT_INK = Color(0xFF7BC49F)
    val PAPER_ACTIVE_NIGHT_DOT = Color(0xFF68BE94)
    val PAPER_ACTIVE_NIGHT_FILL = Color(0xFF7BC49F).copy(alpha = 0.15f)
    val PAPER_ACTIVE_NIGHT_BORDER = Color(0xFF7BC49F).copy(alpha = 0.30f)

    fun contentDescription(
        counts: SubagentCounts,
        english: Boolean = shouldUseEnglishModelLabels()
    ): String = if (counts.active > 0) {
        if (english) {
            "Subagents: ${counts.active} running of ${counts.total} total. Open dashboard"
        } else {
            "子代理，运行中 ${counts.active} 个，共 ${counts.total} 个，打开执行看板"
        }
    } else {
        if (english) {
            "Subagents: idle, ${counts.total} total. Open dashboard"
        } else {
            "子代理，当前空闲，共 ${counts.total} 个，打开执行看板"
        }
    }

    fun contentDescription(context: Context, counts: SubagentCounts): String = if (counts.active > 0) {
        context.getString(R.string.chat_subagent_desc_active, counts.active, counts.total)
    } else {
        context.getString(R.string.chat_subagent_desc_idle, counts.total)
    }

    fun secondaryLeafContentDescription(
        running: Boolean,
        english: Boolean = shouldUseEnglishModelLabels()
    ): String = if (running) {
        if (english) "Subagent running" else "子代理运行中"
    } else {
        if (english) "Subagent session" else "子代理会话"
    }

    fun secondaryLeafContentDescription(context: Context, running: Boolean): String = if (running) {
        context.getString(R.string.chat_subagent_desc_leaf_running)
    } else {
        context.getString(R.string.chat_subagent_desc_leaf_session)
    }

    fun resolveHeaderHorizontalPaddingDp(
        hasActiveEmphasis: Boolean,
        isIconOnly: Boolean,
        tokens: UiSkinTokens
    ): Float = when {
        isIconOnly && hasActiveEmphasis -> 6f
        isIconOnly && !tokens.capabilities.floatingChrome -> 3f
        isIconOnly -> 5f
        !tokens.capabilities.floatingChrome -> if (hasActiveEmphasis) 3.5f else 2f
        else -> if (hasActiveEmphasis) 4.5f else 3.5f
    }

    fun resolveHeaderHorizontalPaddingDp(
        hasActiveEmphasis: Boolean,
        isIconOnly: Boolean,
        paper: Boolean
    ): Float = resolveHeaderHorizontalPaddingDp(
        hasActiveEmphasis = hasActiveEmphasis,
        isIconOnly = isIconOnly,
        tokens = BuiltInSkinsBootstrap.resolveSkinTokens(editorialSurface = paper, night = false)
    )

    fun resolveSurfaceSpec(
        counts: SubagentCounts,
        night: Boolean,
        paper: Boolean,
        ink: Color,
        secondarySessionRunning: Boolean = false
    ): SubagentRatioSurfaceSpec {
        val active = counts.active > 0 || (counts.total == 0 && secondarySessionRunning)
        // ISS-239: Subagent top-bar indicator stays fill-free and border-free in BOTH idle and active
        // states across Liquid Glass and Paper Journal so the 2nd row never carries a green pill box
        // or competes with the session title (active state is expressed via starburst light-flow + bold count).
        return SubagentRatioSurfaceSpec(
            tone = if (active) SubagentRatioTone.ACTIVE else SubagentRatioTone.IDLE,
            hasActiveEmphasis = active,
            containerFill = Color.Transparent,
            borderColor = Color.Transparent,
            borderWidthDp = 0f
        )
    }

    fun resolveTextSpec(
        counts: SubagentCounts,
        night: Boolean,
        paper: Boolean,
        ink: Color,
        inMenu: Boolean = false,
        hierarchy: SubagentIconHierarchy = SubagentIconHierarchy.PRIMARY,
        secondarySessionRunning: Boolean = false,
        english: Boolean = shouldUseEnglishModelLabels()
    ): SubagentRatioTextSpec = resolveTextSpec(
        counts = counts,
        tokens = BuiltInSkinsBootstrap.resolveSkinTokens(editorialSurface = paper, night = night),
        ink = ink,
        inMenu = inMenu,
        hierarchy = hierarchy,
        secondarySessionRunning = secondarySessionRunning,
        english = english
    )

    fun resolveTextSpec(
        counts: SubagentCounts,
        tokens: UiSkinTokens,
        ink: Color,
        inMenu: Boolean = false,
        hierarchy: SubagentIconHierarchy = SubagentIconHierarchy.PRIMARY,
        secondarySessionRunning: Boolean = false,
        english: Boolean = shouldUseEnglishModelLabels()
    ): SubagentRatioTextSpec {
        val night = tokens.night
        val editorial = !tokens.capabilities.floatingChrome
        val isLeafSecondary = hierarchy == SubagentIconHierarchy.SECONDARY && counts.total == 0
        if (isLeafSecondary) {
            val desc = secondaryLeafContentDescription(secondarySessionRunning, english = english)
            if (secondarySessionRunning) {
                val activeInk = ink.copy(alpha = 1f)
                return if (inMenu) {
                    SubagentRatioTextSpec(
                        tone = SubagentRatioTone.ACTIVE,
                        inMenu = true,
                        showIcon = false,
                        iconActive = true,
                        iconColor = activeInk,
                        iconSizeDp = CLUSTER_ICON_SIZE_DP,
                        showPulseDot = false,
                        prefix = if (english) "Subagent status · " else "子代理状态 · ",
                        activeText = if (english) "Running" else "运行中",
                        activeSuffix = "",
                        totalText = "",
                        prefixColor = ink,
                        prefixFontSizeSp = 13f,
                        prefixFontWeight = FontWeight.Normal,
                        activeColor = activeInk,
                        activeFontSizeSp = 13f,
                        activeFontWeight = FontWeight.Bold,
                        activeSuffixColor = activeInk,
                        activeSuffixFontSizeSp = 12f,
                        activeSuffixFontWeight = FontWeight.SemiBold,
                        totalColor = ink.copy(alpha = if (night) 0.50f else 0.46f),
                        totalFontSizeSp = 11.5f,
                        totalFontWeight = FontWeight.Normal,
                        dotColor = Color.Transparent,
                        dotHaloColor = Color.Transparent,
                        dotCoreDp = 0f,
                        dotHaloDp = 0f,
                        showDotHalo = false,
                        contentDescription = desc,
                        iconWidthDp = CLUSTER_ICON_WIDTH_DP,
                        iconHeightDp = CLUSTER_ICON_HEIGHT_DP,
                        hierarchy = SubagentIconHierarchy.SECONDARY
                    )
                } else {
                    SubagentRatioTextSpec(
                        tone = SubagentRatioTone.ACTIVE,
                        inMenu = false,
                        showIcon = true,
                        iconActive = true,
                        iconColor = activeInk,
                        iconSizeDp = CLUSTER_ICON_SIZE_DP,
                        showPulseDot = false,
                        prefix = "",
                        activeText = "",
                        activeSuffix = "",
                        totalText = "",
                        prefixColor = activeInk,
                        prefixFontSizeSp = 9.5f,
                        prefixFontWeight = FontWeight.Medium,
                        activeColor = activeInk,
                        activeFontSizeSp = 10.5f,
                        activeFontWeight = FontWeight.Bold,
                        activeSuffixColor = activeInk.copy(alpha = 0.88f),
                        activeSuffixFontSizeSp = 9.5f,
                        activeSuffixFontWeight = FontWeight.SemiBold,
                        totalColor = activeInk,
                        totalFontSizeSp = 9.5f,
                        totalFontWeight = FontWeight.Normal,
                        dotColor = Color.Transparent,
                        dotHaloColor = Color.Transparent,
                        dotCoreDp = 0f,
                        dotHaloDp = 0f,
                        showDotHalo = false,
                        contentDescription = desc,
                        iconWidthDp = CLUSTER_ICON_WIDTH_DP,
                        iconHeightDp = CLUSTER_ICON_HEIGHT_DP,
                        hierarchy = SubagentIconHierarchy.SECONDARY
                    )
                }
            }
            val mutedIcon = if (editorial) {
                tokens.colors.inkSecondary.copy(alpha = 0.84f)
            } else {
                ink.copy(alpha = if (night) 0.64f else 0.60f)
            }
            val mutedLabel = if (editorial) {
                tokens.colors.inkSecondary
            } else {
                ink.copy(alpha = if (night) 0.68f else 0.65f)
            }
            return if (inMenu) {
                SubagentRatioTextSpec(
                    tone = SubagentRatioTone.IDLE,
                    inMenu = true,
                    showIcon = false,
                    iconActive = false,
                    iconColor = mutedIcon,
                    iconSizeDp = CLUSTER_ICON_SIZE_DP,
                    showPulseDot = false,
                    prefix = if (english) "Subagent status · " else "子代理状态 · ",
                    activeText = if (english) "Idle" else "空闲",
                    activeSuffix = "",
                    totalText = "",
                    prefixColor = ink,
                    prefixFontSizeSp = 13f,
                    prefixFontWeight = FontWeight.Normal,
                    activeColor = ink.copy(alpha = if (night) 0.62f else 0.58f),
                    activeFontSizeSp = 12.5f,
                    activeFontWeight = FontWeight.Medium,
                    activeSuffixColor = ink.copy(alpha = if (night) 0.58f else 0.54f),
                    activeSuffixFontSizeSp = 12f,
                    activeSuffixFontWeight = FontWeight.Normal,
                    totalColor = ink.copy(alpha = if (night) 0.46f else 0.44f),
                    totalFontSizeSp = 11.5f,
                    totalFontWeight = FontWeight.Normal,
                    dotColor = Color.Transparent,
                    dotHaloColor = Color.Transparent,
                    dotCoreDp = 0f,
                    dotHaloDp = 0f,
                    showDotHalo = false,
                    contentDescription = desc,
                    iconWidthDp = CLUSTER_ICON_WIDTH_DP,
                    iconHeightDp = CLUSTER_ICON_HEIGHT_DP,
                    hierarchy = SubagentIconHierarchy.SECONDARY
                )
            } else {
                SubagentRatioTextSpec(
                    tone = SubagentRatioTone.IDLE,
                    inMenu = false,
                    showIcon = true,
                    iconActive = false,
                    iconColor = mutedIcon,
                    iconSizeDp = CLUSTER_ICON_SIZE_DP,
                    showPulseDot = false,
                    prefix = "",
                    activeText = "",
                    activeSuffix = "",
                    totalText = "",
                    prefixColor = mutedIcon,
                    prefixFontSizeSp = 9.5f,
                    prefixFontWeight = FontWeight.Normal,
                    activeColor = mutedLabel,
                    activeFontSizeSp = 10f,
                    activeFontWeight = FontWeight.Medium,
                    activeSuffixColor = mutedIcon,
                    activeSuffixFontSizeSp = 9.5f,
                    activeSuffixFontWeight = FontWeight.Normal,
                    totalColor = mutedLabel,
                    totalFontSizeSp = 10f,
                    totalFontWeight = FontWeight.Medium,
                    dotColor = Color.Transparent,
                    dotHaloColor = Color.Transparent,
                    dotCoreDp = 0f,
                    dotHaloDp = 0f,
                    showDotHalo = false,
                    contentDescription = desc,
                    iconWidthDp = CLUSTER_ICON_WIDTH_DP,
                    iconHeightDp = CLUSTER_ICON_HEIGHT_DP,
                    hierarchy = SubagentIconHierarchy.SECONDARY
                )
            }
        }

        val active = counts.active > 0
        val desc = contentDescription(counts, english = english)

        if (active) {
            val activeInk = ink.copy(alpha = 1f)
            return if (inMenu) {
                SubagentRatioTextSpec(
                    tone = SubagentRatioTone.ACTIVE,
                    inMenu = true,
                    showIcon = false,
                    iconActive = true,
                    iconColor = activeInk,
                    iconSizeDp = CLUSTER_ICON_SIZE_DP,
                    showPulseDot = false,
                    prefix = if (english) "Subagents · " else "内部子代理 · ",
                    activeText = counts.active.toString(),
                    activeSuffix = if (english) " active" else " 活跃",
                    totalText = if (english) " / ${counts.total} total" else " / 共 ${counts.total}",
                    prefixColor = ink,
                    prefixFontSizeSp = 13f,
                    prefixFontWeight = FontWeight.Normal,
                    activeColor = activeInk,
                    activeFontSizeSp = 13.5f,
                    activeFontWeight = FontWeight.ExtraBold,
                    activeSuffixColor = activeInk.copy(alpha = 0.90f),
                    activeSuffixFontSizeSp = 12.5f,
                    activeSuffixFontWeight = FontWeight.SemiBold,
                    totalColor = ink.copy(alpha = if (night) 0.50f else 0.46f),
                    totalFontSizeSp = 11.5f,
                    totalFontWeight = FontWeight.Normal,
                    dotColor = Color.Transparent,
                    dotHaloColor = Color.Transparent,
                    dotCoreDp = 0f,
                    dotHaloDp = 0f,
                    showDotHalo = false,
                    contentDescription = desc,
                    iconWidthDp = CLUSTER_ICON_WIDTH_DP,
                    iconHeightDp = CLUSTER_ICON_HEIGHT_DP,
                    hierarchy = hierarchy
                )
            } else {
                // Header active state (ISS-239): F2 light-flow starburst cluster + bold neutral tabular `2/90`
                // Zero green live dot and zero colored pill fill (running status is expressed under the title).
                SubagentRatioTextSpec(
                    tone = SubagentRatioTone.ACTIVE,
                    inMenu = false,
                    showIcon = true,
                    iconActive = true,
                    iconColor = activeInk,
                    iconSizeDp = CLUSTER_ICON_SIZE_DP,
                    showPulseDot = false,
                    prefix = "",
                    activeText = counts.active.toString(),
                    activeSuffix = "",
                    totalText = "/${counts.total}",
                    prefixColor = activeInk,
                    prefixFontSizeSp = 9.5f,
                    prefixFontWeight = FontWeight.Medium,
                    activeColor = activeInk,
                    activeFontSizeSp = 11.5f,
                    activeFontWeight = FontWeight.ExtraBold,
                    activeSuffixColor = activeInk.copy(alpha = 0.88f),
                    activeSuffixFontSizeSp = 9.5f,
                    activeSuffixFontWeight = FontWeight.SemiBold,
                    totalColor = ink.copy(alpha = if (night) 0.50f else 0.46f),
                    totalFontSizeSp = 9.5f,
                    totalFontWeight = FontWeight.Normal,
                    dotColor = Color.Transparent,
                    dotHaloColor = Color.Transparent,
                    dotCoreDp = 0f,
                    dotHaloDp = 0f,
                    showDotHalo = false,
                    contentDescription = desc,
                    iconWidthDp = CLUSTER_ICON_WIDTH_DP,
                    iconHeightDp = CLUSTER_ICON_HEIGHT_DP,
                    hierarchy = hierarchy
                )
            }
        }

        val mutedIcon = if (editorial) {
            tokens.colors.inkSecondary.copy(alpha = 0.84f)
        } else {
            ink.copy(alpha = if (night) 0.64f else 0.60f)
        }
        val mutedTotal = if (editorial) {
            tokens.colors.inkSecondary
        } else {
            ink.copy(alpha = if (night) 0.68f else 0.65f)
        }
        return if (inMenu) {
            SubagentRatioTextSpec(
                tone = SubagentRatioTone.IDLE,
                inMenu = true,
                showIcon = false,
                iconActive = false,
                iconColor = mutedIcon,
                iconSizeDp = CLUSTER_ICON_SIZE_DP,
                showPulseDot = false,
                prefix = if (english) "Subagents · " else "内部子代理 · ",
                activeText = if (english) "Idle" else "空闲",
                activeSuffix = "",
                totalText = if (english) " · ${counts.total} total" else " · 共 ${counts.total}",
                prefixColor = ink,
                prefixFontSizeSp = 13f,
                prefixFontWeight = FontWeight.Normal,
                activeColor = ink.copy(alpha = if (night) 0.62f else 0.58f),
                activeFontSizeSp = 12.5f,
                activeFontWeight = FontWeight.Medium,
                activeSuffixColor = ink.copy(alpha = if (night) 0.58f else 0.54f),
                activeSuffixFontSizeSp = 12f,
                activeSuffixFontWeight = FontWeight.Normal,
                totalColor = ink.copy(alpha = if (night) 0.46f else 0.44f),
                totalFontSizeSp = 11.5f,
                totalFontWeight = FontWeight.Normal,
                dotColor = Color.Transparent,
                dotHaloColor = Color.Transparent,
                dotCoreDp = 0f,
                dotHaloDp = 0f,
                showDotHalo = false,
                contentDescription = desc,
                iconWidthDp = CLUSTER_ICON_WIDTH_DP,
                iconHeightDp = CLUSTER_ICON_HEIGHT_DP,
                hierarchy = hierarchy
            )
        } else {
            // Header idle state: ultra-low presence — monochrome F2 stacked-wing outline + compact total (`<icon> 90`)
            SubagentRatioTextSpec(
                tone = SubagentRatioTone.IDLE,
                inMenu = false,
                showIcon = true,
                iconActive = false,
                iconColor = mutedIcon,
                iconSizeDp = CLUSTER_ICON_SIZE_DP,
                showPulseDot = false,
                prefix = "",
                activeText = "",
                activeSuffix = "",
                totalText = counts.total.toString(),
                prefixColor = mutedIcon,
                prefixFontSizeSp = 9.5f,
                prefixFontWeight = FontWeight.Normal,
                activeColor = mutedTotal,
                activeFontSizeSp = 10.5f,
                activeFontWeight = FontWeight.Medium,
                activeSuffixColor = mutedIcon,
                activeSuffixFontSizeSp = 9.5f,
                activeSuffixFontWeight = FontWeight.Normal,
                totalColor = mutedTotal,
                totalFontSizeSp = 10.5f,
                totalFontWeight = FontWeight.Medium,
                dotColor = Color.Transparent,
                dotHaloColor = Color.Transparent,
                dotCoreDp = 0f,
                dotHaloDp = 0f,
                showDotHalo = false,
                contentDescription = desc,
                iconWidthDp = CLUSTER_ICON_WIDTH_DP,
                iconHeightDp = CLUSTER_ICON_HEIGHT_DP,
                hierarchy = hierarchy
            )
        }
    }

    fun buildLabel(spec: SubagentRatioTextSpec): AnnotatedString = buildAnnotatedString {
        if (spec.prefix.isNotEmpty()) {
            withStyle(
                SpanStyle(
                    color = spec.prefixColor,
                    fontSize = spec.prefixFontSizeSp.sp,
                    fontWeight = spec.prefixFontWeight
                )
            ) {
                append(spec.prefix)
            }
        }
        if (spec.activeText.isNotEmpty()) {
            withStyle(
                SpanStyle(
                    color = spec.activeColor,
                    fontSize = spec.activeFontSizeSp.sp,
                    fontWeight = spec.activeFontWeight
                )
            ) {
                append(spec.activeText)
            }
        }
        if (spec.activeSuffix.isNotEmpty()) {
            withStyle(
                SpanStyle(
                    color = spec.activeSuffixColor,
                    fontSize = spec.activeSuffixFontSizeSp.sp,
                    fontWeight = spec.activeSuffixFontWeight
                )
            ) {
                append(spec.activeSuffix)
            }
        }
        if (spec.totalText.isNotEmpty()) {
            withStyle(
                SpanStyle(
                    color = spec.totalColor,
                    fontSize = spec.totalFontSizeSp.sp,
                    fontWeight = spec.totalFontWeight
                )
            ) {
                append(spec.totalText)
            }
        }
    }

    const val MENU_TITLE_FONT_SIZE_SP = 13.5f
    const val MENU_TITLE_LINE_HEIGHT_SP = 18f
    const val MENU_STATUS_ACTIVE_FONT_SIZE_SP = 12.5f
    const val MENU_STATUS_SECONDARY_FONT_SIZE_SP = 11.5f
    const val MENU_STATUS_LINE_HEIGHT_SP = 15f

    /**
     * Primary menu row title extracted from [SubagentRatioTextSpec.prefix] (ISS-223).
     * Rendered on line 1 of the two-line menu row so the status & 3-/4-digit counts below
     * receive the full menu content width without ever clipping trailing digits.
     */
    fun resolveMenuTitle(
        spec: SubagentRatioTextSpec,
        english: Boolean = shouldUseEnglishModelLabels()
    ): String =
        spec.prefix
            .trimEnd()
            .removeSuffix("·")
            .trimEnd()
            .ifEmpty { if (english) "Subagents" else "内部子代理" }

    /**
     * Dedicated second-line status & count label for the overflow menu row (ISS-223).
     * Keeps full 3-digit / 4-digit counts (e.g. `1 活跃 / 共 105`, `12 活跃 / 共 1024`,
     * `空闲 · 共 1024`) intact with tabular numerals and active-count visual hierarchy.
     */
    fun buildMenuStatusLabel(spec: SubagentRatioTextSpec): AnnotatedString = buildAnnotatedString {
        if (spec.activeText.isNotEmpty()) {
            val activeSize = if (spec.tone == SubagentRatioTone.ACTIVE) {
                MENU_STATUS_ACTIVE_FONT_SIZE_SP
            } else {
                MENU_STATUS_SECONDARY_FONT_SIZE_SP
            }
            withStyle(
                SpanStyle(
                    color = spec.activeColor,
                    fontSize = activeSize.sp,
                    fontWeight = spec.activeFontWeight
                )
            ) {
                append(spec.activeText)
            }
        }
        if (spec.activeSuffix.isNotEmpty()) {
            withStyle(
                SpanStyle(
                    color = spec.activeSuffixColor,
                    fontSize = MENU_STATUS_SECONDARY_FONT_SIZE_SP.sp,
                    fontWeight = spec.activeSuffixFontWeight
                )
            ) {
                append(spec.activeSuffix)
            }
        }
        if (spec.totalText.isNotEmpty()) {
            val cleanedTotal = if (spec.activeText.isEmpty() && spec.activeSuffix.isEmpty()) {
                spec.totalText.trimStart().removePrefix("·").removePrefix("/").trimStart()
            } else {
                spec.totalText
            }
            if (cleanedTotal.isNotEmpty()) {
                withStyle(
                    SpanStyle(
                        color = spec.totalColor,
                        fontSize = MENU_STATUS_SECONDARY_FONT_SIZE_SP.sp,
                        fontWeight = spec.totalFontWeight
                    )
                ) {
                    append(cleanedTotal)
                }
            }
        }
    }
}

internal fun subagentRatioLabel(
    counts: SubagentCounts,
    inMenu: Boolean,
    night: Boolean = false,
    paper: Boolean = false,
    ink: Color = if (night) Color(0xFFF5F8FC) else Color(0xFF0A1F1A)
): AnnotatedString = SubagentRatioDisplay.buildLabel(
    SubagentRatioDisplay.resolveTextSpec(
        counts = counts,
        night = night,
        paper = paper,
        ink = ink,
        inMenu = inMenu
    )
)

private class SubagentClusterPathCache {
    private var width: Float = -1f
    private var height: Float = -1f
    private var hierarchy: SubagentIconHierarchy? = null
    val leftPath = Path()
    val rightPath = Path()
    val centerPath = Path()
    var unitScale: Float = 1f
        private set

    fun ensure(
        width: Float,
        height: Float,
        hierarchy: SubagentIconHierarchy,
        geometry: SubagentClusterGeometry
    ) {
        if (this.width == width && this.height == height && this.hierarchy == hierarchy) return
        this.width = width
        this.height = height
        this.hierarchy = hierarchy
        unitScale = minOf(width / geometry.viewBoxWidth, height / geometry.viewBoxHeight)
        val offsetX = (width - geometry.viewBoxWidth * unitScale) * 0.5f
        val offsetY = (height - geometry.viewBoxHeight * unitScale) * 0.5f

        leftPath.reset()
        leftPath.addSculptedStarburst(
            cx = offsetX + geometry.leftBack.cx * unitScale,
            cy = offsetY + geometry.leftBack.cy * unitScale,
            rx = geometry.leftBack.rx * unitScale,
            ry = geometry.leftBack.ry * unitScale
        )
        rightPath.reset()
        rightPath.addSculptedStarburst(
            cx = offsetX + geometry.rightBack.cx * unitScale,
            cy = offsetY + geometry.rightBack.cy * unitScale,
            rx = geometry.rightBack.rx * unitScale,
            ry = geometry.rightBack.ry * unitScale
        )
        centerPath.reset()
        centerPath.addSculptedStarburst(
            cx = offsetX + geometry.centerFront.cx * unitScale,
            cy = offsetY + geometry.centerFront.cy * unitScale,
            rx = geometry.centerFront.rx * unitScale,
            ry = geometry.centerFront.ry * unitScale
        )
    }
}

/**
 * F2 stacked-wing four-pointed starburst cluster glyph (ISS-203, ViewBox 34×28):
 * - [SubagentIconHierarchy.PRIMARY]: main session large central star + two rear wing stars.
 * - [SubagentIconHierarchy.SECONDARY]: subagent/secondary session three equal-sized stacked stars.
 * - Active state uses pure zero-scale sinusoidal light-flow (`1800ms` cycle) with crisp occlusion.
 * - Animation phase reads are deferred strictly into the Canvas draw phase so parent scopes never recompose;
 *   when decorative animations are disabled by [LocalRenderPolicy] or [LocalReduceMotion], no infinite loop runs.
 * - Strictly pure Compose Canvas (zero backdrop sampling / zero GlassProbe hits in Paper mode).
 */
@Composable
internal fun SubagentClusterIcon(
    tint: Color,
    active: Boolean,
    modifier: Modifier = Modifier.size(
        width = SubagentRatioDisplay.CLUSTER_ICON_WIDTH_DP.dp,
        height = SubagentRatioDisplay.CLUSTER_ICON_HEIGHT_DP.dp
    ),
    hierarchy: SubagentIconHierarchy = SubagentIconHierarchy.PRIMARY,
    night: Boolean = false,
    @Suppress("UNUSED_PARAMETER") paper: Boolean = false
) {
    val activeTokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val skinTokens = if (activeTokens.night == night) {
        activeTokens
    } else {
        remember(surfaceProvider, night, activeTokens.palette) {
            surfaceProvider.resolveTokens(night = night, palette = activeTokens.palette)
        }
    }
    val motion = rememberVisibleDecorativeMotion(active, reduceMotion = LocalReduceMotion.current)
    val phaseState = rememberDecorativePhase(
        enabled = motion.enabled,
        durationMillis = SUBAGENT_LIGHT_FLOW_PERIOD_MS,
        targetValue = (2.0 * PI).toFloat(),
        repeatMode = RepeatMode.Restart,
        easing = LinearEasing,
    )

    val geometry = remember(hierarchy) { resolveSubagentClusterGeometry(hierarchy) }
    val palette = remember(skinTokens) { resolveSubagentClusterPalette(skinTokens) }
    val pathCache = remember { SubagentClusterPathCache() }

    Canvas(
        modifier = modifier.then(motion.modifier).graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
    ) {
        val phaseRadians = phaseState?.value ?: 0f
        val flow = resolveSubagentLightFlow(
            hierarchy = hierarchy,
            active = active,
            phaseRadians = phaseRadians,
            reduceMotion = !motion.enabled
        )
        pathCache.ensure(size.width, size.height, hierarchy, geometry)
        val unitScale = pathCache.unitScale
        val leftPath = pathCache.leftPath
        val rightPath = pathCache.rightPath
        val centerPath = pathCache.centerPath

        if (!active) {
            drawPath(path = leftPath, color = tint.copy(alpha = tint.alpha * flow.left.alpha))
            drawPath(path = rightPath, color = tint.copy(alpha = tint.alpha * flow.right.alpha))
            val idleStroke = Stroke(
                width = SubagentRatioDisplay.CLUSTER_IDLE_STROKE_UNIT * unitScale,
                cap = StrokeCap.Round,
                join = StrokeJoin.Round
            )
            // Punch real occlusion cutout through rear wings so the capsule surface fuses seamlessly inside the front star.
            drawPath(path = centerPath, color = Color.Black, blendMode = BlendMode.Clear)
            drawPath(path = centerPath, color = Color.Black, style = idleStroke, blendMode = BlendMode.Clear)
            drawPath(
                path = centerPath,
                color = tint.copy(alpha = tint.alpha * flow.center.alpha),
                style = idleStroke
            )
        } else {
            drawPath(path = leftPath, color = palette.left.copy(alpha = flow.left.alpha))
            drawPath(path = rightPath, color = palette.right.copy(alpha = flow.right.alpha))
            val occlusionStroke = Stroke(
                width = SubagentRatioDisplay.CLUSTER_ACTIVE_OCCLUSION_UNIT * unitScale,
                cap = StrokeCap.Round,
                join = StrokeJoin.Round
            )
            // Carve crisp negative-space occlusion border separating front center star from rear wing stars.
            drawPath(path = centerPath, color = Color.Black, blendMode = BlendMode.Clear)
            drawPath(path = centerPath, color = Color.Black, style = occlusionStroke, blendMode = BlendMode.Clear)
            drawPath(path = centerPath, color = palette.center.copy(alpha = flow.center.alpha))
        }
    }
}

@Composable
private fun SubagentActivePulseDot(
    coreColor: Color,
    haloColor: Color,
    coreDp: Float,
    haloDp: Float,
    floatingChrome: Boolean
) {
    val motion = rememberVisibleDecorativeMotion(active = floatingChrome)
    val pulseState = rememberDecorativePhase(enabled = motion.enabled, durationMillis = 1050)
    Canvas(modifier = Modifier.size(haloDp.dp).then(motion.modifier)) {
        val pulse = pulseState?.value
        val haloScale = if (pulse == null) 1f else 0.88f + pulse * 0.24f
        val haloAlpha = if (pulse == null) 1f else 0.55f + pulse * 0.45f
        val coreAlpha = if (pulse == null) 1f else 0.84f + pulse * 0.16f
        drawCircle(
            color = haloColor.copy(alpha = haloColor.alpha * haloAlpha),
            radius = (size.minDimension * 0.5f) * haloScale
        )
        drawCircle(
            color = coreColor.copy(alpha = coreColor.alpha * coreAlpha),
            radius = (coreDp.dp.toPx() * 0.5f)
        )
    }
}

@Composable
internal fun SubagentRatioText(
    counts: SubagentCounts,
    night: Boolean,
    ink: Color,
    modifier: Modifier = Modifier,
    inMenu: Boolean = false,
    @Suppress("UNUSED_PARAMETER") paper: Boolean = false,
    fontFamily: FontFamily? = null,
    hierarchy: SubagentIconHierarchy = SubagentIconHierarchy.PRIMARY,
    secondarySessionRunning: Boolean = false
) {
    val activeTokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val skinTokens = if (activeTokens.night == night) {
        activeTokens
    } else {
        remember(surfaceProvider, night, activeTokens.palette) {
            surfaceProvider.resolveTokens(night = night, palette = activeTokens.palette)
        }
    }
    val spec = SubagentRatioDisplay.resolveTextSpec(
        counts = counts,
        tokens = skinTokens,
        ink = ink,
        inMenu = inMenu,
        hierarchy = hierarchy,
        secondarySessionRunning = secondarySessionRunning
    )
    val isLeafSecondary = hierarchy == SubagentIconHierarchy.SECONDARY && counts.total == 0
    val localizedDesc = when {
        isLeafSecondary && secondarySessionRunning -> stringResource(R.string.chat_subagent_desc_leaf_running)
        isLeafSecondary -> stringResource(R.string.chat_subagent_desc_leaf_session)
        counts.active > 0 -> stringResource(R.string.chat_subagent_desc_active, counts.active, counts.total)
        else -> stringResource(R.string.chat_subagent_desc_idle, counts.total)
    }
    if (inMenu) {
        val localizedPrefix = stringResource(
            if (isLeafSecondary) R.string.chat_subagent_menu_status_title
            else R.string.chat_subagent_menu_internal_title
        )
        val localizedSpec = when {
            isLeafSecondary && secondarySessionRunning -> spec.copy(
                prefix = localizedPrefix,
                activeText = stringResource(R.string.chat_subagent_state_running),
                activeSuffix = "",
                totalText = ""
            )
            isLeafSecondary -> spec.copy(
                prefix = localizedPrefix,
                activeText = stringResource(R.string.chat_subagent_state_idle),
                activeSuffix = "",
                totalText = ""
            )
            counts.active > 0 -> spec.copy(
                prefix = localizedPrefix,
                activeText = counts.active.toString(),
                activeSuffix = stringResource(R.string.chat_subagent_menu_active_suffix),
                totalText = stringResource(R.string.chat_subagent_menu_slash_total, counts.total)
            )
            else -> spec.copy(
                prefix = localizedPrefix,
                activeText = stringResource(R.string.chat_subagent_state_idle),
                activeSuffix = "",
                totalText = stringResource(R.string.chat_subagent_menu_dot_total, counts.total)
            )
        }
        val menuTitle = SubagentRatioDisplay.resolveMenuTitle(localizedSpec)
        val statusLabel = SubagentRatioDisplay.buildMenuStatusLabel(localizedSpec)
        Column(
            modifier = modifier.semantics {
                contentDescription = localizedDesc
            },
            verticalArrangement = Arrangement.spacedBy(1.5.dp)
        ) {
            Text(
                text = menuTitle,
                color = spec.prefixColor,
                fontSize = SubagentRatioDisplay.MENU_TITLE_FONT_SIZE_SP.sp,
                lineHeight = SubagentRatioDisplay.MENU_TITLE_LINE_HEIGHT_SP.sp,
                fontWeight = FontWeight.Medium,
                fontFamily = fontFamily,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (statusLabel.isNotEmpty()) {
                Text(
                    text = statusLabel,
                    color = ink,
                    fontFamily = fontFamily,
                    style = LocalTextStyle.current.copy(
                        lineHeight = SubagentRatioDisplay.MENU_STATUS_LINE_HEIGHT_SP.sp,
                        fontFeatureSettings = "tnum"
                    ),
                    maxLines = 2,
                    softWrap = true
                )
            }
        }
        return
    }
    Row(
        modifier = modifier.semantics {
            contentDescription = localizedDesc
        },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (spec.tone == SubagentRatioTone.ACTIVE) 3.5.dp else 3.dp)
    ) {
        if (spec.showPulseDot && spec.dotCoreDp > 0f) {
            SubagentActivePulseDot(
                coreColor = spec.dotColor,
                haloColor = spec.dotHaloColor,
                coreDp = spec.dotCoreDp,
                haloDp = spec.dotHaloDp,
                floatingChrome = skinTokens.capabilities.floatingChrome
            )
        }
        if (spec.showIcon) {
            SubagentClusterIcon(
                tint = spec.iconColor,
                active = spec.iconActive,
                hierarchy = hierarchy,
                night = night,
                modifier = Modifier.size(width = spec.iconWidthDp.dp, height = spec.iconHeightDp.dp)
            )
        }
        val label = SubagentRatioDisplay.buildLabel(spec)
        if (label.isNotEmpty()) {
            Text(
                text = label,
                color = ink,
                fontFamily = fontFamily,
                style = LocalTextStyle.current.copy(
                    lineHeight = 14.sp,
                    fontFeatureSettings = "tnum"
                ),
                maxLines = 1,
                softWrap = false
            )
        }
    }
}
