import { mkdir, realpath } from "node:fs/promises";
import { join } from "node:path";
import { DatabaseSync } from "node:sqlite";

export async function claimStateDirectory(directory) {
  await mkdir(directory, { recursive: true });
  const canonical = await realpath(directory);
  // A dedicated SQLite writer lease is released by the OS after normal exit or a crash.
  const lock = new DatabaseSync(join(canonical, ".gateway-owner.lock"));
  try {
    lock.exec("PRAGMA busy_timeout=0; BEGIN IMMEDIATE");
  } catch (error) {
    lock.close();
    if (error.errcode === 5) throw new Error("Gateway state directory is already owned by another host");
    throw error;
  }
  process.once("exit", () => lock.close());
  return canonical;
}
