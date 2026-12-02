package com.lumi.agentpocket

import android.content.Context
import android.util.AtomicFile
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.io.File
import java.security.MessageDigest

internal data class RoundSessionKey(val gateway: String, val sessionId: String)
internal data class RoundPageKey(val session: RoundSessionKey, val part: RoundUsagePart, val agent: String)

@Serializable
internal data class RoundReadingPosition(
    val rowKey: String? = null,
    val index: Int = 0,
    val offset: Int = 0,
    val expanded: Set<String> = emptySet()
)

internal class SessionRoundUsageStore(context: Context) {
    private val directory = File(context.noBackupFilesDir, "session_rounds")
    private val preferences = context.getSharedPreferences("session_round_reading", Context.MODE_PRIVATE)

    private fun digest(vararg values: String): String {
        val key = values.joinToString("") { "${it.length}:$it" }
        return MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }
    }

    private fun key(session: RoundSessionKey, vararg suffix: String) =
        digest(session.gateway, session.sessionId) + "-" + digest(*suffix)

    fun roundsSelected(session: RoundSessionKey): Boolean = preferences.getBoolean(key(session, "view"), false)
    fun selectView(session: RoundSessionKey, rounds: Boolean) =
        preferences.edit().putBoolean(key(session, "view"), rounds).apply()

    fun selectedAgent(session: RoundSessionKey): RoundAgent? =
        decode<RoundAgent>(preferences.getString(key(session, "agent"), null))

    fun selectAgent(session: RoundSessionKey, agent: RoundAgent) =
        preferences.edit().putString(key(session, "agent"), roundUsageJson.encodeToString(agent)).apply()

    fun position(page: RoundPageKey): RoundReadingPosition =
        decode<RoundReadingPosition>(preferences.getString(positionKey(page), null)) ?: RoundReadingPosition()

    fun writePosition(page: RoundPageKey, position: RoundReadingPosition) =
        preferences.edit().putString(positionKey(page), roundUsageJson.encodeToString(position)).apply()

    private fun positionKey(page: RoundPageKey) = key(page.session, "position", page.part.query, page.agent)
    private fun snapshotFile(page: RoundPageKey) = File(directory, key(page.session, page.part.query, page.agent) + ".json")

    @Synchronized
    fun read(page: RoundPageKey): RoundUsageSnapshot? {
        val file = snapshotFile(page)
        return decode<RoundUsageSnapshot>(runCatching { AtomicFile(file).readFully().decodeToString() }.getOrNull())
            ?.takeIf { it.pages.isNotEmpty() }
            ?.also { file.setLastModified(System.currentTimeMillis()) }
    }

    @Synchronized
    fun write(page: RoundPageKey, value: RoundUsageSnapshot) {
        if (!directory.isDirectory && !directory.mkdirs()) return
        val file = AtomicFile(snapshotFile(page))
        runCatching {
            val stream = file.startWrite()
            try {
                stream.write(roundUsageJson.encodeToString(value).encodeToByteArray())
                file.finishWrite(stream)
            } catch (error: Exception) {
                file.failWrite(stream)
                throw error
            }
            val newest = directory.listFiles { entry -> entry.extension == "json" }
                .orEmpty().sortedByDescending { it.lastModified() }
            var total = 0L
            for ((index, entry) in newest.withIndex()) {
                total += entry.length()
                if (index >= 48 || total > 8L * 1024L * 1024L) AtomicFile(entry).delete()
            }
        }
    }

    @Synchronized
    fun remove(page: RoundPageKey) {
        AtomicFile(snapshotFile(page)).delete()
        preferences.edit().remove(positionKey(page)).apply()
    }

    @Synchronized
    fun removeSession(session: RoundSessionKey) {
        val prefix = digest(session.gateway, session.sessionId) + "-"
        directory.listFiles { file -> file.extension == "json" && file.name.startsWith(prefix) }
            .orEmpty().forEach { AtomicFile(it).delete() }
        preferences.edit().also { editor ->
            preferences.all.keys.filter { it.startsWith(prefix) }.forEach { editor.remove(it) }
        }.apply()
    }

    private inline fun <reified T> decode(json: String?): T? =
        json?.let { runCatching { roundUsageJson.decodeFromString<T>(it) }.getOrNull() }
}
