import { createHash, randomUUID } from "node:crypto";
import { estimateReader } from "../storage/api-pricing.mjs";
import { mkdir, readdir, readFile, rename, unlink, writeFile } from "node:fs/promises";
import { dirname, join } from "node:path";
import { collectRangeEvents, recapCatalog } from "./collectors.mjs";
import { buildDailySnapshot, buildRollupSnapshot, publicSnapshot } from "./aggregate.mjs";
import {
  dateRangeList,
  dateShift,
  isLastDayOfMonth,
  isValidDateKey,
  isValidMonthKey,
  isValidWeekKey,
  isoWeekKey,
  isoWeekRange,
  localDate,
  monthKey,
  monthRange,
  msUntilNextLocalTime,
  previousPeriodKey,
  weekdayIndex,
} from "../shared/usage-calendar.mjs";

const LIVE_TTL_MS = 90_000;
const BACKFILL_DAYS = 14;
const INDEX_RETRY_MS = 60_000;
const PERIOD_DIR = { day: "daily", week: "weekly", month: "monthly" };

function partialSnapshot(snapshot, gaps, indexing) {
  if (!gaps?.length) return {...snapshot,indexing:true};
  return {...snapshot,status:"partial",complete:false,coverageGaps:gaps,...(indexing ? {indexing:true} : {})};
}

function computeEtag(payload) {
  const hash = createHash("sha256").update(JSON.stringify(payload)).digest("hex").slice(0, 32);
  return `"${hash}"`;
}

async function writeJsonAtomic(filePath, data) {
  await mkdir(dirname(filePath), { recursive: true });
  const tmp = `${filePath}.${randomUUID()}.tmp`;
  try {
    await writeFile(tmp, JSON.stringify(data, null, 2), { encoding: "utf8", flag: "wx" });
    await rename(tmp, filePath);
  } finally {
    await unlink(tmp).catch(() => {});
  }
}

async function readJsonSafe(filePath) {
  try {
    return JSON.parse(await readFile(filePath, "utf8"));
  } catch {
    return null;
  }
}

export function createUsageRecapService(config, options = {}) {
  const quote = options.indexedUsage && config.usageIndexMode!=="legacy" && estimateReader(config.stateDir);
  const timeZone = config.usageTimeZone ?? "Asia/Shanghai";
  const rootDir = config.recapDirectory ?? join(config.stateDir, "..", "recaps");
  const nowFn = options.now ?? (() => Date.now());
  const registry = options.registry;
  const catalog = recapCatalog(registry);
  const controller = new AbortController();
  const rangeCollector = options.collectRangeEvents ??
    (options.collectDayEvents ? null : (_config, from, to, zone, signal) =>
      collectRangeEvents(registry, from, to, zone, signal, options.indexedUsage));

  async function collect(collector, ...dates) {
    controller.signal.throwIfAborted();
    const result = await collector(config, ...dates, timeZone, controller.signal);
    controller.signal.throwIfAborted();
    return Array.isArray(result) ? { events: result, complete: true } : result;
  }

  const collectDay = options.collectDayEvents
    ? (date) => collect(options.collectDayEvents, date)
    : (date) => collect(rangeCollector, date, date);

  const liveCache = new Map(); // `${period}:${key}` -> { at, snapshot }
  let archiveTimer = null;
  let backfillTimer = null;
  let runningBackfill = null;
  let runningArchive = null;

  function filePathFor(period, key) {
    return join(rootDir, PERIOD_DIR[period], `${key}.json`);
  }

  async function listStoredKeys(period) {
    const dir = join(rootDir, PERIOD_DIR[period]);
    try {
      const files = await readdir(dir);
      return files
        .filter((f) => f.endsWith(".json"))
        .map((f) => f.slice(0, -5))
        .sort((a, b) => b.localeCompare(a));
    } catch {
      return [];
    }
  }

  async function availableKeys() {
    const today = localDate(nowFn(), timeZone);
    const curWeek = isoWeekKey(today);
    const curMonth = monthKey(today);
    const [days, weeks, months] = await Promise.all([
      listStoredKeys("day"),
      listStoredKeys("week"),
      listStoredKeys("month"),
    ]);
    const ensureFirst = (arr, cur) => (arr.includes(cur) ? arr : [cur, ...arr]);
    return {
      day: ensureFirst(days, today).slice(0, 45),
      week: ensureFirst(weeks, curWeek).slice(0, 16),
      month: ensureFirst(months, curMonth).slice(0, 12),
    };
  }

  async function updateIndexFile() {
    const keys = await availableKeys();
    await writeJsonAtomic(join(rootDir, "index.json"), {
      schemaVersion: 1,
      timeZone,
      updatedAt: new Date(nowFn()).toISOString(),
      availableKeys: keys,
    });
    return keys;
  }

  // The aggregate is built from one read transaction across platforms. If any enabled
  // source lacks coverage, the existing collector can still use the other indexed sources.
  async function indexedPeriod(period,key,from,to,status) {
    const range=options.indexedUsage?.recapPlatforms([...catalog.keys()],from,to,timeZone);
    if (!range) return;
    const prior=previousPeriodKey(period,key);
    let prevSnapshot=prior ? await readJsonSafe(filePathFor(period,prior)) : null;
    if (prevSnapshot) {
      const bounds=period==="day" ? {from:prior,to:prior} : period==="week" ? isoWeekRange(prior) : monthRange(prior);
      const previous=options.indexedUsage.recapPlatforms([...catalog.keys()],bounds.from,bounds.to,timeZone);
      if (previous && previous.complete!==false) {
        const opts={catalog,timeZone,status:"archived",generatedAt:prevSnapshot.generatedAt};
        prevSnapshot=period==="day" ? buildDailySnapshot({...opts,dateStr:prior,events:previous.events}) :
          buildRollupSnapshot({...opts,period,key:prior,dailySnapshots:[{_rollupBuckets:previous.events}]});
      }
    }
    const common={catalog,timeZone,status,prevSnapshot,generatedAt:new Date(range.observedAt).toISOString()};
    function publicPeriod(snapshot) {
      return range.complete===false ? partialSnapshot(snapshot,range.coverageGaps,range.indexing) : snapshot;
    }
    if (period==="day") return publicPeriod(buildDailySnapshot({...common,
      prevSnapshot:range.complete===false ? null : prevSnapshot,dateStr:key,events:range.events}));
    // Historical daily archives are also the navigation index and previous-day comparison.
    // Materialize missing ones from this same read snapshot, as on the legacy path.
    const storedDays=new Set(await listStoredKeys("day"));
    const today=localDate(nowFn(),timeZone);
    const missing=dateRangeList(from,to).filter(day=>day<today && !storedDays.has(day) &&
      !range.coverageGaps?.some(gap=>gap.from<=day && day<=gap.to));
    if (missing.length) {
      const rows=new Map(missing.map(day=>[day,[]]));
      for (const event of range.events) rows.get(event.date)?.push(event);
      for (const day of missing) {
        controller.signal.throwIfAborted();
        const previous=await readJsonSafe(filePathFor("day",previousPeriodKey("day",day)));
        await writeJsonAtomic(filePathFor("day",day),buildDailySnapshot({...common,status:"archived",
          dateStr:day,events:rows.get(day),prevSnapshot:previous}));
      }
    }
    return publicPeriod(buildRollupSnapshot({...common,prevSnapshot:range.complete===false ? null : prevSnapshot,
      period,key,dailySnapshots:[{_rollupBuckets:range.events}]}));
  }
  async function loadOrComputeDay(dateStr, { forceRefresh = false, persist = false, archiveStatus = null } = {}) {
    const today = localDate(nowFn(), timeZone);
    const isPast = dateStr < today;
    const targetStatus = archiveStatus ?? (isPast ? "archived" : "live");
    const diskPath = filePathFor("day", dateStr);

    const indexed=await indexedPeriod("day",dateStr,dateStr,dateStr,targetStatus);
    if (indexed) {
      if (indexed.complete!==false && (persist || targetStatus==="archived")) {
        const old=await readJsonSafe(diskPath);
        if (old?.generatedAt!==indexed.generatedAt || old.status!==targetStatus) await writeJsonAtomic(diskPath,indexed);
      }
      return indexed;
    }
    const disk = await readJsonSafe(diskPath);
    if (!forceRefresh) {
      if (disk && (disk.status === "archived" || (!isPast && targetStatus === "live" && nowFn() - Date.parse(disk.generatedAt) < LIVE_TTL_MS))) {
        return disk;
      }
      const mem = liveCache.get(`day:${dateStr}`);
      if (mem && nowFn() - mem.at < (mem.snapshot.indexing ? 1500 : LIVE_TTL_MS)) return mem.snapshot;
    }

    const prevKey = previousPeriodKey("day", dateStr);
    const prevSnapshot = prevKey ? await readJsonSafe(filePathFor("day", prevKey)) : null;
    const { events, complete, coverageGaps, indexing } = await collectDay(dateStr);
    if (!complete && disk) return partialSnapshot(disk,coverageGaps,indexing);
    const snap = buildDailySnapshot({
      dateStr,
      timeZone,
      status: complete ? targetStatus : "live",
      events,
      prevSnapshot,
      catalog,
      generatedAt: new Date(nowFn()).toISOString(),
    });

    if (!complete) {
      const partial = partialSnapshot(snap,coverageGaps,indexing);
      liveCache.set(`day:${dateStr}`, { at: nowFn(), snapshot: partial });
      return partial;
    }
    if (persist || targetStatus === "archived") {
      await writeJsonAtomic(diskPath, snap);
      liveCache.delete(`day:${dateStr}`);
    } else {
      liveCache.set(`day:${dateStr}`, { at: nowFn(), snapshot: snap });
    }
    return snap;
  }

  async function loadOrComputeRollup(period, key, { forceRefresh = false, persist = false, archiveStatus = null } = {}) {
    const today = localDate(nowFn(), timeZone);
    const range = period === "week" ? isoWeekRange(key) : monthRange(key);
    const isPast = range.to < today;
    const targetStatus = archiveStatus ?? (isPast ? "archived" : "live");
    const diskPath = filePathFor(period, key);

    const indexed=await indexedPeriod(period,key,range.from,range.to<today ? range.to : today,targetStatus);
    if (indexed) {
      if (indexed.complete!==false && (persist || targetStatus==="archived")) {
        const old=await readJsonSafe(diskPath);
        if (old?.generatedAt!==indexed.generatedAt || old.status!==targetStatus) await writeJsonAtomic(diskPath,indexed);
      }
      return indexed;
    }
    const disk = await readJsonSafe(diskPath);
    if (!forceRefresh) {
      if (disk && (disk.status === "archived" || (!isPast && targetStatus === "live" && nowFn() - Date.parse(disk.generatedAt) < LIVE_TTL_MS))) {
        return disk;
      }
      const mem = liveCache.get(`${period}:${key}`);
      if (mem && nowFn() - mem.at < (mem.snapshot.indexing ? 1500 : LIVE_TTL_MS)) return mem.snapshot;
    }

    const dates = dateRangeList(range.from, range.to).filter((d) => d <= today);
    const missingPast = [];
    for (const d of dates) {
      if (d < today) {
        const existing = await readJsonSafe(filePathFor("day", d));
        if (!existing || existing.status !== "archived") missingPast.push(d);
      }
    }
    const backfill = new Map();
    if (missingPast.length > 1 && rangeCollector) {
      const { events, complete, coverageGaps, indexing } = await collect(rangeCollector, missingPast[0], missingPast.at(-1));
      const byDate = new Map(missingPast.map((d) => [d, []]));
      for (const ev of events) byDate.get(ev.date)?.push(ev);
      for (const d of missingPast) {
        if (controller.signal.aborted) break;
        const prevKey = previousPeriodKey("day", d);
        const prevSnapshot = prevKey ? await readJsonSafe(filePathFor("day", prevKey)) : null;
        const gaps=coverageGaps?.filter(g=>g.from<=d && g.to>=d);
        const dayComplete=complete || (coverageGaps?.length && !gaps.length && !indexing);
        const daySnap = buildDailySnapshot({
          dateStr: d,
          timeZone,
          status: dayComplete ? "archived" : "live",
          events: byDate.get(d) ?? [],
          prevSnapshot,
          catalog,
          generatedAt: new Date(nowFn()).toISOString(),
        });
        if (dayComplete) await writeJsonAtomic(filePathFor("day", d), daySnap);
        backfill.set(d,dayComplete ? daySnap : partialSnapshot(daySnap,gaps,indexing));
      }
    }
    const dailySnaps = [];
    for (const d of dates) {
      const daySnap = backfill.get(d) ?? await loadOrComputeDay(d, {
        forceRefresh: forceRefresh && d === today,
        persist: d < today,
      });
      dailySnaps.push(daySnap);
    }

    const complete = dailySnaps.every(snapshot=>!snapshot.indexing && snapshot.complete!==false);
    const coverageGaps=[...new Map(dailySnaps.flatMap(s=>s.coverageGaps ?? []).map(g=>[JSON.stringify(g),g])).values()];
    const indexing=dailySnaps.some(s=>s.indexing);
    if (!complete && disk) return partialSnapshot(disk,coverageGaps,indexing);
    const prevKey = previousPeriodKey(period, key);
    const prevSnapshot = prevKey ? await readJsonSafe(filePathFor(period, prevKey)) : null;
    const snap = buildRollupSnapshot({
      period,
      key,
      timeZone,
      status: complete ? targetStatus : "live",
      dailySnapshots: dailySnaps,
      prevSnapshot,
      catalog,
      generatedAt: new Date(nowFn()).toISOString(),
    });

    if (!complete) {
      const partial = partialSnapshot(snap,coverageGaps,indexing);
      liveCache.set(`${period}:${key}`, { at: nowFn(), snapshot: partial });
      return partial;
    }
    if (persist || targetStatus === "archived") {
      await writeJsonAtomic(diskPath, snap);
      liveCache.delete(`${period}:${key}`);
    } else {
      liveCache.set(`${period}:${key}`, { at: nowFn(), snapshot: snap });
    }
    return snap;
  }

  /**
   * Executes the 23:59 daily archive (and updates current week/month rollups).
   */
  async function runDailyArchive(explicitDateStr) {
    const dateStr = explicitDateStr ?? localDate(nowFn(), timeZone);
    const daySnap = await loadOrComputeDay(dateStr, {
      forceRefresh: true,
      persist: true,
      archiveStatus: "archived",
    });

    if (daySnap.complete===false || daySnap.indexing) return { day:daySnap,indexing:!!daySnap.indexing,complete:false };

    const wKey = isoWeekKey(dateStr);
    const weekStatus = weekdayIndex(dateStr) === 7 ? "archived" : "live";
    const weekSnap = await loadOrComputeRollup("week", wKey, {
      forceRefresh: true,
      persist: true,
      archiveStatus: weekStatus,
    });

    const mKey = monthKey(dateStr);
    const monthStatus = isLastDayOfMonth(dateStr) ? "archived" : "live";
    const monthSnap = await loadOrComputeRollup("month", mKey, {
      forceRefresh: true,
      persist: true,
      archiveStatus: monthStatus,
    });

    await updateIndexFile();
    return { day: daySnap, week: weekSnap, month: monthSnap, indexing: weekSnap.indexing || monthSnap.indexing };
  }

  /**
   * Fills any missing archived daily/weekly/monthly snapshots from the recent lookback window.
   */
  async function backfillMissing(daysBack = BACKFILL_DAYS) {
    if (runningBackfill) return runningBackfill;
    runningBackfill = (async () => {
      const today = localDate(nowFn(), timeZone);
      const weeksTouched = new Set();
      const monthsTouched = new Set();
      const missingDays = [];

      for (let offset = daysBack; offset >= 1; offset--) {
        const d = dateShift(today, -offset);
        const existing = await readJsonSafe(filePathFor("day", d));
        if (!existing || existing.status !== "archived") missingDays.push(d);
        weeksTouched.add(isoWeekKey(d));
        monthsTouched.add(monthKey(d));
      }

      // Single-pass range scan for all missing days when using default collectors
      if (missingDays.length > 0 && rangeCollector) {
        const { events: rangeEvents, complete, coverageGaps, indexing } = await collect(rangeCollector, missingDays[0], missingDays.at(-1));
        if (!complete && (indexing || !coverageGaps?.length)) return false;
        const byDate = new Map(missingDays.map((d) => [d, []]));
        for (const ev of rangeEvents) {
          byDate.get(ev.date)?.push(ev);
        }
        for (const d of missingDays) {
          if (controller.signal.aborted) return;
          if (coverageGaps?.some(g=>g.from<=d && g.to>=d)) continue;
          const prevKey = previousPeriodKey("day", d);
          const prevSnapshot = prevKey ? await readJsonSafe(filePathFor("day", prevKey)) : null;
          const snap = buildDailySnapshot({
            dateStr: d,
            timeZone,
            status: "archived",
            events: byDate.get(d) ?? [],
            prevSnapshot,
            catalog,
            generatedAt: new Date(nowFn()).toISOString(),
          });
          await writeJsonAtomic(filePathFor("day", d), snap);
        }
      } else {
        for (const d of missingDays) {
          if (controller.signal.aborted) return;
          const day = await loadOrComputeDay(d, { forceRefresh: true, persist: true, archiveStatus: "archived" });
          if (day.indexing) return false;
        }
      }

      const curWeek = isoWeekKey(today);
      for (const wKey of [...weeksTouched].sort()) {
        if (controller.signal.aborted) return;
        const existing = await readJsonSafe(filePathFor("week", wKey));
        const isPastWeek = wKey < curWeek;
        if (!existing || (isPastWeek && existing.status !== "archived")) {
          const week = await loadOrComputeRollup("week", wKey, {
            forceRefresh: true,
            persist: true,
            archiveStatus: isPastWeek ? "archived" : "live",
          });
          if (week.indexing) return false;
        }
      }

      const curMonth = monthKey(today);
      for (const mKey of [...monthsTouched].sort()) {
        if (controller.signal.aborted) return;
        const existing = await readJsonSafe(filePathFor("month", mKey));
        const isPastMonth = mKey < curMonth;
        if (!existing || (isPastMonth && existing.status !== "archived")) {
          const month = await loadOrComputeRollup("month", mKey, {
            forceRefresh: true,
            persist: true,
            archiveStatus: isPastMonth ? "archived" : "live",
          });
          if (month.indexing) return false;
        }
      }

      await updateIndexFile();
      return true;
    })().finally(() => {
      runningBackfill = null;
    });
    return runningBackfill;
  }

  function scheduleArchive(retryDate) {
    if (controller.signal.aborted) return;
    clearTimeout(archiveTimer);
    const delay = retryDate ? INDEX_RETRY_MS : msUntilNextLocalTime(timeZone, nowFn(), 23, 59);
    archiveTimer = setTimeout(() => {
      const date = retryDate ?? localDate(nowFn(), timeZone);
      runningArchive = runDailyArchive(date)
        .then(({ indexing }) => scheduleArchive(indexing ? date : undefined), () => scheduleArchive())
        .finally(() => { runningArchive = null; });
    }, delay);
    archiveTimer.unref?.();
  }

  function scheduleBackfill(delay) {
    if (controller.signal.aborted) return;
    clearTimeout(backfillTimer);
    backfillTimer = setTimeout(() => {
      void backfillMissing().then((complete) => {
        if (!complete) scheduleBackfill(INDEX_RETRY_MS);
      }).catch(() => {});
    }, delay);
    backfillTimer.unref?.();
  }

  function start() {
    if (options.disableTimers) return;
    scheduleArchive();
    if (options.backfillDelayMs !== undefined) scheduleBackfill(options.backfillDelayMs);
  }

  function stop() {
    controller.abort();
    clearTimeout(archiveTimer);
    clearTimeout(backfillTimer);
    archiveTimer = null;
    backfillTimer = null;
    return Promise.allSettled([runningArchive, runningBackfill]);
  }

  async function read(query) {
    const { period: safePeriod, key, refresh } = normalizeRecapQuery(query);
    const today = localDate(nowFn(), timeZone);
    let resolvedKey = key;

    if (!resolvedKey) {
      if (safePeriod === "day") resolvedKey = today;
      else if (safePeriod === "week") resolvedKey = isoWeekKey(today);
      else resolvedKey = monthKey(today);
    }

    if (safePeriod === "day" && !isValidDateKey(resolvedKey)) {
      throw Object.assign(new Error("日期格式应为 YYYY-MM-DD"), { status: 400, code: "INVALID_RECAP_KEY" });
    }
    if (safePeriod === "week" && !isValidWeekKey(resolvedKey)) {
      throw Object.assign(new Error("周次格式应为 YYYY-Www"), { status: 400, code: "INVALID_RECAP_KEY" });
    }
    if (safePeriod === "month" && !isValidMonthKey(resolvedKey)) {
      throw Object.assign(new Error("月份格式应为 YYYY-MM"), { status: 400, code: "INVALID_RECAP_KEY" });
    }

    const raw =
      safePeriod === "day"
        ? await loadOrComputeDay(resolvedKey, { forceRefresh: refresh })
        : await loadOrComputeRollup(safePeriod, resolvedKey, { forceRefresh: refresh });

    const keys = await availableKeys();
    const payload = { ok: true, ...publicSnapshot(raw, keys) };
    if (quote && raw?.from && raw?.to) {
      const prices=quote({from:raw.from,to:raw.to,timeZone});
      const priced=(slice,price)=>price && slice?.summary ? {...slice,summary:{...slice.summary,
        apiEstimate:{...price,total:Math.max(price.total,slice.summary.totalRequests)}}} : slice;
      if (prices?.overall) {
        payload.summary=priced(raw,prices.overall).summary;
        payload.byPlatform=Object.fromEntries(Object.entries(raw.byPlatform ?? {})
          .map(([id,slice])=>[id,priced(slice,prices.byPlatform[id])]));
      }
    }
    const etag = computeEtag(payload);
    return { payload, etag };
  }

  return {
    rootDir,
    start,
    stop,
    read,
    runDailyArchive,
    backfillMissing,
  };
}

export function normalizeRecapQuery({ period = "day", key = "", refresh = false } = {}) {
  const safePeriod = ["day", "week", "month"].includes(period) ? period : "day";
  const trimmedKey = String(key ?? "").trim();
  return { period: safePeriod, key: ["latest", "today"].includes(trimmedKey) ? "" : trimmedKey, refresh };
}
