package com.lumi.agentpocket

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

class SettingsProjectionTest {
    @Test
    fun settingsScrollAndNavigationStayInTheSingleDrawer() {
        val base = File("src/main/kotlin/com/lumi/agentpocket")
        val activity = File(base, "MainActivity.kt").readText()
        val glass = File(base, "feature/workbench/PocketSettingsSheet.kt").readText()
        val paper = File(base, "core/theme/sheet/PaperSettingsPage.kt").readText()
        val drawer = activity.substringAfter("if (showSettings) {\n                val settingsScroll")
        org.junit.Assert.assertTrue(drawer.contains(" = rememberScrollState()"))
        org.junit.Assert.assertTrue(drawer.contains("settingsDestination = settingsDestination"))
        org.junit.Assert.assertTrue(drawer.contains("scrollState = settingsScroll"))
        org.junit.Assert.assertTrue(drawer.contains("embedded = true"))
        org.junit.Assert.assertFalse(activity.contains("settingsScroll.value"))
        org.junit.Assert.assertFalse(activity.contains("returnToSettings"))
        org.junit.Assert.assertTrue(glass.contains("AnimatedContent("))
        assertEquals(1, Regex("\\bDialog\\(").findAll(glass).count())
        for (settings in listOf(glass, paper)) {
            org.junit.Assert.assertTrue(settings.contains("verticalScroll(scrollState)"))
            org.junit.Assert.assertFalse(settings.contains("snapshotFlow { scrollState.value }"))
        }
    }

    @Test
    fun firstCardShowsLiveConnectionAndUpdateStatus() {
        val available = AppUpdater.ReleaseManifest(
            channel = "stable",
            packageName = "com.lumi.agentpocket",
            versionName = "2.0",
            versionCode = 200,
            bytes = 42,
            sha256 = "",
            signerSha256 = "",
            publishedAt = "",
            downloadPath = ""
        )
        val update = AppUpdater.AppUpdateUiState(currentVersionName = "1.9", availableRelease = available)
        val online = settings(appUpdate = update)
        val cached = settings(
            appUpdate = update,
            connMeta = ConnectionProjection(online = true, stale = true, via = "relay")
        )

        assertEquals(ReleaseChannel.REL, online.releaseChannel)
        assertEquals("", online.mainlineAppearanceNotice)
        assertEquals("有新版 v2.0", online.versionStatus)
        assertEquals("缓存新版 v2.0", cached.versionStatus)
        assertEquals("局域网 · 在线", online.connectionStatus)
        assertEquals("云中继 · 离线缓存", cached.connectionStatus)
        assertEquals("正在检查", settings(appUpdate = update.copy(checking = true)).versionStatus)
        val installed = update.copy(availableRelease = null)
        assertEquals("v1.9", settings(appUpdate = installed).versionStatus)
        assertEquals("检查失败", settings(appUpdate = installed.copy(errorMessage = "超时")).versionStatus)
        assertEquals("320 ms", settings(rttMs = 320).linkStatus)
        assertEquals("", settings().linkStatus)
    }

    @Test
    fun cachedAppearanceKeepsItsRevisionInTheUpdateRow() {
        val cachedConfig = UiRemoteConfig(revision = 12, uiVersion = "mist")
        val cached = settings(
            connMeta = ConnectionProjection(online = false, stale = true, via = "relay"),
            uiConfig = cachedConfig,
            uiRelease = UiReleaseUiState(),
            devChannelNotice = "dev 频道等待同步",
            appUpdate = AppUpdater.AppUpdateUiState(currentVersionName = "1.9")
        )
        assertEquals("v1.9 · 热配 r12", cached.versionStatus)
        assertEquals("正在使用缓存界面", cached.mainlineAppearanceNotice)
        assertEquals("跟随主线", cached.mainlineAppearanceMode)
    }

    @Test
    fun appearanceUsesMainlineWordingAndPreservesPinnedState() {
        val config = UiRemoteConfig(revision = 13, uiVersion = "paper")
        assertEquals("等待主线同步", settings(devChannelNotice = "dev 频道等待同步").mainlineAppearanceNotice)
        assertEquals("", settings().mainlineAppearanceNotice)
        val pinned = settings(
            uiConfig = config,
            uiRelease = UiReleaseUiState(activeConfig = config, selectionMode = UiSelectionMode.PINNED_SNAPSHOT)
        )
        assertEquals("已固定旧版", pinned.mainlineAppearanceMode)
    }

    @Test
    fun edgeHandleSideProjectionReflectsLeftAndRightState() {
        assertEquals(false, settings().edgeHandleLeft)
        assertEquals(true, settings(edgeHandleLeft = true).edgeHandleLeft)
        assertEquals(true, AgentPocketUiState(edgeHandleLeft = true).settingsProjection().edgeHandleLeft)
        assertEquals(false, AgentPocketUiState(edgeHandleLeft = false).settingsProjection().edgeHandleLeft)
    }

    private fun settings(
        appUpdate: AppUpdater.AppUpdateUiState = AppUpdater.AppUpdateUiState(),
        connMeta: ConnectionProjection = ConnectionProjection(online = true, stale = false, via = "lan"),
        uiConfig: UiRemoteConfig = UiRemoteConfig(),
        uiRelease: UiReleaseUiState = UiReleaseUiState(activeConfig = uiConfig),
        devChannelNotice: String = "",
        rttMs: Long = 0L,
        edgeHandleLeft: Boolean = false
    ) = SettingsProjection(
        appUpdate = appUpdate,
        connMeta = connMeta,
        demoTools = false,
        developerArchitecture = false,
        fixtureScenario = WorkbenchModels.FixtureScenario.LIVE,
        nightMode = false,
        paperJournal = false,
        rttMs = rttMs,
        streamPacePreset = StreamingRenderPacer.PacePreset.BALANCED,
        themePalette = "mint",
        uiConfig = uiConfig,
        uiRelease = uiRelease,
        devChannelNotice = devChannelNotice,
        edgeHandleLeft = edgeHandleLeft
    )
}
