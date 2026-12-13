import test from "node:test";
import assert from "node:assert/strict";
import { inspectSshSetup, openSshSettings } from "../../../gateway/tools/setup/ssh-setup.mjs";

test("local ssh setup detects missing service vs access errors and only opens the matching system page", async t => {
  const original = process.env.SystemRoot;
  process.env.SystemRoot ??= "windows-fixture";
  t.after(() => { if (original === undefined) delete process.env.SystemRoot; });
  for (const [sample, state, page] of [
    [1060, "missing", "features"], [5, "unknown", null],
    ["SERVICE_NAME: sshd\r\n TYPE : 10 WIN32_OWN_PROCESS\r\n STATE : 1  STOPPED", "stopped", "services"],
    ["服务名称: sshd\n 类型 : 10 WIN32_OWN_PROCESS\n 状态 : 4 RUNNING", "running", "services"],
    ["TYPE : 10\nSTATE : 2 START_PENDING", "pending", null], ["unreadable", "unknown", null],
  ]) {
    const calls = [];
    const result = await inspectSshSetup({ platform: "win32", query: async (file, args, opts) => {
      calls.push(args);
      assert.match(file, /sc\.exe$/);
      assert.equal(opts.windowsHide, true);
      if (typeof sample === "number") throw Object.assign(new Error(), { code: sample });
      return {stdout: Buffer.from(sample)};
    } });
    assert.deepEqual(result, {state});
    assert.deepEqual(calls, [["query", "sshd"]]);
    assert.equal(await openSshSettings(result, async (exe, args) => {
      assert.match(exe, page === "features" ? /explorer\.exe$/ : /mmc\.exe$/);
      assert.match(args[0], page === "features" ? /^ms-settings:optionalfeatures$/ : /services\.msc$/);
      calls.push(args);
    }), page);
    assert.equal(calls.length, page ? 2 : 1);
  }
  assert.equal(await inspectSshSetup({platform:"darwin"}), null);
});
