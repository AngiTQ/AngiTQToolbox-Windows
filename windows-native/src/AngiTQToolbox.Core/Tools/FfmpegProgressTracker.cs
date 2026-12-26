using System.Diagnostics;
using System.Globalization;

namespace AngiTQToolbox.Core.Tools;

/// <summary>
/// Parses FFmpeg stderr Duration / time= / speed= lines at 200ms granularity (-stats_period 0.2)
/// to compute accurate, monotonic [0..1] progress for transcoding, trimming, GIF/AVIF and Bilibili muxing.
/// </summary>
public sealed class FfmpegProgressTracker
{
    private readonly double? _startSec;
    private readonly double? _endSec;
    private readonly double? _explicitDurationSec;
    private double? _detectedInputDurationSec;
    private float _maxProgress;

    public FfmpegProgressTracker(string? startTime = null, string? endTime = null, double? explicitDurationSeconds = null)
    {
        _startSec = TryParseTimeToSeconds(startTime, out double s) && s >= 0 ? s : null;
        _endSec = TryParseTimeToSeconds(endTime, out double e) && e > 0 ? e : null;
        _explicitDurationSec = explicitDurationSeconds is > 0.05 ? explicitDurationSeconds : null;
    }

    public double? TargetDurationSeconds
    {
        get
        {
            double start = _startSec ?? 0.0;
            double? remainingFromInput = _detectedInputDurationSec is > 0.05
                ? Math.Max(0.1, _detectedInputDurationSec.Value - start)
                : null;

            if (_explicitDurationSec.HasValue)
            {
                return remainingFromInput.HasValue
                    ? Math.Min(_explicitDurationSec.Value, remainingFromInput.Value)
                    : _explicitDurationSec.Value;
            }
            if (_endSec.HasValue && _endSec.Value > start)
            {
                double trimmed = _endSec.Value - start;
                return remainingFromInput.HasValue
                    ? Math.Min(trimmed, remainingFromInput.Value)
                    : trimmed;
            }
            return remainingFromInput;
        }
    }

    public bool TryProcessStderrLine(string line, out float progress, out string statusText)
    {
        progress = _maxProgress;
        statusText = string.Empty;
        if (string.IsNullOrWhiteSpace(line)) return false;

        // Parse input duration header: "  Duration: 00:03:24.85, start: ..."
        int durIdx = line.IndexOf("Duration:", StringComparison.Ordinal);
        if (durIdx >= 0)
        {
            ReadOnlySpan<char> rest = line.AsSpan(durIdx + "Duration:".Length).TrimStart();
            int comma = rest.IndexOf(',');
            if (comma > 0) rest = rest[..comma].Trim();
            if (TryParseTimeToSeconds(rest, out double dur) && dur > 0.05)
            {
                // For multi-input muxing (e.g., Bilibili video + audio), keep the max stream duration
                if (!_detectedInputDurationSec.HasValue || dur > _detectedInputDurationSec.Value)
                    _detectedInputDurationSec = dur;
            }
            return false;
        }

        // Parse live stats line: "frame= 120 fps= 45 ... time=00:00:08.42 bitrate=... speed=2.84x"
        int timeIdx = line.IndexOf("time=", StringComparison.Ordinal);
        if (timeIdx < 0) return false;

        ReadOnlySpan<char> timeSpan = line.AsSpan(timeIdx + 5).TrimStart();
        int spaceIdx = timeSpan.IndexOf(' ');
        if (spaceIdx > 0) timeSpan = timeSpan[..spaceIdx];
        if (!TryParseTimeToSeconds(timeSpan, out double currentSec) || currentSec < 0)
            return false;

        string speedTag = ExtractSpeedTag(line);
        double? target = TargetDurationSeconds;

        float computed;
        if (target is > 0.05)
        {
            computed = Math.Clamp((float)(currentSec / target.Value), 0.02f, 0.99f);
            int pctInt = Math.Clamp((int)Math.Round(computed * 100f), 1, 99);
            statusText = string.IsNullOrEmpty(speedTag)
                ? $"{pctInt}% ({FormatClock(currentSec)} / {FormatClock(target.Value)})"
                : $"{pctInt}% ({FormatClock(currentSec)} / {FormatClock(target.Value)} · {speedTag})";
        }
        else
        {
            // Fallback smooth asymptotic progress when container omits Duration header
            computed = Math.Clamp((float)(0.92 * (1.0 - Math.Exp(-currentSec / 45.0))), 0.05f, 0.92f);
            statusText = string.IsNullOrEmpty(speedTag)
                ? $"已处理 {FormatClock(currentSec)}"
                : $"已处理 {FormatClock(currentSec)} · {speedTag}";
        }

        _maxProgress = Math.Max(_maxProgress, computed);
        progress = _maxProgress;
        return true;
    }

    public static bool TryParseTimeToSeconds(string? text, out double seconds)
        => TryParseTimeToSeconds(text.AsSpan(), out seconds);

    public static bool TryParseTimeToSeconds(ReadOnlySpan<char> span, out double seconds)
    {
        seconds = 0;
        span = span.Trim();
        if (span.IsEmpty || span.StartsWith("N/A", StringComparison.OrdinalIgnoreCase) || span[0] == '-')
            return false;

        int firstColon = span.IndexOf(':');
        if (firstColon < 0)
            return double.TryParse(span, NumberStyles.Float, CultureInfo.InvariantCulture, out seconds) && seconds >= 0;

        ReadOnlySpan<char> afterFirst = span[(firstColon + 1)..];
        int secondColon = afterFirst.IndexOf(':');
        if (secondColon < 0)
        {
            // MM:SS(.fff)
            if (!double.TryParse(span[..firstColon], NumberStyles.Integer, CultureInfo.InvariantCulture, out double mins)) return false;
            if (!double.TryParse(afterFirst, NumberStyles.Float, CultureInfo.InvariantCulture, out double secs)) return false;
            seconds = mins * 60.0 + secs;
            return seconds >= 0;
        }
        else
        {
            // HH:MM:SS(.fff)
            if (!double.TryParse(span[..firstColon], NumberStyles.Integer, CultureInfo.InvariantCulture, out double hrs)) return false;
            if (!double.TryParse(afterFirst[..secondColon], NumberStyles.Integer, CultureInfo.InvariantCulture, out double mins)) return false;
            if (!double.TryParse(afterFirst[(secondColon + 1)..], NumberStyles.Float, CultureInfo.InvariantCulture, out double secs)) return false;
            seconds = hrs * 3600.0 + mins * 60.0 + secs;
            return seconds >= 0;
        }
    }

    private static string ExtractSpeedTag(string line)
    {
        int idx = line.IndexOf("speed=", StringComparison.Ordinal);
        if (idx < 0) return string.Empty;
        ReadOnlySpan<char> rest = line.AsSpan(idx + 6).TrimStart();
        int sp = rest.IndexOf(' ');
        if (sp > 0) rest = rest[..sp];
        string val = rest.ToString().Trim();
        return string.IsNullOrEmpty(val) || val.Equals("N/A", StringComparison.OrdinalIgnoreCase) ? string.Empty : val;
    }

    public static string FormatClock(double totalSeconds)
    {
        if (totalSeconds < 0) totalSeconds = 0;
        var ts = TimeSpan.FromSeconds(totalSeconds);
        return ts.TotalHours >= 1.0
            ? $"{(int)ts.TotalHours:D2}:{ts.Minutes:D2}:{ts.Seconds:D2}"
            : $"{ts.Minutes:D2}:{ts.Seconds:D2}";
    }

    public static async Task<(int ExitCode, string LastError)> RunProcessWithProgressAsync(
        ProcessStartInfo psi,
        FfmpegProgressTracker tracker,
        Action<float, string>? onProgress,
        float rangeStart,
        float rangeEnd,
        string progressPrefix,
        CancellationToken ct)
    {
        using var proc = Process.Start(psi);
        if (proc == null) return (-1, "无法启动 FFmpeg 进程");

        // Drain stdout asynchronously so FFmpeg never blocks if anything writes to stdout
        _ = Task.Run(async () => { try { await proc.StandardOutput.ReadToEndAsync(ct); } catch { } }, CancellationToken.None);

        var errLines = new List<string>(40);
        try
        {
            while (await proc.StandardError.ReadLineAsync(ct) is { } line)
            {
                ct.ThrowIfCancellationRequested();
                if (tracker.TryProcessStderrLine(line, out float p, out string detail))
                {
                    float mapped = rangeStart + (rangeEnd - rangeStart) * p;
                    onProgress?.Invoke(mapped, string.IsNullOrEmpty(progressPrefix) ? detail : $"{progressPrefix} · {detail}");
                }
                if (errLines.Count >= 40) errLines.RemoveAt(0);
                if (!string.IsNullOrWhiteSpace(line)) errLines.Add(line.Trim());
            }

            await proc.WaitForExitAsync(ct);
            return (proc.ExitCode, errLines.LastOrDefault() ?? string.Empty);
        }
        catch (OperationCanceledException)
        {
            try { if (!proc.HasExited) proc.Kill(entireProcessTree: true); } catch { }
            throw;
        }
    }
}
