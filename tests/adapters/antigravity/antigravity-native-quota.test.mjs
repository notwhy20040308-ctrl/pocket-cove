import test from "node:test";
import assert from "node:assert/strict";
import { createServer } from "node:http";
import { mkdtemp, mkdir, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { antigravityAccount } from "../../../gateway/adapters/antigravity/account.mjs";
import { createAntigravityPlatform } from "../../../gateway/adapters/antigravity/index.mjs";

async function startMockLs(handler) {
  const server = createServer(async (req, res) => {
    const chunks = [];
    for await (const chunk of req) chunks.push(chunk);
    const body = chunks.length ? JSON.parse(Buffer.concat(chunks).toString("utf8")) : {};
    const method = req.url.split("/").pop();
    const reply = await handler(method, body, req.headers);
    const status = reply?.status ?? 200;
    res.writeHead(status, { "Content-Type": "application/json" });
    res.end(JSON.stringify(reply?.body ?? reply ?? {}));
  });
  await new Promise((resolve) => server.listen(0, "127.0.0.1", resolve));
  const { port } = server.address();
  return {
    port,
    close: () => new Promise((resolve) => server.close(() => resolve())),
  };
}

test("ISS-380: createAntigravityPlatform reads live 5h + 7d quota directly from native LS without usage-monitor", async (t) => {
  const root = await mkdtemp(join(tmpdir(), "ag-native-quota-"));
  const brain = join(root, "brain");
  const daemon = join(root, "daemon");
  await mkdir(brain, { recursive: true });
  await mkdir(daemon, { recursive: true });

  const seenRequests = [];
  const ls = await startMockLs((method, body, headers) => {
    seenRequests.push({ method, body, csrf: headers["x-codeium-csrf-token"] });
    if (method === "GetWorkspaceInfos") return { homeDirPath: root, workspaceInfos: [] };
    if (method === "RetrieveUserQuotaSummary") {
      return {
        response: {
          groups: [
            {
              displayName: "Gemini Models",
              description: "Models within this group: Gemini 4 Neon, Gemini 4 Carbon",
              buckets: [
                {
                  bucketId: "gemini-weekly",
                  displayName: "Weekly Limit Remaining",
                  window: "weekly",
                  remainingFraction: 0.504,
                  resetTime: "2026-12-13T03:49:35Z",
                },
                {
                  bucketId: "gemini-5h",
                  displayName: "Five Hour Limit Remaining",
                  window: "5h",
                  remainingFraction: 0.979,
                  resetTime: "2026-12-08T20:19:13Z",
                },
              ],
            },
            {
              displayName: "Claude and GPT models",
              description: "Separate from Gemini",
              buckets: [
                { bucketId: "3p-weekly", window: "weekly", remainingFraction: 1 },
                { bucketId: "3p-5h", window: "5h", remainingFraction: 1 },
              ],
            },
          ],
        },
      };
    }
    if (method === "GetUserStatus") {
      return {
        userStatus: {
          userTier: { name: "Google AI Ultra" },
          planStatus: { planInfo: { planName: "Pro" } },
        },
      };
    }
    return {};
  });
  t.after(async () => {
    await ls.close();
    await rm(root, { recursive: true, force: true });
  });

  await writeFile(
    join(daemon, `hub_${ls.port}.json`),
    JSON.stringify({ pid: process.pid, httpPort: ls.port, csrfToken: "test-csrf", lsVersion: "1.99.0" })
  );

  const platform = createAntigravityPlatform(
    {
      antigravityBrain: brain,
      stateDir: root,
      antigravityAgentApi: { daemonDirectory: daemon, sessions: new Set() },
    },
    {}
  );
  t.after(() => platform.close?.());

  assert.ok(platform.account, "account reader should be enabled by default");
  const view = await platform.account.read();

  assert.equal(view.source, "antigravity-ls");
  assert.equal(view.status, "available");
  assert.equal(view.loginState, "signed_in");
  assert.equal(view.plan.type, "Google AI Ultra");
  assert.equal(view.quotaPools.length, 2);

  assert.equal(view.quotaPools[0].id, "Gemini");
  assert.deepEqual(
    view.quotaPools[0].windows.map((w) => [w.durationSeconds, w.usedPercent]),
    [[18000, 2.1], [604800, 49.6]]
  );
  assert.equal(view.quotaPools[1].id, "Claude & GPT");
  assert.deepEqual(
    view.quotaPools[1].windows.map((w) => [w.durationSeconds, w.usedPercent]),
    [[18000, 0], [604800, 0]]
  );

  const summaryCall = seenRequests.find((r) => r.method === "RetrieveUserQuotaSummary");
  assert.ok(summaryCall, "must invoke RetrieveUserQuotaSummary on LS");
  assert.deepEqual(summaryCall.body, { forceRefresh: true });
  assert.equal(summaryCall.csrf, "test-csrf");
});

test("ISS-380: proto3 omitted remainingFraction with future resetTime maps to 100% used, and GetUserStatus acts as 5h fallback", async () => {
  const nowMs = Date.parse("2026-12-08T16:00:00Z");
  let summaryMode = "exhausted";
  const quotaClient = {
    async endpoints() {
      return [{ httpPort: 61049, csrfToken: "tok", registeredAt: nowMs }];
    },
    async nativeRequest(_conn, method) {
      if (method === "RetrieveUserQuotaSummary") {
        if (summaryMode === "fail") throw Object.assign(new Error("404"), { status: 404 });
        return {
          response: {
            groups: [
              {
                displayName: "Gemini Models",
                buckets: [
                  { bucketId: "gemini-5h", window: "5h", resetTime: "2026-12-08T18:00:00Z" },
                ],
              },
            ],
          },
        };
      }
      if (method === "GetUserStatus") {
        return {
          userStatus: {
            planStatus: { planInfo: { planName: "Pro" } },
            cascadeModelConfigData: {
              clientModelConfigs: [
                {
                  label: "Gemini 4 Neon",
                  modelOrAlias: { model: "MODEL_GEMINI_4_NEON" },
                  quotaInfo: { remainingFraction: 0.75, resetTime: "2026-12-08T20:00:00Z" },
                },
                {
                  label: "Claude Opus 5.5",
                  modelOrAlias: { model: "MODEL_CLAUDE_OPUS" },
                  quotaInfo: { remainingFraction: 1, resetTime: "2026-12-08T20:30:00Z" },
                },
              ],
            },
          },
        };
      }
      return {};
    },
  };

  const exhaustedReader = antigravityAccount({ quotaClient, clock: () => nowMs });
  const exhausted = await exhaustedReader.read();
  assert.equal(exhausted.status, "available");
  assert.equal(exhausted.quotaPools[0].windows[0].usedPercent, 100);

  summaryMode = "fail";
  const fallbackReader = antigravityAccount({ quotaClient, clock: () => nowMs });
  const fallback = await fallbackReader.read();
  assert.equal(fallback.status, "available");
  assert.equal(fallback.plan.type, "Pro");
  assert.deepEqual(
    fallback.quotaPools.map((p) => [p.id, p.windows[0].durationSeconds, p.windows[0].usedPercent]),
    [["Gemini", 18000, 25], ["Claude & GPT", 18000, 0]]
  );
});

test("ISS-380: caches fresh readings, coalesces concurrent reads, degrades to last live stale without reading usage-monitor", async () => {
  let nowMs = Date.parse("2026-12-08T16:00:00Z");
  let online = true;
  let rpcCalls = 0;

  const quotaClient = {
    async endpoints() {
      return online ? [{ httpPort: 61049, csrfToken: "tok", registeredAt: nowMs }] : [];
    },
    async nativeRequest(_conn, method) {
      if (method === "RetrieveUserQuotaSummary") {
        rpcCalls += 1;
        await new Promise((r) => setTimeout(r, 15));
        return {
          response: {
            groups: [
              {
                displayName: "Gemini Models",
                buckets: [{ bucketId: "gemini-5h", window: "5h", remainingFraction: 0.9 }],
              },
            ],
          },
        };
      }
      return { userStatus: { userTier: { name: "Google AI Ultra" } } };
    },
  };

  const reader = antigravityAccount({ quotaClient, clock: () => nowMs, freshTtlMs: 30_000, failCooldownMs: 5_000 });

  // Concurrent reads share a single RPC call
  const [a, b] = await Promise.all([reader.read(), reader.read()]);
  assert.equal(rpcCalls, 1);
  assert.equal(a.status, "available");
  assert.equal(b.status, "available");

  // Cached within TTL
  nowMs += 10_000;
  const cached = await reader.read();
  assert.equal(rpcCalls, 1);
  assert.equal(cached.status, "available");

  // After TTL expires and LS goes offline, degrades cleanly to stale last-live reading
  nowMs += 25_000;
  online = false;
  const degraded = await reader.read();
  assert.equal(degraded.status, "stale");
  assert.equal(degraded.source, "antigravity-ls");
  assert.equal(degraded.observedAt, a.observedAt);

  // Fresh reader with LS offline and NO explicit snapshotFile reports unavailable (never reads usage-monitor)
  const coldOffline = antigravityAccount({ quotaClient, clock: () => nowMs });
  const unavailable = await coldOffline.read();
  assert.equal(unavailable.status, "unavailable");
  assert.equal(unavailable.source, "antigravity-ls");
});

test("P-67S: forceRefresh timeout falls back to cached LS summary first and preserves 7d weekly across GetUserStatus fallback", async () => {
  let nowMs = Date.parse("2026-12-25T15:00:00Z");
  let mode = "live";
  const summaryCalls = [];

  const quotaClient = {
    async endpoints() {
      return [{ httpPort: 61049, csrfToken: "tok", registeredAt: nowMs }];
    },
    async nativeRequest(_conn, method, body) {
      if (method === "RetrieveUserQuotaSummary") {
        summaryCalls.push(body?.forceRefresh);
        if (mode === "cached_only" && body?.forceRefresh === true) {
          throw new Error("timeout");
        }
        if (mode === "summary_down") {
          throw new Error("timeout");
        }
        return {
          response: {
            groups: [
              {
                displayName: "Gemini Models",
                buckets: [
                  { bucketId: "gemini-5h", window: "5h", remainingFraction: 0.88, resetTime: "2026-12-25T16:20:00Z" },
                  { bucketId: "gemini-weekly", window: "weekly", remainingFraction: 0.692, resetTime: "2026-12-27T04:00:00Z" },
                ],
              },
            ],
          },
        };
      }
      if (method === "GetUserStatus") {
        return {
          userStatus: {
            userTier: { name: "Google AI Ultra" },
            cascadeModelConfigData: {
              clientModelConfigs: [
                {
                  label: "Gemini 4 Neon",
                  modelOrAlias: { model: "MODEL_GEMINI_4_NEON" },
                  quotaInfo: { remainingFraction: 0.85, resetTime: "2026-12-25T16:20:00Z" },
                },
              ],
            },
          },
        };
      }
      return {};
    },
  };

  const reader = antigravityAccount({ quotaClient, clock: () => nowMs, freshTtlMs: 30_000, degradedTtlMs: 8_000 });

  // 1) Healthy live summary captures 5h + 7d
  const first = await reader.read();
  assert.deepEqual(first.quotaPools[0].windows.map((w) => w.durationSeconds), [18000, 604800]);

  // 2) forceRefresh=true times out -> tries forceRefresh=false cached summary and keeps both 5h + 7d
  nowMs += 31_000;
  mode = "cached_only";
  const second = await reader.read();
  assert.deepEqual(second.quotaPools[0].windows.map((w) => w.durationSeconds), [18000, 604800]);
  assert.equal(summaryCalls[summaryCalls.length - 2], true);
  assert.equal(summaryCalls[summaryCalls.length - 1], false);

  // 3) Both summary calls fail -> GetUserStatus provides fresh 5h while preserving non-expired 7d from lastLive
  nowMs += 31_000;
  mode = "summary_down";
  const third = await reader.read();
  assert.deepEqual(
    third.quotaPools[0].windows.map((w) => [w.durationSeconds, w.usedPercent]),
    [[18000, 15], [604800, 30.8]]
  );
});
