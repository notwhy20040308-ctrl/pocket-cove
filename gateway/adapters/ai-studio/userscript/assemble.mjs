import { randomUUID } from "node:crypto";
import { readFile, rename, rm, writeFile } from "node:fs/promises";

const parts = [
  "metadata.txt",
  "bootstrap-and-transcript.js",
  "settings-and-controls.js",
  "diagnostics-and-scheduling.js",
  "registration-and-exchange.js",
];
const artifact = new URL("../ai-studio-browser.user.js", import.meta.url);
const args = process.argv.slice(2);

if (args.length > 1 || (args.length && args[0] !== "--check")) {
  console.error("Usage: node gateway/adapters/ai-studio/userscript/assemble.mjs [--check]");
  process.exitCode = 2;
} else {
  const [metadata, ...body] = await Promise.all(parts.map(name => readFile(new URL(name, import.meta.url))));
  const eol = metadata.includes("\r\n") ? "\r\n" : "\n";
  const blankLine = Buffer.from(eol);
  const sections = body.flatMap((part, index) => index === 0 ? [part] : [blankLine, part]);
  const opening = Buffer.from(eol + "(() => {" + eol);
  const closing = Buffer.from("})();" + eol);
  const assembled = Buffer.concat([metadata, opening, ...sections, closing]);
  if (args[0] === "--check") {
    const installed = await readFile(artifact).catch(error => {
      if (error.code !== "ENOENT") throw error;
    });
    if (!installed || !assembled.equals(installed)) {
      console.error("gateway/adapters/ai-studio/ai-studio-browser.user.js is out of sync. Run node gateway/adapters/ai-studio/userscript/assemble.mjs");
      process.exitCode = 1;
    }
  } else {
    const temporary = new URL(".ai-studio-browser-" + randomUUID() + ".tmp", artifact);
    try {
      await writeFile(temporary, assembled, { flag: "wx" });
      await rename(temporary, artifact);
    } finally {
      await rm(temporary, { force: true });
    }
  }
}
