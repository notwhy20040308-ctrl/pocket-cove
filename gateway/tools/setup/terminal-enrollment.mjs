import { readFile, readdir } from "node:fs/promises";
import { join } from "node:path";
import { readLocalStatus } from "../device-handoff/discover.mjs";
import { knownTerminalPeers, terminalLink } from "../device-handoff/terminal-link.mjs";
import { buildMaintenanceStatus } from "./ssh-setup.mjs";
import { signedInAccount, enable } from "./windows-terminal.mjs";

const GATEWAY_UUID_RE = /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i;

function isTailscaleIp(ip) {
  if (typeof ip !== "string") return false;
  const parts = ip.trim().split(".").map(Number);
  return parts.length === 4 && parts.every((n) => Number.isInteger(n) && n >= 0 && n <= 255)
    && parts[0] === 100 && parts[1] >= 64 && parts[1] <= 127;
}

function findTailnetPeer(status, { nodeId = "", address = "" } = {}) {
  const self = status?.Self;
  if (status?.BackendState !== "Running" || !self?.ID || !self?.UserID) return null;
  const peers = Object.values(status.Peer ?? {}).filter((peer) => (
    peer?.ID
    && peer.ID !== self.ID
    && peer.UserID === self.UserID
    && ["windows", "linux", "macos", "darwin"].includes(peer.OS?.toLowerCase())
    && !peer.ShareeNode
    && !peer.Tags?.length
  ));
  if (nodeId) {
    const byNode = peers.find((peer) => peer.ID === nodeId);
    if (byNode) return byNode;
  }
  if (address) {
    return peers.find((peer) => Array.isArray(peer.TailscaleIPs) && peer.TailscaleIPs.includes(address)) ?? null;
  }
  return null;
}

function observePeerNetwork(tailnetPeer, discoveredAddress, observedAt) {
  if (tailnetPeer) {
    const ip = tailnetPeer.TailscaleIPs?.find(isTailscaleIp) ?? discoveredAddress ?? null;
    if (tailnetPeer.Online === true) {
      const hasDirect = typeof tailnetPeer.CurAddr === "string" && tailnetPeer.CurAddr.trim().length > 0;
      const hasRelay = typeof tailnetPeer.Relay === "string" && tailnetPeer.Relay.trim().length > 0;
      const route = hasDirect ? "direct" : hasRelay ? "relay" : "direct";
      const rtt = typeof tailnetPeer.rttMs === "number" ? tailnetPeer.rttMs : tailnetPeer.RTTMs;
      return { state: "reachable", route, rttMs: rtt, address: ip, observedAt };
    }
    if (tailnetPeer.Online === false) {
      return { state: "offline", route: "unknown", rttMs: null, address: ip, observedAt };
    }
  }
  if (discoveredAddress) {
    return { state: "reachable", route: "direct", rttMs: null, address: discoveredAddress, observedAt };
  }
  return { state: "unknown", route: "unknown", rttMs: null, address: null, observedAt };
}

async function readSavedRequests(stateDir) {
  if (!stateDir) return new Map();
  const root = join(stateDir, "terminal-peers");
  const dirs = await readdir(root).catch((error) => (error?.code === "ENOENT" ? [] : []));
  const map = new Map();
  await Promise.all(dirs.filter((id) => GATEWAY_UUID_RE.test(id)).map(async (id) => {
    try {
      const raw = JSON.parse(await readFile(join(root, id, "request.json"), "utf8"));
      if (raw && typeof raw === "object") map.set(id.toLowerCase(), raw);
    } catch { /* ignore unreadable/missing request */ }
  }));
  return map;
}

export function enrollment(config, {
  link = terminalLink(config),
  user = signedInAccount,
  install = enable,
  readStatus = readLocalStatus,
  probeGateway,
  probeSsh,
} = {}) {
  return {
    async peers(discover) {
      const [direct, incoming] = await Promise.all([
        Promise.resolve().then(() => discover?.()).catch(() => []),
        link.incoming().catch(() => []),
      ]);
      return knownTerminalPeers(direct ?? [], incoming);
    },
    async pending() {
      const [rows,outgoing] = await Promise.all([link.incoming(),link.outgoing()]);
      if (!rows.length) return {requests:[],outgoing};
      const account = await user();
      if (!account) return {requests:[],outgoing};
      return {...account,outgoing,requests:rows.map(({gatewayId,name,ip,fingerprint,accepted}) =>
        ({gatewayId,name,ip,fingerprint,accepted}))};
    },
    async request(gatewayId) {
      if (typeof gatewayId !== "string" || !gatewayId) return {ok:false,code:"DEVICE_NOT_FOUND"};
      try {
        const offer = await link.offer(gatewayId);
        if (offer.status === "confirmed") {
          await link.connection(offer.gatewayId);
          return {ok:true,status:"configured"};
        }
        return {ok:true,status:offer.status};
      } catch (error) {
        return {ok:false,code:error.code === "ENOENT" ? "SSH_CLIENT_REQUIRED" : "REQUEST_FAILED"};
      }
    },
    async confirm(input) {
      const actor = await user();
      if (!actor || actor.account!==input?.account) return {ok:false,code:"ACCOUNT_CHANGED"};
      if (actor.administrator && input.administrator!==true) return {ok:false,code:"ADMIN_CONFIRMATION_REQUIRED"};
      return link.approve({...input,administrator:actor.administrator},install);
    },
    async maintenanceStatus({
      discover,
      readStatus: statusReader = readStatus,
      probeGateway: gatewayProber = probeGateway,
      probeSsh: sshProber = probeSsh,
      now = () => new Date().toISOString(),
    } = {}) {
      const observedAt = now();
      let discoverCompleted = false;
      const [direct, incoming, outgoing, tailnetStatus, savedRequests] = await Promise.all([
        Promise.resolve().then(async () => {
          if (typeof discover !== "function") return [];
          const rows = await discover();
          discoverCompleted = true;
          return Array.isArray(rows) ? rows : [];
        }).catch(() => []),
        link.incoming().catch(() => []),
        link.outgoing().catch(() => []),
        Promise.resolve().then(() => statusReader?.()).catch(() => null),
        readSavedRequests(config?.stateDir),
      ]);

      const peersById = new Map();
      const upsert = (id, patch) => {
        if (typeof id !== "string" || !GATEWAY_UUID_RE.test(id)) return;
        const key = id.toLowerCase();
        const prev = peersById.get(key) ?? { gatewayId: key };
        peersById.set(key, { ...prev, ...patch, gatewayId: key });
      };

      for (const peer of direct) {
        upsert(peer?.gatewayId, {
          name: peer.name || undefined,
          discovered: peer,
          address: peer.address || undefined,
        });
      }
      for (const row of incoming) {
        upsert(row?.gatewayId, {
          name: peersById.get(row?.gatewayId?.toLowerCase())?.name || row.name || undefined,
          incoming: row,
          nodeId: row.node || undefined,
          address: peersById.get(row?.gatewayId?.toLowerCase())?.address || row.ip || undefined,
        });
      }
      for (const row of outgoing) {
        const key = row?.gatewayId?.toLowerCase();
        const saved = key ? savedRequests.get(key) : null;
        upsert(row?.gatewayId, {
          outgoing: row,
          nodeId: saved?.node || peersById.get(key)?.nodeId || undefined,
        });
      }

      const items = await Promise.all([...peersById.values()].map(async (entry) => {
        const tailnetPeer = findTailnetPeer(tailnetStatus, {
          nodeId: entry.nodeId ?? "",
          address: entry.address ?? "",
        });
        const name = entry.name || tailnetPeer?.HostName || entry.gatewayId.slice(0, 8);
        const network = observePeerNetwork(tailnetPeer, entry.discovered?.address ?? entry.address ?? null, observedAt);
        const targetAddress = network.address ?? entry.discovered?.address ?? entry.address ?? null;

        let gateway;
        if (typeof gatewayProber === "function") {
          const probed = await Promise.resolve()
            .then(() => gatewayProber({ gatewayId: entry.gatewayId, address: targetAddress, discovered: entry.discovered ?? null }))
            .catch(() => null);
          gateway = {
            state: probed?.state ?? "unknown",
            version: probed?.version ?? null,
            gatewayId: probed?.gatewayId ?? entry.gatewayId,
            observedAt: probed?.observedAt ?? observedAt,
          };
        } else if (entry.discovered) {
          gateway = {
            state: "online",
            version: entry.discovered.version ?? null,
            gatewayId: entry.gatewayId,
            observedAt,
          };
        } else if (discoverCompleted) {
          gateway = {
            state: "offline",
            version: null,
            gatewayId: entry.gatewayId,
            observedAt,
          };
        } else {
          gateway = {
            state: "unknown",
            version: null,
            gatewayId: entry.gatewayId,
            observedAt,
          };
        }

        const outgoingStatus = entry.outgoing?.status ?? null;
        const authorized = outgoingStatus === "configured" ? true : outgoingStatus === "requested" ? false : false;
        let ssh;
        if (typeof sshProber === "function") {
          const probed = await Promise.resolve()
            .then(() => sshProber({
              gatewayId: entry.gatewayId,
              address: targetAddress,
              authorized,
              outgoingStatus,
            }))
            .catch(() => null);
          ssh = {
            state: probed?.state ?? (authorized ? "granted" : outgoingStatus === "requested" ? "pending" : "unknown"),
            authorized: typeof probed?.authorized === "boolean" ? probed.authorized : authorized,
            observedAt: probed?.observedAt ?? observedAt,
          };
        } else if (outgoingStatus === "configured") {
          ssh = { state: "granted", authorized: true, observedAt };
        } else if (outgoingStatus === "requested") {
          ssh = { state: "pending", authorized: false, observedAt };
        } else {
          ssh = { state: "unavailable", authorized: false, observedAt };
        }

        return {
          name,
          gatewayId: entry.gatewayId,
          ...buildMaintenanceStatus({ network, gateway, ssh, observedAt }),
        };
      }));

      return { observedAt, peers: items };
    },
  };
}
