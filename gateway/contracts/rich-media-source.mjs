// Adapter-only evidence. Symbols survive in-process message spreads and are omitted by JSON.
export const incompleteMediaSource = Symbol("incompleteMediaSource");
export const toolMediaSlots = Symbol("toolMediaSlots");
export const nativeUserImageSlots = Symbol("nativeUserImageSlots");
// A completed native image-generation event. Only adapter-proven bytes belong here.
export const nativeGeneratedImageSlots = Symbol("nativeGeneratedImageSlots");
export const nativeMediaScope = Symbol("nativeMediaScope");
export const richMessageSource = key => /^(?:codex|antigravity):[A-Za-z0-9_-]{1,128}$/.test(key);
export const requiresNativeMediaScope = () => false;
