using System.Text;

namespace AngiTQToolbox.Core.Tools;

public sealed record TroubleshootLogEntry(DateTime Timestamp, string Level, string Category, string Message)
{
    public string Formatted => $"[{Timestamp:HH:mm:ss}] [{Level}] [{Category}] {Message}";
}

public static class TroubleshootLogEngine
{
    private const int MaxEntries = 1000;
    private static readonly object LockObj = new();
    private static readonly LinkedList<TroubleshootLogEntry> Entries = new();

    public static string LogFilePath
    {
        get
        {
            string baseDir = Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData);
            if (string.IsNullOrWhiteSpace(baseDir)) baseDir = Path.GetTempPath();
            string dir = Path.Combine(baseDir, "AngiTQToolbox", "logs");
            Directory.CreateDirectory(dir);
            return Path.Combine(dir, "latest.log");
        }
    }

    public static void Info(string category, string message) => Append("INFO", category, message);
    public static void Warn(string category, string message) => Append("WARN", category, message);
    public static void Error(string category, string message) => Append("ERROR", category, message);

    public static void Append(string level, string category, string message)
    {
        if (string.IsNullOrWhiteSpace(message)) return;
        var entry = new TroubleshootLogEntry(DateTime.Now, level, category, message.Trim());
        lock (LockObj)
        {
            Entries.AddLast(entry);
            while (Entries.Count > MaxEntries) Entries.RemoveFirst();
            try
            {
                string path = LogFilePath;
                if (File.Exists(path) && new FileInfo(path).Length > 2 * 1024 * 1024)
                {
                    string prev = path + ".old";
                    if (File.Exists(prev)) File.Delete(prev);
                    File.Move(path, prev, overwrite: true);
                }
                File.AppendAllText(path, entry.Formatted + Environment.NewLine, Encoding.UTF8);
            }
            catch { }
        }
    }

    public static List<TroubleshootLogEntry> GetEntries()
    {
        lock (LockObj) { return [.. Entries]; }
    }

    public static string FormatAllText()
    {
        var list = GetEntries();
        if (list.Count == 0) return "暂无运行排查日志。";
        var sb = new StringBuilder(list.Count * 80);
        sb.AppendLine($"=== AngiTQ工具箱 Windows 排查日志 (共 {list.Count} 条) ===");
        foreach (var e in list) sb.AppendLine(e.Formatted);
        return sb.ToString();
    }

    public static void Clear()
    {
        lock (LockObj)
        {
            Entries.Clear();
            try { string path = LogFilePath; if (File.Exists(path)) File.WriteAllText(path, string.Empty, Encoding.UTF8); } catch { }
        }
    }

    public static void ExportToFile(string destPath)
    {
        string? dir = Path.GetDirectoryName(destPath);
        if (!string.IsNullOrEmpty(dir)) Directory.CreateDirectory(dir);
        File.WriteAllText(destPath, FormatAllText(), Encoding.UTF8);
    }
}
