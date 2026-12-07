package com.lumi.agentpocket

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

/**
 * Persistent disk quota tiers (P-S2 preference): 150 / 192 (default) / 256 MiB.
 */
internal enum class RichMediaCacheQuota(val mb: Int, val bytes: Long) {
    MB_150(150, 150L * 1024L * 1024L),
    MB_192(192, 192L * 1024L * 1024L),
    MB_256(256, 256L * 1024L * 1024L);

    companion object {
        const val STORE_KEY = "rich_media_cache_quota_mb"
        val DEFAULT = MB_192

        fun fromMb(mb: Int): RichMediaCacheQuota = when (mb) {
            150 -> MB_150
            256 -> MB_256
            else -> MB_192
        }

        fun parse(raw: String?): RichMediaCacheQuota {
            val parsed = raw?.trim()?.toIntOrNull() ?: return DEFAULT
            return fromMb(parsed)
        }
    }
}

internal enum class RichMediaVariant(val wire: String, val dirName: String, val maxBytes: Long) {
    THUMB("thumb", "thumb", 64L * 1024L),
    FULL("full", "full", 16L * 1024L * 1024L),
    POSTER("poster", "thumb", 1024L * 1024L),
    LOSSLESS("lossless", "full", 64L * 1024L * 1024L),
    CLIP("clip", "stream", 128L * 1024L * 1024L);

    val thumbnail get() = this == THUMB || this == POSTER
    val resumableImage get() = this == FULL || this == LOSSLESS

    companion object {
        fun fromWire(wire: String?): RichMediaVariant? = entries.firstOrNull { it.wire == wire }
    }
}

internal data class RichMediaCacheKey(
    val gatewayScope: String,
    val authScope: String,
    val sessionId: String,
    val revision: String,
    val variant: RichMediaVariant,
    val encodingVersion: String = DEFAULT_ENCODING_VERSION
) {
    val hash: String by lazy {
        val canonical = buildString {
            append(gatewayScope.trim())
            append('\u0000')
            append(authScope.trim())
            append('\u0000')
            append(sessionId.trim())
            append('\u0000')
            append(revision.trim())
            append('\u0000')
            append(variant.wire)
            append('\u0000')
            append(encodingVersion.trim())
        }
        sha256Hex(canonical.toByteArray(StandardCharsets.UTF_8))
    }

    companion object {
        const val DEFAULT_ENCODING_VERSION = "v1"

        internal fun sha256Hex(bytes: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            val sb = StringBuilder(digest.size * 2)
            for (b in digest) {
                val v = b.toInt() and 0xff
                sb.append(Character.forDigit(v ushr 4, 16))
                sb.append(Character.forDigit(v and 0x0f, 16))
            }
            return sb.toString()
        }
    }
}

internal data class RichMediaCacheEntry(
    val keyHash: String,
    val variant: RichMediaVariant,
    val gatewayScope: String,
    val sessionId: String,
    val revision: String,
    val encodingVersion: String,
    val etag: String,
    val mime: String,
    val sizeBytes: Long,
    val lastAccessMs: Long,
    val expiresAtMs: Long
)

internal data class RichMediaReservation(
    val token: String,
    val key: RichMediaCacheKey,
    val partFile: File,
    val reservedBytes: Long,
    val generation: Long
)

internal data class RichMediaPartialResume(
    val keyHash: String,
    val partFile: File,
    val strongEtag: String,
    val writtenBytes: Long,
    val totalBytes: Long,
    val generation: Long
)

internal data class RichMediaCacheUsage(
    val totalBytes: Long,
    val thumbBytes: Long,
    val fullBytes: Long,
    val reservedBytes: Long,
    val quotaBytes: Long,
    val entryCount: Int
)

/**
 * Private disk LRU cache for AI-referenced rich media (`cacheDir/rich_media_v1/{thumb,full}/`).
 *
 * Guarantees:
 * - Completely isolated from legacy `attachment-cache`.
 * - Digest-only filenames (never leaks sessionId, mediaId, or local paths).
 * - Cleans up stale `.part` fragments on startup and reconciles index vs disk.
 * - Shared hard budget (`150 / 192 / 256 MiB`) across `thumb` and `full`, with `thumb` soft target = `1/4` quota.
 * - When space is needed, prioritizes evicting LRU unpinned entries from the variant exceeding its soft target.
 * - Counts committed files, active reservations, resumable partials, and pinned active entries against the cap.
 * - Monotonic generation counter prevents in-flight downloads from writing back after cache clear or scope reset.
 */
internal class RichMediaCache(
    private val rootDir: File,
    initialQuotaBytes: Long = RichMediaCacheQuota.DEFAULT.bytes,
    private val clock: () -> Long = System::currentTimeMillis
) {
    private val lock = Any()
    private val thumbDir = File(rootDir, RichMediaVariant.THUMB.dirName)
    private val fullDir = File(rootDir, RichMediaVariant.FULL.dirName)
    private val indexFile = File(rootDir, "index.json")

    private val generation = AtomicLong(1L)
    private var maxBytes: Long = initialQuotaBytes.coerceAtLeast(1L)

    private val entries = LinkedHashMap<String, RichMediaCacheEntry>()
    private val activeReservations = LinkedHashMap<String, RichMediaReservation>()
    private val pinnedCounts = HashMap<String, Int>()
    private val partialResumes = LinkedHashMap<String, RichMediaPartialResume>()

    init {
        synchronized(lock) {
            ensureDirsLocked()
            cleanupPartFilesLocked()
            loadIndexLocked()
            trimToQuotaLocked(extraNeededBytes = 0L)
            persistIndexLocked()
        }
    }

    fun currentGeneration(): Long = generation.get()

    fun quotaBytes(): Long = synchronized(lock) { maxBytes }

    fun thumbSoftTargetBytes(): Long = synchronized(lock) { maxBytes / 4L }

    fun fullSoftTargetBytes(): Long = synchronized(lock) { maxBytes - (maxBytes / 4L) }

    fun setQuotaBytes(newQuotaBytes: Long) {
        synchronized(lock) {
            maxBytes = newQuotaBytes.coerceAtLeast(1L)
            trimToQuotaLocked(extraNeededBytes = 0L)
            persistIndexLocked()
        }
    }

    fun usageSnapshot(): RichMediaCacheUsage = synchronized(lock) {
        var thumbBytes = 0L
        var fullBytes = 0L
        for (e in entries.values) {
            if (e.variant.thumbnail) thumbBytes += e.sizeBytes else fullBytes += e.sizeBytes
        }
        val reserved = activeReservedBytesLocked() + partialResumeBytesLocked()
        RichMediaCacheUsage(
            totalBytes = thumbBytes + fullBytes + reserved,
            thumbBytes = thumbBytes,
            fullBytes = fullBytes,
            reservedBytes = reserved,
            quotaBytes = maxBytes,
            entryCount = entries.size
        )
    }

    fun fileFor(key: RichMediaCacheKey): File = File(dirFor(key.variant), "${key.hash}.bin")

    fun pin(keyHash: String) {
        if (keyHash.isBlank()) return
        synchronized(lock) {
            pinnedCounts[keyHash] = (pinnedCounts[keyHash] ?: 0) + 1
        }
    }

    fun unpin(keyHash: String) {
        if (keyHash.isBlank()) return
        synchronized(lock) {
            val cur = pinnedCounts[keyHash] ?: return
            if (cur <= 1) {
                pinnedCounts.remove(keyHash)
                if (committedBytesLocked() + activeReservedBytesLocked() + partialResumeBytesLocked() > maxBytes) {
                    trimToQuotaLocked(extraNeededBytes = 0L)
                    persistIndexLocked()
                }
            } else {
                pinnedCounts[keyHash] = cur - 1
            }
        }
    }

    /**
     * Looks up a usable cached entry for display, verifying session match, disk presence, and grant expiry.
     * Updates LRU access timestamp on hit.
     */
    fun getCachedFile(
        key: RichMediaCacheKey,
        expectedSessionId: String,
        refExpiresAtMs: Long
    ): Pair<File, RichMediaCacheEntry>? = synchronized(lock) {
        val entry = entries[key.hash] ?: return null
        if (entry.sessionId != expectedSessionId || entry.variant != key.variant) return null
        val file = fileFor(key)
        if (!file.isFile || file.length() <= 0L) {
            entries.remove(key.hash)
            persistIndexLocked()
            return null
        }
        val now = clock()
        if (refExpiresAtMs > 0L && now >= refExpiresAtMs) {
            return null
        }
        val touched = entry.copy(lastAccessMs = now, expiresAtMs = if (refExpiresAtMs > 0L) refExpiresAtMs else entry.expiresAtMs)
        entries[key.hash] = touched
        persistIndexLocked()
        file to touched
    }

    /**
     * Returns stored entry metadata (including ETag) for conditional `If-None-Match` revalidation.
     */
    fun getEntryMetadata(key: RichMediaCacheKey, expectedSessionId: String): RichMediaCacheEntry? = synchronized(lock) {
        val entry = entries[key.hash] ?: return null
        if (entry.sessionId != expectedSessionId || entry.variant != key.variant) return null
        entry
    }

    /**
     * Handles HTTP 304 Not Modified: refreshes access time and returns local file if still present on disk.
     * Returns `null` if the local file was purged by OS (caller should re-fetch once unconditionally).
     */
    fun touchAfterNotModified(
        key: RichMediaCacheKey,
        expectedSessionId: String,
        newEtag: String?,
        refExpiresAtMs: Long
    ): File? = synchronized(lock) {
        val entry = entries[key.hash] ?: return null
        if (entry.sessionId != expectedSessionId || entry.variant != key.variant) return null
        val file = fileFor(key)
        if (!file.isFile || file.length() <= 0L) {
            entries.remove(key.hash)
            persistIndexLocked()
            return null
        }
        val updated = entry.copy(
            etag = newEtag?.takeIf { it.isNotBlank() } ?: entry.etag,
            lastAccessMs = clock(),
            expiresAtMs = if (refExpiresAtMs > 0L) refExpiresAtMs else entry.expiresAtMs
        )
        entries[key.hash] = updated
        persistIndexLocked()
        file
    }

    fun peekPartialResume(key: RichMediaCacheKey): RichMediaPartialResume? = synchronized(lock) {
        val state = partialResumes[key.hash] ?: return null
        if (state.generation != generation.get() || !state.partFile.isFile || state.partFile.length() <= 0L) {
            discardPartialResumeLocked(key.hash)
            return null
        }
        val actual = state.partFile.length()
        if (actual != state.writtenBytes) {
            val updated = state.copy(writtenBytes = actual)
            partialResumes[key.hash] = updated
            return updated
        }
        state
    }

    fun discardPartialResume(key: RichMediaCacheKey) = synchronized(lock) {
        discardPartialResumeLocked(key.hash)
    }

    /**
     * Reserves disk budget before writing a `.part` file. Rejects unknown/non-positive or over-budget lengths.
     * Evicts LRU unpinned entries if needed to keep `committed + reserved + partial + needed <= maxBytes`.
     */
    fun reserve(
        key: RichMediaCacheKey,
        expectedBytes: Long,
        expectedGeneration: Long = currentGeneration(),
        existingPartToReuse: File? = null
    ): RichMediaReservation? = synchronized(lock) {
        if (expectedGeneration != generation.get()) return null
        if (expectedBytes <= 0L || expectedBytes > key.variant.maxBytes || expectedBytes > maxBytes) {
            return null
        }
        ensureDirsLocked()

        // If we are resuming an existing partial, deduct its currently tracked partial size from additional delta
        val existingPartial = if (existingPartToReuse != null) partialResumes.remove(key.hash) else null
        val existingCommittedForSameKey = entries[key.hash]?.sizeBytes ?: 0L
        val neededDelta = (expectedBytes - existingCommittedForSameKey).coerceAtLeast(0L)

        trimToQuotaLocked(extraNeededBytes = neededDelta)

        val effectiveAfter = committedBytesLocked() - existingCommittedForSameKey +
            activeReservedBytesLocked() + partialResumeBytesLocked() + expectedBytes
        if (effectiveAfter > maxBytes) {
            if (existingPartial != null) {
                partialResumes[key.hash] = existingPartial
            }
            return null
        }

        val token = UUID.randomUUID().toString().replace("-", "").take(12)
        val partFile = if (existingPartToReuse != null && existingPartToReuse.isFile) {
            existingPartToReuse
        } else {
            File(dirFor(key.variant), "${key.hash}.$token.part")
        }
        val reservation = RichMediaReservation(
            token = token,
            key = key,
            partFile = partFile,
            reservedBytes = expectedBytes,
            generation = expectedGeneration
        )
        activeReservations[token] = reservation
        reservation
    }

    /**
     * Verifies completeness, generation match, and quota, then atomically renames `.part` into final `.bin`.
     */
    fun commit(
        reservation: RichMediaReservation,
        actualBytes: Long,
        etag: String,
        mime: String,
        expiresAtMs: Long
    ): File? = synchronized(lock) {
        activeReservations.remove(reservation.token)
        if (reservation.generation != generation.get()) {
            reservation.partFile.delete()
            return null
        }
        if (actualBytes <= 0L || actualBytes > reservation.key.variant.maxBytes || actualBytes > maxBytes) {
            reservation.partFile.delete()
            return null
        }
        if (!reservation.partFile.isFile || reservation.partFile.length() != actualBytes) {
            reservation.partFile.delete()
            return null
        }
        val oldSameKeySize = entries[reservation.key.hash]?.sizeBytes ?: 0L
        val projected = committedBytesLocked() - oldSameKeySize +
            activeReservedBytesLocked() + partialResumeBytesLocked() + actualBytes
        if (projected > maxBytes) {
            trimToQuotaLocked(extraNeededBytes = (actualBytes - oldSameKeySize).coerceAtLeast(0L))
        }
        val projectedAfterTrim = committedBytesLocked() - oldSameKeySize +
            activeReservedBytesLocked() + partialResumeBytesLocked() + actualBytes
        if (projectedAfterTrim > maxBytes) {
            reservation.partFile.delete()
            return null
        }

        ensureDirsLocked()
        val target = fileFor(reservation.key)
        if (!atomicReplace(reservation.partFile, target)) {
            reservation.partFile.delete()
            return null
        }
        val entry = RichMediaCacheEntry(
            keyHash = reservation.key.hash,
            variant = reservation.key.variant,
            gatewayScope = reservation.key.gatewayScope,
            sessionId = reservation.key.sessionId,
            revision = reservation.key.revision,
            encodingVersion = reservation.key.encodingVersion,
            etag = etag.trim(),
            mime = mime.trim(),
            sizeBytes = actualBytes,
            lastAccessMs = clock(),
            expiresAtMs = expiresAtMs
        )
        entries[reservation.key.hash] = entry
        discardPartialResumeLocked(reservation.key.hash)
        persistIndexLocked()
        target
    }

    /**
     * Releases an uncommitted reservation; optionally retains a verified partial `.part` for strong-ETag Range resume.
     */
    fun release(
        reservation: RichMediaReservation,
        keepForResume: Boolean = false,
        strongEtag: String = "",
        totalBytes: Long = -1L
    ) = synchronized(lock) {
        activeReservations.remove(reservation.token)
        val canKeep = keepForResume &&
            reservation.key.variant.resumableImage &&
            reservation.generation == generation.get() &&
            isStrongEtag(strongEtag) &&
            reservation.partFile.isFile &&
            reservation.partFile.length() > 0L &&
            (totalBytes <= 0L || reservation.partFile.length() < totalBytes) &&
            (committedBytesLocked() + activeReservedBytesLocked() + partialResumeBytesLocked() + reservation.partFile.length() <= maxBytes)

        if (canKeep) {
            discardPartialResumeLocked(reservation.key.hash)
            partialResumes[reservation.key.hash] = RichMediaPartialResume(
                keyHash = reservation.key.hash,
                partFile = reservation.partFile,
                strongEtag = strongEtag.trim(),
                writtenBytes = reservation.partFile.length(),
                totalBytes = totalBytes,
                generation = reservation.generation
            )
        } else {
            reservation.partFile.delete()
        }
    }

    fun clearAll() = synchronized(lock) {
        generation.incrementAndGet()
        activeReservations.values.forEach { it.partFile.delete() }
        activeReservations.clear()
        partialResumes.values.forEach { it.partFile.delete() }
        partialResumes.clear()
        entries.clear()
        deleteDirectoryContentsLocked(thumbDir)
        deleteDirectoryContentsLocked(fullDir)
        persistIndexLocked()
    }

    fun clearScope(gatewayScope: String) {
        synchronized(lock) {
            val clean = gatewayScope.trim()
            if (clean.isEmpty()) {
                clearAll()
                return
            }
            generation.incrementAndGet()
            val iter = entries.entries.iterator()
            while (iter.hasNext()) {
                val (_, entry) = iter.next()
                if (entry.gatewayScope == clean) {
                    File(dirFor(entry.variant), "${entry.keyHash}.bin").delete()
                    iter.remove()
                }
            }
            val partialIter = partialResumes.entries.iterator()
            while (partialIter.hasNext()) {
                val (_, partial) = partialIter.next()
                partial.partFile.delete()
                partialIter.remove()
            }
            persistIndexLocked()
        }
    }

    fun clearSession(sessionId: String) {
        synchronized(lock) {
            val clean = sessionId.trim()
            if (clean.isEmpty()) return
            generation.incrementAndGet()
            val iter = entries.entries.iterator()
            while (iter.hasNext()) {
                val (_, entry) = iter.next()
                if (entry.sessionId == clean) {
                    File(dirFor(entry.variant), "${entry.keyHash}.bin").delete()
                    iter.remove()
                }
            }
            persistIndexLocked()
        }
    }

    private fun dirFor(variant: RichMediaVariant): File =
        if (variant.thumbnail) thumbDir else fullDir

    private fun ensureDirsLocked() {
        if (!rootDir.isDirectory) rootDir.mkdirs()
        if (!thumbDir.isDirectory) thumbDir.mkdirs()
        if (!fullDir.isDirectory) fullDir.mkdirs()
    }

    private fun cleanupPartFilesLocked() {
        for (dir in arrayOf(thumbDir, fullDir, rootDir)) {
            dir.listFiles()?.forEach { f ->
                if (f.isFile && f.name.endsWith(".part")) {
                    f.delete()
                }
            }
        }
    }

    private fun deleteDirectoryContentsLocked(dir: File) {
        dir.listFiles()?.forEach { f ->
            if (f.isFile) f.delete()
        }
    }

    private fun discardPartialResumeLocked(keyHash: String) {
        partialResumes.remove(keyHash)?.partFile?.delete()
    }

    private fun committedBytesLocked(): Long {
        var total = 0L
        for (e in entries.values) total += e.sizeBytes
        return total
    }

    private fun activeReservedBytesLocked(): Long {
        var total = 0L
        for (r in activeReservations.values) total += r.reservedBytes
        return total
    }

    private fun partialResumeBytesLocked(): Long {
        var total = 0L
        for (p in partialResumes.values) total += p.writtenBytes
        return total
    }

    private fun trimToQuotaLocked(extraNeededBytes: Long) {
        // First drop idle partial resumes if tight
        while (committedBytesLocked() + activeReservedBytesLocked() + partialResumeBytesLocked() + extraNeededBytes > maxBytes) {
            val firstPartialKey = partialResumes.keys.firstOrNull() ?: break
            discardPartialResumeLocked(firstPartialKey)
        }

        val thumbSoft = maxBytes / 4L
        val fullSoft = maxBytes - thumbSoft
        while (committedBytesLocked() + activeReservedBytesLocked() + partialResumeBytesLocked() + extraNeededBytes > maxBytes) {
            var thumbBytes = 0L
            var fullBytes = 0L
            for (e in entries.values) {
                if (e.variant.thumbnail) thumbBytes += e.sizeBytes else fullBytes += e.sizeBytes
            }
            val thumbOver = thumbBytes - thumbSoft
            val fullOver = fullBytes - fullSoft
            val preferredVariant = when {
                thumbOver > 0L && thumbOver >= fullOver -> RichMediaVariant.THUMB
                fullOver > 0L -> RichMediaVariant.FULL
                else -> null
            }

            val victim = findLruUnpinnedLocked(preferredVariant)
                ?: (if (preferredVariant != null) findLruUnpinnedLocked(null) else null)
                ?: break

            entries.remove(victim.keyHash)
            File(dirFor(victim.variant), "${victim.keyHash}.bin").delete()
        }
    }

    private fun findLruUnpinnedLocked(variantFilter: RichMediaVariant?): RichMediaCacheEntry? {
        var oldest: RichMediaCacheEntry? = null
        for (e in entries.values) {
            if (variantFilter != null && e.variant.thumbnail != variantFilter.thumbnail) continue
            if ((pinnedCounts[e.keyHash] ?: 0) > 0) continue
            if (oldest == null || e.lastAccessMs < oldest.lastAccessMs) {
                oldest = e
            }
        }
        return oldest
    }

    private fun loadIndexLocked() {
        entries.clear()
        val trackedFiles = HashSet<String>()
        if (indexFile.isFile) {
            runCatching {
                val raw = indexFile.readText(StandardCharsets.UTF_8)
                val root = JSONObject(raw)
                val arr = root.optJSONArray("entries") ?: JSONArray()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val hash = o.optString("keyHash", "").trim()
                    val variant = RichMediaVariant.fromWire(o.optString("variant", "")) ?: continue
                    if (hash.isEmpty() || !HEX_HASH_REGEX.matches(hash)) continue
                    val file = File(dirFor(variant), "$hash.bin")
                    if (!file.isFile || file.length() <= 0L) continue
                    val size = file.length()
                    entries[hash] = RichMediaCacheEntry(
                        keyHash = hash,
                        variant = variant,
                        gatewayScope = o.optString("gatewayScope", ""),
                        sessionId = o.optString("sessionId", ""),
                        revision = o.optString("revision", ""),
                        encodingVersion = o.optString("encodingVersion", RichMediaCacheKey.DEFAULT_ENCODING_VERSION),
                        etag = o.optString("etag", ""),
                        mime = o.optString("mime", ""),
                        sizeBytes = size,
                        lastAccessMs = o.optLong("lastAccessMs", file.lastModified()),
                        expiresAtMs = o.optLong("expiresAtMs", 0L)
                    )
                    trackedFiles.add("${variant.dirName}/$hash.bin")
                }
            }
        }
        // Remove untracked orphan .bin files so disk usage matches index truth
        for (variant in listOf(RichMediaVariant.THUMB, RichMediaVariant.FULL)) {
            dirFor(variant).listFiles()?.forEach { f ->
                if (f.isFile && "${variant.dirName}/${f.name}" !in trackedFiles) {
                    f.delete()
                }
            }
        }
    }

    private fun persistIndexLocked() {
        runCatching {
            ensureDirsLocked()
            val arr = JSONArray()
            for (e in entries.values) {
                arr.put(JSONObject().apply {
                    put("keyHash", e.keyHash)
                    put("variant", e.variant.wire)
                    put("gatewayScope", e.gatewayScope)
                    put("sessionId", e.sessionId)
                    put("revision", e.revision)
                    put("encodingVersion", e.encodingVersion)
                    put("etag", e.etag)
                    put("mime", e.mime)
                    put("sizeBytes", e.sizeBytes)
                    put("lastAccessMs", e.lastAccessMs)
                    put("expiresAtMs", e.expiresAtMs)
                })
            }
            val root = JSONObject().apply {
                put("version", 1)
                put("entries", arr)
            }
            val tmp = File(rootDir, "index.json.part")
            tmp.writeText(root.toString(), StandardCharsets.UTF_8)
            atomicReplace(tmp, indexFile)
        }
    }

    private fun atomicReplace(source: File, target: File): Boolean {
        return try {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE
            )
            true
        } catch (_: Exception) {
            try {
                Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
                true
            } catch (_: Exception) {
                if (target.exists()) target.delete()
                source.renameTo(target)
            }
        }
    }

    companion object {
        private val HEX_HASH_REGEX = Regex("^[0-9a-f]{64}$")

        fun isStrongEtag(etag: String?): Boolean {
            val t = etag?.trim().orEmpty()
            return t.length >= 2 && t.startsWith("\"") && t.endsWith("\"")
        }

        fun formatBytes(bytes: Long): String {
            val safe = bytes.coerceAtLeast(0L)
            return when {
                safe == 0L -> "0 MB"
                safe < 1024L * 1024L -> {
                    val kb = safe / 1024.0
                    if (kb < 10.0) String.format(Locale.US, "%.1f KB", kb) else String.format(Locale.US, "%.0f KB", kb)
                }
                else -> {
                    val mb = safe / (1024.0 * 1024.0)
                    if (mb < 100.0) String.format(Locale.US, "%.1f MB", mb) else String.format(Locale.US, "%.0f MB", mb)
                }
            }
        }
    }
}
