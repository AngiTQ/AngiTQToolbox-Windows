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
        => StripObfuscationHeaderWithProgress(inputM4s, tempDir, null, CancellationToken.None);

    private static string StripObfuscationHeaderWithProgress(
        string inputM4s,
        string tempDir,
        Action<long>? onBytesCopied,
        CancellationToken ct)
    {
        if (!HasPcObfuscatedHeader(inputM4s)) return inputM4s;
        Directory.CreateDirectory(tempDir);
        string cleanPath = Path.Combine(tempDir, $"{Path.GetFileNameWithoutExtension(inputM4s)}_clean.m4s");
        byte[] buffer = new byte[1024 * 1024];
        using var src = new FileStream(inputM4s, FileMode.Open, FileAccess.Read, FileShare.Read, buffer.Length);
        src.Seek(9, SeekOrigin.Begin);
        using var dst = new FileStream(cleanPath, FileMode.Create, FileAccess.Write, FileShare.None, buffer.Length);
        int read;
        while ((read = src.Read(buffer, 0, buffer.Length)) > 0)
        {
            ct.ThrowIfCancellationRequested();
            dst.Write(buffer, 0, read);
            onBytesCopied?.Invoke(read);
        }
        return cleanPath;
    }

    public static async Task<OperationResult> MergeAsync(
        string videoM4sPath,
        string audioM4sPath,
        string outputMp4Path,
        string? customFfmpeg = null,
        bool deleteSourceAfterMerge = false,
        CancellationToken ct = default,
        Action<float, string>? onProgress = null)
    {
        string? ffmpeg = FfmpegLocator.Detect(customFfmpeg).ExecutablePath;
        if (string.IsNullOrEmpty(ffmpeg))
            return new OperationResult(false, "未找到 ffmpeg.exe，请在设置或本页指定 FFmpeg 路径");

        string tempDir = Path.Combine(Path.GetTempPath(), $"angitq_bili_{Guid.NewGuid():N}");
        try
        {
            onProgress?.Invoke(0.02f, "正在检测 B 站 m4s 混淆头...");
            bool stripVideo = HasPcObfuscatedHeader(videoM4sPath);
            bool stripAudio = HasPcObfuscatedHeader(audioM4sPath);
            long totalStripBytes =
                (stripVideo ? Math.Max(0, new FileInfo(videoM4sPath).Length - 9) : 0) +
                (stripAudio ? Math.Max(0, new FileInfo(audioM4sPath).Length - 9) : 0);
            long copiedBytes = 0;

            void ReportStripBytes(long delta)
            {
                copiedBytes += delta;
                if (totalStripBytes > 0)
                {
                    float frac = Math.Clamp((float)copiedBytes / totalStripBytes, 0f, 1f);
                    float mapped = 0.03f + frac * 0.22f;
                    double mbDone = copiedBytes / (1024.0 * 1024.0);
                    double mbTotal = totalStripBytes / (1024.0 * 1024.0);
                    onProgress?.Invoke(mapped, $"去除 m4s 混淆头 · {Math.Round(frac * 100)}% ({mbDone:F1} / {mbTotal:F1} MB)");
                }
            }

            string cleanVideo = await Task.Run(() => StripObfuscationHeaderWithProgress(videoM4sPath, tempDir, ReportStripBytes, ct), ct);
            string cleanAudio = await Task.Run(() => StripObfuscationHeaderWithProgress(audioM4sPath, tempDir, ReportStripBytes, ct), ct);
            Directory.CreateDirectory(Path.GetDirectoryName(outputMp4Path) ?? ".");

            onProgress?.Invoke(0.25f, "正在无损封装 MP4...");
            var psi = new ProcessStartInfo(ffmpeg)
            {
                UseShellExecute = false,
                CreateNoWindow = true,
                RedirectStandardError = true,
                RedirectStandardOutput = true
            };
            psi.ArgumentList.Add("-y");
            psi.ArgumentList.Add("-stats_period");
            psi.ArgumentList.Add("0.2");
            FfmpegLocator.ApplyOfflineProtocolArgs(psi.ArgumentList);
            psi.ArgumentList.Add("-i"); psi.ArgumentList.Add(cleanVideo);
            FfmpegLocator.ApplyOfflineProtocolArgs(psi.ArgumentList);
            psi.ArgumentList.Add("-i"); psi.ArgumentList.Add(cleanAudio);
            psi.ArgumentList.Add("-c"); psi.ArgumentList.Add("copy");
            psi.ArgumentList.Add("-movflags"); psi.ArgumentList.Add("+faststart");
            psi.ArgumentList.Add(outputMp4Path);

            var tracker = new FfmpegProgressTracker();
            var (exitCode, lastErr) = await FfmpegProgressTracker.RunProcessWithProgressAsync(
                psi, tracker, onProgress, 0.25f, 0.98f, "无损封装 MP4", ct);

            if (exitCode != 0)
                return new OperationResult(false, $"FFmpeg 合并失败：{lastErr}");

            if (deleteSourceAfterMerge)
            {
                try { if (File.Exists(videoM4sPath)) File.Delete(videoM4sPath); } catch { }
                try { if (File.Exists(audioM4sPath)) File.Delete(audioM4sPath); } catch { }
            }

            onProgress?.Invoke(1f, $"B 站缓存无损合并完成：{Path.GetFileName(outputMp4Path)}");
            return new OperationResult(true, $"B 站缓存无损合并完成：{Path.GetFileName(outputMp4Path)}");
        }
        finally
        {
            try { if (Directory.Exists(tempDir)) Directory.Delete(tempDir, true); } catch { }
        }
    }
}
