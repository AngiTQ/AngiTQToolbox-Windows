using System.Diagnostics;
using System.Text.Json;
using AngiTQToolbox.Core.Archive;

namespace AngiTQToolbox.Core.Tools;

public sealed record BiliCacheTask(
    string Id,
    string Title,
    string VideoM4sPath,
    string AudioM4sPath,
    string SourceFolder,
    long TotalBytes);

public static class BiliMergeEngine
{
    public static List<string> GetSuggestedCacheDirs()
    {
        var dirs = new List<string>();
        string user = Environment.GetFolderPath(Environment.SpecialFolder.UserProfile);
        string[] candidates =
        [
            Path.Combine(user, "Videos", "bilibili"),
            Path.Combine(user, "Downloads"),
            Path.Combine(user, "Desktop"),
            @"D:\Videos\bilibili",
            @"D:\bilibili"
        ];
        foreach (string c in candidates)
            if (Directory.Exists(c) && !dirs.Contains(c, StringComparer.OrdinalIgnoreCase))
                dirs.Add(c);
        return dirs;
    }

    public static List<BiliCacheTask> ScanCacheTasks(string rootDir)
    {
        var tasks = new List<BiliCacheTask>();
        if (!Directory.Exists(rootDir)) return tasks;

        var dirsToInspect = new List<string> { rootDir };
        try
        {
            foreach (string d in Directory.EnumerateDirectories(rootDir, "*", SearchOption.AllDirectories).Take(400))
                dirsToInspect.Add(d);
        }
        catch { }

        var seenPairs = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        foreach (string dir in dirsToInspect)
        {
            try
            {
                var m4sFiles = Directory.EnumerateFiles(dir, "*.m4s")
                    .Select(f => new FileInfo(f))
                    .OrderByDescending(fi => fi.Length)
                    .ToList();
                if (m4sFiles.Count < 2) continue;

                // Identify video & audio m4s (Android: video.m4s/audio.m4s; PC: larger=video, smaller=audio or -30280=audio)
                FileInfo? video = m4sFiles.FirstOrDefault(f => f.Name.Equals("video.m4s", StringComparison.OrdinalIgnoreCase))
                                  ?? m4sFiles.FirstOrDefault(f => !f.Name.Contains("30280") && !f.Name.Contains("30232") && !f.Name.Contains("30216"))
                                  ?? m4sFiles[0];
                FileInfo? audio = m4sFiles.FirstOrDefault(f => f.Name.Equals("audio.m4s", StringComparison.OrdinalIgnoreCase))
                                  ?? m4sFiles.FirstOrDefault(f => f.FullName != video.FullName && (f.Name.Contains("30280") || f.Name.Contains("30232") || f.Name.Contains("30216")))
                                  ?? m4sFiles.FirstOrDefault(f => f.FullName != video.FullName);

                if (audio == null) continue;
                string key = $"{video.FullName}|{audio.FullName}";
                if (!seenPairs.Add(key)) continue;

                string title = TryReadBiliTitle(dir) ?? Path.GetFileName(dir);
                tasks.Add(new BiliCacheTask(
                    Id: key,
                    Title: SanitizeFileName(title),
                    VideoM4sPath: video.FullName,
                    AudioM4sPath: audio.FullName,
                    SourceFolder: dir,
                    TotalBytes: video.Length + audio.Length));
            }
            catch { }
        }
        return tasks;
    }

    private static string? TryReadBiliTitle(string dir)
    {
        foreach (string candidate in new[] { Path.Combine(dir, ".videoInfo"), Path.Combine(dir, "videoInfo.json"), Path.Combine(dir, "entry.json"), Path.Combine(Path.GetDirectoryName(dir) ?? "", "entry.json") })
        {
            if (!File.Exists(candidate)) continue;
            try
            {
                using var doc = JsonDocument.Parse(File.ReadAllText(candidate));
                var root = doc.RootElement;
                if (root.TryGetProperty("title", out var t) && t.ValueKind == JsonValueKind.String && !string.IsNullOrWhiteSpace(t.GetString()))
                    return t.GetString();
                if (root.TryGetProperty("tabName", out var tn) && tn.ValueKind == JsonValueKind.String && !string.IsNullOrWhiteSpace(tn.GetString()))
                    return tn.GetString();
            }
            catch { }
        }
        return null;
    }

    private static string SanitizeFileName(string name)
    {
        char[] invalid = Path.GetInvalidFileNameChars();
        string cleaned = new string(name.Select(c => invalid.Contains(c) ? '_' : c).ToArray()).Trim();
        return string.IsNullOrWhiteSpace(cleaned) ? "bilibili_video" : cleaned;
    }

    public static bool HasPcObfuscatedHeader(string filePath)
    {
        if (!File.Exists(filePath)) return false;
        Span<byte> buf = stackalloc byte[9];
        using var fs = File.OpenRead(filePath);
        int n = fs.Read(buf);
        if (n < 9) return false;
        for (int i = 0; i < 9; i++)
            if (buf[i] != 0x30) return false;
        return true;
    }

    public static string StripObfuscationHeaderIfNeeded(string inputM4s, string tempDir)
    {
        if (!HasPcObfuscatedHeader(inputM4s)) return inputM4s;
        Directory.CreateDirectory(tempDir);
        string cleanPath = Path.Combine(tempDir, $"{Path.GetFileNameWithoutExtension(inputM4s)}_clean.m4s");
        using var src = new FileStream(inputM4s, FileMode.Open, FileAccess.Read, FileShare.Read, 1024 * 1024);
        src.Seek(9, SeekOrigin.Begin);
        using var dst = new FileStream(cleanPath, FileMode.Create, FileAccess.Write, FileShare.None, 1024 * 1024);
        src.CopyTo(dst);
        return cleanPath;
    }

    public static async Task<OperationResult> MergeAsync(
        string videoM4sPath,
        string audioM4sPath,
        string outputMp4Path,
        string? customFfmpeg = null,
        bool deleteSourceAfterMerge = false,
        CancellationToken ct = default)
    {
        string? ffmpeg = FfmpegLocator.Detect(customFfmpeg).ExecutablePath;
        if (string.IsNullOrEmpty(ffmpeg))
            return new OperationResult(false, "未找到 ffmpeg.exe，请在设置或本页指定 FFmpeg 路径");

        string tempDir = Path.Combine(Path.GetTempPath(), $"angitq_bili_{Guid.NewGuid():N}");
        try
        {
            string cleanVideo = await Task.Run(() => StripObfuscationHeaderIfNeeded(videoM4sPath, tempDir), ct);
            string cleanAudio = await Task.Run(() => StripObfuscationHeaderIfNeeded(audioM4sPath, tempDir), ct);
            Directory.CreateDirectory(Path.GetDirectoryName(outputMp4Path) ?? ".");

            var psi = new ProcessStartInfo(ffmpeg)
            {
                UseShellExecute = false,
                CreateNoWindow = true,
                RedirectStandardError = true,
                RedirectStandardOutput = true
            };
            psi.ArgumentList.Add("-y");
            FfmpegLocator.ApplyOfflineProtocolArgs(psi.ArgumentList);
            psi.ArgumentList.Add("-i"); psi.ArgumentList.Add(cleanVideo);
            FfmpegLocator.ApplyOfflineProtocolArgs(psi.ArgumentList);
            psi.ArgumentList.Add("-i"); psi.ArgumentList.Add(cleanAudio);
            psi.ArgumentList.Add("-c"); psi.ArgumentList.Add("copy");
            psi.ArgumentList.Add("-movflags"); psi.ArgumentList.Add("+faststart");
            psi.ArgumentList.Add(outputMp4Path);

            using var proc = Process.Start(psi);
            if (proc == null) return new OperationResult(false, "无法启动 FFmpeg 进程");
            string err = await proc.StandardError.ReadToEndAsync(ct);
            await proc.WaitForExitAsync(ct);

            if (proc.ExitCode != 0)
                return new OperationResult(false, $"FFmpeg 合并失败：{err.Split('\n').LastOrDefault(l => !string.IsNullOrWhiteSpace(l))}");

            if (deleteSourceAfterMerge)
            {
                try { if (File.Exists(videoM4sPath)) File.Delete(videoM4sPath); } catch { }
                try { if (File.Exists(audioM4sPath)) File.Delete(audioM4sPath); } catch { }
            }

            return new OperationResult(true, $"B 站缓存无损合并完成：{Path.GetFileName(outputMp4Path)}");
        }
        finally
        {
            try { if (Directory.Exists(tempDir)) Directory.Delete(tempDir, true); } catch { }
        }
    }
}
