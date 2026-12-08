package com.lumi.agentpocket

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

class SettingsProjectionTest {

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
    fun edgeHandleSideProjectionReflectsLeftAndRightState() {
        assertEquals(false, settings().edgeHandleLeft)
        assertEquals(true, settings(edgeHandleLeft = true).edgeHandleLeft)
        assertEquals(true, AgentPocketUiState(edgeHandleLeft = true).settingsProjection().edgeHandleLeft)
        assertEquals(false, AgentPocketUiState(edgeHandleLeft = false).settingsProjection().edgeHandleLeft)
    }

    private fun settings(
        appUpdate: AppUpdater.AppUpdateUiState = AppUpdater.AppUpdateUiState(),
        connMeta: ConnectionProjection = ConnectionProjection(online = true, stale = false, via = "lan"),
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
        edgeHandleLeft = edgeHandleLeft
    )
}
