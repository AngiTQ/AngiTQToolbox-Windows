using System.Diagnostics;
using System.Runtime.InteropServices;

namespace AngiTQToolbox.Core.Tools;

public sealed record FfmpegStatus(bool Available, string? ExecutablePath, string VersionInfo);

public static class FfmpegLocator
{
    private static FfmpegStatus? _cached;

    public static void InvalidateCache() => _cached = null;

    /// <summary>
    /// Enforces local-only protocols (file &amp; pipe) before FFmpeg opens any input,
    /// blocking outbound network/SSRF requests even if a user configures an external full FFmpeg binary.
    /// </summary>
    public static void ApplyOfflineProtocolArgs(IList<string> args)
    {
        args.Add("-protocol_whitelist");
        args.Add("file,pipe");
    }

    public static FfmpegStatus Detect(string? customPath = null, bool forceRefresh = false)
    {
        if (!forceRefresh && _cached != null && string.IsNullOrWhiteSpace(customPath))
            return _cached;

        string exeName = OperatingSystem.IsWindows() ? "ffmpeg.exe" : "ffmpeg";

        var candidates = new List<string>();
        if (!string.IsNullOrWhiteSpace(customPath)) candidates.Add(customPath);
        candidates.Add(Path.Combine(AppContext.BaseDirectory, exeName));
        candidates.Add(Path.Combine(AppContext.BaseDirectory, "resources", exeName));
        candidates.Add(exeName);

        foreach (string cand in candidates)
        {
            if (cand != exeName && !File.Exists(cand)) continue;
            string? ver = ProbeVersion(cand);
            if (ver != null)
            {
                var status = new FfmpegStatus(true, cand, ver);
                if (string.IsNullOrWhiteSpace(customPath)) _cached = status;
                return status;
            }
        }
        return new FfmpegStatus(false, null, "未检测到 FFmpeg");
    }

    private static string? ProbeVersion(string exePath)
    {
        try
        {
            using var proc = new Process
            {
                StartInfo = new ProcessStartInfo(exePath, "-version")
                {
                    RedirectStandardOutput = true,
                    RedirectStandardError = true,
                    UseShellExecute = false,
                    CreateNoWindow = true
                }
            };
            proc.Start();
            string? firstLine = proc.StandardOutput.ReadLine();
            proc.WaitForExit(3000);
            return proc.ExitCode == 0 && !string.IsNullOrWhiteSpace(firstLine) ? firstLine.Trim() : null;
        }
        catch { return null; }
    }
}
