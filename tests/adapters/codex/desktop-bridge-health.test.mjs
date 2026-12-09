import assert from "node:assert/strict";
import { test } from "node:test";
import { desktopBridgeHealth } from "../../../gateway/adapters/codex/desktop-bridge-health.mjs";

test("a desktop updater that loses the broker reports detached until native handshake returns", async () => {
  let initialized = true;
  const status = desktopBridgeHealth({
    nativeAvailable: async ({ readOnly }) => {
      assert.equal(readOnly, true);
      return initialized;
    },
  }, { platform: "win32", read: async () => "running" });
  assert.deepEqual(await status({ readOnly: true }), { state: "attached" });
  initialized = false;
  assert.deepEqual(await status({ readOnly: true }), { state: "detached" });
  initialized = true;
  assert.deepEqual(await status({ readOnly: true }), { state: "attached" });
});

test("a stopped desktop and an unobservable process table have distinct states", async () => {
  const bound = { nativeAvailable: async () => false };
  const stopped = desktopBridgeHealth(bound, { platform: "win32", read: async () => "stopped" });
  const inaccessible = desktopBridgeHealth(bound, { platform: "win32", read: async () => { throw Error("fixture"); } });
  assert.deepEqual(await stopped(), { state: "stopped" });
  assert.deepEqual(await inaccessible(), { state: "unknown" });
  assert.deepEqual(await desktopBridgeHealth(undefined)(), { state: "unconfigured" });
});
