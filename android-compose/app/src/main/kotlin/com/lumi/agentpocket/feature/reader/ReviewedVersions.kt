package com.lumi.agentpocket

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest

internal data class ReaderVersion(val event: String, val content: String, val file: String, val gateway: String,
    val seenAt: Long, val platform: String, val changedAt: Long?) {
    companion object {
        private val hash = Regex("[0-9a-f]{64}")
        private val uuid = Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")
        fun from(data: JSONObject?): ReaderVersion? {
            data ?: return null
            return ReaderVersion(data.optString("eventId"),data.optString("contentId"),data.optString("fileId"),
                PocketHttp.cleanGatewayId(data.optString("gatewayId")),data.optLong("observedAt"),data.optString("platform"),data.optLong("changedAt").takeIf { it > 0 })
                .takeIf { uuid.matches(it.event) && hash.matches(it.content) && hash.matches(it.file) && it.gateway.isNotEmpty() }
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

internal interface ReviewBodyCache {
    fun read(key: String): String?
    fun write(key: String, text: String)
}

private object ReviewBodyDatabase {
    @Volatile private var opened: SQLiteDatabase? = null
    private fun database(context: Context): SQLiteDatabase = opened ?: synchronized(this) {
            opened ?: SQLiteDatabase.openOrCreateDatabase(File(context.noBackupFilesDir,"reviewed-text-v1.sqlite"), null).also {
                it.rawQuery("PRAGMA secure_delete=ON",null).use { row -> row.moveToFirst() }
                it.execSQL("CREATE TABLE IF NOT EXISTS bodies (key TEXT PRIMARY KEY, text TEXT, bytes INTEGER, seen INTEGER)")
                it.execSQL("CREATE TABLE IF NOT EXISTS bookmarks (file TEXT PRIMARY KEY, event TEXT, seen INTEGER)")
                it.execSQL("DELETE FROM bodies WHERE seen<?",arrayOf(System.currentTimeMillis()-7*86400_000L))
                opened = it
            }
        }

    fun bookmark(context: Context,key: String,mark: String?): String? {
        val db = database(context)
        val now = System.currentTimeMillis()
        if (mark != null) {
            db.execSQL("INSERT OR REPLACE INTO bookmarks VALUES(?,?,?)",arrayOf<Any>(key,mark,now))
            db.execSQL("DELETE FROM bookmarks WHERE file IN (SELECT file FROM bookmarks ORDER BY seen DESC,rowid DESC LIMIT -1 OFFSET 128)")
        }
        return db.rawQuery("SELECT event FROM bookmarks WHERE file=? AND seen>=?",arrayOf(key,(now-7*86400_000L).toString()))
            .use { if (it.moveToFirst()) it.getString(0) else null }
    }

    fun open(context: Context): ReviewBodyCache {
        val db = database(context)
        return object : ReviewBodyCache {
            override fun read(key: String): String? {
                val now = System.currentTimeMillis()
                return db.rawQuery("SELECT text FROM bodies WHERE key=? AND seen>=?",arrayOf(key,(now-7*86400_000L).toString())).use {
                    if (it.moveToFirst()) it.getString(0) else null
                }
            }
            override fun write(key: String, text: String) {
                val bytes = text.toByteArray(Charsets.UTF_8).size
                if (bytes > 160*1024) return
                val now = System.currentTimeMillis()
                db.beginTransaction()
                try {
                    db.execSQL("INSERT OR REPLACE INTO bodies(key,text,bytes,seen) VALUES(?,?,?,?)",arrayOf<Any>(key,text,bytes,now))
                    db.execSQL("DELETE FROM bodies WHERE seen<?",arrayOf(now-7*86400_000L))
                    db.execSQL("DELETE FROM bodies WHERE key IN (SELECT key FROM bodies ORDER BY seen DESC,rowid DESC LIMIT -1 OFFSET 128)")
                    while (android.database.DatabaseUtils.longForQuery(db,"SELECT coalesce(sum(bytes),0) FROM bodies",null) > 4*1024*1024) {
                        db.execSQL("DELETE FROM bodies WHERE key=(SELECT key FROM bodies ORDER BY seen,rowid LIMIT 1)")
                    }
                    db.setTransactionSuccessful()
                } finally { db.endTransaction() }
            }
        }
    }
}

internal class AuthorizedReviewLoader {
    private val lanes = Array(32) { Mutex() }
    suspend fun load(path: String, field: String, event: String?, auth: String, legacyEtag: String?,
        cache: () -> ReviewBodyCache, get: (String,String?) -> PocketHttp.ConditionalResult): PocketHttp.ConditionalResult {
        val selector = event?.let { "&event=$it" }.orEmpty()
        val meta = get("$path&review=meta$selector",if (event == null) legacyEtag else null)
        if (meta.notModified && event == null) return meta
        val envelope = meta.body ?: throw IOException("Reader unavailable")
        val version = ReaderVersion.from(envelope.optJSONObject("review"))
        if (version == null) {
            if (event == null && !envelope.has("review") && (envelope.has(field) || envelope.has("activity") || envelope.has("document"))) return meta
            throw IOException("Review version unavailable")
        }
        if (event != null && version.event != event) throw IOException("Review version changed")
        val checksum = envelope.getString("contentSha256")
        val key = privateReaderHash(version.gateway,auth,field,version.content)
        val lane = lanes[(key.hashCode() and Int.MAX_VALUE) % lanes.size]
        return lane.withLock {
            val available = runCatching { cache() }.getOrNull()
            val reused = runCatching { available?.read(key) }.getOrNull()?.takeIf { RichMediaCacheKey.sha256Hex(it.encodeToByteArray()) == checksum }
            val text = reused ?: run {
                val body = get("$path&review=body&event=${version.event}&contentId=${version.content}",null).body
                    ?: throw IOException("Missing review content")
                if (ReaderVersion.from(body.optJSONObject("review")) != version) throw IOException("Review version changed")
                val content = body.opt(field) as? String ?: throw IOException("Missing reviewed text")
                if (RichMediaCacheKey.sha256Hex(content.encodeToByteArray()) != checksum) throw IOException("Review content changed")
                runCatching { available?.write(key,content) }
                content
            }
            PocketHttp.ConditionalResult(false,"",envelope.put(field,text))
        }
    }
}

private val reviewedContent = AuthorizedReviewLoader()

internal suspend fun readReviewedContent(context: Context, store: PocketStore, path: String, field: String,
    event: String?, legacyEtag: String?): PocketHttp.ConditionalResult {
    val auth = readerCredentialScope(store)
    return reviewedContent.load(path,field,event,auth,legacyEtag,{ ReviewBodyDatabase.open(context) }) { route,etag ->
        if (readerCredentialScope(store) != auth) throw IOException("Pairing changed")
        PocketHttp.requestWithEtag(context,store,route,etag).also {
            if (readerCredentialScope(store) != auth) throw IOException("Pairing changed")
        }
    }
}

internal fun readerCredentialScope(store: PocketStore): String =
    privateReaderHash(PocketHttp.activeAppKey(store),store.get("relay_invite",""))

internal data class ReviewHistory(val events: List<ReaderVersion>,val before: Long?)
internal suspend fun readReviewHistory(ctx: Context, request: ReaderSheetRequest, version: ReaderVersion, before: Long?): ReviewHistory =
    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        PocketStore(ctx).use { store ->
            val route = when(request) {
                is ReaderSheetRequest.MessageMarkdownDoc -> buildMarkdownDocPath(request)
                is ReaderSheetRequest.ToolChildDiff -> buildToolChildDiffPath(request)
            }
            val body = PocketHttp.requestWithEtag(ctx,store,"$route&review=history" + (before?.let { "&before=$it" } ?: ""),null).body
                ?: throw IOException("History unavailable")
            val entries = body.getJSONArray("events")
            ReviewHistory((0 until entries.length()).mapNotNull { ReaderVersion.from(entries.optJSONObject(it)) }
                .filter { it.file == version.file && it.gateway == version.gateway }, body.optLong("nextBefore").takeIf { it > 0 })
        }
    }

internal suspend fun readerBookmark(context: Context, version: ReaderVersion, mark: Boolean): String? =
    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        PocketStore(context).use { store ->
            ReviewBodyDatabase.bookmark(context,privateReaderHash(version.gateway,readerCredentialScope(store),version.file),
                version.event.takeIf { mark })
        }
    }
