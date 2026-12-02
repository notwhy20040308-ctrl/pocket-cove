package com.lumi.agentpocket

import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabase
import android.util.Log
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

class SlashCatalogChannelTest {
    @get:Rule val compose = createComposeRule()

    @Test fun coldLanReadAndConditionalReloadDisplayTheNativeCommand() {
        val args = InstrumentationRegistry.getArguments()
        val sid = args.getString("slashSession").orEmpty()
        val base = args.getString("slashLan").orEmpty()
        assumeTrue("Pass slashSession and slashLan for a metadata-only device check", sid.isNotBlank() && base.isNotBlank())
        val namespace = UUID.randomUUID().toString()
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val db = File(app.cacheDir, "slash-$namespace.sqlite")
        val context = object : ContextWrapper(app) {
            override fun getDatabasePath(name: String) = db
        }
        val hint = SlashCatalogHint.forSession(sid, null)
        val reads = mutableListOf<Boolean>()
        fun fetch(): SlashSnapshot = PocketStore(context).use { disk ->
            disk.put("net_mode", "lan")
            disk.put("lan_base", base)
            val catalog = SlashCommandCatalogStore({ disk.get(it, "") }, disk::put) { path, tag ->
                val reply = PocketHttp.requestWithEtag(context, disk, path, tag)
                reads += reply.notModified
                SlashPage(reply.body, reply.etag)
            }
            requireNotNull(catalog.sync(namespace, hint))
        }
        val (cold, restored) = try {
            fetch() to fetch()
        } finally {
            SQLiteDatabase.deleteDatabase(db)
        }
        assertEquals(listOf(false, true), reads)
        assertEquals(cold, restored)
        val rows = slashMatches(SlashCommand.merged(restored.rows), "compact")
        assertTrue(rows.any { it.name == "compact" && it.isPlatform && it.executable })
        compose.setContent {
            SlashCommandPalette(true, slashMaterial(false, false, "mint"), rows, restored.rows.size, "compact",
                0, emptyList(), SlashCategory.ALL, {}, SlashSyncStatus(SlashSyncState.READY), true, {},
                { it.executable }, {}, false, {})
        }
        compose.onNodeWithText("/compact").assertIsDisplayed()
        Log.i("SlashChannelCheck", "$sid LAN $base · 200/304 · ${cold.rows.size} commands · /compact displayed")
    }
}
