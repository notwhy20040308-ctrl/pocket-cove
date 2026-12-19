using System;
using System.Diagnostics;
using System.IO;
using System.Text;
using System.Threading.Tasks;

static class CodexRelay {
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

    static string ResolveCodexExecutable(string configured) {
        if (!string.IsNullOrEmpty(configured) && File.Exists(configured)) return configured;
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
                        if (File.Exists(candidate)) {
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

    static int Main(string[] args) {
        string configured = Environment.GetEnvironmentVariable("POCKET_PROBE_CODEX");
        string real = ResolveCodexExecutable(configured);
        string node = Environment.GetEnvironmentVariable("POCKET_PROBE_NODE");
        bool control = IsBridgeControl(args);
        string module = Path.Combine(AppDomain.CurrentDomain.BaseDirectory, "broker-entry.mjs");
        if (string.IsNullOrEmpty(real) || !File.Exists(real) ||
            (control && (string.IsNullOrEmpty(node) || !File.Exists(node) || !File.Exists(module)))) return 2;
        var start = new ProcessStartInfo {
            FileName = control ? node : real,
            Arguments = (control ? Argument(module) + " " : "") + String.Join(" ", Array.ConvertAll(args, Argument)),
            UseShellExecute = false,
            CreateNoWindow = true,
            RedirectStandardInput = true,
            RedirectStandardOutput = true,
            RedirectStandardError = true
        };
        if (control && !string.Equals(real, configured, StringComparison.OrdinalIgnoreCase)) {
            start.EnvironmentVariables["POCKET_PROBE_CODEX"] = real;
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
