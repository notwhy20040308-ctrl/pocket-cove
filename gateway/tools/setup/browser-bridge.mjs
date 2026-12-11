import { existsSync } from "node:fs";
import { platformEntries } from "../../contracts/platform-identities.mjs";

const entry = platformEntries.map(({ directory }) => new URL("setup.mjs", directory)).find(url => existsSync(url));
export const browserBridge = entry ? (await import(entry)).browserBridge : undefined;
