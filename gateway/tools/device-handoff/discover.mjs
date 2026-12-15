import { execFile } from "node:child_process";
import { promisify } from "node:util";
import { isIPv4 } from "node:net";
import { gatewayIdHeader, healthPath } from "../../contracts/mobile-routes.mjs";
import { detectTailscaleEnvironment, tailscaleCommand } from "../setup/tailscale-env.mjs";

const exec = promisify(execFile);
const gatewayUuid = /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i;
const tailAddress = ip => isIPv4(ip) && ip.startsWith("100.") && +ip.split(".")[1] >= 64 && +ip.split(".")[1] <= 127;

export async function readLocalStatus() {
  if (!detectTailscaleEnvironment().connected) return null;
  const file = tailscaleCommand();
  if (!file) return null;
  const { stdout } = await exec(file, ["status", "--json"], {
    windowsHide: true, timeout: 3000, maxBuffer: 4 * 1024 * 1024,
  });
  return JSON.parse(stdout);
}

// Addresses come exclusively from the local Tailscale client. Never send an app key.
// A matching gateway is only a discovery candidate, not an authorized destination.
async function identify(ip, request) {
  const response = await request("http://" + ip + ":8899" + healthPath + "?readonly=1", {
    redirect: "error", credentials: "omit", signal: AbortSignal.timeout(4500),
  });
  try {
    const id = response.headers.get(gatewayIdHeader)?.toLowerCase();
    if (!gatewayUuid.test(id)) return;
    if (response.status === 401) return id;
    if (response.status === 200) {
      const body = await response.json();
      if (body.ok && body.gatewayId?.toLowerCase() === id && body.app === "agent-pocket-gateway") return id;
    }
  } finally {
    await response.body?.cancel().catch(() => {});
  }
}

export function personalPeers(data) {
  const self = data?.Self;
  if (data?.BackendState !== "Running" || !self?.UserID || !self.ID) return [];
  const targets = new Map();
  for (const peer of Object.values(data.Peer ?? {})) {
    if (!peer?.ID || peer.ID === self.ID || !peer.Online || peer.UserID !== self.UserID ||
        !["windows","linux","macos","darwin"].includes(peer.OS?.toLowerCase()) || peer.ShareeNode || peer.Tags?.length) continue;
    const ip = peer.TailscaleIPs?.find(tailAddress);
    if (!ip || self.TailscaleIPs?.includes(ip)) continue;
    targets.set(ip, {ip, name:peer.HostName || "PC", node:peer.ID});
  }
  return [...targets.values()];
}

export async function discoverGateways({ readStatus = readLocalStatus, request = fetch, onPeer } = {}) {
  const targets = personalPeers(await readStatus());
  const found = await Promise.all(targets.map(async ({ip, name}) => {
    const gatewayId = await identify(ip, request).catch(error => {
      if (error.name === "TimeoutError" || error.cause?.code === "ECONNRESET") {
        return identify(ip, request).catch(() => undefined);
      }
    });
    if (!gatewayId) return;
    const peer={ name, gatewayId, address: ip };
    onPeer?.(peer);
    return peer;
  }));
  return found.filter(Boolean);
}

// Startup and the local setup page share the same short observation. No background timer.
export function discoveryReader(scan = discoverGateways, now = Date.now) {
  let pending, snapshot, at;
  // A device check may join a directory refresh before or after its own
  // gateway responds. Keep partial results only for this scan.
  const arrivals = new Map();
  function arrival(id) {
    if (!arrivals.has(id)) arrivals.set(id,Promise.withResolvers());
    return arrivals.get(id);
  }
  function read() {
    if (pending) return pending;
    if (snapshot && now() - at < 5000) return Promise.resolve(snapshot);
    const onPeer = peer => arrival(peer.gatewayId).resolve(peer);
    pending = Promise.resolve().then(() => scan({onPeer})).then(peers => {
      snapshot = peers;
      at = now();
      return peers;
    }).finally(() => { pending = undefined; arrivals.clear(); });
    return pending;
  }
  read.findGateway = id => {
    const complete = read().then(peers => peers.find(peer => peer.gatewayId===id));
    return pending ? Promise.race([arrival(id).promise, complete]) : complete;
  };
  return read;
}

export const discoveredPeers = discoveryReader();
