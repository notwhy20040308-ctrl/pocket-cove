import {desktopEntryText} from "../tools/setup/desktop-entry-text.mjs";
import { randomBytes } from "node:crypto";
import { existsSync, readFileSync } from "node:fs";
import { copyFile, readFile, rename, rm, writeFile } from "node:fs/promises";
import { hostname } from "node:os";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";
import { HttpError, now, sameSecret } from "../shared/common.mjs";
import { body, isLoopback } from "./request.mjs";
import { json } from "./json-response.mjs";
import { discoverPlatforms } from "./runtime-routes.mjs";
import { defaultSetupProvider, firewallInventory } from "../tools/setup/setup-provider.mjs";
import { firewallHistory } from "../tools/setup/firewall-history.mjs";

const __SETUP_UI_DIR = dirname(fileURLToPath(import.meta.url));

function loadAppIconDataUri(assetName, androidMipmapRel) {
  const candidates = [
    join(__SETUP_UI_DIR, "assets", assetName),
    join(__SETUP_UI_DIR, "..", "..", "android-compose", "app", "src", "main", "res", androidMipmapRel),
  ];
  for (const filePath of candidates) {
    if (existsSync(filePath)) {
      return `data:image/webp;base64,${readFileSync(filePath).toString("base64")}`;
    }
  }
  return "";
}

const APP_ICON_DAY_DATA_URI = loadAppIconDataUri("app-icon-day.webp", join("mipmap-xxhdpi", "ic_launcher.webp"));
const APP_ICON_NIGHT_DATA_URI = loadAppIconDataUri("app-icon-night.webp", join("mipmap-night-xxhdpi", "ic_launcher.webp"));

const SETUP_CSP = [
  "default-src 'none'",
  "script-src 'unsafe-inline'",
  "style-src 'unsafe-inline'",
  "img-src 'self' data:",
  "connect-src 'self'",
  "base-uri 'none'",
  "form-action 'self'",
  "frame-ancestors 'none'",
].join("; ");

const VALID_BIND_HOSTS = new Set(["0.0.0.0", "127.0.0.1", "::1", "::"]);
const LOCAL_HOST_RE = /^(127\.0\.0\.1|localhost|\[::1\])(?::(\d{1,5}))?$/i;
const LOCAL_ORIGIN_RE = /^http:\/\/(127\.0\.0\.1|localhost|\[::1\])(?::(\d{1,5}))?$/i;
const CONTROL_CHARS_RE = /[\x00-\x1f\x7f]/;

export function applySetupSecurityHeaders(res) {
  if (typeof res.setHeader === "function") {
    res.setHeader("Cache-Control", "no-store");
    res.setHeader("X-Content-Type-Options", "nosniff");
    res.setHeader("X-Frame-Options", "DENY");
    res.setHeader("Referrer-Policy", "no-referrer");
    res.setHeader("Content-Security-Policy", SETUP_CSP);
  }
  if (typeof res.removeHeader === "function") {
    res.removeHeader("Access-Control-Allow-Origin");
  }
}

export function resolveSetupToken(configured) {
  if (typeof configured === "string" && configured.trim().length >= 32) {
    return configured.trim();
  }
  return randomBytes(32).toString("hex");
}

function resolveExpectedPort(req, config) {
  const localPort = req.socket?.localPort;
  if (Number.isInteger(localPort) && localPort > 0) return localPort;
  if (Number.isInteger(config?.port) && config.port > 0) return config.port;
  return null;
}

function isValidPortString(raw) {
  if (!raw || (raw.length > 1 && raw.startsWith("0"))) return false;
  const n = Number(raw);
  return Number.isInteger(n) && n >= 1 && n <= 65535;
}

export function isValidLocalHostHeader(hostHeader, actualPort) {
  if (typeof hostHeader !== "string" || !hostHeader || /\s/.test(hostHeader)) return false;
  const match = LOCAL_HOST_RE.exec(hostHeader);
  if (!match) return false;
  const portRaw = match[2];
  if (portRaw !== undefined) {
    if (!isValidPortString(portRaw)) return false;
    if (actualPort && Number(portRaw) !== actualPort) return false;
  }
  return true;
}

export function isValidLocalOriginHeader(originHeader, actualPort) {
  if (typeof originHeader !== "string" || !originHeader) return false;
  const match = LOCAL_ORIGIN_RE.exec(originHeader);
  if (!match) return false;
  const portRaw = match[2];
  if (portRaw !== undefined) {
    if (!isValidPortString(portRaw)) return false;
    if (actualPort && Number(portRaw) !== actualPort) return false;
  } else if (actualPort && actualPort !== 80) {
    return false;
  }
  return true;
}

export function maskSecret(value) {
  if (typeof value !== "string" || !value) return "";
  if (value.length <= 8) return "••••••••";
  return `${value.slice(0, 4)}••••${value.slice(-4)}`;
}

async function readRawConfigFile(configPath) {
  if (!configPath || !existsSync(configPath)) return null;
  const rawText = (await readFile(configPath, "utf8")).replace(/^\uFEFF/, "");
  const parsed = JSON.parse(rawText);
  if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
    throw new HttpError(500, "INVALID_CONFIG_FILE", "配置文件格式无效");
  }
  return parsed;
}

async function atomicUpdateConfigFile(configPath, provider, mutate) {
  const existing = await readRawConfigFile(configPath);
  if (!existing) {
    throw new HttpError(409, "CONFIG_PATH_UNAVAILABLE", "当前网关未绑定可写的配置文件");
  }
  const nextRaw = { ...existing };
  mutate(nextRaw);

  const tempPath = `${configPath}.tmp.${process.pid}.${randomBytes(4).toString("hex")}`;
  const serialized = JSON.stringify(nextRaw, null, 2) + "\n";
  try {
    await writeFile(tempPath, serialized, { encoding: "utf8", mode: 0o600 });
    try {
      await provider.validateConfigFile(tempPath);
    } catch (error) {
      throw new HttpError(422, "INVALID_CONFIG", error?.message || "配置校验未通过");
    }
    if (existsSync(configPath)) {
      await copyFile(configPath, `${configPath}.bak`);
    }
    await rename(tempPath, configPath);
    return nextRaw;
  } catch (error) {
    await rm(tempPath, { force: true }).catch(() => {});
    throw error;
  }
}

function readExtraValues(source, extraFields) {
  const values = {};
  for (const field of extraFields) {
    const raw = source?.[field.key];
    if (field.kind === "stringArray") {
      values[field.key] = Array.isArray(raw) ? raw.filter((item) => typeof item === "string") : [];
    } else {
      values[field.key] = typeof raw === "string" ? raw : "";
    }
  }
  return values;
}

function sameExtraValue(a, b, kind) {
  if (kind === "stringArray") {
    const left = Array.isArray(a) ? a : [];
    const right = Array.isArray(b) ? b : [];
    return left.length === right.length && left.every((item, idx) => item === right[idx]);
  }
  return (a ?? "") === (b ?? "");
}

function validateConfigPatch(payload, extraFields) {
  if (!payload || typeof payload !== "object" || Array.isArray(payload)) {
    throw new HttpError(400, "INVALID_JSON", "请提交 JSON 配置对象");
  }
  const patch = {};

  if (payload.host !== undefined) {
    if (typeof payload.host !== "string" || !VALID_BIND_HOSTS.has(payload.host.trim())) {
      throw new HttpError(422, "INVALID_CONFIG", "监听地址仅支持 0.0.0.0、127.0.0.1、:: 或 ::1");
    }
    patch.host = payload.host.trim();
  }

  if (payload.port !== undefined) {
    if (typeof payload.port !== "number" || !Number.isInteger(payload.port) || payload.port < 1024 || payload.port > 65535) {
      throw new HttpError(422, "INVALID_CONFIG", "端口必须是 1024 至 65535 之间的整数");
    }
    patch.port = payload.port;
  }

  for (const field of extraFields) {
    if (payload[field.key] === undefined) continue;
    const raw = payload[field.key];
    if (field.kind === "string") {
      if (raw === null) {
        patch[field.key] = "";
        continue;
      }
      if (typeof raw !== "string") {
        throw new HttpError(422, "INVALID_CONFIG", `${field.key} 必须是字符串`);
      }
      const trimmed = raw.trim();
      if (trimmed.length > (field.maxLength ?? 500) || CONTROL_CHARS_RE.test(trimmed)) {
        throw new HttpError(422, "INVALID_CONFIG", `${field.key} 长度超限或包含非法控制字符`);
      }
      patch[field.key] = trimmed;
    } else if (field.kind === "stringArray") {
      if (raw === null) {
        patch[field.key] = [];
        continue;
      }
      if (!Array.isArray(raw)) {
        throw new HttpError(422, "INVALID_CONFIG", `${field.key} 必须是字符串数组`);
      }
      if (raw.length > (field.maxItems ?? 32)) {
        throw new HttpError(422, "INVALID_CONFIG", `${field.key} 最多支持 ${field.maxItems ?? 32} 项`);
      }
      const cleaned = [];
      for (const item of raw) {
        if (typeof item !== "string") {
          throw new HttpError(422, "INVALID_CONFIG", `${field.key} 的每一项必须是字符串`);
        }
        const trimmed = item.trim();
        if (!trimmed || trimmed.length > (field.maxItemLength ?? 1024) || CONTROL_CHARS_RE.test(trimmed)) {
          throw new HttpError(422, "INVALID_CONFIG", `${field.key} 包含空项、超长路径或非法字符`);
        }
        cleaned.push(trimmed);
      }
      patch[field.key] = cleaned;
    }
  }

  return patch;
}

function classifyAdapterStatus(item) {
  if (item?.ready === true) return "ready";
  const detail = String(item?.detail ?? "");
  if (/未配置|未启用|not configured|not found|disabled/i.test(detail)) return "not_configured";
  return "issue";
}

function renderSetupHtml() {
  return `<!doctype html>
<html lang="zh-CN" data-skin="glass" data-theme="dark">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>Pocket Cove · Local Setup</title>
<link id="faviconLink" rel="icon" type="image/webp" href="${APP_ICON_NIGHT_DATA_URI || APP_ICON_DAY_DATA_URI}">
<style>
  :root {
    --font-sans: "Segoe UI Variable", "SF Pro Display", -apple-system, BlinkMacSystemFont, "Segoe UI", "PingFang SC", "Hiragino Sans GB", "Microsoft YaHei", sans-serif;
    --font-display: var(--font-sans);
    --font-mono: "Cascadia Code", "JetBrains Mono", ui-monospace, "SFMono-Regular", Menlo, Consolas, monospace;
    --radius-card: 22px;
    --radius-panel: 15px;
    --radius-ctrl: 11px;
    --radius-pill: 999px;
    --glass-blur: blur(26px) saturate(165%);
    --transition: 170ms cubic-bezier(0.22, 1, 0.36, 1);
  }

  /* ===== SKIN 1: LIQUID GLASS · DARK (Nocturnal Cobalt-Cyan-Emerald Aurora) ===== */
  :root[data-skin="glass"][data-theme="dark"] {
    color-scheme: dark;
    --bg: #040812;
    --bg-canvas:
      radial-gradient(ellipse 68% 48% at 12% 8%, rgba(29, 84, 200, 0.30), transparent 64%),
      radial-gradient(ellipse 60% 44% at 88% 18%, rgba(11, 140, 166, 0.25), transparent 62%),
      radial-gradient(ellipse 56% 42% at 78% 88%, rgba(14, 122, 92, 0.22), transparent 64%),
      radial-gradient(ellipse 52% 36% at 18% 86%, rgba(47, 102, 214, 0.18), transparent 64%),
      linear-gradient(155deg, #03060E 0%, #071021 52%, #030710 100%);
    --surface: rgba(12, 20, 36, 0.62);
    --surface-sub: rgba(7, 12, 24, 0.50);
    --surface-elev: rgba(18, 30, 52, 0.84);
    --surface-hover: rgba(255, 255, 255, 0.08);
    --border: rgba(173, 212, 245, 0.15);
    --border-strong: rgba(173, 212, 245, 0.26);
    --specular: inset 0 1px 0 rgba(255, 255, 255, 0.14);
    --shadow-card: var(--specular), 0 24px 60px -22px rgba(0, 4, 14, 0.84);
    --shadow-qr: 0 22px 46px -14px rgba(0, 6, 18, 0.72), 0 0 0 1px rgba(173, 212, 245, 0.22);
    --text: #F1F6FC;
    --text-muted: #93A8C0;
    --accent: #38BDF8;
    --accent-hover: #7DD3FC;
    --accent-soft: rgba(56, 189, 248, 0.15);
    --accent-border: rgba(56, 189, 248, 0.42);
    --accent-fg: #041523;
    --ok: #34D399;
    --ok-soft: rgba(52, 211, 153, 0.14);
    --warn: #F2A650;
    --warn-soft: rgba(242, 166, 80, 0.15);
    --err: #FB7185;
    --err-soft: rgba(251, 113, 133, 0.15);
    --muted-soft: rgba(147, 168, 192, 0.14);
    --qr-shell: rgba(255, 255, 255, 0.08);
    --qr-corner: #38BDF8;
    --tape-display: none;
    --unread-dot: #F43F5E;
    --unread-ring: rgba(12, 20, 36, 0.92);
    --modal-backdrop: rgba(2, 6, 16, 0.68);
    --modal-backdrop-blur: blur(8px);
  }

  /* ===== SKIN 1: LIQUID GLASS · LIGHT (Morning Dew Mint & Aqua Mist) ===== */
  :root[data-skin="glass"][data-theme="light"] {
    color-scheme: light;
    --bg: #E7F4F1;
    --bg-canvas:
      radial-gradient(ellipse 68% 48% at 14% 6%, rgba(66, 199, 153, 0.24), transparent 62%),
      radial-gradient(ellipse 58% 46% at 88% 12%, rgba(74, 210, 228, 0.24), transparent 62%),
      radial-gradient(ellipse 52% 40% at 82% 88%, rgba(107, 190, 226, 0.22), transparent 62%),
      radial-gradient(ellipse 56% 42% at 18% 82%, rgba(156, 243, 194, 0.22), transparent 64%),
      linear-gradient(155deg, #EEF8F5 0%, #E3F3F7 54%, #F2FAF8 100%);
    --surface: rgba(255, 255, 255, 0.66);
    --surface-sub: rgba(255, 255, 255, 0.44);
    --surface-elev: rgba(255, 255, 255, 0.88);
    --surface-hover: rgba(15, 138, 110, 0.08);
    --border: rgba(255, 255, 255, 0.85);
    --border-strong: rgba(15, 76, 86, 0.16);
    --specular: inset 0 1px 0 rgba(255, 255, 255, 0.96);
    --shadow-card: var(--specular), 0 18px 44px -18px rgba(13, 68, 76, 0.16), 0 1px 3px rgba(13, 68, 76, 0.06);
    --shadow-qr: 0 16px 36px -14px rgba(13, 68, 76, 0.18), 0 0 0 1px rgba(15, 76, 86, 0.09);
    --text: #0C2220;
    --text-muted: #4D6A68;
    --accent: #0E8A6E;
    --accent-hover: #0A6F58;
    --accent-soft: rgba(14, 138, 110, 0.12);
    --accent-border: rgba(14, 138, 110, 0.36);
    --accent-fg: #FFFFFF;
    --ok: #107C58;
    --ok-soft: rgba(16, 124, 88, 0.12);
    --warn: #9A4D0B;
    --warn-soft: rgba(154, 77, 11, 0.12);
    --err: #C83E4D;
    --err-soft: rgba(200, 62, 77, 0.11);
    --muted-soft: rgba(77, 106, 104, 0.11);
    --qr-shell: rgba(255, 255, 255, 0.82);
    --qr-corner: #0E8A6E;
    --tape-display: none;
    --unread-dot: #DC2626;
    --unread-ring: rgba(255, 255, 255, 0.96);
    --modal-backdrop: rgba(12, 34, 32, 0.28);
    --modal-backdrop-blur: blur(8px);
  }

  /* ===== SKIN 2: PAPER JOURNAL · LIGHT (Archival Cotton Paper & Vermilion Seal) ===== */
  :root[data-skin="paper"][data-theme="light"] {
    color-scheme: light;
    --font-display: Georgia, "Noto Serif SC", "Songti SC", "STSong", serif;
    --radius-card: 10px;
    --radius-panel: 7px;
    --radius-ctrl: 7px;
    --glass-blur: none;
    --bg: #F6F1E5;
    --bg-canvas:
      radial-gradient(rgba(98, 87, 75, 0.11) 0.9px, transparent 0.9px),
      linear-gradient(180deg, #F8F3E8 0%, #F4EEE0 100%);
    --bg-size: 20px 20px, 100% 100%;
    --surface: #FBF8F1;
    --surface-sub: #F0E8D8;
    --surface-elev: #FFFDF8;
    --surface-hover: #EAE0CC;
    --border: #D5C8B3;
    --border-strong: #B8A58B;
    --specular: inset 0 1px 0 rgba(255, 252, 243, 0.7);
    --shadow-card: 2px 3px 0 rgba(77, 61, 40, 0.08);
    --shadow-qr: 3px 4px 0 rgba(77, 61, 40, 0.13);
    --text: #231E19;
    --text-muted: #62574B;
    --accent: #C4452B;
    --accent-hover: #A43620;
    --accent-soft: rgba(196, 69, 43, 0.10);
    --accent-border: rgba(196, 69, 43, 0.42);
    --accent-fg: #FFFCF3;
    --ok: #1B5E42;
    --ok-soft: rgba(27, 94, 66, 0.11);
    --warn: #8B4E12;
    --warn-soft: rgba(139, 78, 18, 0.11);
    --err: #A82824;
    --err-soft: rgba(168, 40, 36, 0.10);
    --muted-soft: rgba(98, 87, 75, 0.10);
    --qr-shell: #F0E4CD;
    --qr-corner: #C4452B;
    --tape-display: block;
    --tape-color: rgba(213, 177, 118, 0.72);
    --unread-dot: #C4452B;
    --unread-ring: #FBF8F1;
    --modal-backdrop: rgba(35, 30, 25, 0.42);
    --modal-backdrop-blur: none;
  }

  /* ===== SKIN 2: PAPER JOURNAL · DARK (Night Ink Stationery) ===== */
  :root[data-skin="paper"][data-theme="dark"] {
    color-scheme: dark;
    --font-display: Georgia, "Noto Serif SC", "Songti SC", "STSong", serif;
    --radius-card: 10px;
    --radius-panel: 7px;
    --radius-ctrl: 7px;
    --glass-blur: none;
    --bg: #1A1714;
    --bg-canvas:
      radial-gradient(rgba(239, 231, 218, 0.06) 0.9px, transparent 0.9px),
      linear-gradient(180deg, #1C1915 0%, #171411 100%);
    --bg-size: 20px 20px, 100% 100%;
    --surface: #231F1B;
    --surface-sub: #1E1A16;
    --surface-elev: #2B2620;
    --surface-hover: #332D26;
    --border: #3C342B;
    --border-strong: #564B3E;
    --specular: inset 0 1px 0 rgba(255, 252, 243, 0.05);
    --shadow-card: 2px 3px 0 rgba(8, 7, 6, 0.45);
    --shadow-qr: 3px 4px 0 rgba(8, 7, 6, 0.55);
    --text: #EFE7DA;
    --text-muted: #B6A998;
    --accent: #EDA28B;
    --accent-hover: #F5B8A5;
    --accent-soft: rgba(237, 162, 139, 0.14);
    --accent-border: rgba(237, 162, 139, 0.44);
    --accent-fg: #1F1914;
    --ok: #7BC49F;
    --ok-soft: rgba(123, 196, 159, 0.14);
    --warn: #E5BA83;
    --warn-soft: rgba(229, 186, 131, 0.14);
    --err: #F08A8A;
    --err-soft: rgba(240, 138, 138, 0.14);
    --muted-soft: rgba(182, 169, 152, 0.13);
    --qr-shell: #302922;
    --qr-corner: #EDA28B;
    --tape-display: block;
    --tape-color: rgba(166, 127, 82, 0.62);
    --unread-dot: #E05A47;
    --unread-ring: #231F1B;
    --modal-backdrop: rgba(10, 8, 6, 0.68);
    --modal-backdrop-blur: none;
  }

  * { box-sizing: border-box; }
  html, body {
    margin: 0;
    padding: 0;
    min-height: 100%;
    background-color: var(--bg);
    background-image: var(--bg-canvas);
    background-size: var(--bg-size, cover);
    background-attachment: fixed;
    color: var(--text);
    font-family: var(--font-sans);
    font-size: 14px;
    line-height: 1.5;
    -webkit-font-smoothing: antialiased;
  }

  .shell {
    max-width: 980px;
    margin: 0 auto;
    padding: 18px 22px 48px;
  }

  /* ===== HEADER ===== */
  .topbar {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 12px;
    padding: 4px 2px 16px;
    flex-wrap: wrap;
  }
  :root[data-skin="paper"] .topbar {
    padding-bottom: 14px;
    margin-bottom: 16px;
    border-bottom: 2px double var(--border-strong);
  }
  .brand {
    display: flex;
    align-items: center;
    gap: 11px;
    min-width: 0;
  }
  .brand-emblem {
    width: 34px;
    height: 34px;
    flex-shrink: 0;
    display: grid;
    place-items: center;
    border-radius: 9px;
    overflow: hidden;
    box-shadow: 0 2px 8px rgba(0, 0, 0, 0.24), inset 0 0 0 1px rgba(255, 255, 255, 0.14);
  }
  :root[data-theme="light"] .brand-emblem {
    box-shadow: 0 2px 8px rgba(15, 23, 42, 0.12), inset 0 0 0 1px rgba(15, 23, 42, 0.08);
  }
  .brand-emblem img.brand-icon {
    width: 34px;
    height: 34px;
    display: block;
    object-fit: cover;
  }
  :root[data-theme="dark"] .brand-emblem img.brand-icon-day,
  :root[data-theme="light"] .brand-emblem img.brand-icon-night {
    display: none;
  }
  .brand-title {
    display: flex;
    align-items: center;
    gap: 9px;
    flex-wrap: wrap;
  }
  .brand-title h1 {
    margin: 0;
    font-family: var(--font-display);
    font-size: 19px;
    font-weight: 720;
    letter-spacing: -0.02em;
    line-height: 1.15;
  }
  .status-pill {
    display: inline-flex;
    align-items: center;
    gap: 6px;
    padding: 3px 10px;
    border-radius: var(--radius-pill);
    font-size: 11.5px;
    font-weight: 600;
    background: var(--surface);
    color: var(--text-muted);
    border: 1px solid var(--border);
    backdrop-filter: var(--glass-blur);
    -webkit-backdrop-filter: var(--glass-blur);
    font-variant-numeric: tabular-nums;
  }
  .live-dot {
    width: 7px;
    height: 7px;
    border-radius: 50%;
    background: var(--ok);
    box-shadow: 0 0 0 3px var(--ok-soft);
    flex-shrink: 0;
  }
  .live-dot.offline {
    background: var(--err);
    box-shadow: 0 0 0 3px var(--err-soft);
  }

  .header-dock {
    display: flex;
    align-items: center;
    gap: 6px;
    flex-wrap: wrap;
  }
  .skin-switch {
    display: inline-flex;
    align-items: center;
    padding: 3px;
    border-radius: var(--radius-pill);
    background: var(--surface);
    border: 1px solid var(--border);
    backdrop-filter: var(--glass-blur);
    -webkit-backdrop-filter: var(--glass-blur);
    box-shadow: var(--specular);
    gap: 2px;
  }
  :root[data-skin="paper"] .skin-switch {
    border-radius: var(--radius-ctrl);
  }
  .skin-switch button {
    border: 1px solid transparent;
    background: transparent;
    color: var(--text-muted);
    padding: 4px 10px;
    font-size: 12px;
    font-weight: 600;
    border-radius: var(--radius-pill);
    height: 27px;
  }
  :root[data-skin="paper"] .skin-switch button {
    border-radius: 5px;
  }
  .skin-switch button.active {
    background: var(--accent-soft);
    color: var(--accent);
    border-color: var(--accent-border);
  }

  /* ===== BUTTONS ===== */
  button {
    font-family: var(--font-sans);
    font-size: 12.5px;
    font-weight: 600;
    border-radius: var(--radius-ctrl);
    border: 1px solid var(--border-strong);
    background: var(--surface);
    color: var(--text);
    padding: 6px 12px;
    cursor: pointer;
    transition: background var(--transition), border-color var(--transition), color var(--transition), transform 110ms ease, box-shadow var(--transition);
    display: inline-flex;
    align-items: center;
    justify-content: center;
    gap: 6px;
    white-space: nowrap;
    line-height: 1.2;
  }
  button svg {
    width: 14px;
    height: 14px;
    flex-shrink: 0;
  }
  button:hover:not(:disabled) {
    background: var(--surface-hover);
    transform: translateY(-0.5px);
  }
  button:active:not(:disabled) {
    transform: translateY(0.5px);
  }
  button:disabled {
    opacity: 0.48;
    cursor: not-allowed;
  }
  button.primary {
    background: var(--accent);
    border-color: var(--accent);
    color: var(--accent-fg);
    box-shadow: 0 6px 18px -8px var(--accent);
  }
  :root[data-skin="paper"] button.primary {
    box-shadow: 1px 2px 0 rgba(35, 30, 25, 0.16);
  }
  button.primary:hover:not(:disabled) {
    background: var(--accent-hover);
    border-color: var(--accent-hover);
  }
  button.danger-soft {
    color: var(--err);
    border-color: rgba(251, 113, 133, 0.34);
    background: var(--err-soft);
  }
  button.danger-soft:hover:not(:disabled) {
    border-color: var(--err);
  }
  button.ghost {
    border-color: transparent;
    background: transparent;
    color: var(--text-muted);
  }
  button.ghost:hover:not(:disabled) {
    background: var(--surface-hover);
    color: var(--text);
  }
  button.dock-btn {
    height: 33px;
    padding: 0 10px;
    border-radius: var(--radius-pill);
    background: var(--surface);
    border: 1px solid var(--border);
    backdrop-filter: var(--glass-blur);
    -webkit-backdrop-filter: var(--glass-blur);
    box-shadow: var(--specular);
    color: var(--text);
  }
  :root[data-skin="paper"] button.dock-btn {
    border-radius: var(--radius-ctrl);
  }
  button.icon-only {
    width: 32px;
    height: 32px;
    padding: 0;
  }
  button.mini {
    height: 29px;
    padding: 0 10px;
    font-size: 12px;
  }

  /* ===== SURFACES ===== */
  .stack {
    display: flex;
    flex-direction: column;
    gap: 18px;
  }
  .surface-card {
    background: var(--surface);
    border: 1px solid var(--border);
    border-radius: var(--radius-card);
    box-shadow: var(--shadow-card);
    backdrop-filter: var(--glass-blur);
    -webkit-backdrop-filter: var(--glass-blur);
    padding: 22px 24px;
  }
  @media (max-width: 640px) {
    .shell { padding: 14px 14px 40px; }
    .surface-card { padding: 16px; }
  }

  /* ===== HERO PAIRING STUDIO (ABOVE THE FOLD) ===== */
  .hero-grid {
    display: grid;
    grid-template-columns: 314px minmax(0, 1fr);
    gap: 24px;
    align-items: start;
  }
  @media (max-width: 800px) {
    .hero-grid { grid-template-columns: 1fr; }
  }

  .qr-stage {
    display: flex;
    flex-direction: column;
    align-items: center;
    gap: 11px;
    padding: 16px 14px 14px;
    border-radius: calc(var(--radius-card) - 4px);
    background: var(--surface-sub);
    border: 1px solid var(--border);
  }
  .qr-bezel {
    position: relative;
    width: 224px;
    height: 224px;
    padding: 10px;
    border-radius: 20px;
    background: var(--qr-shell);
    box-shadow: var(--shadow-qr);
    display: grid;
    place-items: center;
  }
  :root[data-skin="paper"] .qr-bezel {
    border-radius: 6px;
    border: 1px solid var(--border-strong);
    padding: 9px;
  }
  .qr-tape {
    display: var(--tape-display);
    position: absolute;
    top: -8px;
    left: 50%;
    transform: translateX(-50%) rotate(-1.5deg);
    width: 72px;
    height: 15px;
    background: var(--tape-color);
    border-radius: 2px;
    pointer-events: none;
  }
  .qr-inner {
    position: relative;
    width: 100%;
    height: 100%;
    padding: 4px;
    border-radius: 13px;
    background: #FFFFFF;
    display: grid;
    place-items: center;
  }
  :root[data-skin="paper"] .qr-inner {
    border-radius: 3px;
  }
  :root[data-skin="glass"] .qr-inner::before,
  :root[data-skin="glass"] .qr-inner::after {
    content: "";
    position: absolute;
    width: 16px;
    height: 16px;
    border-color: var(--qr-corner);
    border-style: solid;
    pointer-events: none;
    opacity: 0.72;
  }
  :root[data-skin="glass"] .qr-inner::before {
    top: 5px;
    left: 5px;
    border-width: 2px 0 0 2px;
    border-top-left-radius: 6px;
  }
  :root[data-skin="glass"] .qr-inner::after {
    bottom: 5px;
    right: 5px;
    border-width: 0 2px 2px 0;
    border-bottom-right-radius: 6px;
  }
  .qr-wrap {
    width: 100%;
    height: 100%;
    display: grid;
    place-items: center;
  }
  .qr-wrap svg {
    width: 100%;
    height: 100%;
    display: block;
    border-radius: 3px;
  }

  .qr-endpoint {
    font-family: var(--font-mono);
    font-size: 11px;
    color: var(--text-muted);
    opacity: 0.8;
    max-width: 100%;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  /* Address pills + collapsible "+N" extra popover (subdued metadata under QR) */
  .addr-bar {
    position: relative;
    width: 100%;
    display: flex;
    flex-wrap: wrap;
    justify-content: center;
    gap: 5px;
  }
  .pill {
    padding: 3.5px 8px;
    border-radius: var(--radius-pill);
    font-size: 11px;
    font-weight: 550;
    border: 1px solid var(--border);
    background: transparent;
    color: var(--text-muted);
    gap: 4px;
  }
  :root[data-skin="paper"] .pill {
    border-radius: 6px;
  }
  .pill.active {
    background: var(--surface-elev);
    border-color: var(--border-strong);
    color: var(--text);
    font-weight: 620;
  }
  .pill-rec {
    font-size: 9.5px;
    font-weight: 650;
    padding: 1px 5px;
    border-radius: var(--radius-pill);
    background: var(--accent-soft);
    color: var(--accent);
    line-height: 1.25;
  }
  .more-wrap {
    position: relative;
  }
  .more-menu {
    position: absolute;
    top: calc(100% + 6px);
    right: 0;
    min-width: 218px;
    padding: 6px;
    border-radius: var(--radius-panel);
    background: var(--surface-elev);
    border: 1px solid var(--border-strong);
    box-shadow: var(--shadow-card);
    backdrop-filter: var(--glass-blur);
    -webkit-backdrop-filter: var(--glass-blur);
    z-index: 20;
    display: flex;
    flex-direction: column;
    gap: 3px;
  }
  .more-menu button {
    width: 100%;
    justify-content: space-between;
    border-color: transparent;
    background: transparent;
    padding: 6px 9px;
    font-size: 12px;
    font-family: var(--font-mono);
    color: var(--text);
  }
  .more-menu button:hover {
    background: var(--surface-hover);
  }
  .more-menu button.active {
    background: var(--accent-soft);
    color: var(--accent);
  }
  .more-tag {
    font-family: var(--font-sans);
    font-size: 10.5px;
    color: var(--text-muted);
  }

  .uri-action {
    width: 100%;
    display: flex;
    flex-direction: column;
    gap: 5px;
    padding-top: 2px;
  }
  .uri-copy-btn {
    width: 100%;
    height: 33px;
    border-radius: var(--radius-pill);
    background: var(--surface);
    border: 1px solid var(--border-strong);
    color: var(--text-muted);
    font-size: 12px;
    font-weight: 600;
  }
  .uri-copy-btn:hover {
    background: var(--surface-hover);
    color: var(--text);
  }
  :root[data-skin="paper"] .uri-copy-btn {
    border-radius: var(--radius-ctrl);
  }
  .uri-preview {
    font-family: var(--font-mono);
    font-size: 10.5px;
    color: var(--text-muted);
    text-align: center;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
    opacity: 0.92;
    padding: 0 4px;
  }

  /* ===== RIGHT CONTROL STACK ===== */
  .right-stack {
    display: flex;
    flex-direction: column;
    gap: 12px;
    min-width: 0;
  }
  .hero-lead {
    display: flex;
    flex-direction: column;
    gap: 9px;
    padding: 2px 2px 2px;
  }
  .hero-title-row {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 10px;
    flex-wrap: wrap;
  }
  .hero-headline {
    margin: 0;
    font-family: var(--font-display);
    font-size: 20px;
    font-weight: 720;
    letter-spacing: -0.02em;
    line-height: 1.25;
  }
  .hero-scan-callout {
    display: flex;
    align-items: center;
    gap: 10px;
    padding: 11px 14px;
    border-radius: var(--radius-panel);
    background: var(--accent-soft);
    border: 1px solid var(--accent-border);
    color: var(--text);
    box-shadow: var(--specular);
  }
  .hero-scan-icon {
    width: 28px;
    height: 28px;
    border-radius: 9px;
    background: var(--accent);
    color: var(--accent-fg);
    display: grid;
    place-items: center;
    flex-shrink: 0;
  }
  :root[data-skin="paper"] .hero-scan-icon {
    border-radius: 6px;
  }
  .hero-scan-icon svg {
    width: 16px;
    height: 16px;
  }
  .hero-tip {
    margin: 0;
    font-size: 13.5px;
    font-weight: 640;
    color: var(--text);
    line-height: 1.4;
  }
  .demo-note {
    display: inline-flex;
    align-items: center;
    gap: 6px;
    padding: 3.5px 9px;
    border-radius: var(--radius-pill);
    background: var(--surface-sub);
    border: 1px solid var(--border);
    font-size: 11px;
    color: var(--text-muted);
    line-height: 1.3;
  }
  :root[data-skin="paper"] .demo-note {
    border-radius: 6px;
  }
  .demo-dot {
    width: 5px;
    height: 5px;
    border-radius: 50%;
    background: var(--text-muted);
    opacity: 0.72;
    flex-shrink: 0;
  }

  /* Conditional blocking firewall rules card (hidden unless block rule detected) */
  .fw-block-box {
    padding: 11px 13px;
    border-radius: var(--radius-ctrl);
    background: var(--warn-soft);
    border: 1px solid color-mix(in srgb, var(--warn) 34%, transparent);
    display: flex;
    flex-direction: column;
    gap: 9px;
  }
  .fw-block-title {
    font-size: 12.5px;
    font-weight: 680;
    color: var(--warn);
    line-height: 1.35;
  }
  .fw-block-desc {
    margin: 0;
    font-size: 12px;
    color: var(--text);
    line-height: 1.5;
  }
  .fw-block-list {
    display: flex;
    flex-direction: column;
    gap: 8px;
  }
  .fw-block-item {
    padding: 8px 10px;
    border-radius: 9px;
    background: var(--surface);
    border: 1px solid var(--border);
    display: flex;
    flex-direction: column;
    gap: 6px;
  }
  .fw-block-rule-name {
    font-family: var(--font-mono);
    font-size: 11.5px;
    font-weight: 600;
    color: var(--text);
    word-break: break-word;
  }
  .fw-block-cmd-row {
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    gap: 8px;
  }
  .fw-block-cmd-row .mono-code {
    flex: 1 1 220px;
    min-width: 0;
    font-size: 11px;
    padding: 6px 8px;
  }
  .fw-block-copy-btn {
    flex-shrink: 0;
    min-width: 114px;
  }
  .fw-block-hint {
    margin: 0;
    padding-inline-start: 1.45em;
    font-size: 12px;
    color: var(--text);
    opacity: 0.92;
    line-height: 1.55;
  }
  .fw-block-hint li + li {
    margin-top: 3px;
  }

  /* Compact sleek module tiles */
  .tile {
    padding: 13px 15px;
    border-radius: var(--radius-panel);
    background: var(--surface-sub);
    border: 1px solid var(--border);
    display: flex;
    flex-direction: column;
    gap: 10px;
  }
  .tile-row {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 10px;
    flex-wrap: wrap;
  }
  .tile-left {
    display: flex;
    align-items: center;
    gap: 9px;
    min-width: 0;
    flex: 1 1 200px;
  }
  .tile-label {
    font-size: 12px;
    font-weight: 660;
    color: var(--text-muted);
    white-space: nowrap;
  }
  .tile-title {
    font-size: 13px;
    font-weight: 660;
    color: var(--text);
    white-space: nowrap;
  }
  .mono-pill {
    flex: 1 1 130px;
    min-width: 0;
    padding: 5px 10px;
    border-radius: var(--radius-ctrl);
    background: var(--surface);
    border: 1px solid var(--border);
    font-family: var(--font-mono);
    font-size: 12px;
    color: var(--text);
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }
  .mono-code {
    padding: 8px 10px;
    border-radius: var(--radius-ctrl);
    background: var(--surface);
    border: 1px solid var(--border);
    font-family: var(--font-mono);
    font-size: 11.5px;
    color: var(--text);
    word-break: break-all;
    line-height: 1.45;
  }
  .btn-group {
    display: inline-flex;
    align-items: center;
    gap: 5px;
    flex-wrap: wrap;
  }

  /* Status dot & tag */
  .dot {
    width: 8px;
    height: 8px;
    border-radius: 50%;
    flex-shrink: 0;
    background: var(--text-muted);
  }
  .dot.ok, .dot.ready, .dot.pass { background: var(--ok); box-shadow: 0 0 0 3px var(--ok-soft); }
  .dot.warn { background: var(--warn); box-shadow: 0 0 0 3px var(--warn-soft); }
  .dot.err, .dot.issue, .dot.error { background: var(--err); box-shadow: 0 0 0 3px var(--err-soft); }
  .dot.neutral, .dot.not_configured, .dot.skipped { background: var(--text-muted); opacity: 0.65; }

  .tag {
    display: inline-flex;
    align-items: center;
    padding: 2px 8px;
    border-radius: var(--radius-pill);
    font-size: 11px;
    font-weight: 640;
    white-space: nowrap;
    flex-shrink: 0;
  }
  :root[data-skin="paper"] .tag { border-radius: 5px; }
  .tag.ok, .tag.ready, .tag.pass { background: var(--ok-soft); color: var(--ok); }
  .tag.warn { background: var(--warn-soft); color: var(--warn); }
  .tag.err, .tag.issue, .tag.error { background: var(--err-soft); color: var(--err); }
  .tag.neutral, .tag.not_configured, .tag.skipped { background: var(--muted-soft); color: var(--text-muted); }

  /* Inline confirmation / info sheet inside firewall tile */
  .sheet {
    padding: 11px 13px;
    border-radius: var(--radius-ctrl);
    background: var(--surface-elev);
    border: 1px solid var(--border-strong);
    display: flex;
    flex-direction: column;
    gap: 8px;
  }
  .sheet-title {
    font-size: 12.5px;
    font-weight: 680;
    color: var(--text);
  }
  .sheet-body {
    margin: 0;
    font-size: 12px;
    color: var(--text-muted);
    line-height: 1.5;
  }

  /* Compact adapter grid */
  .adapter-grid {
    display: grid;
    grid-template-columns: repeat(auto-fit, minmax(195px, 1fr));
    gap: 8px;
  }
  .adapter-chip {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 8px;
    padding: 9px 11px;
    border-radius: var(--radius-ctrl);
    background: var(--surface);
    border: 1px solid var(--border);
    min-width: 0;
  }
  .adapter-meta {
    display: flex;
    align-items: center;
    gap: 8px;
    min-width: 0;
  }
  .adapter-text {
    display: flex;
    flex-direction: column;
    min-width: 0;
  }
  .adapter-name {
    font-size: 12.5px;
    font-weight: 660;
    line-height: 1.25;
  }
  .adapter-sub {
    font-size: 11px;
    color: var(--text-muted);
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  .diag-list {
    display: flex;
    flex-direction: column;
    gap: 6px;
    padding-top: 8px;
    border-top: 1px solid var(--border);
  }
  .diag-row {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 10px;
    font-size: 12px;
    padding: 5px 8px;
    border-radius: 8px;
    background: var(--surface);
  }
  .diag-left {
    display: flex;
    align-items: center;
    gap: 8px;
    min-width: 0;
  }
  .diag-summary {
    color: var(--text-muted);
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  /* ===== SETTINGS CARD (BELOW FOLD) ===== */
  .card-head {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 12px;
    margin-bottom: 16px;
    flex-wrap: wrap;
  }
  .card-title {
    margin: 0;
    font-family: var(--font-display);
    font-size: 16px;
    font-weight: 700;
    letter-spacing: -0.015em;
  }
  .path-caption {
    font-family: var(--font-mono);
    font-size: 11px;
    color: var(--text-muted);
    overflow: hidden;
    text-overflow: ellipsis;
    max-width: 100%;
  }
  .form-row-top {
    display: grid;
    grid-template-columns: minmax(0, 1fr) 144px;
    gap: 14px;
    margin-bottom: 14px;
  }
  .fields-grid {
    display: grid;
    grid-template-columns: repeat(2, minmax(0, 1fr));
    gap: 14px;
  }
  @media (max-width: 680px) {
    .form-row-top, .fields-grid { grid-template-columns: 1fr; }
  }
  .field-label {
    display: block;
    font-size: 12px;
    font-weight: 640;
    color: var(--text-muted);
    margin-bottom: 6px;
  }
  .field-hint {
    font-size: 11.5px;
    color: var(--text-muted);
    margin-top: 4px;
    opacity: 0.85;
  }
  .seg {
    display: inline-grid;
    grid-template-columns: 1fr 1fr;
    gap: 4px;
    padding: 4px;
    border-radius: var(--radius-ctrl);
    background: var(--surface-sub);
    border: 1px solid var(--border);
    width: 100%;
  }
  .seg button {
    border: 1px solid transparent;
    background: transparent;
    color: var(--text-muted);
    padding: 6px 10px;
    border-radius: calc(var(--radius-ctrl) - 3px);
  }
  .seg button.active {
    background: var(--surface-elev);
    color: var(--text);
    border-color: var(--border-strong);
    box-shadow: 0 2px 6px rgba(0, 0, 0, 0.10);
  }
  input[type="text"], input[type="number"], input[type="password"], textarea {
    width: 100%;
    padding: 8px 11px;
    border-radius: var(--radius-ctrl);
    border: 1px solid var(--border-strong);
    background: var(--surface-elev);
    color: var(--text);
    font-family: var(--font-mono);
    font-size: 12.5px;
    outline: none;
    transition: border-color var(--transition), box-shadow var(--transition);
  }
  textarea {
    min-height: 66px;
    resize: vertical;
    line-height: 1.45;
  }
  input:focus, textarea:focus {
    border-color: var(--accent);
    box-shadow: 0 0 0 3px var(--accent-soft);
  }
  details.advanced {
    margin-top: 12px;
    padding: 10px 13px;
    border-radius: var(--radius-ctrl);
    background: var(--surface-sub);
    border: 1px solid var(--border);
  }
  details.advanced summary {
    cursor: pointer;
    font-size: 12px;
    font-weight: 640;
    color: var(--text-muted);
    user-select: none;
  }
  details.advanced[open] summary {
    margin-bottom: 10px;
  }
  .form-foot {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 12px;
    flex-wrap: wrap;
    margin-top: 14px;
    padding-top: 12px;
    border-top: 1px solid var(--border);
  }

  .banner {
    padding: 8px 12px;
    border-radius: var(--radius-ctrl);
    font-size: 12px;
    border: 1px solid transparent;
    line-height: 1.45;
  }
  .banner.warn { background: var(--warn-soft); color: var(--warn); border-color: color-mix(in srgb, var(--warn) 34%, transparent); }
  .banner.ok { background: var(--ok-soft); color: var(--ok); border-color: rgba(52, 211, 153, 0.26); }
  .banner.err { background: var(--err-soft); color: var(--err); border-color: rgba(251, 113, 133, 0.28); }

  .auth-card {
    max-width: 440px;
    margin: 56px auto 0;
  }
  .hidden { display: none !important; }
  .confirm-inline { display: inline-flex; align-items: center; gap: 5px; }

  /* ===== HEADER MORE MENU & UNREAD DOT ===== */
  .header-more-wrap {
    position: relative;
    display: inline-flex;
  }
  .header-more-btn {
    position: relative;
  }
  .unread-dot {
    position: absolute;
    top: 4px;
    right: 4px;
    width: 8px;
    height: 8px;
    border-radius: 50%;
    background: var(--unread-dot);
    box-shadow: 0 0 0 2px var(--unread-ring);
    pointer-events: none;
  }
  .header-dropdown {
    position: absolute;
    top: calc(100% + 8px);
    right: 0;
    min-width: 204px;
    padding: 6px;
    border-radius: var(--radius-panel);
    background: var(--surface-elev);
    border: 1px solid var(--border-strong);
    box-shadow: var(--shadow-card);
    backdrop-filter: var(--glass-blur);
    -webkit-backdrop-filter: var(--glass-blur);
    z-index: 40;
    display: flex;
    flex-direction: column;
    gap: 2px;
  }
  .header-dropdown-item {
    width: 100%;
    justify-content: space-between;
    border-color: transparent;
    background: transparent;
    color: var(--text);
    padding: 8px 10px;
    font-size: 12.5px;
    font-weight: 600;
    border-radius: calc(var(--radius-panel) - 5px);
  }
  :root[data-skin="paper"] .header-dropdown-item {
    border-radius: 5px;
  }
  .header-dropdown-item:hover:not(:disabled) {
    background: var(--surface-hover);
    transform: none;
  }
  .header-dropdown-label {
    display: inline-flex;
    align-items: center;
    gap: 8px;
    min-width: 0;
  }
  .unread-dot-inline {
    width: 7px;
    height: 7px;
    border-radius: 50%;
    background: var(--unread-dot);
    flex-shrink: 0;
  }

  /* ===== FIREWALL HISTORY MODAL ===== */
  .modal-backdrop {
    position: fixed;
    inset: 0;
    z-index: 60;
    display: grid;
    place-items: center;
    padding: 20px;
    background: var(--modal-backdrop);
    backdrop-filter: var(--modal-backdrop-blur);
    -webkit-backdrop-filter: var(--modal-backdrop-blur);
  }
  .modal-card {
    width: min(640px, 100%);
    max-height: min(84vh, 740px);
    display: flex;
    flex-direction: column;
    border-radius: var(--radius-card);
    background: var(--surface-elev);
    border: 1px solid var(--border-strong);
    box-shadow: var(--shadow-card);
    backdrop-filter: var(--glass-blur);
    -webkit-backdrop-filter: var(--glass-blur);
    overflow: hidden;
  }
  .modal-head {
    display: flex;
    align-items: flex-start;
    justify-content: space-between;
    gap: 12px;
    padding: 18px 20px 14px;
    border-bottom: 1px solid var(--border);
  }
  :root[data-skin="paper"] .modal-head {
    border-bottom: 1px solid var(--border-strong);
  }
  .modal-head-text {
    display: flex;
    flex-direction: column;
    gap: 4px;
    min-width: 0;
  }
  .modal-title {
    margin: 0;
    font-family: var(--font-display);
    font-size: 16.5px;
    font-weight: 720;
    letter-spacing: -0.015em;
    color: var(--text);
    line-height: 1.25;
  }
  .modal-subtitle {
    margin: 0;
    font-size: 12px;
    color: var(--text-muted);
    line-height: 1.45;
  }
  .modal-banner-slot {
    padding: 12px 20px 0;
    display: flex;
    flex-direction: column;
    gap: 8px;
  }
  .modal-tip {
    padding: 9px 12px;
    border-radius: var(--radius-ctrl);
    background: var(--surface-sub);
    border: 1px solid var(--border);
    font-size: 12px;
    color: var(--text-muted);
    line-height: 1.5;
  }
  .modal-body {
    flex: 1 1 auto;
    min-height: 0;
    overflow-y: auto;
    padding: 14px 20px 18px;
    display: flex;
    flex-direction: column;
    gap: 10px;
  }
  .modal-empty {
    padding: 28px 16px;
    text-align: center;
    font-size: 12.5px;
    color: var(--text-muted);
    line-height: 1.6;
    border-radius: var(--radius-panel);
    background: var(--surface-sub);
    border: 1px dashed var(--border-strong);
  }
  .modal-foot {
    padding: 12px 20px 16px;
    border-top: 1px solid var(--border);
    display: flex;
    justify-content: center;
  }
  .fw-history-list {
    display: flex;
    flex-direction: column;
    gap: 10px;
  }
  .fw-hist-item {
    padding: 12px 14px;
    border-radius: var(--radius-panel);
    background: var(--surface-sub);
    border: 1px solid var(--border);
    display: flex;
    flex-direction: column;
    gap: 8px;
  }
  .fw-hist-top {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 8px;
    flex-wrap: wrap;
  }
  .fw-hist-badges {
    display: inline-flex;
    align-items: center;
    gap: 6px;
    flex-wrap: wrap;
  }
  .fw-hist-kind {
    font-size: 12.5px;
    font-weight: 660;
    color: var(--text);
  }
  .fw-hist-port {
    font-family: var(--font-mono);
    font-size: 11px;
    color: var(--text-muted);
    padding: 1.5px 7px;
    border-radius: var(--radius-pill);
    background: var(--surface);
    border: 1px solid var(--border);
  }
  :root[data-skin="paper"] .fw-hist-port {
    border-radius: 5px;
  }
  .fw-hist-time {
    font-family: var(--font-mono);
    font-size: 11px;
    color: var(--text-muted);
    font-variant-numeric: tabular-nums;
    white-space: nowrap;
  }
  .fw-hist-name {
    font-family: var(--font-mono);
    font-size: 12px;
    font-weight: 600;
    color: var(--text);
    word-break: break-word;
    line-height: 1.4;
  }
  .fw-hist-cmd-row {
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    gap: 8px;
    padding-top: 2px;
  }
  .fw-hist-cmd-row .mono-code {
    flex: 1 1 240px;
    min-width: 0;
    font-size: 11px;
    padding: 6px 9px;
  }
  .fw-hist-copy-btn {
    flex-shrink: 0;
    min-width: 156px;
  }
  @media (max-width: 640px) {
    .modal-backdrop { padding: 10px; }
    .modal-head, .modal-body, .modal-foot, .modal-banner-slot { padding-left: 14px; padding-right: 14px; }
  }
</style>
</head>
<body>
<div class="shell">
  <header class="topbar">
    <div class="brand">
      <div class="brand-emblem" aria-label="Pocket Cove">
        <img class="brand-icon brand-icon-day" src="${APP_ICON_DAY_DATA_URI}" alt="Pocket Cove" width="34" height="34">
        <img class="brand-icon brand-icon-night" src="${APP_ICON_NIGHT_DATA_URI}" alt="Pocket Cove" width="34" height="34">
      </div>
      <div class="brand-title">
        <h1 id="brandTitle">Pocket Cove</h1>
        <span class="status-pill" id="liveBadge">
          <span id="liveDot" class="live-dot"></span>
          <span id="liveBadgeText">127.0.0.1</span>
        </span>
      </div>
    </div>

    <div class="header-dock">
      <div class="skin-switch" role="group" aria-label="Skin">
        <button type="button" id="skinGlassBtn">
          <svg viewBox="0 0 16 16" fill="none" stroke="currentColor" stroke-width="1.5"><path d="M8 1.5l1.6 3.9 3.9 1.6-3.9 1.6L8 12.5 6.4 8.6 2.5 7l3.9-1.6L8 1.5z"/></svg>
          <span id="skinGlassLbl"></span>
        </button>
        <button type="button" id="skinPaperBtn">
          <svg viewBox="0 0 16 16" fill="none" stroke="currentColor" stroke-width="1.5"><rect x="3" y="2" width="10" height="12" rx="1.5"/><path d="M5.5 5.5h5M5.5 8h5M5.5 10.5h3.5"/></svg>
          <span id="skinPaperLbl"></span>
        </button>
      </div>
      <button type="button" id="themeBtn" class="dock-btn icon-only" aria-label="Toggle theme"></button>
      <button type="button" id="langBtn" class="dock-btn">EN</button>
      <button type="button" id="refreshBtn" class="dock-btn icon-only hidden" aria-label="Refresh">
        <svg viewBox="0 0 16 16" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round"><path d="M13.5 8a5.5 5.5 0 1 1-1.35-3.6"/><path d="M13.5 2.5v2.7h-2.7"/></svg>
      </button>
      <div class="header-more-wrap hidden" id="moreMenuWrap">
        <button type="button" id="moreMenuBtn" class="dock-btn icon-only header-more-btn" aria-label="More" aria-haspopup="menu" aria-expanded="false" aria-controls="moreMenuDropdown">
          <svg viewBox="0 0 16 16" fill="currentColor" aria-hidden="true">
            <circle cx="3.2" cy="8" r="1.35"/>
            <circle cx="8" cy="8" r="1.35"/>
            <circle cx="12.8" cy="8" r="1.35"/>
          </svg>
          <span id="moreUnreadDot" class="unread-dot hidden" aria-hidden="true"></span>
        </button>
        <div id="moreMenuDropdown" class="header-dropdown hidden" role="menu">
          <button type="button" id="openDesktopBtn" class="header-dropdown-item hidden" role="menuitem"></button>
          <button type="button" id="restoreDesktopBtn" class="header-dropdown-item hidden" role="menuitem"></button>
          <button type="button" id="openFwHistoryBtn" class="header-dropdown-item" role="menuitem">
            <span class="header-dropdown-label">
              <svg viewBox="0 0 16 16" fill="none" stroke="currentColor" stroke-width="1.5" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
                <path d="M8 1.8 13.2 4v3.8c0 3.1-2.2 5.4-5.2 6.4-3-1-5.2-3.3-5.2-6.4V4L8 1.8z"/>
                <path d="M8 5.2v2.9l1.8 1.2"/>
              </svg>
              <span id="openFwHistoryLbl"></span>
            </span>
            <span id="fwHistoryMenuDot" class="unread-dot-inline hidden" aria-hidden="true"></span>
          </button>
        </div>
      </div>
    </div>
  </header>

  <div id="desktopFeedback" class="banner hidden" role="status" aria-live="polite"></div>
  <section id="authCard" class="surface-card auth-card hidden">
    <div class="card-head">
      <h2 class="card-title" id="authTitle"></h2>
    </div>
    <p class="hero-tip" id="authHint" style="margin:0 0 14px;"></p>
    <form id="authForm">
      <div style="margin-bottom:12px;">
        <label class="field-label" for="tokenInput" id="tokenLabel"></label>
        <input id="tokenInput" type="password" autocomplete="off" spellcheck="false" required>
      </div>
      <button type="submit" class="primary" id="unlockBtn" style="width:100%;height:36px;"></button>
      <div id="authErr" class="banner err hidden" style="margin-top:10px;"></div>
    </form>
  </section>

  <main id="appMain" class="stack hidden">
    <!-- ABOVE THE FOLD: FLAGSHIP PAIRING STUDIO -->
    <section class="surface-card">
      <div class="hero-grid">
        <!-- LEFT: SCULPTED QR STAGE -->
        <div class="qr-stage">
          <div class="qr-bezel">
            <span class="qr-tape" aria-hidden="true"></span>
            <div class="qr-inner">
              <div class="qr-wrap" id="qrSlot" aria-live="polite"></div>
            </div>
          </div>
          <div class="qr-endpoint" id="qrCaption"></div>
          <div class="addr-bar" id="addrPills"></div>
          <div class="uri-action">
            <button type="button" class="uri-copy-btn" id="copyUriBtn">
              <svg viewBox="0 0 16 16" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round"><rect x="5" y="5" width="8" height="8" rx="1.6"/><path d="M3 10.5V4a1.5 1.5 0 0 1 1.5-1.5H11"/></svg>
              <span id="copyUriLbl"></span>
            </button>
            <div class="uri-preview" id="pairUriText"></div>
          </div>
        </div>

        <!-- RIGHT: COMPACT TACTILE CONTROL STACK -->
        <div class="right-stack">
          <div class="hero-lead">
            <div class="hero-title-row">
              <h2 class="hero-headline" id="pairTitle"></h2>
              <div class="demo-note">
                <span id="demoText"></span>
              </div>
            </div>
            <div class="hero-scan-callout">
              <span class="hero-scan-icon" aria-hidden="true">
                <svg viewBox="0 0 16 16" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round"><path d="M2.5 5.5V4a1.5 1.5 0 0 1 1.5-1.5h1.5M10.5 2.5H12A1.5 1.5 0 0 1 13.5 4v1.5M13.5 10.5V12a1.5 1.5 0 0 1-1.5 1.5h-1.5M5.5 13.5H4A1.5 1.5 0 0 1 2.5 12v-1.5"/><path d="M4.5 8h7"/></svg>
              </span>
              <p class="hero-tip" id="pairTip"></p>
            </div>
          </div>

          <!-- 1. APP KEY CAPSULE -->
          <div class="tile">
            <div class="tile-row">
              <div class="tile-left">
                <span class="tile-label" id="keyLabel">App Key</span>
                <div class="mono-pill" id="appKeyBox"></div>
              </div>
              <div class="btn-group">
                <button type="button" class="mini" id="toggleKeyBtn"></button>
                <button type="button" class="mini" id="copyKeyBtn"></button>
                <button type="button" class="mini danger-soft" id="rotateKeyBtn"></button>
                <span class="confirm-inline hidden" id="rotateConfirmBox">
                  <button type="button" class="mini danger-soft" id="rotateConfirmBtn"></button>
                  <button type="button" class="mini ghost" id="rotateCancelBtn"></button>
                </span>
              </div>
            </div>
            <div id="pairToast" class="banner ok hidden"></div>
          </div>

          <!-- 2. NETWORK & FIREWALL TACTILE ROW -->
          <div class="tile">
            <div class="tile-row">
              <div class="tile-left">
                <span class="dot neutral" id="fwDot"></span>
                <span class="tile-title" id="fwTitle"></span>
                <span class="tag neutral" id="fwStatusTag"></span>
                <span class="tag neutral" id="scopeTag"></span>
              </div>
              <div class="btn-group">
                <button type="button" class="mini ghost icon-only" id="fwInfoBtn" aria-label="Firewall info" title="Details">
                  <svg viewBox="0 0 16 16" fill="none" stroke="currentColor" stroke-width="1.6"><circle cx="8" cy="8" r="6"/><path d="M8 7.2v3.6M8 5h.01" stroke-linecap="round"/></svg>
                </button>
                <button type="button" class="mini primary hidden" id="fwAllowOpenBtn"></button>
                <button type="button" class="mini danger-soft hidden" id="fwRemoveOpenBtn"></button>
              </div>
            </div>

            <div id="fwInfoDrawer" class="sheet hidden">
              <p class="sheet-body" id="fwScopeNote"></p>
              <div class="mono-code hidden" id="fwInfoCmd"></div>
            </div>

            <div id="fwBlockNotice" class="fw-block-box hidden"></div>

            <div id="fwAllowConfirmPanel" class="sheet hidden">
              <div class="sheet-title" id="fwAllowConfirmTitle"></div>
              <p class="sheet-body" id="fwAllowConfirmBody"></p>
              <div class="mono-code" id="fwAllowCmdPreview"></div>
              <div class="btn-group">
                <button type="button" class="mini primary" id="fwAllowConfirmBtn"></button>
                <button type="button" class="mini ghost" id="fwAllowCancelBtn"></button>
              </div>
            </div>

            <div id="fwRemoveConfirmPanel" class="sheet hidden">
              <div class="sheet-title" id="fwRemoveConfirmTitle"></div>
              <p class="sheet-body" id="fwRemoveConfirmBody"></p>
              <div class="mono-code" id="fwRemoveCmdPreview"></div>
              <div class="btn-group">
                <button type="button" class="mini danger-soft" id="fwRemoveConfirmBtn"></button>
                <button type="button" class="mini ghost" id="fwRemoveCancelBtn"></button>
              </div>
            </div>

            <div id="fwElevationBox" class="sheet hidden">
              <div class="sheet-title" id="fwElevationTitle"></div>
              <p class="sheet-body" id="fwElevationHint"></p>
              <div class="mono-code" id="fwElevationCmd"></div>
              <div class="btn-group">
                <button type="button" class="mini primary" id="fwCopyAdminCmdBtn"></button>
              </div>
            </div>

            <div id="fwToast" class="banner hidden"></div>
          </div>

          <!-- 3. LOCAL SERVICES & QUICK DIAGNOSTICS -->
          <div class="tile">
            <div class="tile-row">
              <span class="tile-title" id="healthTitle"></span>
              <button type="button" class="mini" id="runDiagBtn"></button>
            </div>
            <div class="adapter-grid" id="adapterList"></div>
            <div class="diag-list hidden" id="diagBox"></div>
          </div>
        </div>
      </div>
    </section>

    <!-- BELOW THE FOLD: GATEWAY SETTINGS -->
    <section class="surface-card">
      <div class="card-head">
        <h2 class="card-title" id="cfgTitle"></h2>
        <span class="path-caption" id="configPathText"></span>
      </div>
      <form id="cfgForm">
        <div class="form-row-top">
          <div>
            <span class="field-label" id="bindLabel"></span>
            <div class="seg" role="group">
              <button type="button" id="bindLanBtn"></button>
              <button type="button" id="bindLocalBtn"></button>
            </div>
          </div>
          <div>
            <label class="field-label" for="portInput" id="portLabel"></label>
            <input id="portInput" type="number" min="1024" max="65535" step="1" required>
          </div>
        </div>
        <div class="fields-grid" id="generalFields"></div>
        <details class="advanced hidden" id="advancedSection">
          <summary id="advancedSummary"></summary>
          <div id="advancedFields"></div>
        </details>
        <div id="restartBanner" class="banner warn hidden" style="margin-top:12px;"></div>
        <div id="saveBanner" class="banner hidden" style="margin-top:12px;"></div>
        <div class="form-foot">
          <span class="field-hint" id="bindNote" style="margin:0;"></span>
          <button type="submit" class="primary" id="saveBtn"></button>
        </div>
      </form>
    </section>
  </main>
</div>

<div id="fwHistoryModal" class="modal-backdrop hidden" role="dialog" aria-modal="true" aria-labelledby="fwHistoryTitle">
  <div class="modal-card" id="fwHistoryCard">
    <div class="modal-head">
      <div class="modal-head-text">
        <h2 class="modal-title" id="fwHistoryTitle"></h2>
        <p class="modal-subtitle" id="fwHistorySubtitle"></p>
      </div>
      <button type="button" id="fwHistoryCloseBtn" class="mini ghost icon-only" aria-label="Close">
        <svg viewBox="0 0 16 16" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round"><path d="M4 4l8 8M12 4l-8 8"/></svg>
      </button>
    </div>
    <div id="fwHistoryBannerSlot" class="modal-banner-slot hidden">
      <div id="fwHistoryNotice" class="banner warn hidden"></div>
      <div id="fwHistoryRestoreTip" class="modal-tip hidden"></div>
    </div>
    <div class="modal-body" id="fwHistoryBody">
      <div id="fwHistoryLoading" class="modal-empty hidden"></div>
      <div id="fwHistoryError" class="banner err hidden"></div>
      <div id="fwHistoryEmpty" class="modal-empty hidden"></div>
      <div id="fwHistoryList" class="fw-history-list hidden"></div>
    </div>
    <div class="modal-foot hidden" id="fwHistoryFoot">
      <button type="button" class="mini" id="fwHistoryLoadMoreBtn"></button>
    </div>
  </div>
</div>

<script>
(() => {
  const CJK_RE = /[\\u3400-\\u9fff]/;

  const I18N = {
    zh: {
      pageTitle: "Pocket Cove · 本机配置",
      skinGlass: "玻璃",
      skinPaper: "手账",
      themeToLight: "切换浅色",
      themeToDark: "切换深色",
      refresh: "刷新",
      authTitle: "输入本机配置令牌",
      authHint: "请使用启动终端打印的 #token= 链接，或粘贴 control.json 中的 setupToken。",
      tokenLabel: "配置令牌",
      unlock: "进入配置台",
      authFailed: "令牌无效或已过期",
      pairTitle: "扫码配对手机",
      pairTip: "打开 Pocket Cove App → 点击「扫码配对」直接扫描左侧二维码",
      demoText: "无电脑也可先体验离线演示",
      routePrefix: "线路：",
      recTag: "推荐",
      moreAddr: "+{n}",
      copyUri: "复制配对链接",
      copied: "已复制",
      keyLabel: "App Key",
      reveal: "显示",
      hide: "隐藏",
      copy: "复制",
      rotateKey: "重置",
      confirmRotate: "确认重置",
      cancel: "取消",
      rotatedOk: "密钥已重置并立即生效，请重新扫码",
      fwTitle: "端口 :{port}",
      fwTagAllowed: "已放行",
      fwTagNotAllowed: "需放行入站",
      fwTagUnknown: "状态未知",
      fwTagNotApplicable: "非 Windows",
      scopeLanTag: "0.0.0.0",
      scopeLocalTag: "仅本机",
      fwScopeLan: "当前监听 0.0.0.0:{port}，局域网 / Tailscale 接入均需校验 App Key；本配置页仅限本机访问（127.0.0.1）。",
      fwScopeLocal: "当前仅监听 127.0.0.1:{port}（仅本机或 USB adb reverse）；本配置页仅限本机访问（127.0.0.1）。",
      fwBlockTitle: "检测到可能拦截手机连接的防火墙规则",
      fwBlockNotice: "手机能连上可直接忽略。若连不上，以下规则可能挡住了连接；执行对应命令仅会停用该同名规则（不会删除），随时可恢复。",
      fwBlockCopy: "复制命令",
      fwBlockStepCopy: "核对上面的规则名称，确认不需要保留后，点旁边的「复制命令」。",
      fwBlockStepTerminal: "按 Win 键搜索「命令提示符」，右键选「以管理员身份运行」，在弹窗点「是」。",
      fwBlockStepRun: "在黑色窗口里右键粘贴命令，按回车执行。",
      fwBlockStepCheck: "提示成功后，点右上角刷新图标（↻）或刷新网页，再用手机重试连接。",
      fwAllowOpen: "放行端口",
      fwRemoveOpen: "撤销规则",
      fwAllowConfirmTitle: "放行 TCP 端口 {port} 入站？",
      fwAllowConfirmBody: "仅放行 TCP :{port} 供手机经局域网或 Tailscale 连入；API 仍校验 App Key，本配置页仅限本机访问（127.0.0.1）。",
      fwAllowConfirmBtn: "确认放行",
      fwRemoveConfirmTitle: "撤销端口 {port} 放行规则？",
      fwRemoveConfirmBody: "将删除规则「Pocket Cove Gateway {port}」，撤销后手机可能无法经局域网连入。",
      fwRemoveConfirmBtn: "确认撤销",
      fwWorking: "执行中...",
      fwAllowApplied: "已放行 TCP 端口 {port}",
      fwRemoveApplied: "已撤销端口 {port} 规则",
      fwElevationTitle: "需要管理员权限",
      fwElevationHint: "按 Win 键搜索「命令提示符」，右键选「以管理员身份运行」后执行：",
      fwCopyAdminCmd: "复制命令",
      healthTitle: "本机服务",
      runDiag: "自检",
      runningDiag: "自检中...",
      stReady: "就绪",
      stNotConfigured: "未配置",
      stIssue: "异常",
      stPass: "正常",
      stWarn: "降级",
      stError: "故障",
      stSkipped: "跳过",
      noAdapters: "未检测到本机服务",
      cfgTitle: "网关设置",
      bindLabel: "监听范围",
      bindLan: "局域网 / Tailscale",
      bindLocal: "仅本机",
      bindNoteLan: "监听 0.0.0.0 · API 校验 App Key · 本配置页仅限本机访问（127.0.0.1）",
      bindNoteLocal: "监听 127.0.0.1 · 仅本机进程或 USB (adb reverse)",
      portLabel: "端口",
      advanced: "高级选项",
      save: "保存配置",
      saving: "保存中...",
      savedOk: "已保存至 gateway.json",
      restartWarn: "已写入磁盘，重启网关后生效",
      notWritable: "只读实例（未绑定配置文件）",
      reqFailed: "请求失败",
      errConfigUnavailable: "当前网关未绑定可写的配置文件",
      errInvalidConfig: "配置项校验未通过",
      errInvalidAddress: "无效的配对地址",
      errConfirmRequired: "请先确认操作",
      errHistoryUnavailable: "防火墙历史库当前不可用",
      moreMenu: "更多",
      ...${JSON.stringify(desktopEntryText.zh)},
      fwHistoryMenu: "防火墙放行历史",
      fwHistoryTitle: "防火墙放行历史",
      fwHistorySubtitle: "记录经本机配置台或手动变更的端口放行与拦截停用，时间以网关首次观察为准。",
      close: "关闭",
      fwHistoryLoading: "正在读取防火墙历史...",
      fwHistoryUnavailable: "防火墙历史库当前不可用，请检查网关状态目录的读写权限后重试。",
      fwHistoryUnobserved: "本次未能读取 Windows 防火墙规则。下方仅展示已有记录，已隐藏恢复命令按钮；恢复访问后重新打开即可刷新。",
      fwHistoryEmpty: "暂无防火墙变更记录。放行端口或调整拦截规则后，记录会自动显示在这里。",
      fwHistoryRestoreTip: "恢复后手机可能暂时断连；按 Win 键搜索「命令提示符」，右键选「以管理员身份运行」，粘贴命令按回车执行即可。",
      fwHistoryKindAllow: "端口放行",
      fwHistoryKindBlock: "拦截规则已停用",
      fwHistoryStateAllowActive: "当前生效",
      fwHistoryStateAllowInactive: "已移除",
      fwHistoryStateBlockActive: "当前停用中",
      fwHistoryStateBlockInactive: "已恢复拦截",
      fwHistoryPortTag: "端口 :{port}",
      fwHistoryCopyRestore: "复制恢复命令",
      fwHistoryLoadMore: "加载更多",
      fwHistoryLoadingMore: "加载中...",
    },
    en: {
      pageTitle: "Pocket Cove · Local Setup",
      skinGlass: "Glass",
      skinPaper: "Paper",
      themeToLight: "Switch to Light",
      themeToDark: "Switch to Dark",
      refresh: "Refresh",
      authTitle: "Unlock Local Setup",
      authHint: "Open the #token= URL printed at startup, or paste setupToken from control.json.",
      tokenLabel: "Setup Token",
      unlock: "Unlock",
      authFailed: "Invalid or expired setup token",
      pairTitle: "Pair Your Phone",
      pairTip: "Open Pocket Cove App → tap Scan to Pair and scan the QR code",
      demoText: "Try Offline Demo without a PC",
      routePrefix: "Route: ",
      recTag: "Rec",
      moreAddr: "+{n}",
      copyUri: "Copy Pair Link",
      copied: "Copied",
      keyLabel: "App Key",
      reveal: "Show",
      hide: "Hide",
      copy: "Copy",
      rotateKey: "Rotate",
      confirmRotate: "Confirm",
      cancel: "Cancel",
      rotatedOk: "Key rotated live. Scan the new QR code.",
      fwTitle: "Port :{port}",
      fwTagAllowed: "Allowed",
      fwTagNotAllowed: "Inbound Closed",
      fwTagUnknown: "Unknown",
      fwTagNotApplicable: "Non-Windows",
      scopeLanTag: "0.0.0.0",
      scopeLocalTag: "Local Only",
      fwScopeLan: "Listening on 0.0.0.0:{port}. LAN & Tailscale require the App Key; this setup page stays local-only (127.0.0.1).",
      fwScopeLocal: "Listening on 127.0.0.1:{port} only (local or USB adb reverse). This setup page stays local-only (127.0.0.1).",
      fwBlockTitle: "Firewall rules may be blocking your phone",
      fwBlockNotice: "Skip this if your phone already connects. Otherwise, the rules below may be blocking access—running the command only disables matching rules (it won't delete them).",
      fwBlockCopy: "Copy command",
      fwBlockStepCopy: "Check the rule name above to make sure you don't need it, then click “Copy command”.",
      fwBlockStepTerminal: "Press the Win key, search for “Command Prompt”, right-click it, choose “Run as administrator”, and click “Yes”.",
      fwBlockStepRun: "Right-click inside the window to paste the command, then press Enter.",
      fwBlockStepCheck: "Once it succeeds, click the refresh icon (↻) at the top right or reload this page, then try connecting again.",
      fwAllowOpen: "Allow Port",
      fwRemoveOpen: "Revoke",
      fwAllowConfirmTitle: "Allow inbound TCP :{port}?",
      fwAllowConfirmBody: "Opens TCP :{port} for LAN/Tailscale pairing only. API requires App Key; this setup page stays local-only (127.0.0.1).",
      fwAllowConfirmBtn: "Allow Port",
      fwRemoveConfirmTitle: "Revoke inbound rule for :{port}?",
      fwRemoveConfirmBody: "Removes 'Pocket Cove Gateway {port}'. Phones on your local network may lose access.",
      fwRemoveConfirmBtn: "Confirm Revoke",
      fwWorking: "Applying...",
      fwAllowApplied: "Inbound TCP :{port} allowed",
      fwRemoveApplied: "Firewall rule removed for :{port}",
      fwElevationTitle: "Admin Privileges Required",
      fwElevationHint: "Press Win, search “Command Prompt”, right-click “Run as administrator”, and run:",
      fwCopyAdminCmd: "Copy Command",
      healthTitle: "Local Services",
      runDiag: "Diagnose",
      runningDiag: "Checking...",
      stReady: "Ready",
      stNotConfigured: "Inactive",
      stIssue: "Issue",
      stPass: "Pass",
      stWarn: "Degraded",
      stError: "Broken",
      stSkipped: "Skipped",
      noAdapters: "No local services reported",
      cfgTitle: "Gateway Settings",
      bindLabel: "Bind Mode",
      bindLan: "LAN / Tailscale",
      bindLocal: "Localhost Only",
      bindNoteLan: "0.0.0.0 · 256-bit App Key required · /setup locked to 127.0.0.1",
      bindNoteLocal: "127.0.0.1 · Local processes or USB adb reverse only",
      portLabel: "Port",
      advanced: "Advanced",
      save: "Save",
      saving: "Saving...",
      savedOk: "Saved to gateway.json",
      restartWarn: "Saved to disk. Restart gateway to apply.",
      notWritable: "Read-only instance (no config file)",
      reqFailed: "Request failed",
      errConfigUnavailable: "No writable gateway.json attached",
      errInvalidConfig: "Invalid configuration value",
      errInvalidAddress: "Invalid pairing address",
      errConfirmRequired: "Confirmation required",
      errHistoryUnavailable: "Firewall history storage is unavailable",
      moreMenu: "More",
      ...${JSON.stringify(desktopEntryText.en)},
      fwHistoryMenu: "Firewall History",
      fwHistoryTitle: "Firewall History",
      fwHistorySubtitle: "Tracks port permits and disabled block rules observed by this gateway, ordered newest first.",
      close: "Close",
      fwHistoryLoading: "Loading firewall history...",
      fwHistoryUnavailable: "Firewall history storage is currently unavailable. Check write permissions for the gateway state directory and try again.",
      fwHistoryUnobserved: "Could not read Windows Firewall rules this time. Saved entries are shown below without restore commands until firewall access is available again.",
      fwHistoryEmpty: "No firewall changes recorded yet. Port permits and disabled block rules will appear here automatically.",
      fwHistoryRestoreTip: "Your phone may disconnect briefly after restoring a rule. Press Win, search “Command Prompt”, right-click “Run as administrator”, paste the command, and press Enter.",
      fwHistoryKindAllow: "Port Allow",
      fwHistoryKindBlock: "Block Rule Disabled",
      fwHistoryStateAllowActive: "Active",
      fwHistoryStateAllowInactive: "Removed",
      fwHistoryStateBlockActive: "Disabled",
      fwHistoryStateBlockInactive: "Restored",
      fwHistoryPortTag: "Port :{port}",
      fwHistoryCopyRestore: "Copy restore command",
      fwHistoryLoadMore: "Load more",
      fwHistoryLoadingMore: "Loading...",
    },
  };

  const TOKEN_STORE_KEY = "pocket_cove_setup_token:" + location.origin;
  const LANG_STORE_KEY = "pocket_cove_setup_lang";
  const SKIN_STORE_KEY = "pocket_cove_setup_skin";
  const THEME_STORE_KEY = "pocket_cove_setup_theme";

  let lang = localStorage.getItem(LANG_STORE_KEY) || (navigator.language.toLowerCase().startsWith("zh") ? "zh" : "en");
  if (lang !== "zh" && lang !== "en") lang = "en";
  let skin = localStorage.getItem(SKIN_STORE_KEY) || "glass";
  if (skin !== "glass" && skin !== "paper") skin = "glass";
  const systemLight = typeof matchMedia === "function" && matchMedia("(prefers-color-scheme: light)").matches;
  let theme = localStorage.getItem(THEME_STORE_KEY) || (systemLight ? "light" : "dark");
  if (theme !== "light" && theme !== "dark") theme = "dark";

  let token = "";
  let state = null;
  let selectedAddress = "";
  let currentPairUri = "";
  let currentAppKey = "";
  let currentAppKeyMasked = "";
  let keyRevealed = false;
  let selectedBindHost = "127.0.0.1";
  let lastDiag = null;
  let lastElevationCommand = "";
  let moreMenuOpen = false;
  let headerMoreOpen = false;
  let fwInfoOpen = false;
  let fwHistoryOpen = false;
  let fwHistoryLoading = false;
  let fwHistoryLoadingMore = false;
  let fwHistoryError = "";
  let fwHistoryUnavailable = false;
  let fwHistoryObserved = true;
  let fwHistoryEntries = [];
  let fwHistoryNextBefore = null;
  let fwHistoryReqSeq = 0;

  const $ = (id) => document.getElementById(id);
  const t = (key, vars) => {
    let text = (I18N[lang] || I18N.en)[key] || key;
    if (vars) {
      for (const [k, v] of Object.entries(vars)) {
        text = text.replaceAll("{" + k + "}", String(v));
      }
    }
    return text;
  };

  function localizedError(err) {
    if (err?.code === "LOCAL_SETUP_AUTH_REQUIRED") return t("authFailed");
    if (err?.code === "CONFIG_PATH_UNAVAILABLE") return t("errConfigUnavailable");
    if (err?.code === "INVALID_CONFIG") return t("errInvalidConfig");
    if (err?.code === "INVALID_ADDRESS") return t("errInvalidAddress");
    if (err?.code === "CONFIRMATION_REQUIRED") return t("errConfirmRequired");
    if (err?.code === "HISTORY_UNAVAILABLE") return t("errHistoryUnavailable");
    const msg = err?.message || "";
    if (!msg || (lang === "en" && CJK_RE.test(msg))) return t("reqFailed");
    return msg;
  }

  function applyAppearance() {
    document.documentElement.setAttribute("data-skin", skin);
    document.documentElement.setAttribute("data-theme", theme);
    const fav = $("faviconLink");
    if (fav) {
      const activeImg = document.querySelector(theme === "dark" ? ".brand-icon-night" : ".brand-icon-day");
      const href = activeImg && activeImg.getAttribute("src");
      if (href) fav.setAttribute("href", href);
    }
    $("skinGlassBtn").classList.toggle("active", skin === "glass");
    $("skinPaperBtn").classList.toggle("active", skin === "paper");
    const themeBtn = $("themeBtn");
    themeBtn.title = theme === "dark" ? t("themeToLight") : t("themeToDark");
    themeBtn.setAttribute("aria-label", themeBtn.title);
    themeBtn.textContent = "";
    const svg = document.createElementNS("http://www.w3.org/2000/svg", "svg");
    svg.setAttribute("viewBox", "0 0 16 16");
    svg.setAttribute("fill", "none");
    svg.setAttribute("stroke", "currentColor");
    svg.setAttribute("stroke-width", "1.6");
    svg.setAttribute("stroke-linecap", "round");
    svg.setAttribute("stroke-linejoin", "round");
    if (theme === "dark") {
      const c = document.createElementNS("http://www.w3.org/2000/svg", "circle");
      c.setAttribute("cx", "8"); c.setAttribute("cy", "8"); c.setAttribute("r", "3");
      const p = document.createElementNS("http://www.w3.org/2000/svg", "path");
      p.setAttribute("d", "M8 1.5v1.6M8 12.9v1.6M1.5 8h1.6M12.9 8h1.6M3.4 3.4l1.1 1.1M11.5 11.5l1.1 1.1M12.6 3.4l-1.1 1.1M4.5 11.5l-1.1 1.1");
      svg.append(c, p);
    } else {
      const p = document.createElementNS("http://www.w3.org/2000/svg", "path");
      p.setAttribute("d", "M13.2 9.9A5.5 5.5 0 0 1 6.1 2.8a5.5 5.5 0 1 0 7.1 7.1z");
      svg.appendChild(p);
    }
    themeBtn.appendChild(svg);
  }

  function extractHashParams() {
    const rawHash = location.hash || "";
    if (!rawHash.startsWith("#")) return "";
    const params = new URLSearchParams(rawHash.slice(1));
    const foundToken = (params.get("token") || "").trim();
    const hSkin = params.get("skin");
    const hTheme = params.get("theme");
    const hLang = params.get("lang");
    if (hSkin === "glass" || hSkin === "paper") skin = hSkin;
    if (hTheme === "light" || hTheme === "dark") theme = hTheme;
    if (hLang === "zh" || hLang === "en") lang = hLang;
    if (foundToken || hSkin || hTheme || hLang) {
      history.replaceState(null, "", location.pathname + location.search);
    }
    return foundToken;
  }

  function loadStoredToken() {
    const fromHash = extractHashParams();
    if (fromHash) {
      sessionStorage.setItem(TOKEN_STORE_KEY, fromHash);
      return fromHash;
    }
    return (sessionStorage.getItem(TOKEN_STORE_KEY) || "").trim();
  }

  async function api(path, opts = {}) {
    const headers = { ...(opts.headers || {}), "X-Pocket-Setup-Token": token };
    if (opts.body !== undefined) headers["Content-Type"] = "application/json";
    const res = await fetch(path, {
      method: opts.method || "GET",
      headers,
      body: opts.body !== undefined ? JSON.stringify(opts.body) : undefined,
      credentials: "same-origin",
    });
    const data = await res.json().catch(() => ({ ok: false, message: t("reqFailed") }));
    if (!res.ok) {
      const err = new Error(data.message || t("reqFailed"));
      err.status = res.status;
      err.code = data.code || data.error;
      throw err;
    }
    return data;
  }

  function mountSafeSvg(container, svgMarkup) {
    container.textContent = "";
    if (!svgMarkup) return;
    const doc = new DOMParser().parseFromString(svgMarkup, "image/svg+xml");
    const root = doc.documentElement;
    if (!root || root.tagName.toLowerCase() !== "svg") return;
    const svg = document.createElementNS("http://www.w3.org/2000/svg", "svg");
    for (const attr of ["viewBox", "shape-rendering", "role", "aria-label"]) {
      const val = root.getAttribute(attr);
      if (val) svg.setAttribute(attr, val);
    }
    for (const child of root.children) {
      const tag = child.tagName.toLowerCase();
      if (tag !== "rect" && tag !== "path") continue;
      const el = document.createElementNS("http://www.w3.org/2000/svg", tag);
      for (const attr of ["width", "height", "x", "y", "fill", "d"]) {
        const val = child.getAttribute(attr);
        if (val !== null) el.setAttribute(attr, val);
      }
      svg.appendChild(el);
    }
    container.appendChild(svg);
  }

  async function copyText(text, labelEl) {
    if (!text) return;
    try {
      await navigator.clipboard.writeText(text);
    } catch {
      const area = document.createElement("textarea");
      area.value = text;
      area.style.position = "fixed";
      area.style.opacity = "0";
      document.body.appendChild(area);
      area.select();
      document.execCommand("copy");
      area.remove();
    }
    if (labelEl) {
      const orig = labelEl.dataset.copyOrig || labelEl.textContent;
      labelEl.dataset.copyOrig = orig;
      if (labelEl._copyTimer) clearTimeout(labelEl._copyTimer);
      labelEl.textContent = t("copied");
      labelEl._copyTimer = setTimeout(() => {
        labelEl.textContent = orig;
        delete labelEl.dataset.copyOrig;
        labelEl._copyTimer = 0;
      }, 1200);
    }
  }

  function showToast(el, message, tone = "ok") {
    el.className = "banner " + tone;
    el.textContent = message;
    el.classList.remove("hidden");
  }

  function applyStaticText() {
    document.documentElement.lang = lang === "zh" ? "zh-CN" : "en";
    document.title = t("pageTitle");
    $("skinGlassLbl").textContent = t("skinGlass");
    $("skinPaperLbl").textContent = t("skinPaper");
    applyAppearance();
    $("langBtn").textContent = lang === "zh" ? "EN" : "中";
    $("refreshBtn").title = t("refresh");
    $("refreshBtn").setAttribute("aria-label", t("refresh"));
    $("moreMenuBtn").title = t("moreMenu");
    $("moreMenuBtn").setAttribute("aria-label", t("moreMenu"));
    $("openFwHistoryLbl").textContent = t("fwHistoryMenu");
    $("openDesktopBtn").textContent = t("desktopOpen");
    $("restoreDesktopBtn").textContent = t("desktopShortcut");
    $("fwHistoryTitle").textContent = t("fwHistoryTitle");
    $("fwHistorySubtitle").textContent = t("fwHistorySubtitle");
    $("fwHistoryCloseBtn").title = t("close");
    $("fwHistoryCloseBtn").setAttribute("aria-label", t("close"));
    $("fwHistoryRestoreTip").textContent = t("fwHistoryRestoreTip");
    $("fwHistoryLoadMoreBtn").textContent = fwHistoryLoadingMore ? t("fwHistoryLoadingMore") : t("fwHistoryLoadMore");
    $("authTitle").textContent = t("authTitle");
    $("authHint").textContent = t("authHint");
    $("tokenLabel").textContent = t("tokenLabel");
    $("unlockBtn").textContent = t("unlock");
    $("pairTitle").textContent = t("pairTitle");
    $("pairTip").textContent = t("pairTip");
    $("demoText").textContent = t("demoText");
    $("copyUriLbl").textContent = t("copyUri");
    $("keyLabel").textContent = t("keyLabel");
    $("toggleKeyBtn").textContent = keyRevealed ? t("hide") : t("reveal");
    $("copyKeyBtn").textContent = t("copy");
    $("rotateKeyBtn").textContent = t("rotateKey");
    $("rotateConfirmBtn").textContent = t("confirmRotate");
    $("rotateCancelBtn").textContent = t("cancel");
    $("fwAllowCancelBtn").textContent = t("cancel");
    $("fwRemoveCancelBtn").textContent = t("cancel");
    $("fwAllowConfirmBtn").textContent = t("fwAllowConfirmBtn");
    $("fwRemoveConfirmBtn").textContent = t("fwRemoveConfirmBtn");
    $("fwElevationTitle").textContent = t("fwElevationTitle");
    $("fwElevationHint").textContent = t("fwElevationHint");
    $("fwCopyAdminCmdBtn").textContent = t("fwCopyAdminCmd");
    $("healthTitle").textContent = t("healthTitle");
    $("runDiagBtn").textContent = t("runDiag");
    $("cfgTitle").textContent = t("cfgTitle");
    $("bindLabel").textContent = t("bindLabel");
    $("bindLanBtn").textContent = t("bindLan");
    $("bindLocalBtn").textContent = t("bindLocal");
    $("portLabel").textContent = t("portLabel");
    $("advancedSummary").textContent = t("advanced");
    $("saveBtn").textContent = t("save");
  }

  function updateQrCaption() {
    const found = (state?.addresses || []).find((a) => a.ip === selectedAddress);
    if (found) {
      const lbl = lang === "zh" ? (found.labelZh || found.ip) : (found.labelEn || found.ip);
      $("qrCaption").textContent = t("routePrefix") + lbl;
    } else {
      $("qrCaption").textContent = t("routePrefix") + (selectedAddress || "127.0.0.1");
    }
  }

  function renderAddressPills() {
    const wrap = $("addrPills");
    wrap.textContent = "";
    const all = state.addresses || [];
    const primaryList = all.filter((a) => a.primary !== false);
    const extraList = all.filter((a) => a.primary === false);

    // If user selected a secondary address, surface it cleanly in the primary row too
    const visiblePrimary = [...primaryList];
    const activeExtra = extraList.find((a) => a.ip === selectedAddress);
    if (activeExtra) visiblePrimary.push(activeExtra);

    for (const item of visiblePrimary) {
      const btn = document.createElement("button");
      btn.type = "button";
      const active = item.ip === selectedAddress;
      btn.className = "pill" + (active ? " active" : "");
      btn.title = item.url || item.ip;

      const txt = document.createElement("span");
      const shortLbl = lang === "zh" ? (item.shortLabelZh || item.labelZh || item.ip) : (item.shortLabelEn || item.labelEn || item.ip);
      txt.textContent = item.kind === "loopback" ? "127.0.0.1" : shortLbl;
      btn.appendChild(txt);

      if (item.recommended) {
        const rec = document.createElement("span");
        rec.className = "pill-rec";
        rec.textContent = t("recTag");
        btn.appendChild(rec);
      }

      btn.addEventListener("click", () => {
        moreMenuOpen = false;
        void selectAddress(item.ip);
      });
      wrap.appendChild(btn);
    }

    if (extraList.length > 0) {
      const holder = document.createElement("div");
      holder.className = "more-wrap";

      const moreBtn = document.createElement("button");
      moreBtn.type = "button";
      moreBtn.className = "pill" + (moreMenuOpen ? " active" : "");
      moreBtn.textContent = t("moreAddr", { n: extraList.length }) + " ▾";
      moreBtn.addEventListener("click", (e) => {
        e.stopPropagation();
        setHeaderMoreMenu(false);
        moreMenuOpen = !moreMenuOpen;
        renderAddressPills();
      });
      holder.appendChild(moreBtn);

      if (moreMenuOpen) {
        const menu = document.createElement("div");
        menu.className = "more-menu";
        for (const item of extraList) {
          const opt = document.createElement("button");
          opt.type = "button";
          if (item.ip === selectedAddress) opt.classList.add("active");
          const ipSpan = document.createElement("span");
          ipSpan.textContent = item.ip;
          const kindSpan = document.createElement("span");
          kindSpan.className = "more-tag";
          kindSpan.textContent = lang === "zh" ? (item.shortLabelZh || "其他") : (item.shortLabelEn || "Other");
          opt.append(ipSpan, kindSpan);
          opt.addEventListener("click", () => {
            moreMenuOpen = false;
            void selectAddress(item.ip);
          });
          menu.appendChild(opt);
        }
        holder.appendChild(menu);
      }
      wrap.appendChild(holder);
    }

    updateQrCaption();
  }

  async function selectAddress(ip) {
    selectedAddress = ip;
    renderAddressPills();
    try {
      const res = await api("/__agent_pocket/setup/qr?address=" + encodeURIComponent(ip));
      currentPairUri = res.pairUri;
      $("pairUriText").textContent = res.pairUri;
      $("pairUriText").title = res.pairUri;
      mountSafeSvg($("qrSlot"), res.svg);
    } catch (err) {
      showToast($("pairToast"), localizedError(err), "err");
    }
  }

  function renderKeyDisplay() {
    $("appKeyBox").textContent = keyRevealed ? currentAppKey : currentAppKeyMasked;
    $("toggleKeyBtn").textContent = keyRevealed ? t("hide") : t("reveal");
  }

  function renderFirewallRow() {
    const port = Number(state.port) || 8899;
    const isLan = state.bindHost === "0.0.0.0" || state.bindHost === "::";
    $("fwTitle").textContent = t("fwTitle", { port });

    const scopeTag = $("scopeTag");
    scopeTag.className = "tag " + (isLan ? "ok" : "neutral");
    scopeTag.textContent = isLan ? t("scopeLanTag") : t("scopeLocalTag");
    $("fwScopeNote").textContent = isLan ? t("fwScopeLan", { port }) : t("fwScopeLocal", { port });

    const fw = state.firewall;
    const fwDot = $("fwDot");
    const fwTag = $("fwStatusTag");
    const allowBtn = $("fwAllowOpenBtn");
    const removeBtn = $("fwRemoveOpenBtn");
    const blockNotice = $("fwBlockNotice");

    allowBtn.textContent = t("fwAllowOpen");
    removeBtn.textContent = t("fwRemoveOpen");
    $("fwAllowConfirmTitle").textContent = t("fwAllowConfirmTitle", { port });
    $("fwAllowConfirmBody").textContent = t("fwAllowConfirmBody", { port });
    $("fwRemoveConfirmTitle").textContent = t("fwRemoveConfirmTitle", { port });
    $("fwRemoveConfirmBody").textContent = t("fwRemoveConfirmBody", { port });

    const fallbackAllowCmd = 'netsh advfirewall firewall add rule name="Pocket Cove Gateway ' + port + '" dir=in action=allow protocol=TCP localport=' + port;
    const fallbackRemoveCmd = 'netsh advfirewall firewall delete rule name="Pocket Cove Gateway ' + port + '"';
    const allowCmd = (fw && fw.command) || fallbackAllowCmd;
    const removeCmd = (fw && fw.removeCommand) || fallbackRemoveCmd;
    $("fwAllowCmdPreview").textContent = allowCmd;
    $("fwRemoveCmdPreview").textContent = removeCmd;

    const infoCmd = $("fwInfoCmd");
    if (fw && fw.supported !== false) {
      infoCmd.textContent = fw.managedRulePresent ? removeCmd : allowCmd;
      infoCmd.classList.remove("hidden");
    } else {
      infoCmd.classList.add("hidden");
    }
    $("fwInfoDrawer").classList.toggle("hidden", !fwInfoOpen);

    if (!fw || fw.supported === false) {
      fwDot.className = "dot neutral";
      fwTag.className = "tag neutral";
      fwTag.textContent = t("fwTagNotApplicable");
      allowBtn.classList.add("hidden");
      removeBtn.classList.add("hidden");
      blockNotice.classList.add("hidden");
      $("fwAllowConfirmPanel").classList.add("hidden");
      $("fwRemoveConfirmPanel").classList.add("hidden");
      $("fwElevationBox").classList.add("hidden");
      return;
    }

    if (fw.portAllowed) {
      fwDot.className = "dot ok";
      fwTag.className = "tag ok";
      fwTag.textContent = t("fwTagAllowed");
    } else if (fw.status === "unknown") {
      fwDot.className = "dot neutral";
      fwTag.className = "tag neutral";
      fwTag.textContent = t("fwTagUnknown");
    } else {
      fwDot.className = "dot warn";
      fwTag.className = "tag warn";
      fwTag.textContent = t("fwTagNotAllowed");
    }

    const blockingRules = Array.isArray(fw.blockingRules) ? fw.blockingRules : [];
    if (blockingRules.length > 0) {
      blockNotice.textContent = "";
      const titleEl = document.createElement("div");
      titleEl.className = "fw-block-title";
      titleEl.textContent = t("fwBlockTitle");
      const descEl = document.createElement("p");
      descEl.className = "fw-block-desc";
      descEl.textContent = t("fwBlockNotice");
      blockNotice.append(titleEl, descEl);

      const list = document.createElement("div");
      list.className = "fw-block-list";
      for (const rule of blockingRules) {
        const item = document.createElement("div");
        item.className = "fw-block-item";

        const nameEl = document.createElement("div");
        nameEl.className = "fw-block-rule-name";
        nameEl.textContent = rule.name || "";
        item.appendChild(nameEl);

        if (rule.disableCommand) {
          const cmdRow = document.createElement("div");
          cmdRow.className = "fw-block-cmd-row";
          const codeEl = document.createElement("div");
          codeEl.className = "mono-code";
          codeEl.textContent = rule.disableCommand;
          const copyBtn = document.createElement("button");
          copyBtn.type = "button";
          copyBtn.className = "mini fw-block-copy-btn";
          copyBtn.textContent = t("fwBlockCopy");
          copyBtn.addEventListener("click", () => void copyText(rule.disableCommand, copyBtn));
          cmdRow.append(codeEl, copyBtn);
          item.appendChild(cmdRow);
        }
        list.appendChild(item);
      }
      blockNotice.appendChild(list);

      if (blockingRules.some(rule => rule.disableCommand)) {
        const steps = document.createElement("ol");
        steps.className = "fw-block-hint";
        for (const key of ["fwBlockStepCopy", "fwBlockStepTerminal", "fwBlockStepRun", "fwBlockStepCheck"]) {
          const step = document.createElement("li");
          step.textContent = t(key);
          steps.appendChild(step);
        }
        blockNotice.appendChild(steps);
      }
      blockNotice.classList.remove("hidden");
    } else {
      blockNotice.textContent = "";
      blockNotice.classList.add("hidden");
    }

    allowBtn.classList.toggle("hidden", Boolean(fw.managedRulePresent));
    removeBtn.classList.toggle("hidden", !fw.managedRulePresent);

    if (lastElevationCommand) {
      $("fwElevationCmd").textContent = lastElevationCommand;
      $("fwElevationBox").classList.remove("hidden");
    }
  }

  function statusLabel(code) {
    if (code === "ready") return t("stReady");
    if (code === "not_configured") return t("stNotConfigured");
    if (code === "issue") return t("stIssue");
    if (code === "pass") return t("stPass");
    if (code === "warn") return t("stWarn");
    if (code === "error") return t("stError");
    return t("stSkipped");
  }

  function renderAdapters() {
    const list = $("adapterList");
    list.textContent = "";
    const items = state.adapters || [];
    if (!items.length) {
      const empty = document.createElement("div");
      empty.className = "adapter-chip";
      empty.textContent = t("noAdapters");
      list.appendChild(empty);
      return;
    }
    for (const item of items) {
      const st = item.status || "not_configured";
      const chip = document.createElement("div");
      chip.className = "adapter-chip";

      const meta = document.createElement("div");
      meta.className = "adapter-meta";

      const dot = document.createElement("span");
      dot.className = "dot " + st;

      const textBox = document.createElement("div");
      textBox.className = "adapter-text";

      const name = document.createElement("span");
      name.className = "adapter-name";
      const rawName = lang === "zh" ? (item.labelZh || item.label || item.id) : (item.labelEn || item.label || item.id);
      name.textContent = (lang === "en" && CJK_RE.test(rawName)) ? String(item.id || "Service").toUpperCase() : rawName;

      const sub = document.createElement("span");
      sub.className = "adapter-sub";
      let rawDetail = lang === "zh" ? (item.detailZh || item.detail || "") : (item.detailEn || item.detail || "");
      if (lang === "en" && CJK_RE.test(rawDetail)) rawDetail = statusLabel(st);
      sub.textContent = rawDetail || statusLabel(st);
      sub.title = sub.textContent;

      textBox.append(name, sub);
      meta.append(dot, textBox);

      const tag = document.createElement("span");
      tag.className = "tag " + st;
      tag.textContent = statusLabel(st);

      chip.append(meta, tag);
      list.appendChild(chip);
    }
  }

  function renderDiagnostics() {
    const box = $("diagBox");
    if (!lastDiag || !Array.isArray(lastDiag.checks)) {
      box.classList.add("hidden");
      return;
    }
    box.classList.remove("hidden");
    box.textContent = "";
    for (const chk of lastDiag.checks) {
      const st = chk.status || "skipped";
      const row = document.createElement("div");
      row.className = "diag-row";

      const left = document.createElement("div");
      left.className = "diag-left";
      const dot = document.createElement("span");
      dot.className = "dot " + st;
      const name = document.createElement("strong");
      name.textContent = lang === "zh" ? (chk.nameZh || chk.name || chk.id) : (chk.nameEn || chk.name || chk.id);
      const summary = document.createElement("span");
      summary.className = "diag-summary";
      let sumText = lang === "zh" ? (chk.summaryZh || chk.summary || "") : (chk.summaryEn || chk.summary || "");
      if (lang === "en" && CJK_RE.test(sumText)) sumText = statusLabel(st);
      summary.textContent = sumText;
      left.append(dot, name, summary);

      const tag = document.createElement("span");
      tag.className = "tag " + st;
      tag.textContent = statusLabel(st);

      row.append(left, tag);
      box.appendChild(row);
    }
  }

  function updateBindToggle() {
    const isLan = selectedBindHost === "0.0.0.0" || selectedBindHost === "::";
    $("bindLanBtn").classList.toggle("active", isLan);
    $("bindLocalBtn").classList.toggle("active", !isLan);
    $("bindNote").textContent = isLan ? t("bindNoteLan") : t("bindNoteLocal");
  }

  function renderDynamicFields() {
    const generalWrap = $("generalFields");
    const advWrap = $("advancedFields");
    const advSec = $("advancedSection");
    generalWrap.textContent = "";
    advWrap.textContent = "";
    let advCount = 0;

    for (const field of state.fields || []) {
      const row = document.createElement("div");
      const label = document.createElement("label");
      label.className = "field-label";
      label.setAttribute("for", "field_" + field.key);
      label.textContent = lang === "zh" ? (field.labelZh || field.key) : (field.labelEn || field.key);

      let input;
      const val = state.config ? state.config[field.key] : undefined;
      if (field.kind === "stringArray") {
        input = document.createElement("textarea");
        input.value = Array.isArray(val) ? val.join("\\n") : "";
      } else {
        input = document.createElement("input");
        input.type = "text";
        input.value = typeof val === "string" ? val : "";
      }
      input.id = "field_" + field.key;
      input.dataset.fieldKey = field.key;
      input.dataset.fieldKind = field.kind;
      input.placeholder = field.placeholder || "";
      input.disabled = !state.configWritable;

      const hint = document.createElement("div");
      hint.className = "field-hint";
      hint.textContent = lang === "zh" ? (field.hintZh || "") : (field.hintEn || "");

      row.append(label, input, hint);
      if (field.section === "advanced") {
        advWrap.appendChild(row);
        advCount += 1;
      } else {
        generalWrap.appendChild(row);
      }
    }
    advSec.classList.toggle("hidden", advCount === 0);
  }

  function renderConfigForm() {
    selectedBindHost = state.config?.host || state.bindHost || "127.0.0.1";
    updateBindToggle();
    $("portInput").value = String(state.config?.port ?? state.port ?? 8899);
    $("portInput").disabled = !state.configWritable;
    $("bindLanBtn").disabled = !state.configWritable;
    $("bindLocalBtn").disabled = !state.configWritable;
    $("saveBtn").disabled = !state.configWritable;
    $("configPathText").textContent = state.configPath || t("notWritable");
    renderDynamicFields();
    const restartBanner = $("restartBanner");
    if (state.restartRequired) {
      restartBanner.textContent = t("restartWarn");
      restartBanner.classList.remove("hidden");
    } else {
      restartBanner.classList.add("hidden");
    }
  }

  function setHeaderMoreMenu(open) {
    headerMoreOpen = Boolean(open);
    $("moreMenuDropdown").classList.toggle("hidden", !headerMoreOpen);
    $("moreMenuBtn").setAttribute("aria-expanded", headerMoreOpen ? "true" : "false");
  }

  function renderUnreadIndicators() {
    const hasUnread = Boolean(state && state.firewallHistory && state.firewallHistory.hasUnread === true);
    $("moreUnreadDot").classList.toggle("hidden", !hasUnread);
    $("fwHistoryMenuDot").classList.toggle("hidden", !hasUnread);
  }

  function formatObservedAt(iso) {
    if (typeof iso !== "string" || !iso) return "";
    const date = new Date(iso);
    if (Number.isNaN(date.getTime())) return iso;
    try {
      return new Intl.DateTimeFormat(lang === "zh" ? "zh-CN" : "en-US", {
        year: "numeric",
        month: "2-digit",
        day: "2-digit",
        hour: "2-digit",
        minute: "2-digit",
        second: "2-digit",
        hour12: false,
      }).format(date);
    } catch {
      return date.toLocaleString();
    }
  }

  function renderFirewallHistoryModal() {
    const loadingEl = $("fwHistoryLoading");
    const errEl = $("fwHistoryError");
    const emptyEl = $("fwHistoryEmpty");
    const listEl = $("fwHistoryList");
    const noticeEl = $("fwHistoryNotice");
    const tipEl = $("fwHistoryRestoreTip");
    const bannerSlot = $("fwHistoryBannerSlot");
    const footEl = $("fwHistoryFoot");
    const loadMoreBtn = $("fwHistoryLoadMoreBtn");

    loadingEl.textContent = t("fwHistoryLoading");
    tipEl.textContent = t("fwHistoryRestoreTip");
    loadMoreBtn.disabled = fwHistoryLoadingMore;
    loadMoreBtn.textContent = fwHistoryLoadingMore ? t("fwHistoryLoadingMore") : t("fwHistoryLoadMore");

    if (fwHistoryLoading) {
      bannerSlot.classList.add("hidden");
      noticeEl.classList.add("hidden");
      tipEl.classList.add("hidden");
      loadingEl.classList.remove("hidden");
      errEl.classList.add("hidden");
      emptyEl.classList.add("hidden");
      listEl.classList.add("hidden");
      footEl.classList.add("hidden");
      return;
    }

    loadingEl.classList.add("hidden");

    if (fwHistoryUnavailable) {
      bannerSlot.classList.add("hidden");
      noticeEl.classList.add("hidden");
      tipEl.classList.add("hidden");
      errEl.classList.add("hidden");
      emptyEl.textContent = t("fwHistoryUnavailable");
      emptyEl.classList.remove("hidden");
      listEl.textContent = "";
      listEl.classList.add("hidden");
      footEl.classList.add("hidden");
      return;
    }

    if (fwHistoryError) {
      bannerSlot.classList.add("hidden");
      noticeEl.classList.add("hidden");
      tipEl.classList.add("hidden");
      errEl.textContent = fwHistoryError;
      errEl.classList.remove("hidden");
      emptyEl.classList.add("hidden");
      listEl.textContent = "";
      listEl.classList.add("hidden");
      footEl.classList.add("hidden");
      return;
    }

    errEl.classList.add("hidden");

    const showUnobserved = fwHistoryObserved === false;
    if (showUnobserved) {
      noticeEl.textContent = t("fwHistoryUnobserved");
      noticeEl.classList.remove("hidden");
    } else {
      noticeEl.classList.add("hidden");
    }

    const hasRestorable = fwHistoryEntries.some(
      (entry) => typeof entry.restoreCommand === "string" && entry.restoreCommand.trim().length > 0,
    );
    tipEl.classList.toggle("hidden", !hasRestorable);
    bannerSlot.classList.toggle("hidden", !showUnobserved && !hasRestorable);

    listEl.textContent = "";
    if (!fwHistoryEntries.length) {
      emptyEl.textContent = t("fwHistoryEmpty");
      emptyEl.classList.remove("hidden");
      listEl.classList.add("hidden");
      footEl.classList.add("hidden");
      return;
    }

    emptyEl.classList.add("hidden");
    for (const entry of fwHistoryEntries) {
      const card = document.createElement("article");
      card.className = "fw-hist-item";

      const top = document.createElement("div");
      top.className = "fw-hist-top";

      const badges = document.createElement("div");
      badges.className = "fw-hist-badges";

      const kindEl = document.createElement("span");
      kindEl.className = "fw-hist-kind";
      const stateTag = document.createElement("span");
      if (entry.kind === "allow") {
        kindEl.textContent = t("fwHistoryKindAllow");
        stateTag.className = "tag " + (entry.active ? "ok" : "neutral");
        stateTag.textContent = entry.active ? t("fwHistoryStateAllowActive") : t("fwHistoryStateAllowInactive");
      } else if (entry.kind === "block") {
        kindEl.textContent = t("fwHistoryKindBlock");
        stateTag.className = "tag " + (entry.active ? "warn" : "neutral");
        stateTag.textContent = entry.active ? t("fwHistoryStateBlockActive") : t("fwHistoryStateBlockInactive");
      } else {
        kindEl.textContent = String(entry.kind || "");
        stateTag.className = "tag neutral";
        stateTag.textContent = entry.active ? t("fwHistoryStateAllowActive") : t("fwHistoryStateAllowInactive");
      }
      badges.append(kindEl, stateTag);

      if (Number.isInteger(entry.port) && entry.port > 0) {
        const portEl = document.createElement("span");
        portEl.className = "fw-hist-port";
        portEl.textContent = t("fwHistoryPortTag", { port: entry.port });
        badges.appendChild(portEl);
      }

      const timeEl = document.createElement("span");
      timeEl.className = "fw-hist-time";
      timeEl.textContent = formatObservedAt(entry.observedAt);
      if (typeof entry.observedAt === "string" && entry.observedAt) {
        timeEl.title = entry.observedAt;
      }

      top.append(badges, timeEl);
      card.appendChild(top);

      const nameEl = document.createElement("div");
      nameEl.className = "fw-hist-name";
      nameEl.textContent = typeof entry.name === "string" ? entry.name : "";
      card.appendChild(nameEl);

      if (typeof entry.restoreCommand === "string" && entry.restoreCommand.trim().length > 0) {
        const cmdRow = document.createElement("div");
        cmdRow.className = "fw-hist-cmd-row";

        const codeEl = document.createElement("div");
        codeEl.className = "mono-code";
        codeEl.textContent = entry.restoreCommand;

        const copyBtn = document.createElement("button");
        copyBtn.type = "button";
        copyBtn.className = "mini fw-hist-copy-btn";
        copyBtn.textContent = t("fwHistoryCopyRestore");
        copyBtn.addEventListener("click", () => void copyText(entry.restoreCommand, copyBtn));

        cmdRow.append(codeEl, copyBtn);
        card.appendChild(cmdRow);
      }

      listEl.appendChild(card);
    }

    listEl.classList.remove("hidden");
    footEl.classList.toggle("hidden", fwHistoryNextBefore === null || fwHistoryNextBefore === undefined);
  }

  async function markFirewallHistorySeen(revision) {
    if (!Number.isInteger(revision) || revision < 0) return;
    try {
      const seenRes = await api("/__agent_pocket/setup/firewall/history/seen", {
        method: "POST",
        body: { revision },
      });
      if (state) {
        state.firewallHistory = {
          ...(state.firewallHistory || {}),
          available: seenRes.available !== false,
          revision: seenRes.revision ?? revision,
          seenRevision: seenRes.seenRevision ?? revision,
          hasUnread: seenRes.hasUnread === true,
        };
      }
      renderUnreadIndicators();
    } catch {
      /* keep badge state unchanged if acknowledgement fails */
    }
  }

  function closeFwHistoryModal({ restoreFocus = false } = {}) {
    if (!fwHistoryOpen) return;
    fwHistoryOpen = false;
    fwHistoryReqSeq += 1;
    fwHistoryLoading = false;
    fwHistoryLoadingMore = false;
    $("fwHistoryModal").classList.add("hidden");
    document.body.style.overflow = "";
    if (restoreFocus && !$("moreMenuWrap").classList.contains("hidden")) {
      $("moreMenuBtn").focus();
    }
  }

  async function fetchFirewallHistoryPage({ before = null, append = false } = {}) {
    if (append) {
      if (fwHistoryLoadingMore || fwHistoryLoading || before == null) return;
      fwHistoryLoadingMore = true;
      renderFirewallHistoryModal();
    } else {
      fwHistoryLoading = true;
      fwHistoryLoadingMore = false;
      fwHistoryError = "";
      fwHistoryUnavailable = false;
      fwHistoryObserved = true;
      fwHistoryEntries = [];
      fwHistoryNextBefore = null;
      renderFirewallHistoryModal();
    }

    const reqSeq = ++fwHistoryReqSeq;
    const url = before != null
      ? "/__agent_pocket/setup/firewall/history?before=" + encodeURIComponent(before)
      : "/__agent_pocket/setup/firewall/history";

    try {
      const data = await api(url);
      if (!fwHistoryOpen || reqSeq !== fwHistoryReqSeq) return;

      fwHistoryLoading = false;
      fwHistoryLoadingMore = false;

      if (data.available === false) {
        fwHistoryUnavailable = true;
        fwHistoryError = "";
        renderFirewallHistoryModal();
        return;
      }

      fwHistoryUnavailable = false;
      fwHistoryError = "";
      fwHistoryObserved = data.observed !== false;
      const incoming = Array.isArray(data.entries) ? data.entries : [];
      if (append) {
        const seenIds = new Set(fwHistoryEntries.map((item) => item.id));
        for (const item of incoming) {
          if (!seenIds.has(item.id)) {
            fwHistoryEntries.push(item);
            seenIds.add(item.id);
          }
        }
      } else {
        fwHistoryEntries = incoming;
      }
      fwHistoryNextBefore = data.nextBefore ?? null;

      if (state) {
        state.firewallHistory = {
          ...(state.firewallHistory || {}),
          available: true,
          observed: fwHistoryObserved,
          revision: data.revision ?? state.firewallHistory?.revision,
          seenRevision: data.seenRevision ?? state.firewallHistory?.seenRevision,
          hasUnread: Boolean(data.hasUnread),
        };
        renderUnreadIndicators();
      }

      renderFirewallHistoryModal();

      if (fwHistoryOpen && reqSeq === fwHistoryReqSeq && data.hasUnread === true && Number.isInteger(data.revision)) {
        void markFirewallHistorySeen(data.revision);
      }
    } catch (err) {
      if (!fwHistoryOpen || reqSeq !== fwHistoryReqSeq) return;
      fwHistoryLoading = false;
      fwHistoryLoadingMore = false;
      if (err.status === 401) {
        closeFwHistoryModal();
        sessionStorage.removeItem(TOKEN_STORE_KEY);
        token = "";
        $("appMain").classList.add("hidden");
        $("refreshBtn").classList.add("hidden");
        $("moreMenuWrap").classList.add("hidden");
        setHeaderMoreMenu(false);
        $("authCard").classList.remove("hidden");
        showToast($("authErr"), t("authFailed"), "err");
        applyStaticText();
        return;
      }
      if (err.code === "HISTORY_UNAVAILABLE") {
        fwHistoryUnavailable = true;
        fwHistoryError = "";
      } else if (!append) {
        fwHistoryError = localizedError(err);
      }
      renderFirewallHistoryModal();
    }
  }

  function openFwHistoryModal() {
    setHeaderMoreMenu(false);
    if (moreMenuOpen) {
      moreMenuOpen = false;
      if (state) renderAddressPills();
    }
    fwHistoryOpen = true;
    $("fwHistoryModal").classList.remove("hidden");
    document.body.style.overflow = "hidden";
    void fetchFirewallHistoryPage({ append: false });
  }

  function renderAll() {
    applyStaticText();
    if (!state) return;
    const port = Number(state.port) || 8899;
    $("liveBadgeText").textContent = "v" + state.version + " · :" + port;
    $("refreshBtn").classList.remove("hidden");
    $("moreMenuWrap").classList.remove("hidden");
    $("openDesktopBtn").classList.toggle("hidden", !state.desktopLauncherSupported);
    $("restoreDesktopBtn").classList.toggle("hidden", !state.desktopLauncherSupported);
    $("liveDot").classList.remove("offline");
    renderUnreadIndicators();

    currentAppKey = state.pairing?.appKey || "";
    currentAppKeyMasked = state.pairing?.appKeyMasked || "";
    currentPairUri = state.pairing?.pairUri || "";
    if (!selectedAddress || !(state.addresses || []).some((a) => a.ip === selectedAddress)) {
      selectedAddress = state.pairing?.defaultAddress || state.defaultAddress || "127.0.0.1";
    }
    renderAddressPills();
    $("pairUriText").textContent = currentPairUri;
    $("pairUriText").title = currentPairUri;
    mountSafeSvg($("qrSlot"), state.pairing?.svg || "");
    renderKeyDisplay();
    renderFirewallRow();
    renderAdapters();
    renderDiagnostics();
    renderConfigForm();
    if (fwHistoryOpen) renderFirewallHistoryModal();
  }

  async function submitFirewallAction(action) {
    const port = Number(state?.port) || 8899;
    const btn = action === "allow" ? $("fwAllowConfirmBtn") : $("fwRemoveConfirmBtn");
    btn.disabled = true;
    btn.textContent = t("fwWorking");
    $("fwToast").classList.add("hidden");
    try {
      const res = await api("/__agent_pocket/setup/firewall", {
        method: "POST",
        body: { action, confirm: true },
      });
      if (res.firewall) state.firewall = res.firewall;
      if (res.firewallHistory) {
        state.firewallHistory = res.firewallHistory;
        renderUnreadIndicators();
      }
      $("fwAllowConfirmPanel").classList.add("hidden");
      $("fwRemoveConfirmPanel").classList.add("hidden");
      if (res.applied) {
        lastElevationCommand = "";
        $("fwElevationBox").classList.add("hidden");
        showToast($("fwToast"), action === "allow" ? t("fwAllowApplied", { port }) : t("fwRemoveApplied", { port }), "ok");
      } else if (res.needsElevation) {
        lastElevationCommand = res.command || "";
        $("fwElevationCmd").textContent = lastElevationCommand;
        $("fwElevationBox").classList.remove("hidden");
      } else {
        showToast($("fwToast"), localizedError(res), "warn");
      }
      renderFirewallRow();
    } catch (err) {
      showToast($("fwToast"), localizedError(err), "err");
    } finally {
      btn.disabled = false;
      btn.textContent = action === "allow" ? t("fwAllowConfirmBtn") : t("fwRemoveConfirmBtn");
    }
  }

  async function loadState() {
    if (!token) {
      $("authCard").classList.remove("hidden");
      $("appMain").classList.add("hidden");
      $("refreshBtn").classList.add("hidden");
      $("moreMenuWrap").classList.add("hidden");
      setHeaderMoreMenu(false);
      closeFwHistoryModal();
      applyStaticText();
      return;
    }
    try {
      state = await api("/__agent_pocket/setup/state");
      $("authCard").classList.add("hidden");
      $("authErr").classList.add("hidden");
      $("appMain").classList.remove("hidden");
      renderAll();
    } catch (err) {
      if (err.status === 401) {
        sessionStorage.removeItem(TOKEN_STORE_KEY);
        token = "";
        $("appMain").classList.add("hidden");
        $("refreshBtn").classList.add("hidden");
        $("moreMenuWrap").classList.add("hidden");
        setHeaderMoreMenu(false);
        closeFwHistoryModal();
        $("authCard").classList.remove("hidden");
        showToast($("authErr"), t("authFailed"), "err");
        applyStaticText();
      } else {
        $("liveDot").classList.add("offline");
        showToast($("saveBanner"), localizedError(err), "err");
      }
    }
  }

  document.addEventListener("click", () => {
    if (moreMenuOpen) {
      moreMenuOpen = false;
      if (state) renderAddressPills();
    }
    if (headerMoreOpen) {
      setHeaderMoreMenu(false);
    }
  });

  document.addEventListener("keydown", (e) => {
    if (e.key !== "Escape") return;
    if (fwHistoryOpen) {
      e.preventDefault();
      closeFwHistoryModal({ restoreFocus: true });
      return;
    }
    if (headerMoreOpen) {
      e.preventDefault();
      setHeaderMoreMenu(false);
      $("moreMenuBtn").focus();
      return;
    }
    if (moreMenuOpen) {
      e.preventDefault();
      moreMenuOpen = false;
      if (state) renderAddressPills();
    }
  });

  $("moreMenuBtn").addEventListener("click", (e) => {
    e.stopPropagation();
    if (moreMenuOpen) {
      moreMenuOpen = false;
      if (state) renderAddressPills();
    }
    setHeaderMoreMenu(!headerMoreOpen);
  });
  $("moreMenuDropdown").addEventListener("click", (e) => {
    e.stopPropagation();
  });
  async function runDesktopAction(action) {
    const buttons = [$("openDesktopBtn"), $("restoreDesktopBtn")];
    if (buttons.some(button => button.disabled)) return;
    for (const button of buttons) button.disabled = true;
    setHeaderMoreMenu(false);
    $("moreMenuBtn").focus();
    const feedback = $("desktopFeedback");
    showToast(feedback, t("desktopWorking"), "");
    try {
      const result = await api("/__agent_pocket/setup/desktop/" + action, { method:"POST", body:{} });
      showToast(feedback, t(result.code), result.ok ? "ok" : "warn");
    } catch (error) {
      showToast(feedback, localizedError(error), "err");
    } finally {
      for (const button of buttons) button.disabled = false;
    }
  }
  $("openDesktopBtn").addEventListener("click", () => void runDesktopAction("open"));
  $("restoreDesktopBtn").addEventListener("click", () => void runDesktopAction("shortcut"));
  $("openFwHistoryBtn").addEventListener("click", () => {
    openFwHistoryModal();
  });
  $("fwHistoryCloseBtn").addEventListener("click", () => {
    closeFwHistoryModal({ restoreFocus: true });
  });
  $("fwHistoryModal").addEventListener("click", (e) => {
    if (e.target === $("fwHistoryModal")) {
      closeFwHistoryModal({ restoreFocus: true });
    }
  });
  $("fwHistoryLoadMoreBtn").addEventListener("click", () => {
    void fetchFirewallHistoryPage({ before: fwHistoryNextBefore, append: true });
  });

  $("skinGlassBtn").addEventListener("click", () => {
    skin = "glass";
    localStorage.setItem(SKIN_STORE_KEY, skin);
    applyAppearance();
  });
  $("skinPaperBtn").addEventListener("click", () => {
    skin = "paper";
    localStorage.setItem(SKIN_STORE_KEY, skin);
    applyAppearance();
  });
  $("themeBtn").addEventListener("click", () => {
    theme = theme === "dark" ? "light" : "dark";
    localStorage.setItem(THEME_STORE_KEY, theme);
    applyAppearance();
  });
  $("langBtn").addEventListener("click", () => {
    lang = lang === "zh" ? "en" : "zh";
    localStorage.setItem(LANG_STORE_KEY, lang);
    renderAll();
  });
  $("refreshBtn").addEventListener("click", () => {
    void loadState();
  });

  $("authForm").addEventListener("submit", (e) => {
    e.preventDefault();
    const val = $("tokenInput").value.trim();
    if (!val) return;
    token = val;
    sessionStorage.setItem(TOKEN_STORE_KEY, token);
    $("tokenInput").value = "";
    void loadState();
  });

  $("copyUriBtn").addEventListener("click", () => void copyText(currentPairUri, $("copyUriLbl")));
  $("copyKeyBtn").addEventListener("click", () => void copyText(currentAppKey, $("copyKeyBtn")));
  $("fwCopyAdminCmdBtn").addEventListener("click", () => void copyText($("fwElevationCmd").textContent, $("fwCopyAdminCmdBtn")));
  $("toggleKeyBtn").addEventListener("click", () => {
    keyRevealed = !keyRevealed;
    renderKeyDisplay();
  });

  $("rotateKeyBtn").addEventListener("click", () => {
    $("rotateKeyBtn").classList.add("hidden");
    $("rotateConfirmBox").classList.remove("hidden");
  });
  $("rotateCancelBtn").addEventListener("click", () => {
    $("rotateConfirmBox").classList.add("hidden");
    $("rotateKeyBtn").classList.remove("hidden");
  });
  $("rotateConfirmBtn").addEventListener("click", async () => {
    $("rotateConfirmBtn").disabled = true;
    try {
      const res = await api("/__agent_pocket/setup/rotate-key", {
        method: "POST",
        body: { address: selectedAddress },
      });
      currentAppKey = res.appKey;
      currentAppKeyMasked = res.appKeyMasked;
      currentPairUri = res.pairUri;
      $("pairUriText").textContent = res.pairUri;
      $("pairUriText").title = res.pairUri;
      mountSafeSvg($("qrSlot"), res.svg);
      renderKeyDisplay();
      showToast($("pairToast"), t("rotatedOk"), "ok");
    } catch (err) {
      showToast($("pairToast"), localizedError(err), "err");
    } finally {
      $("rotateConfirmBtn").disabled = false;
      $("rotateConfirmBox").classList.add("hidden");
      $("rotateKeyBtn").classList.remove("hidden");
    }
  });

  $("fwInfoBtn").addEventListener("click", () => {
    fwInfoOpen = !fwInfoOpen;
    $("fwInfoDrawer").classList.toggle("hidden", !fwInfoOpen);
  });
  $("fwAllowOpenBtn").addEventListener("click", () => {
    $("fwRemoveConfirmPanel").classList.add("hidden");
    $("fwAllowConfirmPanel").classList.toggle("hidden");
  });
  $("fwAllowCancelBtn").addEventListener("click", () => {
    $("fwAllowConfirmPanel").classList.add("hidden");
  });
  $("fwAllowConfirmBtn").addEventListener("click", () => void submitFirewallAction("allow"));

  $("fwRemoveOpenBtn").addEventListener("click", () => {
    $("fwAllowConfirmPanel").classList.add("hidden");
    $("fwRemoveConfirmPanel").classList.toggle("hidden");
  });
  $("fwRemoveCancelBtn").addEventListener("click", () => {
    $("fwRemoveConfirmPanel").classList.add("hidden");
  });
  $("fwRemoveConfirmBtn").addEventListener("click", () => void submitFirewallAction("remove"));

  $("runDiagBtn").addEventListener("click", async () => {
    const btn = $("runDiagBtn");
    btn.disabled = true;
    btn.textContent = t("runningDiag");
    try {
      lastDiag = await api("/__agent_pocket/setup/sentinel", { method: "POST", body: {} });
      renderDiagnostics();
    } catch (err) {
      lastDiag = {
        checks: [{ id: "error", name: "Diagnostics", nameZh: "自检", nameEn: "Diagnostics", status: "error", summary: localizedError(err) }],
      };
      renderDiagnostics();
    } finally {
      btn.disabled = false;
      btn.textContent = t("runDiag");
    }
  });

  $("bindLanBtn").addEventListener("click", () => {
    selectedBindHost = "0.0.0.0";
    updateBindToggle();
  });
  $("bindLocalBtn").addEventListener("click", () => {
    selectedBindHost = "127.0.0.1";
    updateBindToggle();
  });

  $("cfgForm").addEventListener("submit", async (e) => {
    e.preventDefault();
    if (!state?.configWritable) return;
    const btn = $("saveBtn");
    btn.disabled = true;
    btn.textContent = t("saving");
    $("saveBanner").classList.add("hidden");
    try {
      const payload = {
        host: selectedBindHost,
        port: Number($("portInput").value),
      };
      for (const el of document.querySelectorAll("[data-field-key]")) {
        const key = el.dataset.fieldKey;
        if (el.dataset.fieldKind === "stringArray") {
          payload[key] = el.value.split(/\\r?\\n/).map((line) => line.trim()).filter(Boolean);
        } else {
          payload[key] = el.value.trim();
        }
      }
      const res = await api("/__agent_pocket/setup/config", { method: "POST", body: payload });
      state.config = res.config;
      state.restartRequired = Boolean(res.restartRequired);
      renderConfigForm();
      showToast($("saveBanner"), t("savedOk"), "ok");
    } catch (err) {
      showToast($("saveBanner"), localizedError(err), "err");
    } finally {
      btn.disabled = false;
      btn.textContent = t("save");
    }
  });

  token = loadStoredToken();
  applyStaticText();
  void loadState();
})();
</script>
</body>
</html>`;
}

export function localSetupUiRoutes({
  config,
  registry,
  extensions = [],
  gatewayVersion = "0.0.0",
  setupToken,
  setupProvider = defaultSetupProvider,
  hostLabel = hostname(),
  ifaces,
} = {}) {
  const token = resolveSetupToken(setupToken ?? config?.setupToken);
  const extraFields = setupProvider.extraFields ?? [];
  let firewallQueue = Promise.resolve();
  function sequenceFirewall(task) {
    const result = firewallQueue.then(task);
    firewallQueue = result.catch(() => {});
    return result;
  }
  function history(options) {
    try { return {available:true, ...firewallHistory(config.stateDir, options)}; }
    catch { return {available:false, error:"HISTORY_UNAVAILABLE"}; }
  }
  function inspectWithHistory(port, options = {}) {
    return sequenceFirewall(async () => {
      const firewall = await setupProvider.inspectFirewall?.({port}).catch(() => null);
      const inventory = firewall?.[firewallInventory];
      const observed = Array.isArray(inventory);
      const result = history({...options,inventory});
      if (!observed && result.entries) {
        for (const entry of result.entries) entry.restoreCommand = null;
      }
      return {firewall, firewallHistory:{...result,observed}};
    });
  }
  let initialDisk = null;
  if (typeof config?.configFile === "string" && config.configFile.trim() && existsSync(config.configFile.trim())) {
    try {
      const parsed = JSON.parse(readFileSync(config.configFile.trim(), "utf8").replace(/^\uFEFF/, ""));
      if (parsed && typeof parsed === "object" && !Array.isArray(parsed)) initialDisk = parsed;
    } catch { /* ignore unreadable initial config */ }
  }
  const initialSnapshot = {
    host: typeof initialDisk?.host === "string" ? initialDisk.host : (config?.host ?? "127.0.0.1"),
    port: initialDisk?.port !== undefined && Number.isInteger(Number(initialDisk.port))
      ? Number(initialDisk.port)
      : (config?.port ?? 8899),
    extra: readExtraValues(initialDisk ?? config, extraFields),
  };

  function assertLocalAndHost(req) {
    if (!isLoopback(req)) {
      throw new HttpError(403, "LOCAL_SETUP_REQUIRED", "仅允许通过本机回环地址访问配置页面");
    }
    const actualPort = resolveExpectedPort(req, config);
    if (!isValidLocalHostHeader(req.headers?.host, actualPort)) {
      throw new HttpError(403, "INVALID_LOCAL_HOST", "无效的本机 Host 请求头");
    }
    return actualPort;
  }

  function assertSetupAuth(req) {
    const providedSetup = req.headers?.["x-pocket-setup-token"];
    const providedControl = req.headers?.["x-pocket-control"];
    const setupOk = sameSecret(providedSetup, token);
    const controlOk = Boolean(config?.controlToken) && sameSecret(providedControl, config.controlToken);
    if (!setupOk && !controlOk) {
      throw new HttpError(401, "LOCAL_SETUP_AUTH_REQUIRED", "需要有效的本机配置令牌");
    }
  }

  function assertLocalOrigin(req, actualPort) {
    const fetchSite = req.headers?.["sec-fetch-site"];
    if (typeof fetchSite === "string" && fetchSite) {
      const lowered = fetchSite.toLowerCase();
      if (lowered !== "same-origin" && lowered !== "none") {
        throw new HttpError(403, "INVALID_LOCAL_ORIGIN", "禁止跨站来源提交本机配置请求");
      }
    }
    const origin = req.headers?.origin;
    if (origin !== undefined && !isValidLocalOriginHeader(origin, actualPort)) {
      throw new HttpError(403, "INVALID_LOCAL_ORIGIN", "禁止来自非本机 Origin 的写操作");
    }
  }

  function configPathOf() {
    return typeof config?.configFile === "string" && config.configFile.trim() ? config.configFile.trim() : null;
  }

  async function collectSanitizedConfig(rawDisk) {
    const source = rawDisk ?? config ?? {};
    const out = {
      host: typeof source.host === "string" ? source.host : (config?.host ?? "127.0.0.1"),
      port: Number.isInteger(Number(source.port)) ? Number(source.port) : (config?.port ?? 8899),
      ...readExtraValues(source, extraFields),
      appKeyPresent: Boolean(config?.appKey || source.appKey),
      appKeyMasked: maskSecret(config?.appKey || source.appKey || ""),
    };
    return out;
  }

  function computeRestartReasons(rawDisk) {
    if (!rawDisk) return [];
    const reasons = [];
    const diskHost = typeof rawDisk.host === "string" ? rawDisk.host : initialSnapshot.host;
    if (diskHost !== initialSnapshot.host) reasons.push("host");
    const diskPort = rawDisk.port !== undefined ? Number(rawDisk.port) : initialSnapshot.port;
    if (Number.isInteger(diskPort) && diskPort !== initialSnapshot.port) reasons.push("port");
    const diskExtra = readExtraValues(rawDisk, extraFields);
    for (const field of extraFields) {
      if (!field.restartOnChange) continue;
      if (!sameExtraValue(diskExtra[field.key], initialSnapshot.extra[field.key], field.kind)) {
        reasons.push(field.key);
      }
    }
    return reasons;
  }

  async function collectAdapters(rawDisk) {
    const localize = typeof setupProvider.localizeAdapter === "function"
      ? (entry) => setupProvider.localizeAdapter(entry)
      : (entry) => entry;
    const list = [];
    if (registry) {
      const platforms = await discoverPlatforms(registry, undefined, { readOnly: true });
      for (const platform of platforms) {
        if (!registry.get(platform.id)) continue;
        list.push(localize({
          id: platform.id,
          label: platform.label || platform.id,
          ready: Boolean(platform.ready),
          status: classifyAdapterStatus(platform),
          detail: typeof platform.detail === "string" ? platform.detail : "",
        }));
      }
    }
    for (const ext of extensions) {
      if (ext.setupService) list.push(await ext.setupService());
    }
    const probes = extensions.flatMap((ext) => ext.healthProbes ?? []);
    for (const [key, probe] of probes) {
      const isApm = key === "apm";
      if (isApm && !config?.apmConnectionFile && !rawDisk?.apmConnectionFile) continue;
      try {
        const res = await probe({ readOnly: true });
        list.push(localize({
          id: key,
          label: key.toUpperCase(),
          ready: Boolean(res?.ready),
          status: classifyAdapterStatus(res),
          detail: typeof res?.detail === "string" ? res.detail : "",
        }));
      } catch {
        list.push(localize({
          id: key,
          label: key.toUpperCase(),
          ready: false,
          status: "issue",
          detail: "暂不可用",
        }));
      }
    }
    return list;
  }

  const htmlBuffer = Buffer.from(renderSetupHtml(), "utf8");

  return async function handleLocalSetupUi(req, res, url) {
    const path = url.pathname;
    const isHtmlRoute = path === "/setup" || path === "/setup/";
    const isApiRoute = path.startsWith("/__agent_pocket/setup/");
    if (!isHtmlRoute && !isApiRoute) return false;

    applySetupSecurityHeaders(res);

    const actualPort = assertLocalAndHost(req);

    if (isHtmlRoute) {
      if (req.method !== "GET" && req.method !== "HEAD") {
        throw new HttpError(405, "METHOD_NOT_ALLOWED", "仅支持 GET 请求");
      }
      res.writeHead(200, {
        "Content-Type": "text/html; charset=utf-8",
        "Content-Length": htmlBuffer.length,
        "Cache-Control": "no-store",
        "X-Content-Type-Options": "nosniff",
        "X-Frame-Options": "DENY",
        "Referrer-Policy": "no-referrer",
        "Content-Security-Policy": SETUP_CSP,
      });
      res.end(req.method === "HEAD" ? undefined : htmlBuffer);
      return true;
    }

    assertSetupAuth(req);
    const livePort = actualPort ?? (Number.isInteger(config?.port) && config.port > 0 ? config.port : 8899);

    if (path === "/__agent_pocket/setup/state") {
      if (req.method !== "GET") throw new HttpError(405, "METHOD_NOT_ALLOWED", "请使用 GET 读取配置状态");
      const configPath = configPathOf();
      const rawDisk = await readRawConfigFile(configPath).catch(() => null);
      const { addresses, defaultAddress } = setupProvider.enumerateAddresses({
        ...(ifaces !== undefined ? { ifaces } : {}),
        bindHost: config?.host ?? "127.0.0.1",
        lanHost: config?.lanHost,
        port: livePort,
      });
      const pairing = setupProvider.buildPairing({
        address: defaultAddress,
        port: livePort,
        appKey: config?.appKey ?? "",
        hostLabel,
      });
      const adapters = await collectAdapters(rawDisk);
      const sanitizedConfig = await collectSanitizedConfig(rawDisk);
      const restartReasons = computeRestartReasons(rawDisk);
      const {firewall, firewallHistory: historySummary} = await inspectWithHistory(livePort);

      json(res, 200, {
        ok: true,
        version: gatewayVersion,
        bindHost: config?.host ?? "127.0.0.1",
        port: livePort,
        configPath,
        configWritable: Boolean(configPath && existsSync(configPath)),
        hostLabel,
        addresses,
        defaultAddress,
        pairing: {
          appKeyMasked: maskSecret(config?.appKey ?? ""),
          appKey: config?.appKey ?? "",
          defaultAddress,
          pairUri: pairing.pairUri,
          svg: pairing.svg,
        },
        firewall,
        firewallHistory: historySummary,
        desktopLauncherSupported: process.platform === "win32" && Boolean(configPath),
        adapters,
        fields: extraFields,
        config: sanitizedConfig,
        restartRequired: restartReasons.length > 0,
        restartReasons,
      });
      return true;
    }

    if (path === "/__agent_pocket/setup/qr") {
      if (req.method !== "GET") throw new HttpError(405, "METHOD_NOT_ALLOWED", "请使用 GET 获取配对二维码");
      const { defaultAddress } = setupProvider.enumerateAddresses({
        ...(ifaces !== undefined ? { ifaces } : {}),
        bindHost: config?.host ?? "127.0.0.1",
        lanHost: config?.lanHost,
        port: livePort,
      });
      const requested = (url.searchParams.get("address") ?? defaultAddress).trim();
      if (!setupProvider.isSafeAddress(requested)) {
        throw new HttpError(400, "INVALID_ADDRESS", "无效的配对地址");
      }
      const pairing = setupProvider.buildPairing({
        address: requested,
        port: livePort,
        appKey: config?.appKey ?? "",
        hostLabel,
      });
      json(res, 200, {
        ok: true,
        address: pairing.address,
        pairUri: pairing.pairUri,
        svg: pairing.svg,
      });
      return true;
    }

    if (path === "/__agent_pocket/setup/config") {
      if (req.method !== "POST") throw new HttpError(405, "METHOD_NOT_ALLOWED", "请使用 POST 保存配置");
      assertLocalOrigin(req, actualPort);
      const configPath = configPathOf();
      if (!configPath || !existsSync(configPath)) {
        throw new HttpError(409, "CONFIG_PATH_UNAVAILABLE", "当前网关未绑定可写的配置文件");
      }
      const payload = await body(req, 64 * 1024);
      const patch = validateConfigPatch(payload, extraFields);
      const nextRaw = await atomicUpdateConfigFile(configPath, setupProvider, (draft) => {
        if (patch.host !== undefined) draft.host = patch.host;
        if (patch.port !== undefined) draft.port = patch.port;
        for (const field of extraFields) {
          if (patch[field.key] === undefined) continue;
          const val = patch[field.key];
          if (field.kind === "string") {
            if (!val) {
              if (field.clearMode === "null") draft[field.key] = null;
              else delete draft[field.key];
            } else {
              draft[field.key] = val;
            }
          } else if (field.kind === "stringArray") {
            if (!val.length) {
              if (Array.isArray(draft[field.key]) || draft[field.key] === undefined) {
                delete draft[field.key];
              }
            } else {
              draft[field.key] = val;
            }
          }
        }
      });
      const restartReasons = computeRestartReasons(nextRaw);
      json(res, 200, {
        ok: true,
        saved: true,
        restartRequired: restartReasons.length > 0,
        restartReasons,
        config: await collectSanitizedConfig(nextRaw),
      });
      return true;
    }

    if (path === "/__agent_pocket/setup/rotate-key") {
      if (req.method !== "POST") throw new HttpError(405, "METHOD_NOT_ALLOWED", "请使用 POST 重置密钥");
      assertLocalOrigin(req, actualPort);
      const configPath = configPathOf();
      if (!configPath || !existsSync(configPath)) {
        throw new HttpError(409, "CONFIG_PATH_UNAVAILABLE", "当前网关未绑定可写的配置文件");
      }
      const payload = await body(req, 16 * 1024, {});
      const { defaultAddress } = setupProvider.enumerateAddresses({
        ...(ifaces !== undefined ? { ifaces } : {}),
        bindHost: config?.host ?? "127.0.0.1",
        lanHost: config?.lanHost,
        port: livePort,
      });
      const requestedAddress = typeof payload?.address === "string" && payload.address.trim()
        ? payload.address.trim()
        : defaultAddress;
      if (!setupProvider.isSafeAddress(requestedAddress)) {
        throw new HttpError(400, "INVALID_ADDRESS", "无效的配对地址");
      }
      const nextKey = setupProvider.generateAppKey();
      await atomicUpdateConfigFile(configPath, setupProvider, (draft) => {
        draft.appKey = nextKey;
      });
      // Request auth checks config.appKey dynamically on every request, so the rotated key applies immediately.
      config.appKey = nextKey;
      const pairing = setupProvider.buildPairing({
        address: requestedAddress,
        port: livePort,
        appKey: nextKey,
        hostLabel,
      });
      json(res, 200, {
        ok: true,
        rotated: true,
        persisted: true,
        appliedLive: true,
        restartRequired: false,
        appKey: nextKey,
        appKeyMasked: maskSecret(nextKey),
        address: pairing.address,
        pairUri: pairing.pairUri,
        svg: pairing.svg,
      });
      return true;
    }

    if (path === "/__agent_pocket/setup/desktop/open" || path === "/__agent_pocket/setup/desktop/shortcut") {
      if (req.method !== "POST") throw new HttpError(405, "METHOD_NOT_ALLOWED", "Use POST");
      assertLocalOrigin(req, actualPort);
      const payload = await body(req, 1024, {});
      if (!payload || typeof payload !== "object" || Array.isArray(payload) || Object.keys(payload).length) {
        throw new HttpError(422, "INVALID_DESKTOP_ACTION", "Expected an empty object");
      }
      const result = await setupProvider.desktopEntry(path.endsWith("/open") ? "open" : "ensure", configPathOf());
      json(res, 200, result);
      return true;
    }

    if (path === "/__agent_pocket/setup/firewall/history") {
      if (req.method !== "GET") throw new HttpError(405, "METHOD_NOT_ALLOWED", "Use GET");
      const before = url.searchParams.has("before") ? Number(url.searchParams.get("before")) : undefined;
      if (before !== undefined && (!Number.isSafeInteger(before) || before < 1)) {
        throw new HttpError(422, "INVALID_HISTORY_CURSOR", "Invalid history cursor");
      }
      const snapshot = await inspectWithHistory(livePort, {before,details:true});
      json(res, snapshot.firewallHistory.available ? 200 : 503, snapshot.firewallHistory);
      return true;
    }

    if (path === "/__agent_pocket/setup/firewall/history/seen") {
      if (req.method !== "POST") throw new HttpError(405, "METHOD_NOT_ALLOWED", "Use POST");
      assertLocalOrigin(req, actualPort);
      const payload = await body(req, 1024);
      if (!Number.isSafeInteger(payload?.revision) || payload.revision < 0) {
        throw new HttpError(422, "INVALID_HISTORY_REVISION", "Invalid history revision");
      }
      const result = await sequenceFirewall(() => history({seen:payload.revision}));
      json(res, result.available ? 200 : 503, result);
      return true;
    }

    if (path === "/__agent_pocket/setup/firewall") {
      if (req.method !== "POST") throw new HttpError(405, "METHOD_NOT_ALLOWED", "请使用 POST 操作防火墙规则");
      assertLocalOrigin(req, actualPort);
      const payload = await body(req, 16 * 1024);
      if (!payload || typeof payload !== "object" || Array.isArray(payload)) {
        throw new HttpError(400, "INVALID_JSON", "请提交 JSON 请求对象");
      }
      if (payload.action !== "allow" && payload.action !== "remove") {
        throw new HttpError(422, "INVALID_FIREWALL_ACTION", "防火墙操作仅支持 allow 或 remove");
      }
      if (payload.confirm !== true) {
        throw new HttpError(422, "CONFIRMATION_REQUIRED", "请先阅读风险说明并明确确认防火墙操作");
      }
      if (typeof setupProvider.applyFirewall !== "function") {
        throw new HttpError(501, "FIREWALL_UNSUPPORTED", "当前环境不支持自动防火墙管理");
      }
      const result = await sequenceFirewall(async () => {
        const applied = await setupProvider.applyFirewall({action:payload.action,port:livePort});
        const inventory = applied?.firewall?.[firewallInventory];
        const summary = history({action:applied?.applied ? payload.action : undefined, port:livePort, inventory});
        return {...applied, history:summary};
      });
      json(res, 200, {
        ok: true,
        action: payload.action,
        port: livePort,
        applied: Boolean(result?.applied),
        needsElevation: Boolean(result?.needsElevation),
        ...(result?.command ? { command: result.command } : {}),
        ...(result?.message ? { message: result.message } : {}),
        firewall: result?.firewall ?? null,
        firewallHistory: result.history,
      });
      return true;
    }

    if (path === "/__agent_pocket/setup/sentinel") {
      if (req.method !== "POST") throw new HttpError(405, "METHOD_NOT_ALLOWED", "请使用 POST 运行诊断");
      assertLocalOrigin(req, actualPort);
      await body(req, 16 * 1024, {});
      const configPath = configPathOf();
      const rawDisk = await readRawConfigFile(configPath).catch(() => null);
      const result = await setupProvider.runDiagnostics({
        config,
        rawConfig: rawDisk,
        port: livePort,
      });
      json(res, 200, {
        ok: true,
        checkedAt: result?.checkedAt ?? now(),
        status: result?.status ?? "SKIPPED",
        checks: Array.isArray(result?.checks) ? result.checks : [],
      });
      return true;
    }

    throw new HttpError(404, "NOT_FOUND", "配置接口不存在");
  };
}
