import assert from "node:assert/strict";
import { mkdir, mkdtemp, readFile, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { test } from "node:test";
import { codexFileCommands } from "../../../gateway/adapters/codex/slash-commands.mjs";

test("concurrent slash discovery bounds a stalled config reader and retries the same config", { timeout: 8000 }, async t => {
  const root = await mkdtemp(join(tmpdir(), "codex-slash-probe-"));
  const home = join(root, "home");
  const starts = join(root, "starts.txt");
  const release = join(root, "release.txt");
  await mkdir(join(home, "prompts"), { recursive: true });
  await writeFile(join(home, "config.toml"), "[skills]\n");
  await writeFile(join(home, "prompts", "notes.md"), "fixture prompt");
  await writeFile(join(root, "sitecustomize.py"), `
from pathlib import Path
import os
import time
with Path(os.environ["POCKET_SLASH_FIXTURE_STARTS"]).open("a", encoding="utf-8") as trace:
    trace.write(f"{os.getpid()}\\n")
if not Path(os.environ["POCKET_SLASH_FIXTURE_RELEASE"]).exists():
    time.sleep(4)
`);
  const overrides = { PYTHONPATH: root, POCKET_SLASH_FIXTURE_STARTS: starts, POCKET_SLASH_FIXTURE_RELEASE: release };
  const env = Object.fromEntries(Object.keys(overrides).map(key => [key, process.env[key]]));
  Object.assign(process.env, overrides);
  t.after(async () => {
    for (const [key, value] of Object.entries(env)) {
      if (value === undefined) delete process.env[key];
      else process.env[key] = value;
    }
    await rm(root, { recursive: true, force: true, maxRetries: 5, retryDelay: 50 });
  });

  const skill = { name: "fixture-skill", path: join(home, "skills", "SKILL.md") };
  const read = () => codexFileCommands(home, "fixture", undefined, [skill]);
  const began = performance.now();
  const outcomes = (await Promise.allSettled([read(), read()])).map(result => result.status);
  const elapsed = Math.round(performance.now() - began);
  const members = async () => (await readFile(starts, "utf8")).trim().split(/\s+/).map(Number);
  const children = await members();
  t.diagnostic(JSON.stringify({ outcomes, elapsed, processStarts: children.length }));
  assert.deepEqual(outcomes, ["rejected", "rejected"]);
  assert.ok(elapsed < 3500);
  assert.equal(children.length, 1);
  assert.throws(() => process.kill(children[0], 0), { code: "ESRCH" });

  await writeFile(release, "");
  assert.deepEqual((await read()).map(row => row.name), ["fixture-skill", "prompts:notes"]);
  assert.deepEqual((await read()).map(row => row.name), ["fixture-skill", "prompts:notes"]);
  assert.equal((await members()).length, 2);

  await writeFile(join(home, "config.toml"), "[[skills.config]]\nenabled = false\npath = " + JSON.stringify(skill.path) + "\n");
  assert.deepEqual((await read()).map(row => row.name), ["prompts:notes"]);
  assert.equal((await members()).length, 3);
});
