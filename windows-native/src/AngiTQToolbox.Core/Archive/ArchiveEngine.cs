using System.IO.Compression;
using AngiTQToolbox.Core.Native;

namespace AngiTQToolbox.Core.Archive;

public sealed record CompressOptions(
    string Format = "7z",
    int Level = 5,
    string Password = "",
    bool Solid = true,
    ulong VolumeSizeBytes = 0,
    bool ZipNumberedSplit = true,
    string ZipEncryptionMode = "AES256",
    string Method = "",
    uint DictSizeBytes = 0);

public sealed record ExtractOptions(
    string Password = "",
    uint CodePage = 0,
    bool ExtractToSubfolder = true);

public sealed record OperationResult(bool Success, string Message, bool IsPasswordError = false, bool IsCancelled = false);

public sealed record BinaryCorrectionPlanItem(string SourcePath, string TargetName, string Reason);

public static class ArchiveEngine
{
    public static readonly string[] AllSupportedCompressFormats =
        ["zip", "7z", "tar", "tar.gz", "tar.bz2", "tar.xz", "gz", "bz2", "xz", "wim"];

    public static readonly HashSet<string> StreamOnlyFormats = new(StringComparer.OrdinalIgnoreCase) { "gz", "bz2", "xz" };
    public static readonly HashSet<string> CompoundTarFormats = new(StringComparer.OrdinalIgnoreCase) { "tar.gz", "tar.bz2", "tar.xz" };

    public static bool IsCompoundTarNeeded(string format, IReadOnlyList<string> sourcePaths)
    {
        if (CompoundTarFormats.Contains(format)) return true;
        if (!StreamOnlyFormats.Contains(format)) return false;
        return sourcePaths.Count != 1 || Directory.Exists(sourcePaths[0]);
    }

    public static string ResolveCompressOutputPath(string targetDir, string baseName, string format, IReadOnlyList<string> sourcePaths)
    {
        string fmt = format.ToLowerInvariant();
        string suffix = (StreamOnlyFormats.Contains(fmt) && IsCompoundTarNeeded(fmt, sourcePaths))
            ? $".tar.{fmt}"
            : $".{fmt}";
        string cleanBase = string.IsNullOrWhiteSpace(baseName) ? "Archive" : baseName.Trim();
        return Path.Combine(targetDir, cleanBase + suffix);
    }

    public static List<BinaryCorrectionPlanItem> ScanBinaryCorrections(IEnumerable<string> filePaths)
    {
        var results = new List<BinaryCorrectionPlanItem>();
        foreach (string path in filePaths)
        {
            if (!File.Exists(path)) continue;
            string name = Path.GetFileName(path);

            // 1. Check disguised split-extension cleanup (e.g. .7z.001删 / .part1.rar.mp4)
            string? cleanSplit = SplitArchiveAdvancedEngine.SuggestCleanSplitName(path);
            if (!string.IsNullOrWhiteSpace(cleanSplit) && !cleanSplit.Equals(name, StringComparison.OrdinalIgnoreCase))
            {
                results.Add(new BinaryCorrectionPlanItem(path, cleanSplit, "检测到网盘伪装/污染分卷后缀"));
                continue;
            }

            // 2. Check binary magic mismatch
            var magic = FileDetector.InspectFile(path);
            if (magic.IsDisguised && !string.IsNullOrWhiteSpace(magic.DetectedExt) && magic.DetectedExt != "bin")
            {
                string fixedName = $"{Path.GetFileNameWithoutExtension(path)}.{magic.DetectedExt}";
                if (!fixedName.Equals(name, StringComparison.OrdinalIgnoreCase))
                {
                    results.Add(new BinaryCorrectionPlanItem(path, fixedName, $"文件头真实格式为 {magic.FormatName} (.{magic.DetectedExt})，与当前扩展名不符"));
                }
            }
        }
        return results;
    }

    public static Task<OperationResult> ExtractAsync(
        string archivePath,
        string destDir,
        ExtractOptions options,
        Action<float, string>? onProgress = null,
        CancellationToken ct = default) => Task.Run(() =>
    {
        try
        {
            var smart = SplitArchiveAdvancedEngine.Reconstruct(archivePath);
            var group = new SplitVolumeGroup(smart.PrimaryFile, smart.OrderedVolumes, smart.DetectedFormat, smart.IsMultiVolume);
            var magic = FileDetector.InspectFile(group.PrimaryFile);

            string finalDest = destDir;
            if (options.ExtractToSubfolder)
                finalDest = Path.Combine(destDir, SplitArchiveHelper.GetArchiveBaseName(group.PrimaryFile));
            Directory.CreateDirectory(finalDest);

            if (group.Format == "rar" || magic.EmbeddedArchiveFormat == "rar")
            {
                long offset = magic.EmbeddedArchiveFormat == "rar" ? magic.EmbeddedArchiveOffset : 0L;
                int rarCode = NativeCoreBridge.ExtractRar(group.PrimaryFile, finalDest, options.Password, offset, onProgress, ct);
                if (rarCode == 0) return new OperationResult(true, $"解压完成：{finalDest}");
                if (rarCode == -999 || ct.IsCancellationRequested) return new OperationResult(false, "已取消解压", IsCancelled: true);
                if (rarCode is 22 or 24) return new OperationResult(false, "RAR 密码错误或缺失密码", IsPasswordError: true);
                return new OperationResult(false, $"UnRAR 解压失败（错误码 {rarCode}）");
            }

            if (group.IsMultiVolume && NativeCoreBridge.IsLoaded)
            {
                onProgress?.Invoke(0.01f, "正在校验分卷密码与归档结构...");
                int verify = NativeCoreBridge.VerifyPasswordMultiVolume(group.OrderedVolumes, group.Format, options.Password);
                if (verify == 1)
                    return new OperationResult(false, "压缩包密码错误或需要密码（0% 秒级预检拦截）", IsPasswordError: true);

                var (rc, err) = NativeCoreBridge.DecompressMultiVolume(
                    group.OrderedVolumes, finalDest, group.Format, options.Password, options.CodePage, onProgress, ct);
                if (rc == 0) return new OperationResult(true, $"多分卷零拷贝解压完成：{finalDest}");
                if (rc == 1 || ct.IsCancellationRequested) return new OperationResult(false, "已取消解压", IsCancelled: true);
                return new OperationResult(false, string.IsNullOrWhiteSpace(err) ? "多分卷解压失败" : err, IsPasswordError: IsPasswordErrorMessage(err));
            }

            if (NativeCoreBridge.IsLoaded)
            {
                string fmt = magic.EmbeddedArchiveFormat ?? group.Format;
                if (fmt == "7z")
                {
                    int enc = NativeCoreBridge.Is7zEncrypted(group.PrimaryFile);
                    if (enc == 1 && string.IsNullOrEmpty(options.Password))
                        return new OperationResult(false, "该 7z 压缩包已加密，请输入密码", IsPasswordError: true);
                }

                var (rc, err) = NativeCoreBridge.Decompress(
                    group.PrimaryFile, finalDest, fmt, options.Password, options.CodePage, onProgress, ct);
                if (rc == 0) return new OperationResult(true, $"解压完成：{finalDest}");
                if (rc == 1 || ct.IsCancellationRequested) return new OperationResult(false, "已取消解压", IsCancelled: true);
                return new OperationResult(false, string.IsNullOrWhiteSpace(err) ? "解压失败" : err, IsPasswordError: IsPasswordErrorMessage(err));
            }

            if (group.Format == "zip")
            {
                ZipFile.ExtractToDirectory(group.PrimaryFile, finalDest, overwriteFiles: true);
                onProgress?.Invoke(1.0f, "完成");
                return new OperationResult(true, $"ZIP 解压完成：{finalDest}");
            }

            return new OperationResult(false, "原生压缩引擎 angitq-core.dll 未加载");
        }
        catch (Exception ex)
        {
            return new OperationResult(false, ex.Message, IsPasswordError: IsPasswordErrorMessage(ex.Message));
        }
    }, ct);

    public static Task<OperationResult> CompressAsync(
        IReadOnlyList<string> inputPaths,
        string destArchivePath,
        CompressOptions options,
        Action<float, string>? onProgress = null,
        CancellationToken ct = default) => Task.Run(() =>
    {
        try
        {
            if (inputPaths.Count == 0) return new OperationResult(false, "未选择要压缩的文件");
            string? parentDir = Path.GetDirectoryName(destArchivePath);
            if (!string.IsNullOrEmpty(parentDir)) Directory.CreateDirectory(parentDir);

            string fmt = options.Format.ToLowerInvariant();
            bool isCompound = CompoundTarFormats.Contains(fmt) || (StreamOnlyFormats.Contains(fmt) && IsCompoundTarNeeded(fmt, inputPaths));

            // Two-stage TAR -> GZ / BZ2 / XZ pipeline for compound formats
            if (isCompound && NativeCoreBridge.IsLoaded)
            {
                string outerStream = fmt.StartsWith("tar.") ? fmt[4..] : fmt;
                string tempTar = Path.Combine(Path.GetTempPath(), $"angitq_stage_{Guid.NewGuid():N}.tar");
                try
                {
                    onProgress?.Invoke(0.05f, "阶段 1/2：打包 TAR 归档...");
                    var (rc1, err1) = NativeCoreBridge.Compress(
                        inputPaths, tempTar, "tar", 0, "", false, 0, 0, "",
                        (p, m) => onProgress?.Invoke(p * 0.45f, $"打包 TAR: {m}"), ct);
                    if (rc1 == 1 || ct.IsCancellationRequested) return new OperationResult(false, "已取消压缩", IsCancelled: true);
                    if (rc1 != 0) return new OperationResult(false, string.IsNullOrWhiteSpace(err1) ? "TAR 阶段打包失败" : err1);

                    onProgress?.Invoke(0.50f, $"阶段 2/2：压缩为 .{outerStream}...");
                    bool postSplit = options.VolumeSizeBytes > 0;
                    var (rc2, err2) = NativeCoreBridge.Compress(
                        [tempTar], destArchivePath, outerStream, Math.Max(1, options.Level), "", false,
                        0, 0, "",
                        (p, m) => onProgress?.Invoke(0.50f + p * 0.48f, $"压缩 {outerStream.ToUpperInvariant()}: {m}"), ct);
                    if (rc2 == 1 || ct.IsCancellationRequested) return new OperationResult(false, "已取消压缩", IsCancelled: true);
                    if (rc2 != 0) return new OperationResult(false, string.IsNullOrWhiteSpace(err2) ? "流式压缩失败" : err2);

                    if (postSplit && File.Exists(destArchivePath))
                    {
                        SplitFileIntoNumberedVolumes(destArchivePath, (long)options.VolumeSizeBytes, ct);
                        File.Delete(destArchivePath);
                    }
                    onProgress?.Invoke(1.0f, "完成");
                    return new OperationResult(true, $"压缩完成：{destArchivePath}");
                }
                finally
                {
                    try { if (File.Exists(tempTar)) File.Delete(tempTar); } catch { }
                }
            }

            bool postSplitZip = fmt == "zip" && options.VolumeSizeBytes > 0 && options.ZipNumberedSplit;
            bool postSplitGeneric = fmt != "7z" && fmt != "zip" && options.VolumeSizeBytes > 0;
            ulong nativeVolSize = (postSplitZip || postSplitGeneric) ? 0UL : options.VolumeSizeBytes;

            if (NativeCoreBridge.IsLoaded)
            {
                string methodHint = options.Method;
                if (fmt == "zip" && string.IsNullOrEmpty(methodHint) && !string.IsNullOrEmpty(options.Password))
                    methodHint = options.ZipEncryptionMode;

                var (rc, err) = NativeCoreBridge.Compress(
                    inputPaths,
                    destArchivePath,
                    fmt,
                    options.Level,
                    options.Password,
                    options.Solid,
                    nativeVolSize,
                    options.DictSizeBytes,
                    methodHint,
                    onProgress,
                    ct);

                if (rc == 1 || ct.IsCancellationRequested) return new OperationResult(false, "已取消压缩", IsCancelled: true);
                if (rc != 0) return new OperationResult(false, string.IsNullOrWhiteSpace(err) ? "压缩失败" : err);

                if ((postSplitZip || postSplitGeneric) && File.Exists(destArchivePath))
                {
                    SplitFileIntoNumberedVolumes(destArchivePath, (long)options.VolumeSizeBytes, ct);
                    File.Delete(destArchivePath);
                }

                onProgress?.Invoke(1.0f, "完成");
                return new OperationResult(true, $"压缩完成：{destArchivePath}");
            }

            // Managed ZIP fallback (used in Linux unit tests)
            if (fmt == "zip")
            {
                if (File.Exists(destArchivePath)) File.Delete(destArchivePath);
                using var archive = ZipFile.Open(destArchivePath, ZipArchiveMode.Create);
                foreach (string p in inputPaths)
                {
                    if (File.Exists(p))
                        archive.CreateEntryFromFile(p, Path.GetFileName(p));
                    else if (Directory.Exists(p))
                    {
                        string rootName = Path.GetFileName(p.TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar));
                        foreach (string file in Directory.EnumerateFiles(p, "*", SearchOption.AllDirectories))
                        {
                            string rel = Path.Combine(rootName, Path.GetRelativePath(p, file)).Replace('\\', '/');
                            archive.CreateEntryFromFile(file, rel);
                        }
                    }
                }
                if (postSplitZip)
                {
                    SplitFileIntoNumberedVolumes(destArchivePath, (long)options.VolumeSizeBytes, ct);
                    File.Delete(destArchivePath);
                }
                onProgress?.Invoke(1.0f, "完成");
                return new OperationResult(true, $"ZIP 压缩完成：{destArchivePath}");
            }

            return new OperationResult(false, "原生压缩引擎 angitq-core.dll 未加载");
        }
        catch (Exception ex)
        {
            return new OperationResult(false, ex.Message);
        }
    }, ct);

    public static Task<(List<ArchiveEntryInfo> Entries, string Error)> ListEntriesAsync(
        string archivePath,
        string password = "",
        uint codePage = 0) => Task.Run(() =>
    {
        var smart = SplitArchiveAdvancedEngine.Reconstruct(archivePath);
        var group = new SplitVolumeGroup(smart.PrimaryFile, smart.OrderedVolumes, smart.DetectedFormat, smart.IsMultiVolume);
        var magic = FileDetector.InspectFile(group.PrimaryFile);

        if (group.Format == "rar" || magic.EmbeddedArchiveFormat == "rar")
        {
            long offset = magic.EmbeddedArchiveFormat == "rar" ? magic.EmbeddedArchiveOffset : 0L;
            return NativeCoreBridge.ListRarEntries(group.PrimaryFile, password, offset);
        }
        if (group.IsMultiVolume && NativeCoreBridge.IsLoaded)
            return NativeCoreBridge.ListEntriesMultiVolume(group.OrderedVolumes, group.Format, password, codePage);
        if (NativeCoreBridge.IsLoaded)
            return NativeCoreBridge.ListEntries(group.PrimaryFile, magic.EmbeddedArchiveFormat ?? group.Format, password, codePage);

        if (group.Format == "zip")
        {
            try
            {
                using var zip = ZipFile.OpenRead(group.PrimaryFile);
                var list = zip.Entries.Select(e => new ArchiveEntryInfo(e.FullName, (ulong)e.Length, e.FullName.EndsWith('/'))).ToList();
                return (list, string.Empty);
            }
            catch (Exception ex) { return (new List<ArchiveEntryInfo>(), ex.Message); }
        }
        return (new List<ArchiveEntryInfo>(), "原生引擎未加载");
    });

    public static IReadOnlyList<string> SplitFileIntoNumberedVolumes(string sourceFile, long volumeSizeBytes, CancellationToken ct = default)
    {
        var parts = new List<string>();
        byte[] buffer = new byte[1024 * 1024];
        using var input = new FileStream(sourceFile, FileMode.Open, FileAccess.Read, FileShare.Read, buffer.Length, FileOptions.SequentialScan);
        int partIdx = 1;
        while (input.Position < input.Length)
        {
            ct.ThrowIfCancellationRequested();
            string partPath = $"{sourceFile}.{partIdx:D3}";
            long remaining = volumeSizeBytes;
            using (var output = new FileStream(partPath, FileMode.Create, FileAccess.Write, FileShare.None, buffer.Length))
            {
                while (remaining > 0)
                {
                    int toRead = (int)Math.Min(buffer.Length, remaining);
                    int got = input.Read(buffer, 0, toRead);
                    if (got <= 0) break;
                    output.Write(buffer, 0, got);
                    remaining -= got;
                }
            }
            parts.Add(partPath);
            partIdx++;
        }
        return parts;
    }

    private static bool IsPasswordErrorMessage(string msg)
    {
        if (string.IsNullOrEmpty(msg)) return false;
        string lower = msg.ToLowerInvariant();
        return lower.Contains("password") || lower.Contains("wrong") || lower.Contains("encrypted") || lower.Contains("crc") || lower.Contains("data error");
    }

    public static async Task<Tools.ConflictCheckResult> DetectExtractConflictsAsync(
        string archivePath, string destDir, string password = "", uint codePage = 0, bool extractToSubfolder = true)
    {
        string finalDest = extractToSubfolder ? Path.Combine(destDir, SplitArchiveHelper.GetArchiveBaseName(archivePath)) : destDir;
        if (!Directory.Exists(finalDest)) return new Tools.ConflictCheckResult(0, [], false);

        var (entries, _) = await ListEntriesAsync(archivePath, password, codePage);
        var samples = new List<string>();
        int count = 0;
        foreach (var e in entries)
        {
            if (e.IsDirectory) continue;
            string rel = e.Name.Replace('/', Path.DirectorySeparatorChar).TrimStart(Path.DirectorySeparatorChar);
            if (File.Exists(Path.Combine(finalDest, rel)))
            {
                count++;
                if (samples.Count < 6) samples.Add(e.Name);
            }
        }
        return new Tools.ConflictCheckResult(count, samples, false);
    }

    public static void MoveArchiveAndVolumesToFailedDir(string archivePath, string failedDir)
    {
        Directory.CreateDirectory(failedDir);
        var smart = SplitArchiveAdvancedEngine.Reconstruct(archivePath);
        foreach (string vol in smart.OrderedVolumes)
        {
            if (File.Exists(vol))
                Tools.FileOperationsEngine.ExecuteTransfer(vol, failedDir, isMove: true, Tools.ConflictStrategy.Rename);
        }
    }
}
