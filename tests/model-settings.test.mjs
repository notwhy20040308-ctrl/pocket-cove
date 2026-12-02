import { strict as assert } from "node:assert";
import { createServer } from "node:http";
import { once } from "node:events";
import { mkdir, mkdtemp, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { test } from "node:test";
import { createGateway } from "../gateway/create-gateway.mjs";

const antigravityId = "antigravity-model-settings-test";
const appKey = "fixture-gateway-key-model-settings";

function send(res, status, value) {
  res.writeHead(status, { "content-type": "application/json" }).end(JSON.stringify(value));
}

test("model-settings route preserves native revisions, options, and validation for Antigravity", async (t) => {
  const root = await mkdtemp(join(tmpdir(), "model-settings-test-"));
  const provider = createServer(async (req, res) => {
    if (req.url.endsWith("/GetAllCascadeTrajectories")) {
      return send(res, 200, { trajectorySummaries: { [antigravityId]: {
        status: "CASCADE_RUN_STATUS_IDLE", stepCount: 2
      } } });
    }
    if (req.url.endsWith("/GetCascadeModelConfigData")) {
      return send(res, 200, { clientModelConfigs: [{
        modelId: "neon-4-high", label: "Gemini Neon (High)", supportsImages: true, modelOrAlias: { model: "MODEL_HIGH" }
      }, { modelId: "neon-4-medium", label: "Gemini Neon (Medium)", modelOrAlias: { model: "MODEL_MEDIUM" } }] });
    }
    return send(res, 404, {});
  });
  provider.listen(0, "127.0.0.1");
  await once(provider, "listening");
  const connectionFile = join(root, "ag-owner.json");
  await writeFile(connectionFile, JSON.stringify({ httpPort: provider.address().port, csrfToken: "local-mock", lsVersion: "test" }));
  const stateDir = join(root, "gateway");
  const codexHome = join(root, "codex"), brain = join(root, "brain");
  await mkdir(codexHome);
  await mkdir(brain);
  const gateway = await createGateway({ appKey, stateDir, codexHome, codexExe: process.execPath,
    antigravityBrain: brain, antigravityUsageSnapshot: null,
    antigravityAgentApi: { connectionFile, sessions: new Set([antigravityId]) },
  });
  t.after(async () => {
    await gateway.close();
    provider.closeAllConnections();
    await new Promise((resolve) => provider.close(resolve));
    await rm(root, { recursive: true, force: true });
  });
  gateway.server.listen(0, "127.0.0.1");
  await once(gateway.server, "listening");
  const base = "http://127.0.0.1:" + gateway.server.address().port;
  const path = (id) => "/api/agents/sessions/" + encodeURIComponent(id) + "/model-settings";
  const call = (id, body) => fetch(base + path(id), body ? {
    method: "PATCH", headers: { "x-pocket-app-key": appKey, "content-type": "application/json" }, body: JSON.stringify(body)
  } : { headers: { "x-pocket-app-key": appKey } });

  const ag = await (await call("antigravity:" + antigravityId)).json();
  assert.equal(ag.controls.thinking, "profile");
  assert.equal(ag.availability, "available");
  assert.equal(ag.writable, true);
  assert.deepEqual(ag.options.map(({ id, thinking }) => ({ id, thinking })), [
    { id: "__native_default__", thinking: [] }, { id: "neon-4-high", thinking: [] }, { id: "neon-4-medium", thinking: [] }
  ]);
  assert.equal((await call("antigravity:" + antigravityId, { revision: "1", thinking: "medium" })).status, 409);
  assert.equal((await call("unknown:session")).status, 404);
});
