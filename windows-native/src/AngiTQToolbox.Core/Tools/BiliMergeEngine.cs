using System.Diagnostics;
using AngiTQToolbox.Core.Archive;

namespace AngiTQToolbox.Core.Tools;

public static class BiliMergeEngine
{
    /// <summary>
    /// Losslessly merges Bilibili PC/Mobile video + audio .m4s cache files into an .mp4 file.
    /// Automatically strips the 9-byte PC Bilibili "000000000" obfuscation header if present.
    /// </summary>
    public static async Task<OperationResult> MergeAsync(
        string videoM4sPath,
        string audioM4sPath,
        string outputMp4Path,
        string? customFfmpeg = null,
        CancellationToken ct = default)
    {
        var ffmpeg = FfmpegLocator.Detect(customFfmpeg);
        if (!ffmpeg.Available || ffmpeg.ExecutablePath == null)
            return new OperationResult(false, "未找到 FFmpeg，无法合并 B 站缓存");

        string? tmpVideo = null;
        string? tmpAudio = null;
        try
        {
            string vIn = await StripBiliPcHeaderIfNeededAsync(videoM4sPath, t => tmpVideo = t, ct);
            string aIn = await StripBiliPcHeaderIfNeededAsync(audioM4sPath, t => tmpAudio = t, ct);
            string? outDir = Path.GetDirectoryName(outputMp4Path);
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
            proc.StartInfo.ArgumentList.Add("-y");
            proc.StartInfo.ArgumentList.Add("-i");
            proc.StartInfo.ArgumentList.Add(vIn);
            proc.StartInfo.ArgumentList.Add("-i");
            proc.StartInfo.ArgumentList.Add(aIn);
            proc.StartInfo.ArgumentList.Add("-c");
            proc.StartInfo.ArgumentList.Add("copy");
            proc.StartInfo.ArgumentList.Add("-movflags");
            proc.StartInfo.ArgumentList.Add("+faststart");
            proc.StartInfo.ArgumentList.Add(outputMp4Path);

            proc.Start();
            string stderr = await proc.StandardError.ReadToEndAsync(ct);
            await proc.WaitForExitAsync(ct);

            return proc.ExitCode == 0
                ? new OperationResult(true, $"无损合并成功：{outputMp4Path}")
                : new OperationResult(false, $"FFmpeg 合并失败：{stderr.Split('\n').LastOrDefault()?.Trim()}");
        }
        finally
        {
            if (tmpVideo != null && File.Exists(tmpVideo)) try { File.Delete(tmpVideo); } catch { }
            if (tmpAudio != null && File.Exists(tmpAudio)) try { File.Delete(tmpAudio); } catch { }
        }
    }

    private static async Task<string> StripBiliPcHeaderIfNeededAsync(string path, Action<string> registerTemp, CancellationToken ct)
    {
        byte[] head = new byte[12];
        await using (var fs = new FileStream(path, FileMode.Open, FileAccess.Read, FileShare.Read))
        {
            if (await fs.ReadAsync(head, ct) < 9) return path;
        }
        bool isNineZeros = true;
        for (int i = 0; i < 9; i++)
        {
            if (head[i] != (byte)'0') { isNineZeros = false; break; }
        }
        if (!isNineZeros) return path;

        string tmp = Path.Combine(Path.GetTempPath(), $"angitq-bili-{Guid.NewGuid():N}.m4s");
        registerTemp(tmp);
        await using var src = new FileStream(path, FileMode.Open, FileAccess.Read, FileShare.Read, 1024 * 1024, FileOptions.SequentialScan);
        src.Seek(9, SeekOrigin.Begin);
        await using var dst = new FileStream(tmp, FileMode.Create, FileAccess.Write, FileShare.None, 1024 * 1024);
        await src.CopyToAsync(dst, ct);
        return tmp;
    }
}
