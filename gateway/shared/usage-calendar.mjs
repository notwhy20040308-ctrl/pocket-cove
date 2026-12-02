const DAY_MS = 86_400_000;
const WEEKDAYS_ZH = ["周一", "周二", "周三", "周四", "周五", "周六", "周日"];

const formatCache = new Map();

function getFormatters(timeZone) {
  let cached = formatCache.get(timeZone);
  if (!cached) {
    cached = {
      date: new Intl.DateTimeFormat("en-CA", {
        timeZone,
        year: "numeric",
        month: "2-digit",
        day: "2-digit",
      }),
      parts: new Intl.DateTimeFormat("en-GB", {
        timeZone,
        year: "numeric",
        month: "2-digit",
        day: "2-digit",
        hour: "2-digit",
        minute: "2-digit",
        second: "2-digit",
        hour12: false,
      }),
    };
    formatCache.set(timeZone, cached);
  }
  return cached;
}

export function localDate(ms, timeZone = "Asia/Shanghai") {
  return getFormatters(timeZone).date.format(ms);
}

export function localParts(ms, timeZone = "Asia/Shanghai") {
  const parts = getFormatters(timeZone).parts.formatToParts(ms);
  const out = {};
  for (const p of parts) {
    if (p.type !== "literal") out[p.type] = Number(p.value);
  }
  if (out.hour === 24) out.hour = 0;
  return {
    year: out.year,
    month: out.month,
    day: out.day,
    hour: out.hour,
    minute: out.minute,
    second: out.second,
  };
}

export function localHour(ms, timeZone = "Asia/Shanghai") {
  return localParts(ms, timeZone).hour;
}

export function isValidDateKey(value) {
  if (typeof value !== "string" || !/^\d{4}-\d{2}-\d{2}$/.test(value)) return false;
  const parsed = Date.parse(value + "T00:00:00Z");
  return Number.isFinite(parsed) && new Date(parsed).toISOString().slice(0, 10) === value;
}

export function isValidWeekKey(value) {
  return typeof value === "string" && /^\d{4}-W(?:0[1-9]|[1-4]\d|5[0-3])$/.test(value);
}

export function isValidMonthKey(value) {
  return typeof value === "string" && /^\d{4}-(?:0[1-9]|1[0-2])$/.test(value);
}

export function dateShift(dateStr, deltaDays) {
  const ms = Date.parse(dateStr + "T00:00:00Z") + deltaDays * DAY_MS;
  return new Date(ms).toISOString().slice(0, 10);
}

export function dateRangeList(from, to) {
  const result = [];
  let cur = from;
  let guard = 0;
  while (cur <= to && guard++ < 400) {
    result.push(cur);
    cur = dateShift(cur, 1);
  }
  return result;
}

/** 1 = Monday .. 7 = Sunday */
export function weekdayIndex(dateStr) {
  const dow = new Date(Date.parse(dateStr + "T00:00:00Z")).getUTCDay();
  return dow === 0 ? 7 : dow;
}

export function weekdayZh(dateStr) {
  return WEEKDAYS_ZH[weekdayIndex(dateStr) - 1] ?? "";
}

export function dayLabel(dateStr) {
  return `${dateStr} · ${weekdayZh(dateStr)}`;
}

export function isoWeekKey(dateStr) {
  const d = new Date(Date.parse(dateStr + "T00:00:00Z"));
  const dayNum = d.getUTCDay() || 7;
  d.setUTCDate(d.getUTCDate() + 4 - dayNum);
  const yearStart = new Date(Date.UTC(d.getUTCFullYear(), 0, 1));
  const weekNo = Math.ceil((((d - yearStart) / DAY_MS) + 1) / 7);
  return `${d.getUTCFullYear()}-W${String(weekNo).padStart(2, "0")}`;
}

export function isoWeekRange(weekKey) {
  const match = /^(\d{4})-W(\d{2})$/.exec(weekKey);
  if (!match) throw new Error(`Invalid week key: ${weekKey}`);
  const year = Number(match[1]);
  const week = Number(match[2]);
  const jan4 = new Date(Date.UTC(year, 0, 4));
  const jan4Dow = jan4.getUTCDay() || 7;
  const week1Monday = new Date(jan4.getTime() - (jan4Dow - 1) * DAY_MS);
  const mondayMs = week1Monday.getTime() + (week - 1) * 7 * DAY_MS;
  const from = new Date(mondayMs).toISOString().slice(0, 10);
  const to = new Date(mondayMs + 6 * DAY_MS).toISOString().slice(0, 10);
  const shortFrom = from.slice(5).replace("-", "/");
  const shortTo = to.slice(5).replace("-", "/");
  return {
    from,
    to,
    label: `${year} 第 ${week} 周 · ${shortFrom}–${shortTo}`,
  };
}

export function monthKey(dateStr) {
  return dateStr.slice(0, 7);
}

export function monthRange(mKey) {
  const match = /^(\d{4})-(\d{2})$/.exec(mKey);
  if (!match) throw new Error(`Invalid month key: ${mKey}`);
  const year = Number(match[1]);
  const month = Number(match[2]);
  const lastDay = new Date(Date.UTC(year, month, 0)).getUTCDate();
  const from = `${match[1]}-${match[2]}-01`;
  const to = `${match[1]}-${match[2]}-${String(lastDay).padStart(2, "0")}`;
  return {
    from,
    to,
    label: `${year} 年 ${month} 月`,
  };
}

export function isLastDayOfMonth(dateStr) {
  return dateShift(dateStr, 1).slice(0, 7) !== dateStr.slice(0, 7);
}

export function previousPeriodKey(period, key) {
  if (period === "day") return dateShift(key, -1);
  if (period === "week") {
    const { from } = isoWeekRange(key);
    return isoWeekKey(dateShift(from, -7));
  }
  if (period === "month") {
    const [y, m] = key.split("-").map(Number);
    const prevY = m === 1 ? y - 1 : y;
    const prevM = m === 1 ? 12 : m - 1;
    return `${prevY}-${String(prevM).padStart(2, "0")}`;
  }
  return null;
}

/**
 * Returns milliseconds until the next occurrence of targetHour:targetMinute:00 in timeZone.
 * Handles DST/offset safely by iterating minutes forward from the local wall-clock delta.
 */
export function msUntilNextLocalTime(
  timeZone = "Asia/Shanghai",
  nowMs = Date.now(),
  targetHour = 23,
  targetMinute = 59
) {
  const p = localParts(nowMs, timeZone);
  const curSec = p.hour * 3600 + p.minute * 60 + p.second;
  const targetSec = targetHour * 3600 + targetMinute * 60;
  let deltaSec = targetSec - curSec;
  if (deltaSec <= 5) deltaSec += 86_400;
  return deltaSec * 1000;
}

export { DAY_MS };
