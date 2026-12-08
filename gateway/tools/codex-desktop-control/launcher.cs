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

    static void Pump(Stream input, Stream output) {
        var utf8 = new UTF8Encoding(false);
        var reader = new StreamReader(input, utf8, false, 1024, true);
        var writer = new StreamWriter(output, utf8, 1024, true) { AutoFlush = true, NewLine = "\n" };
        string line;
        while ((line = reader.ReadLine()) != null) writer.WriteLine(line);
    }

    static int Main(string[] args) {
        string real = Environment.GetEnvironmentVariable("POCKET_PROBE_CODEX");
        string node = Environment.GetEnvironmentVariable("POCKET_PROBE_NODE");
        bool control = Array.IndexOf(args, "app-server") >= 0 &&
            Array.IndexOf(args, "daemon") < 0 && Array.IndexOf(args, "proxy") < 0;
        string module = Path.Combine(AppDomain.CurrentDomain.BaseDirectory, "broker-entry.mjs");
        if (!File.Exists(real) || (control && (!File.Exists(node) || !File.Exists(module)))) return 2;
        var start = new ProcessStartInfo {
            FileName = control ? node : real,
            Arguments = (control ? Argument(module) + " " : "") + String.Join(" ", Array.ConvertAll(args, Argument)),
            UseShellExecute = false,
            CreateNoWindow = true,
            RedirectStandardInput = true,
            RedirectStandardOutput = true,
            RedirectStandardError = true
        };
        using (var child = Process.Start(start)) {
            Task.Run(() => {
                try { Pump(Console.OpenStandardInput(), child.StandardInput.BaseStream); }
                catch (IOException) {}
                finally { child.StandardInput.Close(); }
            });
            var output = Task.Run(() => Pump(child.StandardOutput.BaseStream, Console.OpenStandardOutput()));
            var error = Task.Run(() => Pump(child.StandardError.BaseStream, Console.OpenStandardError()));
            child.WaitForExit();
            Task.WaitAll(output, error);
            return child.ExitCode;
        }
    }
}
