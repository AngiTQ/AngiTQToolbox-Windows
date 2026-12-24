using System.Globalization;
using System.Runtime.InteropServices;
using System.Security.Cryptography;
using System.Text;
using SkiaSharp;

namespace AngiTQToolbox.Core.Tools;

public enum ConfusionAlgorithm
{
    /// <summary>空间曲线混淆（番茄图) - Hilbert 2D curve cyclic shift (Android exact)</summary>
    TomatoScramble = 0,
    /// <summary>方块混淆（B) - 32x32 block grid MD5 permutation (Android exact)</summary>
    BlockScramble = 1,
    /// <summary>像素混淆（C) - Per-pixel MD5 shuffle for width &amp; height (Android exact)</summary>
    PerPixelScramble = 2,
    /// <summary>行像素混淆（C2) - Row-pixel MD5 shuffle (Android exact)</summary>
    RowPixelScramble = 3,
    /// <summary>兼容PE：行模式（PE1) - Logistic chaotic map row shuffle (Android exact)</summary>
    PicEncryptRow = 4,
    /// <summary>兼容PE：行+列（PE2) - Logistic chaotic map row+col shuffle (Android exact)</summary>
    PicEncryptRowColumn = 5,

    // Legacy aliases for test/code compatibility
    Gilbert2D = TomatoScramble,
    BlockShuffle = BlockScramble,
    RowColShuffle = RowPixelScramble,
    PixelXorShuffle = PerPixelScramble
}

public static class ImageConfusionEngine
{
    public static readonly string[] AndroidModeNames =
    [
        "空间曲线混淆（番茄图)",
        "方块混淆（B)",
        "像素混淆（C)",
        "行像素混淆（C2)",
        "兼容PE：行模式（PE1)",
        "兼容PE：行+列（PE2)"
    ];

    public static string GetDefaultKey(ConfusionAlgorithm algo) =>
        algo == ConfusionAlgorithm.TomatoScramble ? "1.0" : "0.666";

    /// <summary>
    /// Android-exact 6-algorithm image confusion &amp; decryption (bit-for-bit compatible with Android ImageConfusion.kt).
    /// </summary>
    public static Task<bool> ProcessImageAsync(
        string inputPath,
        string outputPath,
        ConfusionAlgorithm algorithm,
        bool decrypt,
        string keyInput,
        CancellationToken ct = default) => Task.Run(() =>
    {
        if (!File.Exists(inputPath)) return false;
        using var srcBitmap = SKBitmap.Decode(inputPath);
        if (srcBitmap == null || srcBitmap.Width <= 0 || srcBitmap.Height <= 0) return false;

        int w = srcBitmap.Width;
        int h = srcBitmap.Height;
        using var work = new SKBitmap(w, h, SKColorType.Bgra8888, SKAlphaType.Unpremul);
        if (!srcBitmap.CopyTo(work, SKColorType.Bgra8888))
        {
            using var canvas = new SKCanvas(work);
            canvas.DrawBitmap(srcBitmap, 0, 0);
        }

        int[] pixels = new int[w * h];
        Marshal.Copy(work.GetPixels(), pixels, 0, pixels.Length);

        string defaultKeyStr = GetDefaultKey(algorithm);
        double defaultKeyVal = algorithm == ConfusionAlgorithm.TomatoScramble ? 1.0 : 0.666;
        bool parsedOk = double.TryParse(keyInput?.Trim(), NumberStyles.Float, CultureInfo.InvariantCulture, out double parsedKey)
                        && !double.IsNaN(parsedKey) && !double.IsInfinity(parsedKey);
        double keyVal = parsedOk ? parsedKey : defaultKeyVal;
        string keyStr = string.IsNullOrWhiteSpace(keyInput) ||
                        keyInput.Contains("NaN", StringComparison.OrdinalIgnoreCase) ||
                        keyInput.Contains("Infinity", StringComparison.OrdinalIgnoreCase)
            ? defaultKeyStr
            : keyInput.Trim();

        ct.ThrowIfCancellationRequested();

        (int[] outPixels, int outW, int outH) = algorithm switch
        {
            ConfusionAlgorithm.TomatoScramble => TomatoScramble(pixels, w, h, keyVal, decrypt),
            ConfusionAlgorithm.BlockScramble => BlockScramble(pixels, w, h, keyStr, decrypt, 32, 32),
            ConfusionAlgorithm.PerPixelScramble => PerPixelScramble(pixels, w, h, keyStr, decrypt),
            ConfusionAlgorithm.RowPixelScramble => RowPixelScramble(pixels, w, h, keyStr, decrypt),
            ConfusionAlgorithm.PicEncryptRow => PicEncryptRowScramble(pixels, w, h, keyVal, decrypt),
            ConfusionAlgorithm.PicEncryptRowColumn => PicEncryptRowColumnScramble(pixels, w, h, keyVal, decrypt),
            _ => (pixels, w, h)
        };

        ct.ThrowIfCancellationRequested();

        using var outBmp = new SKBitmap(outW, outH, SKColorType.Bgra8888, SKAlphaType.Unpremul);
        Marshal.Copy(outPixels, 0, outBmp.GetPixels(), outPixels.Length);

        string? dir = Path.GetDirectoryName(outputPath);
        if (!string.IsNullOrEmpty(dir)) Directory.CreateDirectory(dir);

        using var img = SKImage.FromBitmap(outBmp);
        using var encoded = img.Encode(SKEncodedImageFormat.Png, 100);
        using var fs = new FileStream(outputPath, FileMode.Create, FileAccess.Write, FileShare.None);
        encoded.SaveTo(fs);
        return true;
    }, ct);

    /// <summary>Legacy integer-seed overload for unit test compatibility.</summary>
    public static Task<bool> ProcessImageAsync(
        string inputPath,
        string outputPath,
        ConfusionAlgorithm algorithm,
        bool decrypt,
        int seed = 202601,
        int blockSize = 16,
        CancellationToken ct = default)
    {
        string key = algorithm == ConfusionAlgorithm.TomatoScramble
            ? "1.0"
            : (seed == 202601 ? "0.666" : seed.ToString(CultureInfo.InvariantCulture));
        return ProcessImageAsync(inputPath, outputPath, algorithm, decrypt, key, ct);
    }

    // ===================== MD5 PSEUDO-RANDOM SHUFFLE (ANDROID EXACT) =====================

    private static int[] Md5Shuffle(string key, int length)
    {
        int len = Math.Max(1, length);
        int[] arr = new int[len];
        for (int i = 0; i < len; i++) arr[i] = i;

        byte[] keyBytes = Encoding.UTF8.GetBytes(key);
        byte[] buf = new byte[keyBytes.Length + 12];
        Buffer.BlockCopy(keyBytes, 0, buf, 0, keyBytes.Length);
        Span<byte> hash = stackalloc byte[16];
        Span<byte> digits = stackalloc byte[10];

        for (int i = len - 1; i >= 1; i--)
        {
            int count = 0;
            int temp = i;
            while (temp > 0)
            {
                digits[count++] = (byte)('0' + (temp % 10));
                temp /= 10;
            }
            int pos = keyBytes.Length;
            for (int d = count - 1; d >= 0; d--)
                buf[pos++] = digits[d];

            MD5.HashData(buf.AsSpan(0, pos), hash);

            int c0 = (hash[0] & 0xFF) >> 4;
            int c1 = hash[0] & 0x0F;
            int c2 = (hash[1] & 0xFF) >> 4;
            int c3 = hash[1] & 0x0F;
            int c4 = (hash[2] & 0xFF) >> 4;
            int c5 = hash[2] & 0x0F;
            int c6 = (hash[3] & 0xFF) >> 4;

            int value = (c0 << 24) | (c1 << 20) | (c2 << 16) | (c3 << 12) | (c4 << 8) | (c5 << 4) | c6;
            int rand = value % (i + 1);
            (arr[rand], arr[i]) = (arr[i], arr[rand]);
        }
        return arr;
    }

    // ===================== LOGISTIC CHAOTIC MAP (ANDROID EXACT) =====================

    private static void StableIndexSort(int[] positions, double[] values, int[] temp, int left, int right)
    {
        if (left >= right) return;
        int mid = (left + right) >>> 1;
        StableIndexSort(positions, values, temp, left, mid);
        StableIndexSort(positions, values, temp, mid + 1, right);

        int i = left, j = mid + 1, k = left;
        while (i <= mid && j <= right)
        {
            int idxA = positions[i];
            int idxB = positions[j];
            double vA = values[idxA];
            double vB = values[idxB];
            int cmp = double.IsNaN(vA) && double.IsNaN(vB) ? 0
                : double.IsNaN(vA) ? 1
                : double.IsNaN(vB) ? -1
                : vA < vB ? -1
                : vA > vB ? 1
                : 0;
            if (cmp <= 0) { temp[k++] = idxA; i++; }
            else { temp[k++] = idxB; j++; }
        }
        while (i <= mid) temp[k++] = positions[i++];
        while (j <= right) temp[k++] = positions[j++];
        Array.Copy(temp, left, positions, left, right - left + 1);
    }

    private static double GetLogisticSortedPositions(
        double xStart, int size, double[] valuesBuf, int[] posBuf, int[] tempBuf)
    {
        int len = Math.Max(1, size);
        double x = (double.IsNaN(xStart) || double.IsInfinity(xStart) || xStart <= 0.0 || xStart >= 1.0) ? 0.666 : xStart;
        valuesBuf[0] = x;
        posBuf[0] = 0;
        for (int i = 1; i < len; i++)
        {
            x = 3.9999999 * x * (1.0 - x);
            if (double.IsNaN(x) || double.IsInfinity(x) || x <= 0.0 || x >= 1.0)
                x = (i * 0.1234567) % 0.9 + 0.05;
            valuesBuf[i] = x;
            posBuf[i] = i;
        }
        double lastX = valuesBuf[len - 1];
        StableIndexSort(posBuf, valuesBuf, tempBuf, 0, len - 1);
        return lastX;
    }

    private static int FloorDiv(int a, int b)
    {
        int q = a / b;
        int r = a % b;
        if (r != 0 && ((a ^ b) < 0)) q--;
        return q;
    }

    // ===================== 1. TOMATO SCRAMBLE (HILBERT 2D CURVE) =====================

    private static (int[], int, int) TomatoScramble(int[] pixels, int w, int h, double key, bool decrypt)
    {
        int pixelCount = w * h;
        double validKey = (double.IsNaN(key) || double.IsInfinity(key) || key <= 0.0 || key > 1.618) ? 1.0 : key;
        // Match Java Math.round (floor(x + 0.5))
        int offset = (int)Math.Floor((Math.Sqrt(5.0) - 1.0) / 2.0 * pixelCount * validKey + 0.5);
        offset = Math.Clamp(offset, 0, Math.Max(0, pixelCount - 1));

        int[] positions = new int[pixelCount];
        int pos = 0;

        void Generate2D(int x, int y, int ax, int ay, int bx, int by)
        {
            int w2d = Math.Abs(ax + ay);
            int h2d = Math.Abs(bx + by);
            int dax = Math.Sign(ax), day = Math.Sign(ay);
            int dbx = Math.Sign(bx), dby = Math.Sign(by);

            if (h2d == 1)
            {
                int cx = x, cy = y;
                for (int i = 0; i < w2d; i++)
                {
                    if (pos < pixelCount)
                        positions[pos++] = Math.Clamp(cx + cy * w, 0, pixelCount - 1);
                    cx += dax; cy += day;
                }
                return;
            }
            if (w2d == 1)
            {
                int cx = x, cy = y;
                for (int i = 0; i < h2d; i++)
                {
                    if (pos < pixelCount)
                        positions[pos++] = Math.Clamp(cx + cy * w, 0, pixelCount - 1);
                    cx += dbx; cy += dby;
                }
                return;
            }

            int ax2 = FloorDiv(ax, 2), ay2 = FloorDiv(ay, 2);
            int bx2 = FloorDiv(bx, 2), by2 = FloorDiv(by, 2);
            int w2 = Math.Abs(ax2 + ay2);
            int h2 = Math.Abs(bx2 + by2);

            if (2 * w2d > 3 * h2d)
            {
                if ((w2 & 1) == 1 && w2d > 2) { ax2 += dax; ay2 += day; }
                Generate2D(x, y, ax2, ay2, bx, by);
                Generate2D(x + ax2, y + ay2, ax - ax2, ay - ay2, bx, by);
            }
            else
            {
                if ((h2 & 1) == 1 && h2d > 2) { bx2 += dbx; by2 += dby; }
                Generate2D(x, y, bx2, by2, ax2, ay2);
                Generate2D(x + bx2, y + by2, ax, ay, bx - bx2, by - by2);
                Generate2D(x + (ax - dax) + (bx2 - dbx), y + (ay - day) + (by2 - dby), -bx2, -by2, -(ax - ax2), -(ay - ay2));
            }
        }

        if (w >= h) Generate2D(0, 0, w, 0, 0, h);
        else Generate2D(0, 0, 0, h, w, 0);

        while (pos < pixelCount) { positions[pos] = pos; pos++; }

        int loopPos = Math.Clamp(pixelCount - offset, 0, pixelCount);
        int[] newPixels = new int[pixelCount];

        if (!decrypt)
        {
            for (int i = 0; i < loopPos; i++) newPixels[positions[i + offset]] = pixels[positions[i]];
            for (int i = loopPos; i < pixelCount; i++) newPixels[positions[i - loopPos]] = pixels[positions[i]];
        }
        else
        {
            for (int i = 0; i < loopPos; i++) newPixels[positions[i]] = pixels[positions[i + offset]];
            for (int i = loopPos; i < pixelCount; i++) newPixels[positions[i]] = pixels[positions[i - loopPos]];
        }
        return (newPixels, w, h);
    }

    // ===================== 2. BLOCK SCRAMBLE (32x32 MD5) =====================

    private static (int[], int, int) BlockScramble(int[] pixels, int width, int height, string key, bool decrypt, int xb, int yb)
    {
        string keyStr = string.IsNullOrEmpty(key) ? "0.666" : key;
        xb = Math.Max(1, xb);
        yb = Math.Max(1, yb);
        int[] xArray = Md5Shuffle(keyStr, xb);
        int[] yArray = Md5Shuffle(keyStr, yb);

        int newWidth = (width % xb > 0) ? width + xb - (width % xb) : width;
        int newHeight = (height % yb > 0) ? height + yb - (height % yb) : height;
        int blockW = Math.Max(1, newWidth / xb);
        int blockH = Math.Max(1, newHeight / yb);

        int[] newPixels = new int[newWidth * newHeight];
        if (!decrypt)
        {
            for (int j = 0; j < newHeight; j++)
            {
                int destRow = j * newWidth;
                int blockY = j / blockH;
                int xBlockVal = xArray[blockY % xb];
                for (int i = 0; i < newWidth; i++)
                {
                    int n = j;
                    int m = (xBlockVal * blockW + i) % newWidth;
                    m = xArray[(m / blockW) % xb] * blockW + (m % blockW);
                    n = (yArray[(m / blockW) % yb] * blockH + n) % newHeight;
                    n = yArray[(n / blockH) % yb] * blockH + (n % blockH);
                    int srcX = (m % width + width) % width;
                    int srcY = (n % height + height) % height;
                    int srcIdx = srcX + srcY * width;
                    if ((uint)srcIdx < (uint)pixels.Length)
                        newPixels[destRow + i] = pixels[srcIdx];
                }
            }
        }
        else
        {
            for (int j = 0; j < newHeight; j++)
            {
                int blockY = j / blockH;
                int xBlockVal = xArray[blockY % xb];
                int srcY = (j % height + height) % height;
                for (int i = 0; i < newWidth; i++)
                {
                    int n = j;
                    int m = (xBlockVal * blockW + i) % newWidth;
                    m = xArray[(m / blockW) % xb] * blockW + (m % blockW);
                    n = (yArray[(m / blockW) % yb] * blockH + n) % newHeight;
                    n = yArray[(n / blockH) % yb] * blockH + (n % blockH);
                    int destX = (m % newWidth + newWidth) % newWidth;
                    int destY = (n % newHeight + newHeight) % newHeight;
                    int srcX = (i % width + width) % width;
                    int destIdx = destX + destY * newWidth;
                    int srcIdx = srcX + srcY * width;
                    if ((uint)destIdx < (uint)newPixels.Length && (uint)srcIdx < (uint)pixels.Length)
                        newPixels[destIdx] = pixels[srcIdx];
                }
            }
        }
        return (newPixels, newWidth, newHeight);
    }

    // ===================== 3. ROW PIXEL SCRAMBLE (MD5) =====================

    private static (int[], int, int) RowPixelScramble(int[] pixels, int width, int height, string key, bool decrypt)
    {
        string keyStr = string.IsNullOrEmpty(key) ? "0.666" : key;
        int[] xArray = Md5Shuffle(keyStr, width);
        int[] newPixels = new int[width * height];

        if (!decrypt)
        {
            for (int j = 0; j < height; j++)
            {
                int rowX = xArray[j % width];
                int offset = j * width;
                for (int i = 0; i < width; i++)
                    newPixels[offset + i] = pixels[offset + xArray[(rowX + i) % width]];
            }
        }
        else
        {
            for (int j = 0; j < height; j++)
            {
                int rowX = xArray[j % width];
                int offset = j * width;
                for (int i = 0; i < width; i++)
                    newPixels[offset + xArray[(rowX + i) % width]] = pixels[offset + i];
            }
        }
        return (newPixels, width, height);
    }

    // ===================== 4. PER PIXEL SCRAMBLE (MD5) =====================

    private static (int[], int, int) PerPixelScramble(int[] pixels, int width, int height, string key, bool decrypt)
    {
        string keyStr = string.IsNullOrEmpty(key) ? "0.666" : key;
        int[] xArray = Md5Shuffle(keyStr, width);
        int[] yArray = Md5Shuffle(keyStr, height);
        int[] newPixels = new int[width * height];

        if (!decrypt)
        {
            for (int j = 0; j < height; j++)
            {
                int rowX = xArray[j % width];
                int destOffset = j * width;
                for (int i = 0; i < width; i++)
                {
                    int m = xArray[(rowX + i) % width];
                    int rowY = yArray[m % height];
                    int n = yArray[(rowY + j) % height];
                    newPixels[destOffset + i] = pixels[m + n * width];
                }
            }
        }
        else
        {
            for (int j = 0; j < height; j++)
            {
                int rowX = xArray[j % width];
                int srcOffset = j * width;
                for (int i = 0; i < width; i++)
                {
                    int m = xArray[(rowX + i) % width];
                    int rowY = yArray[m % height];
                    int n = yArray[(rowY + j) % height];
                    newPixels[m + n * width] = pixels[srcOffset + i];
                }
            }
        }
        return (newPixels, width, height);
    }

    // ===================== 5. PICENCRYPT ROW (PE1) =====================

    private static (int[], int, int) PicEncryptRowScramble(int[] pixels, int width, int height, double key, bool decrypt)
    {
        double validKey = (double.IsNaN(key) || double.IsInfinity(key) || key <= 0.0 || key >= 1.0) ? 0.666 : key;
        double[] valuesBuf = new double[width];
        int[] posBuf = new int[width];
        int[] tempBuf = new int[width];
        GetLogisticSortedPositions(validKey, width, valuesBuf, posBuf, tempBuf);

        int[] newPixels = new int[width * height];
        if (!decrypt)
        {
            for (int j = 0; j < height; j++)
            {
                int offset = j * width;
                for (int i = 0; i < width; i++) newPixels[offset + i] = pixels[offset + posBuf[i]];
            }
        }
        else
        {
            for (int j = 0; j < height; j++)
            {
                int offset = j * width;
                for (int i = 0; i < width; i++) newPixels[offset + posBuf[i]] = pixels[offset + i];
            }
        }
        return (newPixels, width, height);
    }

    // ===================== 6. PICENCRYPT ROW+COLUMN (PE2) =====================

    private static (int[], int, int) PicEncryptRowColumnScramble(int[] pixels, int width, int height, double key, bool decrypt)
    {
        double validKey = (double.IsNaN(key) || double.IsInfinity(key) || key <= 0.0 || key >= 1.0) ? 0.666 : key;
        int maxDim = Math.Max(width, height);
        double[] valuesBuf = new double[maxDim];
        int[] posBuf = new int[maxDim];
        int[] tempBuf = new int[maxDim];

        int[] bufA = (int[])pixels.Clone();
        int[] bufB = (int[])pixels.Clone();

        if (!decrypt)
        {
            double x = validKey;
            for (int j = 0; j < height; j++)
            {
                x = GetLogisticSortedPositions(x, width, valuesBuf, posBuf, tempBuf);
                int offset = j * width;
                for (int i = 0; i < width; i++) bufA[offset + i] = bufB[offset + posBuf[i]];
            }
            x = validKey;
            for (int i = 0; i < width; i++)
            {
                x = GetLogisticSortedPositions(x, height, valuesBuf, posBuf, tempBuf);
                for (int j = 0; j < height; j++) bufB[i + j * width] = bufA[i + posBuf[j] * width];
            }
        }
        else
        {
            double x = validKey;
            for (int i = 0; i < width; i++)
            {
                x = GetLogisticSortedPositions(x, height, valuesBuf, posBuf, tempBuf);
                for (int j = 0; j < height; j++) bufA[i + posBuf[j] * width] = bufB[i + j * width];
            }
            x = validKey;
            for (int j = 0; j < height; j++)
            {
                x = GetLogisticSortedPositions(x, width, valuesBuf, posBuf, tempBuf);
                int offset = j * width;
                for (int i = 0; i < width; i++) bufB[offset + posBuf[i]] = bufA[offset + i];
            }
        }
        return (bufB, width, height);
    }
}
