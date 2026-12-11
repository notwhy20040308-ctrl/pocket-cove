import { antigravityPlatform, createAntigravityPlatform } from "./index.mjs";
import { antigravityConfig } from "./config.mjs";

export const platform = {
  declaration: antigravityPlatform,
  readConfig: antigravityConfig,
  create: createAntigravityPlatform,
};
