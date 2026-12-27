package com.lumi.agentpocket;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Structured local SQLite cache (Schema v3) for AgentPocket:
 * - Normalized session headers with pinned protection (max 800 headers)
 * - Bounded disk LRU turn skeletons (max 500 rows / 16 MiB) & turn bodies (max 500 rows / 48 MiB, latest 80 msgs/session)
 * - Persistent operations_tbl for receipt recovery & complete terminal state cleanup
 */
public final class PocketStore extends SQLiteOpenHelper implements RouteKvStore {
    private static final int SCHEMA_VERSION = 3;
    static final int BUSY_TIMEOUT_MS = 5000;
    static final String SESSION_CACHE_RETENTION_KEY = "session_cache_retention_days";
    static final int DEFAULT_SESSION_CACHE_RETENTION_DAYS = 14;
    static final int SESSION_CACHE_UNLIMITED_DAYS = 0;
    static final int MAX_SESSION_HEADERS_CACHE = 800;
    static final int MAX_SKELETON_CACHE = 500;
    static final int MAX_BODY_CACHE = 500;
    static final long MAX_BODY_CACHE_BYTES = 48L * 1024L * 1024L;
    static final long MAX_SKELETON_CACHE_BYTES = 16L * 1024L * 1024L;
    static final int MAX_PERSISTED_MESSAGES_PER_SESSION = 80;
    static final int MAX_ARCH_SECTION_CACHE_ENTRIES = 32;
    static final long TERMINAL_OPERATION_RETENTION_MS = 24L * 3600L * 1000L;
    static final long DAY_MS = 86_400_000L;
    private static final int SQLITE_DELETE_BATCH_SIZE = 200;
    private static final String TERMINAL_OPERATION_STATES_SQL =
            "('completed','rejected','cancelled','canceled','expired','withdrawn','skipped')";
    private static final Set<String> TERMINAL_OPERATION_STATES = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "completed", "rejected", "cancelled", "canceled", "expired", "withdrawn", "skipped"
    )));
    private volatile int configuredBusyTimeoutMs = 0;

    static final class CacheRowMeta {
        final String sessionId;
        final long updatedMs;
        final long sizeBytes;
        final boolean pinned;

        CacheRowMeta(String sessionId, long updatedMs, long sizeBytes, boolean pinned) {
            this.sessionId = sessionId;
            this.updatedMs = updatedMs;
            this.sizeBytes = Math.max(0L, sizeBytes);
            this.pinned = pinned;
        }
    }

    static int extractSessionPinnedFlag(JSONObject session) {
        return session != null && session.optBoolean("pinned", false) ? 1 : 0;
    }

    static List<JSONObject> selectProtectedSessionHeaders(List<JSONObject> sessions, int maxHeaders) {
        ArrayList<JSONObject> out = new ArrayList<>();
        if (sessions == null || sessions.isEmpty()) return out;
        int safeCap = Math.max(1, maxHeaders);
        ArrayList<JSONObject> sorted = new ArrayList<>();
        for (JSONObject s : sessions) {
            if (s != null) sorted.add(s);
        }
        Collections.sort(sorted, new Comparator<JSONObject>() {
            @Override
            public int compare(JSONObject a, JSONObject b) {
                int pinCmp = Integer.compare(extractSessionPinnedFlag(b), extractSessionPinnedFlag(a));
                if (pinCmp != 0) return pinCmp;
                long aMs = a.optLong("timestampMs", PocketModels.parseIsoMs(a.optString("updatedAt", "")));
                long bMs = b.optLong("timestampMs", PocketModels.parseIsoMs(b.optString("updatedAt", "")));
                return Long.compare(bMs, aMs);
            }
        });
        int keep = Math.min(safeCap, sorted.size());
        for (int i = 0; i < keep; i++) {
            out.add(sorted.get(i));
        }
        return out;
    }

    static List<String> selectCacheIdsToEvict(
            List<CacheRowMeta> rows,
            long nowMs,
            int retentionDays,
            int maxRows,
            long maxBytes
    ) {
        ArrayList<String> evicted = new ArrayList<>();
        if (rows == null || rows.isEmpty()) return evicted;
        int safeMaxRows = Math.max(1, maxRows);
        long safeMaxBytes = Math.max(1L, maxBytes);
        long cutoff = computeSessionCacheCutoffMs(nowMs, retentionDays);

        ArrayList<CacheRowMeta> survivors = new ArrayList<>(rows.size());
        long totalBytes = 0L;
        for (CacheRowMeta row : rows) {
            if (row == null || row.sessionId == null) continue;
            if (cutoff >= 0L && !row.pinned && row.updatedMs < cutoff) {
                evicted.add(row.sessionId);
            } else {
                survivors.add(row);
                totalBytes += row.sizeBytes;
            }
        }
        if (survivors.size() <= safeMaxRows && totalBytes <= safeMaxBytes) {
            return evicted;
        }
        // Evict oldest unpinned rows first; only evict oldest pinned rows if hard row/byte cap still exceeded.
        Collections.sort(survivors, new Comparator<CacheRowMeta>() {
            @Override
            public int compare(CacheRowMeta a, CacheRowMeta b) {
                if (a.pinned != b.pinned) {
                    return a.pinned ? 1 : -1;
                }
                int cmpTime = Long.compare(a.updatedMs, b.updatedMs);
                if (cmpTime != 0) return cmpTime;
                return a.sessionId.compareTo(b.sessionId);
            }
        });
        int remainingRows = survivors.size();
        for (CacheRowMeta candidate : survivors) {
            if (remainingRows <= safeMaxRows && totalBytes <= safeMaxBytes) {
                break;
            }
            evicted.add(candidate.sessionId);
            remainingRows--;
            totalBytes -= candidate.sizeBytes;
        }
        return evicted;
    }

    static JSONObject capSessionMessagesPayload(JSONObject payload) {
        return capSessionMessagesPayload(payload, MAX_PERSISTED_MESSAGES_PER_SESSION);
    }

    static JSONObject capSessionMessagesPayload(JSONObject payload, int maxMessages) {
        if (payload == null) return new JSONObject();
        int safeMax = Math.max(1, maxMessages);
        JSONArray messages = payload.optJSONArray("messages");
        if (messages == null || messages.length() <= safeMax) {
            return payload;
        }
        JSONObject capped = new JSONObject();
        Iterator<String> keys = payload.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            if ("messages".equals(key)) continue;
            try {
                capped.put(key, payload.get(key));
            } catch (Exception ignored) {
            }
        }
        int startIdx = messages.length() - safeMax;
        JSONArray tail = new JSONArray();
        for (int i = startIdx; i < messages.length(); i++) {
            try {
                tail.put(messages.get(i));
            } catch (Exception ignored) {
            }
        }
        try {
            capped.put("messages", tail);
            capped.put("hasMore", true);
            capped.put("truncatedOnDisk", true);

            String existingNextBefore = payload.isNull("nextBefore")
                    ? ""
                    : payload.optString("nextBefore", "").trim();
            JSONObject oldestKept = messages.optJSONObject(startIdx);
            String oldestCursor = extractMessageCursor(oldestKept);
            String oldestId = oldestKept == null || oldestKept.isNull("id")
                    ? ""
                    : oldestKept.optString("id", "").trim();

            if (!oldestCursor.isEmpty()) {
                capped.put("nextBefore", oldestCursor);
            } else if (!existingNextBefore.isEmpty()) {
                capped.put("nextBefore", existingNextBefore);
            } else if (!oldestId.isEmpty()) {
                capped.put("nextBefore", oldestId);
            }
        } catch (Exception ignored) {
        }
        return capped;
    }

    private static String extractMessageCursor(JSONObject msg) {
        if (msg == null) return "";
        String[] fields = new String[]{"cursor", "beforeCursor", "nextBefore"};
        for (String field : fields) {
            if (!msg.isNull(field)) {
                String value = msg.optString(field, "").trim();
                if (!value.isEmpty()) return value;
            }
        }
        return "";
    }

    static boolean isTerminalOperationState(String state) {
        if (state == null) return false;
        return TERMINAL_OPERATION_STATES.contains(state.trim().toLowerCase(Locale.ROOT));
    }

    static boolean isDraftValueEmpty(String raw) {
        if (raw == null) return true;
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) return true;
        if (!trimmed.startsWith("{")) return false;
        try {
            JSONObject obj = new JSONObject(trimmed);
            String text = obj.isNull("text") ? "" : obj.optString("text", "").trim();
            String pendingOp = obj.isNull("pendingOperationId") ? "" : obj.optString("pendingOperationId", "").trim();
            return text.isEmpty() && pendingOp.isEmpty();
        } catch (Exception ignored) {
            return false;
        }
    }

    static List<String> selectOrphanKvKeysToPrune(Map<String, String> kvEntries, Set<String> activeSessionIds) {
        ArrayList<String> toDelete = new ArrayList<>();
        if (kvEntries == null || kvEntries.isEmpty() || activeSessionIds == null || activeSessionIds.isEmpty()) {
            return toDelete;
        }
        for (Map.Entry<String, String> entry : kvEntries.entrySet()) {
            String key = entry.getKey();
            if (key == null) continue;
            if (key.startsWith("send_mode:")) {
                String sid = key.substring("send_mode:".length());
                if (!activeSessionIds.contains(sid)) toDelete.add(key);
            } else if (key.startsWith("map_cam:")) {
                String sid = key.substring("map_cam:".length());
                if (!activeSessionIds.contains(sid)) toDelete.add(key);
            } else if (key.startsWith("agent_msgs:")) {
                String sid = key.substring("agent_msgs:".length());
                if (!activeSessionIds.contains(sid)) toDelete.add(key);
            } else if (key.startsWith("draft:")) {
                String sid = key.substring("draft:".length());
                if (!activeSessionIds.contains(sid) && isDraftValueEmpty(entry.getValue())) {
                    toDelete.add(key);
                }
            }
        }
        return toDelete;
    }

    static List<String> selectArchSectionKeysToPrune(List<String> archKeysNewestFirst, int maxEntries) {
        ArrayList<String> toDelete = new ArrayList<>();
        if (archKeysNewestFirst == null || archKeysNewestFirst.isEmpty()) return toDelete;
        int safeMax = Math.max(0, maxEntries);
        int kept = 0;
        for (String key : archKeysNewestFirst) {
            if (key == null) continue;
            if (!key.startsWith("arch_section_v1:") && !key.startsWith("arch_section:")) continue;
            if (kept < safeMax) {
                kept++;
            } else {
                toDelete.add(key);
            }
        }
        return toDelete;
    }

    static int normalizeSessionCacheRetentionDays(int days) {
        if (days <= 0) return SESSION_CACHE_UNLIMITED_DAYS;
        if (days == 7 || days == 14 || days == 30) return days;
        return DEFAULT_SESSION_CACHE_RETENTION_DAYS;
    }

    static int normalizeSessionCacheRetentionDays(String raw) {
        if (raw == null) return DEFAULT_SESSION_CACHE_RETENTION_DAYS;
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) return DEFAULT_SESSION_CACHE_RETENTION_DAYS;
        try {
            return normalizeSessionCacheRetentionDays(Integer.parseInt(trimmed));
        } catch (NumberFormatException ignored) {
            return DEFAULT_SESSION_CACHE_RETENTION_DAYS;
        }
    }

    static long computeSessionCacheCutoffMs(long nowMs, int retentionDays) {
        int normalized = normalizeSessionCacheRetentionDays(retentionDays);
        if (normalized <= 0) return -1L;
        return Math.max(0L, nowMs - normalized * DAY_MS);
    }

    final String hostId;

    PocketStore(Context context) {
        this(context, PairedHostRegistry.activeId(context));
    }

    PocketStore(Context context, String hostId) {
        super(context, PairedHostRegistry.database(hostId), null, SCHEMA_VERSION);
        this.hostId = hostId;
        setWriteAheadLoggingEnabled(true);
    }

    int getConfiguredBusyTimeoutMs() {
        return configuredBusyTimeoutMs;
    }

    private void configureBusyTimeout(SQLiteDatabase db) {
        if (db == null) return;
        try (Cursor c = db.rawQuery("PRAGMA busy_timeout = " + BUSY_TIMEOUT_MS, null)) {
            if (c != null && c.moveToFirst()) {
                configuredBusyTimeoutMs = c.getInt(0);
            }
        }
    }

    @Override
    public void onConfigure(SQLiteDatabase db) {
        super.onConfigure(db);
        configureBusyTimeout(db);
    }

    @Override
    public void onOpen(SQLiteDatabase db) {
        super.onOpen(db);
        configureBusyTimeout(db);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE cache(k TEXT PRIMARY KEY, v TEXT NOT NULL)");
        db.execSQL("CREATE TABLE fridge_outbox(id TEXT PRIMARY KEY, body TEXT NOT NULL, state TEXT NOT NULL, error TEXT NOT NULL)");
        createV2Tables(db);
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        if (oldVersion < 2) {
            createV2Tables(db);
        }
        if (oldVersion < 3) {
            ensureSessionsPinnedColumn(db);
        }
    }

    private void createV2Tables(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS sessions_tbl(id TEXT PRIMARY KEY, agent TEXT NOT NULL, project_id TEXT NOT NULL, updated_ms INTEGER NOT NULL, pinned INTEGER NOT NULL DEFAULT 0, payload_json TEXT NOT NULL)");
        db.execSQL("CREATE TABLE IF NOT EXISTS turn_skeletons_tbl(session_id TEXT PRIMARY KEY, total_turns INTEGER NOT NULL, updated_ms INTEGER NOT NULL, skeleton_json TEXT NOT NULL)");
        db.execSQL("CREATE TABLE IF NOT EXISTS turn_bodies_tbl(session_id TEXT PRIMARY KEY, updated_ms INTEGER NOT NULL, body_json TEXT NOT NULL)");
        db.execSQL("CREATE TABLE IF NOT EXISTS operations_tbl(operation_id TEXT PRIMARY KEY, session_id TEXT NOT NULL, state TEXT NOT NULL, payload_json TEXT NOT NULL, updated_ms INTEGER NOT NULL)");
    }

    private void ensureSessionsPinnedColumn(SQLiteDatabase db) {
        boolean hasPinned = false;
        try (Cursor c = db.rawQuery("PRAGMA table_info(sessions_tbl)", null)) {
            int nameIdx = c.getColumnIndex("name");
            while (c.moveToNext()) {
                String col = nameIdx >= 0 ? c.getString(nameIdx) : c.getString(1);
                if ("pinned".equalsIgnoreCase(col)) {
                    hasPinned = true;
                    break;
                }
            }
        }
        if (!hasPinned) {
            db.execSQL("ALTER TABLE sessions_tbl ADD COLUMN pinned INTEGER NOT NULL DEFAULT 0");
            // Best-effort backfill of pinned flag from existing payload_json so post-upgrade cold start preserves pins.
            try (Cursor c = db.rawQuery("SELECT id, payload_json FROM sessions_tbl", null)) {
                ContentValues cv = new ContentValues();
                while (c.moveToNext()) {
                    String id = c.getString(0);
                    String raw = c.getString(1);
                    if (id == null || raw == null || !raw.contains("pinned")) continue;
                    try {
                        if (new JSONObject(raw).optBoolean("pinned", false)) {
                            cv.clear();
                            cv.put("pinned", 1);
                            db.update("sessions_tbl", cv, "id=?", new String[]{id});
                        }
                    } catch (Exception ignored) {
                    }
                }
            } catch (Exception ignored) {
            }
        }
    }

    @Override
    public String hostId() {
        return hostId != null ? hostId : "default";
    }

    @Override
    public Object lock() {
        return this;
    }

    @Override
    public synchronized String get(String key, String fallback) {
        try (Cursor c = getReadableDatabase().rawQuery("SELECT v FROM cache WHERE k=?", new String[]{key})) {
            return c.moveToFirst() ? c.getString(0) : fallback;
        }
    }

    @Override
    public synchronized void put(String key, String value) {
        ContentValues v = new ContentValues();
        v.put("k", key);
        v.put("v", value);
        getWritableDatabase().insertWithOnConflict("cache", null, v, SQLiteDatabase.CONFLICT_REPLACE);
    }

    @Override
    public synchronized void putAll(Map<String, String> entries) {
        if (entries == null || entries.isEmpty()) return;
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            ContentValues v = new ContentValues();
            for (Map.Entry<String, String> entry : entries.entrySet()) {
                if (entry.getKey() == null || entry.getValue() == null) continue;
                v.clear();
                v.put("k", entry.getKey());
                v.put("v", entry.getValue());
                db.insertWithOnConflict("cache", null, v, SQLiteDatabase.CONFLICT_REPLACE);
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    // ---- Normalized Sessions Cache (Cold Start Frame 1) ----
    synchronized JSONArray cachedSessions() {
        JSONArray arr = new JSONArray();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT payload_json FROM sessions_tbl ORDER BY pinned DESC, updated_ms DESC LIMIT " + MAX_SESSION_HEADERS_CACHE,
                null
        )) {
            while (c.moveToNext()) {
                try {
                    arr.put(new JSONObject(c.getString(0)));
                } catch (Exception ignored) {
                }
            }
        }
        if (arr.length() > 0 || !get("agent_sessions_sync", "").isEmpty()) return arr;
        // Read the v1 blob only until the first normalized directory snapshot.
        try {
            return new JSONArray(get("agent_sessions", "[]"));
        } catch (Exception e) {
            return new JSONArray();
        }
    }

    synchronized void saveSessions(JSONArray sessions) {
        if (sessions == null) return;
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            db.delete("sessions_tbl", null, null);
            for (int i = 0; i < sessions.length(); i++) {
                JSONObject s = sessions.optJSONObject(i);
                if (s == null) continue;
                String id = s.optString("id", "");
                if (id.isEmpty()) continue;
                ContentValues v = new ContentValues();
                v.put("id", id);
                v.put("agent", s.optString("agent", "codex"));
                v.put("project_id", PocketModels.inferProjectMeta(s)[0]);
                v.put("updated_ms", s.optLong("timestampMs", PocketModels.parseIsoMs(s.optString("updatedAt", ""))));
                v.put("pinned", extractSessionPinnedFlag(s));
                v.put("payload_json", s.toString());
                db.insertWithOnConflict("sessions_tbl", null, v, SQLiteDatabase.CONFLICT_REPLACE);
            }
            if (sessions.length() > MAX_SESSION_HEADERS_CACHE) {
                pruneSessionHeadersTable(db, MAX_SESSION_HEADERS_CACHE);
            }
            put("agent_sessions_sync", Long.toString(System.currentTimeMillis()));
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    /**
     * Non-destructive merge for background/foreground liveWatch prewarm polls (e.g. top-40 recent sessions).
     * Updates hot session headers without erasing older paginated rows already cached on disk.
     */
    synchronized void upsertSessions(JSONArray sessions) {
        if (sessions == null || sessions.length() == 0) return;
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            for (int i = 0; i < sessions.length(); i++) {
                JSONObject s = sessions.optJSONObject(i);
                if (s == null) continue;
                String id = s.optString("id", "");
                if (id.isEmpty()) continue;
                ContentValues v = new ContentValues();
                v.put("id", id);
                v.put("agent", s.optString("agent", "codex"));
                v.put("project_id", PocketModels.inferProjectMeta(s)[0]);
                v.put("updated_ms", s.optLong("timestampMs", PocketModels.parseIsoMs(s.optString("updatedAt", ""))));
                v.put("pinned", extractSessionPinnedFlag(s));
                v.put("payload_json", s.toString());
                db.insertWithOnConflict("sessions_tbl", null, v, SQLiteDatabase.CONFLICT_REPLACE);
            }
            pruneSessionHeadersTable(db, MAX_SESSION_HEADERS_CACHE);
            put("agent_sessions_sync", Long.toString(System.currentTimeMillis()));
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    private void pruneSessionHeadersTable(SQLiteDatabase db, int maxHeaders) {
        int safeCap = Math.max(1, maxHeaders);
        db.execSQL(
                "DELETE FROM sessions_tbl WHERE id NOT IN (" +
                "SELECT id FROM sessions_tbl ORDER BY pinned DESC, updated_ms DESC LIMIT " + safeCap + ")"
        );
    }

    synchronized long sessionsSyncTimestampMs() {
        try {
            return Long.parseLong(get("agent_sessions_sync", "0"));
        } catch (NumberFormatException ignored) {
            return 0L;
        }
    }

    // ---- Session Cache Retention Policy (ISS-272 / P-3EI: bounded LRU + pinned protection + orphan cleanup) ----
    synchronized int getSessionCacheRetentionDays() {
        return normalizeSessionCacheRetentionDays(
                get(SESSION_CACHE_RETENTION_KEY, Integer.toString(DEFAULT_SESSION_CACHE_RETENTION_DAYS))
        );
    }

    synchronized int setSessionCacheRetentionDays(int days) {
        int normalized = normalizeSessionCacheRetentionDays(days);
        put(SESSION_CACHE_RETENTION_KEY, Integer.toString(normalized));
        pruneUnusedSessionCaches(System.currentTimeMillis(), normalized);
        return normalized;
    }

    synchronized int cachedSessionBodyCount() {
        try (Cursor c = getReadableDatabase().rawQuery("SELECT COUNT(*) FROM turn_bodies_tbl", null)) {
            return c.moveToFirst() ? c.getInt(0) : 0;
        } catch (Exception ignored) {
            return 0;
        }
    }

    synchronized void pruneUnusedSessionCaches() {
        pruneUnusedSessionCaches(System.currentTimeMillis(), getSessionCacheRetentionDays());
    }

    synchronized void pruneUnusedSessionCaches(long nowMs, int retentionDays) {
        SQLiteDatabase db = getWritableDatabase();
        pruneSessionHeadersTable(db, MAX_SESSION_HEADERS_CACHE);
        pruneSessionCacheTable(
                db,
                "turn_skeletons_tbl",
                "skeleton_json",
                MAX_SKELETON_CACHE,
                MAX_SKELETON_CACHE_BYTES,
                nowMs,
                retentionDays
        );
        pruneSessionCacheTable(
                db,
                "turn_bodies_tbl",
                "body_json",
                MAX_BODY_CACHE,
                MAX_BODY_CACHE_BYTES,
                nowMs,
                retentionDays
        );
        pruneTerminalOperations(db, nowMs);
        pruneOrphanKvAndArchCache(db);
    }

    private void pruneSessionCacheTable(
            SQLiteDatabase db,
            String table,
            String jsonCol,
            int maxRows,
            long maxBytes,
            long nowMs,
            int retentionDays
    ) {
        ArrayList<CacheRowMeta> rows = new ArrayList<>();
        String sql = "SELECT t.session_id, t.updated_ms, COALESCE(LENGTH(CAST(t." + jsonCol + " AS BLOB)), 0), COALESCE(s.pinned, 0) " +
                "FROM " + table + " t LEFT JOIN sessions_tbl s ON s.id = t.session_id";
        try (Cursor c = db.rawQuery(sql, null)) {
            while (c.moveToNext()) {
                rows.add(new CacheRowMeta(
                        c.getString(0),
                        c.getLong(1),
                        c.getLong(2),
                        c.getInt(3) != 0
                ));
            }
        }
        List<String> toEvict = selectCacheIdsToEvict(rows, nowMs, retentionDays, maxRows, maxBytes);
        deleteByIdBatches(db, table, "session_id", toEvict);
    }

    private void pruneTerminalOperations(SQLiteDatabase db, long nowMs) {
        long cutoff = Math.max(0L, nowMs - TERMINAL_OPERATION_RETENTION_MS);
        db.delete(
                "operations_tbl",
                "LOWER(state) IN " + TERMINAL_OPERATION_STATES_SQL + " AND updated_ms < ?",
                new String[]{Long.toString(cutoff)}
        );
    }

    private void pruneOrphanKvAndArchCache(SQLiteDatabase db) {
        HashSet<String> activeIds = new HashSet<>();
        int sessionRows = 0;
        try (Cursor c = db.rawQuery("SELECT id FROM sessions_tbl", null)) {
            while (c.moveToNext()) {
                String id = c.getString(0);
                if (id != null && !id.isEmpty()) {
                    activeIds.add(id);
                    sessionRows++;
                }
            }
        }
        if (sessionRows > 0) {
            try (Cursor c = db.rawQuery(
                    "SELECT DISTINCT session_id FROM operations_tbl WHERE LOWER(state) NOT IN " + TERMINAL_OPERATION_STATES_SQL,
                    null
            )) {
                while (c.moveToNext()) {
                    String sid = c.getString(0);
                    if (sid != null && !sid.isEmpty()) activeIds.add(sid);
                }
            }
            Map<String, String> candidates = new LinkedHashMap<>();
            try (Cursor c = db.rawQuery(
                    "SELECT k, CASE WHEN k LIKE 'draft:%' THEN v ELSE '' END FROM cache " +
                    "WHERE k LIKE 'send_mode:%' OR k LIKE 'map_cam:%' OR k LIKE 'agent_msgs:%' OR k LIKE 'draft:%'",
                    null
            )) {
                while (c.moveToNext()) {
                    candidates.put(c.getString(0), c.getString(1));
                }
            }
            List<String> orphanKeys = selectOrphanKvKeysToPrune(candidates, activeIds);
            deleteByIdBatches(db, "cache", "k", orphanKeys);
        }

        ArrayList<String> archKeys = new ArrayList<>();
        try (Cursor c = db.rawQuery(
                "SELECT k FROM cache WHERE k LIKE 'arch_section_v1:%' OR k LIKE 'arch_section:%' ORDER BY rowid DESC",
                null
        )) {
            while (c.moveToNext()) {
                archKeys.add(c.getString(0));
            }
        }
        List<String> staleArchKeys = selectArchSectionKeysToPrune(archKeys, MAX_ARCH_SECTION_CACHE_ENTRIES);
        deleteByIdBatches(db, "cache", "k", staleArchKeys);
    }

    private void deleteByIdBatches(SQLiteDatabase db, String table, String idCol, List<String> ids) {
        if (ids == null || ids.isEmpty()) return;
        db.beginTransaction();
        try {
            int total = ids.size();
            for (int start = 0; start < total; start += SQLITE_DELETE_BATCH_SIZE) {
                int end = Math.min(total, start + SQLITE_DELETE_BATCH_SIZE);
                int count = end - start;
                StringBuilder placeholders = new StringBuilder(count * 2);
                String[] args = new String[count];
                for (int i = 0; i < count; i++) {
                    if (i > 0) placeholders.append(',');
                    placeholders.append('?');
                    args[i] = ids.get(start + i);
                }
                db.delete(table, idCol + " IN (" + placeholders + ")", args);
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    private void touchSessionCacheRow(String table, String sessionId, long nowMs) {
        try {
            ContentValues v = new ContentValues();
            v.put("updated_ms", nowMs);
            getWritableDatabase().update(table, v, "session_id=?", new String[]{sessionId});
        } catch (Exception ignored) {
        }
    }

    // ---- L1 Map Skeleton Cache (retention-window + row/byte budget cap) ----
    synchronized JSONObject cachedSessionMap(String sessionId) {
        String raw = null;
        try (Cursor c = getReadableDatabase().rawQuery("SELECT skeleton_json FROM turn_skeletons_tbl WHERE session_id=?", new String[]{sessionId})) {
            if (c.moveToFirst()) raw = c.getString(0);
        } catch (Exception ignored) {
        }
        if (raw != null) {
            touchSessionCacheRow("turn_skeletons_tbl", sessionId, System.currentTimeMillis());
            try {
                return new JSONObject(raw);
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    synchronized void saveSessionMap(String sessionId, JSONObject mapJson) {
        long nowMs = System.currentTimeMillis();
        SQLiteDatabase db = getWritableDatabase();
        ContentValues v = new ContentValues();
        v.put("session_id", sessionId);
        v.put("total_turns", mapJson.optInt("totalTurns", 0));
        v.put("updated_ms", nowMs);
        v.put("skeleton_json", mapJson.toString());
        db.insertWithOnConflict("turn_skeletons_tbl", null, v, SQLiteDatabase.CONFLICT_REPLACE);
        pruneSessionCacheTable(
                db,
                "turn_skeletons_tbl",
                "skeleton_json",
                MAX_SKELETON_CACHE,
                MAX_SKELETON_CACHE_BYTES,
                nowMs,
                getSessionCacheRetentionDays()
        );
    }

    // ---- L2 Session Messages Body Cache (retention-window + row/byte budget cap + latest-80 cap) ----
    synchronized JSONObject cachedSessionMessages(String sessionId) {
        String raw = null;
        try (Cursor c = getReadableDatabase().rawQuery("SELECT body_json FROM turn_bodies_tbl WHERE session_id=?", new String[]{sessionId})) {
            if (c.moveToFirst()) raw = c.getString(0);
        } catch (Exception ignored) {
        }
        if (raw != null) {
            long nowMs = System.currentTimeMillis();
            touchSessionCacheRow("turn_bodies_tbl", sessionId, nowMs);
            touchSessionCacheRow("turn_skeletons_tbl", sessionId, nowMs);
            try {
                return new JSONObject(raw);
            } catch (Exception ignored) {
            }
        }
        try {
            return new JSONObject(get("agent_msgs:" + sessionId, "{\"messages\":[],\"nextBefore\":null,\"latestEventId\":\"\"}"));
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    synchronized void saveSessionMessages(String sessionId, JSONObject payload) {
        long nowMs = System.currentTimeMillis();
        JSONObject persisted = capSessionMessagesPayload(payload, MAX_PERSISTED_MESSAGES_PER_SESSION);
        SQLiteDatabase db = getWritableDatabase();
        ContentValues v = new ContentValues();
        v.put("session_id", sessionId);
        v.put("updated_ms", nowMs);
        v.put("body_json", persisted.toString());
        db.insertWithOnConflict("turn_bodies_tbl", null, v, SQLiteDatabase.CONFLICT_REPLACE);
        pruneSessionCacheTable(
                db,
                "turn_bodies_tbl",
                "body_json",
                MAX_BODY_CACHE,
                MAX_BODY_CACHE_BYTES,
                nowMs,
                getSessionCacheRetentionDays()
        );
    }

    // ---- Persistent Operations / Receipt Ledger (uncertain recovery across restart) ----
    synchronized void upsertOperation(String operationId, String sessionId, String state, JSONObject payload) {
        long nowMs = System.currentTimeMillis();
        ContentValues v = new ContentValues();
        v.put("operation_id", operationId);
        v.put("session_id", sessionId);
        v.put("state", state);
        v.put("payload_json", payload.toString());
        v.put("updated_ms", nowMs);
        SQLiteDatabase db = getWritableDatabase();
        db.insertWithOnConflict("operations_tbl", null, v, SQLiteDatabase.CONFLICT_REPLACE);
        pruneTerminalOperations(db, nowMs);
    }

    synchronized ArrayList<JSONObject> pendingOperations(String sessionId) {
        ArrayList<JSONObject> out = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT payload_json FROM operations_tbl WHERE session_id=? AND state IN ('sending','accepted','queued','applied','uncertain','failed') ORDER BY updated_ms ASC",
                new String[]{sessionId})) {
            while (c.moveToNext()) {
                try {
                    out.add(new JSONObject(c.getString(0)));
                } catch (Exception ignored) {
                }
            }
        }
        return out;
    }

    JSONObject cachedTimeline() {
        try {
            String raw = get("agent_timeline", "");
            return raw.isEmpty() ? null : new JSONObject(raw);
        } catch (Exception e) {
            return null;
        }
    }

    void saveTimeline(JSONObject timeline) {
        if (timeline != null) put("agent_timeline", timeline.toString());
    }

    static String fact(JSONObject o, String key) {
        return o == null || o.isNull(key) ? "" : o.optString(key, "");
    }
}
