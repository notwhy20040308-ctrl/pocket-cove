export const words = (s, n) => typeof s === "string" && s.trim()
  ? [...s.trim().replace(/\s+/g, " ")].slice(0, n).join("") : undefined;

export function dateStamp(value) {
  const ms = typeof value === "number" ? (value < 10 ** 11 ? value * 1000 : value) : Date.parse(value);
  return Number.isFinite(ms) && Math.abs(ms) <= 8.64e15 ? new Date(ms).toISOString() : undefined;
}
