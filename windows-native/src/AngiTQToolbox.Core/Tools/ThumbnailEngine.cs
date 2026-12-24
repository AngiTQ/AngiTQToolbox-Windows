using System.Collections.Concurrent;
using System.Diagnostics;
using System.Runtime.InteropServices;
using AngiTQToolbox.Core.Native;
using SkiaSharp;

namespace AngiTQToolbox.Core.Tools;

/// <summary>
/// Thread-safe bounded LRU thumbnail &amp; icon engine returning PNG-encoded bytes ready for Avalonia Bitmaps.
/// Supports SkiaSharp image thumbnails, Win32 Shell thumbnails, FFmpeg video frame thumbnails, and Win32 HiDPI EXE/app icons.
/// </summary>
public static class ThumbnailEngine
{
    private static readonly ConcurrentDictionary<string, byte[]?> Cache = new(StringComparer.OrdinalIgnoreCase);
    private static readonly SemaphoreSlim VideoThrottle = new(2, 2);

    private static readonly HashSet<string> ImageExts = new(StringComparer.OrdinalIgnoreCase)
    {
        ".png", ".jpg", ".jpeg", ".webp", ".bmp", ".gif", ".ico"
    };

    private static readonly HashSet<string> VideoExts = new(StringComparer.OrdinalIgnoreCase)
    {
        ".mp4", ".mkv", ".mov", ".avi", ".webm", ".flv", ".wmv", ".m4v", ".ts"
    };

    public static void ClearCache() => Cache.Clear();

    public static bool SupportsPreviewThumbnail(string path)
    {
        string ext = Path.GetExtension(path);
        return ImageExts.Contains(ext) || VideoExts.Contains(ext) ||
               ext.Equals(".exe", StringComparison.OrdinalIgnoreCase) ||
               ext.Equals(".lnk", StringComparison.OrdinalIgnoreCase);
    }

    public static Task<byte[]?> GetFileThumbnailPngAsync(string filePath, int maxSize = 144, CancellationToken ct = default)
    {
        if (string.IsNullOrWhiteSpace(filePath) || !File.Exists(filePath))
            return Task.FromResult<byte[]?>(null);

        string key = $"{filePath}|{maxSize}";
        if (Cache.TryGetValue(key, out byte[]? hit))
            return Task.FromResult(hit);

        return Task.Run(async () =>
        {
            if (Cache.Count > 512) Cache.Clear();
            byte[]? png = null;
            try
            {
                string ext = Path.GetExtension(filePath);
                if (ImageExts.Contains(ext))
                {
                    png = DecodeImageThumbnailPng(filePath, maxSize);
                }
                else if (VideoExts.Contains(ext))
                {
                    png = TryWin32ShellThumbnailPng(filePath, maxSize) ??
                          await ExtractVideoFramePngAsync(filePath, maxSize, ct);
                }
                else if (OperatingSystem.IsWindows() &&
                         (ext.Equals(".exe", StringComparison.OrdinalIgnoreCase) || ext.Equals(".lnk", StringComparison.OrdinalIgnoreCase)))
                {
                    png = ExtractWin32IconPng(filePath, 0, Math.Min(maxSize, 64));
                }
            }
            catch { }

            Cache[key] = png;
            return png;
        }, ct);
    }

    public static Task<byte[]?> GetAppIconPngAsync(string displayIconSpec, int size = 48)
    {
        if (string.IsNullOrWhiteSpace(displayIconSpec) || !OperatingSystem.IsWindows())
            return Task.FromResult<byte[]?>(null);

        string key = $"appicon|{displayIconSpec}|{size}";
        if (Cache.TryGetValue(key, out byte[]? hit))
            return Task.FromResult(hit);

        return Task.Run(() =>
        {
            var (path, idx) = ParseIconSpec(displayIconSpec);
            byte[]? png = !string.IsNullOrEmpty(path) && File.Exists(path)
                ? ExtractWin32IconPng(path, idx, size)
                : null;
            Cache[key] = png;
            return png;
        });
    }

    private static (string Path, int Index) ParseIconSpec(string spec)
    {
        string cleaned = spec.Trim().Trim('"');
        int comma = cleaned.LastIndexOf(',');
        int idx = 0;
        if (comma > 2 && int.TryParse(cleaned[(comma + 1)..].Trim(), out int parsed))
        {
            idx = parsed;
            cleaned = cleaned[..comma].Trim().Trim('"');
        }
        return (cleaned, idx);
    }

    private static byte[]? DecodeImageThumbnailPng(string filePath, int maxSize)
    {
        using var codec = SKCodec.Create(filePath);
        if (codec == null) return null;
        var info = codec.Info;
        if (info.Width <= 0 || info.Height <= 0) return null;

        float scale = Math.Min(1f, (float)maxSize / Math.Max(info.Width, info.Height));
        int tw = Math.Max(1, (int)Math.Round(info.Width * scale));
        int th = Math.Max(1, (int)Math.Round(info.Height * scale));

        using var src = SKBitmap.Decode(filePath);
        if (src == null) return null;
        using var resized = src.Resize(new SKImageInfo(tw, th, SKColorType.Bgra8888, SKAlphaType.Premul), SKSamplingOptions.Default);
        if (resized == null) return null;
        using var img = SKImage.FromBitmap(resized);
        using var data = img.Encode(SKEncodedImageFormat.Png, 88);
        return data?.ToArray();
    }

    private static byte[]? TryWin32ShellThumbnailPng(string filePath, int maxSize)
    {
        if (!OperatingSystem.IsWindows() || !NativeCoreBridge.EnsureLoaded()) return null;
        var res = NativeCoreBridge.ExtractWindowsShellThumbnail(filePath, maxSize);
        if (res == null) return null;
        return EncodeArgbPixelsToPng(res.Value.Width, res.Value.Height, res.Value.Pixels);
    }

    private static byte[]? ExtractWin32IconPng(string filePath, int iconIndex, int size)
    {
        if (!OperatingSystem.IsWindows() || !NativeCoreBridge.EnsureLoaded()) return null;
        uint[]? argb = NativeCoreBridge.ExtractWindowsIconArgb(filePath, iconIndex, size);
        if (argb == null || argb.Length != size * size) return null;
        return EncodeArgbPixelsToPng(size, size, argb);
    }

    private static unsafe byte[]? EncodeArgbPixelsToPng(int width, int height, uint[] argb)
    {
        using var bmp = new SKBitmap(width, height, SKColorType.Bgra8888, SKAlphaType.Unpremul);
        var dst = new Span<uint>((void*)bmp.GetPixels(), width * height);
        argb.AsSpan().CopyTo(dst);
        using var img = SKImage.FromBitmap(bmp);
        using var data = img.Encode(SKEncodedImageFormat.Png, 90);
        return data?.ToArray();
    }

    private static async Task<byte[]?> ExtractVideoFramePngAsync(string filePath, int maxSize, CancellationToken ct)
    {
        var ff = FfmpegLocator.Detect(AppSettingsStore.Current.CustomFfmpegPath);
        if (!ff.Available || ff.ExecutablePath == null) return null;

        await VideoThrottle.WaitAsync(ct);
        try
        {
            var psi = new ProcessStartInfo
            {
                FileName = ff.ExecutablePath,
                UseShellExecute = false,
                CreateNoWindow = true,
                RedirectStandardOutput = true,
                RedirectStandardError = true
            };
            psi.ArgumentList.Add("-hide_banner");
            psi.ArgumentList.Add("-loglevel");
            psi.ArgumentList.Add("error");
            psi.ArgumentList.Add("-ss");
            psi.ArgumentList.Add("00:00:01");
            psi.ArgumentList.Add("-i");
            psi.ArgumentList.Add(filePath);
            psi.ArgumentList.Add("-vframes");
            psi.ArgumentList.Add("1");
            psi.ArgumentList.Add("-vf");
            psi.ArgumentList.Add($"scale={maxSize}:-2");
            psi.ArgumentList.Add("-f");
            psi.ArgumentList.Add("image2pipe");
            psi.ArgumentList.Add("-vcodec");
            psi.ArgumentList.Add("png");
            psi.ArgumentList.Add("-");

            using var proc = Process.Start(psi);
            if (proc == null) return null;
            using var ms = new MemoryStream();
            await proc.StandardOutput.BaseStream.CopyToAsync(ms, ct);
            await proc.WaitForExitAsync(ct);
            return ms.Length > 64 ? ms.ToArray() : null;
        }
        catch
        {
            return null;
        }
        finally
        {
            VideoThrottle.Release();
        }
    }
}
