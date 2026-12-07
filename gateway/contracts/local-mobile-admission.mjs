import { healthPath } from "./mobile-routes.mjs";
import { canAdmit, capabilityTarget } from "./transport-contract.mjs";

const probeLimit = 2;
const mobileHealthPath = "/m/v1/json/health";

export function localMobileAdmission() {
  const business = new Set();
  const capabilities = new Set();
  const health = new Set();
  return (route, method, target) => {
    const path = target.split("?", 1)[0];
    let active = business;
    if (method === "GET") {
      if (target === capabilityTarget) active = capabilities;
      else if (path === healthPath || path === mobileHealthPath) active = health;
    }
    if (active === business ? !canAdmit(route, [...business]) : active.size >= probeLimit) return;
    active.add(route);
    return () => { active.delete(route); };
  };
}
