using SkiaSharp;

namespace AngiTQToolbox.Core.Tools;

public enum ConfusionAlgorithm
{
    Gilbert2D,
    BlockShuffle,
    RowColShuffle,
    PixelXorShuffle
}

public static class ImageConfusionEngine
{
    public static Task<bool> ProcessImageAsync(
        string inputPath,
        string outputPath,
        ConfusionAlgorithm algorithm,
        bool decrypt,
        int seed = 202601,
        int blockSize = 16,
        CancellationToken ct = default) => Task.Run(() =>
    {
        using var srcBitmap = SKBitmap.Decode(inputPath);
        if (srcBitmap == null) return false;

        int w = srcBitmap.Width;
        int h = srcBitmap.Height;
        using var work = new SKBitmap(w, h, SKColorType.Bgra8888, SKAlphaType.Unpremul);
        if (!srcBitmap.CopyTo(work, SKColorType.Bgra8888))
        {
            using var canvas = new SKCanvas(work);
            canvas.DrawBitmap(srcBitmap, 0, 0);
        }

        uint[] srcPixels = new uint[w * h];
        uint[] dstPixels = new uint[w * h];
        unsafe
        {
            uint* ptr = (uint*)work.GetPixels();
            fixed (uint* dst = srcPixels)
            {
                Buffer.MemoryCopy(ptr, dst, (long)srcPixels.Length * sizeof(uint), (long)srcPixels.Length * sizeof(uint));
            }
        }

        ct.ThrowIfCancellationRequested();

        switch (algorithm)
        {
            case ConfusionAlgorithm.Gilbert2D:
                ApplyGilbert2D(srcPixels, dstPixels, w, h, decrypt);
                break;
            case ConfusionAlgorithm.BlockShuffle:
                ApplyBlockShuffle(srcPixels, dstPixels, w, h, Math.Clamp(blockSize, 4, 128), seed, decrypt);
                break;
            case ConfusionAlgorithm.RowColShuffle:
                ApplyRowColShuffle(srcPixels, dstPixels, w, h, seed, decrypt);
                break;
            case ConfusionAlgorithm.PixelXorShuffle:
                ApplyPixelPermutation(srcPixels, dstPixels, w * h, seed, decrypt);
                break;
        }

        using var outBmp = new SKBitmap(w, h, SKColorType.Bgra8888, SKAlphaType.Unpremul);
        unsafe
        {
            uint* ptr = (uint*)outBmp.GetPixels();
            fixed (uint* src = dstPixels)
            {
                Buffer.MemoryCopy(src, ptr, (long)dstPixels.Length * sizeof(uint), (long)dstPixels.Length * sizeof(uint));
            }
        }

        string? outDir = Path.GetDirectoryName(outputPath);
        if (!string.IsNullOrEmpty(outDir)) Directory.CreateDirectory(outDir);
        using var image = SKImage.FromBitmap(outBmp);
        using var data = image.Encode(SKEncodedImageFormat.Png, 100);
        using var fs = File.OpenWrite(outputPath);
        data.SaveTo(fs);
        return true;
    }, ct);

    private static void ApplyGilbert2D(uint[] src, uint[] dst, int w, int h, bool decrypt)
    {
        int total = w * h;
        var curve = new List<int>(total);
        if (w >= h)
            GenerateGilbert(0, 0, w, 0, 0, h, w, curve);
        else
            GenerateGilbert(0, 0, 0, h, w, 0, w, curve);

        int offset = (int)Math.Round((Math.Sqrt(5.0) - 1.0) / 2.0 * total);
        if (offset <= 0 || offset >= total) offset = total / 2;

        for (int i = 0; i < total; i++)
        {
            int fromIdx = curve[i];
            int toIdx = curve[(i + offset) % total];
            if (!decrypt)
                dst[toIdx] = src[fromIdx];
            else
                dst[fromIdx] = src[toIdx];
        }
    }

    private static void GenerateGilbert(int x, int y, int ax, int ay, int bx, int by, int width, List<int> outIndices)
    {
        int w = Math.Abs(ax + ay);
        int h = Math.Abs(bx + by);
        int dax = Math.Sign(ax), day = Math.Sign(ay);
        int dbx = Math.Sign(bx), dby = Math.Sign(by);

        if (h == 1)
        {
            for (int i = 0; i < w; i++) { outIndices.Add(y * width + x); x += dax; y += day; }
            return;
        }
        if (w == 1)
        {
            for (int i = 0; i < h; i++) { outIndices.Add(y * width + x); x += dbx; y += dby; }
            return;
        }

        int ax2 = ax / 2, ay2 = ay / 2;
        int bx2 = bx / 2, by2 = by / 2;
        int w2 = Math.Abs(ax2 + ay2), h2 = Math.Abs(bx2 + by2);

        if (2 * w > 3 * h)
        {
            if ((w2 & 1) != 0 && w > 2) { ax2 += dax; ay2 += day; }
            GenerateGilbert(x, y, ax2, ay2, bx, by, width, outIndices);
            GenerateGilbert(x + ax2, y + ay2, ax - ax2, ay - ay2, bx, by, width, outIndices);
        }
        else
        {
            if ((h2 & 1) != 0 && h > 2) { bx2 += dbx; by2 += dby; }
            GenerateGilbert(x, y, bx2, by2, ax2, ay2, width, outIndices);
            GenerateGilbert(x + bx2, y + by2, ax, ay, bx - bx2, by - by2, width, outIndices);
            GenerateGilbert(x + (ax - dax) + (bx2 - dbx), y + (ay - day) + (by2 - dby), -bx2, -by2, -(ax - ax2), -(ay - ay2), width, outIndices);
        }
    }

    private static int[] BuildPermutation(int n, int seed)
    {
        int[] perm = new int[n];
        for (int i = 0; i < n; i++) perm[i] = i;
        var rng = new Random(seed);
        for (int i = n - 1; i > 0; i--)
        {
            int j = rng.Next(i + 1);
            (perm[i], perm[j]) = (perm[j], perm[i]);
        }
        return perm;
    }

    private static void ApplyBlockShuffle(uint[] src, uint[] dst, int w, int h, int bs, int seed, bool decrypt)
    {
        Array.Copy(src, dst, src.Length);
        int cols = w / bs;
        int rows = h / bs;
        int count = cols * rows;
        if (count <= 1) return;
        int[] perm = BuildPermutation(count, seed);
        for (int i = 0; i < count; i++)
        {
            int srcBlock = decrypt ? perm[i] : i;
            int dstBlock = decrypt ? i : perm[i];
            int sx = (srcBlock % cols) * bs, sy = (srcBlock / cols) * bs;
            int dx = (dstBlock % cols) * bs, dy = (dstBlock / cols) * bs;
            for (int r = 0; r < bs; r++)
            {
                Array.Copy(src, (sy + r) * w + sx, dst, (dy + r) * w + dx, bs);
            }
        }
    }

    private static void ApplyRowColShuffle(uint[] src, uint[] dst, int w, int h, int seed, bool decrypt)
    {
        int[] rowPerm = BuildPermutation(h, seed);
        int[] colPerm = BuildPermutation(w, seed ^ 0x5A5A5A5A);
        uint[] mid = new uint[w * h];

        if (!decrypt)
        {
            for (int y = 0; y < h; y++) Array.Copy(src, y * w, mid, rowPerm[y] * w, w);
            for (int y = 0; y < h; y++)
                for (int x = 0; x < w; x++)
                    dst[y * w + colPerm[x]] = mid[y * w + x];
        }
        else
        {
            for (int y = 0; y < h; y++)
                for (int x = 0; x < w; x++)
                    mid[y * w + x] = src[y * w + colPerm[x]];
            for (int y = 0; y < h; y++) Array.Copy(mid, rowPerm[y] * w, dst, y * w, w);
        }
    }

    private static void ApplyPixelPermutation(uint[] src, uint[] dst, int total, int seed, bool decrypt)
    {
        int[] perm = BuildPermutation(total, seed);
        for (int i = 0; i < total; i++)
        {
            if (!decrypt) dst[perm[i]] = src[i];
            else dst[i] = src[perm[i]];
        }
    }
}
