import { readdirSync } from "node:fs";
import { dirname, join, relative, resolve } from "node:path";
import { spawnSync } from "node:child_process";
import { fileURLToPath } from "node:url";

const tests = dirname(fileURLToPath(import.meta.url));
const repo = resolve(tests, "..");
// Direct CLI compatibility entries import suites that the recursive walk already finds.
const entryPoints = new Set([
  "gateway.integration.test.mjs", "gateway-layering-boundaries.test.mjs",
  "phase23-bff-transport.test.mjs", "run-progress.test.mjs",
  "session-lifecycle.test.mjs",
  "codex-async-question.test.mjs",
  "transport-contract-b0.test.mjs",
  "group-overview-deadline.test.mjs",
  "pending-interactions.test.mjs", "pending-answer-contract.test.mjs",
]);

function suites(directory) {
  const files = [];
  for (const entry of readdirSync(directory, { withFileTypes: true })) {
    if (entry.name.startsWith(".") || entry.name === "node_modules") continue;
    const path = join(directory, entry.name);
    if (entry.isDirectory()) files.push(...suites(path));
    else if (entry.isFile() && entry.name.endsWith(".test.mjs") &&
             !(directory === tests && entryPoints.has(entry.name))) {
      files.push(relative(repo, path));
    }
  }
  return files;
}

const shared = process.argv.includes("--shared");
const files = suites(tests).filter(file => !shared || !/^tests[\\/]internal[\\/]/.test(file)).sort();
if (!files.length) throw new Error("No Node test suites found");
const result = spawnSync(process.execPath, ["--test", "--test-concurrency=1", ...process.argv.slice(2).filter(arg => arg !== "--shared"), ...files], {
  cwd: repo, stdio: "inherit",
});
if (result.error) throw result.error;
process.exitCode = result.status ?? 1;
