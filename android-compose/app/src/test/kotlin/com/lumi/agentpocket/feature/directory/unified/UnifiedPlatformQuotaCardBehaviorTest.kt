package com.lumi.agentpocket

import com.lumi.agentpocket.ui.contract.tokens.FallbackUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.QuotaLayoutMode
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Pure behavioral tests for the single-owner [UnifiedPlatformQuotaCard] row layout & skin routing
 * shared by Phone ([UnifiedHomeScreen]) and Pad ([PadHomeDashboard]).
 */
class UnifiedPlatformQuotaCardBehaviorTest {

    private fun singlePoolAccount(platform: String): WorkbenchModels.AccountQuotaOverview =
        WorkbenchModels.parseAccountQuotaMap(
            mapOf(
                "accountRef" to "$platform:main",
                "platform" to platform,
                "status" to "available",
                "quotaPools" to listOf(
                    mapOf(
                        "id" to "main",
                        "name" to platform,
                        "windows" to listOf(
                            mapOf("durationSeconds" to 18000L, "usedPercent" to 20.0),
                            mapOf("durationSeconds" to 604800L, "usedPercent" to 40.0),
                        ),
                    ),
                ),
            ),
        )

    private fun multiPoolAccount(platform: String): WorkbenchModels.AccountQuotaOverview =
        WorkbenchModels.parseAccountQuotaMap(
            mapOf(
                "accountRef" to "$platform:multi",
                "platform" to platform,
                "status" to "available",
                "quotaPools" to listOf(
                    mapOf(
                        "id" to "gemini",
                        "name" to "Gemini",
                        "windows" to listOf(
                            mapOf("durationSeconds" to 18000L, "usedPercent" to 10.0),
                            mapOf("durationSeconds" to 604800L, "usedPercent" to 30.0),
                        ),
                    ),
                    mapOf(
                        "id" to "claude",
                        "name" to "Claude & GPT",
                        "windows" to listOf(
                            mapOf("durationSeconds" to 18000L, "usedPercent" to 5.0),
                            mapOf("durationSeconds" to 604800L, "usedPercent" to 15.0),
                        ),
                    ),
                ),
            ),
        )

    @Test
    fun resolveUnifiedPlatformQuotaModelProducesIdenticalRowsForPhoneAndPadInputs() {
        val accountsByPlatform = mapOf(
            "codex" to listOf(singlePoolAccount("codex")),
            "antigravity" to listOf(multiPoolAccount("antigravity")),
            "lumi" to emptyList(),
            "aistudio" to emptyList(),
        )
        val phonePlatforms = listOf("codex", "antigravity", "lumi", "aistudio")
        val padPlatforms = PAD_HOME_PLATFORMS

        val phoneModel = resolveUnifiedPlatformQuotaModel(phonePlatforms, accountsByPlatform)
        val padModel = resolveUnifiedPlatformQuotaModel(padPlatforms, accountsByPlatform)

        assertEquals(phoneModel, padModel)
        assertEquals(
            listOf(
                PlatformBentoRow.PairRow("codex", "lumi"),
                PlatformBentoRow.Wide("antigravity"),
                PlatformBentoRow.PairRow("aistudio", null),
            ),
            phoneModel.rows,
        )
    }

    @Test
    fun resolveUnifiedPlatformQuotaModelDeduplicatesPlatformsPreservingOrder() {
        val accountsByPlatform = mapOf(
            "antigravity" to listOf(multiPoolAccount("antigravity")),
            "codex" to listOf(singlePoolAccount("codex")),
        )
        val model = resolveUnifiedPlatformQuotaModel(
            visiblePlatforms = listOf("codex", "antigravity", "codex", "lumi", "antigravity"),
            accountsByPlatform = accountsByPlatform,
        )
        assertEquals(listOf("codex", "antigravity", "lumi"), model.visiblePlatforms)
        assertEquals(
            listOf(
                PlatformBentoRow.PairRow("codex", "lumi"),
                PlatformBentoRow.Wide("antigravity"),
            ),
            model.rows,
        )
    }

    @Test
    fun resolveUnifiedQuotaLayoutModeFollowsActiveSkinTokensAndFallsBackCleanly() {
        val glassPocket = resolveGlassSkinTokens(night = false, palette = "mint")
        val paperPocket = resolvePaperSkinTokens(night = false, palette = "mint")

        assertEquals(
            QuotaLayoutMode.BENTO_RINGS,
            resolveUnifiedQuotaLayoutMode(glassPocket, glassPocket.toUiSkinTokens()),
        )
        assertEquals(
            QuotaLayoutMode.EDITORIAL_LEDGER,
            resolveUnifiedQuotaLayoutMode(paperPocket, paperPocket.toUiSkinTokens()),
        )
        // When LocalUiSkinTokens is still the default fallback, pocket skin tokens still govern layout mode
        assertEquals(
            QuotaLayoutMode.EDITORIAL_LEDGER,
            resolveUnifiedQuotaLayoutMode(paperPocket, FallbackUiSkinTokens),
        )
        assertEquals(
            QuotaLayoutMode.BENTO_RINGS,
            resolveUnifiedQuotaLayoutMode(glassPocket, FallbackUiSkinTokens),
        )
    }

    @Test
    fun unifiedSkinTokensDrivePaperEditorialLedgerAndGlassBentoWithoutDuplicatedScreens() {
        val glassDay = GlassSurfaceProvider.resolveTokens(night = false, palette = "mint")
        val paperDay = PaperSurfaceProvider.resolveTokens(night = false, palette = "mint")
        val paperNight = PaperSurfaceProvider.resolveTokens(night = true, palette = "mint")

        org.junit.Assert.assertTrue(glassDay.floatingChrome)
        org.junit.Assert.assertFalse(glassDay.showEditorialDoubleRules)
        org.junit.Assert.assertFalse(paperDay.floatingChrome)
        org.junit.Assert.assertTrue(paperDay.showEditorialDoubleRules)
        org.junit.Assert.assertNotEquals(paperDay.platformAccent("codex"), paperDay.platformAccent("lumi"))
        org.junit.Assert.assertNotEquals(paperDay.inkPrimary, paperNight.inkPrimary)

        val normalPolicy = resolvePocketRenderPolicy(
            tier = RenderPerformanceTier.BALANCED,
            supportsLiveBackdrop = true,
            sdkInt = 34,
        )
        val saverPolicy = resolvePocketRenderPolicy(
            tier = RenderPerformanceTier.BATTERY_SAVER,
            supportsLiveBackdrop = false,
            sdkInt = 34,
        )
        assertEquals(1_000L, resolveHomeElapsedTickerIntervalMs(normalPolicy))
        assertEquals(15_000L, resolveHomeElapsedTickerIntervalMs(saverPolicy))
    }
}
