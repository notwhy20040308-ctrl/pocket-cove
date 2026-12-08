import { existsSync, mkdirSync } from "node:fs";
import { dirname, join } from "node:path";
import { DatabaseSync } from "node:sqlite";
import { isDeepStrictEqual } from "node:util";
import { gunzipSync, gzipSync } from "node:zlib";
import { HttpError } from "../shared/common.mjs";

const day = 86_400_000;
const migrationBatchSize = 8;
const maintenanceRetryMs = 60_000;
const gzipOptions = { level: 6 };
const object = value => Boolean(value && typeof value === "object" && !Array.isArray(value));
const string = value => typeof value === "string" && value.trim().length > 0;
const idOf = value => string(value) || Number.isSafeInteger(value) ? String(value) : undefined;
const count = n => Number.isSafeInteger(n) && n >= 0;
const invalid = () => new HttpError(400, "INVALID_PERFORMANCE_REPORT", "性能报告字段无效");
const uuid = /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i;
const utf8 = new TextDecoder("utf-8", { fatal: true });

function parseReport(raw) {
  return JSON.parse(typeof raw === "string" ? raw.replace(/^\uFEFF/, "") : utf8.decode(raw));
}

function sceneRows(r) {
  const rows = new Map();
  for (const scene of r.scenes) {
    const id = idOf(scene?.sceneId);
    if (!id || rows.has(id)) throw invalid();
    for (const key of ["form", "skin", "renderTier", "contentSizeBucket"])
      if (scene[key] != null && !string(scene[key])) throw invalid();
    if (scene.refreshRateHz != null && !(Number.isFinite(scene.refreshRateHz) && scene.refreshRateHz > 0)) throw invalid();
    rows.set(id, { scene, stats: [], actions: new Set(), marks: [], peak: null });
  }
  for (const action of r.actions) {
    const row = rows.get(idOf(action?.sceneId));
    if (!row || !string(action.name)) throw invalid();
    if (action.offsetUs != null && !count(action.offsetUs)) throw invalid();
    row.actions.add(action.name);
    row.marks.push(action);
  }
  for (const span of r.spans) {
    if (!object(span) || [span.startUs, span.endUs].some(v => v != null && !count(v))) throw invalid();
  }
  for (const frame of r.slowFrames) {
    const row = rows.get(idOf(frame?.sceneId));
    if (!row || Object.entries(frame).some(([k,v]) => k.endsWith("Us") && v != null && !count(v))) throw invalid();
    if (count(frame.totalUs) && (!row.peak || frame.totalUs > row.peak.totalUs)) row.peak = frame;
  }
  const stats = r.frameSummary.byScene ?? (r.kind === "incident" ? [] : undefined);
  if (!Array.isArray(stats)) throw invalid();
  for (const stat of stats) {
    const row = rows.get(idOf(stat?.sceneId));
    if (!row || !count(stat.activeFrames) || !count(stat.overBudgetFrames) || stat.overBudgetFrames > stat.activeFrames ||
        !Array.isArray(stat.histogram) || stat.histogram.length !== 12 || !stat.histogram.every(count) ||
        stat.histogram.reduce((a,b) => a+b, 0) !== stat.activeFrames) throw invalid();
    for (const name of ["maxFrameUs","actionCount","droppedCallbacks","exposures"]) {
      if (stat[name] != null && !count(stat[name])) throw invalid();
    }
    if (stat.action != null) {
      if (!string(stat.action)) throw invalid();
      row.actions.add(stat.action);
    }
    row.stats.push(stat);
  }
  for (const row of rows.values()) {
    // When several actions share a scene, associate the peak only with an observed preceding marker.
    const action = row.peak && row.marks.filter(a => a.offsetUs != null && a.offsetUs <= row.peak.offsetUs)
      .sort((a,b) => b.offsetUs - a.offsetUs)[0];
    row.peakAction = action?.name ?? (row.actions.size === 1 ? [...row.actions][0] : null);
  }
  return rows;
}

export function performanceReports(stateDir, {
  maxBytes = 256 * 1024 * 1024, maxAgeMs = 30 * day, clock = Date.now, enableCompression = false,
} = {}) {
  const file = join(stateDir, "diagnostics", "performance.sqlite");
  let db, pageSize, maintenance, retry, compressionEnabled;
  let migrationCursor = 0;
  function database() {
    if (db) return db;
    mkdirSync(dirname(file), { recursive: true });
    const handle = new DatabaseSync(file);
    try {
      handle.exec(`PRAGMA auto_vacuum=FULL; PRAGMA journal_mode=WAL; PRAGMA synchronous=NORMAL; PRAGMA foreign_keys=ON; PRAGMA busy_timeout=1000;
        CREATE TABLE IF NOT EXISTS reports(report_id TEXT PRIMARY KEY COLLATE NOCASE,
          received_ms INTEGER NOT NULL, recorded_ms INTEGER NOT NULL, kind TEXT NOT NULL, version_code INTEGER NOT NULL,
          install_id TEXT NOT NULL, device_model TEXT, raw_json BLOB NOT NULL);
        CREATE INDEX IF NOT EXISTS reports_received ON reports(received_ms);
        CREATE INDEX IF NOT EXISTS reports_version ON reports(version_code,recorded_ms);
        CREATE INDEX IF NOT EXISTS reports_install ON reports(install_id,recorded_ms);
        CREATE INDEX IF NOT EXISTS reports_recorded ON reports(recorded_ms);
        CREATE TABLE IF NOT EXISTS scene_stats(report_id TEXT NOT NULL COLLATE NOCASE REFERENCES reports ON DELETE CASCADE,
          scene_id TEXT NOT NULL, form TEXT, skin TEXT, actions_json TEXT NOT NULL, stats_json BLOB NOT NULL,
          scene_json BLOB NOT NULL, peak_us INTEGER, peak_action TEXT,
          PRIMARY KEY(report_id,scene_id));
        CREATE INDEX IF NOT EXISTS scenes_form_skin ON scene_stats(form,skin,report_id);`);
      pageSize = handle.prepare("PRAGMA page_size").get().page_size;
      // Remember the storage format across service rollback, including when retention empties the table.
      if (enableCompression) handle.exec("PRAGMA user_version=1");
      compressionEnabled = handle.prepare("PRAGMA user_version").get().user_version >= 1;
      return db = handle;
    } catch (error) { handle.close(); throw error; }
  }
  function expire(now) {
    db.prepare("DELETE FROM reports WHERE received_ms < ?").run(now - maxAgeMs);
  }
  function compressLegacyReports() {
    const rows = db.prepare(`SELECT rowid,report_id,
        CASE WHEN typeof(raw_json) = 'text' THEN raw_json END AS legacy_raw
      FROM reports WHERE rowid > ? AND (typeof(raw_json) = 'text' OR EXISTS (
        SELECT 1 FROM scene_stats WHERE scene_stats.report_id=reports.report_id
          AND (typeof(scene_json) = 'text' OR typeof(stats_json) = 'text')
      )) ORDER BY rowid LIMIT ?`).all(migrationCursor, migrationBatchSize);
    const updateReport = db.prepare("UPDATE reports SET raw_json=? WHERE rowid=?");
    const legacyScenes = db.prepare(`SELECT scene_id,scene_json,stats_json FROM scene_stats
      WHERE report_id=? AND (typeof(scene_json) = 'text' OR typeof(stats_json) = 'text')`);
    const updateScene = db.prepare("UPDATE scene_stats SET scene_json=?,stats_json=? WHERE report_id=? AND scene_id=?");
    for (const { rowid, report_id, legacy_raw } of rows) {
      if (legacy_raw !== null) updateReport.run(gzipSync(legacy_raw, gzipOptions), rowid);
      for (const { scene_id, scene_json, stats_json } of legacyScenes.all(report_id)) {
        updateScene.run(
          typeof scene_json === "string" ? gzipSync(scene_json, gzipOptions) : scene_json,
          typeof stats_json === "string" ? gzipSync(stats_json, gzipOptions) : stats_json,
          report_id, scene_id,
        );
      }
    }
    return rows.length === migrationBatchSize ? rows.at(-1).rowid : 0;
  }
  function enforceSize() {
    const pages = db.prepare("PRAGMA page_count"), free = db.prepare("PRAGMA freelist_count");
    const oldest = db.prepare("DELETE FROM reports WHERE rowid=(SELECT rowid FROM reports ORDER BY received_ms,rowid LIMIT 1)");
    let pruned = false;
    while ((pages.get().page_count - free.get().freelist_count) * pageSize > maxBytes) {
      if (!oldest.run().changes) break;
      pruned = true;
    }
    return pruned;
  }
  function tick() {
    if (!db && !enableCompression && !existsSync(file)) return false;
    database().exec("BEGIN IMMEDIATE");
    let pruned = false;
    try {
      if (!migrationCursor) expire(clock());
      const nextCursor = compressionEnabled ? compressLegacyReports() : 0;
      if (!nextCursor) pruned = enforceSize();
      db.exec("COMMIT");
      if (pruned) db.exec("PRAGMA wal_checkpoint(TRUNCATE)");
      migrationCursor = nextCursor;
      return Boolean(nextCursor);
    }
    catch (error) { db.exec("ROLLBACK"); throw error; }
  }
  function scheduleMaintenance() {
    if (maintenance || retry) return;
    maintenance = setImmediate(() => {
      maintenance = undefined;
      try {
        if (tick()) scheduleMaintenance();
      } catch (error) {
        console.warn("Performance report retention", error.code ?? error.name);
        retry = setTimeout(() => {
          retry = undefined;
          scheduleMaintenance();
        }, maintenanceRetryMs).unref();
      }
    }).unref();
  }
  scheduleMaintenance();
  const timer = setInterval(scheduleMaintenance, day).unref();
  function encode(value) {
    if (compressionEnabled) return gzipSync(value, gzipOptions);
    return typeof value === "string" ? value : Buffer.from(value).toString("utf8");
  }
  return {
    accept(raw) {
      let r;
      try { r = parseReport(raw); } catch { throw invalid(); }
      if (!object(r) || !Number.isInteger(r.schemaVersion)) throw invalid();
      if (r.schemaVersion !== 1) return [422, { ok: false, code: "UNSUPPORTED_SCHEMA", supportedVersions: [1] }];
      if (!string(r.reportId) || !uuid.test(r.reportId) || !["incident","summary"].includes(r.kind) ||
          !string(r.recordedAtUtc) || !/^\d{4}-\d{2}-\d{2}T.*(?:Z|[+-]00:00)$/i.test(r.recordedAtUtc) || !Number.isFinite(Date.parse(r.recordedAtUtc)) ||
          !count(r.build?.versionCode) || !string(r.build.versionName) || !string(r.installId) ||
          !object(r.device) || !string(r.device.model) || !string(r.device.manufacturer) || !count(r.device.sdkInt) ||
          !(count(r.collectorVersion) || string(r.collectorVersion)) ||
          ![r.scenes,r.actions,r.spans,r.slowFrames].every(Array.isArray) ||
          !object(r.frameSummary) || !object(r.completeness)) throw invalid();
      const scenes = sceneRows(r);
      const now = clock();
      database().exec("BEGIN IMMEDIATE");
      try {
        expire(now);
        const original = db.prepare("SELECT raw_json FROM reports WHERE report_id=?").get(r.reportId);
        if (original) {
          const stored = original.raw_json;
          const equal = isDeepStrictEqual(r, parseReport(typeof stored === "string" ? stored : gunzipSync(stored)));
          db.exec("COMMIT");
          return equal ? [200, { ok: true, reportId: r.reportId, status: "alreadyStored" }]
            : [409, { ok: false, code: "REPORT_CONFLICT", reportId: r.reportId }];
        }
        db.prepare("INSERT INTO reports VALUES(?,?,?,?,?,?,?,?)").run(r.reportId, now, Date.parse(r.recordedAtUtc),
          r.kind, r.build.versionCode, r.installId, r.device.model, encode(raw));
        const put = db.prepare("INSERT INTO scene_stats VALUES(?,?,?,?,?,?,?,?,?)");
        for (const [id, { scene, stats, actions, peak, peakAction }] of scenes) {
          put.run(r.reportId, id, scene.form ?? null, scene.skin ?? null, JSON.stringify([...actions]),
            encode(JSON.stringify(stats)), encode(JSON.stringify(scene)),
            peak?.totalUs ?? null, peakAction);
        }
        const pruned = enforceSize();
        if (!db.prepare("SELECT 1 FROM reports WHERE report_id=?").get(r.reportId)) {
          throw new HttpError(507, "REPORT_STORAGE_FULL", "报告超过诊断数据库容量");
        }
        db.exec("COMMIT");
        if (pruned) db.exec("PRAGMA wal_checkpoint(TRUNCATE)");
        return [200, { ok: true, reportId: r.reportId, status: "stored" }];
      } catch (error) { db.exec("ROLLBACK"); throw error; }
    },
    close() {
      clearImmediate(maintenance);
      clearTimeout(retry);
      clearInterval(timer);
      db?.close();
      db = undefined;
    },
  };
}
