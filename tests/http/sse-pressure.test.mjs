import { strict as assert } from "node:assert";
import { EventEmitter } from "node:events";
import { setImmediate, setTimeout as sleep } from "node:timers/promises";
import { test } from "node:test";
import { streamReads } from "../../gateway/http/stream-reads.mjs";
import { stream } from "../../gateway/http/sse.mjs";
import { projectSendModes } from "../../gateway/application/send-modes.mjs";

class SocketResponse extends EventEmitter {
  constructor(blocked) {
    super();
    this.blocked = blocked;
    this.writes = [];
    this.destroyed = false;
  }
  writeHead() {}
  flushHeaders() {}
  write(value) {
    this.writes.push(value);
    return !this.blocked;
  }
  end() { this.destroy(); }
  destroy() {
    if (!this.destroyed) {
      this.destroyed = true;
      this.emit("close");
    }
  }
}

test("SSE retains initial running queue support and publishes capability-only changes", async () => {
  const response = new SocketResponse(false);
  const batches = [
    { status: "running" },
    { acceptsRunningQueue: false },
    { acceptsRunningQueue: true },
  ];
  const initialSendModes = projectSendModes(true, ["send"], "idle", null, { acceptsRunningQueue: true });
  await stream(null, response, {
    initialState: "idle", initialSendModes, after: "start", writable: true, capabilities: ["send"], interval: 1,
    change() {
      const batch = batches.shift();
      if (!batch) response.destroy();
      return { events: [], next: "start", ...batch };
    },
  });
  const frames = response.writes.join("").split("\n\n").filter(frame => frame.startsWith("event: status\n"));
  const running = frames.map(frame => JSON.parse(frame.split("\ndata: ")[1])).filter(frame => frame.status === "running");
  assert.deepEqual(running.map(frame => frame.sendModes.wait.queueBehavior), ["direct_native", "wait_turn_end", "direct_native"]);
});

test("SSE keeps a waiting new-turn route through a status-less batch and revokes it at a foreground turn", async () => {
  const response = new SocketResponse(false);
  const capabilities = ["send", "steer"];
  const offer = { wireMode: "steer", supported: true, available: true, target: "new_turn" };
  const batches = [
    { status: "waiting", idleQueueStart: true, currentTurnId: null },
    {},
    { status: "running", currentTurnId: "foreground", idleQueueStart: false },
    { status: "idle", currentTurnId: null, idleQueueStart: true, immediateIdle: false },
  ];
  await stream(null, response, {
    initialState: "idle", after: "start", writable: true, capabilities, interval: 1,
    initialSendModes: projectSendModes(true, capabilities, "idle", null, { idleQueueStart: true }),
    change() {
      const batch = batches.shift();
      if (!batch) response.destroy();
      return { events: [], next: "start", ...batch };
    },
  });
  const frames = response.writes.join("").split("\n\n").filter(frame => frame.startsWith("event: status\n"))
    .map(frame => JSON.parse(frame.split("\ndata: ")[1]));
  assert(frames.some(frame => frame.status === "waiting"));
  for (const frame of frames.filter(frame => frame.status === "waiting")) {
    assert.deepEqual(frame.sendModes.immediate, offer);
  }
  assert.equal(frames.find(frame => frame.status === "running").sendModes.immediate.expectedTurnId, "foreground");
  assert.deepEqual(frames.at(-1).sendModes.immediate, offer);
});

test("backpressure deadline drops one stuck client while 16 peers receive updates", {timeout:3000}, async () => {
  const slow = new SocketResponse(true);
  const fast = Array.from({length:16},()=>new SocketResponse(false));
  const change = async (offset) => offset === "start"
    ? { events:[{id:"end",message:{id:"reply",role:"assistant",text:"result",createdAt:new Date().toISOString(),status:"final"}}],
        next:"end",status:"idle" }
    : {events:[],next:"end",status:"idle"};
  const options = {after:"start",change,initialState:"running",backpressure:120,interval:200};
  const running = [slow,...fast].map((response) => stream(null,response,options));
  try {
    await sleep(30);
    assert.equal(slow.destroyed,false);
    assert(fast.every((response)=>response.writes.length===1 && response.writes[0].includes("id: end")));
    await running[0];
    assert.equal(slow.destroyed,true);
    assert(fast.every((response)=>!response.destroyed));
    for (const response of fast) assert.match(response.writes[0],/event: status/);
  } finally {
    for (const res of [slow,...fast]) res.destroy();
    await Promise.all(running);
  }
});

async function checkPolls(t, options, delays) {
  t.mock.timers.enable({ apis: ["setTimeout", "Date"] });
  const response = new SocketResponse(false);
  let calls = 0;
  const running = stream(null, response, {
    ...options, initialState: "idle", after: "start", interval: 10,
    change(cursor) { return options.change(++calls, cursor); },
  });
  try {
    await setImmediate();
    for (const [index, delay] of delays.entries()) {
      t.mock.timers.tick(delay - 1);
      await setImmediate();
      assert.equal(calls, index + 1, "early poll before " + delay + " ms");
      t.mock.timers.tick(1);
      await setImmediate();
      assert.equal(calls, index + 2, "missing poll at " + delay + " ms");
    }
  } finally {
    response.destroy();
    await running;
  }
}

test("idle polling slows to its cap and resets on messages, deliveries and active states", async t => {
  let poll = 0;
  await checkPolls(t, {
    maxIdleInterval: 40,
    deliveries: () => poll === 6 ? [{ seq: 1, message: '{"id":"delivery"}' }] : [],
    change(number, cursor) {
      poll = number;
      const events = number === 5 ? [{ id: "new", message: { id: "reply", text: "done" } }] : [];
      const status = number >= 13 ? "queued" : number >= 11 ? "waiting" : number >= 9 ? "running" : "idle";
      return { events, next: events[0]?.id ?? cursor, status };
    },
  }, [10, 20, 40, 40, 10, 20, 10, 20, 10, 10, 10, 10, 10, 10]);
});

test("read errors back off to four seconds and a successful read resets the delay", async t => {
  await checkPolls(t, {
    change(number, cursor) {
      if (number !== 6) throw new Error("temporarily offline");
      return { events: [], next: cursor, status: "idle" };
    },
  }, [500, 1000, 2000, 4000, 4000, 10, 500]);
});

test("a status-less recovery batch resumes the last observed active cadence", async t => {
  await checkPolls(t, {
    change(number, cursor) {
      if (number === 2) throw new Error("temporarily offline");
      return { events: [], next: cursor, ...(number === 1 ? { status: "running" } : {}) };
    },
  }, [10, 500, 10, 10]);
});

test("shared reads release cancelled subscribers and retain only bounded unfinished work", async () => {
  const reads = streamReads({ milliseconds: 25, concurrencyPerSource: 1 });
  const left = new AbortController(), right = new AbortController();
  let finish;
  let signal;
  let calls = 0;
  const read = incoming => {
    calls++;
    signal = incoming;
    return new Promise(resolve => { finish = resolve; });
  };
  const a = reads.read("same", left.signal, read, "source-one");
  const b = reads.read("same", right.signal, read, "source-one");
  await sleep(1);
  left.abort();
  await assert.rejects(a, { name: "AbortError" });
  assert.equal(signal.aborted, false);
  await assert.rejects(b, { code: "STREAM_READ_TIMEOUT" });
  assert.equal(signal.aborted, true);
  for (let i = 0; i < 65; i++) {
    await assert.rejects(reads.read("same", right.signal, read), { code: "STREAM_READ_TIMEOUT" });
  }
  assert.equal(calls, 1);
  await assert.rejects(reads.read("other-same-source", right.signal, read, "source-one"), { code: "STREAM_READ_TIMEOUT" });
  assert.equal(await reads.read("other", right.signal, () => "live"), "live");
  finish("old");
  await sleep(1);
  assert.equal(await reads.read("same", right.signal, () => "new"), "new");
  reads.close();
});

test("application heartbeats continue while the provider read is blocked", { timeout: 1500 }, async () => {
  const response = new SocketResponse(false);
  let resume;
  const blocked = new Promise(resolve => { resume = resolve; });
  const running = stream(null, response, { after: "start", initialState: "running", ping: 20, change: () => blocked });
  try {
    for (let i = 0; i < 10 && !response.writes.some(frame => frame.includes("event: ping")); i++) await sleep(20);
    assert(response.writes.some(frame => frame.includes("event: ping")));
  } finally {
    response.destroy();
    resume({ events: [], next: "start", status: "running" });
    await running;
  }
  const count = response.writes.length;
  await sleep(40);
  assert.equal(response.writes.length, count);
});
