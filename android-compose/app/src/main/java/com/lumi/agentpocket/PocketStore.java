package com.lumi.agentpocket;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.Map;

/**
 * Structured local SQLite cache (Schema v2) for AgentPocket v0.3:
 * - Normalized session headers (0ms cold-start bubbles)
 * - LRU-capped turn skeletons (max 30 sessions) & turn bodies (max 5 sessions)
 * - Persistent operations_tbl for 6-state receipt recovery & uncertain polling
 */
public final class PocketStore extends SQLiteOpenHelper {
    private static final int SCHEMA_VERSION = 2;
    static final int BUSY_TIMEOUT_MS = 5000;
    static final String SESSION_CACHE_RETENTION_KEY = "session_cache_retention_days";
    static final int DEFAULT_SESSION_CACHE_RETENTION_DAYS = 14;
    static final int SESSION_CACHE_UNLIMITED_DAYS = 0;
    static final int MAX_SESSION_HEADERS_CACHE = 300;
    static final int MAX_SKELETON_CACHE = 500;
    static final int MAX_BODY_CACHE = 500;
    static final long DAY_MS = 86_400_000L;
    private volatile int configuredBusyTimeoutMs = 0;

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
    }

    private void createV2Tables(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS sessions_tbl(id TEXT PRIMARY KEY, agent TEXT NOT NULL, project_id TEXT NOT NULL, updated_ms INTEGER NOT NULL, payload_json TEXT NOT NULL)");
        db.execSQL("CREATE TABLE IF NOT EXISTS turn_skeletons_tbl(session_id TEXT PRIMARY KEY, total_turns INTEGER NOT NULL, updated_ms INTEGER NOT NULL, skeleton_json TEXT NOT NULL)");
        db.execSQL("CREATE TABLE IF NOT EXISTS turn_bodies_tbl(session_id TEXT PRIMARY KEY, updated_ms INTEGER NOT NULL, body_json TEXT NOT NULL)");
        db.execSQL("CREATE TABLE IF NOT EXISTS operations_tbl(operation_id TEXT PRIMARY KEY, session_id TEXT NOT NULL, state TEXT NOT NULL, payload_json TEXT NOT NULL, updated_ms INTEGER NOT NULL)");
    }

    synchronized String get(String key, String fallback) {
        try (Cursor c = getReadableDatabase().rawQuery("SELECT v FROM cache WHERE k=?", new String[]{key})) {
            return c.moveToFirst() ? c.getString(0) : fallback;
        }
    }

    synchronized void put(String key, String value) {
        ContentValues v = new ContentValues();
        v.put("k", key);
        v.put("v", value);
        getWritableDatabase().insertWithOnConflict("cache", null, v, SQLiteDatabase.CONFLICT_REPLACE);
    }

    synchronized void putAll(Map<String, String> entries) {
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
        try (Cursor c = getReadableDatabase().rawQuery("SELECT payload_json FROM sessions_tbl ORDER BY updated_ms DESC LIMIT " + MAX_SESSION_HEADERS_CACHE, null)) {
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
                v.put("payload_json", s.toString());
                db.insertWithOnConflict("sessions_tbl", null, v, SQLiteDatabase.CONFLICT_REPLACE);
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
                v.put("payload_json", s.toString());
                db.insertWithOnConflict("sessions_tbl", null, v, SQLiteDatabase.CONFLICT_REPLACE);
            }
            put("agent_sessions_sync", Long.toString(System.currentTimeMillis()));
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    synchronized long sessionsSyncTimestampMs() {
        try {
            return Long.parseLong(get("agent_sessions_sync", "0"));
        } catch (NumberFormatException ignored) {
            return 0L;
        }
    }

    // ---- Session Cache Retention Policy (ISS-272: unused-age pruning + generous safety cap) ----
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
        pruneSessionCacheTable(db, "turn_skeletons_tbl", MAX_SKELETON_CACHE, nowMs, retentionDays);
        pruneSessionCacheTable(db, "turn_bodies_tbl", MAX_BODY_CACHE, nowMs, retentionDays);
    }

    private void pruneSessionCacheTable(SQLiteDatabase db, String table, int maxRows, long nowMs, int retentionDays) {
        long cutoff = computeSessionCacheCutoffMs(nowMs, retentionDays);
        if (cutoff >= 0L) {
            db.delete(table, "updated_ms < ?", new String[]{Long.toString(cutoff)});
        }
        db.execSQL(
                "DELETE FROM " + table +
                " WHERE session_id NOT IN (SELECT session_id FROM " + table +
                " ORDER BY updated_ms DESC LIMIT " + maxRows + ")"
        );
    }

    private void touchSessionCacheRow(String table, String sessionId, long nowMs) {
        try {
            ContentValues v = new ContentValues();
            v.put("updated_ms", nowMs);
            getWritableDatabase().update(table, v, "session_id=?", new String[]{sessionId});
        } catch (Exception ignored) {
        }
    }

    // ---- L1 Map Skeleton Cache (retention-window + safety cap) ----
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
        pruneSessionCacheTable(db, "turn_skeletons_tbl", MAX_SKELETON_CACHE, nowMs, getSessionCacheRetentionDays());
    }

    // ---- L2 Session Messages Body Cache (retention-window + safety cap) ----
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
        SQLiteDatabase db = getWritableDatabase();
        ContentValues v = new ContentValues();
        v.put("session_id", sessionId);
        v.put("updated_ms", nowMs);
        v.put("body_json", payload.toString());
        db.insertWithOnConflict("turn_bodies_tbl", null, v, SQLiteDatabase.CONFLICT_REPLACE);
        pruneSessionCacheTable(db, "turn_bodies_tbl", MAX_BODY_CACHE, nowMs, getSessionCacheRetentionDays());
    }

    // ---- Persistent Operations / Receipt Ledger (uncertain recovery across restart) ----
    synchronized void upsertOperation(String operationId, String sessionId, String state, JSONObject payload) {
        ContentValues v = new ContentValues();
        v.put("operation_id", operationId);
        v.put("session_id", sessionId);
        v.put("state", state);
        v.put("payload_json", payload.toString());
        v.put("updated_ms", System.currentTimeMillis());
        getWritableDatabase().insertWithOnConflict("operations_tbl", null, v, SQLiteDatabase.CONFLICT_REPLACE);
        // Prune completed receipts older than 24h
        long cutoff = System.currentTimeMillis() - 24L * 3600L * 1000L;
        getWritableDatabase().delete("operations_tbl", "state IN ('completed','rejected') AND updated_ms < ?", new String[]{Long.toString(cutoff)});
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
