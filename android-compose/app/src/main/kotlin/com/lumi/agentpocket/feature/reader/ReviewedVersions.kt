package com.lumi.agentpocket

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale

internal data class ReaderVersion(
    val event: String,
    val content: String,
    val file: String,
    val gateway: String,
    val seenAt: Long,
    val platform: String,
    val changedAt: Long?,
    val previousEvent: String? = null,
    val previousContent: String? = null,
    val previousSha256: String? = null,
    val transfer: String? = null,
    val deltaSavedBytes: Int? = null,
) {
    fun matchesIdentity(other: ReaderVersion?): Boolean = other != null &&
        event == other.event &&
        content == other.content &&
        file == other.file &&
        gateway == other.gateway &&
        seenAt == other.seenAt &&
        platform == other.platform &&
        changedAt == other.changedAt

    companion object {
        internal val hash = Regex("[0-9a-f]{64}")
        private val uuid = Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")
        fun from(data: JSONObject?): ReaderVersion? {
            data ?: return null
            val previousEvent = data.optString("previousEventId").takeIf { uuid.matches(it) }
            val previousContent = data.optString("previousContentId").takeIf { hash.matches(it) }
            val previousSha256 = data.optString("previousSha256").takeIf { hash.matches(it) }
            val transfer = data.optString("transfer").trim().lowercase(Locale.ROOT).takeIf { it.isNotEmpty() }
            val deltaSavedBytes = if (data.has("deltaSavedBytes") && !data.isNull("deltaSavedBytes")) {
                data.optInt("deltaSavedBytes").takeIf { it >= 0 }
            } else {
                null
            }
            return ReaderVersion(
                event = data.optString("eventId"),
                content = data.optString("contentId"),
                file = data.optString("fileId"),
                gateway = PocketHttp.cleanGatewayId(data.optString("gatewayId")),
                seenAt = data.optLong("observedAt"),
                platform = data.optString("platform"),
                changedAt = data.optLong("changedAt").takeIf { it > 0 },
                previousEvent = previousEvent,
                previousContent = previousContent,
                previousSha256 = previousSha256,
                transfer = transfer,
                deltaSavedBytes = deltaSavedBytes,
            ).takeIf {
                uuid.matches(it.event) &&
                    hash.matches(it.content) &&
                    hash.matches(it.file) &&
                    it.gateway.isNotEmpty()
            }
        }
    }
}

internal fun privateReaderHash(vararg parts: String): String {
    val digest = MessageDigest.getInstance("SHA-256")
    for (part in parts) {
        val bytes = part.toByteArray(Charsets.UTF_8)
        digest.update(bytes.size.toString().encodeToByteArray())
        digest.update(':'.code.toByte())
        digest.update(bytes)
    }
    return RichMediaCacheKey.sha256Hex(digest.digest())
}

internal data class CachedReviewBody(
    val contentId: String,
    val text: String
)

internal interface ReviewBodyCache {
    fun read(key: String): String?
    fun write(key: String, text: String)

    fun writeWithFile(
        key: String,
        text: String,
        fileScope: String,
        contentId: String
    ) {
        write(key, text)
    }

    fun latestForFile(fileScope: String): CachedReviewBody? = null
}

private object ReviewBodyDatabase {
    @Volatile private var opened: SQLiteDatabase? = null

    private fun ensureBodiesMigration(db: SQLiteDatabase) {
        val cols = HashSet<String>()
        db.rawQuery("PRAGMA table_info(bodies)", null).use { cursor ->
            val nameIdx = cursor.getColumnIndex("name")
            while (cursor.moveToNext()) {
                if (nameIdx >= 0) cols.add(cursor.getString(nameIdx).lowercase(Locale.ROOT))
            }
        }
        if ("file_id" !in cols) {
            db.execSQL("ALTER TABLE bodies ADD COLUMN file_id TEXT")
        }
        if ("content_id" !in cols) {
            db.execSQL("ALTER TABLE bodies ADD COLUMN content_id TEXT")
        }
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_bodies_file_seen ON bodies(file_id, seen DESC)")
    }

    private fun database(context: Context): SQLiteDatabase = opened ?: synchronized(this) {
        opened ?: SQLiteDatabase.openOrCreateDatabase(File(context.noBackupFilesDir, "reviewed-text-v1.sqlite"), null).also {
            it.rawQuery("PRAGMA secure_delete=ON", null).use { row -> row.moveToFirst() }
            it.execSQL(
                "CREATE TABLE IF NOT EXISTS bodies (" +
                    "key TEXT PRIMARY KEY, text TEXT, bytes INTEGER, seen INTEGER, file_id TEXT, content_id TEXT)"
            )
            ensureBodiesMigration(it)
            it.execSQL("CREATE TABLE IF NOT EXISTS bookmarks (file TEXT PRIMARY KEY, event TEXT, seen INTEGER)")
            it.execSQL("DELETE FROM bodies WHERE seen<?", arrayOf(System.currentTimeMillis() - 7 * 86400_000L))
            opened = it
        }
    }

    fun bookmark(context: Context, key: String, mark: String?): String? {
        val db = database(context)
        val now = System.currentTimeMillis()
        if (mark != null) {
            db.execSQL("INSERT OR REPLACE INTO bookmarks VALUES(?,?,?)", arrayOf<Any>(key, mark, now))
            db.execSQL("DELETE FROM bookmarks WHERE file IN (SELECT file FROM bookmarks ORDER BY seen DESC,rowid DESC LIMIT -1 OFFSET 128)")
        }
        return db.rawQuery("SELECT event FROM bookmarks WHERE file=? AND seen>=?", arrayOf(key, (now - 7 * 86400_000L).toString()))
            .use { if (it.moveToFirst()) it.getString(0) else null }
    }

    fun open(context: Context): ReviewBodyCache {
        val db = database(context)
        return object : ReviewBodyCache {
            override fun read(key: String): String? {
                val now = System.currentTimeMillis()
                return db.rawQuery(
                    "SELECT text FROM bodies WHERE key=? AND seen>=?",
                    arrayOf(key, (now - 7 * 86400_000L).toString())
                ).use {
                    if (it.moveToFirst()) it.getString(0) else null
                }
            }

            override fun write(key: String, text: String) {
                writeRow(key, text, fileScope = "", contentId = "")
            }

            override fun writeWithFile(key: String, text: String, fileScope: String, contentId: String) {
                writeRow(key, text, fileScope = fileScope, contentId = contentId)
            }

            override fun latestForFile(fileScope: String): CachedReviewBody? {
                if (fileScope.isBlank()) return null
                val now = System.currentTimeMillis()
                return db.rawQuery(
                    "SELECT content_id, text FROM bodies " +
                        "WHERE file_id=? AND content_id IS NOT NULL AND content_id != '' AND seen>=? " +
                        "ORDER BY seen DESC, rowid DESC LIMIT 1",
                    arrayOf(fileScope, (now - 7 * 86400_000L).toString())
                ).use { cursor ->
                    if (cursor.moveToFirst()) {
                        val cid = cursor.getString(0).orEmpty()
                        val bodyText = cursor.getString(1)
                        if (ReaderVersion.hash.matches(cid) && bodyText != null) {
                            CachedReviewBody(contentId = cid, text = bodyText)
                        } else {
                            null
                        }
                    } else {
                        null
                    }
                }
            }

            private fun writeRow(key: String, text: String, fileScope: String, contentId: String) {
                val bytes = text.toByteArray(Charsets.UTF_8).size
                if (bytes > 512 * 1024) return
                val now = System.currentTimeMillis()
                db.beginTransaction()
                try {
                    db.execSQL(
                        "INSERT OR REPLACE INTO bodies(key,text,bytes,seen,file_id,content_id) VALUES(?,?,?,?,?,?)",
                        arrayOf<Any>(key, text, bytes, now, fileScope, contentId)
                    )
                    db.execSQL("DELETE FROM bodies WHERE seen<?", arrayOf(now - 7 * 86400_000L))
                    db.execSQL("DELETE FROM bodies WHERE key IN (SELECT key FROM bodies ORDER BY seen DESC,rowid DESC LIMIT -1 OFFSET 128)")
                    while (android.database.DatabaseUtils.longForQuery(db, "SELECT coalesce(sum(bytes),0) FROM bodies", null) > 4 * 1024 * 1024) {
                        db.execSQL("DELETE FROM bodies WHERE key=(SELECT key FROM bodies ORDER BY seen,rowid LIMIT 1)")
                    }
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }
        }
    }
}

internal class AuthorizedReviewLoader {
    private val lanes = Array(32) { Mutex() }

    suspend fun load(
        path: String,
        field: String,
        event: String?,
        auth: String,
        legacyEtag: String?,
        cache: () -> ReviewBodyCache,
        get: (String, String?) -> PocketHttp.ConditionalResult
    ): PocketHttp.ConditionalResult {
        val selector = event?.let { "&event=$it" }.orEmpty()
        val meta = get("$path&review=meta$selector", if (event == null) legacyEtag else null)
        if (meta.notModified && event == null) return meta
        val envelope = meta.body ?: throw IOException("Reader unavailable")
        val version = ReaderVersion.from(envelope.optJSONObject("review"))
        if (version == null) {
            if (event == null && !envelope.has("review") && (envelope.has(field) || envelope.has("activity") || envelope.has("document"))) return meta
            throw IOException("Review version unavailable")
        }
        if (event != null && version.event != event) throw IOException("Review version changed")
        val checksum = envelope.getString("contentSha256")
        val key = privateReaderHash(version.gateway, auth, field, version.content)
        val fileScope = privateReaderHash(version.gateway, auth, field, version.file)
        val lane = lanes[(key.hashCode() and Int.MAX_VALUE) % lanes.size]
        return lane.withLock {
            val available = runCatching { cache() }.getOrNull()
            val reused = runCatching { available?.read(key) }.getOrNull()
                ?.takeIf { RichMediaCacheKey.sha256Hex(it.encodeToByteArray()) == checksum }
            val text = reused ?: run {
                val baseUrl = "$path&review=body&event=${version.event}&contentId=${version.content}"
                val localBase = pickLocalBase(available, version, auth, field, fileScope)
                val viaDeltaOrDirect = if (localBase != null) {
                    tryLoadWithBase(
                        baseUrl = baseUrl,
                        field = field,
                        version = version,
                        checksum = checksum,
                        localBase = localBase,
                        envelope = envelope,
                        available = available,
                        key = key,
                        fileScope = fileScope,
                        get = get
                    )
                } else {
                    null
                }
                viaDeltaOrDirect ?: fetchFullBody(
                    baseUrl = baseUrl,
                    field = field,
                    version = version,
                    checksum = checksum,
                    available = available,
                    key = key,
                    fileScope = fileScope,
                    get = get
                )
            }
            PocketHttp.ConditionalResult(false, "", envelope.put(field, text))
        }
    }

    private fun pickLocalBase(
        available: ReviewBodyCache?,
        version: ReaderVersion,
        auth: String,
        field: String,
        fileScope: String
    ): CachedReviewBody? {
        available ?: return null
        val prevContentId = version.previousContent
        if (prevContentId != null && prevContentId != version.content) {
            val prevKey = privateReaderHash(version.gateway, auth, field, prevContentId)
            val prevText = runCatching { available.read(prevKey) }.getOrNull()
            if (prevText != null) {
                val expectedPrevSha = version.previousSha256
                if (expectedPrevSha == null || LineDeltaPatcher.sha256Hex(prevText) == expectedPrevSha) {
                    return CachedReviewBody(contentId = prevContentId, text = prevText)
                }
            }
        }
        return runCatching { available.latestForFile(fileScope) }.getOrNull()
            ?.takeIf { it.contentId != version.content && ReaderVersion.hash.matches(it.contentId) }
    }

    private fun tryLoadWithBase(
        baseUrl: String,
        field: String,
        version: ReaderVersion,
        checksum: String,
        localBase: CachedReviewBody,
        envelope: JSONObject,
        available: ReviewBodyCache?,
        key: String,
        fileScope: String,
        get: (String, String?) -> PocketHttp.ConditionalResult
    ): String? {
        val deltaUrl = "$baseUrl&baseContentId=${localBase.contentId}"
        val body = try {
            get(deltaUrl, null).body
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (apiError: PocketHttp.ApiError) {
            if (apiError.status == 400) return null
            throw apiError
        } ?: return null

        val reviewObj = body.optJSONObject("review")
        val bodyVersion = ReaderVersion.from(reviewObj)
        if (bodyVersion == null || !bodyVersion.matchesIdentity(version)) {
            throw IOException("Review version changed")
        }

        val transfer = reviewObj?.optString("transfer").orEmpty()
            .ifBlank { body.optString("transfer") }
            .trim()
            .lowercase(Locale.ROOT)
        if (transfer == "delta") {
            val deltaObj = body.optJSONObject("delta") ?: return null
            if (deltaObj.optString("format") != LineDeltaPatcher.FORMAT_LINE_OPS_V1) return null
            val deltaBaseId = deltaObj.optString("baseContentId").trim()
            if (deltaBaseId.isNotEmpty() && deltaBaseId != localBase.contentId) return null
            val deltaTargetSha = deltaObj.optString("targetSha256").trim().lowercase(Locale.ROOT)
            if (deltaTargetSha.isNotEmpty() && deltaTargetSha != checksum.lowercase(Locale.ROOT)) return null

            val reconstructed = LineDeltaPatcher.apply(
                baseText = localBase.text,
                ops = deltaObj.optJSONArray("ops"),
                expectedTargetSha256 = checksum
            ) ?: return null

            runCatching { available?.writeWithFile(key, reconstructed, fileScope, version.content) }
            val fullBytes = reconstructed.toByteArray(Charsets.UTF_8).size
            val deltaBytes = deltaObj.toString().toByteArray(Charsets.UTF_8).size
            val savedBytes = (fullBytes - deltaBytes).coerceAtLeast(0)
            envelope.optJSONObject("review")?.apply {
                put("transfer", "delta")
                put("deltaSavedBytes", savedBytes)
            }
            return reconstructed
        }

        val fullContent = body.opt(field) as? String ?: return null
        if (RichMediaCacheKey.sha256Hex(fullContent.encodeToByteArray()) != checksum) {
            throw IOException("Review content changed")
        }
        runCatching { available?.writeWithFile(key, fullContent, fileScope, version.content) }
        return fullContent
    }

    private fun fetchFullBody(
        baseUrl: String,
        field: String,
        version: ReaderVersion,
        checksum: String,
        available: ReviewBodyCache?,
        key: String,
        fileScope: String,
        get: (String, String?) -> PocketHttp.ConditionalResult
    ): String {
        val body = get(baseUrl, null).body ?: throw IOException("Missing review content")
        val bodyVersion = ReaderVersion.from(body.optJSONObject("review"))
        if (bodyVersion == null || !bodyVersion.matchesIdentity(version)) {
            throw IOException("Review version changed")
        }
        val content = body.opt(field) as? String ?: throw IOException("Missing reviewed text")
        if (RichMediaCacheKey.sha256Hex(content.encodeToByteArray()) != checksum) {
            throw IOException("Review content changed")
        }
        runCatching { available?.writeWithFile(key, content, fileScope, version.content) }
        return content
    }
}

private val reviewedContent = AuthorizedReviewLoader()

internal suspend fun readReviewedContent(
    context: Context,
    store: PocketStore,
    path: String,
    field: String,
    event: String?,
    legacyEtag: String?
): PocketHttp.ConditionalResult {
    val auth = readerCredentialScope(store)
    return reviewedContent.load(path, field, event, auth, legacyEtag, { ReviewBodyDatabase.open(context) }) { route, etag ->
        if (readerCredentialScope(store) != auth) throw IOException("Pairing changed")
        PocketHttp.requestWithEtag(context, store, route, etag).also {
            if (readerCredentialScope(store) != auth) throw IOException("Pairing changed")
        }
    }
}

internal suspend fun readCachedReviewBody(
    context: Context,
    version: ReaderVersion,
    field: String,
    contentId: String,
    expectedSha256: String? = null
): String? = withContext(Dispatchers.IO) {
    if (!ReaderVersion.hash.matches(contentId)) return@withContext null
    runCatching {
        PocketStore(context).use { store ->
            val auth = readerCredentialScope(store)
            val key = privateReaderHash(version.gateway, auth, field, contentId)
            val cached = ReviewBodyDatabase.open(context).read(key) ?: return@use null
            if (expectedSha256 != null && LineDeltaPatcher.sha256Hex(cached) != expectedSha256) {
                null
            } else {
                cached
            }
        }
    }.getOrNull()
}

internal fun readerCredentialScope(store: PocketStore): String =
    privateReaderHash(PocketHttp.activeAppKey(store), store.get("relay_invite", ""))

internal data class ReviewHistory(val events: List<ReaderVersion>, val before: Long?)

internal suspend fun readReviewHistory(
    ctx: Context,
    request: ReaderSheetRequest,
    version: ReaderVersion,
    before: Long?
): ReviewHistory = withContext(Dispatchers.IO) {
    PocketStore(ctx).use { store ->
        val route = when (request) {
            is ReaderSheetRequest.MessageMarkdownDoc -> buildMarkdownDocPath(request)
            is ReaderSheetRequest.ToolChildDiff -> buildToolChildDiffPath(request)
            is ReaderSheetRequest.ProjectBoard -> return@withContext ReviewHistory(emptyList(), null)
        }
        val body = PocketHttp.requestWithEtag(ctx, store, "$route&review=history" + (before?.let { "&before=$it" } ?: ""), null).body
            ?: throw IOException("History unavailable")
        val entries = body.getJSONArray("events")
        ReviewHistory(
            (0 until entries.length()).mapNotNull { ReaderVersion.from(entries.optJSONObject(it)) }
                .filter { it.file == version.file && it.gateway == version.gateway },
            body.optLong("nextBefore").takeIf { it > 0 }
        )
    }
}

internal suspend fun readerBookmark(context: Context, version: ReaderVersion, mark: Boolean): String? =
    withContext(Dispatchers.IO) {
        PocketStore(context).use { store ->
            ReviewBodyDatabase.bookmark(
                context,
                privateReaderHash(version.gateway, readerCredentialScope(store), version.file),
                version.event.takeIf { mark }
            )
        }
    }
