import { execFile } from "node:child_process";
import { userInfo } from "node:os";
import { join } from "node:path";
import { fileURLToPath } from "node:url";
import { promisify } from "node:util";

const run = promisify(execFile);
const helper = fileURLToPath(new URL("./windows_terminal.py", import.meta.url));

export async function signedInAccount() {
  if (process.platform !== "win32") return null;
  const {stdout} = await run(join(process.env.SystemRoot,"System32","whoami.exe"),
    ["/groups","/fo","csv","/nh"], {windowsHide:true,timeout:4000,encoding:"buffer"});
  return {account:userInfo().username,administrator:/\bS-1-5-32-544\b/.test(stdout.toString("latin1"))};
}

export async function enable(item) {
  // The Windows helper only accepts the public material from the matching direct peer.
  const args = ["-I","-B","-X","utf8",helper,"confirm",item.account,item.address,item.ip,
    item.key.split(" ")[1],item.administrator ? "administrator" : "standard"];
  for (const [program,prefix] of [["py.exe",["-3"]],["python.exe",[]]]) {
    try {
      const result = await run(program,[...prefix,...args],{windowsHide:true,timeout:600000,maxBuffer:8192});
      return JSON.parse(result.stdout);
    } catch (error) {
      if (error.code!=="ENOENT" && error.code!==9009 && error.code!==103) return {ok:false,code:"SETUP_FAILED"};
    }
  }
  return {ok:false,code:"PYTHON_REQUIRED"};
}
