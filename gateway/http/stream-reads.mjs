import { HttpError } from "../shared/common.mjs";

function waitFor(signal, work) {
  if (signal.aborted) return Promise.reject(signal.reason);
  return new Promise((resolve, reject) => {
    const cancel = () => reject(signal.reason);
    signal.addEventListener("abort", cancel, { once: true });
    Promise.resolve().then(() => {
      signal.throwIfAborted();
      return work(signal);
    }).then(resolve, reject).finally(() => signal.removeEventListener("abort", cancel));
  });
}

const timeout = () => new HttpError(504, "STREAM_READ_TIMEOUT", "等待会话数据超时，请稍后重连");

export function streamRead(signal, read, milliseconds) {
  const deadline = new AbortController();
  const timer = setTimeout(() => deadline.abort(timeout()), milliseconds);
  return waitFor(AbortSignal.any([signal, deadline.signal]), read).finally(() => clearTimeout(timer));
}

export function streamReads({ milliseconds = 5000, concurrencyPerSource = 8, maxOutstanding = 64 } = {}) {
  const reading = new Map();
  const outstanding = new Map();
  const sourceSlots = new Map();
  let closed = false;

  function detach(key, entry) {
    if (reading.get(key) === entry) reading.delete(key);
  }

  async function read(key, subscriber, work, source = key) {
    subscriber.throwIfAborted();
    if (closed) throw timeout();
    let entry = reading.get(key);
    if (!entry) {
      // A wedged adapter retains its execution slot until its actual read settles.
      const slots = sourceSlots.get(source) ?? 0;
      if (outstanding.has(key) || slots >= concurrencyPerSource || outstanding.size >= maxOutstanding) throw timeout();
      sourceSlots.set(source, slots + 1);
      const abort = new AbortController();
      entry = { abort, subscribers: 0 };
      const owned = entry;
      reading.set(key, owned);
      outstanding.set(key, owned);
      abort.signal.addEventListener("abort", () => detach(key, owned), { once: true });
      const timer = setTimeout(() => abort.abort(timeout()), milliseconds);
      owned.work = Promise.resolve().then(() => {
        abort.signal.throwIfAborted();
        return work(abort.signal);
      }).finally(() => {
        clearTimeout(timer);
        detach(key, owned);
        outstanding.delete(key);
        const remaining = sourceSlots.get(source) - 1;
        if (remaining > 0) sourceSlots.set(source, remaining);
        else sourceSlots.delete(source);
      });
      void owned.work.catch(() => {});
    }
    entry.subscribers++;
    try {
      return await waitFor(AbortSignal.any([subscriber, entry.abort.signal]), () => entry.work);
    } finally {
      if (--entry.subscribers === 0) entry.abort.abort();
    }
  }

  return {
    read,
    close() {
      closed = true;
      for (const { abort } of reading.values()) abort.abort();
    },
  };
}
