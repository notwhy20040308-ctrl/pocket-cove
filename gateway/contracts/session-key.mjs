export function splitSessionKey(key, { ignorePlatformCase = false } = {}) {
  if (typeof key !== "string") return undefined;
  const colon = key.indexOf(":");
  if (colon <= 0) return undefined;
  const prefix = key.slice(0, colon);
  const platform = ignorePlatformCase ? prefix.toLowerCase() : prefix;
  const id = key.slice(colon + 1);
  if (!/^[a-z][a-z0-9_-]{0,31}$/.test(platform) || !/^[A-Za-z0-9_-][A-Za-z0-9_.-]{0,159}$/.test(id)) return undefined;
  return { platform, id };
}
