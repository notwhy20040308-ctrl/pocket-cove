package com.lumi.agentpocket.protocol.cache

import androidx.room.RoomDatabase
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

data class CachedSession(
    val id: String,
    val platform: String,
    val title: String,
    val updatedAtMillis: Long,
)

class SessionCatalogCache internal constructor(private val database: SessionCatalogDatabase) : AutoCloseable {
    private val catalog = database.catalog()

    fun observe(hostId: String): Flow<List<CachedSession>> =
        catalog.observe(hostId).map { rows -> rows.map(SessionCatalogRow::session) }.distinctUntilChanged()

    suspend fun replace(hostId: String, sessions: List<CachedSession>) {
        catalog.replace(hostId, sessions.map { session ->
            SessionCatalogRow(hostId, session.id, session.platform, session.title, session.updatedAtMillis)
        })
    }

    override fun close() = database.close()
}

internal fun RoomDatabase.Builder<SessionCatalogDatabase>.openCatalogCache(): SessionCatalogCache =
    SessionCatalogCache(setDriver(BundledSQLiteDriver()).setQueryCoroutineContext(Dispatchers.IO).build())
