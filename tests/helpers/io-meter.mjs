export function createIoMeter() {
  let totalBytesRead = 0;
  let readCalls = 0;
  let maxSingleReadBytes = 0;

  const wrapHandle = handle => forward(handle, "read", async (buffer, offset, length, position) => {
    readCalls++;
    // Count requested bytes here so a short read can't hide an oversized request.
    maxSingleReadBytes = Math.max(maxSingleReadBytes, length);
    const result = await handle.read(buffer, offset, length, position);
    totalBytesRead += result.bytesRead;
    return result;
  });

  return {
    wrapHandle,
    wrapReader: reader => forward(reader, "open", async (...args) => wrapHandle(await reader.open(...args))),
    get totalBytesRead() { return totalBytesRead; },
    get readCalls() { return readCalls; },
    get maxSingleReadBytes() { return maxSingleReadBytes; },
    reset() {
      totalBytesRead = 0;
      readCalls = 0;
      maxSingleReadBytes = 0;
    },
  };
}

function forward(target, method, replacement) {
  return new Proxy(target, {
    get(object, property) {
      if (property === method) return replacement;
      const value = Reflect.get(object, property, object);
      return typeof value === "function" ? value.bind(object) : value;
    },
  });
}
