package com.lumi.agentpocket.protocol.cache

import androidx.sqlite.SQLiteException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class SessionCatalogCacheTest {
    private val a = CachedSession("a", "demo", "First", 50)
    private val b = CachedSession("b", "demo", "Second", 90)
    private val otherHost = a.copy(title = "Other host")

    @Test
    fun persistsInARealFileAndReplacesOnlyOneHost() = runTest {
        withDatabase { databasePath ->
            openSessionCatalogCache(databasePath).use { cache ->
                assertEquals(emptyList(), cache.observe("home").first())
                cache.replace("home", listOf(a, b))
                cache.replace("work", listOf(otherHost))
                assertEquals(listOf(b, a), cache.observe("home").first())
            }
            openSessionCatalogCache(databasePath).use { cache ->
                assertEquals(listOf(b, a), cache.observe("home").first())
                cache.replace("home", listOf(b))
                cache.replace("home", listOf(b))
                assertEquals(listOf(b), cache.observe("home").first())
                cache.replace("home", emptyList())
                assertEquals(emptyList(), cache.observe("home").first())
                assertEquals(listOf(otherHost), cache.observe("work").first())
            }
        }
    }

    @Test
    fun duplicateIdsRollBackTheEntireReplacement() = runTest {
        withDatabase { databasePath ->
            openSessionCatalogCache(databasePath).use { cache ->
                cache.replace("home", listOf(a))
                assertFailsWith<SQLiteException> { cache.replace("home", listOf(b, b)) }
                assertEquals(listOf(a), cache.observe("home").first())
            }
        }
    }

    private suspend fun withDatabase(block: suspend (String) -> Unit) {
        val directory = Files.createTempDirectory("pocket-room-cache-")
        try {
            block(directory.resolve("catalog.db").toString())
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

}
