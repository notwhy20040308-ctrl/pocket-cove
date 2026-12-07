package com.lumi.agentpocket

import com.lumi.agentpocket.SessionTelemetryModels.SessionTelemetrySnapshot
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

@OptIn(ExperimentalSerializationApi::class)
internal class SessionTelemetryDiskCache(
    cacheDir: File,
    private val maxEntries: Int = 24,
    private val maxBytes: Long = 8L * 1024 * 1024,
    legacyCacheDir: File? = null
) {
    private val dir = File(cacheDir, "telemetry_cache_v1")
    private val legacy = legacyCacheDir?.takeIf { it != cacheDir }?.let { SessionTelemetryDiskCache(it) }
    private val json = Json { ignoreUnknownKeys = true }
    @Volatile var generation = 0L
        private set
    private var lastTouch = 0L

    private fun file(key: String): File {
        val digest = MessageDigest.getInstance("SHA-256").digest(key.toByteArray())
        return File(dir, digest.joinToString("") { "%02x".format(it) } + ".gz")
    }

    private fun entries() = dir.listFiles { f -> f.extension == "gz" }.orEmpty()

    private fun touch(f: File) {
        if (lastTouch == 0L) lastTouch = entries().maxOfOrNull { it.lastModified() } ?: 0L
        lastTouch = maxOf(System.currentTimeMillis(), lastTouch + 1)
        f.setLastModified(lastTouch)
    }

    @Synchronized fun markRead(key: String, expectedGeneration: Long) {
        if (expectedGeneration != generation) return
        val f = file(key)
        if (f.isFile) touch(f)
    }

    @Synchronized fun read(key: String): SessionTelemetrySnapshot? {
        val f = file(key)
        if (!f.isFile) return legacy?.read(key)?.also { write(key, it) }
        return try {
            GZIPInputStream(f.inputStream()).use { stream ->
                json.decodeFromStream(SessionTelemetrySnapshot.serializer(), stream)
            }.also {
                require("${it.sessionId}::${it.agentScope}" == key)
                touch(f)
            }
        } catch (_: Exception) {
            f.delete()
            legacy?.read(key)?.also { write(key, it) }
        }
    }

    @Synchronized fun write(key: String, snapshot: SessionTelemetrySnapshot, expectedGeneration: Long = generation) {
        if (expectedGeneration != generation) return
        if (!dir.isDirectory && !dir.mkdirs()) return
        val target = file(key)
        val tmp = File(dir, "snapshot.tmp")
        try {
            GZIPOutputStream(tmp.outputStream().buffered()).use { stream ->
                json.encodeToStream(SessionTelemetrySnapshot.serializer(), snapshot, stream)
            }
            if (tmp.length() > maxBytes) return
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            touch(target)
            val oldest = entries().sortedBy { it.lastModified() }
            var bytes = oldest.sumOf { it.length() }
            for ((index, entry) in oldest.withIndex()) {
                if (oldest.size - index <= maxEntries && bytes <= maxBytes) break
                val size = entry.length()
                if (entry.delete()) bytes -= size
            }
        } catch (_: IOException) {
            // The process cache can still serve the session when the cache volume is full.
        } finally {
            tmp.delete()
        }
    }

    @Synchronized fun clear() {
        generation++
        dir.listFiles()?.forEach { it.delete() }
        legacy?.clear()
    }
}
