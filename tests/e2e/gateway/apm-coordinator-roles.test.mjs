import test from "node:test";
import assert from "node:assert/strict";
import { spawn } from "node:child_process";
import { once } from "node:events";
import { createInterface } from "node:readline";
import { fixture } from "./fixture.mjs";

// Optional cross-repository exercise with a real, empty APM ledger and two independent gateways.
const apm = process.env.POCKET_TEST_APM_REPO;
const server = String.raw`
import socket, sys, threading, json, tempfile, time
from pathlib import Path
import uvicorn
from apm.api.config import load_config
from apm.api.service import create_app
from apm.storage.ledger import Runtime
from apm.storage.coordinator_store import set_project_coordinator
with tempfile.TemporaryDirectory() as tmp, socket.socket() as sock:
    sock.bind(('127.0.0.1', 0))
    port = sock.getsockname()[1]
    root = Path(tmp)
    db = Runtime(root, initialize=True)
    set_project_coordinator(db, 'sample', 'agent:primary', aliases=['SampleAlias'])
    db.close()
    cfg = load_config(root)
    cfg.enable_swarm_watchdog = False
    cfg.enable_legacy_sync = False
    connection = root/'connection.json'
    connection.write_text(json.dumps(dict(url='http://127.0.0.1:'+str(port),token='fixture-only')))
    app = create_app(root, 'fixture-only', port, config=cfg)
    worker = uvicorn.Server(uvicorn.Config(app,log_level='error'))
    def watch():
        while not worker.started:
            time.sleep(0.05)
        print(connection, flush=True)
        sys.stdin.read()
        worker.should_exit = True
    threading.Thread(target=watch,daemon=True).start()
    worker.run(sockets=[sock])
`;

test("two paired computers share a project primary and isolate named duties in a real APM ledger", {
  skip: !apm, timeout: 30000,
}, async t => {
  const child = spawn("python",["-B","-X","utf8","-c",server],{cwd:apm,windowsHide:true,stdio:["pipe","pipe","inherit"]});
  const exit = once(child,"exit");
  t.after(async () => {
    child.stdin.end();
    const [code] = await exit;
    assert.equal(code,0);
  });
  const input = createInterface({input:child.stdout});
  const apmConnectionFile = await Promise.race([
    once(input,"line").then(([line])=>line),
    exit.then(()=>{ throw Error("APM startup failed"); }),
  ]);
  const a = await fixture(t,{apmConnectionFile});
  const b = await fixture(t,{apmConnectionFile});
  async function read(host) {
    const data = await (await host.fetcher("/api/workbench/projects?include_coordinators=1")).json();
    const owner = data.coordinators.items[0];
    assert.equal(owner.sessionId,"agent:primary");
    assert.ok(owner.aliases.includes("SampleAlias"));
    return owner;
  }
  const home = await read(a);
  const work = await read(b);
  assert.ok(home.roleGatewayId && work.roleGatewayId && home.roleGatewayId !== work.roleGatewayId);
  const change = (host,gatewayId,fields={}) => host.fetcher("/api/workbench/coordinator-roles",{
    method:"POST",body:JSON.stringify({gatewayId,project:home.project,id:"review",action:"assign",
      sessionId:"agent:one",name:"Review",title:"First",duty:"review",revision:0,...fields}),
  });
  assert.equal((await change(a,work.roleGatewayId)).status,409);
  assert.equal((await change(a,home.roleGatewayId,{project:"SampleAlias"})).status,409);
  assert.equal((await change(a,home.roleGatewayId)).status,200);
  assert.deepEqual((await read(b)).roles,[]);
  assert.equal((await change(b,work.roleGatewayId)).status,200);
  const attempts = await Promise.all(["agent:two","agent:three"].map(sessionId=>
    change(a,home.roleGatewayId,{revision:1,sessionId})));
  assert.deepEqual(attempts.map(r=>r.status).sort(),[200,409]);
  const winner = (await read(a)).roles[0];
  assert.equal(winner.revision,2);
  assert.equal(winner.sessionId,attempts[0].ok?"agent:two":"agent:three");
  assert.equal((await change(a,home.roleGatewayId,{action:"remove",revision:2})).status,200);
  assert.deepEqual((await read(a)).roles,[]);
  assert.equal((await read(b)).roles[0].sessionId,"agent:one");
});
