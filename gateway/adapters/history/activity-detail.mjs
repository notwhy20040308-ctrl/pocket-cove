import { openLog, scanRecentRecords } from "./log-feed.mjs";
import { readActivityRecords } from "../codex/activity-records.mjs";
import { antigravityToolResult } from "./run-trace.mjs";
import { toolActivity } from "./tool-activity.mjs";
import { toolArgs, toolText } from "./turn-changes.mjs";
import { codexToolResult, toolResult } from "./tool-display.mjs";
import { agImageSlots, codexImageSlots } from "./tool-media.mjs";
import { toolMediaSlots } from "../../contracts/rich-media-source.mjs";
import { codexExec } from "./tool-children.mjs";
import { buildAntigravityFileDiff, hasAntigravityFileDiff } from "./file-diff.mjs";

const scan = { budget: 24 * 1024 * 1024 };
const maxOffsetEntries = 512;
const maxAgLineBytes = 1024 * 1024;
const agOffsetIndex = new Map();

function putAgOffset(key, entry) {
  agOffsetIndex.delete(key);
  agOffsetIndex.set(key, entry);
  if (agOffsetIndex.size > maxOffsetEntries) {
    agOffsetIndex.delete(agOffsetIndex.keys().next().value);
  }
}

function getAgOffset(key) {
  const entry = agOffsetIndex.get(key);
  if (!entry) return undefined;
  agOffsetIndex.delete(key);
  agOffsetIndex.set(key, entry);
  return entry;
}

function fileIdentityOf(info) {
  if (!info || info.dev === undefined || info.ino === undefined) return undefined;
  return `${info.dev}:${info.ino}:${info.birthtimeNs ?? info.birthtimeMs ?? 0}`;
}

async function readVerifiedJsonLine(fd, offset, length, size) {
  if (offset < 0 || length < 2 || length > maxAgLineBytes || offset + length > size) return undefined;
  const readFrom = offset > 0 ? offset - 1 : 0;
  const end = offset + length;
  const readTo = end < size ? end + 1 : size;
  const buf = Buffer.allocUnsafe(readTo - readFrom);
  const { bytesRead } = await fd.read(buf, 0, buf.length, readFrom);
  if (bytesRead !== buf.length) return undefined;
  if (offset > 0 && buf[0] !== 10) return undefined;
  if (end < size && buf[buf.length - 1] !== 10) return undefined;
  const sliceStart = offset > 0 ? 1 : 0;
  try {
    return JSON.parse(buf.subarray(sliceStart, sliceStart + length).toString("utf8"));
  } catch {
    return undefined;
  }
}

function snippet(value, limit) {
  if (typeof value !== "string") return;
  return value.slice(0, 4096).split(/\r?\n/).filter(line => !/password|passwd|secret|credential|authorization|bearer|(?:api|app)[_-]?key|token|BEGIN .*PRIVATE KEY/i.test(line))
    .join("\n").replace(/[\x00-\x08\x0b-\x1f\x7f]/g, "").trim().slice(0, limit).toWellFormed() || undefined;
}

function detail(id, name, raw, output, state, result = toolResult(output), wrapper = false) {
  const activity = toolActivity(name, raw), args = toolArgs(raw);
  const { exitCode, summary } = result;
  const command = args.cmd ?? args.command ?? args.CommandLine;
  // File contents, patch bodies and arbitrary scripts stay in the native transcript.
  const path = toolText(args.path ?? args.filePath ?? args.AbsolutePath ?? args.TargetFile ?? args.Path);
  const parameter = activity.toolKind === "command" ? command
    : ["read", "edit"].includes(activity.toolKind) && activity.target ? path : undefined;
  const input = snippet(parameter, 180);
  const outputText = typeof output === "string" ? output : Array.isArray(output)
    ? output.findLast(block => typeof block?.text === "string")?.text : output?.output ?? output?.text;
  const tail = typeof outputText === "string" ? outputText.slice(-1600) : "";
  const excerpt = outputText?.length > 1600 ? tail.slice(tail.indexOf("\n") + 1) : tail;
  const diagnostic = !wrapper && (exitCode !== undefined && exitCode !== 0 || state === "failed") && activity.toolKind === "command"
    ? snippet(excerpt, 450) : undefined;
  return { id, input: input ?? activity.detailSummary, output: diagnostic ?? summary, exitCode, state };
}

export async function codexActivityDetail(file, id, options = {}) {
  const { call, result, children, childrenTruncated } = await readActivityRecords(file, id, options.signal, options);
  if (!call) return;
  const outcome = codexToolResult(result);
  const value = detail(id, call.name, call.arguments ?? call.input, result?.output,
    result ? outcome.status : "running", outcome, codexExec(call));
  if (options.media) {
    const slots = codexImageSlots(call, result);
    value[toolMediaSlots] = value.state === "failed" ? slots.filter(slot => slot.bytes) : slots;
  }
  if (children?.length) Object.assign(value, { children, childrenTruncated });
  return value;
}

export async function codexActivityDiff(file, id, options = {}) {
  if (typeof options.childId !== "string" || !options.childId) return undefined;
  const { call, diff } = await readActivityRecords(file, id, options.signal, {
    threadId: options.threadId,
    diffChildId: options.childId,
    workspace: options.workspace,
  });
  if (!call || !diff) return undefined;
  return diff;
}

async function deltaMentionsAny(fd, from, to, needles, signal) {
  const delta = to - from;
  if (delta <= 0) return false;
  if (delta > (4 << 20)) return true;
  const maxOverlap = needles.reduce((acc, buf) => Math.max(acc, buf.length), 0);
  const blockSize = 256 << 10;
  let at = Math.max(0, from - maxOverlap);
  while (at < to) {
    signal?.throwIfAborted();
    const len = Math.min(blockSize, to - at);
    const chunk = Buffer.allocUnsafe(len);
    const { bytesRead } = await fd.read(chunk, 0, len, at);
    const view = chunk.subarray(0, bytesRead);
    for (const needle of needles) {
      if (view.includes(needle)) return true;
    }
    if (at + bytesRead >= to || bytesRead === 0) break;
    at += bytesRead - maxOverlap;
  }
  return false;
}

async function readAntigravityActivityRecord(file, id, restore, options = {}) {
  const fd = await openLog(file);
  try {
    const info = await fd.stat({ bigint: true });
    const size = Number(info.size);
    const floor = Math.max(0, size - scan.budget);
    const identity = fileIdentityOf(info);
    const indexKey = identity ? JSON.stringify(["antigravity", identity, id]) : undefined;

    if (indexKey) {
      const cached = getAgOffset(indexKey);
      if (
        cached &&
        cached.identity === identity &&
        size >= cached.seenSize &&
        cached.callOffset >= floor &&
        (cached.terminal || size === cached.seenSize)
      ) {
        options.signal?.throwIfAborted();
        let verified;
        try {
          const needles = [Buffer.from(JSON.stringify(id))];
          if (cached.taskId) needles.push(Buffer.from(cached.taskId));
          const superseded =
            size > cached.seenSize &&
            (await deltaMentionsAny(fd, cached.seenSize, size, needles, options.signal));
          if (!superseded) {
            const callRow = await readVerifiedJsonLine(fd, cached.callOffset, cached.callLen, size);
            if (callRow?.type === "PLANNER_RESPONSE" && callRow.source === "MODEL") {
              const restored = await restore(callRow);
              const idx = restored.tool_calls?.findIndex(
                (call, i) => (call.id ?? call.call_id ?? "ag-" + (callRow.step_index ?? cached.callOffset) + "-" + i) === id
              );
              if (idx >= 0) {
                const call = restored.tool_calls[idx];
                const step = callRow.step_index + idx + 1;
                const nativeId = call.id ?? call.call_id;
                let latestResult;
                let resultOk = true;
                if (cached.resultOffset !== undefined) {
                  const resRow = await readVerifiedJsonLine(fd, cached.resultOffset, cached.resultLen, size);
                  const parsedRes = resRow ? antigravityToolResult(resRow) : undefined;
                  if (parsedRes && (parsedRes.id === id || (parsedRes.index === step && (!nativeId || !parsedRes.id)))) {
                    latestResult = { result: parsedRes, output: resRow.output ?? resRow.content };
                  } else {
                    resultOk = false;
                  }
                }
                let receipt;
                if (resultOk && cached.receiptOffset !== undefined) {
                  const recRow = await readVerifiedJsonLine(fd, cached.receiptOffset, cached.receiptLen, size);
                  const parsedRec = recRow ? antigravityToolResult(recRow) : undefined;
                  if (parsedRec?.completedTask && parsedRec.completedTask === latestResult?.result?.taskId) {
                    receipt = parsedRec;
                  } else {
                    resultOk = false;
                  }
                }
                if (resultOk) {
                  const raw = call.args ?? call.arguments ?? call.parameters;
                  const state = receipt?.state ?? latestResult?.result.state ?? "scheduled";
                  verified = { call, raw, output: receipt ? { exitCode: receipt.exitCode } : latestResult?.output, state };
                }
              }
            }
          }
        } catch {
          verified = undefined;
        }
        if (verified) {
          cached.seenSize = size;
          return verified;
        }
        agOffsetIndex.delete(indexKey);
      }
    }

    const planned = /^ag-(\d+)-(\d+)$/.exec(id);
    const { records } = await scanRecentRecords(
      fd,
      "activity-detail",
      (row, offset, length) => {
        if (row.type !== "PLANNER_RESPONSE" || row.source !== "MODEL") return;
        return {
          async resolve() {
            if (
              planned &&
              (row.step_index ?? offset) !== Number(planned[1]) &&
              !row.tool_calls?.some(call => (call.id ?? call.call_id) === id)
            ) {
              return;
            }
            const restored = await restore(row);
            const index = restored.tool_calls?.findIndex(
              (call, i) => (call.id ?? call.call_id ?? "ag-" + (row.step_index ?? offset) + "-" + i) === id
            );
            if (!(index >= 0)) return;
            return { call: restored.tool_calls[index], step: row.step_index + index + 1, offset, length };
          },
        };
      },
      () => true,
      { ...scan, signal: options.signal }
    );
    const found = records[0];
    if (!found) return;
    const { call, step, offset, length: callLen } = found;
    const raw = call.args ?? call.arguments ?? call.parameters;
    const nativeId = call.id ?? call.call_id;
    const matches = await scanRecentRecords(
      fd,
      "activity-result",
      (row, pos, len) => {
        if (pos <= offset) return { stop: true };
        const result = antigravityToolResult(row);
        if (result && (result.id === id || (result.index === step && (!nativeId || !result.id)))) {
          return { result, output: row.output ?? row.content, offset: pos, length: len };
        }
        if (result?.completedTask) return { receipt: result, offset: pos, length: len };
      },
      item => item.stop === true,
      { ...scan, signal: options.signal }
    );
    const latest = matches.records.findLast(item => item.result);
    const receiptMatch = latest?.result.taskId
      ? matches.records.findLast(item => item.receipt?.completedTask === latest.result.taskId)
      : undefined;
    const receipt = receiptMatch?.receipt;
    const state = receipt?.state ?? latest?.result.state ?? "scheduled";
    if (indexKey) {
      putAgOffset(indexKey, {
        identity,
        seenSize: size,
        callOffset: offset,
        callLen,
        step,
        taskId: latest?.result.taskId,
        resultOffset: latest?.offset,
        resultLen: latest?.length,
        receiptOffset: receiptMatch?.offset,
        receiptLen: receiptMatch?.length,
        terminal: state === "returned" || state === "failed",
      });
    }
    return { call, raw, output: receipt ? { exitCode: receipt.exitCode } : latest?.output, state };
  } finally {
    await fd.close();
  }
}

export async function antigravityActivityDetail(file, id, restore, options = {}) {
  const record = await readAntigravityActivityRecord(file, id, restore, options);
  if (!record) return;
  const { call, raw, output, state } = record;
  const value = detail(id, call.name, raw, output, state);
  if (hasAntigravityFileDiff(call.name, raw, value.state)) value.hasDiff = true;
  if (options.media && value.state !== "failed") value[toolMediaSlots] = agImageSlots(call, raw);
  return value;
}

export async function antigravityActivityDiff(file, id, restore, options = {}) {
  const record = await readAntigravityActivityRecord(file, id, restore, options);
  if (!record) return undefined;
  return buildAntigravityFileDiff(record.call.name, record.raw, record.state, {
    childId: options.childId,
    includeDiff: options.includeDiff,
    workspace: options.workspace,
  });
}
