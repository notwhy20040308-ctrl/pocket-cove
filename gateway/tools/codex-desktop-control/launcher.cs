using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Runtime.InteropServices;
using System.Text;
using System.Threading.Tasks;

static class CodexRelay {
    const string PackageFamily = "OpenAI.Codex_2p2nqsd0c76g0";

    [DllImport("kernel32.dll", CharSet = CharSet.Unicode)]
    static extern int GetPackagesByPackageFamily(
        string packageFamilyName,
        ref uint count,
        IntPtr[] packageFullNames,
        ref uint bufferLength,
        IntPtr buffer);

    [DllImport("kernel32.dll", CharSet = CharSet.Unicode)]
    static extern int GetPackagePathByFullName(
        string packageFullName,
        ref uint pathLength,
        StringBuilder path);

    static string Argument(string value) {
        var text = new StringBuilder("\"");
        int backslashes = 0;
        foreach (char c in value) {
            if (c == '\\') { backslashes++; continue; }
            if (c == '"') text.Append('\\', backslashes * 2 + 1);
            else text.Append('\\', backslashes);
            backslashes = 0;
            text.Append(c);
        }
        return text.Append('\\', backslashes * 2).Append('"').ToString();
    }

    static bool IsBridgeControl(string[] args) {
        if (Array.IndexOf(args, "app-server") < 0) return false;
        foreach (string arg in args) {
            if (arg == "daemon" || arg == "proxy" || arg == "help" ||
                arg == "generate-ts" || arg == "generate-json-schema" ||
                arg == "-h" || arg == "--help" ||
                arg == "--print-startup-config" || arg == "--startup-oauth" ||
                arg == "--startup-sign-out") {
                return false;
            }
        }
        return true;
    }

    static bool SamePath(string a, string b) {
        if (string.IsNullOrEmpty(a) || string.IsNullOrEmpty(b)) return false;
        try {
            return string.Equals(Path.GetFullPath(a), Path.GetFullPath(b), StringComparison.OrdinalIgnoreCase);
        } catch (Exception) {
            return string.Equals(a, b, StringComparison.OrdinalIgnoreCase);
        }
    }

    static string ParseJsonString(string json, ref int pos) {
        if (pos >= json.Length || json[pos] != '"') return null;
        pos++;
        var sb = new StringBuilder();
        while (pos < json.Length) {
            char c = json[pos++];
            if (c == '"') return sb.ToString();
            if (c == '\\' && pos < json.Length) {
                char esc = json[pos++];
                switch (esc) {
                    case '"': sb.Append('"'); break;
                    case '\\': sb.Append('\\'); break;
                    case '/': sb.Append('/'); break;
                    case 'b': sb.Append('\b'); break;
                    case 'f': sb.Append('\f'); break;
                    case 'n': sb.Append('\n'); break;
                    case 'r': sb.Append('\r'); break;
                    case 't': sb.Append('\t'); break;
                    case 'u':
                        if (pos + 4 <= json.Length) {
                            int code;
                            if (int.TryParse(json.Substring(pos, 4), System.Globalization.NumberStyles.HexNumber,
                                System.Globalization.CultureInfo.InvariantCulture, out code)) {
                                sb.Append((char)code);
                                pos += 4;
                            }
                        }
                        break;
                    default: sb.Append(esc); break;
                }
            } else {
                sb.Append(c);
            }
        }
        return null;
    }

    static Dictionary<string, string> ReadDesktopConfig(string baseDir) {
        var result = new Dictionary<string, string>(StringComparer.Ordinal);
        try {
            string path = Path.Combine(baseDir, "desktop.json");
            if (!File.Exists(path)) return result;
            string json = File.ReadAllText(path, Encoding.UTF8);
            if (json.Length > 0 && json[0] == '\uFEFF') json = json.Substring(1);
            int i = 0;
            int depth = 0;
            while (i < json.Length) {
                char ch = json[i];
                if (ch == '{') { depth++; i++; continue; }
                if (ch == '}') { depth--; i++; continue; }
                if (ch == '"') {
                    string tok = ParseJsonString(json, ref i);
                    if (tok == null) break;
                    if (depth == 1) {
                        while (i < json.Length && char.IsWhiteSpace(json[i])) i++;
                        if (i < json.Length && json[i] == ':') {
                            i++;
                            while (i < json.Length && char.IsWhiteSpace(json[i])) i++;
                            if (i < json.Length && json[i] == '"') {
                                string val = ParseJsonString(json, ref i);
                                if (val != null) result[tok] = val;
                            }
                        }
                    }
                    continue;
                }
                i++;
            }
        } catch (Exception) {}
        return result;
    }

    static string ConfigValue(Dictionary<string, string> cfg, string key) {
        string val;
        return cfg.TryGetValue(key, out val) ? val : null;
    }

    static long[] ParsePackageVersion(string fullName) {
        if (string.IsNullOrEmpty(fullName)) return new long[] { 0, 0, 0, 0 };
        string[] parts = fullName.Split('_');
        if (parts.Length < 2) return new long[] { 0, 0, 0, 0 };
        string[] nums = parts[1].Split('.');
        if (nums.Length != 4) return new long[] { 0, 0, 0, 0 };
        long[] ver = new long[4];
        for (int i = 0; i < 4; i++) {
            if (!long.TryParse(nums[i], out ver[i])) return new long[] { 0, 0, 0, 0 };
        }
        return ver;
    }

    static int CompareVersionsDesc(string a, string b) {
        long[] va = ParsePackageVersion(a);
        long[] vb = ParsePackageVersion(b);
        for (int i = 0; i < 4; i++) {
            int cmp = vb[i].CompareTo(va[i]);
            if (cmp != 0) return cmp;
        }
        return string.CompareOrdinal(b, a);
    }

    static string FindInstalledMsixCodexCli(string selfPath) {
        IntPtr buffer = IntPtr.Zero;
        try {
            uint count = 0;
            uint bufLen = 0;
            int rc = GetPackagesByPackageFamily(PackageFamily, ref count, null, ref bufLen, IntPtr.Zero);
            if (rc != 122 || count == 0 || bufLen == 0) return null;
            IntPtr[] ptrs = new IntPtr[count];
            buffer = Marshal.AllocHGlobal((int)(bufLen * 2));
            rc = GetPackagesByPackageFamily(PackageFamily, ref count, ptrs, ref bufLen, buffer);
            if (rc != 0 || count == 0) return null;
            var names = new List<string>((int)count);
            for (int i = 0; i < count; i++) {
                if (ptrs[i] != IntPtr.Zero) {
                    string name = Marshal.PtrToStringUni(ptrs[i]);
                    if (!string.IsNullOrEmpty(name)) names.Add(name);
                }
            }
            names.Sort(CompareVersionsDesc);
            foreach (string pkg in names) {
                uint pathLen = 0;
                if (GetPackagePathByFullName(pkg, ref pathLen, null) != 122 || pathLen == 0) continue;
                var sb = new StringBuilder((int)pathLen);
                if (GetPackagePathByFullName(pkg, ref pathLen, sb) == 0) {
                    string candidate = Path.Combine(sb.ToString(), "app", "resources", "codex.exe");
                    if (File.Exists(candidate) && !SamePath(candidate, selfPath)) return candidate;
                }
            }
        } catch (Exception) {
        } finally {
            if (buffer != IntPtr.Zero) Marshal.FreeHGlobal(buffer);
        }
        return null;
    }

    static bool IsMsixCodexPath(string path) {
        return !string.IsNullOrEmpty(path) &&
            path.IndexOf("OpenAI.Codex_", StringComparison.OrdinalIgnoreCase) >= 0;
    }

    static string ResolveCodexExecutable(string configured, Dictionary<string, string> cfg, string selfPath) {
        if (!string.IsNullOrEmpty(configured) && File.Exists(configured) && !SamePath(configured, selfPath)) {
            return configured;
        }
        bool preferMsix = string.IsNullOrEmpty(configured)
            ? (IsMsixCodexPath(ConfigValue(cfg, "desktopExe")) || IsMsixCodexPath(ConfigValue(cfg, "codexExe")) || cfg.Count == 0)
            : IsMsixCodexPath(configured);
        if (preferMsix) {
            string msixCli = FindInstalledMsixCodexCli(selfPath);
            if (!string.IsNullOrEmpty(msixCli)) return msixCli;
        }
        if (string.IsNullOrEmpty(configured)) {
            string cfgCli = ConfigValue(cfg, "codexExe");
            if (!string.IsNullOrEmpty(cfgCli) && File.Exists(cfgCli) && !SamePath(cfgCli, selfPath)) {
                return cfgCli;
            }
        }
        try {
            string localAppData = Environment.GetEnvironmentVariable("LOCALAPPDATA");
            if (string.IsNullOrEmpty(localAppData)) {
                localAppData = Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData);
            }
            if (!string.IsNullOrEmpty(localAppData)) {
                string cacheRoot = Path.Combine(localAppData, "OpenAI", "Codex", "bin");
                if (Directory.Exists(cacheRoot)) {
                    string best = null;
                    DateTime bestTime = DateTime.MinValue;
                    foreach (string dir in Directory.GetDirectories(cacheRoot)) {
                        string candidate = Path.Combine(dir, "codex.exe");
                        if (File.Exists(candidate) && !SamePath(candidate, selfPath)) {
                            DateTime mtime = File.GetLastWriteTimeUtc(candidate);
                            if (mtime >= bestTime) {
                                bestTime = mtime;
                                best = candidate;
                            }
                        }
                    }
                    if (!string.IsNullOrEmpty(best)) return best;
                }
            }
        } catch (Exception) {}
        return configured;
    }

    static void PumpBytes(Stream input, Stream output) {
        byte[] buffer = new byte[8192];
        int read;
        while ((read = input.Read(buffer, 0, buffer.Length)) > 0) {
            output.Write(buffer, 0, read);
            output.Flush();
        }
    }

    static string EnvOrFallback(string envName, string fallback) {
        string value = Environment.GetEnvironmentVariable(envName);
        return !string.IsNullOrEmpty(value) ? value : fallback;
    }

    static int Main(string[] args) {
        string baseDir = AppDomain.CurrentDomain.BaseDirectory.TrimEnd('\\', '/');
        string selfPath = Process.GetCurrentProcess().MainModule.FileName;
        var cfg = ReadDesktopConfig(baseDir);

        string configuredCodex = Environment.GetEnvironmentVariable("POCKET_PROBE_CODEX");
        string real = ResolveCodexExecutable(configuredCodex, cfg, selfPath);
        if (string.IsNullOrEmpty(real) || !File.Exists(real) || SamePath(real, selfPath)) return 2;

        string node = EnvOrFallback("POCKET_PROBE_NODE", ConfigValue(cfg, "nodeExe"));
        string mode = EnvOrFallback("POCKET_PROBE_MODE", "desktop");
        string root = EnvOrFallback("POCKET_PROBE_ROOT", baseDir);
        string brokerModule = EnvOrFallback("POCKET_PROBE_MODULE", ConfigValue(cfg, "broker"));
        string gatewayConfig = EnvOrFallback("POCKET_PROBE_GATEWAY_CONFIG", ConfigValue(cfg, "gatewayConfig"));
        string codexHome = EnvOrFallback("CODEX_HOME", ConfigValue(cfg, "codexHome"));
        string entry = Path.Combine(baseDir, "broker-entry.mjs");

        bool control = IsBridgeControl(args);
        if (control && (string.IsNullOrEmpty(node) || !File.Exists(node) || !File.Exists(entry) ||
            (string.IsNullOrEmpty(brokerModule) && string.IsNullOrEmpty(gatewayConfig)))) {
            // Fail open directly to real codex.exe so Codex Desktop can never be bricked by a missing bridge asset.
            control = false;
        }

        var start = new ProcessStartInfo {
            FileName = control ? node : real,
            Arguments = (control ? Argument(entry) + " " : "") + String.Join(" ", Array.ConvertAll(args, Argument)),
            UseShellExecute = false,
            CreateNoWindow = true,
            RedirectStandardInput = true,
            RedirectStandardOutput = true,
            RedirectStandardError = true
        };
        start.EnvironmentVariables.Remove("CODEX_CLI_PATH");
        if (control) {
            start.EnvironmentVariables["POCKET_PROBE_CODEX"] = real;
            start.EnvironmentVariables["POCKET_PROBE_MODE"] = mode;
            start.EnvironmentVariables["POCKET_PROBE_ROOT"] = root;
            start.EnvironmentVariables["POCKET_PROBE_NODE"] = node;
            if (!string.IsNullOrEmpty(brokerModule)) start.EnvironmentVariables["POCKET_PROBE_MODULE"] = brokerModule;
            if (!string.IsNullOrEmpty(gatewayConfig)) start.EnvironmentVariables["POCKET_PROBE_GATEWAY_CONFIG"] = gatewayConfig;
            if (!string.IsNullOrEmpty(codexHome)) start.EnvironmentVariables["CODEX_HOME"] = codexHome;
        }

        using (var child = Process.Start(start)) {
            if (child == null) return 2;
            Task.Run(() => {
                try { PumpBytes(Console.OpenStandardInput(), child.StandardInput.BaseStream); }
                catch (IOException) {}
                catch (ObjectDisposedException) {}
                finally {
                    try { child.StandardInput.Close(); } catch (Exception) {}
                }
            });
            var output = Task.Run(() => {
                try { PumpBytes(child.StandardOutput.BaseStream, Console.OpenStandardOutput()); }
                catch (IOException) {}
                catch (ObjectDisposedException) {}
            });
            var error = Task.Run(() => {
                try { PumpBytes(child.StandardError.BaseStream, Console.OpenStandardError()); }
                catch (IOException) {}
                catch (ObjectDisposedException) {}
            });
            child.WaitForExit();
            Task.WaitAll(output, error);
            return child.ExitCode;
        }
    }
}
