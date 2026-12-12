import { spawn } from "node:child_process";
import { access } from "node:fs/promises";
import { join } from "node:path";
import { fileURLToPath } from "node:url";
import { outboxForHost, profilePath } from "./profile.mjs";

export function startWatcher(path,id) {
  const cli = fileURLToPath(new URL("./cli.mjs",import.meta.url));
  const child = spawn(process.execPath,[cli,"resume","--profile",path,...(id?["--id",id]:[])],
    {detached:true,windowsHide:true,stdio:"ignore"});
  child.once("error", e=>console.warn("Cannot resume device handoffs:",e.code));
  child.unref();
  return child;
}

// A gateway restart must never turn a local draft into a sent message.
// No standing timer, watcher or child process for an empty outbox.
export async function resumeHandoffs(host,path=profilePath()) {
  try {
    const dir=await outboxForHost(path,host);
    if (!dir) return;
    await access(join(dir,"handoffs.sqlite"));
    const {openOutbox}=await import("./outbox.mjs");
    const box=openOutbox(dir);
    try {
      if (box.resumable().length) return startWatcher(path);
    } finally { box.close(); }
  } catch (error) {
    if (error.code!=="ENOENT") console.warn("Cannot resume device handoffs:",error.code || error.name);
  }
}
