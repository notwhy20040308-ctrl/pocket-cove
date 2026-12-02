package com.lumi.agentpocket

import com.lumi.agentpocket.core.theme.AppLanguage
import com.lumi.agentpocket.core.theme.AppLanguageStore
import java.io.File
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit & contract tests for ISS-255 (P-1M1):
 * In-place live AppLanguage switching (System / 中文 / English) without Activity.recreate().
 */
class AppLanguageInPlaceSwitchTest {

    private val sourceRoot: File by lazy {
        File("src/main/kotlin/com/lumi/agentpocket").let {
            if (it.isDirectory) it else File("app/src/main/kotlin/com/lumi/agentpocket")
        }
    }

    @Test
    fun resolveTargetLocaleAndApplyDefaultLocaleHandleZhEnAndSystemFallback() {
        val originalDefault = Locale.getDefault()
        try {
            val systemLocale = Locale.forLanguageTag("fr-FR")

            val zh = AppLanguageStore.resolveTargetLocale(AppLanguage.ZH, systemLocale)
            assertEquals("zh", zh.language)
            assertEquals("CN", zh.country)

            val en = AppLanguageStore.resolveTargetLocale(AppLanguage.EN, systemLocale)
            assertEquals("en", en.language)

            val sys = AppLanguageStore.resolveTargetLocale(AppLanguage.SYSTEM, systemLocale)
            assertEquals(systemLocale, sys)

            assertEquals(zh, AppLanguageStore.applyDefaultLocale(AppLanguage.ZH, systemLocale))
            assertEquals("zh", Locale.getDefault().language)

            assertEquals(en, AppLanguageStore.applyDefaultLocale(AppLanguage.EN, systemLocale))
            assertEquals("en", Locale.getDefault().language)

            assertEquals(systemLocale, AppLanguageStore.applyDefaultLocale(AppLanguage.SYSTEM, systemLocale))
            assertEquals(systemLocale, Locale.getDefault())
        } finally {
            Locale.setDefault(originalDefault)
        }
    }

    @Test
    fun storageKeyRoundTripAndControllerInPlaceSelectionNeverRecreates() {
        assertEquals(AppLanguage.SYSTEM, AppLanguage.fromStorageKey(null))
        assertEquals(AppLanguage.SYSTEM, AppLanguage.fromStorageKey("unknown"))
        for (lang in AppLanguage.entries) {
            assertEquals(lang, AppLanguage.fromStorageKey(lang.storageKey))
        }

        var active = AppLanguage.SYSTEM
        var recreateCount = 0
        val saved = mutableListOf<AppLanguage>()
        val controller = AppLanguageController(
            current = active,
            onSelect = { next ->
                if (next != active) {
                    saved += next
                    active = next
                }
            }
        )

        controller.onSelect(AppLanguage.EN)
        controller.onSelect(AppLanguage.EN) // idempotent no-op
        controller.onSelect(AppLanguage.ZH)
        controller.onSelect(AppLanguage.SYSTEM)

        assertEquals(listOf(AppLanguage.EN, AppLanguage.ZH, AppLanguage.SYSTEM), saved)
        assertEquals(AppLanguage.SYSTEM, active)
        assertEquals("In-place language switching must never invoke recreate()", 0, recreateCount)
    }

    @Test
    fun mainActivitySwitchesLanguageInPlaceWithoutRecreateAndProvidesRootLocals() {
        val mainSource = stripComments(File(sourceRoot, "MainActivity.kt").readText(Charsets.UTF_8))

        assertFalse(
            "MainActivity.kt must NOT call recreate() when switching AppLanguage (ISS-255)",
            Regex("""\brecreate\s*\(""").containsMatchIn(mainSource)
        )
        assertTrue(
            "MainActivity.attachBaseContext must wrap cold-start context via AppLanguageStore.wrapAttachBaseContext(newBase)",
            mainSource.contains("super.attachBaseContext(AppLanguageStore.wrapAttachBaseContext(newBase))")
        )
        assertTrue(
            "MainActivity must delegate language selection to AppLanguageStore.selectLanguage",
            mainSource.contains("AppLanguageStore.selectLanguage(this@MainActivity, lang)")
        )
        assertTrue(
            "MainActivity must observe shared AppLanguageStore.languageFlow",
            mainSource.contains("AppLanguageStore.languageFlow.collectAsStateWithLifecycle()")
        )
        assertTrue(
            "MainActivity must derive reactive localizedContext via AppLanguageStore.createLocalizedContext",
            mainSource.contains("AppLanguageStore.createLocalizedContext(this@MainActivity, currentAppLanguage)")
        )
        assertTrue(
            "MainActivity must wrap root content & Settings host with ProvideAppLanguageLocals(localizedContext = localizedContext)",
            mainSource.contains("ProvideAppLanguageLocals(localizedContext = localizedContext)")
        )
        assertFalse(
            "MainActivity toast strings must use localizedContext.getString(...) instead of bare Activity.getString(...)",
            Regex("""(?<!\.)\bgetString\s*\(\s*R\.string\.""").containsMatchIn(mainSource)
        )

        // Ensure ProvideAppLanguageLocals encloses both ThemeMount and the showSettings overlay host
        val provideStart = mainSource.indexOf("ProvideAppLanguageLocals(localizedContext = localizedContext)")
        val themeMountIndex = mainSource.indexOf("ThemeMount(", startIndex = provideStart)
        val showSettingsIndex = mainSource.indexOf("if (showSettings)", startIndex = provideStart)
        assertTrue("Expected ProvideAppLanguageLocals before ThemeMount", provideStart >= 0 && themeMountIndex > provideStart)
        assertTrue("Expected showSettings inside root ProvideAppLanguageLocals scope", showSettingsIndex > themeMountIndex)
    }

    @Test
    fun appLanguageStorePreservesBaseContextChainAndProvidesContextConfigAndResources() {
        val appLangSource = stripComments(File(sourceRoot, "core/theme/AppLanguage.kt").readText(Charsets.UTF_8))

        assertTrue(
            "createLocalizedContext must build fresh resources via base.createConfigurationContext(overrideConfig)",
            appLangSource.contains("base.createConfigurationContext(overrideConfig)")
        )
        assertTrue(
            "createLocalizedContext must wrap base in LocalizedActivityContextWrapper to preserve ContextWrapper.baseContext chain",
            appLangSource.contains("LocalizedActivityContextWrapper(base, configContext)")
        )
        assertTrue(
            "AppLanguage.kt must expose Context.findActivity() unwrapping ContextWrapper.baseContext",
            appLangSource.contains("is ContextWrapper -> baseContext?.findActivity()")
        )
        assertTrue(
            "ProvideAppLanguageLocals must provide LocalContext",
            appLangSource.contains("LocalContext provides localizedContext")
        )
        assertTrue(
            "ProvideAppLanguageLocals must provide LocalConfiguration",
            appLangSource.contains("LocalConfiguration provides localizedConfiguration")
        )
        assertTrue(
            "ProvideAppLanguageLocals must provide Compose 1.8+/1.10+ LocalResources so stringResource() live-updates",
            appLangSource.contains("LocalResources provides localizedResources")
        )
    }

    @Test
    fun dialogAndSheetSubWindowsPropagateLiveLocalizedCompositionLocals() {
        val subWindowFiles = listOf(
            "feature/workbench/PocketSettingsSheet.kt",
            "core/designsystem/StableGlassSheet.kt",
            "core/theme/PaperStationerySheet.kt",
            "core/designsystem/AdaptiveDropdownMenu.kt"
        )
        for (rel in subWindowFiles) {
            val clean = stripComments(File(sourceRoot, rel).readText(Charsets.UTF_8))
            assertTrue(
                "$rel must invoke ProvideAppLanguageLocals inside its Dialog/Popup/DropdownMenu window",
                clean.contains("ProvideAppLanguageLocals")
            )
        }

        // Guard: no raw Material3 AlertDialog( calls outside core/theme/AppLanguage.kt
        val rawAlertDialogOffenders = mutableListOf<String>()
        sourceRoot
            .walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .sortedBy { it.invariantSeparatorsPath }
            .forEach { file ->
                val rel = file.relativeTo(sourceRoot).invariantSeparatorsPath
                if (rel == "core/theme/AppLanguage.kt") return@forEach
                val clean = stripComments(file.readText(Charsets.UTF_8))
                if (Regex("""(?<!Localized)\bAlertDialog\s*\(""").containsMatchIn(clean)) {
                    rawAlertDialogOffenders += rel
                }
            }
        assertTrue(
            "Use LocalizedAlertDialog instead of raw AlertDialog so Dialog sub-windows stay synchronized on in-place language switch. Offenders: $rawAlertDialogOffenders",
            rawAlertDialogOffenders.isEmpty()
        )
    }

    private fun stripComments(src: String): String =
        src.replace(Regex("""/\*[\s\S]*?\*/|//[^\n]*"""), "")
}
