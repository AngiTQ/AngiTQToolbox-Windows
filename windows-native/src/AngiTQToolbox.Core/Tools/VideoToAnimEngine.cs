using System.Diagnostics;
using System.Globalization;
using AngiTQToolbox.Core.Archive;

namespace AngiTQToolbox.Core.Tools;

public sealed record VideoToAnimOptions(
    string OutputFormat = "gif", string? StartTime = null, double DurationSeconds = 5.0,
    int Fps = 15, int Width = 480, int LoopCount = 0, int AvifCrf = 32,
    bool EnableChromaKey = false, string ChromaKeyColor = "0x00FF00", double ChromaSimilarity = 0.22, double ChromaBlend = 0.08);

public static class VideoToAnimEngine
{
    public static async Task<OperationResult> ConvertAsync(
        string inputPath, string outputPath, VideoToAnimOptions options,
        string? customFfmpeg = null, Action<float, string>? onProgress = null, CancellationToken ct = default)
    {
        if (!File.Exists(inputPath)) return new OperationResult(false, "输入视频文件不存在");
        string? ffmpeg = FfmpegLocator.Detect(customFfmpeg).ExecutablePath;
        if (string.IsNullOrEmpty(ffmpeg)) return new OperationResult(false, "未找到 ffmpeg.exe，请在设置中确认内置或自定义 FFmpeg 路径");
        string? outDir = Path.GetDirectoryName(outputPath);
        if (!string.IsNullOrEmpty(outDir)) Directory.CreateDirectory(outDir);

        string fmt = (options.OutputFormat ?? "gif").Trim().TrimStart('.').ToLowerInvariant();
        int fps = Math.Clamp(options.Fps, 5, 30), width = Math.Clamp(options.Width, 160, 1920), loop = Math.Max(0, options.LoopCount);
        var vfParts = new List<string> { $"fps={fps}", $"scale={width}:-1:flags=lanczos" };
        if (options.EnableChromaKey)
        {
            string key = string.IsNullOrWhiteSpace(options.ChromaKeyColor) ? "0x00FF00" : options.ChromaKeyColor.Trim();
            vfParts.Add($"colorkey={key}:{Math.Clamp(options.ChromaSimilarity, 0.01, 0.8).ToString("F2", CultureInfo.InvariantCulture)}:{Math.Clamp(options.ChromaBlend, 0.0, 0.5).ToString("F2", CultureInfo.InvariantCulture)}");
        }
        string baseVf = string.Join(",", vfParts);

        if (fmt == "avif")
        {
            var firstTry = await RunFfmpegAnimAsync(ffmpeg, inputPath, outputPath, options, baseVf, "libsvtav1", loop, onProgress, ct);
            if (firstTry.Success || firstTry.IsCancelled) return firstTry;
            onProgress?.Invoke(0.15f, "正在回退至 libaom-av1 编码动图 AVIF...");
            return await RunFfmpegAnimAsync(ffmpeg, inputPath, outputPath, options, baseVf, "libaom-av1", loop, onProgress, ct);
        }

        string gifFilter = options.EnableChromaKey
            ? $"{baseVf},split[s0][s1];[s0]palettegen=reserve_transparent=1:stats_mode=diff[p];[s1][p]paletteuse=alpha_threshold=128:dither=bayer:bayer_scale=3"
            : $"{baseVf},split[s0][s1];[s0]palettegen=stats_mode=diff[p];[s1][p]paletteuse=dither=bayer:bayer_scale=3";
        var psi = CreateBaseFfmpegPsi(ffmpeg, inputPath, options);
        psi.ArgumentList.Add("-vf"); psi.ArgumentList.Add(gifFilter);
        psi.ArgumentList.Add("-loop"); psi.ArgumentList.Add(loop.ToString(CultureInfo.InvariantCulture));
        psi.ArgumentList.Add(outputPath);
        return await ExecuteFfmpegProcessAsync(psi, inputPath, outputPath, "GIF 动图", onProgress, ct);
    }

    private static async Task<OperationResult> RunFfmpegAnimAsync(
        string ffmpeg, string inputPath, string outputPath, VideoToAnimOptions options, string baseVf,
        string codec, int loop, Action<float, string>? onProgress, CancellationToken ct)
    {
        var psi = CreateBaseFfmpegPsi(ffmpeg, inputPath, options);
        psi.ArgumentList.Add("-vf"); psi.ArgumentList.Add(baseVf);
        psi.ArgumentList.Add("-c:v"); psi.ArgumentList.Add(codec);
        psi.ArgumentList.Add("-crf"); psi.ArgumentList.Add(Math.Clamp(options.AvifCrf, 18, 55).ToString(CultureInfo.InvariantCulture));
        if (codec == "libaom-av1") { psi.ArgumentList.Add("-cpu-used"); psi.ArgumentList.Add("6"); }
        else { psi.ArgumentList.Add("-preset"); psi.ArgumentList.Add("8"); }
        psi.ArgumentList.Add("-pix_fmt"); psi.ArgumentList.Add("yuv420p");
        psi.ArgumentList.Add("-an");
        psi.ArgumentList.Add("-f"); psi.ArgumentList.Add("avif");
        psi.ArgumentList.Add("-loop"); psi.ArgumentList.Add(loop.ToString(CultureInfo.InvariantCulture));
        psi.ArgumentList.Add(outputPath);
        return await ExecuteFfmpegProcessAsync(psi, inputPath, outputPath, "AVIF 动图", onProgress, ct);
    }

    private static ProcessStartInfo CreateBaseFfmpegPsi(string ffmpeg, string inputPath, VideoToAnimOptions options)
    {
        var psi = new ProcessStartInfo(ffmpeg) { UseShellExecute = false, CreateNoWindow = true, RedirectStandardError = true, RedirectStandardOutput = true };
        psi.ArgumentList.Add("-y");
        if (!string.IsNullOrWhiteSpace(options.StartTime)) { psi.ArgumentList.Add("-ss"); psi.ArgumentList.Add(options.StartTime.Trim()); }
        psi.ArgumentList.Add("-i"); psi.ArgumentList.Add(inputPath);
        if (options.DurationSeconds > 0.1) { psi.ArgumentList.Add("-t"); psi.ArgumentList.Add(options.DurationSeconds.ToString("F2", CultureInfo.InvariantCulture)); }
        return psi;
    }

    private static async Task<OperationResult> ExecuteFfmpegProcessAsync(
        ProcessStartInfo psi, string inputPath, string outputPath, string label, Action<float, string>? onProgress, CancellationToken ct)
    {
        using var proc = Process.Start(psi);
        if (proc == null) return new OperationResult(false, "无法启动 FFmpeg 进程");
        onProgress?.Invoke(0.15f, $"正在生成 {label}: {Path.GetFileName(inputPath)}...");
        var errLines = new List<string>();
        while (!proc.StandardError.EndOfStream)
        {
            ct.ThrowIfCancellationRequested();
            string? line = await proc.StandardError.ReadLineAsync(ct);
            if (line == null) break;
            if (line.Contains("time=")) onProgress?.Invoke(0.6f, line.Trim());
            if (errLines.Count > 30) errLines.RemoveAt(0);
            errLines.Add(line);
        }
        await proc.WaitForExitAsync(ct);
        if (proc.ExitCode != 0)
        {
            string err = errLines.LastOrDefault(l => !string.IsNullOrWhiteSpace(l)) ?? "未知 FFmpeg 错误";
            TroubleshootLogEngine.Error("VideoToAnim", $"{label}生成失败：{err}");
            return new OperationResult(false, $"{label}生成失败：{err}");
        }
        onProgress?.Invoke(1.0f, "完成");
        TroubleshootLogEngine.Info("VideoToAnim", $"{label}生成完成：{outputPath}");
        return new OperationResult(true, $"{label}生成完成：{Path.GetFileName(outputPath)}", OutputPath: outputPath);
    }
}
