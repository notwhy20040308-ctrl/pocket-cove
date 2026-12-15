// A leading 1 preserves all leading zeroes. BigInt and string Map keys are
// disjoint, so new/other ID formats and mixed case round-trip verbatim.
export function receiptKey(response) {
  return /^resp_[0-9a-f]+$/.test(response) ? BigInt("0x1" + response.slice(5)) : response;
}

export function responseId(key) {
  return typeof key === "bigint" ? "resp_" + key.toString(16).slice(1) : key;
}

// The common provider ID is exactly 25 bytes. Keep those bytes + the
// explicit-owner flag together per session. Unknown formats stay lossless.
const packedId = /^resp_[0-9a-f]{50}$/;
const stride = 26;
function pack(id, entries) {
  const other = new Map();
  let count = 0;
  for (const key of entries.keys()) if (packedId.test(key)) count++;
  const packed = Buffer.allocUnsafeSlow(count * stride);
  let pos = 0;
  for (const [response, explicit] of entries) {
    if (!packedId.test(response)) other.set(receiptKey(response),explicit);
    else {
      packed.write(response.slice(5), pos, 25, "hex");
      packed[pos+25] = explicit ? 1 : 0;
      pos += stride;
    }
  }
  return { id, packed, other };
}

// Derived lookup lives only until a session changes. Offsets are 1-based
// (zero is the chain terminator). The bucket never determines identity.
function inverse(sessions) {
  let count = 0;
  const pages = [...sessions.values()];
  for (const page of pages) count += page.packed.length / stride;
  const heads = new Uint32Array(2 ** Math.ceil(Math.log2(count || 1)));
  const next = new Uint32Array(count + 1);
  const owners = new Uint32Array(count + 1);
  const other = new Map(), shared = new Map();
  let size = 0, index = 0;
  const bucket = (data,pos) => (data.readUInt32LE(pos+9) ^ data.readUInt32LE(pos+21)) & (heads.length - 1);
  function find(data,pos) {
    for (let n = heads[bucket(data,pos)]; n; n = next[n]) {
      const page = pages[owners[n]];
      const offset = (n - page.start) * stride;
      if (!data.compare(page.packed, offset, offset+25, pos, pos+25)) return n;
    }
    return 0;
  }
  function share(key, first, explicit, page, flag) {
    if (!shared.has(key)) shared.set(key,new Map([[first.id,explicit]]));
    shared.get(key).set(page.id,flag);
  }
  for (const [i,page] of pages.entries()) {
    page.start = index + 1;
    for (let pos=0;pos<page.packed.length;pos+=stride) {
      index++;
      const existing = find(page.packed,pos);
      if (existing) {
        const first = pages[owners[existing]];
        const key = receiptKey("resp_" + page.packed.toString("hex",pos,pos+25));
        share(key,first,!!first.packed[(existing-first.start)*stride+25],page,!!page.packed[pos+25]);
        continue;
      }
      const slot = bucket(page.packed,pos);
      owners[index] = i;
      next[index] = heads[slot];
      heads[slot] = index;
      size++;
    }
    for (const [key,flag] of page.other) {
      const first = other.get(key);
      if (first) share(key,first,first.other.get(key),page,flag);
      else other.set(key,page);
    }
  }
  function lookup(key) {
    const response = responseId(key);
    if (!packedId.test(response)) {
      const page = other.get(key);
      return page && [page.id,page.other.get(key)];
    }
    const n = find(Buffer.from(response.slice(5),"hex"),0);
    if (!n) return;
    const page = pages[owners[n]];
    return [page.id,!!page.packed[(n-page.start)*stride+25]];
  }
  function* keys() {
    yield* other.keys();
    for (const page of pages) for (let pos=0;pos<page.packed.length;pos+=stride) {
      const key = receiptKey("resp_" + page.packed.toString("hex",pos,pos+25));
      if (!shared.has(key) || shared.get(key).keys().next().value === page.id) yield key;
    }
  }
  return { size:size+other.size, lookup, keys, shared };
}

export function recoveredReceipts() {
  const sessions = new Map();
  let cached;
  const index = () => cached ??= inverse(sessions);
  function conflicts(native) {
    const { shared, lookup } = index();
    const duplicates = new Map();
    for (const [key,ids] of shared) duplicates.set(responseId(key),new Map(ids));
    for (const [key,candidate] of native) {
      if (shared.has(key)) continue;
      const owner = lookup(key);
      if (owner && owner[0] !== candidate) duplicates.set(responseId(key),new Map([owner]));
    }
    return duplicates;
  }
  return {
    members: {
      get size() { return index().size; },
      has: key => !!index().lookup(key),
      keys: () => index().keys(),
    },
    sessions, conflicts,
    remove(id) { if (sessions.delete(id)) cached = undefined; },
    replace(id,entries) {
      sessions.set(id,pack(id,entries));
      cached = undefined;
    },
    clear() { sessions.clear(); cached = undefined; },
  };
}
