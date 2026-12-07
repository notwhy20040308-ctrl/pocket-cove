export const shellTools = new Set(["exec_command", "shell_command", "shell", "run_command", "commandExecution"]);

const sensitive = /(?:password|passwd|credential|secret|token|bearer|authorization|(?:api|app)[_-]?key|private[_-]?key|id_(?:rsa|ed25519)|\.(?:pem|p12|pfx|key)\b|(?:^|[\\/])\.env(?:\.|[\\/]|$)|\b(?:sk-|gh[pousr]_|AKIA)[\w-]{6,}|[a-f0-9]{24,}|[A-Za-z0-9_-]{48,})/i;
const dynamic = /[%!$\x60\x00-\x1f]/;
export function fileLabel(path) {
  if (typeof path !== "string" || path.length > 500 || sensitive.test(path) || dynamic.test(path) || /:\/\/|[?*=]/.test(path)) return;
  const file = path.split(/[\\/]/).at(-1);
  if (file && file !== "." && file !== ".." && /^[\p{L}\p{N} ._()&+-]{1,56}$/u.test(file)) return file;
}

export function searchLabel(query) {
  if (typeof query === "string" && /^[\p{L}\p{N}_. -]{1,44}$/u.test(query) && !sensitive.test(query)) return "“" + query + "”";
}

export const summary = (toolKind, label, target) => ({
  toolKind, target, detailSummary: target ? label + " · " + target : label,
});

// Keep quoted operators inside their argument. Parse only the shell syntax used to
// name an invocation; expansions, groups and redirection targets are never evaluated.
function segments(source) {
  const commands = [];
  let words = [], word = "", quoted = "", hasWord = false, condition = "";
  function endWord() {
    if (hasWord) words.push(word);
    word = ""; hasWord = false;
  }
  function endCommand(next) {
    endWord();
    if (words.length) commands.push({ words, condition });
    words = []; condition = next;
  }
  for (let i = 0; i < source.length; i++) {
    const c = source[i], n = source[i + 1];
    if (quoted) {
      if (c === quoted) quoted = "";
      else if (c === "\\" && quoted === '"' && n === '"') { word += n; i++; }
      else word += c;
    } else if (c === '"' || c === "'") { quoted = c; hasWord = true; }
    else if (c === "^" && n) { word += n; hasWord = true; i++; }
    else if (c === "\\" && n && /[&|;]/.test(n)) { word += n; hasWord = true; i++; }
    else if (c === "&" || c === "|") {
      const sep = n === c ? c + c : c;
      if (n === c) i++;
      endCommand(sep);
    } else if (c === "\n" || c === "\r") endCommand("");
    else if (/\s/.test(c)) endWord();
    else if (c === ">" || c === "<") {
      // Only discard known CMD output sinks. Other redirects are not file reads.
      const sink = /^(?:>>?\s*nul|>&[12])(?=\s|[&|]|$)/i.exec(source.slice(i));
      if (!sink) return;
      if (/^[12]$/.test(word)) { word = ""; hasWord = false; }
      endWord(); i += sink[0].length - 1;
    } else if (c === "(" || c === ")" || c === ";" || c === "\x60") return;
    else { word += c; hasWord = true; }
    if (commands.length > 48) return;
  }
  if (quoted) return;
  endCommand("");
  return commands;
}

const gitActions = { log: "查看提交记录", status: "查看工作区状态", diff: "查看代码差异",
  show: "查看提交内容", branch: "查看或管理分支", fetch: "获取远端更新", add: "暂存改动", commit: "提交改动" };
const searchOptions = new Set(["-g", "--glob", "-t", "--type", "-T", "--type-not", "-A", "-B", "-C", "-m"]);
function searchTarget(args) {
  let explicit = false;
  for (let i = 0; i < args.length; i++) {
    if (args[i] === "--") return explicit ? undefined : searchLabel(args[i + 1]);
    if (args[i] === "-e" || args[i] === "--regexp") {
      explicit = true;
      const label = searchLabel(args[++i]);
      if (label) return label;
    } else if (searchOptions.has(args[i])) i++;
    else if (!explicit && !args[i].startsWith("-")) return searchLabel(args[i]);
  }
}

function describe([executable, ...args]) {
  const program = executable?.replace(/^@/, "").split(/[\\/]/).at(-1)?.toLowerCase().replace(/\.exe$/, "");
  const code = args[0];
  switch (program) {
    case "chcp":
      if (!args.length) return summary("command", "查看命令行编码");
      if (args.length === 1 && /^\d{1,5}$/.test(code)) {
        return summary("command", "切换命令行编码", code === "65001" ? "UTF-8" : code);
      }
      break;
    case "cd": case "chdir": return summary("command", args.length ? "切换工作目录" : "查看工作目录");
    case "dir": case "ls": return summary("command", "列出目录");
    case "git": {
      let i = 0;
      while (args[i] === "-C" || args[i] === "-c") i += 2;
      const verb = args[i];
      if (verb === "worktree" && args[i + 1] === "list") return summary("command", "列出 Git 工作树");
      const paths = args.indexOf("--", i + 1);
      const target = paths >= 0 && args.length === paths + 2 ? fileLabel(args[paths + 1]) : undefined;
      return summary("command", Object.hasOwn(gitActions, verb) ? gitActions[verb] : "运行 Git 命令", target);
    }
    case "type": case "cat": case "get-content":
      return summary("read", "读取", fileLabel(args.find(value => !value.startsWith("-"))));
    case "rg": case "grep": case "findstr":
      if (args.includes("--files")) return summary("search", "查找文件");
      return summary("search", code === "-v" && program !== "findstr" ? "排除匹配行" : "搜索",
        args.some(arg => sensitive.test(arg)) ? undefined : searchTarget(args));
    case "node":
      if (code === "--test") return summary("command", "命令", "node --test");
      return summary("command", "运行 Node 脚本", /\.[cm]?js$/i.test(code) ? fileLabel(code) : undefined);
    case "py": case "python": case "python3":
      if (args.includes("-c")) return summary("command", "运行 Python 内联代码");
      return summary("command", "运行 Python 脚本", /\.py$/i.test(code) && !args.some(a => sensitive.test(a)) ? fileLabel(code) : undefined);
    case "pytest": return summary("command", "运行 Python 测试");
    case "gradlew": case "gradlew.bat": return summary("command", "运行 Android 构建或测试");
    case "npm": case "npm.cmd": return summary("command", code === "test" ? "运行 npm 测试" : "运行 npm 命令");
    case "adb": case "apksigner": return summary("command", "检查 Android 设备或安装包");
    case "curl": return summary("command", "发送 HTTP 请求");
    case "echo": return summary("command", "输出文本");
  }
  return summary("command", "运行本机命令");
}

// CMD's Python -c form may contain parentheses the shell tokenizer can't
// attribute. The executable and invocation mode are still explicit.
function inlinePython(source) {
  if (typeof source !== "string" || source.length > 32768) return false;
  const match = /^\s*@?(?:"([^"\r\n]+)"|([^\s&|><()";]+))\s+(?:(?:-[BEIsSu]|-X\s+[\w.-]+)\s+)*-c(?=\s|$)/i.exec(source);
  const executable = (match?.[1] ?? match?.[2])?.split(/[\\/]/).at(-1);
  return /^(?:py|python(?:3(?:\.\d+)?)?)(?:\.exe)?$/i.test(executable ?? "");
}

export function commandSummary(source) {
  const parsed = source.length <= 32768 && segments(source.trim());
  if (!parsed?.length) return summary("command", inlinePython(source) ? "运行 Python 内联代码" : "运行本机命令");
  const actions = parsed.map(({ words, condition }) => ({ action: describe(words), condition }));
  // Drop leading setup only on a success/sequence path, never across || or a pipe.
  let start = 0;
  while (start + 1 < actions.length && ["&&", "&", ""].includes(actions[start + 1].condition) &&
      ["切换命令行编码", "切换工作目录"].some(label => actions[start].action.detailSummary.startsWith(label))) start++;
  const first = actions[start].action;
  if (start + 1 === actions.length) return first;
  let label = first.detailSummary;
  for (const { action, condition } of actions.slice(start + 1, start + 3)) {
    const joiner = condition === "||" ? "，失败时" : condition === "&&" ? "，成功后" : condition === "|" ? "，管道至" : "，再";
    label += joiner + action.detailSummary;
  }
  return summary("command", label.length > 70 ? label.slice(0, 69) + "…" : label + (actions.length - start > 3 ? "…" : ""));
}

const childPrograms = new Set(["type", "cat", "get-content", "rg", "grep", "findstr", "git", "node",
  "py", "python", "python3", "pytest", "gradlew", "gradlew.bat", "npm", "npm.cmd", "adb", "curl", "ls", "dir", "echo"]);
const gitReadVerbs = new Set(["rev-parse", "ls-files", "worktree", "rev-list", "status", "diff", "log", "show", "branch"]);

export function commandReceipt(argv) {
  if (!Array.isArray(argv) || !argv.length || argv.length > 128 || !argv.every(arg => typeof arg === "string")) return {};
  const shell = argv[0].split(/[\\/]/).at(-1).toLowerCase();
  const wrapped = /^(?:\/c|\/k|-c|-lc|-command)$/i.test(argv.at(-2)) &&
    /^(?:cmd(?:\.exe)?|bash|sh|zsh|pwsh(?:\.exe)?|powershell(?:\.exe)?)$/.test(shell);
  const source = wrapped ? argv.at(-1) : argv.join(" ");
  const parts = wrapped ? source.length <= 32768 && segments(source) : [{ words: argv }];
  if (!parts?.length) return inlinePython(source) ? { command: "python -c" } : {};
  let target;
  const labels = parts.slice(0, 5).map(({ words: [executable, ...args] }) => {
    const program = executable.replace(/^@/, "").split(/[\\/]/).at(-1).toLowerCase().replace(/\.exe$/, "");
    if (program === "git") {
      let i = 0;
      while (args[i] === "-C" || args[i] === "-c") {
        if (args[i] === "-C") target ??= fileLabel(args[i + 1]);
        i += 2;
      }
      const verb = args[i];
      if (verb === "rev-parse" && args[i + 1] === "HEAD") return "git rev-parse HEAD";
      if (verb === "ls-files" && args.length === i + 2) target ??= fileLabel(args[i + 1]);
      return gitReadVerbs.has(verb) ? "git " + verb : "git";
    }
    if (["py", "python", "python3"].includes(program) && args.includes("-c")) return "python -c";
    if (["type", "cat", "get-content"].includes(program) && args.length === 1) target ??= fileLabel(args[0]);
    if (["rg", "grep", "findstr", "node", "py", "python", "python3"].includes(program) &&
        /[\\/]/.test(args.at(-1) ?? "")) target ??= fileLabel(args.at(-1));
    return childPrograms.has(program) ? program : "命令";
  });
  return { command: labels.join(" · ") + (parts.length > labels.length ? "…" : ""), target };
}
