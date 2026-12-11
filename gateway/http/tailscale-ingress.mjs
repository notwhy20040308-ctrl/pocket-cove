import { createServer, request } from 'node:http';
import { isIP } from 'node:net';
import { limits, parseTransportTarget, wireError } from '../contracts/transport-contract.mjs';
import { httpSink, ingressHeaders, localResponse, readPayload, relayResponse, singleRequestHeaders,
  transportFailure, writeError } from './edge-transport-io.mjs';
import { localMobileAdmission } from '../contracts/local-mobile-admission.mjs';
import { bodyBytes } from './request.mjs';
import { json, retryAfter } from './edge-response.mjs';
import { classifyMobileTransfer as legacyTransfer, gatewayPermitted, mobileRoutesRevision, requestLimit, responseHeaders } from '../contracts/mobile-routes.mjs';

const requestHeaders = [
  'accept', 'content-type', 'content-length', 'if-none-match', 'if-range',
  'last-event-id', 'prefer', 'range', 'x-pocket-app-key',
];
function selectHeaders(headers, allowed) {
  return Object.fromEntries(allowed.flatMap((name) =>
    typeof headers[name] === 'string' ? [[name, headers[name]]] : []));
}

function reply(res, status, code, message, phase) {
  return json(res, status, code, message, { hop: 'tailscale_edge', phase });
}

export function createPrivateIngress(phoneAddresses, upstreamPort = 8899, gatewayConfig = {}) {
  if (phoneAddresses.length === 0 || phoneAddresses.some((address) => !isIP(address))) {
    throw new Error('Provide the enrolled phone addresses from Tailscale status');
  }
  const phone = new Set(phoneAddresses);
  const reserve = localMobileAdmission();
  return createServer({ headersTimeout: 5000, requestTimeout: 60_000 }, async (req, res) => {
    if (req.url.startsWith('/m/')) {
      const hop='tailscale_edge';
      const fail=code=>writeError(res,wireError(code,hop,code,'not_forwarded'));
      const route=parseTransportTarget(req.method,req.url);
      if (!route) return fail('PRIVATE_ROUTE');
      const peer=req.socket.remoteAddress?.replace(/^::ffff:/,'');
      if (peer!=='::1' && !(isIP(peer)===4 && peer.startsWith('127.'))) return fail('TAILNET_PHONE_REQUIRED');
      let fields;
      try {fields=singleRequestHeaders(req,route);} catch {return fail('RELAY_BODY');}
      const address=fields['x-forwarded-for'];
      if (!phone.has(address) || !fields['tailscale-user-login']) return fail('TAILNET_PHONE_REQUIRED');
      if (!gatewayConfig.mobileTailscaleDevices && !Object.hasOwn(gatewayConfig.mobileIngressTokens ?? {}, 'tailscale')) {
        return fail('PRIVATE_ROUTE');
      }
      const device=gatewayConfig.mobileTailscaleDevices?.[address];
      if (typeof device!=='string' || !/^[\w.-]{1,128}$/.test(device)) return fail('DEVICE_AUTH_REQUIRED');
      if (!fields['x-pocket-app-key']) return fail('APP_KEY_REQUIRED');
      const release = reserve(route, req.method, req.url);
      if (!release) return fail('RELAY_BUSY');
      const abort=new AbortController();
      res.once('close',()=>abort.abort());
      let forwarded=false;
      const timedOut=()=>{
        const error=new Error('LOCAL_GATEWAY_TIMEOUT');
        writeError(res,transportFailure(error,hop,forwarded?'unknown':'not_forwarded'));
        abort.abort(error);
        if (!req.complete) req.destroy();
      };
      const timeout=setTimeout(timedOut,
        route.kind==='json'?limits.jsonDeadlineMs:route.kind==='stream'?limits.streamHeadersMs:limits.downloadIdleMs);
      let response, idle;
      try {
        const credentials={...ingressHeaders(gatewayConfig,'tailscale',device),'x-pocket-app-key':fields['x-pocket-app-key']};
        const data=await readPayload(req,route);
        forwarded=true;
        response=await localResponse(upstreamPort,route,fields,credentials,data,abort.signal);
        const sink=httpSink(res);
        if (route.kind!=='json') {
          clearTimeout(timeout);
          idle=setTimeout(timedOut,route.kind==='stream'?limits.streamIdleMs:limits.downloadIdleMs);
          const write=sink.write;
          sink.write=async bytes=>{await write(bytes);idle.refresh();};
        }
        await relayResponse(response,route,fields,hop,sink);
      } catch(error) {
        writeError(res,transportFailure(abort.signal.reason?.message==='LOCAL_GATEWAY_TIMEOUT'?abort.signal.reason:error,
          hop,forwarded?'unknown':'not_forwarded'));
      } finally {clearTimeout(timeout);clearTimeout(idle);response?.destroy();release();}
      return;
    }
    // Serve rewrites X-Forwarded-For with the authenticated peer address.
    if (!phone.has(req.headers['x-forwarded-for']) || !req.headers['tailscale-user-login']) {
      return reply(res, 403, 'TAILNET_PHONE_REQUIRED', '此设备尚未登记为手机入口', 'auth');
    }
    res.setHeader('x-pocket-mobile-routes-revision', mobileRoutesRevision);
    const target = req.url;
    if (!gatewayPermitted(req.method, target)) {
      return reply(res, 404, 'PRIVATE_ROUTE', '私网入口未开放此接口', 'route');
    }
    const headers = selectHeaders(req.headers, requestHeaders);
    if (!headers['x-pocket-app-key']) return reply(res, 401, 'APP_KEY_REQUIRED', '缺少网关访问凭据', 'auth');
    const reservation=legacyTransfer(target);
    const release = reserve(reservation, req.method, target);
    if (!release) return reply(res,429,'RELAY_BUSY','连接较多，请稍后重试','admission');
    res.once('close', release);
    let payload;
    try {
      payload = await bodyBytes(req, requestLimit(req.method, target));
    } catch (error) {
      if (error.status === 413) {
        res.setHeader('connection', 'close');
        return reply(res, 413, error.code, error.message, 'request');
      }
      res.destroy();
      return;
    }
    if (req.method === 'GET' && payload.length) return reply(res, 400, 'INVALID_BODY', '读取请求需要空正文', 'request');
    if (res.destroyed) return;
    const upstream = request({ hostname: '127.0.0.1', port: upstreamPort, method: req.method,
      path: target, headers: { ...headers, 'x-pocket-edge': 'tailscale', 'x-forwarded-proto': 'https' } }, (incoming) => {
      const headers = selectHeaders(incoming.headers, responseHeaders);
      const retry = retryAfter(incoming.headers['retry-after']);
      if (retry !== undefined) headers['retry-after'] = retry;
      res.writeHead(incoming.statusCode, headers);
      res.flushHeaders();
      incoming.on('error', () => res.destroy());
      incoming.pipe(res);
    });
    upstream.on('error', () => {
      if (res.headersSent) res.destroy();
      else reply(res, 502, 'LOCAL_GATEWAY_UNAVAILABLE', '本机网关暂不可用', 'gateway_fetch');
    });
    res.on('close', () => { if (!res.writableFinished) upstream.destroy(); });
    upstream.end(payload);
  });
}
