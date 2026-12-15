import { execFile } from "node:child_process";
import { existsSync } from "node:fs";
import { mkdir, rm, writeFile } from "node:fs/promises";
import { homedir, tmpdir } from "node:os";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";

const __SETUP_DIR = dirname(fileURLToPath(import.meta.url));
export const DEFAULT_AUTOSTART_RUNNER = resolve(__SETUP_DIR, "autostart-runner.mjs");
export const WINDOWS_TASK_NAME = "PocketCoveGatewayAutostart";
export const MACOS_LAUNCH_AGENT_LABEL = "com.pocketcove.gateway";
export const LINUX_SYSTEMD_UNIT = "pocket-cove-gateway.service";

const CONTROL_CHARS_RE = /[\x00-\x1f\x7f]/;
const AUTOSTART_TIMEOUT_MS = 8000;

function runExecFile(execFileImpl, file, args, options) {
  return new Promise((resolveRun, rejectRun) => {
    execFileImpl(file, args, options, (error, stdout, stderr) => {
      if (error) {
        error.stdout = stdout;
        error.stderr = stderr;
        rejectRun(error);
        return;
      }
      resolveRun({ stdout, stderr });
    });
  });
}

function decodeConsoleOutput(raw) {
  if (typeof raw === "string") return raw;
  if (!Buffer.isBuffer(raw)) return String(raw ?? "");
  try {
    return new TextDecoder("utf-8", { fatal: true }).decode(raw);
  } catch {
    return new TextDecoder("gb18030").decode(raw);
  }
}

function escapeXml(value) {
  return String(value)
    .replaceAll("&", "&amp;")
    .replaceAll("<", "&lt;")
    .replaceAll(">", "&gt;")
    .replaceAll("\"", "&quot;")
    .replaceAll("'", "&apos;");
}

function escapeVbsString(value) {
  return String(value).replaceAll("\"", "\"\"");
}

function assertSafePath(value, label) {
  const clean = typeof value === "string" ? value.trim() : "";
  if (!clean || CONTROL_CHARS_RE.test(clean)) {
    throw new RangeError(`Invalid ${label}`);
  }
  return resolve(clean);
}

export function buildWindowsVbsLauncher({ nodeExe, runnerPath, configPath }) {
  const safeNode = assertSafePath(nodeExe, "node executable");
  const safeRunner = assertSafePath(runnerPath, "autostart runner");
  const safeConfig = assertSafePath(configPath, "config path");
  const cmdLine = `"${safeNode}" "${safeRunner}" --config "${safeConfig}"`;
  return (
    "' Managed by Pocket Cove local setup (silent logon launcher)\r\n" +
    `CreateObject("WScript.Shell").Run "${escapeVbsString(cmdLine)}", 0, False\r\n`
  );
}

export function buildWindowsTaskXml({ vbsPath, taskName = WINDOWS_TASK_NAME }) {
  const safeVbs = assertSafePath(vbsPath, "VBS launcher path");
  const args = `//B //NoLogo "${safeVbs}"`;
  return (
    `<?xml version="1.0" encoding="UTF-16"?>\r\n` +
    `<Task version="1.2" xmlns="http://schemas.microsoft.com/windows/2004/02/mit/task">\r\n` +
    `  <RegistrationInfo>\r\n` +
    `    <Description>Pocket Cove Gateway silent logon autostart (${escapeXml(taskName)})</Description>\r\n` +
    `  </RegistrationInfo>\r\n` +
    `  <Triggers>\r\n` +
    `    <LogonTrigger>\r\n` +
    `      <Enabled>true</Enabled>\r\n` +
    `      <Delay>PT10S</Delay>\r\n` +
    `    </LogonTrigger>\r\n` +
    `  </Triggers>\r\n` +
    `  <Settings>\r\n` +
    `    <MultipleInstancesPolicy>IgnoreNew</MultipleInstancesPolicy>\r\n` +
    `    <DisallowStartIfOnBatteries>false</DisallowStartIfOnBatteries>\r\n` +
    `    <StopIfGoingOnBatteries>false</StopIfGoingOnBatteries>\r\n` +
    `    <AllowHardTerminate>true</AllowHardTerminate>\r\n` +
    `    <StartWhenAvailable>true</StartWhenAvailable>\r\n` +
    `    <RunOnlyIfNetworkAvailable>false</RunOnlyIfNetworkAvailable>\r\n` +
    `    <AllowStartOnDemand>true</AllowStartOnDemand>\r\n` +
    `    <Enabled>true</Enabled>\r\n` +
    `    <Hidden>false</Hidden>\r\n` +
    `    <ExecutionTimeLimit>PT2M</ExecutionTimeLimit>\r\n` +
    `    <Priority>6</Priority>\r\n` +
    `    <RestartOnFailure>\r\n` +
    `      <Interval>PT1M</Interval>\r\n` +
    `      <Count>2</Count>\r\n` +
    `    </RestartOnFailure>\r\n` +
    `  </Settings>\r\n` +
    `  <Actions Context="Author">\r\n` +
    `    <Exec>\r\n` +
    `      <Command>wscript.exe</Command>\r\n` +
    `      <Arguments>${escapeXml(args)}</Arguments>\r\n` +
    `    </Exec>\r\n` +
    `  </Actions>\r\n` +
    `</Task>\r\n`
  );
}

export function buildMacLaunchAgentPlist({ nodeExe, runnerPath, configPath, label = MACOS_LAUNCH_AGENT_LABEL }) {
  const safeNode = assertSafePath(nodeExe, "node executable");
  const safeRunner = assertSafePath(runnerPath, "autostart runner");
  const safeConfig = assertSafePath(configPath, "config path");
  return (
    `<?xml version="1.0" encoding="UTF-8"?>\n` +
    `<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">\n` +
    `<plist version="1.0">\n` +
    `<dict>\n` +
    `  <key>Label</key>\n` +
    `  <string>${escapeXml(label)}</string>\n` +
    `  <key>ProgramArguments</key>\n` +
    `  <array>\n` +
    `    <string>${escapeXml(safeNode)}</string>\n` +
    `    <string>${escapeXml(safeRunner)}</string>\n` +
    `    <string>--config</string>\n` +
    `    <string>${escapeXml(safeConfig)}</string>\n` +
    `  </array>\n` +
    `  <key>RunAtLoad</key>\n` +
    `  <true/>\n` +
    `  <key>KeepAlive</key>\n` +
    `  <false/>\n` +
    `</dict>\n` +
    `</plist>\n`
  );
}

export function buildLinuxSystemdUnit({ nodeExe, runnerPath, configPath }) {
  const safeNode = assertSafePath(nodeExe, "node executable");
  const safeRunner = assertSafePath(runnerPath, "autostart runner");
  const safeConfig = assertSafePath(configPath, "config path");
  const quote = (s) => `"${s.replaceAll("\\", "\\\\").replaceAll("\"", "\\\"")}"`;
  return (
    `[Unit]\n` +
    `Description=Pocket Cove Gateway\n` +
    `After=network-online.target\n\n` +
    `[Service]\n` +
    `Type=oneshot\n` +
    `ExecStart=${quote(safeNode)} ${quote(safeRunner)} --config ${quote(safeConfig)}\n\n` +
    `[Install]\n` +
    `WantedBy=default.target\n`
  );
}

function parseWindowsTaskEnabled(output) {
  const text = decodeConsoleOutput(output);
  const disabledLine = /^(?:Scheduled Task State|计划任务状态|Status|状态)\s*:\s*(?:Disabled|已禁用)\b/im;
  if (disabledLine.test(text)) return false;
  return /(?:TaskName|任务名)\s*:/i.test(text);
}

function windowsVbsPath(stateDir, configPath) {
  const base = stateDir ? resolve(stateDir) : dirname(resolve(configPath));
  return join(base, "autostart-launch.vbs");
}

function macPlistPath(homeDir) {
  return join(homeDir, "Library", "LaunchAgents", `${MACOS_LAUNCH_AGENT_LABEL}.plist`);
}

function linuxUnitPath(homeDir) {
  return join(homeDir, ".config", "systemd", "user", LINUX_SYSTEMD_UNIT);
}

export async function inspectAutostart({
  configPath,
  stateDir,
  platform = process.platform,
  execFileImpl = execFile,
  homeDir = homedir(),
  taskName = WINDOWS_TASK_NAME,
} = {}) {
  const hasConfig = Boolean(typeof configPath === "string" && configPath.trim() && existsSync(configPath.trim()));
  if (!hasConfig) {
    return {
      supported: false,
      enabled: false,
      platform,
      mechanism: "none",
      reason: "CONFIG_PATH_UNAVAILABLE",
    };
  }

  if (platform === "win32") {
    try {
      const { stdout } = await runExecFile(
        execFileImpl,
        "schtasks.exe",
        ["/query", "/tn", taskName, "/fo", "LIST", "/v"],
        { timeout: AUTOSTART_TIMEOUT_MS, windowsHide: true, encoding: "buffer" },
      );
      const enabled = parseWindowsTaskEnabled(stdout);
      return {
        supported: true,
        enabled,
        platform: "win32",
        mechanism: "windows-task-scheduler",
        taskName,
      };
    } catch (error) {
      const combined = decodeConsoleOutput(error?.stderr) + "\n" + decodeConsoleOutput(error?.stdout) + "\n" + (error?.message ?? "");
      if (/cannot find the file|找不到指定的文件|系统找不到指定的路径|does not exist|不存在/i.test(combined) || error?.code === 1) {
        return {
          supported: true,
          enabled: false,
          platform: "win32",
          mechanism: "windows-task-scheduler",
          taskName,
        };
      }
      return {
        supported: true,
        enabled: false,
        platform: "win32",
        mechanism: "windows-task-scheduler",
        taskName,
        error: "AUTOSTART_INSPECT_FAILED",
      };
    }
  }

  if (platform === "darwin") {
    const plist = macPlistPath(homeDir);
    return {
      supported: true,
      enabled: existsSync(plist),
      platform: "darwin",
      mechanism: "macos-launch-agent",
      taskName: MACOS_LAUNCH_AGENT_LABEL,
    };
  }

  if (platform === "linux") {
    const unit = linuxUnitPath(homeDir);
    if (!existsSync(unit)) {
      return {
        supported: true,
        enabled: false,
        platform: "linux",
        mechanism: "linux-systemd-user",
        taskName: LINUX_SYSTEMD_UNIT,
      };
    }
    try {
      const { stdout } = await runExecFile(
        execFileImpl,
        "systemctl",
        ["--user", "is-enabled", LINUX_SYSTEMD_UNIT],
        { timeout: AUTOSTART_TIMEOUT_MS, encoding: "utf8" },
      );
      return {
        supported: true,
        enabled: String(stdout).trim() === "enabled",
        platform: "linux",
        mechanism: "linux-systemd-user",
        taskName: LINUX_SYSTEMD_UNIT,
      };
    } catch {
      return {
        supported: true,
        enabled: false,
        platform: "linux",
        mechanism: "linux-systemd-user",
        taskName: LINUX_SYSTEMD_UNIT,
      };
    }
  }

  return {
    supported: false,
    enabled: false,
    platform,
    mechanism: "unsupported",
  };
}

export async function applyAutostart({
  enabled,
  configPath,
  stateDir,
  platform = process.platform,
  execFileImpl = execFile,
  homeDir = homedir(),
  nodeExe = process.execPath,
  runnerPath = DEFAULT_AUTOSTART_RUNNER,
  taskName = WINDOWS_TASK_NAME,
} = {}) {
  if (typeof enabled !== "boolean") {
    throw new RangeError("Autostart enabled flag must be boolean");
  }
  const safeConfig = assertSafePath(configPath, "config path");
  if (!existsSync(safeConfig)) {
    return {
      applied: false,
      error: "CONFIG_PATH_UNAVAILABLE",
      autostart: await inspectAutostart({ configPath: safeConfig, stateDir, platform, execFileImpl, homeDir, taskName }),
    };
  }

  if (platform === "win32") {
    const vbsPath = windowsVbsPath(stateDir, safeConfig);
    if (enabled) {
      await mkdir(dirname(vbsPath), { recursive: true });
      const vbsContent = buildWindowsVbsLauncher({ nodeExe, runnerPath, configPath: safeConfig });
      // UTF-16LE with BOM ensures wscript.exe preserves non-ASCII user directory paths.
      await writeFile(vbsPath, Buffer.concat([Buffer.from([0xff, 0xfe]), Buffer.from(vbsContent, "utf16le")]));
      const xmlPath = join(tmpdir(), `${taskName}-${process.pid}-${Date.now()}.xml`);
      const xmlContent = buildWindowsTaskXml({ vbsPath, taskName });
      try {
        // Windows schtasks /xml expects UTF-16LE with BOM.
        await writeFile(xmlPath, Buffer.concat([Buffer.from([0xff, 0xfe]), Buffer.from(xmlContent, "utf16le")]));
        await runExecFile(
          execFileImpl,
          "schtasks.exe",
          ["/create", "/tn", taskName, "/xml", xmlPath, "/f"],
          { timeout: AUTOSTART_TIMEOUT_MS, windowsHide: true, encoding: "buffer" },
        );
      } finally {
        await rm(xmlPath, { force: true }).catch(() => {});
      }
    } else {
      try {
        await runExecFile(
          execFileImpl,
          "schtasks.exe",
          ["/delete", "/tn", taskName, "/f"],
          { timeout: AUTOSTART_TIMEOUT_MS, windowsHide: true, encoding: "buffer" },
        );
      } catch (error) {
        const combined = decodeConsoleOutput(error?.stderr) + "\n" + decodeConsoleOutput(error?.stdout) + "\n" + (error?.message ?? "");
        if (!/cannot find the file|找不到指定的文件|does not exist|不存在/i.test(combined) && error?.code !== 1) {
          throw error;
        }
      }
      await rm(vbsPath, { force: true }).catch(() => {});
    }

    const autostart = await inspectAutostart({ configPath: safeConfig, stateDir, platform, execFileImpl, homeDir, taskName });
    return { applied: autostart.enabled === enabled, autostart };
  }

  if (platform === "darwin") {
    const plist = macPlistPath(homeDir);
    if (enabled) {
      await mkdir(dirname(plist), { recursive: true });
      await writeFile(plist, buildMacLaunchAgentPlist({ nodeExe, runnerPath, configPath: safeConfig }), "utf8");
      await runExecFile(execFileImpl, "launchctl", ["load", "-w", plist], { timeout: AUTOSTART_TIMEOUT_MS }).catch(() => {});
    } else {
      await runExecFile(execFileImpl, "launchctl", ["unload", "-w", plist], { timeout: AUTOSTART_TIMEOUT_MS }).catch(() => {});
      await rm(plist, { force: true }).catch(() => {});
    }
    const autostart = await inspectAutostart({ configPath: safeConfig, stateDir, platform, execFileImpl, homeDir, taskName });
    return { applied: autostart.enabled === enabled, autostart };
  }

  if (platform === "linux") {
    const unit = linuxUnitPath(homeDir);
    if (enabled) {
      await mkdir(dirname(unit), { recursive: true });
      await writeFile(unit, buildLinuxSystemdUnit({ nodeExe, runnerPath, configPath: safeConfig }), "utf8");
      await runExecFile(execFileImpl, "systemctl", ["--user", "daemon-reload"], { timeout: AUTOSTART_TIMEOUT_MS });
      await runExecFile(execFileImpl, "systemctl", ["--user", "enable", LINUX_SYSTEMD_UNIT], { timeout: AUTOSTART_TIMEOUT_MS });
    } else {
      await runExecFile(execFileImpl, "systemctl", ["--user", "disable", LINUX_SYSTEMD_UNIT], { timeout: AUTOSTART_TIMEOUT_MS }).catch(() => {});
      await rm(unit, { force: true }).catch(() => {});
      await runExecFile(execFileImpl, "systemctl", ["--user", "daemon-reload"], { timeout: AUTOSTART_TIMEOUT_MS }).catch(() => {});
    }
    const autostart = await inspectAutostart({ configPath: safeConfig, stateDir, platform, execFileImpl, homeDir, taskName });
    return { applied: autostart.enabled === enabled, autostart };
  }

  return {
    applied: false,
    error: "AUTOSTART_UNSUPPORTED",
    autostart: await inspectAutostart({ configPath: safeConfig, stateDir, platform, execFileImpl, homeDir, taskName }),
  };
}
