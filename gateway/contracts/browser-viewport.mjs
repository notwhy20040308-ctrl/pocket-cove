// Mobile contract. A new gateway process starts with no browser contexts.
import { mobilePlatform } from "./platform-identities.mjs";

const route = /^\/api\/agents\/sessions\/(([a-z][a-z0-9_-]{0,31})(?::|%3[aA])[a-zA-Z0-9_-]{1,128})\/browser\/(state|frame)$/;
export const supportsBrowserViewport = key => mobilePlatform(key.split(":", 1)[0])?.browser === true;

export function browserRoute(path) {
  const match = route.exec(path);
  return match && mobilePlatform(match[2])?.browser && { sessionId: decodeURIComponent(match[1]), resource: match[3] };
}

/** @typedef {{sessionId:string, active:boolean, sourceKind:"cdp_screencast"|"extension_frame"|"artifact_snapshot"|null,
 * pageTitle:string, pageUrlRedacted:string, viewportSize:{width:number,height:number}|null, frameSeq:number,
 * updatedAt:string|null, lastAction:string|null, timeline:{action:string,at:string}[], capabilities:string[]}} BrowserViewportState */
export function inactiveViewport(sessionId) {
  return { sessionId, active: false, sourceKind: null, pageTitle: "", pageUrlRedacted: "", viewportSize: null,
    frameSeq: 0, updatedAt: null, lastAction: null, timeline: [], capabilities: [] };
}
