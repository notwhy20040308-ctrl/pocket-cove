import { monitorEventLoopDelay } from "node:perf_hooks";
import { setTimeout as delay } from "node:timers/promises";
import { strict as assert } from "node:assert";
import { appendFile, writeFile } from "node:fs/promises";
import { join } from "node:path";
import { test } from "node:test";
import { createPlatforms, platformDirectory } from "../../../gateway/adapters/index.mjs";
import { createHttpGateway } from "../../../gateway/http/server.mjs";
import { fixture, fixtureDirectory, id, jsonl, local, path, response, row } from "./fixture.mjs";

const session = "codex:" + id;
const soak = process.env.POCKET_FOREGROUND_SOAK === "1";

function latency(samples) {
  const sorted = samples.toSorted((a, b) => a - b);
  const percentile = p => Number(sorted[Math.ceil(sorted.length * p) - 1].toFixed(2));
  return { count: sorted.length, p50Ms: percentile(0.5), p95Ms: percentile(0.95), maxMs: percentile(1) };
}

test("Codex steer, history and stop remain independent of an unavailable directory peer",
  { timeout: soak ? 300000 : 30000 }, async t => {
    const root = await fixtureDirectory("foreground-desktop-");
    const controlFile = join(root, "control.json");
    const tokenFile = join(root, "token");
    const delivered = [];
    const interrupted = [];
    let active;
    const desktop = await local(async (req, res) => {
      if (req.url === "/status") return response(res, 200, { initialized: true, canInterrupt: true });
      if (req.url !== "/control") return response(res, 404, {});
      const chunks = [];
      for await (const chunk of req) chunks.push(chunk);
      const { method, params } = JSON.parse(Buffer.concat(chunks));
      if (method === "thread/read") return response(res, 200, { result: {
        thread: { id, status: { type: active ? "active" : "idle" } },
      } });
      if (method === "thread/turns/list") return response(res, 200, { result: {
        data: active ? [{ id: active, status: "inProgress" }] : [],
      } });
      if (method === "turn/steer" && active && params.threadId === id && params.expectedTurnId === active) {
        const text = params.input[0].text;
        delivered.push(params.clientUserMessageId);
        await appendFile(f.codexLog, jsonl([row("user", text, params.clientUserMessageId, 30 + delivered.length)]));
        return response(res, 200, { result: { turnId: active } });
      }
      if (method === "turn/interrupt" && active && params.threadId === id && params.turnId === active) {
        interrupted.push(active);
        active = undefined;
        return response(res, 200, { result: {} });
      }
      return response(res, 422, {});
    });
    t.after(desktop.close);
    await writeFile(controlFile, JSON.stringify({ port: Number(new URL(desktop.url).port) }));
    await writeFile(tokenFile, "a".repeat(64));

    const entered = Promise.withResolvers();
    const release = Promise.withResolvers();
    const f = await fixture(t, { codexNativeDesktop: { sessions: [id], controlFile, tokenFile } },
      config => createHttpGateway(config, {
        directory: platformDirectory,
        assemble(config, context) {
          const platforms = createPlatforms(config, context);
          platforms.get("antigravity").session.list = async () => {
            entered.resolve();
            await release.promise;
            throw new Error("fixture platform unavailable");
          };
          return platforms;
        },
      }));

    async function request(route, body, status, samples) {
      const start = performance.now();
      const options = body ? { method: "POST", body: JSON.stringify(body) } : {};
      const res = await f.fetcher(route, { ...options, signal: t.signal });
      const data = await res.json();
      samples?.push(performance.now() - start);
      assert.equal(res.status, status, data.error ?? data.code);
      return data;
    }

    const steer = [], history = [], stop = [];
    const operations = [], turns = [];
    const memory = [], gaps = monitorEventLoopDelay({resolution:20});
    const started = performance.now();
    gaps.enable();
    const directory = request("/api/agents/sessions?agent=all&q=Codex", null, 200);
    try {
      await Promise.race([entered.promise, directory.then(() => assert.fail("directory skipped Antigravity"))]);
      for (let i = 0; i < (soak ? 120 : 20); i++) {
        if (soak && i) await delay(1500, undefined, { signal: t.signal });
        if (soak && i % 10 === 0) memory.push(Math.round(process.memoryUsage().rss/1048576));
        active = "foreground-turn-" + i;
        turns.push(active);
        const input = { operationId: "steer-" + i, text: "Follow up " + i, mode: "steer", expectedTurnId: active };
        operations.push(input.operationId);
        const receipt = await request(path(session), input, 202, steer);
        assert.equal(receipt.receiptState, "applied");
        assert.equal(receipt.nativeRef, active);
        const retry = await request(path(session), input, 202);
        assert.equal(retry.receiptState, "applied");
        const page = await request(path(session), null, 200, history);
        assert.equal(page.session.id, session);
        assert.deepEqual(page.messages.filter(item => item.id === input.operationId).map(item => item.text), [input.text]);
        const halt = { operationId: "stop-" + i, mode: "interrupt_turn", expectedTurnId: active };
        const stopped = await request(path(session, "stop"), halt, 200, stop);
        assert.equal(stopped.effective, "native_interrupt");
        assert.equal(stopped.interruptedTurnId, halt.expectedTurnId);
      }
    } finally {
      gaps.disable();
      release.resolve();
    }
    const search = await directory;
    assert.ok(search.sessions.some(item => item.id === session));
    const refreshed = await request("/api/agents/sessions?agent=all", null, 200);
    assert.equal(refreshed.partial, true);
    assert.deepEqual(refreshed.missingPlatforms, ["antigravity"]);
    assert.ok(refreshed.sessions.some(item => item.id === session));
    assert.deepEqual(delivered, operations);
    assert.deepEqual(interrupted, turns);
    const maxGapMs = Math.round(gaps.max/1e6);
    t.diagnostic(JSON.stringify({ maxGapMs, memory, elapsedMs: Math.round(performance.now()-started), steer: latency(steer), history: latency(history), stop: latency(stop) }));
    if (soak) {
      assert(maxGapMs < 5000, "the gateway stopped servicing events for a full stream timeout");
      for (const samples of [steer, history, stop]) assert(Math.max(...samples) < 5000);
    }
  });
