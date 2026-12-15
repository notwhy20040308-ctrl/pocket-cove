#!/usr/bin/env node
import { spawn } from "node:child_process";
import { parseArgs } from "node:util";
import { randomUUID } from "node:crypto";
import { bind, pair, profile, profilePath } from "./profile.mjs";
import { startWatcher } from "./resume.mjs";
import { setTimeout as delay } from "node:timers/promises";

const usage = `node gateway/tools/device-handoff/cli.mjs <command> [--profile <file>]
  directory | discover [--config <gateway.json>]
  request-terminal --gateway <computer-name|gateway-id> [--config <gateway.json>]
  terminal --gateway <gateway-id> [--config <gateway.json>]
  terminal --ssh-host <existing-host> [--ssh-config <OpenSSH-config>]
  pair --alias <pc> --connection-file <path> [--url <base>]
  link --gateway <pc> --session <platform:id>
  bind --alias <destination> --gateway <pc> --session <platform:id> [--duty <description>]
  submit --to <alias|qualified-link> [--from <alias|qualified-link>] --id <stable-operation-id> --text <instruction> [--file <path>]... [--stage]
  status [--id <id>] | cancel --id <id> | result --id <id>
  run [--id <id>] [--once]`;

const pending = new Set(["staged","sending","accepted","running","checking","return_staged","return_checking","return_accepted"]);

function summary(job) {
  const {id,state,target,source,reference,returnReference,reason,updated,turnId,files,truncated} = job;
  return {id,state,target,source,reference,returnReference,reason,updated,turnId,truncated,
    autoResumeUntil:pending.has(state) ? job.watchUntil ?? null : null,
    maxFileBytes:job.maxFileBytes,
    files:files.map(({name,byteLength,transferred,sha256})=>({name,byteLength,transferred,sha256}))};
}

async function main() {
  const {values:v,positionals:[cmd]} = parseArgs({allowPositionals:true, options:{
    config:{type:"string"}, "ssh-host":{type:"string"}, "ssh-config":{type:"string"},
    alias:{type:"string"}, "connection-file":{type:"string"}, url:{type:"string"}, duty:{type:"string"},
    gateway:{type:"string"}, session:{type:"string"}, profile:{type:"string"}, id:{type:"string"}, to:{type:"string"}, from:{type:"string"},
    text:{type:"string"}, file:{type:"string",multiple:true}, stage:{type:"boolean"},
    once:{type:"boolean"}, help:{type:"boolean"},
  }});
  if (v.help || !cmd) return console.log(usage);
  let connection;
  if (cmd==="request-terminal" || (cmd==="terminal" && v.gateway)) {
    if (!v.gateway || v["ssh-host"] || v["ssh-config"]) throw Error("Specify --gateway only");
    const { readConfig } = await import("../../config.mjs");
    const { terminalLink } = await import("./terminal-link.mjs");
    const link = terminalLink(await readConfig(v.config));
    if (cmd==="request-terminal") return console.log(JSON.stringify(await link.offer(v.gateway)));
    connection = await link.connection(v.gateway);
  }
  if (cmd==="terminal") {
    const host = connection ? connection.pop() : v["ssh-host"];
    if (!host || host.startsWith("-") || /\s/.test(host)) throw Error("Specify --ssh-host with an existing SSH destination");
    const args = connection ?? (v["ssh-config"] ? ["-F",v["ssh-config"]] : []);
    // The OS SSH client owns the terminal. No gateway request, app key or new listener.
    if (!process.stdin.isTTY) args.push("-T", "-o", "BatchMode=yes");
    args.push(host);
    await new Promise((resolve, reject) => {
      const ssh = spawn("ssh", args, {stdio:"inherit"});
      ssh.once("error",reject);
      ssh.once("exit",code=>{ process.exitCode = code ?? 1; resolve(); });
    });
    return;
  }
  if (cmd==="discover") {
    const { discoveredPeers } = await import("./discover.mjs");
    const { enrollment } = await import("../setup/terminal-enrollment.mjs");
    const { readConfig } = await import("../../config.mjs");
    const config = await readConfig(v.config).catch(error => {
      if (!v.config && error.code === "ENOENT") return null;
      throw error;
    });
    const peers = config ? await enrollment(config).peers(discoveredPeers) : await discoveredPeers();
    return console.log(JSON.stringify({peers}));
  }
  const path = profilePath(v.profile);
  if (cmd==="pair") return console.log(JSON.stringify(await pair(path,v)));
  if (cmd==="bind") return console.log(JSON.stringify(await bind(path,v)));
  const {dir,currentPeer,target,link,directory} = await profile(path);
  if (cmd==="link") return console.log(JSON.stringify(link(v.gateway,v.session)));
  if (cmd==="directory") return console.log(JSON.stringify(directory));
  const { openOutbox, runOne } = await import("./outbox.mjs");
  const box = openOutbox(dir);
  const print = value=>console.log(JSON.stringify(value));
  try {
    if (cmd==="status") return print(v.id ? summary(box.get(v.id)) : box.list().map(summary));
    if (cmd==="result") {
      const job = box.get(v.id);
      return print({...summary(job),answer:job.answer});
    }
    if (cmd==="cancel") return print(summary(box.cancel(v.id)));
    if (cmd==="submit") {
      if (!v.id) throw Error("Specify a stable --id for retries");
      const job = await box.submit({id:v.id, target:target(v.to), source:v.from ? target(v.from) : null,
        text:v.text, files:v.file, automatic:!v.stage});
      print(summary(job));
      if (!v.stage && job.state==="staged" && job.watchUntil>Date.now()) startWatcher(path,job.id);
      return;
    }
    if (cmd!=="run" && cmd!=="resume") throw Error(usage);
    const jobs = v.id ? [box.get(v.id)] : box.resumable();
    if (!jobs.length) return print([]);
    async function watch(job) {
      if (!pending.has(job.state)) return print(summary(job));
      if (cmd==="resume" && !(job.watchUntil>Date.now())) return;
      let wait = 1000;
      const until = cmd==="resume" ? job.watchUntil : Date.now()+86400000;
      const runner = v.once ? undefined : randomUUID();
      if (runner) {
        try { box.save(job,{runner,watchUntil:until}); }
        catch (error) { if (error.message==="JOB_CHANGED") return; throw error; }
      }
      while (Date.now()<until) {
        const next = await runOne(box,job.id,currentPeer,fetch,runner);
        if (runner && next.runner!==runner) return;
        print(summary(next));
        if (v.once || !pending.has(next.state)
            || Date.now() >= until) return;
        wait = next.state !== job.state ? 1000 : Math.min(next.reason ? 60000 : 15000,wait*2);
        job = next;
        await delay(wait);
      }
    }
    const results = await Promise.allSettled(jobs.map(watch));
    const failed = results.find(r=>r.status==="rejected");
    if (failed) throw failed.reason;
  } finally { box.close(); }
}
main().catch(error=>{ console.error(error.message); process.exitCode=1; });
