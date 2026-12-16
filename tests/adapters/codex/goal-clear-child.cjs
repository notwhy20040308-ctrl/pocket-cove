const fs = require("node:fs");
const path = require("node:path");
const root = process.env.POCKET_PROBE_ROOT;
const target = process.env.QA_THREAD;
let cleared = false;
let resumed = false;
require("node:readline").createInterface({ input: process.stdin }).on("line", line => {
  const { id, method, params } = JSON.parse(line);
  if (!id) return;
  const mode = fs.readFileSync(path.join(root, "mode"), "utf8");
  const send = obj => console.log(JSON.stringify({ id, ...obj }));
  const result = result => send({ result });
  const error = (code, message) => send({ error: { code, message } });
  if (method === "initialize") return result({ platformFamily: "qa" });
  if (!params?.threadId && ["thread/goal/clear", "thread/revert", "thread/queue/list"].includes(method)) {
    if (method === "thread/goal/clear") {
      fs.writeFileSync(path.join(root, "probed"), "1");
      if (mode === "old") return error(-32601, "Method not found");
    }
    return error(-32600, "Invalid request: missing field 'threadId'");
  }
  if (method === "thread/read") {
    const unloaded = (mode === "unloaded" && !resumed) || mode === "unloaded-resume-fail";
    return result({ thread: {
      id: target, status: { type: unloaded ? "notLoaded" : "active" },
    } });
  }
  if (method === "thread/resume") {
    fs.appendFileSync(path.join(root, "resume-calls"), "1\n");
    if (mode === "unloaded-resume-fail") return error(-32600, "resume failed");
    resumed = true;
    return result({ thread: { id: target, status: { type: "idle" } } });
  }
  if (method === "thread/goal/get") {
    const goal = cleared || mode === "empty" ? null : { threadId: mode === "other-goal" ? "other" : target, objective: "QA" };
    return result({ goal });
  }
  if (method === "thread/goal/clear") {
    if (params.threadId !== target || params.origin !== "user" || Object.keys(params).length !== 2)
      throw Error("wrong native params");
    fs.appendFileSync(path.join(root, "clear-calls"), "1\n");
    if (mode === "rejected") return error(-32600, "conflict");
    if (mode === "unchanged") return result({ cleared: false });
    if (mode === "stale") return result({ cleared: true });
    const finish = () => { cleared = true; result({ cleared: true }); };
    if (mode === "hold") return setTimeout(finish, 600);
    return finish();
  }
  return error(-32601, "Method not found");
});
