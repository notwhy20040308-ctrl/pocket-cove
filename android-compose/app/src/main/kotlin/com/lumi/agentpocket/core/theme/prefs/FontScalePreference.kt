package com.lumi.agentpocket.core.theme

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.lumi.agentpocket.GlassQualityPreference
import com.lumi.agentpocket.RenderPerformanceTier
import java.util.Locale
import kotlin.math.abs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Supported global font scale presets applied at the app root via [androidx.compose.ui.platform.LocalDensity].
 */
enum class AppFontScalePreset(val scale: Float, val label: String) {
    SCALE_85(0.85f, "85%"),
    SCALE_95(0.95f, "95%"),
    SCALE_100(1.0f, "100%"),
    SCALE_110(1.1f, "110%"),
    SCALE_120(1.2f, "120%"),
    SCALE_135(1.35f, "135%");

    companion object {
        val DEFAULT: AppFontScalePreset = SCALE_100
        const val MIN_SCALE: Float = 0.85f
        const val MAX_SCALE: Float = 1.35f

        /** Clamps any arbitrary scale into [MIN_SCALE, MAX_SCALE]; non-finite values fall back to [DEFAULT]. */
        fun clampScale(raw: Float): Float {
            if (!raw.isFinite()) return DEFAULT.scale
            return raw.coerceIn(MIN_SCALE, MAX_SCALE)
        }

        /** Snaps any arbitrary float to the nearest supported [AppFontScalePreset]. */
        fun nearest(raw: Float): AppFontScalePreset {
            val clamped = clampScale(raw)
            return entries.minBy { abs(it.scale - clamped) }
        }

        /** Parses a persisted float string or falls back to [DEFAULT]. */
        fun fromStoredValue(raw: String?): AppFontScalePreset {
            val parsed = raw?.trim()?.toFloatOrNull() ?: return DEFAULT
            return nearest(parsed)
        }
    }
}

/**
 * Reserved font-family preference persisted alongside font scale for future custom font expansion.
 * Currently defaults to [SYSTEM] without altering typography behavior.
 */
enum class AppFontFamilyPreference(val storageKey: String) {
    SYSTEM("system");

    companion object {
        val DEFAULT: AppFontFamilyPreference = SYSTEM

        fun fromStorageKey(key: String?): AppFontFamilyPreference {
            val normalized = key?.trim()?.lowercase(Locale.ROOT).orEmpty()
            return entries.firstOrNull { it.storageKey == normalized } ?: DEFAULT
        }
    }
}

data class AppDisplayPrefsState(
    val fontScale: Float = AppFontScalePreset.DEFAULT.scale,
    val fontFamily: AppFontFamilyPreference = AppFontFamilyPreference.DEFAULT,
    val showFpsOverlay: Boolean = AppDisplayPrefsStore.DEFAULT_SHOW_FPS_OVERLAY,
    val glassQuality: GlassQualityPreference = GlassQualityPreference.AUTO,
    val renderTier: RenderPerformanceTier = RenderPerformanceTier.DEFAULT,
    val prewarmEnabled: Boolean = AppDisplayPrefsStore.DEFAULT_PREWARM_ENABLED,
    val downsampledBackdropEnabled: Boolean = AppDisplayPrefsStore.DEFAULT_DOWNSAMPLED_BACKDROP_ENABLED,
) {
    val fontScalePreset: AppFontScalePreset
        get() = AppFontScalePreset.nearest(fontScale)
}

/**
 * Persistent display preferences store modeled after [AppLanguageStore].
 * Stores global font scale, reserved font family slot, real-time FPS overlay toggle, unified 4-tier
 * rendering & smoothness preference ([RenderPerformanceTier]), and synchronized legacy
 * [GlassQualityPreference] in SharedPreferences (`agent_pocket_prefs`), exposing both Compose-observable
 * state and [StateFlow].
 */
object AppDisplayPrefsStore {
    internal const val PREFS_NAME = "agent_pocket_prefs"
    internal const val KEY_APP_FONT_SCALE = "app_font_scale"
    internal const val KEY_APP_FONT_FAMILY = "app_font_family"
    internal const val KEY_SHOW_FPS_OVERLAY = "show_fps_overlay"
    internal const val KEY_GLASS_QUALITY = "glass_quality_pref"
    internal const val KEY_RENDER_TIER = "render_performance_tier"
    internal const val KEY_PREWARM_ENABLED = "host_prewarm_enabled"
    internal const val KEY_DOWNSAMPLED_BACKDROP_ENABLED = "host_downsampled_backdrop_enabled"
    internal const val DEFAULT_SHOW_FPS_OVERLAY = false
    internal const val DEFAULT_PREWARM_ENABLED = true
    internal const val DEFAULT_DOWNSAMPLED_BACKDROP_ENABLED = true

    private val _stateFlow = MutableStateFlow(AppDisplayPrefsState())
    val stateFlow: StateFlow<AppDisplayPrefsState> = _stateFlow.asStateFlow()

    var fontScale: Float by mutableFloatStateOf(AppFontScalePreset.DEFAULT.scale)
        private set

    var fontFamily: AppFontFamilyPreference by mutableStateOf(AppFontFamilyPreference.DEFAULT)
        private set

    var showFpsOverlay: Boolean by mutableStateOf(DEFAULT_SHOW_FPS_OVERLAY)
        private set

    var glassQuality: GlassQualityPreference by mutableStateOf(GlassQualityPreference.AUTO)
        private set

    var renderTier: RenderPerformanceTier by mutableStateOf(RenderPerformanceTier.DEFAULT)
        private set

    var prewarmEnabled: Boolean by mutableStateOf(DEFAULT_PREWARM_ENABLED)
        private set

    var downsampledBackdropEnabled: Boolean by mutableStateOf(DEFAULT_DOWNSAMPLED_BACKDROP_ENABLED)
        private set

    fun clampFontScale(raw: Float): Float = AppFontScalePreset.clampScale(raw)

    fun snapFontScalePreset(raw: Float): AppFontScalePreset = AppFontScalePreset.nearest(raw)

    internal fun resolveLoadedRenderPrefs(
        hasRenderTierKey: Boolean,
        rawRenderTier: String?,
        rawLegacyGlassQuality: String?
    ): Pair<RenderPerformanceTier, GlassQualityPreference> {
        return if (hasRenderTierKey && !rawRenderTier.isNullOrBlank()) {
            val tier = RenderPerformanceTier.fromWire(rawRenderTier)
            tier to tier.toLegacyGlassQuality()
        } else {
            val legacy = GlassQualityPreference.fromWire(rawLegacyGlassQuality)
            val migratedTier = RenderPerformanceTier.fromLegacyGlassQuality(legacy)
            migratedTier to migratedTier.toLegacyGlassQuality()
        }
    }

    private fun publish(next: AppDisplayPrefsState) {
        fontScale = next.fontScale
        fontFamily = next.fontFamily
        showFpsOverlay = next.showFpsOverlay
        glassQuality = next.glassQuality
        renderTier = next.renderTier
        prewarmEnabled = next.prewarmEnabled
        downsampledBackdropEnabled = next.downsampledBackdropEnabled
        if (_stateFlow.value != next) {
            _stateFlow.value = next
        }
    }

    fun load(context: Context): AppDisplayPrefsState {
        val prefs = runCatching {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        }.getOrNull() ?: return AppDisplayPrefsState()

        val rawScale = runCatching {
            if (prefs.contains(KEY_APP_FONT_SCALE)) {
                prefs.getFloat(KEY_APP_FONT_SCALE, AppFontScalePreset.DEFAULT.scale)
            } else {
                AppFontScalePreset.DEFAULT.scale
            }
        }.getOrElse {
            AppFontScalePreset.fromStoredValue(runCatching { prefs.getString(KEY_APP_FONT_SCALE, null) }.getOrNull()).scale
        }
        val preset = snapFontScalePreset(rawScale)
        val family = AppFontFamilyPreference.fromStorageKey(
            runCatching { prefs.getString(KEY_APP_FONT_FAMILY, AppFontFamilyPreference.DEFAULT.storageKey) }.getOrNull()
        )
        val fpsEnabled = runCatching {
            prefs.getBoolean(KEY_SHOW_FPS_OVERLAY, DEFAULT_SHOW_FPS_OVERLAY)
        }.getOrDefault(DEFAULT_SHOW_FPS_OVERLAY)
        val hasRenderTier = runCatching { prefs.contains(KEY_RENDER_TIER) }.getOrDefault(false)
        val rawRenderTier = if (hasRenderTier) {
            runCatching { prefs.getString(KEY_RENDER_TIER, null) }.getOrNull()
        } else {
            null
        }
        val rawLegacyGlassQuality = runCatching {
            prefs.getString(KEY_GLASS_QUALITY, GlassQualityPreference.AUTO.wireValue)
        }.getOrNull()
        val (resolvedTier, resolvedGlassQuality) = resolveLoadedRenderPrefs(
            hasRenderTierKey = hasRenderTier,
            rawRenderTier = rawRenderTier,
            rawLegacyGlassQuality = rawLegacyGlassQuality
        )

        val prewarmEnabledPref = runCatching {
            prefs.getBoolean(KEY_PREWARM_ENABLED, DEFAULT_PREWARM_ENABLED)
        }.getOrDefault(DEFAULT_PREWARM_ENABLED)
        val downsampledBackdropPref = runCatching {
            prefs.getBoolean(KEY_DOWNSAMPLED_BACKDROP_ENABLED, DEFAULT_DOWNSAMPLED_BACKDROP_ENABLED)
        }.getOrDefault(DEFAULT_DOWNSAMPLED_BACKDROP_ENABLED)

        return AppDisplayPrefsState(
            fontScale = preset.scale,
            fontFamily = family,
            showFpsOverlay = fpsEnabled,
            glassQuality = resolvedGlassQuality,
            renderTier = resolvedTier,
            prewarmEnabled = prewarmEnabledPref,
            downsampledBackdropEnabled = downsampledBackdropPref,
        )
    }

    fun initialize(context: Context): AppDisplayPrefsState {
        val loaded = load(context)
        publish(loaded)
        return loaded
    }

    fun setFontScale(context: Context, preset: AppFontScalePreset) {
        val normalized = snapFontScalePreset(preset.scale)
        runCatching {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putFloat(KEY_APP_FONT_SCALE, normalized.scale)
                .apply()
        }
        publish(_stateFlow.value.copy(fontScale = normalized.scale))
    }

    fun setFontScale(context: Context, scale: Float) {
        setFontScale(context, snapFontScalePreset(scale))
    }

    fun setFontFamily(context: Context, family: AppFontFamilyPreference) {
        runCatching {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_APP_FONT_FAMILY, family.storageKey)
                .apply()
        }
        publish(_stateFlow.value.copy(fontFamily = family))
    }

    fun setShowFpsOverlay(context: Context, enabled: Boolean) {
        runCatching {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_SHOW_FPS_OVERLAY, enabled)
                .apply()
        }
        publish(_stateFlow.value.copy(showFpsOverlay = enabled))
    }

    fun setRenderTier(context: Context, tier: RenderPerformanceTier) {
        val syncedQuality = tier.toLegacyGlassQuality()
        runCatching {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_RENDER_TIER, tier.wireValue)
                .putString(KEY_GLASS_QUALITY, syncedQuality.wireValue)
                .apply()
        }
        publish(_stateFlow.value.copy(renderTier = tier, glassQuality = syncedQuality))
    }

    fun setGlassQuality(context: Context, pref: GlassQualityPreference) {
        val syncedTier = RenderPerformanceTier.fromLegacyGlassQuality(pref)
        runCatching {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_GLASS_QUALITY, pref.wireValue)
                .putString(KEY_RENDER_TIER, syncedTier.wireValue)
                .apply()
        }
        publish(_stateFlow.value.copy(glassQuality = pref, renderTier = syncedTier))
    }

    fun setPrewarmEnabled(context: Context, enabled: Boolean) {
        runCatching {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_PREWARM_ENABLED, enabled)
                .apply()
        }
        publish(_stateFlow.value.copy(prewarmEnabled = enabled))
    }

    fun setDownsampledBackdropEnabled(context: Context, enabled: Boolean) {
        runCatching {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_DOWNSAMPLED_BACKDROP_ENABLED, enabled)
                .apply()
        }
        publish(_stateFlow.value.copy(downsampledBackdropEnabled = enabled))
    }

    internal fun resetForTest() {
        publish(AppDisplayPrefsState())
    }
}
