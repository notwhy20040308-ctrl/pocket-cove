import { aiStudioPlatform, createAiStudioPlatform } from "./index.mjs";
import { aiStudioConfig } from "./config.mjs";

export const platform = {
  declaration: aiStudioPlatform,
  readConfig: aiStudioConfig,
  create: createAiStudioPlatform,
};
