using System.Diagnostics;
using AngiTQToolbox.Core.Native;
using SkiaSharp;

namespace AngiTQToolbox.Core.Tools;

/// <summary>
/// Thread-safe bounded LRU thumbnail engine returning PNG-encoded bytes ready for Avalonia Bitmaps.
/// Uses SKCodec hardware-scaled downsampling for low peak RAM, Win32 Shell thumbnails, FFmpeg video frames, and Win32 EXE icons.
/// </summary>
public static class ThumbnailEngine
{
    private const int MaxCacheEntries = 150;
    private const long MaxCacheBytes = 10L * 1024 * 1024; // 10 MB byte budget

    private static readonly object CacheLock = new();
    private static readonly Dictionary<string, LinkedListNode<(string Key, byte[]? Data, long Bytes)>> CacheMap =
        new(StringComparer.OrdinalIgnoreCase);
    private static readonly LinkedList<(string Key, byte[]? Data, long Bytes)> CacheLru = new();
    private static long _cacheTotalBytes;

    private static readonly SemaphoreSlim VideoThrottle = new(2, 2);

    private static readonly HashSet<string> ImageExts = new(StringComparer.OrdinalIgnoreCase)
    {
        ".png", ".jpg", ".jpeg", ".webp", ".bmp", ".gif", ".ico"
    };

    private static readonly HashSet<string> VideoExts = new(StringComparer.OrdinalIgnoreCase)
    {
        ".mp4", ".mkv", ".mov", ".avi", ".webm", ".flv", ".wmv", ".m4v", ".ts"
    };

    public static void ClearCache()
    {
        lock (CacheLock)
        {
            CacheMap.Clear();
            CacheLru.Clear();
            _cacheTotalBytes = 0;
        }
    }

    public static int CachedEntryCount
    {
        get { lock (CacheLock) return CacheMap.Count; }
    }

    private static bool TryGetCached(string key, out byte[]? data)
    {
        lock (CacheLock)
        {
            if (CacheMap.TryGetValue(key, out var node))
            {
                CacheLru.Remove(node);
                CacheLru.AddFirst(node);
                data = node.Value.Data;
                return true;
            }
        }
        data = null;
        return false;
    }

    private static void PutCached(string key, byte[]? data)
    {
        long bytes = data?.LongLength ?? 64L;
        lock (CacheLock)
        {
            if (CacheMap.TryGetValue(key, out var existing))
            {
                _cacheTotalBytes -= existing.Value.Bytes;
                CacheLru.Remove(existing);
                CacheMap.Remove(key);
            }

            var node = new LinkedListNode<(string, byte[]?, long)>((key, data, bytes));
            CacheLru.AddFirst(node);
            CacheMap[key] = node;
            _cacheTotalBytes += bytes;

            while (CacheMap.Count > MaxCacheEntries || _cacheTotalBytes > MaxCacheBytes)
            {
                var tail = CacheLru.Last;
                if (tail == null) break;
                CacheLru.RemoveLast();
                CacheMap.Remove(tail.Value.Key);
                _cacheTotalBytes -= tail.Value.Bytes;
            }
        }
    }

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
        if (TryGetCached(key, out byte[]? hit))
            return Task.FromResult(hit);

        return Task.Run(async () =>
        {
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

            PutCached(key, png);
            return png;
        }, ct);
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

        // Downsample directly at codec decode time (e.g. JPEG 1/8 DCT decode) to avoid 48MP full-frame RAM spikes
        var scaledSize = codec.GetScaledDimensions(scale);
        int decodeW = Math.Max(tw, scaledSize.Width);
        int decodeH = Math.Max(th, scaledSize.Height);
        var decodeInfo = new SKImageInfo(decodeW, decodeH, SKColorType.Bgra8888, SKAlphaType.Premul);

        using var decoded = new SKBitmap(decodeInfo);
        var decodeResult = codec.GetPixels(decodeInfo, decoded.GetPixels());
        if (decodeResult != SKCodecResult.Success && decodeResult != SKCodecResult.IncompleteInput)
        {
            // Fallback for formats without scaled decode support
            using var fallback = SKBitmap.Decode(codec);
            if (fallback == null) return null;
            using var resizedFb = fallback.Resize(new SKImageInfo(tw, th, SKColorType.Bgra8888, SKAlphaType.Premul), SKSamplingOptions.Default);
            if (resizedFb == null) return null;
            using var imgFb = SKImage.FromBitmap(resizedFb);
            using var dataFb = imgFb.Encode(SKEncodedImageFormat.Png, 86);
            return dataFb?.ToArray();
        }

        if (decodeW == tw && decodeH == th)
        {
            using var imgDirect = SKImage.FromBitmap(decoded);
            using var dataDirect = imgDirect.Encode(SKEncodedImageFormat.Png, 86);
            return dataDirect?.ToArray();
        }

        using var resized = decoded.Resize(new SKImageInfo(tw, th, SKColorType.Bgra8888, SKAlphaType.Premul), SKSamplingOptions.Default);
        if (resized == null) return null;
        using var img = SKImage.FromBitmap(resized);
        using var data = img.Encode(SKEncodedImageFormat.Png, 86);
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
        using var data = img.Encode(SKEncodedImageFormat.Png, 88);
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
            FfmpegLocator.ApplyOfflineProtocolArgs(psi.ArgumentList);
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
