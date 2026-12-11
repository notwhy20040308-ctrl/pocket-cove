export const LINE_DELTA_FORMAT = "line-ops-v1";

const MAX_DIFF_LINES = 4000;
const MAX_MYERS_EDIT_DISTANCE = 512;

/**
 * Split text into exact line tokens preserving `\r\n` vs `\n` and trailing newline absence/presence.
 * Concatenating the returned array always reproduces the exact input string.
 */
function splitExactLines(text) {
  if (!text) return [];
  const lines = [];
  let start = 0;
  for (let i = 0; i < text.length; i++) {
    if (text.charCodeAt(i) === 10) {
      lines.push(text.slice(start, i + 1));
      start = i + 1;
    }
  }
  if (start < text.length) lines.push(text.slice(start));
  return lines;
}

function pushOp(ops, type, payload) {
  if (type === "eq" || type === "del") {
    if (payload <= 0) return;
    const prev = ops[ops.length - 1];
    if (prev && prev[0] === type) {
      prev[1] += payload;
    } else {
      ops.push([type, payload]);
    }
    return;
  }
  if (type === "ins") {
    if (!payload.length) return;
    const prev = ops[ops.length - 1];
    if (prev && prev[0] === "ins") {
      for (const line of payload) prev[1].push(line);
    } else {
      ops.push(["ins", [...payload]]);
    }
  }
}

function myersMiddleOps(a, b) {
  const n = a.length;
  const m = b.length;
  if (n === 0 && m === 0) return [];
  if (n === 0) return [["ins", b]];
  if (m === 0) return [["del", n]];
  if (n + m > MAX_DIFF_LINES) {
    return [["del", n], ["ins", b]];
  }

  const maxD = Math.min(n + m, MAX_MYERS_EDIT_DISTANCE);
  const offset = maxD + 1;
  const v = new Int32Array(2 * maxD + 3);
  const trace = [];
  let foundD = -1;

  for (let d = 0; d <= maxD; d++) {
    if (d === 0) {
      let x = 0;
      let y = 0;
      while (x < n && y < m && a[x] === b[y]) {
        x++;
        y++;
      }
      v[offset] = x;
      if (x >= n && y >= m) {
        foundD = 0;
        break;
      }
      continue;
    }

    trace.push(v.slice(offset - (d - 1), offset + (d - 1) + 1));
    for (let k = -d; k <= d; k += 2) {
      let x;
      if (k === -d || (k !== d && v[offset + k - 1] < v[offset + k + 1])) {
        x = v[offset + k + 1];
      } else {
        x = v[offset + k - 1] + 1;
      }
      let y = x - k;
      while (x < n && y < m && a[x] === b[y]) {
        x++;
        y++;
      }
      v[offset + k] = x;
      if (x >= n && y >= m) {
        foundD = d;
        break;
      }
    }
    if (foundD >= 0) break;
  }

  if (foundD < 0) {
    return [["del", n], ["ins", b]];
  }

  const reversed = [];
  let x = n;
  let y = m;
  for (let step = foundD; step >= 1; step--) {
    const prevStep = step - 1;
    const snap = trace[prevStep];
    const k = x - y;
    let prevK;
    if (k === -step || (k !== step && snap[k - 1 + prevStep] < snap[k + 1 + prevStep])) {
      prevK = k + 1;
    } else {
      prevK = k - 1;
    }
    const prevX = snap[prevK + prevStep];
    const prevY = prevX - prevK;
    while (x > prevX && y > prevY) {
      reversed.push(["eq", 1]);
      x--;
      y--;
    }
    if (x > prevX) {
      reversed.push(["del", 1]);
      x--;
    } else if (y > prevY) {
      reversed.push(["ins", b[y - 1]]);
      y--;
    }
  }
  while (x > 0 && y > 0) {
    reversed.push(["eq", 1]);
    x--;
    y--;
  }

  const ops = [];
  for (let i = reversed.length - 1; i >= 0; i--) {
    const step = reversed[i];
    if (step[0] === "ins") pushOp(ops, "ins", [step[1]]);
    else pushOp(ops, step[0], step[1]);
  }
  return ops;
}

/**
 * Compute minimal line-level delta ops (`line-ops-v1`) transforming `baseText` into `targetText`.
 * Returns an array of `["eq", count]`, `["del", count]`, `["ins", [line1, ...]]`.
 */
export function createLineDelta(baseText, targetText) {
  if (typeof baseText !== "string" || typeof targetText !== "string") {
    throw new TypeError("createLineDelta expects string inputs");
  }
  const base = splitExactLines(baseText);
  if (baseText === targetText) {
    return base.length ? [["eq", base.length]] : [];
  }
  const target = splitExactLines(targetText);

  let prefix = 0;
  const maxPrefix = Math.min(base.length, target.length);
  while (prefix < maxPrefix && base[prefix] === target[prefix]) prefix++;

  let suffix = 0;
  const maxSuffix = Math.min(base.length - prefix, target.length - prefix);
  while (suffix < maxSuffix && base[base.length - 1 - suffix] === target[target.length - 1 - suffix]) {
    suffix++;
  }

  const middleBase = base.slice(prefix, base.length - suffix);
  const middleTarget = target.slice(prefix, target.length - suffix);
  const middleOps = myersMiddleOps(middleBase, middleTarget);

  const ops = [];
  pushOp(ops, "eq", prefix);
  for (const op of middleOps) {
    pushOp(ops, op[0], op[1]);
  }
  pushOp(ops, "eq", suffix);
  return ops;
}

/**
 * Apply `line-ops-v1` delta ops to `baseText`, reconstructing `targetText` byte-for-byte.
 */
export function applyLineDelta(baseText, ops) {
  if (typeof baseText !== "string" || !Array.isArray(ops)) {
    throw new TypeError("applyLineDelta expects (string, Array)");
  }
  const base = splitExactLines(baseText);
  const out = [];
  let cursor = 0;

  for (const op of ops) {
    if (!Array.isArray(op) || op.length !== 2) {
      throw new Error("Invalid line delta op");
    }
    const [kind, payload] = op;
    if (kind === "eq") {
      if (!Number.isSafeInteger(payload) || payload < 0 || cursor + payload > base.length) {
        throw new Error("Invalid eq count in line delta");
      }
      for (let i = 0; i < payload; i++) out.push(base[cursor + i]);
      cursor += payload;
    } else if (kind === "del") {
      if (!Number.isSafeInteger(payload) || payload < 0 || cursor + payload > base.length) {
        throw new Error("Invalid del count in line delta");
      }
      cursor += payload;
    } else if (kind === "ins") {
      if (!Array.isArray(payload)) {
        throw new Error("Invalid ins payload in line delta");
      }
      for (const line of payload) {
        if (typeof line !== "string") throw new Error("Invalid inserted line in line delta");
        out.push(line);
      }
    } else {
      throw new Error("Unknown line delta op: " + String(kind));
    }
  }

  if (cursor !== base.length) {
    throw new Error("Line delta did not consume all base lines");
  }
  return out.join("");
}
