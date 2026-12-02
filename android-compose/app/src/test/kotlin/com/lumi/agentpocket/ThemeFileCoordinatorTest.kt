package com.lumi.agentpocket

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ThemeFileCoordinatorTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val rootA = "root-fingerprint-a"
    private val rootB = "root-fingerprint-b"

    private class MemoryKv : UiReleaseKeyValueStore {
        val map = linkedMapOf<String, String>()
        override fun getString(key: String, default: String): String = map[key] ?: default
        override fun putString(key: String, value: String) {
            map[key] = value
        }
    }

    private data class FakeThemeDoc(val id: String, val version: String, val rawText: String)

    private fun parseFakeTheme(bytes: ByteArray): FakeThemeDoc {
        val text = bytes.toString(Charsets.UTF_8)
        val obj = try {
            JSONObject(text)
        } catch (e: Exception) {
            throw IllegalArgumentException("invalid json", e)
        }
        if (obj.optInt("schemaVersion", -1) != 1) throw IllegalArgumentException("bad schemaVersion")
        val id = obj.optString("id", "")
        val version = obj.optString("version", "")
        if (id.isBlank() || version.isBlank()) throw IllegalArgumentException("missing id/version")
        return FakeThemeDoc(id, version, text)
    }

    private fun makeThemeBytes(id: String, version: String): Pair<ByteArray, UiThemeFileRef> {
        val bytes = JSONObject()
            .put("schemaVersion", 1)
            .put("id", id)
            .put("version", version)
            .put("label", "Theme $id")
            .put("pages", JSONObject().put("project.ideas", JSONObject()))
            .toString()
            .toByteArray(Charsets.UTF_8)
        val ref = UiThemeFileRef(
            schemaVersion = 1,
            sha256 = UiConfigStore.sha256Hex(bytes),
            bytes = bytes.size
        )
        return bytes to ref
    }

    @Test
    fun themeFilePathAndHostCapabilitiesFollowWireContract() {
        assertTrue("theme_file_v1" in UiConfigStore.HOST_CAPABILITIES)
        val sha = "a".repeat(64)
        assertEquals("/api/app/themes/$sha.json", ReleaseChannel.themeFilePath(sha, ReleaseChannel.REL))
        assertEquals("/api/app/themes/$sha.json?channel=dev", ReleaseChannel.themeFilePath(sha, ReleaseChannel.DEV))
    }

    @Test
    fun themeFilePointerStrictValidationDistinguishesAbsentValidAndInvalid() {
        assertEquals(UiThemeFileRef.ParseResult.Absent, UiThemeFileRef.parseField(null))
        assertEquals(UiThemeFileRef.ParseResult.Absent, UiThemeFileRef.parseField(JSONObject()))
        assertEquals(
            UiThemeFileRef.ParseResult.Absent,
            UiThemeFileRef.parseField(JSONObject().put("themeFile", JSONObject.NULL))
        )

        val validSha = "0123456789abcdef".repeat(4)
        val valid = UiThemeFileRef.parseField(
            JSONObject().put(
                "themeFile",
                JSONObject().put("schemaVersion", 1).put("sha256", validSha).put("bytes", 512)
            )
        )
        assertEquals(UiThemeFileRef.ParseResult.Valid(UiThemeFileRef(1, validSha, 512)), valid)

        assertTrue(
            UiThemeFileRef.parseField(
                JSONObject().put("themeFile", JSONObject().put("schemaVersion", 2).put("sha256", validSha).put("bytes", 512))
            ) is UiThemeFileRef.ParseResult.Invalid
        )
        assertTrue(
            UiThemeFileRef.parseField(
                JSONObject().put("themeFile", JSONObject().put("schemaVersion", 1).put("sha256", validSha.uppercase()).put("bytes", 512))
            ) is UiThemeFileRef.ParseResult.Invalid
        )
        assertTrue(
            UiThemeFileRef.parseField(
                JSONObject().put("themeFile", JSONObject().put("schemaVersion", 1).put("sha256", validSha).put("bytes", 65_537))
            ) is UiThemeFileRef.ParseResult.Invalid
        )
        assertTrue(
            UiThemeFileRef.parseField(
                JSONObject().put("themeFile", JSONObject().put("schemaVersion", 1).put("sha256", validSha).put("bytes", 0))
            ) is UiThemeFileRef.ParseResult.Invalid
        )
    }

    @Test
    fun lastGoodIsPromotedOnlyAfterFirstFrameDisplayAndIsolatedByTrustRoot() = runBlocking {
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val kv = MemoryKv()
            val cacheRoot = tempFolder.newFolder("cache_display_gate")
            val store = ThemeFileStore(cacheRoot, kv)

            val (bytesA, refA) = makeThemeBytes("theme-a", "1.0.0")
            val (bytesB, refB) = makeThemeBytes("theme-b", "1.0.1")
            val refMissing = UiThemeFileRef(1, "f".repeat(64), 123)

            val payloads = mapOf(
                ReleaseChannel.themeFilePath(refA.sha256, ReleaseChannel.DEV) to bytesA,
                ReleaseChannel.themeFilePath(refB.sha256, ReleaseChannel.DEV) to bytesB
            )

            val coord = ThemeFileCoordinator(
                store = store,
                scope = testScope,
                parser = ::parseFakeTheme,
                fetcher = { _, path, _, _ ->
                    val b = payloads[path] ?: throw RuntimeException("HTTP 404")
                    ThemeFetchResponse.Content("\"etag\"", b)
                },
                onDocumentChanged = {},
                ioDispatcher = Dispatchers.Unconfined,
                logger = {}
            )

            // 1. Download + parse A -> active for rendering, but NOT yet in lastGood until markDisplayed!
            coord.onUiConfigUpdated("gw-1", rootA, ReleaseChannel.DEV, UiRemoteConfig(revision = 2, uiVersion = "dev-a", themeFile = refA))
            coord.awaitCurrentFetchForTest()
            val docA = requireNotNull(coord.currentDocument)
            assertEquals("theme-a", docA.id)
            assertNull("un-displayed theme must not be persisted as lastGood", store.readLastGoodRef("gw-1", rootA, ReleaseChannel.DEV))

            // 2. First frame commits on project.ideas -> promotes A to lastGood
            assertTrue(coord.markDisplayed(docA))
            assertEquals(refA, store.readLastGoodRef("gw-1", rootA, ReleaseChannel.DEV))

            // 3. Hot reload A -> B, do NOT confirm B displayed yet
            coord.onUiConfigUpdated("gw-1", rootA, ReleaseChannel.DEV, UiRemoteConfig(revision = 3, uiVersion = "dev-b", themeFile = refB))
            coord.awaitCurrentFetchForTest()
            val docB = requireNotNull(coord.currentDocument)
            assertEquals("theme-b", docB.id)
            assertEquals("un-displayed B must not replace displayed A in lastGood", refA, store.readLastGoodRef("gw-1", rootA, ReleaseChannel.DEV))

            // Stale display callback for A after B is active must be rejected
            assertFalse(coord.markDisplayed(docA))
            assertEquals(refA, store.readLastGoodRef("gw-1", rootA, ReleaseChannel.DEV))

            // Cold boot offline with broken r4 before B was ever displayed -> recovers displayed A (not un-displayed B!)
            val coldBeforeDisplay = ThemeFileCoordinator(
                store = ThemeFileStore(cacheRoot, kv),
                scope = testScope,
                parser = ::parseFakeTheme,
                fetcher = { _, _, _, _ -> throw AssertionError("cold boot must stay offline") },
                onDocumentChanged = {},
                ioDispatcher = Dispatchers.Unconfined,
                logger = {}
            )
            assertEquals(
                "theme-a",
                coldBeforeDisplay.resolveInitial("gw-1", rootA, ReleaseChannel.DEV, UiRemoteConfig(revision = 4, uiVersion = "dev-404", themeFile = refMissing))?.id
            )

            // 4. Now confirm B displayed -> promotes B to lastGood
            assertTrue(coord.markDisplayed(docB))
            assertEquals(refB, store.readLastGoodRef("gw-1", rootA, ReleaseChannel.DEV))

            // 5. Rotating trust root (rootB) must NOT see rootA's cached files or lastGood
            val rotatedCoord = ThemeFileCoordinator(
                store = ThemeFileStore(cacheRoot, kv),
                scope = testScope,
                parser = ::parseFakeTheme,
                fetcher = { _, _, _, _ -> throw AssertionError("cold boot must stay offline") },
                onDocumentChanged = {},
                ioDispatcher = Dispatchers.Unconfined,
                logger = {}
            )
            assertNull(rotatedCoord.resolveInitial("gw-1", rootB, ReleaseChannel.DEV, UiRemoteConfig(revision = 3, uiVersion = "dev-b", themeFile = refB)))
            assertNull(rotatedCoord.resolveInitial("gw-1", rootB, ReleaseChannel.DEV, UiRemoteConfig(revision = 4, uiVersion = "dev-404", themeFile = refMissing)))
        } finally {
            testScope.cancel()
        }
    }

    @Test
    fun channelSwitchCancelsInFlightDevFetchAndIsolatesRelFromDev() = runBlocking {
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val kv = MemoryKv()
            val cacheRoot = tempFolder.newFolder("cache2")
            val store = ThemeFileStore(cacheRoot, kv)

            val (bytesDev, refDev) = makeThemeBytes("dev-theme", "1.0.0")
            val started = CompletableDeferred<Unit>()
            val gate = CompletableDeferred<ByteArray>()
            val emitted = mutableListOf<FakeThemeDoc?>()

            val coord = ThemeFileCoordinator(
                store = store,
                scope = testScope,
                parser = ::parseFakeTheme,
                fetcher = { _, _, _, _ ->
                    started.complete(Unit)
                    ThemeFetchResponse.Content("\"etag-dev\"", gate.await())
                },
                onDocumentChanged = { emitted.add(it) },
                ioDispatcher = Dispatchers.IO,
                logger = {}
            )

            coord.onUiConfigUpdated("gw-1", rootA, ReleaseChannel.DEV, UiRemoteConfig(revision = 2, uiVersion = "dev-1", themeFile = refDev))
            started.await()
            val relDoc = coord.onChannelSwitched("gw-1", rootA, ReleaseChannel.REL, UiRemoteConfig(revision = 2, uiVersion = "stable-2", themeFile = null), keepExistingUi = false)
            assertNull(relDoc)
            assertNull(coord.currentDocument)

            gate.complete(bytesDev)
            coord.awaitCurrentFetchForTest()
            assertNull(coord.currentDocument)
            assertNull(emitted.last())

            assertTrue(store.writeVerifiedBytesAtomic("gw-1", rootA, ReleaseChannel.DEV, refDev, bytesDev))
            val offlineCoord = ThemeFileCoordinator(
                store = store,
                scope = testScope,
                parser = ::parseFakeTheme,
                fetcher = { _, _, _, _ -> throw AssertionError("should hit disk cache offline") },
                onDocumentChanged = { emitted.add(it) },
                ioDispatcher = Dispatchers.Unconfined,
                logger = {}
            )
            val devRestored = offlineCoord.onChannelSwitched(
                "gw-1",
                rootA,
                ReleaseChannel.DEV,
                UiRemoteConfig(revision = 2, uiVersion = "dev-1", themeFile = refDev),
                keepExistingUi = false
            )
            assertEquals("dev-theme", devRestored?.id)
            assertTrue(offlineCoord.markDisplayed(requireNotNull(devRestored)))

            val backToRel = offlineCoord.onChannelSwitched(
                "gw-1",
                rootA,
                ReleaseChannel.REL,
                UiRemoteConfig(revision = 2, uiVersion = "stable-2", themeFile = null),
                keepExistingUi = false
            )
            assertNull(backToRel)
            assertNull(offlineCoord.currentDocument)
            // Late markDisplayed for dev doc after switching to rel must be ignored
            assertFalse(offlineCoord.markDisplayed(devRestored))
            assertNull(store.readLastGoodRef("gw-1", rootA, ReleaseChannel.REL))
        } finally {
            testScope.cancel()
        }
    }

    @Test
    fun shaMismatchAndDiskTamperingAreRejectedWithoutReplacingGoodTheme() = runBlocking {
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val kv = MemoryKv()
            val cacheRoot = tempFolder.newFolder("cache3")
            val store = ThemeFileStore(cacheRoot, kv)

            val (bytesA, refA) = makeThemeBytes("good-a", "1.0.0")
            val (bytesOther, _) = makeThemeBytes("other-x", "1.0.0")
            val tamperedRef = UiThemeFileRef(1, "b".repeat(64), bytesOther.size)

            val coord = ThemeFileCoordinator(
                store = store,
                scope = testScope,
                parser = ::parseFakeTheme,
                fetcher = { _, path, _, _ ->
                    if (path.contains(refA.sha256)) ThemeFetchResponse.Content("\"a\"", bytesA)
                    else ThemeFetchResponse.Content("\"tampered\"", bytesOther)
                },
                onDocumentChanged = {},
                ioDispatcher = Dispatchers.Unconfined,
                logger = {}
            )

            coord.onUiConfigUpdated("gw-1", rootA, ReleaseChannel.DEV, UiRemoteConfig(revision = 2, uiVersion = "a", themeFile = refA))
            coord.awaitCurrentFetchForTest()
            assertEquals("good-a", coord.currentDocument?.id)
            assertTrue(coord.markDisplayed(requireNotNull(coord.currentDocument)))

            coord.onUiConfigUpdated("gw-1", rootA, ReleaseChannel.DEV, UiRemoteConfig(revision = 3, uiVersion = "bad", themeFile = tamperedRef))
            coord.awaitCurrentFetchForTest()
            assertEquals("good-a", coord.currentDocument?.id)

            coord.onUiConfigUpdated("gw-1", rootA, ReleaseChannel.DEV, UiRemoteConfig(revision = 4, uiVersion = "plain", themeFile = null))
            coord.awaitCurrentFetchForTest()
            assertNull(coord.currentDocument)
            assertNull(store.readLastGoodRef("gw-1", rootA, ReleaseChannel.DEV))
        } finally {
            testScope.cancel()
        }
    }

    @Test
    fun notModified304WithMissingCacheRetriesUnconditionally() = runBlocking {
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val kv = MemoryKv()
            val cacheRoot = tempFolder.newFolder("cache4")
            val store = ThemeFileStore(cacheRoot, kv)
            val (bytesA, refA) = makeThemeBytes("etag-theme", "1.0.0")
            store.saveEtag("gw-1", rootA, ReleaseChannel.DEV, refA.sha256, "\"v1\"")

            val seenEtags = mutableListOf<String>()
            val coord = ThemeFileCoordinator(
                store = store,
                scope = testScope,
                parser = ::parseFakeTheme,
                fetcher = { _, _, etag, _ ->
                    seenEtags.add(etag)
                    if (etag.isNotEmpty()) ThemeFetchResponse.NotModified(etag)
                    else ThemeFetchResponse.Content("\"v1\"", bytesA)
                },
                onDocumentChanged = {},
                ioDispatcher = Dispatchers.Unconfined,
                logger = {}
            )

            coord.onUiConfigUpdated("gw-1", rootA, ReleaseChannel.DEV, UiRemoteConfig(revision = 2, uiVersion = "a", themeFile = refA))
            coord.awaitCurrentFetchForTest()
            assertEquals(listOf("\"v1\"", ""), seenEtags)
            assertEquals("etag-theme", coord.currentDocument?.id)
        } finally {
            testScope.cancel()
        }
    }

    @Test
    fun realThemeDocumentParserHotSwapsAToBAndRejectsUnknownKeysKeepingA() = runBlocking {
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val kv = MemoryKv()
            val cacheRoot = tempFolder.newFolder("cache_real")
            val store = ThemeFileStore(cacheRoot, kv)

            val themeABytes = """
                {
                  "schemaVersion": 1,
                  "id": "tidal-drawer",
                  "version": "1.0.0",
                  "label": "潮汐 · 侧签",
                  "tokens": {
                    "colors": {
                      "light": { "surface": "#E3F3F1", "ink": "#102F35", "muted": "#36595D", "accent": "#14505D", "divider": "#78939A" },
                      "dark": { "surface": "#102C34", "ink": "#ECF9F6", "muted": "#B1CECE", "accent": "#97E5D5", "divider": "#507980" }
                    },
                    "type": { "titleSp": 22, "bodySp": 16 },
                    "space": { "insetDp": 16, "gapDp": 8 },
                    "shape": { "radiusDp": 20 },
                    "material": { "treatment": "layered" },
                    "motion": { "transition": "reveal", "openMs": 220, "closeMs": 160 }
                  },
                  "pages": {
                    "project.ideas": {
                      "entry": "edgeTab",
                      "compact": "drawer",
                      "wide": "split",
                      "row": ["title", "preview", "copy"],
                      "detail": ["title", "body", "actions"]
                    }
                  }
                }
            """.trimIndent().toByteArray(Charsets.UTF_8)
            val refA = UiThemeFileRef(1, UiConfigStore.sha256Hex(themeABytes), themeABytes.size)

            val themeBBytes = """
                {
                  "schemaVersion": 1,
                  "id": "custom-atelier-page",
                  "version": "1.0.1",
                  "label": "画室 · 全页",
                  "tokens": {
                    "material": { "treatment": "plain" },
                    "motion": { "transition": "slide", "openMs": 260, "closeMs": 180 }
                  },
                  "pages": {
                    "project.ideas": {
                      "entry": "menu",
                      "compact": "page",
                      "wide": "drawer",
                      "row": ["copy", "title", "id"],
                      "detail": ["actions", "body"]
                    }
                  }
                }
            """.trimIndent().toByteArray(Charsets.UTF_8)
            val refB = UiThemeFileRef(1, UiConfigStore.sha256Hex(themeBBytes), themeBBytes.size)

            val unknownKeyBytes = """
                {
                  "schemaVersion": 1,
                  "id": "bad-extra",
                  "version": "1.0.2",
                  "label": "非法键",
                  "extraForbidden": true,
                  "pages": { "project.ideas": {} }
                }
            """.trimIndent().toByteArray(Charsets.UTF_8)
            val refBad = UiThemeFileRef(1, UiConfigStore.sha256Hex(unknownKeyBytes), unknownKeyBytes.size)

            val payloads = mapOf(
                ReleaseChannel.themeFilePath(refA.sha256, ReleaseChannel.DEV) to themeABytes,
                ReleaseChannel.themeFilePath(refB.sha256, ReleaseChannel.DEV) to themeBBytes,
                ReleaseChannel.themeFilePath(refBad.sha256, ReleaseChannel.DEV) to unknownKeyBytes
            )

            val coord = ThemeFileCoordinator(
                store = store,
                scope = testScope,
                parser = ThemeDocument::parse,
                fetcher = { _, path, _, _ -> ThemeFetchResponse.Content("\"etag\"", payloads.getValue(path)) },
                onDocumentChanged = {},
                ioDispatcher = Dispatchers.Unconfined,
                logger = {}
            )

            coord.onUiConfigUpdated("gw-1", rootA, ReleaseChannel.DEV, UiRemoteConfig(revision = 2, uiVersion = "a", themeFile = refA))
            coord.awaitCurrentFetchForTest()
            assertEquals("tidal-drawer", coord.currentDocument?.id)
            assertTrue(coord.markDisplayed(requireNotNull(coord.currentDocument)))
            assertEquals(IdeaContainer.Drawer, coord.currentDocument?.ideas?.compact)
            assertEquals(listOf(IdeaRowPart.Title, IdeaRowPart.Preview, IdeaRowPart.Copy), coord.currentDocument?.ideas?.row)

            coord.onUiConfigUpdated("gw-1", rootA, ReleaseChannel.DEV, UiRemoteConfig(revision = 3, uiVersion = "bad", themeFile = refBad))
            coord.awaitCurrentFetchForTest()
            assertEquals("tidal-drawer", coord.currentDocument?.id)

            coord.onUiConfigUpdated("gw-1", rootA, ReleaseChannel.DEV, UiRemoteConfig(revision = 4, uiVersion = "b", themeFile = refB))
            coord.awaitCurrentFetchForTest()
            assertEquals("custom-atelier-page", coord.currentDocument?.id)
            assertTrue(coord.markDisplayed(requireNotNull(coord.currentDocument)))
            assertEquals(IdeaEntry.Menu, coord.currentDocument?.ideas?.entry)
            assertEquals(IdeaContainer.Page, coord.currentDocument?.ideas?.compact)
            assertEquals(listOf(IdeaRowPart.Copy, IdeaRowPart.Title, IdeaRowPart.Id), coord.currentDocument?.ideas?.row)
            assertEquals(listOf(IdeaDetailPart.Actions, IdeaDetailPart.Body), coord.currentDocument?.ideas?.detail)
        } finally {
            testScope.cancel()
        }
    }
}
