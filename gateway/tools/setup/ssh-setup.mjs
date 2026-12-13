import { execFile, spawn } from "node:child_process";
import { join, resolve } from "node:path";
import { pathToFileURL } from "node:url";
import { promisify } from "node:util";

const system = name => join(process.env.SystemRoot, "System32", name);
const run = promisify(execFile);

// Query only the local SCM. No service configuration, remote probes or credential reads.
export async function inspectSshSetup({ platform = process.platform, query = run } = {}) {
  if (platform !== "win32") return null;
  try {
    const { stdout } = await query(system("sc.exe"), ["query", "sshd"], {
      windowsHide: true, timeout: 1800, encoding: "buffer",
    });
    // Labels can be localized. The first numeric field is TYPE, the next is STATE.
    const fields = [...stdout.toString("latin1").matchAll(/^\s*[^:\r\n]+:\s*(\d+)\b/gm)];
    const state = fields[1]?.[1];
    if (state === "4") return { state: "running" };
    if (state === "1") return { state: "stopped" };
    return { state: ["2", "3", "5", "6", "7"].includes(state) ? "pending" : "unknown" };
  } catch (error) {
    return { state: error.code === 1060 ? "missing" : "unknown" };
  }
}

function launch(exe, args) {
  return new Promise((resolveLaunch, reject) => {
    const child = spawn(exe, args, { detached: true, stdio: "ignore", windowsHide: true });
    child.once("error", reject);
    child.once("spawn", () => {
      child.unref();
      resolveLaunch();
    });
  });
}

// Only reachable from the on-device launcher. The setup HTTP API has no launch action.
export async function openSshSettings(status, open = launch) {
  if (status?.state === "missing") {
    await open(join(process.env.SystemRoot, "explorer.exe"), ["ms-settings:optionalfeatures"]);
    return "features";
  }
  if (status?.state === "stopped" || status?.state === "running") {
    await open(system("mmc.exe"), [system("services.msc")]);
    return "services";
  }
  return null;
}

const help = {
  missing: "未安装 OpenSSH Server。进入 Windows 可选功能后可搜索 OpenSSH 服务器。安装可能新增入站防火墙规则。",
  stopped: "OpenSSH SSH Server 已停止。可在 Windows 服务中查看其属性。启动后可能允许远程连接。",
  running: "OpenSSH SSH Server 正在运行。尚未验证网络、登录和账户权限。保留现有设置。",
  pending: "服务正在切换状态或已暂停，请稍后复查。",
  unknown: "无法确认本机 sshd 状态。请检查 Windows 服务。",
};

async function main(args) {
  if (args.length !== 1 || !["--check", "--settings"].includes(args[0])) {
    console.error("Usage: node ssh-setup.mjs --check | --settings");
    process.exitCode = 2;
    return;
  }
  const result = await inspectSshSetup();
  if (args[0] === "--check") {
    console.log(JSON.stringify(result ?? { state: "unsupported" }));
    return;
  }
  if (!result) throw Error("Windows only");
  console.log(help[result.state]);
  console.log("此入口只打开系统设置。不会安装、启动或修改服务。");
  if (!await openSshSettings(result)) process.exitCode = 1;
}

if (process.argv[1] && pathToFileURL(resolve(process.argv[1])).href === import.meta.url) {
  main(process.argv.slice(2)).catch(() => {
    console.error("无法打开系统设置，请使用 Windows 可选功能或服务管理器。");
    process.exitCode = 1;
  });
}
