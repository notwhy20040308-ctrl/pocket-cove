package com.lumi.agentpocket.core.theme

import android.app.Activity
import android.app.LocaleManager
import android.content.Context
import android.content.ContextWrapper
import android.content.res.AssetManager
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.os.LocaleList
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.lumi.agentpocket.ui.components.controls.PocketSurface
import com.lumi.agentpocket.ui.contract.surface.UiSurfaceRole
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class AppLanguage(val storageKey: String, val languageTag: String?) {
    SYSTEM("system", null),
    ZH("zh", "zh-CN"),
    EN("en", "en");

    /**
     * Canonical BCP-47 locale tag synced with Android 13+ [LocaleManager.setApplicationLocales]
     * and applied to [Configuration] overrides (`null` represents following system / per-app locale).
     */
    val platformLocaleTag: String?
        get() = when (this) {
            EN -> "en-US"
            ZH -> "zh-CN"
            SYSTEM -> null
        }

    companion object {
        fun fromStorageKey(key: String?): AppLanguage =
            entries.firstOrNull { it.storageKey == key } ?: SYSTEM
    }
}

/**
 * ContextWrapper backed by a fresh [Context.createConfigurationContext] so [getResources] and
 * [getAssets] always resolve the requested locale (avoiding Xiaomi/HyperOS stale-resource bugs
 * with [android.view.ContextThemeWrapper.applyOverrideConfiguration]) while preserving the
 * Activity baseContext chain (`findActivity()`, `startActivity()`, `getSystemService()`, `getTheme()`).
 */
internal class LocalizedActivityContextWrapper(
    base: Context,
    private val configContext: Context
) : ContextWrapper(base) {
    override fun getResources(): Resources = configContext.resources
    override fun getAssets(): AssetManager = configContext.assets
}

object AppLanguageStore {
    private const val PREFS_NAME = "agent_pocket_prefs"
    private const val KEY_APP_LANGUAGE = "app_language"
    private const val KEY_API33_LOCALE_MIGRATED = "app_language_api33_migrated"

    private data class CachedLocalizedConfig(
        val language: AppLanguage,
        val effectiveLocaleTags: String,
        val baseConfigSignature: Int,
        val configContext: Context
    )

    private val _languageFlow = MutableStateFlow(AppLanguage.SYSTEM)
    val languageFlow: StateFlow<AppLanguage> = _languageFlow.asStateFlow()

    @Volatile
    private var cachedAppLocalized: CachedLocalizedConfig? = null

    @Volatile
    private var lastAppliedDefaultLocaleTag: String? = null

    private fun readStoredLanguage(context: Context): AppLanguage {
        val raw = runCatching {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_APP_LANGUAGE, AppLanguage.SYSTEM.storageKey)
        }.getOrNull()
        return AppLanguage.fromStorageKey(raw)
    }

    private fun isLegacyApi33Migrated(context: Context): Boolean = runCatching {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_API33_LOCALE_MIGRATED, false)
    }.getOrDefault(false)

    private fun markLegacyApi33Migrated(context: Context) {
        runCatching {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_API33_LOCALE_MIGRATED, true)
                .commit()
        }
    }

    internal fun mapLocaleTagToAppLanguage(tag: String?): AppLanguage? {
        val normalized = tag?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (normalized.isEmpty()) return null
        return when {
            normalized == "zh" || normalized.startsWith("zh-") || normalized.startsWith("zh_") -> AppLanguage.ZH
            normalized == "en" || normalized.startsWith("en-") || normalized.startsWith("en_") -> AppLanguage.EN
            else -> AppLanguage.SYSTEM
        }
    }

    /**
     * Pure deterministic single-source-of-truth resolver (JVM-testable):
     * - On API 33+, Android [LocaleManager.applicationLocales] is authoritative once legacy
     *   SharedPreferences migration has completed, so changing language in Android System
     *   Per-App Language settings is never overwritten back by an old stored preference.
     * - On API < 33, the stored in-app preference is authoritative.
     */
    internal fun resolveAuthoritativeLanguage(
        isApi33Plus: Boolean,
        perAppLocaleTags: List<String>,
        storedLanguage: AppLanguage,
        legacyMigrated: Boolean
    ): AppLanguage {
        if (!isApi33Plus) return storedLanguage
        val cleanedPerApp = perAppLocaleTags.map { it.trim() }.filter { it.isNotEmpty() }
        if (cleanedPerApp.isNotEmpty()) {
            return mapLocaleTagToAppLanguage(cleanedPerApp.first()) ?: AppLanguage.SYSTEM
        }
        if (!legacyMigrated && storedLanguage != AppLanguage.SYSTEM) {
            return storedLanguage
        }
        return AppLanguage.SYSTEM
    }

    private fun readPerAppLocaleTagList(context: Context?): List<String> {
        val list = readPerAppLocaleList(context) ?: return emptyList()
        return buildList(list.size()) {
            for (i in 0 until list.size()) {
                val tag = list.get(i)?.toLanguageTag()?.trim().orEmpty()
                if (tag.isNotEmpty()) add(tag)
            }
        }
    }

    /**
     * Read-only authoritative language lookup. Does not mutate [Locale.setDefault] or platform state.
     */
    fun load(context: Context): AppLanguage {
        val stored = readStoredLanguage(context)
        val isApi33Plus = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
        if (!isApi33Plus) return stored
        return resolveAuthoritativeLanguage(
            isApi33Plus = true,
            perAppLocaleTags = readPerAppLocaleTagList(context),
            storedLanguage = stored,
            legacyMigrated = isLegacyApi33Migrated(context)
        )
    }

    fun save(context: Context, language: AppLanguage) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_APP_LANGUAGE, language.storageKey)
            .apply {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    putBoolean(KEY_API33_LOCALE_MIGRATED, true)
                }
            }
            .commit()
    }

    /**
     * One-time initialization and platform reconciliation called on startup/attachBaseContext.
     * Migrates any legacy API < 33 preference once to Android 13+ [LocaleManager.applicationLocales]
     * only when platform per-app locales are still empty, then treats platform locales as authoritative.
     */
    fun initialize(context: Context): AppLanguage {
        val isApi33Plus = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
        val stored = readStoredLanguage(context)
        if (isApi33Plus && !isLegacyApi33Migrated(context)) {
            val perAppTags = readPerAppLocaleTagList(context)
            if (perAppTags.isEmpty() && stored != AppLanguage.SYSTEM) {
                syncPlatformApplicationLocales(context, stored)
            }
            markLegacyApi33Migrated(context)
        }
        return refreshFromPlatform(context)
    }

    /**
     * Reconciles the shared observable [languageFlow] and process default [Locale] with the
     * authoritative source (Android 13+ [LocaleManager.applicationLocales] or pre-33 prefs).
     * Called explicitly on init, ON_RESUME, and onConfigurationChanged — never in read-only getters.
     */
    fun refreshFromPlatform(context: Context): AppLanguage {
        val authoritative = load(context)
        if (_languageFlow.value != authoritative) {
            _languageFlow.value = authoritative
        }
        val targetLocales = resolveTargetLocaleList(context, authoritative)
        val primary = if (!targetLocales.isEmpty) targetLocales.get(0) else resolveSystemLocale(context)
        val tag = primary.toLanguageTag()
        if (lastAppliedDefaultLocaleTag != tag) {
            Locale.setDefault(primary)
            lastAppliedDefaultLocaleTag = tag
            cachedAppLocalized = null
        }
        return authoritative
    }

    /**
     * Explicit user language selection transition. Updates storage, platform LocaleManager,
     * shared [languageFlow] (synchronizing every open Activity/window), and process default Locale.
     */
    fun selectLanguage(context: Context, language: AppLanguage) {
        save(context, language)
        syncPlatformApplicationLocales(context, language)
        cachedAppLocalized = null
        _languageFlow.value = language
        val target = applyDefaultLocale(language, resolveSystemLocale(context))
        lastAppliedDefaultLocaleTag = target.toLanguageTag()
    }

    /**
     * Reads Android 13+ Per-App Language (`LocaleManager.applicationLocales`) if configured and non-empty.
     */
    fun readPerAppLocaleList(context: Context?): LocaleList? {
        if (context == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
        return runCatching {
            context.getSystemService(LocaleManager::class.java)
                ?.applicationLocales
                ?.takeIf { !it.isEmpty }
        }.getOrNull()
    }

    /**
     * Syncs the user's explicit in-app language selection with Android 13+ [LocaleManager.applicationLocales].
     * Checks equality first to avoid redundant configuration churn.
     */
    fun syncPlatformApplicationLocales(context: Context, language: AppLanguage) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        runCatching {
            val localeManager = context.getSystemService(LocaleManager::class.java) ?: return
            val desired = when (language) {
                AppLanguage.EN -> LocaleList.forLanguageTags("en-US")
                AppLanguage.ZH -> LocaleList.forLanguageTags("zh-CN")
                AppLanguage.SYSTEM -> LocaleList.getEmptyLocaleList()
            }
            if (localeManager.applicationLocales != desired) {
                localeManager.applicationLocales = desired
            }
        }
    }

    /**
     * Pure deterministic locale tag resolver (JVM-testable without Android framework):
     * - Explicit EN / ZH always wins with its canonical tag.
     * - [AppLanguage.SYSTEM] prefers non-empty Android 13+ Per-App Language tags before
     *   falling back to global OS `Resources.getSystem()` tags and finally [fallbackTag].
     */
    internal fun resolveEffectiveLocaleTags(
        language: AppLanguage,
        perAppLocaleTags: List<String>,
        systemLocaleTags: List<String>,
        fallbackTag: String = Locale.getDefault().toLanguageTag()
    ): List<String> {
        val explicit = language.platformLocaleTag ?: language.languageTag
        if (!explicit.isNullOrBlank()) return listOf(explicit)
        val cleanedPerApp = perAppLocaleTags.map { it.trim() }.filter { it.isNotEmpty() }
        if (cleanedPerApp.isNotEmpty()) return cleanedPerApp
        val cleanedSystem = systemLocaleTags.map { it.trim() }.filter { it.isNotEmpty() }
        if (cleanedSystem.isNotEmpty()) return cleanedSystem
        return listOf(fallbackTag.trim().ifEmpty { "en-US" })
    }

    fun resolveSystemLocale(fallback: Locale = Locale.getDefault()): Locale {
        val systemLocale = runCatching {
            val locales = Resources.getSystem()?.configuration?.locales
            if (locales != null && !locales.isEmpty) locales.get(0) else null
        }.getOrNull()
        return systemLocale ?: fallback
    }

    fun resolveSystemLocale(context: Context?, fallback: Locale = Locale.getDefault()): Locale {
        val perAppPrimary = readPerAppLocaleList(context)?.takeIf { !it.isEmpty }?.get(0)
        if (perAppPrimary != null) return perAppPrimary
        return resolveSystemLocale(fallback)
    }

    fun resolveTargetLocale(
        language: AppLanguage,
        systemLocale: Locale = resolveSystemLocale()
    ): Locale {
        val tag = language.platformLocaleTag ?: language.languageTag ?: return systemLocale
        return Locale.forLanguageTag(tag)
    }

    fun applyDefaultLocale(
        language: AppLanguage,
        systemLocale: Locale = resolveSystemLocale()
    ): Locale {
        val target = resolveTargetLocale(language, systemLocale)
        Locale.setDefault(target)
        return target
    }

    /**
     * Read-only target [LocaleList] resolver — never mutates [Locale.setDefault].
     */
    private fun resolveTargetLocaleList(base: Context?, language: AppLanguage): LocaleList {
        val explicitTag = language.platformLocaleTag ?: language.languageTag
        if (explicitTag != null) {
            return LocaleList(Locale.forLanguageTag(explicitTag))
        }
        val perAppLocales = readPerAppLocaleList(base)
        if (perAppLocales != null && !perAppLocales.isEmpty) {
            return perAppLocales
        }
        val systemLocales = runCatching {
            Resources.getSystem()?.configuration?.locales?.takeIf { !it.isEmpty }
        }.getOrNull()
        return systemLocales ?: LocaleList(resolveSystemLocale())
    }

    /**
     * Builds a locale/layoutDirection-only delta [Configuration] so [Context.createConfigurationContext]
     * inherits display metrics, night mode, fontScale, and window theme from its base context.
     */
    private fun buildLocaleDeltaConfig(primary: Locale, locales: LocaleList): Configuration =
        Configuration().apply {
            setLocale(primary)
            setLocales(locales)
        }

    private fun baseConfigSignature(context: Context): Int = runCatching {
        val cfg = context.resources.configuration
        var sig = cfg.uiMode
        sig = 31 * sig + java.lang.Float.floatToIntBits(cfg.fontScale)
        sig = 31 * sig + cfg.densityDpi
        sig
    }.getOrDefault(0)

    /**
     * Returns a cached [Context] created from [Context.getApplicationContext] keyed by
     * `(AppLanguage, effectiveLocaleTags, baseConfigSignature)`. Never retains an [Activity] reference.
     */
    private fun getCachedAppLocalizedContext(context: Context, language: AppLanguage): Context {
        val appCtx = context.applicationContext ?: context
        val targetLocales = resolveTargetLocaleList(appCtx, language)
        val localeTags = targetLocales.toLanguageTags()
        val sig = baseConfigSignature(appCtx)
        val cached = cachedAppLocalized
        if (cached != null &&
            cached.language == language &&
            cached.effectiveLocaleTags == localeTags &&
            cached.baseConfigSignature == sig
        ) {
            return cached.configContext
        }
        val primary = if (!targetLocales.isEmpty) targetLocales.get(0) else resolveSystemLocale(appCtx)
        val overrideConfig = buildLocaleDeltaConfig(primary, targetLocales)
        val configContext = appCtx.createConfigurationContext(overrideConfig)
        cachedAppLocalized = CachedLocalizedConfig(
            language = language,
            effectiveLocaleTags = localeTags,
            baseConfigSignature = sig,
            configContext = configContext
        )
        return configContext
    }

    /**
     * Used during Activity.attachBaseContext so cold starts boot directly into the authoritative
     * locale (Android 13+ Per-App Language after one-time migration, or pre-33 stored pref).
     */
    fun wrapAttachBaseContext(base: Context): Context {
        val language = initialize(base)
        val explicitTag = language.platformLocaleTag ?: language.languageTag
        val perAppLocales = if (explicitTag == null) readPerAppLocaleList(base) else null
        if (explicitTag == null && (perAppLocales == null || perAppLocales.isEmpty)) {
            return base
        }
        val targetLocales = resolveTargetLocaleList(base, language)
        val primary = if (!targetLocales.isEmpty) targetLocales.get(0) else resolveSystemLocale(base)
        val overrideConfig = buildLocaleDeltaConfig(primary, targetLocales)
        return base.createConfigurationContext(overrideConfig)
    }

    /**
     * Read-only localized Context helper for controllers / non-Composable code.
     * Reuses the applicationContext-backed cache for non-Activity contexts to avoid per-call allocations.
     */
    fun wrapContext(base: Context): Context {
        val language = load(base)
        return if (base is Activity) {
            createLocalizedContext(base, language)
        } else {
            getCachedAppLocalizedContext(base, language)
        }
    }

    /**
     * Creates a runtime localized Context wrapper for in-place Compose locale switching
     * without Activity.recreate(). Uses [Context.createConfigurationContext] with a locale-only
     * delta [Configuration] so Xiaomi/HyperOS never serves stale cached resources, while keeping
     * [base] as ContextWrapper.baseContext so Activity unwrapping (findActivity), startActivity,
     * getSystemService, and getTheme stay intact.
     */
    fun createLocalizedContext(base: Context, language: AppLanguage): Context {
        val targetLocales = resolveTargetLocaleList(base, language)
        val primary = if (!targetLocales.isEmpty) targetLocales.get(0) else resolveSystemLocale(base)
        val overrideConfig = buildLocaleDeltaConfig(primary, targetLocales)
        val configContext = base.createConfigurationContext(overrideConfig)
        return LocalizedActivityContextWrapper(base, configContext)
    }

    fun wrapContext(base: Context, language: AppLanguage): Context =
        if (base is Activity) createLocalizedContext(base, language)
        else getCachedAppLocalizedContext(base, language)

    fun localizedString(context: Context, @androidx.annotation.StringRes resId: Int, vararg args: Any): String {
        val localized = runCatching {
            getCachedAppLocalizedContext(context, load(context))
        }.getOrDefault(context)
        return if (args.isEmpty()) localized.getString(resId) else localized.getString(resId, *args)
    }

    internal fun clearCacheForTest() {
        cachedAppLocalized = null
        lastAppliedDefaultLocaleTag = null
    }
}

internal tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext?.findActivity()
    else -> null
}

internal val LocalAppLanguageContext = compositionLocalOf<Context?> { null }

/**
 * Provides the active localized Context, Configuration, and Resources (Compose 1.8+/1.10+
 * stringResource() reads LocalResources.current). Also re-applies inherited localization inside
 * Dialog / Popup / DropdownMenu sub-windows whose own ProvideAndroidCompositionLocals would
 * otherwise reset back to the Activity's cold-start Resources.
 */
internal val LocalAppScaledDensity = compositionLocalOf<Density?> { null }

@Composable
internal fun ProvideAppLanguageLocals(
    localizedContext: Context? = LocalAppLanguageContext.current,
    content: @Composable () -> Unit
) {
    val appScaledDensity = LocalAppScaledDensity.current
    if (localizedContext == null) {
        if (appScaledDensity != null) {
            CompositionLocalProvider(LocalDensity provides appScaledDensity, content = content)
        } else {
            content()
        }
    } else {
        val localizedResources = localizedContext.resources
        val localizedConfiguration = localizedResources.configuration
        CompositionLocalProvider(
            LocalAppLanguageContext provides localizedContext,
            LocalContext provides localizedContext,
            LocalConfiguration provides localizedConfiguration,
            LocalResources provides localizedResources,
            LocalDensity provides (appScaledDensity ?: LocalDensity.current),
            content = content
        )
    }
}

/**
 * Skin-native modal dialog wrapper backed by [PocketSurface] (`UiSurfaceRole.MODAL`) that
 * propagates in-place AppLanguage CompositionLocals into every Dialog sub-window slot so
 * stringResource() and LocalContext.current stay synchronized across all skins.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LocalizedAlertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: @Composable (() -> Unit)? = null,
    icon: @Composable (() -> Unit)? = null,
    title: @Composable (() -> Unit)? = null,
    text: @Composable (() -> Unit)? = null,
    shape: Shape = LocalUiSkinTokens.current.shapes.dialog,
    containerColor: Color = Color.Unspecified,
    iconContentColor: Color = Color.Unspecified,
    titleContentColor: Color = Color.Unspecified,
    textContentColor: Color = Color.Unspecified,
    @Suppress("UNUSED_PARAMETER") tonalElevation: Dp = 0.dp,
    properties: DialogProperties = DialogProperties()
) {
    val uiTokens = LocalUiSkinTokens.current
    val resolvedIconColor = if (iconContentColor != Color.Unspecified) iconContentColor else uiTokens.colors.accent
    val resolvedTitleColor = if (titleContentColor != Color.Unspecified) titleContentColor else uiTokens.colors.inkPrimary
    val resolvedTextColor = if (textContentColor != Color.Unspecified) textContentColor else uiTokens.colors.inkPrimary
    val titleStyle = TextStyle(
        fontSize = 18.sp,
        lineHeight = 24.sp,
        fontFamily = uiTokens.typography.titleFont,
        fontWeight = FontWeight.SemiBold,
        color = resolvedTitleColor,
    )
    val bodyStyle = TextStyle(
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontFamily = uiTokens.typography.bodyFont,
        color = resolvedTextColor,
    )

    Dialog(
        onDismissRequest = onDismissRequest,
        properties = properties,
    ) {
        SyncDialogStatusBar()
        ProvideAppLanguageLocals {
            val dialogContent: @Composable () -> Unit = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 22.dp, vertical = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    if (icon != null) {
                        Box(
                            modifier = Modifier.fillMaxWidth(),
                            contentAlignment = Alignment.Center,
                        ) {
                            CompositionLocalProvider(LocalContentColor provides resolvedIconColor) {
                                icon()
                            }
                        }
                    }
                    if (title != null) {
                        CompositionLocalProvider(
                            LocalContentColor provides resolvedTitleColor,
                            LocalTextStyle provides titleStyle,
                        ) {
                            Box(modifier = Modifier.fillMaxWidth()) {
                                title()
                            }
                        }
                    }
                    if (text != null) {
                        CompositionLocalProvider(
                            LocalContentColor provides resolvedTextColor,
                            LocalTextStyle provides bodyStyle,
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f, fill = false),
                            ) {
                                text()
                            }
                        }
                    }
                    Box(
                        modifier = Modifier.fillMaxWidth(),
                        contentAlignment = Alignment.CenterEnd,
                    ) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            dismissButton?.invoke()
                            confirmButton()
                        }
                    }
                }
            }
            if (containerColor == Color.Transparent) {
                Box(
                    modifier = modifier.widthIn(min = 280.dp, max = 560.dp),
                ) {
                    CompositionLocalProvider(LocalContentColor provides resolvedTextColor) {
                        dialogContent()
                    }
                }
            } else {
                PocketSurface(
                    role = UiSurfaceRole.MODAL,
                    shape = shape,
                    contentColor = resolvedTextColor,
                    modifier = modifier.widthIn(min = 280.dp, max = 560.dp),
                ) {
                    dialogContent()
                }
            }
        }
    }
}
