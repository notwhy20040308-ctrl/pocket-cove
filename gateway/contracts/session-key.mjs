const uuidLike = /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i;
export const conversationLinkPrefix = "conversation://";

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

// A qualified link never becomes a local session key in legacy consumers.
export function conversationReference(href) {
  const local = conversationLinkSessionKey(href);
  if (local) return { sessionId:local, href:conversationLinkPrefix + local };
  if (typeof href !== "string" || !href.toLowerCase().startsWith(conversationLinkPrefix)) return;
  const [scope, id, key, extra] = href.slice(conversationLinkPrefix.length).split("/");
  if (scope !== "gateway" || !uuidLike.test(id) || !key?.includes(":") || extra !== undefined) return;
  const sessionId = conversationLinkSessionKey(conversationLinkPrefix + key);
  if (!sessionId) return;
  const gatewayId = id.toLowerCase();
  return { gatewayId, sessionId, href:conversationLinkPrefix + "gateway/" + gatewayId + "/" + sessionId };
}

export function conversationLinkSessionKey(href) {
  if (typeof href !== "string" || !href.toLowerCase().startsWith(conversationLinkPrefix)) return;
  const target = href.slice(conversationLinkPrefix.length);
  if (/\s/.test(target)) return;
  if (uuidLike.test(target)) return "antigravity:" + target.toLowerCase();
  const parsed = splitSessionKey(target, { ignorePlatformCase: true });
  if (!parsed || parsed.id.includes("..")) return;
  return parsed.platform + ":" + (uuidLike.test(parsed.id) ? parsed.id.toLowerCase() : parsed.id);
}
