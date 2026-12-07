import { redactInlineSecrets } from "../../shared/document-redaction.mjs";
import { shortName, toolArgs } from "./turn-changes.mjs";
import { shellTools, commandSummary } from "./command-summary.mjs";

const pageBytes = 16 * 1024;
const inputBytes = 4 * 1024;
const privateKey = /-----BEGIN [\w ]*PRIVATE KEY-----[\s\S]*?(?:-----END [\w ]*PRIVATE KEY-----|$)/gi;
const hiddenBinary = /^data:(?:image|video|audio|application)\//i;
const binaryTypes = new Set(["input_image", "output_image", "image", "image_url", "input_audio", "output_audio"]);

function display(text) {
  if (typeof text !== "string") return { text: "", redacted: false };
  const clean = redactInlineSecrets(text.replace(privateKey, "[REDACTED PRIVATE KEY]"))
    .replace(/(--(?:password|token|api-key|app-key|secret)(?:\s+|=))(?:"[^"\r\n]*"|'[^'\r\n]*'|[^\s]+)(?=\s|$)/gi, "$1[REDACTED]")
    .replace(/^data:(?:image|video|audio|application)\/[^\r\n]*/gim, "[已省略二进制]")
    .replace(/[\x00-\x08\x0b\x0c\x0e-\x1f\x7f\u202a-\u202e\u2066-\u2069]/g, "")
    .toWellFormed();
  return { text: clean, redacted: clean !== text };
}

function utf8Boundary(bytes, offset, direction) {
  while (offset > 0 && offset < bytes.length && (bytes[offset] & 0xc0) === 0x80) offset += direction;
  return offset;
}

function safeJson(value) {
  if (value === undefined || value === null) return;
  return JSON.stringify(value, (key, entry) => {
    if (entry && typeof entry === "object" && binaryTypes.has(entry.type)) return { type: entry.type, preview: "media" };
    if (typeof entry === "string" && hiddenBinary.test(entry)) return "[已省略二进制]";
    return entry;
  }, 2);
}

function boundedInput(value) {
  const raw = typeof value === "string" ? value : safeJson(value);
  const projected = display(raw);
  if (!projected.text) return {};
  const bytes = Buffer.from(projected.text);
  const end = utf8Boundary(bytes, Math.min(bytes.length, inputBytes), -1);
  return { text: bytes.toString("utf8", 0, end), truncated: end < bytes.length, redacted: projected.redacted };
}

function commandInput(name, raw, nativeArgv) {
  if (Array.isArray(nativeArgv) && nativeArgv.length && nativeArgv.every(value => typeof value === "string")) {
    const shell = nativeArgv[0].split(/[\\/]/).at(-1).toLowerCase();
    if (/^(?:cmd(?:\.exe)?|bash|sh|zsh)$/.test(shell) && /^(?:\/[ck]|-l?c)$/i.test(nativeArgv.at(-2) ?? "")) {
      return { command: nativeArgv.at(-1) };
    }
    return { command: nativeArgv[0], parameters: nativeArgv.slice(1) };
  }
  const args = toolArgs(raw);
  if (shellTools.has(shortName(name))) {
    const command = args.cmd ?? args.command ?? args.CommandLine;
    if (typeof command === "string") return { command };
  }
  return { parameters: raw };
}

// Preserve the native stream distinction. Array entries may contain both text
// and images, whose bytes are already served by the media route.
function outputStreams(output, isCommand) {
  const streams = new Map();
  function add(name, value, format = "text") {
    const rendered = typeof value === "string" && format === "text" ? value : safeJson(value);
    if (typeof rendered !== "string") return;
    const projected = display(rendered);
    streams.set(name, { name, format: projected.redacted ? "text" : format,
      bytes: Buffer.from(projected.text), redacted: projected.redacted });
  }

  if (typeof output === "string") {
    if (isCommand && output.trimStart().startsWith("{")) {
      const envelope = toolArgs(output);
      if (Number.isInteger(envelope.exit_code ?? envelope.exitCode) &&
          [envelope.stdout, envelope.stderr, envelope.output, envelope.aggregated_output].some(value => typeof value === "string")) {
        return outputStreams(envelope, true);
      }
    }
    if (!isCommand) {
      try {
        JSON.parse(output);
        add("result", output);
        if (!streams.get("result").redacted) streams.get("result").format = "json";
        return streams;
      }
      catch { /* The native result is plain text. */ }
    }
    add(isCommand ? "combined" : "result", output);
  } else if (Array.isArray(output)) {
    const text = output.filter(block => block && !binaryTypes.has(block.type) && typeof block.text === "string");
    if (text.length && text.length === output.filter(block => !binaryTypes.has(block?.type)).length) {
      add(isCommand ? "combined" : "result", text.map(block => block.text).join("\n"));
    } else if (output.some(block => !binaryTypes.has(block?.type))) add("result", output, "json");
  } else if (output && typeof output === "object") {
    const { stdout, stderr, output: combined, aggregated_output: aggregated, text, exitCode, exit_code, ...rest } = output;
    if (typeof stdout === "string") add("stdout", stdout);
    if (typeof stderr === "string") add("stderr", stderr);
    for (const candidate of [combined, aggregated, text]) {
      if (typeof candidate === "string") {
        if (!streams.size) add(isCommand ? "combined" : "result", candidate);
        break;
      }
    }
    if (Object.keys(rest).length) add("result", rest, "json");
  }
  return streams;
}

function projectPage(stream, requested) {
  const size = stream.bytes.length;
  const reset = requested !== undefined && requested > size;
  const tail = requested === undefined || reset;
  const offset = utf8Boundary(stream.bytes, tail ? Math.max(0, size - pageBytes) : requested, 1);
  const endOffset = utf8Boundary(stream.bytes, Math.min(size, offset + pageBytes), -1);
  return {
    stream: stream.name,
    format: stream.format,
    text: stream.bytes.toString("utf8", offset, endOffset),
    offset,
    endOffset,
    totalBytes: size,
    previousOffset: offset > 0 ? Math.max(0, offset - pageBytes) : null,
    nextOffset: endOffset < size ? endOffset : null,
    redacted: stream.redacted,
    ...(reset && { reset: true }),
  };
}

export function executionDetails({ name, raw, output, state, exitCode, nativeArgv, truncated }, query) {
  if (!query) return;
  const input = commandInput(name, raw, nativeArgv);
  const command = boundedInput(input.command);
  // Inline scripts and serialized shell payloads may contain encoded secrets.
  // Show the invocation class and keep the program body at its native source.
  const opaqueCommand = command.text && commandSummary(command.text).detailSummary === "运行 Python 内联代码";
  const parameters = boundedInput(input.parameters);
  const streams = outputStreams(output, Array.isArray(nativeArgv) || shellTools.has(shortName(name)));
  const selected = query.stream === undefined ? streams.values().next().value : streams.get(query.stream);
  return {
    version: 1,
    state,
    ...(Number.isInteger(exitCode) && { exitCode }),
    ...(command.text && { command: opaqueCommand ? "python -c" : command.text }),
    ...(parameters.text && { parameters: parameters.text }),
    ...(command.truncated || parameters.truncated || opaqueCommand ? { inputTruncated: true } : {}),
    ...(command.redacted || parameters.redacted ? { inputRedacted: true } : {}),
    ...(truncated && { truncated: true }),
    streams: [...streams.values()].map(({ name, format, bytes }) => ({ name, format, totalBytes: bytes.length })),
    ...(selected && { page: projectPage(selected, query.offset) }),
  };
}
