// Minimal, zero-dependency ISO/IEC 18004 QR Code encoder (Byte mode, ECC Level L, Versions 1–12)
// and Unicode half-block terminal renderer for AgentPocket 30-second local pairing (ISS-251).

// Version specs for Error Correction Level L (total codewords, data codewords, EC codewords per block, block count, alignment centers)
const VERSION_SPECS = [
  null,
  { v: 1, total: 26, data: 19, ecPerBlock: 7, blocks: [[1, 19]], align: [] },
  { v: 2, total: 44, data: 34, ecPerBlock: 10, blocks: [[1, 34]], align: [6, 18] },
  { v: 3, total: 70, data: 55, ecPerBlock: 15, blocks: [[1, 55]], align: [6, 22] },
  { v: 4, total: 100, data: 80, ecPerBlock: 20, blocks: [[1, 80]], align: [6, 26] },
  { v: 5, total: 134, data: 108, ecPerBlock: 26, blocks: [[1, 108]], align: [6, 30] },
  { v: 6, total: 172, data: 136, ecPerBlock: 18, blocks: [[2, 68]], align: [6, 34] },
  { v: 7, total: 196, data: 156, ecPerBlock: 20, blocks: [[2, 78]], align: [6, 22, 38] },
  { v: 8, total: 242, data: 194, ecPerBlock: 24, blocks: [[2, 97]], align: [6, 24, 42] },
  { v: 9, total: 292, data: 232, ecPerBlock: 30, blocks: [[2, 116]], align: [6, 26, 46] },
  { v: 10, total: 346, data: 274, ecPerBlock: 18, blocks: [[2, 68], [2, 69]], align: [6, 28, 50] },
  { v: 11, total: 404, data: 324, ecPerBlock: 20, blocks: [[4, 81]], align: [6, 30, 54] },
  { v: 12, total: 466, data: 370, ecPerBlock: 24, blocks: [[2, 92], [2, 93]], align: [6, 32, 58] },
];

// Precomputed 15-bit format strings for ECC Level L (01) and masks 0..7
const FORMAT_BITS_L = [
  0x77c4, 0x72f3, 0x7daa, 0x789d, 0x662f, 0x6318, 0x6c41, 0x6976,
];

// Precomputed 18-bit version info for versions 7..12
const VERSION_BITS = {
  7: 0x07c94,
  8: 0x085bc,
  9: 0x09a99,
  10: 0x0a4d3,
  11: 0x0bbf6,
  12: 0x0c762,
};

// GF(256) log/antilog tables with primitive polynomial 0x11d
const GF_EXP = new Uint8Array(512);
const GF_LOG = new Uint8Array(256);
{
  let x = 1;
  for (let i = 0; i < 255; i++) {
    GF_EXP[i] = x;
    GF_LOG[x] = i;
    x <<= 1;
    if (x & 0x100) x ^= 0x11d;
  }
  for (let i = 255; i < 512; i++) GF_EXP[i] = GF_EXP[i - 255];
}

function gfMul(a, b) {
  if (a === 0 || b === 0) return 0;
  return GF_EXP[GF_LOG[a] + GF_LOG[b]];
}

function rsGeneratorPoly(degree) {
  let poly = [1];
  for (let i = 0; i < degree; i++) {
    const next = new Array(poly.length + 1).fill(0);
    const factor = GF_EXP[i];
    for (let j = 0; j < poly.length; j++) {
      next[j] ^= poly[j];
      next[j + 1] ^= gfMul(poly[j], factor);
    }
    poly = next;
  }
  return poly;
}

function rsComputeEcc(data, ecCount) {
  const gen = rsGeneratorPoly(ecCount);
  const rem = new Uint8Array(ecCount);
  for (const byte of data) {
    const factor = byte ^ rem[0];
    rem.copyWithin(0, 1);
    rem[ecCount - 1] = 0;
    if (factor !== 0) {
      for (let i = 0; i < ecCount; i++) {
        rem[i] ^= gfMul(gen[i + 1], factor);
      }
    }
  }
  return rem;
}

function selectVersion(byteLength) {
  for (let v = 1; v < VERSION_SPECS.length; v++) {
    const spec = VERSION_SPECS[v];
    const countBits = v <= 9 ? 8 : 16;
    const neededBits = 4 + countBits + byteLength * 8;
    if (neededBits <= spec.data * 8) return spec;
  }
  throw new RangeError(`QR payload too large (${byteLength} bytes; max 367 bytes for v1-v12 L)`);
}

function buildDataCodewords(bytes, spec) {
  const bits = [];
  const pushBits = (val, len) => {
    for (let i = len - 1; i >= 0; i--) bits.push((val >>> i) & 1);
  };
  pushBits(0b0100, 4); // Byte mode
  pushBits(bytes.length, spec.v <= 9 ? 8 : 16);
  for (const b of bytes) pushBits(b, 8);

  const maxBits = spec.data * 8;
  const terminator = Math.min(4, maxBits - bits.length);
  for (let i = 0; i < terminator; i++) bits.push(0);
  while (bits.length % 8 !== 0) bits.push(0);

  const codewords = [];
  for (let i = 0; i < bits.length; i += 8) {
    let val = 0;
    for (let j = 0; j < 8; j++) val = (val << 1) | bits[i + j];
    codewords.push(val);
  }
  const padBytes = [0xec, 0x11];
  let padIdx = 0;
  while (codewords.length < spec.data) {
    codewords.push(padBytes[padIdx % 2]);
    padIdx++;
  }
  return codewords;
}

function interleaveBlocks(dataCodewords, spec) {
  const dataBlocks = [];
  const ecBlocks = [];
  let offset = 0;
  for (const [count, size] of spec.blocks) {
    for (let b = 0; b < count; b++) {
      const slice = dataCodewords.slice(offset, offset + size);
      offset += size;
      dataBlocks.push(slice);
      ecBlocks.push(rsComputeEcc(slice, spec.ecPerBlock));
    }
  }
  const out = [];
  const maxDataLen = Math.max(...dataBlocks.map(b => b.length));
  for (let i = 0; i < maxDataLen; i++) {
    for (const block of dataBlocks) {
      if (i < block.length) out.push(block[i]);
    }
  }
  for (let i = 0; i < spec.ecPerBlock; i++) {
    for (const ec of ecBlocks) out.push(ec[i]);
  }
  return out;
}

function createBaseMatrix(spec) {
  const size = spec.v * 4 + 17;
  const modules = Array.from({ length: size }, () => new Int8Array(size));
  const isFunc = Array.from({ length: size }, () => new Uint8Array(size));

  const setFunc = (r, c, dark) => {
    if (r < 0 || c < 0 || r >= size || c >= size) return;
    modules[r][c] = dark ? 1 : 0;
    isFunc[r][c] = 1;
  };

  // Finder patterns + separators
  const drawFinder = (top, left) => {
    for (let dr = -1; dr <= 7; dr++) {
      for (let dc = -1; dc <= 7; dc++) {
        const r = top + dr;
        const c = left + dc;
        if (r < 0 || c < 0 || r >= size || c >= size) continue;
        const inOuter = dr >= 0 && dr <= 6 && dc >= 0 && dc <= 6;
        const isBorder = dr === 0 || dr === 6 || dc === 0 || dc === 6;
        const isCore = dr >= 2 && dr <= 4 && dc >= 2 && dc <= 4;
        setFunc(r, c, inOuter && (isBorder || isCore));
      }
    }
  };
  drawFinder(0, 0);
  drawFinder(0, size - 7);
  drawFinder(size - 7, 0);

  // Timing patterns
  for (let i = 8; i < size - 8; i++) {
    const dark = i % 2 === 0;
    setFunc(6, i, dark);
    setFunc(i, 6, dark);
  }

  // Alignment patterns
  const centers = spec.align;
  for (let i = 0; i < centers.length; i++) {
    for (let j = 0; j < centers.length; j++) {
      if ((i === 0 && j === 0) || (i === 0 && j === centers.length - 1) || (i === centers.length - 1 && j === 0)) {
        continue;
      }
      const cr = centers[i];
      const cc = centers[j];
      for (let dr = -2; dr <= 2; dr++) {
        for (let dc = -2; dc <= 2; dc++) {
          const dist = Math.max(Math.abs(dr), Math.abs(dc));
          setFunc(cr + dr, cc + dc, dist !== 1);
        }
      }
    }
  }

  // Reserve format info strips + dark module
  for (let i = 0; i <= 8; i++) {
    if (i !== 6) {
      setFunc(8, i, false);
      setFunc(i, 8, false);
    }
  }
  for (let i = size - 8; i < size; i++) {
    setFunc(8, i, false);
    setFunc(i, 8, false);
  }
  setFunc(size - 8, 8, true);

  // Version info for v >= 7
  if (spec.v >= 7) {
    const vbits = VERSION_BITS[spec.v];
    for (let i = 0; i < 18; i++) {
      const bit = ((vbits >>> i) & 1) === 1;
      const a = Math.floor(i / 3);
      const b = size - 11 + (i % 3);
      setFunc(a, b, bit);
      setFunc(b, a, bit);
    }
  }

  return { size, modules, isFunc };
}

function placeDataBits(base, codewords) {
  const { size, modules, isFunc } = base;
  const bits = [];
  for (const cw of codewords) {
    for (let i = 7; i >= 0; i--) bits.push((cw >>> i) & 1);
  }
  let bitIdx = 0;
  let upward = true;
  for (let right = size - 1; right >= 1; right -= 2) {
    if (right === 6) right = 5;
    for (let step = 0; step < size; step++) {
      const r = upward ? size - 1 - step : step;
      for (let dx = 0; dx < 2; dx++) {
        const c = right - dx;
        if (!isFunc[r][c]) {
          modules[r][c] = bitIdx < bits.length ? bits[bitIdx++] : 0;
        }
      }
    }
    upward = !upward;
  }
}

function maskBit(mask, r, c) {
  switch (mask) {
    case 0: return (r + c) % 2 === 0;
    case 1: return r % 2 === 0;
    case 2: return c % 3 === 0;
    case 3: return (r + c) % 3 === 0;
    case 4: return (Math.floor(r / 2) + Math.floor(c / 3)) % 2 === 0;
    case 5: return ((r * c) % 2) + ((r * c) % 3) === 0;
    case 6: return (((r * c) % 2) + ((r * c) % 3)) % 2 === 0;
    case 7: return (((r + c) % 2) + ((r * c) % 3)) % 2 === 0;
    default: return false;
  }
}

function writeFormatBits(mat, mask) {
  const size = mat.length;
  const bits = FORMAT_BITS_L[mask];
  const bitAt = (i) => (bits >>> i) & 1;

  // Around top-left finder
  for (let i = 0; i <= 5; i++) mat[8][i] = bitAt(14 - i);
  mat[8][7] = bitAt(8);
  mat[8][8] = bitAt(7);
  mat[7][8] = bitAt(6);
  for (let i = 0; i <= 5; i++) mat[5 - i][8] = bitAt(5 - i);

  // Split across bottom-left and top-right
  for (let i = 0; i <= 6; i++) mat[size - 1 - i][8] = bitAt(14 - i);
  for (let i = 0; i <= 7; i++) mat[8][size - 8 + i] = bitAt(7 - i);
}

function penaltyScore(mat) {
  const n = mat.length;
  let score = 0;

  // Rule 1: adjacent runs >= 5
  const scoreRun = (read) => {
    for (let i = 0; i < n; i++) {
      let runColor = read(i, 0);
      let runLen = 1;
      for (let j = 1; j < n; j++) {
        const cur = read(i, j);
        if (cur === runColor) {
          runLen++;
        } else {
          if (runLen >= 5) score += 3 + (runLen - 5);
          runColor = cur;
          runLen = 1;
        }
      }
      if (runLen >= 5) score += 3 + (runLen - 5);
    }
  };
  scoreRun((r, c) => mat[r][c]);
  scoreRun((c, r) => mat[r][c]);

  // Rule 2: 2x2 blocks
  for (let r = 0; r < n - 1; r++) {
    for (let c = 0; c < n - 1; c++) {
      const v = mat[r][c];
      if (v === mat[r][c + 1] && v === mat[r + 1][c] && v === mat[r + 1][c + 1]) {
        score += 3;
      }
    }
  }

  // Rule 4: dark ratio balance
  let dark = 0;
  for (let r = 0; r < n; r++) for (let c = 0; c < n; c++) if (mat[r][c]) dark++;
  const pct = (dark * 100) / (n * n);
  score += Math.floor(Math.abs(pct - 50) / 5) * 10;
  return score;
}

/**
 * Encodes a UTF-8 string into a QR matrix (`number[][]` of 0/1) using Byte mode + ECC L.
 */
export function encodeQrMatrix(text) {
  const bytes = Buffer.from(String(text), "utf8");
  const spec = selectVersion(bytes.length);
  const dataCodewords = buildDataCodewords(bytes, spec);
  const allCodewords = interleaveBlocks(dataCodewords, spec);
  const base = createBaseMatrix(spec);
  placeDataBits(base, allCodewords);

  let bestMatrix = null;
  let bestScore = Infinity;
  let bestMask = 0;
  for (let mask = 0; mask < 8; mask++) {
    const candidate = base.modules.map((row, r) => {
      const copy = new Int8Array(row);
      for (let c = 0; c < base.size; c++) {
        if (!base.isFunc[r][c] && maskBit(mask, r, c)) {
          copy[c] ^= 1;
        }
      }
      return copy;
    });
    writeFormatBits(candidate, mask);
    const sc = penaltyScore(candidate);
    if (sc < bestScore) {
      bestScore = sc;
      bestMatrix = candidate;
      bestMask = mask;
    }
  }
  return {
    version: spec.v,
    size: base.size,
    mask: bestMask,
    matrix: bestMatrix.map(row => Array.from(row)),
  };
}

/**
 * Renders a QR matrix compactly in Unicode half-blocks (`▀`, `▄`, `█`, ` `) with a quiet zone.
 * Note: dark terminals render foreground glyphs brighter than background, so inverting dark/light
 * (`invert = true`, default) produces a light border and dark modules that phone cameras scan cleanly.
 */
export function renderQrUnicode(text, { quietZone = 2, invert = true } = {}) {
  const { matrix, size } = encodeQrMatrix(text);
  const total = size + quietZone * 2;
  const isLight = (r, c) => {
    const mr = r - quietZone;
    const mc = c - quietZone;
    const dark = mr >= 0 && mc >= 0 && mr < size && mc < size ? matrix[mr][mc] === 1 : false;
    return invert ? !dark : dark;
  };
  const lines = [];
  for (let r = 0; r < total; r += 2) {
    let line = "";
    for (let c = 0; c < total; c++) {
      const top = isLight(r, c);
      const bot = r + 1 < total ? isLight(r + 1, c) : invert;
      if (top && bot) line += "█";
      else if (top && !bot) line += "▀";
      else if (!top && bot) line += "▄";
      else line += " ";
    }
    lines.push(line);
  }
  return lines.join("\n");
}
