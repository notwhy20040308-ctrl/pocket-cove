import { clientLogsMaxBytes, clientLogsPath, mobileWireRoutes, requestLimit, resolveMobileOperation } from "../contracts/mobile-routes.mjs";
import { gatewayCapability, requestHeaders, resolveMobileTarget, transportVersion, trustedIngress, wireError, wireHeaders } from "../contracts/transport-contract.mjs";
import { localMobileAdmission } from "../contracts/local-mobile-admission.mjs";
import { boundedProxyRequest } from "./request.mjs";
import { requestAuth } from "./runtime-routes.mjs";
import { json } from "./json-response.mjs";

// Only the gateway classifies business resources. Edges dispatch by physical class.
export const registeredMobileOperation = resolveMobileOperation;

export function mobileTransport(config, gatewayId) {
  const reserve = localMobileAdmission();
  function reject(res, failure) {
    for (const [name,value] of Object.entries(failure.headers)) res.setHeader(name,value);
    json(res, failure.status, failure.body);
  }
  return async function accept(req, res) {
    const fail = code => reject(res, wireError(code,"gateway",code,"not_forwarded"));
    if (!requestAuth(req.headers, config, false)) return fail("APP_KEY_REQUIRED");
    const edge = req.headers[wireHeaders.ingress];
    if (edge !== undefined || req.headers[wireHeaders.ingressToken] !== undefined || req.headers[wireHeaders.device] !== undefined) {
      if (!trustedIngress({remoteAddress:req.socket.remoteAddress, entry:edge, deviceId:req.headers[wireHeaders.device],
        suppliedToken:req.headers[wireHeaders.ingressToken], expectedToken:config.mobileIngressTokens?.[edge]}))
        return fail("INGRESS_AUTH_REQUIRED");
    }
    const raw = req.url;
    const found = resolveMobileTarget(req.method, raw, (method,resource,query) =>
      registeredMobileOperation(method,resource,query,raw.endsWith("?")));
    if (found.status) return reject(res,found);
    if (req.method === "GET" && (req.headers["transfer-encoding"] || Number(req.headers["content-length"] ?? 0) !== 0))
      return fail("RELAY_BODY");
    const route = found.route;
    let fields;
    try { fields = requestHeaders(req.method, route, req.headers); } catch { return fail("RELAY_BODY"); }
    const release = reserve(route, req.method, raw);
    if (!release) return fail("RELAY_BUSY");
    res.once("close", release);
    res.setHeader(wireHeaders.version,transportVersion);
    if (found.probe) {
      const state = gatewayCapability({entry:edge ?? "lan", origin:"http://127.0.0.1", gatewayId});
      res.setHeader("cache-control","no-store");
      json(res,200,{ ...state, routes: mobileWireRoutes });
      return;
    }
    const target = found.registered.target;
    const limit = !edge && target === clientLogsPath ? clientLogsMaxBytes : requestLimit(req.method, target);
    let incoming;
    try { incoming = req.method === "GET" ? req : await boundedProxyRequest(req, limit); }
    catch (error) {
      if (error.code === "BODY_TOO_LARGE") return fail("BODY_TOO_LARGE");
      throw error;
    }
    // Transport authentication is complete. Only pass business headers and body framing onward.
    incoming.headers = { ...fields, ...(edge && { [wireHeaders.ingress]:edge }), ...Object.fromEntries(["content-length","transfer-encoding"]
      .filter(k=>req.headers[k]!==undefined).map(k=>[k,req.headers[k]])) };
    incoming.url = target;
    return incoming;
  };
}
