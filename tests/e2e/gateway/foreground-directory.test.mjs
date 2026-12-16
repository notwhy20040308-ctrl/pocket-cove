import { strict as assert } from "node:assert";
import { test } from "node:test";
import { createPlatforms, platformDirectory } from "../../../gateway/adapters/index.mjs";
import { createHttpGateway } from "../../../gateway/http/server.mjs";
import { fixture, id, agId, path } from "./fixture.mjs";

const directory = "/api/workbench/directory";

async function directoryFixture(t, list) {
  const f = await fixture(t, {}, config => createHttpGateway(config, {
    directory: platformDirectory,
    assemble(config, context) {
      const registry = createPlatforms(config, context);
      const { session } = registry.get("antigravity");
      const scan = session.list.bind(session);
      session.list = (...args) => list(() => scan(...args));
      return registry;
    },
  }));
  return async (query = "", route = directory) => {
    const response = await f.fetcher(route + query, { signal: AbortSignal.timeout(5000) });
    assert.equal(response.status, 200);
    return response.json();
  };
}

test("aggregate first page returns available platforms and retries the hung snapshot", async t => {
  const entered = Promise.withResolvers();
  const hung = Promise.withResolvers();
  let calls = 0;
  const list = await directoryFixture(t, scan => {
    if (++calls !== 1) return scan();
    entered.resolve();
    return hung.promise;
  });
  const first = list("?limit=1");
  await entered.promise;
  const joined = list("?limit=1", "/api/agents/sessions");
  const codex = await list("?agent=codex&limit=1");
  assert.equal(codex.sessions[0].agent, "codex");
  assert.equal(codex.missingPlatforms, undefined);
  for (const page of await Promise.all([first, joined])) {
    assert.equal(page.sessions.length, 1);
    assert.equal(page.partial, true);
    assert.deepEqual(page.missingPlatforms, ["antigravity"]);
    assert.equal(page.hasMore, false);
    assert.equal(page.nextOffset, undefined);
  }
  assert.equal(calls, 1);
  const recovered = await list();
  assert.ok(recovered.sessions.some(row => row.agent === "antigravity"));
  assert.equal(recovered.missingPlatforms, undefined);
  hung.resolve([]);
  assert.ok((await list("?agent=antigravity")).sessions.some(row => row.agent === "antigravity"));
  const cached = await list("?limit=1");
  assert.equal(cached.hasMore, true);
  const next = await list("?limit=1&offset=1");
  assert.equal(next.offset, 1);
  assert.notEqual(next.sessions[0].id, cached.sessions[0].id);
});

test("aggregate first page reports an adapter rejection as missing", async t => {
  const list = await directoryFixture(t, () => Promise.reject(new Error("fixture platform unavailable")));
  const page = await list("?limit=1");
  assert.equal(page.partial, true);
  assert.deepEqual(page.missingPlatforms, ["antigravity"]);
  assert.equal(page.hasMore, false);
  assert.equal(page.sessions.length, 1);
});

test("a failed platform is explicit on filtered and paged aggregate reads", async t => {
  const list = await directoryFixture(t, () => Promise.reject(new Error("fixture platform unavailable")));
  for (const query of ["?includeExec=true&limit=1", "?offset=1", "?q=Codex&scope=directory", "?q=Codex"]) {
    const page = await list(query);
    if (query !== "?offset=1") assert.ok(page.sessions.length);
    assert.deepEqual(page.missingPlatforms, ["antigravity"], query);
    assert.equal(page.hasMore, false);
    assert.equal(page.nextOffset, undefined);
  }
});

test("history stays readable while native queue support is unknown and recovers on refresh", async t => {
  const probe = Promise.withResolvers();
  const f = await fixture(t, {}, config => createHttpGateway(config, {
    directory: platformDirectory,
    assemble(config, context) {
      const registry = createPlatforms(config, context);
      const ag = registry.get("antigravity");
      const origDescribe = ag.session.describe.bind(ag.session);
      const origPage = ag.session.page.bind(ag.session);
      const withRunningQueue = s => ({ ...s, status: "running", writable: true, deliveryModes: ["queue"], acceptsRunningQueue: undefined });
      ag.session.describe = async (...args) => withRunningQueue(await origDescribe(...args));
      ag.session.page = async (...args) => {
        const res = await origPage(...args);
        return { ...res, session: withRunningQueue(res.session) };
      };
      ag.session.acceptsRunningQueue = () => probe.promise;
      return registry;
    },
  }));
  const agKey = "antigravity:" + agId;
  const read = async (key, query, route = path(key)) => {
    const response = await f.fetcher(route + query, { signal: AbortSignal.timeout(2000) });
    assert.equal(response.status, 200);
    const page = await response.json();
    assert.equal(page.session.id, key);
    return page;
  };
  try {
    const [head, other] = await Promise.all([read(agKey, "?limit=1"), read("codex:" + id, "?limit=1")]);
    assert.equal(other.messages[0].id, "m26");
    assert.equal(head.messages[0].id, "ag-12");
    const earlier = await read(agKey, "?before=" + head.nextBefore);
    assert.equal(earlier.messages[0].id, "ag-10");
    const runtime = await read(agKey, "?limit=1", "/api/runtime/v1/sessions/" + encodeURIComponent(agKey) + "/messages");
    assert.equal(runtime.messages[0].id, "ag-12");
    for (const { session } of [head, earlier, runtime]) {
      assert.equal(session.status, "running");
      assert.equal(session.writable, true);
      assert.equal(session.acceptsRunningQueue, undefined);
      assert.equal(session.sendModes.wait.queueBehavior, undefined);
    }
  } finally {
    probe.resolve(true);
  }
  const recovered = await read(agKey, "?limit=1");
  assert.equal(recovered.session.sendModes.wait.acceptsRunningQueue, true);
  assert.equal(recovered.session.sendModes.wait.queueBehavior, "direct_native");
});

test("search, filter and offset requests retain exact directory reads", async t => {
  const entered = Promise.withResolvers();
  const release = Promise.withResolvers();
  const list = await directoryFixture(t, async scan => {
    entered.resolve();
    await release.promise;
    return scan();
  });
  const queries = ["?q=Codex", "?projectId=", "?includeExec=true", "?offset=1"];
  const pending = queries.map(query => list(query));
  await entered.promise;
  const outcome = await Promise.race([
    Promise.race(pending).then(() => "page"),
    new Promise(resolve => setTimeout(() => resolve("pending"), 1450)),
  ]);
  release.resolve();
  const [search, project, family, next] = await Promise.all(pending);
  assert.equal(outcome, "pending");
  assert.ok(search.sessions.some(row => row.title === "Codex test"));
  assert.ok(project.sessions.every(row => row.projectId == null));
  assert.ok(family.sessions.some(row => row.agent === "antigravity"));
  assert.equal(next.offset, 1);
  for (const page of [search, project, family, next]) assert.equal(page.missingPlatforms, undefined);
});

test("a stalled progress report cannot delay the native transcript or the first stream event", {timeout: 9000}, async t => {
  const probe = Promise.withResolvers(), entered = Promise.withResolvers();
  const f = await fixture(t, {}, config => createHttpGateway(config, {
    directory: platformDirectory,
    assemble(config, context) {
      const registry = createPlatforms(config, context);
      const ag = registry.get("antigravity");
      const origDescribe = ag.session.describe.bind(ag.session);
      const origPage = ag.session.page.bind(ag.session);
      ag.session.describe = async (...args) => ({ ...(await origDescribe(...args)), status: "running", writable: true, deliveryModes: ["queue"] });
      ag.session.page = async (...args) => {
        const res = await origPage(...args);
        return { ...res, session: { ...res.session, status: "running", writable: true, deliveryModes: ["queue"] } };
      };
      ag.session.progress = async () => {
        entered.resolve();
        return probe.promise;
      };
      return registry;
    },
  }));
  const agKey = "antigravity:" + agId;
  const abort = new AbortController();
  const signal = AbortSignal.any([abort.signal, AbortSignal.timeout(1800)]);
  try {
    const read = f.fetcher(path(agKey)+"?limit=1",{signal});
    await Promise.race([entered.promise, read.then(()=>assert.fail("no progress read"))]);
    const stream = f.fetcher(path(agKey,"stream"),{signal});
    const r = await read;
    const page = await r.json();
    assert.equal(r.status,200);
    assert.equal(page.session.status,"running");
    assert.equal(page.messages[0].id,"ag-12");
    assert.equal(page.progress,undefined);
    const response = await stream;
    assert.equal(response.status,200);
    const first = await response.body.getReader().read();
    assert(first.value?.length > 0);
  } finally { probe.resolve({turnId:"progress-recovered"}); abort.abort(); }
  const resumed = await (await f.fetcher(path(agKey)+"?limit=1")).json();
  assert.equal(resumed.progress.status,"running");
  assert.equal(resumed.progress.turnId,"progress-recovered");
});

test("status still serves native state and pending receipts while progress stalls, then recovers", {timeout: 9000}, async t => {
  const stalled = Promise.withResolvers();
  let calls = 0, restored = false;
  const f = await fixture(t, {}, config => createHttpGateway(config, {
    directory: platformDirectory,
    assemble(config, context) {
      const registry = createPlatforms(config, context);
      const ag = registry.get("antigravity");
      const origDescribe = ag.session.describe.bind(ag.session);
      ag.session.describe = async (...args) => ({ ...(await origDescribe(...args)), status: "running", writable: true, deliveryModes: ["queue"] });
      ag.session.send = async () => ({ ok: true, queued: true, ticket: "ag-q" });
      ag.session.statusProgress = async () => {
        calls++;
        return restored ? {headline:"new progress"} : stalled.promise;
      };
      return registry;
    },
  }));
  const agKey = "antigravity:" + agId;
  const receipt = await f.fetcher(path(agKey), {method:"POST",
    body:JSON.stringify({operationId:"waiting-on-progress",mode:"queue",text:"check status"})});
  assert.equal(receipt.status,202);
  const {reference} = await receipt.json();
  assert.ok(reference);
  const status = async () => {
    const response = await f.fetcher(path(agKey,"status"), { signal: AbortSignal.timeout(1500) });
    assert.equal(response.status,200);
    return response.json();
  };
  try {
    const snapshots = await Promise.all([status(), status(), status()]);
    for (const snapshot of snapshots) {
      assert.equal(snapshot.status,"running");
      assert.deepEqual(snapshot.pendingOperations.map(op => op.reference),[reference]);
      assert.equal(snapshot.progressUnavailable,true);
    }
    assert.equal(calls,1);
  } finally {
    restored = true;
    stalled.resolve({headline:"late progress"});
  }
  const resumed = await status();
  assert.equal(resumed.headline,"new progress");
  assert.equal(resumed.progressUnavailable,undefined);
});
