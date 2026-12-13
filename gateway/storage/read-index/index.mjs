// Readers take a session key and return only ready, visible rows. Locators use
// native byte offsets and lengths, excluding the terminating LF.
// A writer producer receives emit(edit), then returns its final watermark.
// Await a returned promise on full batches for bounded streaming backpressure.
// Edits are message rows, { hideTurn }, or { turnRange: { turn_id, start, end, partial } }.
// Pass { expected } to publish only if the watermark still matches the snapshot.
export { openReadIndex } from "./store.mjs";
export { rangeFetchRecord } from "./range-fetch.mjs";
export { createSessionIngestor } from "./ingestor.mjs";
