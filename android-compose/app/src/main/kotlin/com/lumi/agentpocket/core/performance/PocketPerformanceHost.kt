package com.lumi.agentpocket

import android.content.ComponentCallbacks2
import android.os.Build
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Host-owned real-time Haze backdrop blur budget shared identically across Android 12 (API 31)
 * tablets and Android 13-16 phones (zero async capture throttle or platform fork).
 */
@Immutable
data class BackdropCaptureBudget(
    val enabled: Boolean,
    val blurRadiusDp: Float = PocketHazeDefaults.DEFAULT_BLUR_RADIUS_DP,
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
    val astMaxBytes: Long = MARKDOWN_AST_CACHE_MAX_BYTES,
    val annotatedMaxBytes: Long = MARKDOWN_ANNOTATED_CACHE_MAX_BYTES,
)

@Immutable
data class MarkdownCacheStats(
    val astEntries: Int,
    val annotatedEntries: Int,
    val astBytes: Long = 0L,
    val annotatedBytes: Long = 0L,
    val blockSplitEntries: Int = 0,
    val blockSplitBytes: Long = 0L,
)

internal enum class MemoryTrimAction {
    NONE,
    TRIM_HALF,
    EVICT_ALL,
}

@Suppress("DEPRECATION")
internal fun resolveMemoryTrimAction(level: Int): MemoryTrimAction = when {
    level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND ||
        level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> MemoryTrimAction.EVICT_ALL
    level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN ||
        level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> MemoryTrimAction.TRIM_HALF
    else -> MemoryTrimAction.NONE
}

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
            supportsLiveBackdrop = true,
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
        supportsLiveBackdrop: Boolean,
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
            supportsLiveBackdrop = supportsLiveBackdrop,
            sdkInt = sdkInt,
            screenWidthPx = screenWidthPx,
            screenHeightPx = screenHeightPx,
            smallestScreenWidthDp = smallestScreenWidthDp,
            reduceMotion = reduceMotion,
        )
        val allowHaze = supportsLiveBackdrop &&
            tier != RenderPerformanceTier.BATTERY_SAVER &&
            sdkInt >= Build.VERSION_CODES.S &&
            downsampledBackdropEnabled
        val allowDownsampled = baseRenderPolicy.allowDownsampledOpticalBackdrop && downsampledBackdropEnabled
        val effectiveRenderPolicy = if (allowDownsampled == baseRenderPolicy.allowDownsampledOpticalBackdrop) {
            baseRenderPolicy
        } else {
            baseRenderPolicy.copy(allowDownsampledOpticalBackdrop = allowDownsampled)
        }

        val backdropCapture = when {
            !allowHaze -> BackdropCaptureBudget(enabled = false)
            tier == RenderPerformanceTier.QUALITY_FIRST -> BackdropCaptureBudget(
                enabled = true,
                blurRadiusDp = 18f,
            )
            else -> BackdropCaptureBudget(
                enabled = true,
                blurRadiusDp = 14f,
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
            astMaxBytes = if (tier == RenderPerformanceTier.BATTERY_SAVER) MARKDOWN_AST_CACHE_MAX_BYTES / 2L else MARKDOWN_AST_CACHE_MAX_BYTES,
            annotatedMaxBytes = if (tier == RenderPerformanceTier.BATTERY_SAVER) MARKDOWN_ANNOTATED_CACHE_MAX_BYTES / 2L else MARKDOWN_ANNOTATED_CACHE_MAX_BYTES,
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
        astBytes = MarkdownAstCache.weightBytes(),
        annotatedBytes = MarkdownAnnotatedStringCache.weightBytes(),
        blockSplitEntries = MarkdownBlockSplitCache.size(),
        blockSplitBytes = MarkdownBlockSplitCache.weightBytes(),
    )

    fun trimMarkdownCachesToHalf(): MarkdownCacheStats {
        val before = markdownCacheStats()
        MarkdownAstCache.trimToHalf()
        MarkdownAnnotatedStringCache.trimToHalf()
        MarkdownBlockSplitCache.trimToHalf()
        return before
    }

    fun clearMarkdownCaches(): MarkdownCacheStats {
        val before = markdownCacheStats()
        MarkdownAstCache.clear()
        MarkdownAnnotatedStringCache.clear()
        MarkdownBlockSplitCache.clear()
        return before
    }
}

val LocalPocketPerformanceProfile = staticCompositionLocalOf {
    PocketPerformanceHost.currentProfile()
}
