import { Worker } from "node:worker_threads";

// One writer per database. Never reuse a worker's partially staged rows after
// a failed scan. No main database transaction spans a message round trip.
export function backgroundPublisher(path) {
  let worker, reply, activeKey;
  const priority = new Int32Array(new SharedArrayBuffer(8));

  function start() {
    const thread = new Worker(new URL("./publish-worker.mjs", import.meta.url), { workerData: { path, priority } });
    thread.on("message", value => {
      if (worker === thread) reply?.resolve(value);
    });
    thread.on("error", error => {
      if (worker === thread) reply?.reject(error);
    });
    thread.once("exit", code => {
      if (worker !== thread) return;
      worker = undefined;
      reply?.reject(new Error("Read-index publisher exited with " + code));
    });
    return thread;
  }

  return {
    invalidate(key, fn) {
      Atomics.store(priority, 0, 1);
      // An initial build has no row to invalidate with UPDATE.
      if (key === activeKey) Atomics.store(priority, 1, 1);
      try { return fn(); }
      finally {
        Atomics.store(priority, 0, 0);
        Atomics.notify(priority, 0);
      }
    },
    async publish(job, produce) {
      const thread = worker ??= start();
      thread.ref();
      activeKey = job.sessionKey;
      Atomics.store(priority, 1, 0);
      function send(value) {
        if (worker !== thread) throw new Error("Read-index writer exited during scan");
        reply = Promise.withResolvers();
        thread.postMessage(value);
        return reply.promise;
      }
      let batch = [], size = 0, tail = Promise.resolve();
      try {
        const watermark = await produce(edit => {
          batch.push(edit);
          size += edit.length;
          if (size < 128 * 1024) return;
          const rows = batch;
          batch = [];
          size = 0;
          // The ingestor awaits each full batch. Synchronous producers may
          // ignore the return value, so always join their writes at the end.
          tail = tail.then(() => send(rows));
          tail.catch(() => {});
          return tail;
        });
        await tail;
        return await send({ job: { ...job, watermark }, batch });
      } catch (error) {
        await tail.catch(() => {});
        if (worker === thread) await thread.terminate();
        throw error;
      } finally {
        activeKey = undefined;
        reply = undefined;
        thread.unref();
      }
    },
    async close() {
      if (!worker) return;
      worker.ref();
      const exited = new Promise(resolve => worker.once("exit", resolve));
      worker.postMessage(null);
      await exited;
    },
  };
}
