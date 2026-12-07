package com.lumi.agentpocket

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CachePersistenceTest {
    @get:Rule val files = TemporaryFolder(File("build"))

    @Test
    fun richMediaIndexAndBytesMoveTogetherAndSurviveCacheDirectoryRemoval() {
        val cacheDir = files.newFolder("old-cache")
        val noBackup = files.newFolder("no-backup")
        val legacy = File(cacheDir, "rich_media_v1").apply { mkdir() }
        val preview = File(legacy, "thumb/preview.bin").apply {
            parentFile!!.mkdir()
            writeText("preview")
        }
        File(legacy, "index.json").writeText("index")

        val persistent = persistentRichMediaRoot(noBackup, cacheDir)

        assertEquals(File(noBackup, "rich_media_v1"), persistent)
        assertFalse(preview.exists())
        cacheDir.deleteRecursively()
        assertEquals("preview", File(persistentRichMediaRoot(noBackup, cacheDir), "thumb/preview.bin").readText())
        assertEquals("index", File(persistent, "index.json").readText())
    }

    @Test
    fun existingPersistentCacheIsNeverOverwrittenByLegacyData() {
        val cacheDir = files.newFolder("old-cache")
        val noBackup = files.newFolder("no-backup")
        val legacy = File(cacheDir, "rich_media_v1").apply { mkdir() }
        val target = File(noBackup, "rich_media_v1").apply { mkdir() }
        File(legacy, "index.json").writeText("legacy")
        File(target, "index.json").writeText("current")

        assertEquals(target, persistentRichMediaRoot(noBackup, cacheDir))
        assertEquals("current", File(target, "index.json").readText())
        assertEquals("legacy", File(legacy, "index.json").readText())
    }

    @Test
    fun cachesClearOnlyAfterDifferentGatewayIdentityIsConfirmed() {
        for (transport in listOf("lan", "direct_mtls", "relay")) {
            val scope = WorkbenchDirectoryController.buildConnectionScopeId(gatewayId = "same-gateway", lastGoodChannel = transport)
            assertEquals("gw:same-gateway", scope)
            assertFalse(shouldClearCachesForGatewayChange("same-gateway", "same-gateway"))
        }
        assertFalse(shouldClearCachesForGatewayChange("same-gateway", ""))
        assertFalse(shouldClearCachesForGatewayChange("", "different-gateway"))
        assertTrue(shouldClearCachesForGatewayChange("same-gateway", "different-gateway"))
    }
}
