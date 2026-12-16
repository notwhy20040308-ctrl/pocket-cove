// The JVM test owns both loopback gateways and drives their real HTTP APIs.
import { createInterface } from "node:readline";
import { createHash } from "node:crypto";
import { readFile } from "node:fs/promises";
import { join } from "node:path";
import { pathToFileURL } from "node:url";
import { fixture, id, key } from "../e2e/gateway/fixture.mjs";

const cleanup = [];
const test = { after: fn => cleanup.push(fn) };
const send = value => process.stdout.write("DEVICE_TEST " + JSON.stringify(value) + "\n");
const factory = process.env.POCKET_FIXTURE_TARGET;
async function address(site) {
  const body = await (await site.fetcher("/api/health?readonly=1")).json();
  return { url: site.url(), gatewayId:body.gatewayId, version:body.version };
}
async function queue(site) {
  const rows = (await readFile(site.queue,"utf8")).trim().split("\n").map(JSON.parse);
  return Promise.all(rows.map(async row=>{
    const [text, file] = row.text.split("\n附件\n");
    if (!file?.startsWith("report.bin ")) throw Error("Expected exactly one report.bin attachment");
    const bytes = await readFile(file.slice("report.bin ".length).trim());
    return {id:row.id, text, sha256:createHash("sha256").update(bytes).digest("hex")};
  }));
}
try {
  const work = await fixture(test, {}, factory ? (await import(pathToFileURL(factory))).createGateway : undefined);
  const home = await fixture(test);
  await home.close();
  await home.start({
    handoffProfile:join(home.root,"handoff.json"),
    discoverCollaborationPeers:async()=>[{
      name:"office",address:"127.0.0.1",port:new URL(work.url()).port,gatewayId:(await address(work)).gatewayId,
    }],
  });
  send({home:await address(home), work:await address(work), sessionId:"codex:"+id, key});
  for await (const line of createInterface({input:process.stdin})) {
    if (line==="restart") {
      await work.close();
      await work.start();
      send(await address(work));
    } else if (line==="queues") {
      send({home:await queue(home),work:await queue(work)});
    } else if (line==="stop") break;
    else throw Error("Unknown fixture command");
  }
} finally {
  for (const close of cleanup.reverse()) await close();
}
