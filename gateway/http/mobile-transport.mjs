import { apkPath, attachmentDownload, clientLogsMaxBytes, clientLogsPath, deltaPath, gatewayPermitted, mediaDownload, requestLimit, streamPath } from "../contracts/mobile-routes.mjs";
import { requestHeaders, resolveMobileTarget, transportVersion, wireError, wireHeaders } from "../contracts/transport-contract.mjs";
import { localMobileAdmission } from "../contracts/local-mobile-admission.mjs";
import { boundedProxyRequest } from "./request.mjs";
import { requestAuth } from "./runtime-routes.mjs";
import { json } from "./json-response.mjs";

export function registeredMobileOperation(method, resource, query, trailingQuery = false) {
  const path = "/api/" + resource;
  const target = path + (query || trailingQuery ? "?" + query : "");
  if (!gatewayPermitted(method, target)) return;
  if (streamPath.test(path)) return { kind:"stream", target };
  let profile;
  if (apkPath.test(target) || deltaPath.test(target)) profile = "package";
  else if (attachmentDownload(target)) profile = "attachment";
  else {
    const variant = mediaDownload(target)?.variant;
    if (variant) profile = ({ thumb:"thumb", poster:"thumb", full:"inline", clip:"artifact", lossless:"artifact" })[variant];
  }
  return profile ? { kind:"download", profile, target } : { kind:"json", target };
}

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
      const state = {version:transportVersion, gatewayId, entry:"lan", hops:["gateway"]};
      res.setHeader("cache-control","no-store");
      json(res,200,state);
      return;
    }
    const target = found.registered.target;
    const limit = target === clientLogsPath ? clientLogsMaxBytes : requestLimit(req.method, target);
    let incoming;
    try { incoming = req.method === "GET" ? req : await boundedProxyRequest(req, limit); }
    catch (error) {
      if (error.code === "BODY_TOO_LARGE") return fail("BODY_TOO_LARGE");
      throw error;
    }
    // Transport authentication is complete. Only pass business headers and body framing onward.
    incoming.headers = { ...fields, ...Object.fromEntries(["content-length","transfer-encoding"]
      .filter(k=>req.headers[k]!==undefined).map(k=>[k,req.headers[k]])) };
    incoming.url = target;
    return incoming;
  };
}
