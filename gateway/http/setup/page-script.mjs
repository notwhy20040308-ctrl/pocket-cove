import { renderLocalizationScript } from "./script/localization.mjs";
import { runtimeScript } from "./script/runtime.mjs";
import { pairingScript, tailscaleScript } from "./script/pairing.mjs";
import { firewallStatusScript, firewallHistoryScript } from "./script/firewall.mjs";
import { statusAndSettingsScript, renderAllScript } from "./script/status-and-settings.mjs";
import { eventsScript } from "./script/events.mjs";

export function renderSetupScript() {
  // The fragments share the same browser scope and run in this order.
  return [
    "(() => {\n",
    renderLocalizationScript(),
    runtimeScript,
    pairingScript,
    firewallStatusScript,
    statusAndSettingsScript,
    firewallHistoryScript,
    tailscaleScript,
    renderAllScript,
    eventsScript,
    "})();",
  ].join("");
}
