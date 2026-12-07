package com.lumi.agentpocket

import androidx.annotation.StringRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import com.lumi.agentpocket.R
import com.lumi.agentpocket.skin.glass.GlassMaterialSource

/**
 * AgentPocket Full-Glass Optical Palette System (ISS-110 + ISS-112):
 * - 3 Sculpted Luminous Silk-Fluid Day Palettes ("mint" 晨雾翡翠 / "sky" 晴空丝绸 / "cream" 暖瓷杏光)
 * - 1 True Carbon OLED Obsidian Aurora Night Palette ("night" 极夜深蓝 — zero murky purple!)
 * - Static zero-idle-GPU AGSL domain-warped organic silk-fold mesh (Android 13+) with IGN micro-dithering
 *   and seamless Canvas fallback below API 33.
 */
object DreamColors {
    val BubbleHues = listOf(
        Color(0xFF188668), // Glacier Mint
        Color(0xFF1A6CF0), // Apple Azure
        Color(0xFFD66884), // Soft Rose
        Color(0xFF3E689B), // Slate Blue
        Color(0xFFC86442), // Warm Terracotta
        Color(0xFF6B65B8), // Clean Indigo
    )

    val Codex = Color(0xFF28344B)
    val Antigravity = Color(0xFF2B72E8)
    val Lumi = Color(0xFFD85B84)
    val Apm = Color(0xFFC47A2C)
    val Live = Color(0xFF1E9B72)
    val Warn = Color(0xFFD9822B)
    val Danger = Color(0xFFD94A54)

    // Official E5 "Glass Lens" 3-Ribbon Presence Palette (ISS-268, Liquid Glass skin only)
    fun presenceMint(nightMode: Boolean): Color =
        if (nightMode) Color(0xFF4EF6B8) else Color(0xFF14B88A)

    fun presenceSky(nightMode: Boolean): Color =
        if (nightMode) Color(0xFF3294FF) else Color(0xFF2684F0)

    fun presenceAmber(nightMode: Boolean): Color =
        if (nightMode) Color(0xFFF2A650) else Color(0xFFE58D2E)

    fun paletteLabel(palette: String, nightMode: Boolean): String = when {
        nightMode -> "暗夜琉璃"
        palette == "sky" -> "晴空琉璃"
        palette == "cream" -> "暖阳琥珀"
        else -> "薄荷琉璃"
    }

    @StringRes
    fun paletteLabelRes(palette: String, nightMode: Boolean): Int = when {
        nightMode -> R.string.settings_theme_night
        palette == "sky" -> R.string.settings_theme_sky
        palette == "cream" -> R.string.settings_theme_cream
        else -> R.string.settings_theme_mint
    }

    @StringRes
    fun paletteShortLabelRes(palette: String): Int = when (palette) {
        "sky" -> R.string.settings_palette_sky
        "cream" -> R.string.settings_palette_cream
        else -> R.string.settings_palette_mint
    }

    @StringRes
    fun localizedPaletteLabelRes(skinId: String, palette: String, nightMode: Boolean): Int = when {
        !nightMode -> paletteShortLabelRes(palette)
        skinId == "paper_journal" -> when (palette) {
            "sky" -> R.string.settings_palette_paper_night_sky
            "cream" -> R.string.settings_palette_paper_night_cream
            else -> R.string.settings_palette_paper_night_mint
        }
        else -> when (palette) {
            "sky" -> R.string.settings_palette_glass_night_sky
            "cream" -> R.string.settings_palette_glass_night_cream
            else -> R.string.settings_palette_glass_night_mint
        }
    }

    fun nextDayPalette(current: String): String = when (current) {
        "mint" -> "sky"
        "sky" -> "cream"
        else -> "mint"
    }

    fun hasGreenPalette(palette: String): Boolean {
        val hue = themeAccent(palette, nightMode = false)
        return hue.green > hue.red && hue.green > hue.blue
    }

    /** Running work gets its own ink so mint surfaces stay distinct from task status. */
    fun runningAccent(palette: String, night: Boolean): Color {
        return if (hasGreenPalette(palette)) {
            if (night) Color(0xFFFFCF93) else Color(0xFF253E78)
        } else {
            if (night) Color(0xFF8EE6C4) else Color(0xFF12563C)
        }
    }

    fun themeAccent(palette: String, nightMode: Boolean): Color =
        GlassMaterialSource.resolve(night = nightMode, palette = palette).accent

    fun inkPrimary(nightMode: Boolean, palette: String = "mint"): Color = when {
        nightMode -> Color(0xFFF5F8FC)
        palette == "cream" -> Color(0xFF1E130B)
        palette == "sky" -> Color(0xFF0B1522)
        else -> Color(0xFF0A1F1A)
    }

    fun inkSecondary(nightMode: Boolean, palette: String = "mint"): Color =
        inkPrimary(nightMode, palette).copy(alpha = if (nightMode) 0.72f else 0.70f)

    // Full-Glass Optical Translucent Crystal Surfaces (smoked obsidian crystal at night, clear sculpted crystal by day)
    fun chatActionFill(accent: Color, night: Boolean): Color =
        accent.copy(alpha = if (night) 0.32f else 0.26f)

    fun chatPanelCore(night: Boolean, tint: Color): Color {
        val base = GlassMaterialSource.resolve(night = night).floatingIslandCore
        return if (night) base else tint.copy(alpha = 0.06f).compositeOver(base)
    }

    fun chatSecondary(night: Boolean, palette: String): Color =
        inkPrimary(night, palette).copy(alpha = 0.84f)

    fun chatWell(night: Boolean, palette: String = "mint"): Color =
        if (night) Color.White.copy(alpha = 0.085f) else inkPrimary(false, palette).copy(alpha = 0.075f)

    fun glassCard(nightMode: Boolean): Color =
        GlassMaterialSource.resolve(night = nightMode).cardBg

    fun glassPillIdle(nightMode: Boolean): Color =
        GlassMaterialSource.resolve(night = nightMode).pillIdleBg

    fun glassPillActive(nightMode: Boolean): Color =
        GlassMaterialSource.resolve(night = nightMode).pillActiveBg

    fun glassInset(nightMode: Boolean): Color =
        GlassMaterialSource.resolve(night = nightMode).insetBg

    fun glassBorder(nightMode: Boolean): Color =
        GlassMaterialSource.resolve(night = nightMode).borderColor

    fun glassSheet(nightMode: Boolean, palette: String = "mint"): Color =
        GlassMaterialSource.resolve(night = nightMode, palette = palette).sheetSolid

    /**
     * Theme-aware translucent frosted veil for high-radius GPU blurred sheets (e.g. Session Outline v2).
     * Reads directly from [GlassMaterialSource] so dialogs, bottom sheets, and floating surfaces share one recipe.
     */
    fun frostedSheetTop(nightMode: Boolean, palette: String = "mint"): Color =
        GlassMaterialSource.resolve(night = nightMode, palette = palette).sheetTop

    fun frostedSheetMid(nightMode: Boolean, palette: String = "mint"): Color =
        GlassMaterialSource.resolve(night = nightMode, palette = palette).sheetMid

    fun frostedSheetBottom(nightMode: Boolean, palette: String = "mint"): Color =
        GlassMaterialSource.resolve(night = nightMode, palette = palette).sheetBottom

    internal fun agslSpec(
        palette: String,
        nightMode: Boolean,
        nightGlowScale: Float = 1.0f
    ): SilkMeshPaletteSpec = buildDreamAgslSpec(palette, nightMode, nightGlowScale)

    internal fun backdropSpec(
        palette: String,
        nightMode: Boolean,
        nightGlowScale: Float = 1.0f
    ): BackdropPaletteSpec = buildDreamBackdropSpec(palette, nightMode, nightGlowScale)

    internal fun lightRigSpec(
        palette: String,
        nightMode: Boolean,
        nightGlowScale: Float = 1.0f
    ): BackdropLightRigSpec = buildDreamLightRigSpec(palette, nightMode, nightGlowScale)

    // Legacy alias methods retained so all existing dialogs & tests stay 100% source-compatible
    fun paperCard(nightMode: Boolean): Color = glassCard(nightMode)
    fun paperSubtle(nightMode: Boolean): Color = glassInset(nightMode)
    fun paperBorder(nightMode: Boolean): Color = glassBorder(nightMode)

    fun pastelWash(accent: Color, nightMode: Boolean): Color =
        if (nightMode) Color(0xFF171A24).lerpToward(accent, 0.14f)
        else Color.White.copy(alpha = 0.76f).lerpToward(accent, 0.06f)

    private fun Color.lerpToward(other: Color, t: Float): Color = Color(
        red = red + (other.red - red) * t,
        green = green + (other.green - green) * t,
        blue = blue + (other.blue - blue) * t,
        alpha = alpha
    )

    fun hueForKey(key: String): Color {
        val k = key.lowercase()
        return when {
            "agent-pocket" in k -> Color(0xFF1A6CF0)
            "cyberlife" in k || "lumi" in k -> Lumi
            "fridge" in k -> Color(0xFF188668)
            "agy" in k || "antigravity" in k -> Antigravity
            "codex" in k -> Codex
            else -> BubbleHues[kotlin.math.abs(k.hashCode()) % BubbleHues.size]
        }
    }

    fun agentColor(agent: String): Color = when (agent) {
        "antigravity" -> Antigravity
        "aistudio" -> Color(0xFF3B82F6)
        "lumi" -> Lumi
        "apm" -> Apm
        else -> Codex
    }

    fun agentLabel(agent: String): String = when (agent.trim().lowercase()) {
        "antigravity" -> "Antigravity"
        "aistudio" -> "AI Studio"
        "lumi" -> "露米"
        "apm" -> "APM"
        "codex" -> "Codex"
        else -> agent.trim().ifEmpty { "Agent" }
    }

    @StringRes
    fun agentLabelRes(agent: String): Int = when (agent.trim().lowercase()) {
        "antigravity" -> R.string.settings_agent_antigravity
        "aistudio" -> R.string.settings_agent_aistudio
        "lumi" -> R.string.settings_agent_lumi
        "apm" -> R.string.settings_agent_apm
        "codex" -> R.string.settings_agent_codex
        else -> R.string.chat_role_assistant
    }

    fun statusLabel(s: String): String = when (s) {
        "running" -> "运行中"
        "unknown" -> "状态待同步"
        "waiting" -> "等待中"
        "accepted" -> "已到 PC"
        "queued" -> "等待发送"
        "applied" -> "窗口接手"
        "uncertain" -> "结果待核对"
        "cancelled" -> "已撤回"
        "rejected", "error" -> "异常"
        "done", "verified", "completed" -> "已完成"
        else -> "空闲"
    }

    @StringRes
    fun statusLabelRes(s: String): Int = when (s) {
        "running" -> R.string.status_running
        "unknown" -> R.string.settings_status_syncing
        "waiting" -> R.string.status_waiting
        "accepted" -> R.string.settings_status_accepted
        "queued" -> R.string.settings_status_queued
        "applied" -> R.string.settings_status_applied
        "uncertain" -> R.string.settings_status_uncertain
        "cancelled" -> R.string.settings_status_cancelled
        "rejected", "error" -> R.string.status_error
        "done", "verified", "completed" -> R.string.settings_status_completed
        else -> R.string.status_idle
    }
}

private fun buildLightScheme(palette: String) = lightColorScheme(
    primary = DreamColors.themeAccent(palette, false),
    onPrimary = Color.White,
    primaryContainer = when (palette) {
        "sky" -> Color(0xFFDCEBFF)
        "cream" -> Color(0xFFFCE5D8)
        else -> Color(0xFFD6F2E8)
    },
    onPrimaryContainer = DreamColors.inkPrimary(false, palette),
    secondary = Color(0xFF475569),
    secondaryContainer = Color(0xFFEDF2F7),
    onSecondaryContainer = DreamColors.inkPrimary(false, palette),
    background = when (palette) {
        "sky" -> Color(0xFFBBD9FA)
        "cream" -> Color(0xFFF6DFC3)
        else -> Color(0xFFB3E8D8)
    },
    surface = Color(0xFFFFFFFF),
    surfaceVariant = Color(0xFFF1F5F9),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF8FAFC),
    surfaceContainer = Color(0xFFF1F5F9),
    surfaceContainerHigh = Color(0xFFE9EFF5),
    surfaceContainerHighest = Color(0xFFE2E8F0),
    outline = Color(0xFF94A3B8),
    outlineVariant = Color(0xFFCBD5E1),
    onBackground = DreamColors.inkPrimary(false, palette),
    onSurface = DreamColors.inkPrimary(false, palette),
    onSurfaceVariant = DreamColors.inkSecondary(false, palette),
)

private val DarkCarbonScheme = darkColorScheme(
    primary = Color(0xFF60A5FA),
    onPrimary = Color(0xFF040D1A),
    primaryContainer = Color(0xFF132238),
    onPrimaryContainer = Color(0xFFEFF6FF),
    secondary = Color(0xFF8A96AA),
    onSecondary = Color(0xFF080C12),
    secondaryContainer = Color(0xFF141822),
    onSecondaryContainer = Color(0xFFF1F5F9),
    background = Color(0xFF020305),
    surface = Color(0xFF090B10),
    surfaceVariant = Color(0xFF121620),
    surfaceContainerLowest = Color(0xFF030407),
    surfaceContainerLow = Color(0xFF080A0F),
    surfaceContainer = Color(0xFF0D1017),
    surfaceContainerHigh = Color(0xFF141822),
    surfaceContainerHighest = Color(0xFF1C212E),
    outline = Color(0xFF475063),
    outlineVariant = Color(0xFF1F2533),
    onBackground = Color(0xFFF3F6FA),
    onSurface = Color(0xFFF3F6FA),
    onSurfaceVariant = Color(0xFFA6B1C4),
)

val LocalThemePalette = androidx.compose.runtime.staticCompositionLocalOf { "mint" }

@Composable
fun AgentPocketTheme(
    nightMode: Boolean,
    palette: String = "mint",
    content: @Composable () -> Unit
) {
    val target = if (nightMode) DarkCarbonScheme else buildLightScheme(palette)
    val spec = tween<Color>(durationMillis = 220, easing = FastOutSlowInEasing)
    val scheme = target.copy(
        primary = animateColorAsState(target.primary, spec, label = "scheme_primary").value,
        background = animateColorAsState(target.background, spec, label = "scheme_bg").value,
        surface = animateColorAsState(target.surface, spec, label = "scheme_surface").value,
        surfaceVariant = animateColorAsState(target.surfaceVariant, spec, label = "scheme_surface_var").value,
        onBackground = animateColorAsState(target.onBackground, spec, label = "scheme_on_bg").value,
        onSurface = animateColorAsState(target.onSurface, spec, label = "scheme_on_surface").value,
        onSurfaceVariant = animateColorAsState(target.onSurfaceVariant, spec, label = "scheme_on_surface_var").value
    )
    MaterialTheme(colorScheme = scheme) {
        CompositionLocalProvider(
            LocalContentColor provides scheme.onBackground,
            LocalThemePalette provides palette
        ) {
            content()
        }
    }
}

/**
 * Zero-Idle-GPU Static Organic Silk-Fold Backdrop (ISS-112):
 * - Android 13+ (API >= 33): single-frame cached AGSL [RuntimeShader] domain-warped organic silk-fold
 *   mesh with 4 luminous anchors, dual satin caustic folds, and TPDF IGN micro-dithering (`±1.5 / 255.0`).
 * - Pre-Android 13 / JVM tests / shader fallback: seamless high-precision Canvas fluid + silk ribbon renderer.
 */
@Composable
fun DreamyStaticBackdrop(
    nightMode: Boolean,
    palette: String = "mint",
    modifier: Modifier = Modifier
) {
    if (PocketPackNativeCanvas(modifier)) return
    Box(modifier.fillMaxSize().dreamyStaticBackdropMaterial(nightMode, palette))
}
