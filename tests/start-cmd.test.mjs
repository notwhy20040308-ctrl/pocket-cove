import assert from "node:assert/strict";
import { execFile } from "node:child_process";
import { copyFile, mkdir, mkdtemp, readFile, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { dirname, join } from "node:path";
import test from "node:test";
import { fileURLToPath } from "node:url";
import { promisify } from "node:util";

const execFileAsync = promisify(execFile);
const repoRoot = fileURLToPath(new URL("..", import.meta.url));
const startCmdSource = join(repoRoot, "START.cmd");

async function createStartFixture(t, { upExitCode = 0 } = {}) {
  const dir = await mkdtemp(join(tmpdir(), "pocket-cove-start-cmd-"));
  t.after(() => rm(dir, { recursive: true, force: true }).catch(() => {}));

  const setupDir = join(dir, "gateway", "tools", "setup");
  await mkdir(setupDir, { recursive: true });
  await copyFile(startCmdSource, join(dir, "START.cmd"));

  const logFile = join(dir, "invocations.jsonl");
  const stubScript = (name, exitCode = 0) => [
    "import { appendFileSync } from 'node:fs';",
    `appendFileSync(process.env.FIXTURE_LOG, JSON.stringify({ script: ${JSON.stringify(name)}, execPath: process.execPath, argv: process.argv.slice(2) }) + '\\n');`,
    exitCode ? `process.exit(${exitCode});` : "",
  ].join("\n") + "\n";

  await writeFile(join(setupDir, "up.mjs"), stubScript("up", upExitCode), "utf8");
  await writeFile(join(setupDir, "lite-update.mjs"), stubScript("lite-update", 0), "utf8");
  await writeFile(join(setupDir, "desktop-entry.mjs"), stubScript("desktop-entry", 0), "utf8");
  await writeFile(join(dir, "gateway", "tools", "upstream-sentinel.mjs"), stubScript("sentinel", 0), "utf8");

  return { dir, logFile };
}

async function runStartCmd(cwd, args, env) {
  try {
    const res = await execFileAsync("cmd.exe", ["/d", "/c", "START.cmd", ...args], {
      cwd,
      env,
      windowsHide: true,
      timeout: 20_000,
    });
    return { code: 0, stdout: res.stdout, stderr: res.stderr };
  } catch (err) {
    return {
      code: typeof err.code === "number" ? err.code : 1,
      stdout: String(err.stdout ?? ""),
      stderr: String(err.stderr ?? ""),
    };
  }
}

test("START.cmd contains zero PowerShell usage", async () => {
  const text = await readFile(startCmdSource, "utf8");
  assert.doesNotMatch(text, /powershell|pwsh/i);
  assert.match(text, /runtime\\node\.exe/i);
  assert.match(text, /ProgramFiles%\\nodejs\\node\.exe/i);
  assert.match(text, /--update/);
  assert.match(text, /timeout \/t 3 \/nobreak/i);
});

test("START.cmd resolves bundled runtime\\node.exe first, supports %ProgramFiles% fallback, --update, --sentinel, and auto-closes cleanly on 0 exit", {
  skip: process.platform !== "win32",
}, async (t) => {
  const sysRoot = process.env.SystemRoot || "C:\\Windows";
  const systemOnlyPath = `${sysRoot}\\System32;${sysRoot}`;

  // 1. Priority 1: Bundled runtime\node.exe wins even when PATH has NO node.exe!
  {
    const { dir, logFile } = await createStartFixture(t);
    const runtimeDir = join(dir, "runtime");
    await mkdir(runtimeDir, { recursive: true });
    const bundledNode = join(runtimeDir, "node.exe");
    await copyFile(process.execPath, bundledNode);

    const res = await runStartCmd(dir, [], {
      SystemRoot: sysRoot,
      ComSpec: process.env.ComSpec || `${sysRoot}\\System32\\cmd.exe`,
      PATH: systemOnlyPath,
      ProgramFiles: join(dir, "empty-program-files"),
      LocalAppData: join(dir, "empty-localappdata"),
      FIXTURE_LOG: logFile,
    });
    assert.equal(res.code, 0, res.stdout + res.stderr);
    assert.match(res.stdout, /Gateway running in background\. Closing this window in 3s\.\.\./);
    const records = (await readFile(logFile, "utf8")).trim().split(/\r?\n/).map((l) => JSON.parse(l));
    assert.equal(records.length, 1);
    assert.equal(records[0].script, "up");
    assert.equal(records[0].execPath.toLowerCase(), bundledNode.toLowerCase());
    assert.deepEqual(records[0].argv, ["--open", "--restart", "--desktop-shortcut"]);
  }

  // 2. Priority 3: %ProgramFiles%\nodejs\node.exe fallback works with empty PATH (simulates right after winget install).
  {
    const { dir, logFile } = await createStartFixture(t);
    const fakeProgramFiles = join(dir, "ProgramFiles");
    const pfNodeDir = join(fakeProgramFiles, "nodejs");
    await mkdir(pfNodeDir, { recursive: true });
    const pfNode = join(pfNodeDir, "node.exe");
    await copyFile(process.execPath, pfNode);

    const res = await runStartCmd(dir, ["--update", "--check"], {
      SystemRoot: sysRoot,
      ComSpec: process.env.ComSpec || `${sysRoot}\\System32\\cmd.exe`,
      PATH: systemOnlyPath,
      ProgramFiles: fakeProgramFiles,
      LocalAppData: join(dir, "empty-localappdata"),
      FIXTURE_LOG: logFile,
    });
    assert.equal(res.code, 0, res.stdout + res.stderr);
    const records = (await readFile(logFile, "utf8")).trim().split(/\r?\n/).map((l) => JSON.parse(l));
    assert.equal(records.length, 1);
    assert.equal(records[0].script, "lite-update");
    assert.equal(records[0].execPath.toLowerCase(), pfNode.toLowerCase());
    assert.deepEqual(records[0].argv, ["--update", "--check"]);
  }

  // 3. Priority 2: System PATH node.exe runs --sentinel and custom up flags, and propagates non-zero error exit.
  {
    const { dir, logFile } = await createStartFixture(t, { upExitCode: 7 });
    const envWithNode = {
      SystemRoot: sysRoot,
      ComSpec: process.env.ComSpec || `${sysRoot}\\System32\\cmd.exe`,
      PATH: `${dirname(process.execPath)};${systemOnlyPath}`,
      ProgramFiles: join(dir, "empty-program-files"),
      LocalAppData: join(dir, "empty-localappdata"),
      FIXTURE_LOG: logFile,
    };

    const sentinelRes = await runStartCmd(dir, ["--sentinel", "--json"], envWithNode);
    assert.equal(sentinelRes.code, 0, sentinelRes.stdout + sentinelRes.stderr);

    const failRes = await runStartCmd(dir, ["--port", "9100"], envWithNode);
    assert.equal(failRes.code, 7, failRes.stdout + failRes.stderr);

    const records = (await readFile(logFile, "utf8")).trim().split(/\r?\n/).map((l) => JSON.parse(l));
    assert.deepEqual(records.map((r) => [r.script, r.argv]), [
      ["sentinel", ["--sentinel", "--json"]],
      ["up", ["--desktop-shortcut", "--port", "9100"]],
    ]);
  }

  // 4. Missing Node on non-interactive CLI flag exits 1 cleanly without invoking up.mjs.
  {
    const { dir, logFile } = await createStartFixture(t);
    const res = await runStartCmd(dir, ["--update"], {
      SystemRoot: sysRoot,
      ComSpec: process.env.ComSpec || `${sysRoot}\\System32\\cmd.exe`,
      PATH: systemOnlyPath,
      ProgramFiles: join(dir, "empty-program-files"),
      LocalAppData: join(dir, "empty-localappdata"),
      FIXTURE_LOG: logFile,
    });
    assert.equal(res.code, 1);
    assert.match(res.stdout, /requires Node\.js 22\.13\+/);
  }
});
