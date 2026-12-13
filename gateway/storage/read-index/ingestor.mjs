import { isDeepStrictEqual } from "node:util";
import { eventLoopSlice } from "../../shared/event-loop-slice.mjs";
import {
  openSource, readIndexChunkBytes, readIndexFileIdentity, readIndexMaxRecordBytes, readIndexSourceStamp, statSource,
} from "./range-fetch.mjs";

const statOptions = { bigint: true };
const anchorBytes = 64;
const tail = (previous, data) => data.length >= anchorBytes
  ? Buffer.from(data.subarray(-anchorBytes))
  : Buffer.concat([previous.subarray(Math.max(0, previous.length + data.length - anchorBytes)), data]);

function parseRecord(line) {
  try { return JSON.parse(line.toString("utf8")); } catch { return undefined; }
}

// source can be an openLog-compatible reader. project runs in file order and
// can return one edit, an array of edits, or nothing. Its third argument is the
// previous watermark for appends and undefined for a full scan.
export function createSessionIngestor({ store, chunkBytes = readIndexChunkBytes }) {
  if (!Number.isSafeInteger(chunkBytes) || chunkBytes < 1 || chunkBytes > readIndexChunkBytes) {
    throw new RangeError("Invalid read-index chunkBytes");
  }
  const sessions = new Map();
  const { getWatermark, applyAppend, rebuildSession, markStale } = store;

  async function scan({ session_key, platform, source_path, source = source_path, parser_version = 1, project }) {
    const previous = getWatermark(session_key);
    let fd, bytesRead = 0;
    try {
      fd = await openSource(source);
      const info = await fd.stat(statOptions);
      const file_identity = readIndexFileIdentity(info);
      const file_size = Number(info.size);
      const source_stamp = readIndexSourceStamp(info);
      let append = previous?.state === "ready" && previous.platform === platform &&
        previous.source_path === source_path && previous.file_identity === file_identity &&
        previous.parser_version === parser_version && file_size >= previous.file_size;
      if (append && source_stamp === previous.source_stamp) {
        const current = await statSource(source);
        if (readIndexFileIdentity(current) !== file_identity || readIndexSourceStamp(current) !== source_stamp) {
          throw new Error("Read-index source changed during ingestion");
        }
        return { status: "unchanged", bytesRead };
      }
      append &&= file_size > previous.file_size;

      async function read(buffer, offset) {
        for (let length = 0; length < buffer.length;) {
          const read = await fd.read(buffer, length, buffer.length - length, offset + length);
          if (!read.bytesRead) throw new Error("Read-index source ended during ingestion");
          length += read.bytesRead;
          bytesRead += read.bytesRead;
        }
      }

      let next_offset = append ? previous.next_offset : 0;
      let tail_anchor = Buffer.alloc(0);
      if (next_offset) {
        tail_anchor = Buffer.allocUnsafe(Math.min(anchorBytes, next_offset));
        // Small test chunks also limit the read size of the watermark probe.
        for (let part = 0; part < tail_anchor.length; part += chunkBytes) {
          await read(tail_anchor.subarray(part, part + chunkBytes), next_offset - tail_anchor.length + part);
        }
        if (!tail_anchor.equals(previous.tail_anchor)) {
          append = false;
          next_offset = 0;
          tail_anchor = Buffer.alloc(0);
        }
      }

      const publish = append ? applyAppend : rebuildSession;
      const applied = await publish(session_key, async emit => {
        const slice = eventLoopSlice();
        let parts = [], length = 0, rolling = tail_anchor, recordStart = next_offset;
        for (let pos = next_offset; pos < file_size;) {
          const block = Buffer.allocUnsafe(Math.min(chunkBytes, file_size - pos));
          await read(block, pos);
          let from = 0;
          for (let nl; (nl = block.indexOf(10, from)) !== -1; from = nl + 1) {
            const part = block.subarray(from, nl);
            const byte_len = length + part.length;
            if (byte_len && byte_len <= readIndexMaxRecordBytes) {
              const line = parts.length ? Buffer.concat([...parts, part], byte_len) : part;
              const record = parseRecord(line);
              if (record && typeof record === "object" && !Array.isArray(record)) {
                const edits = project(record, { file_identity, byte_offset: recordStart, byte_len }, append ? previous : undefined);
                for (const edit of Array.isArray(edits) ? edits : edits ? [edits] : []) {
                  const drain = emit("msg_id" in edit ? { byte_offset: recordStart, byte_len, ...edit } : edit);
                  if (drain) await drain;
                }
              }
            }
            next_offset = recordStart = pos + nl + 1;
            parts = [];
            length = 0;
            const wait = slice();
            if (wait) await wait;
          }
          if (from) tail_anchor = tail(rolling, block.subarray(0, from));
          length += block.length - from;
          if (length > readIndexMaxRecordBytes) parts = [];
          else if (from < block.length) parts.push(block.subarray(from));
          rolling = tail(rolling, block);
          pos += block.length;
          const wait = slice();
          if (wait) await wait;
        }
        const current = await statSource(source);
        const after = await fd.stat(statOptions);
        if (readIndexFileIdentity(current) !== file_identity ||
            readIndexSourceStamp(current) !== readIndexSourceStamp(after) ||
            (after.size <= info.size && readIndexSourceStamp(after) !== source_stamp)) {
          throw new Error("Read-index source changed during ingestion");
        }
        return { platform, source_path, file_identity, file_size, next_offset, tail_anchor, source_stamp, parser_version };
      }, { expected: previous });
      return { status: applied ? (append ? "appended" : "rebuilt") : "superseded", bytesRead };
    } catch (error) {
      if (previous?.state === "ready" && isDeepStrictEqual(getWatermark(session_key), previous)) markStale(session_key);
      throw error;
    } finally {
      await fd?.close();
    }
  }

  return {
    ingest(input) {
      const key = input.session_key;
      const task = (sessions.get(key) ?? Promise.resolve()).then(() => scan(input));
      const settled = task.catch(() => {}).finally(() => {
        if (sessions.get(key) === settled) sessions.delete(key);
      });
      sessions.set(key, settled);
      return task;
    },
  };
}
