using System.Diagnostics;
using System.Text.RegularExpressions;
using AngiTQToolbox.Core.Archive;

namespace AngiTQToolbox.Core.Tools;

public sealed record EzConvertOptions(
    string OutputFormat = "mp4",
    string VideoCodec = "copy",
    string AudioCodec = "copy",
    int Crf = 23,
    string? StartTime = null,
    string? Duration = null,
    int GifFps = 12,
    int GifWidth = 480);

public static partial class EzConvertEngine
{
    [GeneratedRegex(@"time=(\d{2}):(\d{2}):(\d{2})\.(\d{2})")]
    private static partial Regex FfmpegTimeRegex();

    public static async Task<OperationResult> ConvertAsync(
        string inputPath,
        string outputPath,
        EzConvertOptions opt,
        string? customFfmpeg = null,
        Action<float, string>? onProgress = null,
        CancellationToken ct = default)
    {
        var ffmpeg = FfmpegLocator.Detect(customFfmpeg);
        if (!ffmpeg.Available || ffmpeg.ExecutablePath == null)
            return new OperationResult(false, "未找到 FFmpeg");

        string? outDir = Path.GetDirectoryName(outputPath);
        if (!string.IsNullOrEmpty(outDir)) Directory.CreateDirectory(outDir);

        using var proc = new Process
        {
            StartInfo = new ProcessStartInfo(ffmpeg.ExecutablePath)
            {
                RedirectStandardError = true,
                UseShellExecute = false,
                CreateNoWindow = true
            }
        };
        var args = proc.StartInfo.ArgumentList;
        args.Add("-y");
        if (!string.IsNullOrWhiteSpace(opt.StartTime)) { args.Add("-ss"); args.Add(opt.StartTime); }
        args.Add("-i");
        args.Add(inputPath);
        if (!string.IsNullOrWhiteSpace(opt.Duration)) { args.Add("-t"); args.Add(opt.Duration); }

        string fmt = opt.OutputFormat.ToLowerInvariant();
        if (fmt == "gif")
        {
            args.Add("-vf");
            args.Add($"fps={Math.Clamp(opt.GifFps, 5, 30)},scale={Math.Clamp(opt.GifWidth, 160, 1280)}:-1:flags=lanczos");
        }
        else if (fmt is "mp3" or "flac" or "wav" or "aac" or "m4a" or "ogg")
        {
            args.Add("-vn");
            if (fmt == "mp3") { args.Add("-c:a"); args.Add("libmp3lame"); args.Add("-q:a"); args.Add("2"); }
            else if (fmt == "flac") { args.Add("-c:a"); args.Add("flac"); }
            else if (fmt == "aac" || fmt == "m4a") { args.Add("-c:a"); args.Add("aac"); args.Add("-b:a"); args.Add("192k"); }
        }
        else
        {
            args.Add("-c:v"); args.Add(opt.VideoCodec);
            if (opt.VideoCodec != "copy") { args.Add("-crf"); args.Add(opt.Crf.ToString()); }
            args.Add("-c:a"); args.Add(opt.AudioCodec);
        }
        args.Add(outputPath);

        proc.Start();
        string lastLine = string.Empty;
        while (await proc.StandardError.ReadLineAsync(ct) is { } line)
        {
            if (!string.IsNullOrWhiteSpace(line)) lastLine = line;
            var m = FfmpegTimeRegex().Match(line);
            if (m.Success)
            {
                onProgress?.Invoke(0.5f, $"已处理至 {m.Groups[1].Value}:{m.Groups[2].Value}:{m.Groups[3].Value}");
            }
        }
        await proc.WaitForExitAsync(ct);
        if (proc.ExitCode == 0)
        {
            onProgress?.Invoke(1.0f, "转换完成");
            return new OperationResult(true, $"转换成功：{outputPath}");
        }
        return new OperationResult(false, $"FFmpeg 转换失败：{lastLine}");
    }
}
