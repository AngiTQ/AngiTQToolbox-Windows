using System.Diagnostics;
using AngiTQToolbox.Core.Archive;

namespace AngiTQToolbox.Core.Tools;

public enum EzConvertMode
{
    VideoTranscode = 0,
    ExtractAudio = 1,
    TrimClip = 2,
    MakeGif = 3
}

public sealed record EzConvertOptions(
    EzConvertMode Mode = EzConvertMode.VideoTranscode,
    string OutputFormat = "mp4",
    string VideoCodec = "libx264",
    string AudioCodec = "aac",
    int Crf = 23,
    int MaxHeight = 0,
    string AudioBitrate = "192k",
    string? StartTime = null,
    string? EndTime = null,
    bool LosslessTrim = true,
    int GifFps = 12,
    int GifWidth = 480);

public static class EzConvertEngine
{
    public static async Task<OperationResult> ConvertAsync(
        string inputPath,
        string outputPath,
        EzConvertOptions options,
        string? customFfmpeg = null,
        Action<float, string>? onProgress = null,
        CancellationToken ct = default)
    {
        string? ffmpeg = FfmpegLocator.Detect(customFfmpeg).ExecutablePath;
        if (string.IsNullOrEmpty(ffmpeg))
            return new OperationResult(false, "未找到 ffmpeg.exe，请在设置中指定 FFmpeg 路径");

        Directory.CreateDirectory(Path.GetDirectoryName(outputPath) ?? ".");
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

        if (!string.IsNullOrWhiteSpace(options.StartTime))
        {
            psi.ArgumentList.Add("-ss");
            psi.ArgumentList.Add(options.StartTime.Trim());
        }

        psi.ArgumentList.Add("-i");
        psi.ArgumentList.Add(inputPath);

        if (!string.IsNullOrWhiteSpace(options.EndTime))
        {
            psi.ArgumentList.Add("-to");
            psi.ArgumentList.Add(options.EndTime.Trim());
        }

        switch (options.Mode)
        {
            case EzConvertMode.VideoTranscode:
                psi.ArgumentList.Add("-c:v");
                psi.ArgumentList.Add(options.VideoCodec);
                if (options.VideoCodec != "copy")
                {
                    if (options.VideoCodec is "h264_mf" or "hevc_mf")
                    {
                        int mfQuality = Math.Clamp(100 - (options.Crf - 10) * 3, 45, 92);
                        psi.ArgumentList.Add("-rate_control");
                        psi.ArgumentList.Add("quality");
                        psi.ArgumentList.Add("-quality");
                        psi.ArgumentList.Add(mfQuality.ToString());
                    }
                    else
                    {
                        psi.ArgumentList.Add("-crf");
                        psi.ArgumentList.Add(options.Crf.ToString());
                    }
                    if (options.MaxHeight > 0)
                    {
                        psi.ArgumentList.Add("-vf");
                        psi.ArgumentList.Add($"scale=-2:'min({options.MaxHeight},ih)'");
                    }
                }
                psi.ArgumentList.Add("-c:a");
                psi.ArgumentList.Add(options.VideoCodec == "copy" ? "copy" : "aac");
                psi.ArgumentList.Add("-b:a");
                psi.ArgumentList.Add(options.AudioBitrate);
                break;

            case EzConvertMode.ExtractAudio:
                psi.ArgumentList.Add("-vn");
                psi.ArgumentList.Add("-c:a");
                psi.ArgumentList.Add(options.OutputFormat switch
                {
                    "mp3" => "libmp3lame",
                    "flac" => "flac",
                    "wav" => "pcm_s16le",
                    "ogg" => "libvorbis",
                    "opus" => "libopus",
                    _ => "aac"
                });
                if (options.OutputFormat is not ("flac" or "wav"))
                {
                    psi.ArgumentList.Add("-b:a");
                    psi.ArgumentList.Add(options.AudioBitrate);
                }
                break;

            case EzConvertMode.TrimClip:
                if (options.LosslessTrim)
                {
                    psi.ArgumentList.Add("-c");
                    psi.ArgumentList.Add("copy");
                }
                else
                {
                    psi.ArgumentList.Add("-c:v");
                    psi.ArgumentList.Add("libx264");
                    psi.ArgumentList.Add("-crf");
                    psi.ArgumentList.Add(options.Crf.ToString());
                    psi.ArgumentList.Add("-c:a");
                    psi.ArgumentList.Add("aac");
                }
                break;

            case EzConvertMode.MakeGif:
                psi.ArgumentList.Add("-vf");
                psi.ArgumentList.Add($"fps={options.GifFps},scale={options.GifWidth}:-1:flags=lanczos,split[s0][s1];[s0]palettegen[p];[s1][p]paletteuse");
                break;
        }

        psi.ArgumentList.Add(outputPath);

        onProgress?.Invoke(0.02f, $"正在分析并处理 {Path.GetFileName(inputPath)}...");
        var tracker = new FfmpegProgressTracker(options.StartTime, options.EndTime);
        var (exitCode, lastErr) = await FfmpegProgressTracker.RunProcessWithProgressAsync(
            psi, tracker, onProgress, 0.02f, 0.99f, Path.GetFileName(inputPath), ct);
        if (exitCode != 0)
        {
            if (options.Mode == EzConvertMode.VideoTranscode && options.VideoCodec is "h264_mf" or "hevc_mf" && !ct.IsCancellationRequested)
            {
                string fallbackCodec = options.VideoCodec == "hevc_mf" ? "libx265" : "libx264";
                onProgress?.Invoke(0.03f, $"硬件编码器不可用，自动回退至 {fallbackCodec} 软编...");
                return await ConvertAsync(inputPath, outputPath, options with { VideoCodec = fallbackCodec }, customFfmpeg, onProgress, ct);
            }
            return new OperationResult(false, $"转换失败：{(string.IsNullOrWhiteSpace(lastErr) ? $"错误码 {exitCode}" : lastErr)}");
        }

        onProgress?.Invoke(1.0f, "完成");
        return new OperationResult(true, $"媒体转换完成：{Path.GetFileName(outputPath)}");
    }
}
