// Adapter-only evidence. Symbols survive in-process message spreads and are omitted by JSON.
export const incompleteMediaSource = Symbol("incompleteMediaSource");
export const toolMediaSlots = Symbol("toolMediaSlots");
export const nativeUserImageSlots = Symbol("nativeUserImageSlots");
// A completed native image-generation event. Only adapter-proven bytes belong here.
export const nativeGeneratedImageSlots = Symbol("nativeGeneratedImageSlots");
export const nativeMediaScope = Symbol("nativeMediaScope");
import { mobilePlatform } from "./platform-identities.mjs";

export const richMessageSource = key => {
  const match = /^([a-z][a-z0-9_-]{0,31}):[A-Za-z0-9_-]{1,128}$/.exec(key);
  return Boolean(match && mobilePlatform(match[1])?.media);
};
export const requiresNativeMediaScope = session => mobilePlatform(session.split(":", 1)[0])?.scopedMedia === true;
