import { platformIdentities } from "../contracts/platform-identities.mjs";

import { projectPrefixes } from "../contracts/session-topology.mjs";

function projectTicket(title, prefixes) {
  const allowed = projectPrefixes(prefixes);
  return allowed.size && Array.from(title.matchAll(/\b([A-Z]{2,6}[0-9]?)-\d+\b/gi))
    .some(match => allowed.has(match[1].toUpperCase()));
}

const QA_TITLE_RE = /\b(?:qa|probe|smoke|fixture|synthetic|isolated|study\s+guide|timing\s+sample|timing\s+experiment|interrupt\s+test|system\s+test|ready\s+reply|compliance\s+check|colors?\s+of|pocket_release_|background[- ]delivery\s+test|native\s+ui\s+test|verification\s+test|integration\s+check|test\s+failure)\b|探针|测试连接|连通性|测试回复|低权限批准测试|隔离开发验收|独立实屏复验|独立签名热更|联测窗口|专用联调|正文流\s*QA|QA\s*窗口/i;
const WORKER_TITLE_RE = /(?:^|\s)(?:ISS|IDEA)-\d+\b|\b(?:codex-backend-gateway|android-ui-polish|codex-readonly-audit)\b|^\[Swarm\]|\bWave\s*\d+\b|开发回执|独立评审|蜂群审计|架构重审|并行验收|任务复核就绪|工作台测试失败复核|短号接续问题修复|Short Number Routing Fix/i;
const WORKER_PREVIEW_RE = /^【AgentPocket(?:\s+协作)?\s+P-[0-9A-Z]+】|^\[Swarm\]/i;
const VISUAL_TITLE_RE = /美术|art\s+design|宣传视频|视频工作流|对外正式名\s*掌湾|图标|promo|录屏|动效验收|视觉/i;
const PERSONAL_TOPIC_RE = /大肥鱼|FlClash|C、D盘|电脑卡顿|OPPO|SelfVPN|鸣潮|服务器订购|入职四个月|闲聊|煙雨古城|问候与提供帮助|^你好[！!]?$/i;
const AGENTPOCKET_TITLE_RE = /agent\s*-?\s*pocket|pocket\s*cove|掌湾|\b(?:ISS|IDEA)-\d+\b|\bP-[0-9A-Z]{2,4}\b/i;
const APM_TITLE_RE = /\bAPM\b|AIProjectManager|蜂群|\[Swarm\]/i;
const grouping = platformIdentities.flatMap(identity => identity.sessionGrouping ?? []);
const BACKEND_STREAM_RE = /backend|gateway|网关|bridge|relay|中继|tailscale|私网|通道|daemon|runtime|bus|adb|认证|auth|pending|hook|server|http|sse|api|transport|protocol|后台|启动问题|配对|pairing|适配|子代理|归类|同步|sync|readonly-audit/i;
const UI_STREAM_RE = /android|ui|polish|界面|双皮肤|glass|paper|皮肤|主题|theme|compose|sheet|markdown|富文本|滚动|置顶|长输入|侧栏|引用|tab|apk|热更|ota|交互|弹窗|布局|前端|web|setup|移动端|卡片|分组|手账|材质|动效|预览/i;
export const COLOR_ROTATION = ["mint", "sky", "cream"];

export function cleanPreviewText(raw, maxLen = 96) {
  if (typeof raw !== "string" || !raw.trim()) return "";
  let text = raw
    .replace(/\r?\n+/g, " ")
    .replace(/^【(?:AgentPocket(?:\s+协作)?|来自手机\s*AgentPocket)[^】]*】\s*/i, "")
    .replace(/^\[(?:来自手机\s*AgentPocket|Swarm|APM\s*监听)[^\]]*\]\s*/i, "")
    .replace(/(?:^|\s)#{1,6}\s+/g, " ")
    .replace(/\*\*([^*]+)\*\*/g, "$1")
    .replace(/__([^_]+)__/g, "$1")
    .replace(/`+/g, "")
    .replace(/\*\*/g, "")
    .replace(/\s{2,}/g, " ")
    .trim();
  if (!text) text = raw.replace(/\s+/g, " ").trim();
  return text.length > maxLen ? text.slice(0, maxLen - 1) + "…" : text;
}

export function classifySessionOperator(row, { knownPrefixes } = {}) {
  const title = String(row?.title ?? "");
  const preview = String(row?.summary || row?.preview || "");
  const worker = WORKER_TITLE_RE.test(title) || projectTicket(title, knownPrefixes);
  if (row?.pinned) return { operatorKind: "human", signals: ["pinned"] };
  if (row?.status === "running" && !worker && !WORKER_PREVIEW_RE.test(preview) && row?.sessionKind !== "subagent" && !row?.parentSessionId) {
    return { operatorKind: "human", signals: ["active_human"] };
  }
  if (PERSONAL_TOPIC_RE.test(title) || PERSONAL_TOPIC_RE.test(preview)) {
    return { operatorKind: "human", signals: ["personal_topic"] };
  }
  if (QA_TITLE_RE.test(title)) return { operatorKind: "ai_probe", signals: ["qa_probe"] };
  if (row?.sessionKind === "subagent" || row?.parentSessionId) return { operatorKind: "ai_worker", signals: ["subagent"] };
  if (WORKER_PREVIEW_RE.test(preview)) return { operatorKind: "ai_worker", signals: ["dispatch_preview"] };
  if (worker) return { operatorKind: "ai_worker", signals: ["worker_title"] };
  return { operatorKind: "human", signals: ["direct_chat"] };
}

function pathLeaf(value) {
  if (typeof value !== "string" || !value.trim()) return "";
  return value.trim().split(/[\\/]/).filter(Boolean).at(-1) || "";
}
function normalizeProjectName(raw) {
  if (typeof raw !== "string") return "";
  const trimmed = raw.trim();
  if (!trimmed) return "";
  const lower = trimmed.toLowerCase();
  if (lower === "agent-pocket" || lower === "agent-pocket-oss" || lower === "agentpocket" || lower === "pocket-cove") return "AgentPocket";
  if (lower === "aiprojectmanager" || lower === "apm") return "APM 与蜂群";
  const group = grouping.find(rule => rule.projectAliases.includes(lower));
  if (group) return group.name;
  return trimmed.slice(0, 48);
}
export function resolveSessionProject(row) {
  const direct = row?.project?.name || row?.project?.id || row?.projectName || pathLeaf(row?.projectPath || row?.cwd || row?.workspace);
  return normalizeProjectName(direct);
}
function explicitBracketTag(title, knownPrefixes) {
  const m = /^(?:【([^】]{1,20})】|\[([^\]]{1,20})\])/.exec(String(title ?? "").trim());
  const tag = (m?.[1] || m?.[2] || "").trim();
  if (!tag || projectTicket(tag, knownPrefixes) || /^BATCH-\d+$/i.test(tag) || /^(?:ISS|IDEA|P)-/i.test(tag) || /^swarm$/i.test(tag)) return "";
  return tag;
}
function bucketOrderRank(name, audience) {
  if (audience === "ai") {
    if (name === "AI 后台 · 测试与探针") return 95;
    if (name === "AI 后台 · 网关与后端") return 65;
    if (name === "AI 后台 · 客户端与界面") return 70;
    if (name === "AI 后台 · APM 与蜂群") return 75;
    if (name === "AI 后台 · 研发工蜂") return 80;
    return 85;
  }
  if (name === "核心统筹与研发") return 10;
  if (name === "视觉与宣传") return 20;
  if (name === "日常与本机事务") return 50;
  return grouping.find(rule => rule.name === name)?.order ?? 30;
}
function colorForBucket(name, audience, index) {
  if (name === "核心统筹与研发") return "mint";
  if (name === "视觉与宣传") return "cream";
  const group = grouping.find(rule => rule.name === name);
  if (group) return group.color;
  if (name === "日常与本机事务") return "sky";
  if (audience === "ai") {
    if (name.includes("网关") || name.includes("APM")) return "sky";
    if (name.includes("工蜂")) return "mint";
    return "cream";
  }
  return COLOR_ROTATION[index % COLOR_ROTATION.length];
}
function sessionSortWeight(row) {
  const active = row?.status === "running" || row?.status === "queued" ? 2 : 0;
  const pinned = row?.pinned ? 1 : 0;
  const ts = Date.parse(row?.updatedAt ?? "") || 0;
  return [active + pinned, ts];
}
export function buildSmartTargets(ungroupedRows, { knownPrefixes, selfPrefixes } = {}) {
  if (!ungroupedRows.length) return [];
  const primary = ungroupedRows.map(row => {
    const title = String(row.title ?? "");
    const preview = String(row.summary || row.preview || "");
    const { operatorKind } = classifySessionOperator(row, { knownPrefixes });

    if (operatorKind === "ai_probe") {
      return { row, bucket: "AI 后台 · 测试与探针", audience: "ai", kind: "qa" };
    }
    if (operatorKind === "ai_worker") {
      if (APM_TITLE_RE.test(title)) return { row, bucket: "AI 后台 · APM 与蜂群", audience: "ai", kind: "worker" };
      if (UI_STREAM_RE.test(title) && !/codex-backend-gateway/i.test(title)) return { row, bucket: "AI 后台 · 客户端与界面", audience: "ai", kind: "worker" };
      if (BACKEND_STREAM_RE.test(title) || platformIdentities.some(identity => identity.backendSessionTitle?.test(title))) return { row, bucket: "AI 后台 · 网关与后端", audience: "ai", kind: "worker" };
      return { row, bucket: "AI 后台 · 研发工蜂", audience: "ai", kind: "worker" };
    }

    // Human-facing sessions
    if (PERSONAL_TOPIC_RE.test(title) || PERSONAL_TOPIC_RE.test(preview)) {
      return { row, bucket: "日常与本机事务", audience: "human", kind: "daily" };
    }
    if (VISUAL_TITLE_RE.test(title)) {
      return { row, bucket: "视觉与宣传", audience: "human", kind: "special" };
    }
    const proj = resolveSessionProject(row);
    const group = grouping.find(rule => rule.title.test(title));
    if (group && !/新会话等待接手/.test(title)) {
      return { row, bucket: group.name, audience: "human", kind: "project" };
    }
    if (proj === "AgentPocket" || proj === "APM 与蜂群" || AGENTPOCKET_TITLE_RE.test(title) || projectTicket(title, selfPrefixes) || APM_TITLE_RE.test(title) || (grouping.some(rule => rule.name === proj) && /新会话等待接手/.test(title))) {
      return { row, bucket: "核心统筹与研发", audience: "human", kind: "core" };
    }
    if (proj) {
      return { row, bucket: proj, audience: "human", kind: "project" };
    }
    const tag = explicitBracketTag(title, knownPrefixes);
    if (tag) {
      return { row, bucket: tag, audience: "human", kind: "tag" };
    }
    return { row, bucket: "日常与本机事务", audience: "human", kind: "daily" };
  });

  const finalCounts = new Map();
  for (const item of primary) finalCounts.set(item.bucket, (finalCounts.get(item.bucket) || 0) + 1);
  const consolidated = primary.map(item => {
    if (ungroupedRows.length >= 8 && (finalCounts.get(item.bucket) || 0) === 1 && !["core", "special", "qa", "worker"].includes(item.kind)) {
      return { ...item, bucket: "日常与本机事务", audience: "human", kind: "daily" };
    }
    return item;
  });

  const byBucket = new Map();
  for (const item of consolidated) {
    if (!byBucket.has(item.bucket)) byBucket.set(item.bucket, { audience: item.audience, rows: [] });
    byBucket.get(item.bucket).rows.push(item.row);
  }
  const orderedBuckets = [...byBucket.entries()].sort((a, b) =>
    bucketOrderRank(a[0], a[1].audience) - bucketOrderRank(b[0], b[1].audience) ||
    b[1].rows.length - a[1].rows.length ||
    a[0].localeCompare(b[0], "zh-CN")
  );
  const targets = [];
  orderedBuckets.forEach(([bucketName, entry], idx) => {
    const colorToken = colorForBucket(bucketName, entry.audience, idx);
    entry.rows.sort((a, b) => {
      const [wa, ta] = sessionSortWeight(a);
      const [wb, tb] = sessionSortWeight(b);
      return wb - wa || tb - ta;
    });
    for (const row of entry.rows) {
      targets.push({ sessionId: row.id, name: bucketName.slice(0, 80), colorToken, audience: entry.audience });
    }
  });
  return targets;
}
