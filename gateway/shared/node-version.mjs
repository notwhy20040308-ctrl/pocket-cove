export const MIN_NODE_MAJOR = 22;
export const MIN_NODE_MINOR = 13;
export const MIN_NODE_PATCH = 0;
export const MIN_NODE_VERSION = `${MIN_NODE_MAJOR}.${MIN_NODE_MINOR}.${MIN_NODE_PATCH}`;

export function parseNodeVersion(versionString) {
  if (typeof versionString !== "string") return null;
  const match = /^v?(\d+)\.(\d+)\.(\d+)/.exec(versionString.trim());
  if (!match) return null;
  return {
    major: Number(match[1]),
    minor: Number(match[2]),
    patch: Number(match[3]),
  };
}

export function isSupportedNodeVersion(versionString = process.version) {
  const parsed = parseNodeVersion(versionString);
  if (!parsed) return false;
  if (parsed.major !== MIN_NODE_MAJOR) return parsed.major > MIN_NODE_MAJOR;
  if (parsed.minor !== MIN_NODE_MINOR) return parsed.minor > MIN_NODE_MINOR;
  return parsed.patch >= MIN_NODE_PATCH;
}

export function formatUnsupportedNodeMessage(versionString = process.version) {
  const detected = typeof versionString === "string" && versionString.trim() ? versionString.trim() : "unknown";
  return [
    `Pocket Cove Gateway requires Node.js >= ${MIN_NODE_VERSION} (required for built-in node:sqlite).`,
    `Detected Node.js ${detected}. Please upgrade Node.js at https://nodejs.org/ and try again.`,
    `需要 Node.js >= ${MIN_NODE_VERSION}（内置 node:sqlite 所需），当前版本为 ${detected}，请前往 https://nodejs.org/ 升级后重试。`,
  ].join("\n");
}

export function assertSupportedNodeVersion(versionString = process.version) {
  if (!isSupportedNodeVersion(versionString)) {
    throw new Error(formatUnsupportedNodeMessage(versionString));
  }
  return true;
}
