package com.lumi.agentpocket

import android.os.Build
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Host-owned backdrop capture cadence & quality budget for API 31-32 / tablet downsampled glass.
 * Centralizes all offscreen capture thresholds so UI glass surfaces never hardcode timing values.
 */
@Immutable
data class BackdropCaptureBudget(
    val enabled: Boolean,
    val scale: Float = DownsampledBackdropMath.DEFAULT_SCALE,
    val blurRadiusDp: Float = DownsampledBackdropMath.DEFAULT_BLUR_RADIUS_DP,
    val idleRecordIntervalMs: Long = DownsampledBackdropMath.MIN_RECORD_INTERVAL_MS,
    val scrollRecordIntervalMs: Long = DownsampledBackdropMath.SCROLL_RECORD_INTERVAL_MS,
    val pauseDuringScroll: Boolean = false,
    val useGlassRendererV2: Boolean = enabled,
)

/**
 * Host-owned viewport Markdown prewarm budget consumed by [StreamViewportController] and
 * [StreamPrewarmCoordinator]. Turning [enabled] off cleanly disables speculative prewarming
 * while preserving on-demand parsing, card expansion, and interactions.
 */
@Immutable
data class StreamPrewarmBudget(
    val enabled: Boolean,
    val interactiveMaxCandidates: Int = 10,
    val interactiveAheadRows: Int = 7,
    val interactiveBehindRows: Int = 2,
    val idleOlderAheadRows: Int = 5,
    val idleNewerAheadRows: Int = 2,
    val jumpHaloMaxCandidates: Int = 8,
    val jumpHaloRadius: Int = 5,
    val backgroundSplitMaxCandidates: Int = 2,
    val scrollDebounceMs: Long = 80L,
    val jumpDebounceMs: Long = 35L,
)

/**
 * Host-owned background session directory prewarm budget consumed by [SessionPrewarmController].
 */
@Immutable
data class SessionPrewarmBudget(
    val enabled: Boolean,
    val maxCandidates: Int = SessionPrewarmController.DEFAULT_MAX_CANDIDATES,
    val cooldownMs: Long = SessionPrewarmController.DEFAULT_COOLDOWN_MS,
    val messageLimit: Int = SessionPrewarmController.PREWARM_MESSAGE_LIMIT,
)

/**
 * Host-owned Markdown AST & AnnotatedString cache budget.
 */
@Immutable
data class MarkdownCacheBudget(
    val astMaxEntries: Int = MARKDOWN_AST_CACHE_MAX_ENTRIES,
    val annotatedMaxEntries: Int = MARKDOWN_ANNOTATED_CACHE_MAX_ENTRIES,
)

@Immutable
data class MarkdownCacheStats(
    val astEntries: Int,
    val annotatedEntries: Int,
)

/**
 * Single authoritative host performance & prewarm profile (P-2HC / P-2GZ).
 *
 * All rendering policy, API 31-32 backdrop sampling cadence, viewport Markdown prewarming,
 * directory session prewarming, and Markdown cache budgets are resolved here in one place.
 * Plugin UI widgets (`:core:ui-components`, `:skins:*`, cards/tables/scrollers) remain untouched
 * when tuning tablet or phone performance.
 */
@Immutable
data class PocketPerformanceProfile(
    val renderPolicy: PocketRenderPolicy,
    val backdropCapture: BackdropCaptureBudget,
    val streamPrewarm: StreamPrewarmBudget,
    val sessionPrewarm: SessionPrewarmBudget,
    val markdownCache: MarkdownCacheBudget,
    val isTablet: Boolean,
    val sdkInt: Int,
    val prewarmMasterEnabled: Boolean,
    val downsampledBackdropMasterEnabled: Boolean,
) {
    /** True on API 31-32 / tablets where the downsampled hardware backdrop toggle applies. */
    val supportsDownsampledBackdropToggle: Boolean
        get() = renderPolicy.glassRenderMode != PocketGlassRenderMode.ZERO_GLASS &&
            sdkInt >= Build.VERSION_CODES.S &&
            !renderPolicy.allowFullScreenBackdropCapture
}

object PocketPerformanceHost {
    private val _profileFlow = MutableStateFlow(
        resolveProfile(
            tier = RenderPerformanceTier.DEFAULT,
            isPaper = false,
            prewarmEnabled = true,
            downsampledBackdropEnabled = true,
        )
    )
    val profileFlow: StateFlow<PocketPerformanceProfile> = _profileFlow.asStateFlow()

    @Volatile
    private var currentSnapshot: PocketPerformanceProfile = _profileFlow.value

    fun currentProfile(): PocketPerformanceProfile = currentSnapshot

    fun publishProfile(profile: PocketPerformanceProfile) {
        currentSnapshot = profile
        if (_profileFlow.value != profile) {
            _profileFlow.value = profile
        }
    }

    /**
     * Resolves the unified host performance & prewarm profile from user preferences, device
     * geometry, API level, and active skin.
     */
    fun resolveProfile(
        tier: RenderPerformanceTier,
        isPaper: Boolean,
        prewarmEnabled: Boolean = true,
        downsampledBackdropEnabled: Boolean = true,
        sdkInt: Int = Build.VERSION.SDK_INT,
        screenWidthPx: Int = 1080,
        screenHeightPx: Int = 2400,
        smallestScreenWidthDp: Int = 390,
        reduceMotion: Boolean = false,
    ): PocketPerformanceProfile {
        val isTablet = smallestScreenWidthDp >= LIGHTWEIGHT_FROST_TABLET_SW_DP
        val baseRenderPolicy = resolvePocketRenderPolicy(
            tier = tier,
            isPaper = isPaper,
            sdkInt = sdkInt,
            screenWidthPx = screenWidthPx,
            screenHeightPx = screenHeightPx,
            smallestScreenWidthDp = smallestScreenWidthDp,
            reduceMotion = reduceMotion,
        )
        val allowDownsampled = baseRenderPolicy.allowDownsampledOpticalBackdrop && downsampledBackdropEnabled
        val effectiveRenderPolicy = if (allowDownsampled == baseRenderPolicy.allowDownsampledOpticalBackdrop) {
            baseRenderPolicy
        } else {
            baseRenderPolicy.copy(allowDownsampledOpticalBackdrop = allowDownsampled)
        }

        val backdropCapture = when {
            !allowDownsampled -> BackdropCaptureBudget(enabled = false)
            tier == RenderPerformanceTier.QUALITY_FIRST -> BackdropCaptureBudget(
                enabled = true,
                scale = DownsampledBackdropMath.DEFAULT_SCALE,
                blurRadiusDp = DownsampledBackdropMath.DEFAULT_BLUR_RADIUS_DP,
                idleRecordIntervalMs = 33L,
                scrollRecordIntervalMs = 8L,
                pauseDuringScroll = false,
                useGlassRendererV2 = true,
            )
            else -> BackdropCaptureBudget(
                enabled = true,
                scale = DownsampledBackdropMath.DEFAULT_SCALE,
                blurRadiusDp = DownsampledBackdropMath.DEFAULT_BLUR_RADIUS_DP,
                idleRecordIntervalMs = 50L,
                scrollRecordIntervalMs = 16L,
                pauseDuringScroll = false,
                useGlassRendererV2 = true,
            )
        }

        val allowPrewarmByTier = prewarmEnabled && tier != RenderPerformanceTier.BATTERY_SAVER
        val streamPrewarm = when {
            !allowPrewarmByTier -> StreamPrewarmBudget(enabled = false)
            tier == RenderPerformanceTier.SMOOTH_FIRST -> StreamPrewarmBudget(
                enabled = true,
                interactiveMaxCandidates = 8,
                interactiveAheadRows = 6,
                interactiveBehindRows = 2,
                idleOlderAheadRows = 4,
                idleNewerAheadRows = 2,
                jumpHaloMaxCandidates = 6,
                jumpHaloRadius = 4,
                backgroundSplitMaxCandidates = 1,
                scrollDebounceMs = 20L,
                jumpDebounceMs = 0L,
            )
            tier == RenderPerformanceTier.QUALITY_FIRST -> StreamPrewarmBudget(
                enabled = true,
                interactiveMaxCandidates = 12,
                interactiveAheadRows = 8,
                interactiveBehindRows = 2,
                idleOlderAheadRows = 6,
                idleNewerAheadRows = 2,
                jumpHaloMaxCandidates = 8,
                jumpHaloRadius = 5,
                backgroundSplitMaxCandidates = 2,
                scrollDebounceMs = 16L,
                jumpDebounceMs = 0L,
            )
            else -> StreamPrewarmBudget(
                enabled = true,
                interactiveMaxCandidates = 10,
                interactiveAheadRows = 7,
                interactiveBehindRows = 2,
                idleOlderAheadRows = 5,
                idleNewerAheadRows = 2,
                jumpHaloMaxCandidates = 8,
                jumpHaloRadius = 5,
                backgroundSplitMaxCandidates = 2,
                scrollDebounceMs = 16L,
                jumpDebounceMs = 0L,
            )
        }

        val sessionPrewarm = when {
            !allowPrewarmByTier -> SessionPrewarmBudget(enabled = false, maxCandidates = 0)
            tier == RenderPerformanceTier.SMOOTH_FIRST -> SessionPrewarmBudget(
                enabled = true,
                maxCandidates = 2,
                cooldownMs = 25_000L,
                messageLimit = 35,
            )
            else -> SessionPrewarmBudget(
                enabled = true,
                maxCandidates = if (isTablet) 3 else SessionPrewarmController.DEFAULT_MAX_CANDIDATES,
                cooldownMs = SessionPrewarmController.DEFAULT_COOLDOWN_MS,
                messageLimit = SessionPrewarmController.PREWARM_MESSAGE_LIMIT,
            )
        }

        val markdownCache = MarkdownCacheBudget(
            astMaxEntries = if (tier == RenderPerformanceTier.BATTERY_SAVER) 240 else MARKDOWN_AST_CACHE_MAX_ENTRIES,
            annotatedMaxEntries = if (tier == RenderPerformanceTier.BATTERY_SAVER) 384 else MARKDOWN_ANNOTATED_CACHE_MAX_ENTRIES,
        )

        return PocketPerformanceProfile(
            renderPolicy = effectiveRenderPolicy,
            backdropCapture = backdropCapture,
            streamPrewarm = streamPrewarm,
            sessionPrewarm = sessionPrewarm,
            markdownCache = markdownCache,
            isTablet = isTablet,
            sdkInt = sdkInt,
            prewarmMasterEnabled = prewarmEnabled,
            downsampledBackdropMasterEnabled = downsampledBackdropEnabled,
        )
    }

    fun markdownCacheStats(): MarkdownCacheStats = MarkdownCacheStats(
        astEntries = MarkdownAstCache.size(),
        annotatedEntries = MarkdownAnnotatedStringCache.size(),
    )

    fun clearMarkdownCaches(): MarkdownCacheStats {
        val before = markdownCacheStats()
        MarkdownAstCache.clear()
        MarkdownAnnotatedStringCache.clear()
        return before
    }
}

val LocalPocketPerformanceProfile = staticCompositionLocalOf {
    PocketPerformanceHost.currentProfile()
}
