import { setImmediate } from "node:timers/promises";

// SQLite iterators and protobuf decoders run synchronously. Check the budget
// between records so foreground HTTP work gets a turn during background scans.
export function eventLoopSlice() {
  let deadline = performance.now() + 6;
  return () => {
    if (performance.now() < deadline) return;
    return setImmediate().then(() => { deadline = performance.now() + 6; });
  };
}
