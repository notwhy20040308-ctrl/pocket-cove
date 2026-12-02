import { randomUUID } from "node:crypto";
import { mkdir, readFile, rename, rm, writeFile } from "node:fs/promises";
import { join } from "node:path";

const uuid = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;

// The host owns stateDir before startup. Rename publishes a complete ID even on repair.
export async function loadGatewayId(stateDir) {
  const path = join(stateDir, "gateway-id");
  try {
    const saved = (await readFile(path, "utf8")).trim();
    if (uuid.test(saved)) return saved;
  } catch (error) {
    if (error.code !== "ENOENT") throw error;
  }
  await mkdir(stateDir, { recursive: true });
  const id = randomUUID();
  const pending = path + "." + id + ".tmp";
  try {
    await writeFile(pending, id + "\n", { flag: "wx", mode: 0o600, flush: true });
    await rename(pending, path);
  } finally {
    await rm(pending, { force: true });
  }
  return id;
}
