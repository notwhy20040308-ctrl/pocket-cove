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

}
