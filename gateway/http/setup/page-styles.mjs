import { themeAndLayoutCss } from "./styles/theme-and-layout.mjs";
import { chromeAndControlsCss, settingsAndMenuCss } from "./styles/chrome-and-settings.mjs";
import { pairingCss } from "./styles/pairing.mjs";
import { networkStatusCss, firewallHistoryCss } from "./styles/network-status.mjs";

export const SETUP_PAGE_CSS = [
  themeAndLayoutCss,
  chromeAndControlsCss,
  pairingCss,
  networkStatusCss,
  settingsAndMenuCss,
  firewallHistoryCss,
].join("");
