import { codexPlatform, createCodexPlatform } from "./index.mjs";
import { codexConfig } from "./config.mjs";

export const platform = {
  declaration: codexPlatform,
  readConfig: codexConfig,
  create: createCodexPlatform,
};
