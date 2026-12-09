package com.lumi.agentpocket.protocol.cache

import androidx.room.ConstructedBy
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.RoomDatabaseConstructor
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "session_catalog", primaryKeys = ["hostId", "sessionId"])
internal data class SessionCatalogRow(
    val hostId: String,
    val sessionId: String,
    val platform: String,
    val title: String,
    val updatedAtMillis: Long,
) {
    fun session() = CachedSession(sessionId, platform, title, updatedAtMillis)
}

@Dao
internal interface SessionCatalogDao {
    @Query("SELECT * FROM session_catalog WHERE hostId = :hostId ORDER BY updatedAtMillis DESC, sessionId")
    fun observe(hostId: String): Flow<List<SessionCatalogRow>>

    @Query("DELETE FROM session_catalog WHERE hostId = :hostId")
    suspend fun delete(hostId: String)

    @Insert
    suspend fun insert(rows: List<SessionCatalogRow>)

    @Transaction
    suspend fun replace(hostId: String, rows: List<SessionCatalogRow>) {
        delete(hostId)
        insert(rows)
    }
}

@Database(entities = [SessionCatalogRow::class], version = 1)
@ConstructedBy(SessionCatalogDatabaseConstructor::class)
internal abstract class SessionCatalogDatabase : RoomDatabase() {
    abstract fun catalog(): SessionCatalogDao
}

@Suppress("KotlinNoActualForExpect")
internal expect object SessionCatalogDatabaseConstructor : RoomDatabaseConstructor<SessionCatalogDatabase> {
    override fun initialize(): SessionCatalogDatabase
}
