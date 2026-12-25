using System.Buffers.Binary;
using AngiTQToolbox.Core.Archive;
using SkiaSharp;

namespace AngiTQToolbox.Core.Tools;

public sealed record ImageBatchOptions(
    string OutputFormat = "jpg", int Quality = 88, int MaxDimensionPx = 0, int ScalePercent = 100,
    string NamePrefix = "", string NameSuffix = "", bool SequentialNumbering = false);

public static class ImageBatchEngine
{
    public static readonly string[] SupportedFormats = ["jpg", "png", "webp", "bmp"];

    public static Task<OperationResult> ProcessBatchAsync(
        IReadOnlyList<string> inputPaths, string outputDir, ImageBatchOptions options,
        Action<float, string>? onProgress = null, CancellationToken ct = default) => Task.Run(() =>
    {
        if (inputPaths.Count == 0) return new OperationResult(false, "请先选择至少一张图片");
        try
        {
            Directory.CreateDirectory(outputDir);
            string fmt = (options.OutputFormat ?? "jpg").Trim().TrimStart('.').ToLowerInvariant();
            if (fmt == "jpeg") fmt = "jpg";
            int quality = Math.Clamp(options.Quality, 10, 100);
            int scalePct = Math.Clamp(options.ScalePercent, 10, 200);
            int ok = 0, failed = 0;
            for (int i = 0; i < inputPaths.Count; i++)
            {
                ct.ThrowIfCancellationRequested();
                string src = inputPaths[i];
                if (!File.Exists(src)) { failed++; continue; }
                try
                {
                    using var srcBitmap = SKBitmap.Decode(src);
                    if (srcBitmap == null) { failed++; continue; }
                    int targetW = srcBitmap.Width, targetH = srcBitmap.Height;
                    if (options.MaxDimensionPx > 0)
                    {
                        int maxSide = Math.Max(srcBitmap.Width, srcBitmap.Height);
                        if (maxSide > options.MaxDimensionPx)
                        {
                            double ratio = (double)options.MaxDimensionPx / maxSide;
                            targetW = Math.Max(1, (int)Math.Round(srcBitmap.Width * ratio));
                            targetH = Math.Max(1, (int)Math.Round(srcBitmap.Height * ratio));
                        }
                    }
                    else if (scalePct != 100)
                    {
                        targetW = Math.Max(1, (int)Math.Round(srcBitmap.Width * scalePct / 100.0));
                        targetH = Math.Max(1, (int)Math.Round(srcBitmap.Height * scalePct / 100.0));
                    }
                    SKBitmap workBitmap = srcBitmap;
                    bool ownsWork = false;
                    if (targetW != srcBitmap.Width || targetH != srcBitmap.Height)
                    {
                        var resized = srcBitmap.Resize(new SKImageInfo(targetW, targetH, srcBitmap.ColorType, srcBitmap.AlphaType), new SKSamplingOptions(SKFilterMode.Linear, SKMipmapMode.Linear));
                        if (resized != null) { workBitmap = resized; ownsWork = true; }
                    }
                    try
                    {
                        string stem = Path.GetFileNameWithoutExtension(src);
                        string outStem = options.SequentialNumbering ? $"{options.NamePrefix}{i + 1:D3}{options.NameSuffix}" : $"{options.NamePrefix}{stem}{options.NameSuffix}";
                        if (string.IsNullOrWhiteSpace(outStem)) outStem = $"img_{i + 1:D3}";
                        string outPath = Path.Combine(outputDir, $"{outStem}.{fmt}");
                        if (File.Exists(outPath)) outPath = FileOperationsEngine.DeduplicatePath(outPath);
                        if (fmt == "bmp") SaveBitmapAsBmp24(workBitmap, outPath);
                        else
                        {
                            SKEncodedImageFormat skFmt = fmt switch { "png" => SKEncodedImageFormat.Png, "webp" => SKEncodedImageFormat.Webp, _ => SKEncodedImageFormat.Jpeg };
                            using var img = SKImage.FromBitmap(workBitmap);
                            using var encoded = img.Encode(skFmt, quality);
                            if (encoded == null) { failed++; continue; }
                            using var fs = File.Create(outPath);
                            encoded.SaveTo(fs);
                        }
                        ok++;
                    }
                    finally { if (ownsWork) workBitmap.Dispose(); }
                }
                catch { failed++; }
                onProgress?.Invoke((float)(i + 1) / inputPaths.Count, $"处理图片 ({i + 1}/{inputPaths.Count}): {Path.GetFileName(src)}");
            }
            TroubleshootLogEngine.Info("ImageBatch", $"图片批量处理完成：成功 {ok}，失败 {failed}，格式={fmt.ToUpperInvariant()}，输出={outputDir}");
            return new OperationResult(ok > 0, failed == 0 ? $"批量处理完成：已转换 {ok} 张图片为 {fmt.ToUpperInvariant()}（{outputDir}）" : $"处理完成：成功 {ok} 张，失败 {failed} 张", OutputPath: outputDir);
        }
        catch (OperationCanceledException) { return new OperationResult(false, "已取消图片批处理", IsCancelled: true); }
        catch (Exception ex) { return new OperationResult(false, ex.Message); }
    }, ct);

    private static void SaveBitmapAsBmp24(SKBitmap bmp, string outPath)
    {
        int w = bmp.Width, h = bmp.Height, rowStride = (w * 3 + 3) & ~3, pixelDataSize = rowStride * h, fileSize = 54 + pixelDataSize;
        byte[] header = new byte[54];
        header[0] = (byte)'B'; header[1] = (byte)'M';
        BinaryPrimitives.WriteInt32LittleEndian(header.AsSpan(2, 4), fileSize);
        BinaryPrimitives.WriteInt32LittleEndian(header.AsSpan(10, 4), 54);
        BinaryPrimitives.WriteInt32LittleEndian(header.AsSpan(14, 4), 40);
        BinaryPrimitives.WriteInt32LittleEndian(header.AsSpan(18, 4), w);
        BinaryPrimitives.WriteInt32LittleEndian(header.AsSpan(22, 4), h);
        BinaryPrimitives.WriteInt16LittleEndian(header.AsSpan(26, 2), 1);
        BinaryPrimitives.WriteInt16LittleEndian(header.AsSpan(28, 2), 24);
        BinaryPrimitives.WriteInt32LittleEndian(header.AsSpan(34, 4), pixelDataSize);
        byte[] row = new byte[rowStride];
        using var fs = File.Create(outPath);
        fs.Write(header, 0, header.Length);
        for (int y = h - 1; y >= 0; y--)
        {
            Array.Clear(row);
            for (int x = 0; x < w; x++) { SKColor c = bmp.GetPixel(x, y); int off = x * 3; row[off] = c.Blue; row[off + 1] = c.Green; row[off + 2] = c.Red; }
            fs.Write(row, 0, rowStride);
        }
    }
}
