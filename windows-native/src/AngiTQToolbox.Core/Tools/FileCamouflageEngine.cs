using AngiTQToolbox.Core.Archive;

namespace AngiTQToolbox.Core.Tools;

public static class FileCamouflageEngine
{
    /// <summary>
    /// Creates an image/video seed (图种/视频种) by concatenating carrier media + archive payload
    /// (zero-recompression append for existing ZIP/7Z/RAR, or native fast packing of arbitrary files).
    /// </summary>
    public static async Task<OperationResult> CreateSeedAsync(
        string carrierMediaPath,
        IReadOnlyList<string> payloadPaths,
        string outputPath,
        string archiveFormat = "7z",
        string password = "",
        bool directAppendExistingArchive = false,
        Action<float, string>? onProgress = null,
        CancellationToken ct = default)
    {
        if (!File.Exists(carrierMediaPath))
            return new OperationResult(false, "载体图片或视频不存在");
        if (payloadPaths.Count == 0)
            return new OperationResult(false, "未选择要隐藏的文件");

        string? tempArchive = null;
        try
        {
            string archiveToAppend;
            if (archiveFormat.Equals("rar", StringComparison.OrdinalIgnoreCase))
            {
                if (payloadPaths.Count != 1 || !File.Exists(payloadPaths[0]))
                    return new OperationResult(false, "RAR模式请添加单个由 WinRAR/RAR 官方压缩软件制作好的 .rar 压缩包");
                var rarMagic = FileDetector.InspectFile(payloadPaths[0]);
                bool isRarFile = payloadPaths[0].EndsWith(".rar", StringComparison.OrdinalIgnoreCase)
                    || string.Equals(rarMagic.DetectedExt, "rar", StringComparison.OrdinalIgnoreCase);
                if (!isRarFile)
                    return new OperationResult(false, "RAR模式仅支持直接零重压拼接 .rar 压缩包，请选择由 WinRAR/RAR 制作好的加密/普通 .rar 文件");
                archiveToAppend = payloadPaths[0];
                onProgress?.Invoke(0.35f, "正在零重压拼接 RAR 压缩包...");
            }
            else if (directAppendExistingArchive && payloadPaths.Count == 1 && File.Exists(payloadPaths[0]))
            {
                archiveToAppend = payloadPaths[0];
                onProgress?.Invoke(0.35f, "正在零重压拼接归档...");
            }
            else
            {
                string ext = archiveFormat.Equals("zip", StringComparison.OrdinalIgnoreCase) ? "zip" : "7z";
                tempArchive = Path.Combine(Path.GetTempPath(), $"angitq-camo-{Guid.NewGuid():N}.{ext}");
                var packRes = await ArchiveEngine.CompressAsync(
                    payloadPaths,
                    tempArchive,
                    new CompressOptions(Format: ext, Level: 5, Password: password, Solid: true),
                    (p, s) => onProgress?.Invoke(p * 0.7f, $"正在打包隐藏载荷：{s}"),
                    ct);
                if (!packRes.Success) return packRes;
                archiveToAppend = tempArchive;
            }

            string? outDir = Path.GetDirectoryName(outputPath);
            if (!string.IsNullOrEmpty(outDir)) Directory.CreateDirectory(outDir);

            await Task.Run(() =>
            {
                byte[] buf = new byte[1024 * 1024];
                using var dst = new FileStream(outputPath, FileMode.Create, FileAccess.Write, FileShare.None, buf.Length);
                using (var carrier = new FileStream(carrierMediaPath, FileMode.Open, FileAccess.Read, FileShare.Read, buf.Length, FileOptions.SequentialScan))
                {
                    carrier.CopyTo(dst, buf.Length);
                }
                onProgress?.Invoke(0.82f, "正在写入隐藏归档尾部...");
                using (var arc = new FileStream(archiveToAppend, FileMode.Open, FileAccess.Read, FileShare.Read, buf.Length, FileOptions.SequentialScan))
                {
                    arc.CopyTo(dst, buf.Length);
                }
            }, ct);

            onProgress?.Invoke(1.0f, "伪装完成");
            return new OperationResult(true, $"伪装成功：{outputPath}");
        }
        finally
        {
            if (tempArchive != null && File.Exists(tempArchive))
            {
                try { File.Delete(tempArchive); } catch { }
            }
        }
    }

    /// <summary>
    /// Detects and restores the hidden archive embedded at the tail of an image/video seed.
    /// </summary>
    public static Task<OperationResult> RestoreSeedArchiveAsync(
        string seedFilePath,
        string outputDir,
        CancellationToken ct = default) => Task.Run(() =>
    {
        var embedded = FileDetector.ScanEmbeddedArchive(seedFilePath);
        if (embedded == null)
            return new OperationResult(false, "未在该文件尾部检测到隐藏压缩包（ZIP / 7Z / RAR）");

        Directory.CreateDirectory(outputDir);
        string baseName = Path.GetFileNameWithoutExtension(seedFilePath);
        string restoredPath = FileOperationsEngine.DeduplicatePath(Path.Combine(outputDir, $"{baseName}_restored.{embedded.Value.Format}"));

        byte[] buf = new byte[1024 * 1024];
        using var src = new FileStream(seedFilePath, FileMode.Open, FileAccess.Read, FileShare.Read, buf.Length, FileOptions.SequentialScan);
        src.Seek(embedded.Value.Offset, SeekOrigin.Begin);
        using var dst = new FileStream(restoredPath, FileMode.Create, FileAccess.Write, FileShare.None, buf.Length);
        int got;
        while ((got = src.Read(buf, 0, buf.Length)) > 0)
        {
            ct.ThrowIfCancellationRequested();
            dst.Write(buf, 0, got);
        }
        return new OperationResult(true, $"已还原隐藏归档：{restoredPath}");
    }, ct);
}
