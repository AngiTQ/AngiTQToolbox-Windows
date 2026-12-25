using System.Formats.Tar;
using System.IO.Compression;
using System.Runtime.InteropServices;
using System.Text.RegularExpressions;
using AngiTQToolbox.Core.Native;
using AngiTQToolbox.Core.Tools;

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
    bool ExtractToSubfolder = true,
    bool NestedExtract = true,
    int MaxNestedDepth = 3,
    bool DeleteSourceAfterExtract = false,
    IReadOnlyList<string>? PasswordBook = null,
    bool SmartUnwrapSingleFolder = true,
    bool AutoTryPasswordBook = false,
    Tools.ConflictStrategy ConflictStrategy = Tools.ConflictStrategy.Overwrite);

public sealed record OperationResult(
    bool Success,
    string Message,
    bool IsPasswordError = false,
    bool IsCancelled = false,
    string? OutputPath = null);

public sealed record BinaryCorrectionPlanItem(string SourcePath, string TargetName, string Reason);

public static partial class ArchiveEngine
{
    public static readonly string[] AllSupportedCompressFormats =
        ["zip", "7z", "tar", "tar.gz", "tar.bz2", "tar.xz", "gz", "bz2", "xz", "wim"];

    public static readonly HashSet<string> StreamOnlyFormats = new(StringComparer.OrdinalIgnoreCase) { "gz", "bz2", "xz" };
    public static readonly HashSet<string> CompoundTarFormats = new(StringComparer.OrdinalIgnoreCase) { "tar.gz", "tar.bz2", "tar.xz" };

    // Nested extraction whitelist & protection lists (100% synced with Android ArchiveEngine)
    private static readonly HashSet<string> NestedExtractableExtensions = new(StringComparer.OrdinalIgnoreCase)
    {
        "zip", "7z", "rar", "tar", "gz", "bz2", "xz", "tgz", "tbz", "tbz2", "txz", "zst", "tzst",
        "cab", "arj", "lzh", "lha", "cpio"
    };

    private static readonly HashSet<string> ProtectedContainerExtensions = new(StringComparer.OrdinalIgnoreCase)
    {
        "apk", "apks", "xapk", "apkm", "jar", "aar", "war", "ear",
        "docx", "xlsx", "pptx", "docm", "xlsm", "pptm", "odt", "ods", "odp",
        "epub", "cbz", "cbr", "cb7", "cbt", "iso", "img", "dmg", "wim",
        "exe", "msi", "dll", "so", "deb", "rpm", "nupkg", "vsix", "crx", "xpi",
        "jpg", "jpeg", "png", "gif", "webp", "bmp", "mp4", "mkv", "avi", "mov", "mp3", "flac", "wav", "pdf"
    };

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

    /// <summary>
    /// Full Android-parity binary split & magic-header scanner.
    /// Detects false splits, true split topology errors, obfuscated names, and extension mismatches.
    /// </summary>
    public static List<BinaryCorrectionPlanItem> ScanBinaryCorrections(IEnumerable<string> filePaths)
    {
        var planned = SplitArchiveBinaryInspector.PlanBatchCorrections(filePaths);
        return planned
            .Where(p => p.NeedsFix && !string.IsNullOrWhiteSpace(p.SuggestedName))
            .Select(p => new BinaryCorrectionPlanItem(p.FilePath, p.SuggestedName!, $"【{p.CategoryBadge}】{p.Reason}"))
            .ToList();
    }

    [LibraryImport("kernel32.dll", EntryPoint = "CreateHardLinkW", SetLastError = true, StringMarshalling = StringMarshalling.Utf16)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static partial bool CreateHardLinkW(string lpFileName, string lpExistingFileName, nint lpSecurityAttributes);

    public static (bool IsValid, string? ErrorMessage) ValidateSplitIntegrity(ReconstructedSplitGroup smart)
    {
        if (smart.OrderedVolumes.Count == 0) return (false, "未找到有效的压缩包文件");
        foreach (string v in smart.OrderedVolumes)
            if (!File.Exists(v)) return (false, $"分卷文件不存在：{Path.GetFileName(v)}");

        if (!smart.IsMultiVolume || smart.OrderedVolumes.Count == 1)
        {
            var singleInsp = SplitArchiveBinaryInspector.InspectSingleFile(smart.PrimaryFile);
            if (singleInsp.Verdict == BinarySplitVerdict.TrueMultiVolume)
            {
                if (singleInsp.Format is BinaryArchiveFormat.Rar4 or BinaryArchiveFormat.Rar5 && singleInsp.IsNativeRarVolumeFlag)
                {
                    int volNo = singleInsp.RarVolumeNumber1Based ?? 1;
                    if (volNo > 1) return (false, $"分卷不完整：当前为 RAR 第 {volNo} 卷，缺少第 1 卷（起始分卷）");
                    if (singleInsp.RarHasNextVolume == true) return (false, "分卷不完整：缺少后续 RAR 分卷（例如第 2 卷）");
                }
                if (singleInsp.Format == BinaryArchiveFormat.Zip && singleInsp.ZipTotalDisks is > 1)
                    return (false, $"ZIP 多磁盘分卷不完整：共需 {singleInsp.ZipTotalDisks} 卷，当前仅发现 1 卷");
                if (singleInsp.Format == BinaryArchiveFormat.SevenZ && singleInsp.ExpectedTotalSize is > 0)
                {
                    long curLen = new FileInfo(smart.PrimaryFile).Length;
                    if (curLen < singleInsp.ExpectedTotalSize.Value)
                        return (false, $"7Z 分卷不完整：头部声明总计 {FormatShortBytes(singleInsp.ExpectedTotalSize.Value)}，当前仅找到第 1 卷（{FormatShortBytes(curLen)}），缺少后续分卷");
                }
            }
            if (singleInsp.Verdict == BinarySplitVerdict.ContinuationSlice)
                return (false, $"分卷不完整：当前文件 {Path.GetFileName(smart.PrimaryFile)} 是后续分卷片段，缺少第 1 卷起始文件");
            return (true, null);
        }

        if (smart.StorageMode == SplitStorageMode.PkwareZipMultiDisk)
        {
            string mainZip = smart.OrderedVolumes[^1];
            var tailInsp = SplitArchiveBinaryInspector.InspectSingleFile(mainZip);
            if (tailInsp.ZipTotalDisks is > 1 && smart.OrderedVolumes.Count < tailInsp.ZipTotalDisks.Value)
            {
                string stem = Path.GetFileNameWithoutExtension(mainZip);
                int expected = tailInsp.ZipTotalDisks.Value;
                var presentNums = new HashSet<int>();
                foreach (string v in smart.OrderedVolumes)
                {
                    string ext = Path.GetExtension(v).TrimStart('.').ToLowerInvariant();
                    if (ext == "zip") presentNums.Add(expected);
                    else if (ext.Length >= 3 && ext[0] == 'z' && int.TryParse(ext[1..], out int zIdx)) presentNums.Add(zIdx);
                }
                int missingIdx = Enumerable.Range(1, expected).FirstOrDefault(i => !presentNums.Contains(i));
                string missingHint = missingIdx == expected ? $"{stem}.zip" : $"{stem}.z{missingIdx:D2}";
                return (false, $"ZIP 分卷不完整（共需 {expected} 卷，已找到 {smart.OrderedVolumes.Count} 卷），缺少：{missingHint}");
            }
            return (true, null);
        }

        if (smart.StorageMode == SplitStorageMode.NativeRarMultiVolume)
        {
            var firstInsp = SplitArchiveBinaryInspector.InspectSingleFile(smart.OrderedVolumes[0]);
            if (firstInsp.RarVolumeNumber1Based is > 1)
                return (false, $"RAR 分卷不完整：缺少第 1 卷，当前最早为第 {firstInsp.RarVolumeNumber1Based} 卷");
            int? prevNum = null;
            foreach (string v in smart.OrderedVolumes)
            {
                var vi = SplitArchiveBinaryInspector.InspectSingleFile(v);
                if (vi.RarVolumeNumber1Based.HasValue)
                {
                    if (prevNum.HasValue && vi.RarVolumeNumber1Based.Value > prevNum.Value + 1)
                        return (false, $"RAR 分卷不完整：缺少第 {prevNum.Value + 1} 卷（在 {Path.GetFileName(v)} 之前断层）");
                    prevNum = vi.RarVolumeNumber1Based.Value;
                }
            }
            var lastInsp = SplitArchiveBinaryInspector.InspectSingleFile(smart.OrderedVolumes[^1]);
            if (lastInsp.RarHasNextVolume == true)
                return (false, $"RAR 分卷不完整：已找到 {smart.OrderedVolumes.Count} 卷，但末尾卷仍标记有后续分卷（缺少第 {smart.OrderedVolumes.Count + 1} 卷）");
            return (true, null);
        }

        if (smart.StorageMode == SplitStorageMode.RawByteSlice)
        {
            var seqs = new List<int>();
            foreach (string v in smart.OrderedVolumes)
            {
                string norm = SplitArchiveNameUtils.NormalizeArchiveFileName(Path.GetFileName(v));
                var m = Regex.Match(norm, @"\.(\d{3,4})$");
                if (m.Success && int.TryParse(m.Groups[1].Value, out int n)) seqs.Add(n);
            }
            if (seqs.Count == smart.OrderedVolumes.Count && seqs.Count > 0)
            {
                if (seqs[0] != 1) return (false, $"分卷不完整：缺少第 1 卷（.001），当前最早为 .{seqs[0]:D3}");
                for (int i = 1; i < seqs.Count; i++)
                    if (seqs[i] != seqs[i - 1] + 1) return (false, $"分卷不完整：缺少第 {seqs[i - 1] + 1} 卷（.{seqs[i - 1] + 1:D3}）");
            }
            var headInsp = SplitArchiveBinaryInspector.InspectSingleFile(smart.OrderedVolumes[0]);
            if (headInsp.Format == BinaryArchiveFormat.SevenZ && headInsp.ExpectedTotalSize is > 0)
            {
                long sum = smart.OrderedVolumes.Sum(f => new FileInfo(f).Length);
                if (sum < headInsp.ExpectedTotalSize.Value)
                    return (false, $"7Z 分卷不完整：共需 {FormatShortBytes(headInsp.ExpectedTotalSize.Value)}，当前 {smart.OrderedVolumes.Count} 卷仅 {FormatShortBytes(sum)}，缺少末尾分卷");
            }
        }
        return (true, null);
    }

    private static string FormatShortBytes(long bytes)
    {
        if (bytes >= 1024L * 1024 * 1024) return $"{bytes / (1024.0 * 1024 * 1024):F2} GB";
        if (bytes >= 1024L * 1024) return $"{bytes / (1024.0 * 1024):F1} MB";
        if (bytes >= 1024L) return $"{bytes / 1024.0:F1} KB";
        return $"{bytes} B";
    }

    public static bool TryUnwrapSingleSubfolder(string finalDest)
    {
        try
        {
            if (!Directory.Exists(finalDest) || Directory.GetFiles(finalDest).Length > 0) return false;
            var dirs = Directory.GetDirectories(finalDest);
            if (dirs.Length != 1) return false;
            string innerDir = dirs[0], innerName = Path.GetFileName(innerDir);
            if (innerName.StartsWith(".angitq_", StringComparison.OrdinalIgnoreCase)) return false;
            string tempMove = Path.Combine(finalDest, $".angitq_unwrap_{Guid.NewGuid():N}");
            Directory.Move(innerDir, tempMove);
            try
            {
                foreach (string subDir in Directory.GetDirectories(tempMove))
                {
                    string target = Path.Combine(finalDest, Path.GetFileName(subDir));
                    if (Directory.Exists(target)) MoveDirectoryContents(subDir, target);
                    else Directory.Move(subDir, target);
                }
                foreach (string file in Directory.GetFiles(tempMove))
                    File.Move(file, Path.Combine(finalDest, Path.GetFileName(file)), overwrite: true);
                Directory.Delete(tempMove, recursive: true);
                TroubleshootLogEngine.Info("Archive", $"已触发智能防套娃目录展开：{innerName} -> {finalDest}");
                return true;
            }
            catch
            {
                try { if (Directory.Exists(tempMove) && !Directory.Exists(innerDir)) Directory.Move(tempMove, innerDir); } catch { }
                return false;
            }
        }
        catch { return false; }
    }

    private static string CreateExtractionStagingDirectory(string finalDest, string fallbackParent, string prefix)
    {
        string? parent = Path.GetDirectoryName(finalDest);
        if (string.IsNullOrWhiteSpace(parent) || !Directory.Exists(parent))
            parent = Directory.Exists(fallbackParent) ? fallbackParent : Path.GetTempPath();
        try
        {
            string stage = Path.Combine(parent, $"{prefix}{Guid.NewGuid():N}");
            Directory.CreateDirectory(stage);
            try { File.SetAttributes(stage, File.GetAttributes(stage) | FileAttributes.Hidden); } catch { }
            return stage;
        }
        catch
        {
            string stage = Path.Combine(Path.GetTempPath(), $"{prefix}{Guid.NewGuid():N}");
            Directory.CreateDirectory(stage);
            return stage;
        }
    }

    private static void ResetStagingDirectory(string stageDir)
    {
        bool wasHidden = false;
        try
        {
            if (Directory.Exists(stageDir))
            {
                wasHidden = (File.GetAttributes(stageDir) & FileAttributes.Hidden) != 0;
                Directory.Delete(stageDir, recursive: true);
            }
        }
        catch { }
        Directory.CreateDirectory(stageDir);
        if (wasHidden)
        {
            try { File.SetAttributes(stageDir, File.GetAttributes(stageDir) | FileAttributes.Hidden); } catch { }
        }
    }

    private static void CommitStagingToFinalDestination(string stageDir, string finalDest, Tools.ConflictStrategy strategy)
    {
        if (!Directory.Exists(finalDest))
        {
            string? parent = Path.GetDirectoryName(finalDest);
            if (!string.IsNullOrWhiteSpace(parent)) Directory.CreateDirectory(parent);
            try
            {
                Directory.Move(stageDir, finalDest);
                try { File.SetAttributes(finalDest, File.GetAttributes(finalDest) & ~FileAttributes.Hidden); } catch { }
                return;
            }
            catch { }
        }
        Tools.FileOperationsEngine.MergeDirectoryWithConflictStrategy(stageDir, finalDest, strategy);
    }

    public static Task<OperationResult> ExtractAsync(
        string archivePath, string destDir, ExtractOptions options,
        Action<float, string>? onProgress = null, CancellationToken ct = default) => Task.Run(() =>
    {
        try
        {
            var smart = SplitArchiveAdvancedEngine.Reconstruct(archivePath);
            TroubleshootLogEngine.Info("Archive", $"开始解压：{Path.GetFileName(archivePath)} | 模式={smart.StorageMode} | 卷数={smart.OrderedVolumes.Count} | {smart.DiagnosticNote}");
            var (valid, integrityErr) = ValidateSplitIntegrity(smart);
            if (!valid)
            {
                TroubleshootLogEngine.Warn("Archive", $"分卷完整性预检拦截：{integrityErr}");
                return new OperationResult(false, integrityErr ?? "分卷不完整");
            }
            var group = new SplitVolumeGroup(smart.PrimaryFile, smart.OrderedVolumes, smart.DetectedFormat, smart.IsMultiVolume);
            var magic = FileDetector.InspectFile(group.PrimaryFile);

            string finalDest = destDir;
            if (options.ExtractToSubfolder) finalDest = Path.Combine(destDir, SplitArchiveHelper.GetArchiveBaseName(group.PrimaryFile));

            // Always extract into an isolated temporary staging folder first so a wrong password,
            // corrupt archive, or cancellation NEVER creates stray empty folders or 0-byte stubs in finalDest!
            string workDest = CreateExtractionStagingDirectory(finalDest, destDir, ".angitq_stage_");

            int nestedCount = 0;
            bool unwrapped = false;
            try
            {
                Action<float, string>? outerProg = options.NestedExtract ? (p, m) => onProgress?.Invoke(p * 0.85f, m) : onProgress;
                string usedPassword = options.Password;
                var outerRes = ExtractSingleArchiveInternal(group, smart.StorageMode, magic, workDest, usedPassword, options.CodePage, outerProg, ct);

                if (!outerRes.Success && outerRes.IsPasswordError && options.AutoTryPasswordBook && !ct.IsCancellationRequested)
                {
                    var book = options.PasswordBook ?? AppSettingsStore.GetCommonPasswords();
                    foreach (string cand in book)
                    {
                        if (ct.IsCancellationRequested) break;
                        if (string.IsNullOrEmpty(cand) || string.Equals(cand, options.Password, StringComparison.Ordinal)) continue;
                        ResetStagingDirectory(workDest);
                        onProgress?.Invoke(0.02f, "正在自动尝试常用密码本...");
                        var retry = ExtractSingleArchiveInternal(group, smart.StorageMode, magic, workDest, cand, options.CodePage, outerProg, ct);
                        if (retry.Success) { outerRes = retry; usedPassword = cand; TroubleshootLogEngine.Info("Archive", $"常用密码本自动匹配成功：{Path.GetFileName(archivePath)}"); break; }
                        if (!retry.IsPasswordError) { outerRes = retry; break; }
                    }
                }
                if (!outerRes.Success) { TroubleshootLogEngine.Error("Archive", $"解压失败 ({Path.GetFileName(archivePath)}): {outerRes.Message}"); return outerRes; }

                if (options.NestedExtract && options.MaxNestedDepth > 0 && !ct.IsCancellationRequested)
                    nestedCount = ExtractNestedArchivesRecursive(workDest, usedPassword, options.PasswordBook ?? AppSettingsStore.GetCommonPasswords(), options.CodePage, options.MaxNestedDepth, onProgress, ct);

                if (options.ExtractToSubfolder && options.SmartUnwrapSingleFolder && !ct.IsCancellationRequested)
                    unwrapped = TryUnwrapSingleSubfolder(workDest);

                if (!ct.IsCancellationRequested)
                {
                    onProgress?.Invoke(0.95f, options.ConflictStrategy == Tools.ConflictStrategy.Skip
                        ? "正在智能跳过同名文件并合并..."
                        : options.ConflictStrategy == Tools.ConflictStrategy.Rename
                            ? "正在自动重命名冲突副本并合并..."
                            : "正在写入目标目录...");
                    CommitStagingToFinalDestination(workDest, finalDest, options.ConflictStrategy);
                }
            }
            finally
            {
                if (Directory.Exists(workDest))
                {
                    try { Directory.Delete(workDest, recursive: true); } catch { }
                }
            }

            if (options.DeleteSourceAfterExtract && !ct.IsCancellationRequested)
                foreach (string vol in group.OrderedVolumes) try { if (File.Exists(vol)) File.Delete(vol); } catch { }

            onProgress?.Invoke(1.0f, "解压完成");
            var tags = new List<string>();
            if (nestedCount > 0) tags.Add($"已嵌套解压 {nestedCount} 个内层包");
            if (unwrapped) tags.Add("已防套娃展开");
            string summary = tags.Count > 0 ? $"解压完成（{string.Join("，", tags)}）：{finalDest}" : $"解压完成：{finalDest}";
            TroubleshootLogEngine.Info("Archive", summary);
            return new OperationResult(true, summary, OutputPath: finalDest);
        }
        catch (OperationCanceledException) { return new OperationResult(false, "已取消解压", IsCancelled: true); }
        catch (Exception ex) { TroubleshootLogEngine.Error("Archive", $"解压异常 ({Path.GetFileName(archivePath)}): {ex.Message}"); return new OperationResult(false, ex.Message, IsPasswordError: IsPasswordErrorMessage(ex.Message)); }
    }, ct);

    public static Task<OperationResult> ExtractSelectedEntriesAsync(
        string archivePath, string destDir, IReadOnlyList<string> selectedEntryNames,
        string password = "", uint codePage = 0, Action<float, string>? onProgress = null, CancellationToken ct = default,
        Tools.ConflictStrategy conflictStrategy = Tools.ConflictStrategy.Overwrite,
        bool autoTryPasswordBook = false) => Task.Run(() =>
    {
        if (selectedEntryNames.Count == 0) return new OperationResult(false, "请先勾选至少一个要提取的文件或目录");
        string? stageDir = null;
        try
        {
            var smart = SplitArchiveAdvancedEngine.Reconstruct(archivePath);
            var (valid, integrityErr) = ValidateSplitIntegrity(smart);
            if (!valid) return new OperationResult(false, integrityErr ?? "分卷不完整");
            var group = new SplitVolumeGroup(smart.PrimaryFile, smart.OrderedVolumes, smart.DetectedFormat, smart.IsMultiVolume);
            var magic = FileDetector.InspectFile(group.PrimaryFile);
            string fmt = (magic.EmbeddedArchiveFormat ?? group.Format).ToLowerInvariant();
            string workDest = CreateExtractionStagingDirectory(destDir, destDir, ".angitq_selstage_");
            stageDir = workDest;
            TroubleshootLogEngine.Info("Archive", $"选择性提取 {selectedEntryNames.Count} 项：{Path.GetFileName(archivePath)} -> {destDir}");

            OperationResult RunOnce(string pwd)
            {
                if (fmt == "rar")
                {
                    long offset = magic.EmbeddedArchiveFormat == "rar" ? magic.EmbeddedArchiveOffset : 0L;
                    int rarCode = NativeCoreBridge.ExtractRarMultiVolume(group.OrderedVolumes, workDest, pwd, offset, selectedEntryNames, onProgress, ct);
                    if (rarCode == 0) return new OperationResult(true, $"已提取 {selectedEntryNames.Count} 项到：{destDir}", OutputPath: destDir);
                    if (rarCode == -999 || ct.IsCancellationRequested) return new OperationResult(false, "已取消提取", IsCancelled: true);
                    if (rarCode is 22 or 24) return new OperationResult(false, "RAR 密码错误或缺失密码", IsPasswordError: true);
                    return new OperationResult(false, $"UnRAR 选择性提取失败（错误码 {rarCode}）");
                }
                if (smart.StorageMode == SplitStorageMode.PkwareZipMultiDisk && group.IsMultiVolume && NativeCoreBridge.IsLoaded)
                {
                    return WithCanonicalPkwareStaging(group.OrderedVolumes, stagedMainZip =>
                    {
                        var (rc, err) = NativeCoreBridge.ExtractSelected(stagedMainZip, workDest, "zip", pwd, codePage, selectedEntryNames, onProgress, ct);
                        if (rc == 0) return new OperationResult(true, $"已提取 {selectedEntryNames.Count} 项到：{destDir}", OutputPath: destDir);
                        if (rc == 1 || ct.IsCancellationRequested) return new OperationResult(false, "已取消提取", IsCancelled: true);
                        return new OperationResult(false, string.IsNullOrWhiteSpace(err) ? "选择性提取失败" : err, IsPasswordError: IsPasswordErrorMessage(err));
                    });
                }
                if (group.IsMultiVolume && NativeCoreBridge.IsLoaded)
                {
                    var (rc, err) = NativeCoreBridge.ExtractSelectedMultiVolume(group.OrderedVolumes, workDest, fmt, pwd, codePage, selectedEntryNames, onProgress, ct);
                    if (rc == 0) return new OperationResult(true, $"已提取 {selectedEntryNames.Count} 项到：{destDir}", OutputPath: destDir);
                    if (rc == 1 || ct.IsCancellationRequested) return new OperationResult(false, "已取消提取", IsCancelled: true);
                    return new OperationResult(false, string.IsNullOrWhiteSpace(err) ? "分卷选择性提取失败" : err, IsPasswordError: IsPasswordErrorMessage(err));
                }
                if (NativeCoreBridge.IsLoaded)
                {
                    var (rc, err) = NativeCoreBridge.ExtractSelected(group.PrimaryFile, workDest, fmt, pwd, codePage, selectedEntryNames, onProgress, ct);
                    if (rc == 0) return new OperationResult(true, $"已提取 {selectedEntryNames.Count} 项到：{destDir}", OutputPath: destDir);
                    if (rc == 1 || ct.IsCancellationRequested) return new OperationResult(false, "已取消提取", IsCancelled: true);
                    return new OperationResult(false, string.IsNullOrWhiteSpace(err) ? "选择性提取失败" : err, IsPasswordError: IsPasswordErrorMessage(err));
                }
                if (fmt == "zip")
                {
                    var normSel = new HashSet<string>(selectedEntryNames.Select(n => n.Replace('\\', '/').Trim('/')), StringComparer.OrdinalIgnoreCase);
                    int extracted = 0;
                    using var zip = ZipFile.OpenRead(group.PrimaryFile);
                    foreach (var entry in zip.Entries)
                    {
                        string norm = entry.FullName.Replace('\\', '/').Trim('/');
                        bool match = normSel.Contains(norm) || normSel.Any(sel => norm.StartsWith(sel + "/", StringComparison.OrdinalIgnoreCase));
                        if (!match) continue;
                        string fullOut = Path.GetFullPath(Path.Combine(workDest, norm.Replace('/', Path.DirectorySeparatorChar)));
                        string rootFull = Path.GetFullPath(workDest);
                        if (!fullOut.StartsWith(rootFull, StringComparison.OrdinalIgnoreCase)) continue;
                        if (entry.FullName.EndsWith('/') || string.IsNullOrEmpty(entry.Name)) Directory.CreateDirectory(fullOut);
                        else { Directory.CreateDirectory(Path.GetDirectoryName(fullOut)!); entry.ExtractToFile(fullOut, overwrite: true); extracted++; }
                    }
                    onProgress?.Invoke(1.0f, "完成");
                    return extracted > 0 ? new OperationResult(true, $"已提取 {extracted} 个文件到：{destDir}", OutputPath: destDir) : new OperationResult(false, "压缩包中未匹配到选中的条目");
                }
                return new OperationResult(false, "原生压缩引擎 angitq-core.dll 未加载");
            }

            var res = RunOnce(password);
            if (!res.Success && res.IsPasswordError && autoTryPasswordBook)
            {
                foreach (string cand in AppSettingsStore.GetCommonPasswords())
                {
                    if (string.IsNullOrEmpty(cand) || string.Equals(cand, password, StringComparison.Ordinal)) continue;
                    ResetStagingDirectory(workDest);
                    var retry = RunOnce(cand);
                    if (retry.Success) { res = retry; break; }
                }
            }
            if (res.Success && !ct.IsCancellationRequested)
                CommitStagingToFinalDestination(workDest, destDir, conflictStrategy);
            return res;
        }
        catch (OperationCanceledException) { return new OperationResult(false, "已取消提取", IsCancelled: true); }
        catch (Exception ex) { TroubleshootLogEngine.Error("Archive", $"选择性提取异常：{ex.Message}"); return new OperationResult(false, ex.Message, IsPasswordError: IsPasswordErrorMessage(ex.Message)); }
        finally
        {
            if (stageDir is not null && Directory.Exists(stageDir))
            {
                try { Directory.Delete(stageDir, recursive: true); } catch { }
            }
        }
    }, ct);

    private static OperationResult ExtractSingleArchiveInternal(
        SplitVolumeGroup group,
        SplitStorageMode storageMode,
        FileMagicResult magic,
        string finalDest,
        string password,
        uint codePage,
        Action<float, string>? onProgress,
        CancellationToken ct)
    {
        string fmt = (magic.EmbeddedArchiveFormat ?? group.Format).ToLowerInvariant();
        bool isCompoundOrStream =
            SplitArchiveHelper.IsCompoundTarArchiveName(group.PrimaryFile) ||
            fmt is "gz" or "bz2" or "xz" or "zst";

        if (isCompoundOrStream)
            return ExtractCompoundOrStreamArchive(group, fmt, finalDest, password, codePage, onProgress, ct);

        return ExtractRawArchiveDirect(group, storageMode, magic, fmt, finalDest, password, codePage, onProgress, ct);
    }

    /// <summary>
    /// Extracts .tar.gz / .tar.bz2 / .tar.xz / .tgz / .tbz2 / .txz / .gz / .bz2 / .xz cleanly:
    /// Stage 1 decompresses outer stream into a temp stage dir;
    /// if the unpacked single file is a TAR (by extension or POSIX/V7 TAR header checksum),
    /// Stage 2 extracts the TAR directly into finalDest and deletes the intermediate .tar!
    /// </summary>
    private static OperationResult ExtractCompoundOrStreamArchive(
        SplitVolumeGroup group,
        string fmt,
        string finalDest,
        string password,
        uint codePage,
        Action<float, string>? onProgress,
        CancellationToken ct)
    {
        string stageDir = Path.Combine(finalDest, $".angitq_tar_{Guid.NewGuid():N}");
        Directory.CreateDirectory(stageDir);
        try
        {
            var stage1Res = ExtractStreamStage1(
                group,
                fmt,
                stageDir,
                password,
                codePage,
                (p, m) => onProgress?.Invoke(p * 0.50f, $"阶段 1/2 解压外层流: {m}"),
                ct);

            if (!stage1Res.Success)
                return stage1Res;

            var extractedFiles = Directory.GetFiles(stageDir, "*", SearchOption.AllDirectories);
            var extractedDirs = Directory.GetDirectories(stageDir);

            // Check if stage 1 produced a single .tar payload (by name or TAR binary header!)
            if (extractedFiles.Length == 1 && extractedDirs.Length == 0)
            {
                string innerFile = extractedFiles[0];
                bool isTarPayload =
                    innerFile.EndsWith(".tar", StringComparison.OrdinalIgnoreCase) ||
                    SplitArchiveHelper.IsCompoundTarArchiveName(group.PrimaryFile) ||
                    FileDetector.HasValidTarHeader(innerFile);

                if (isTarPayload)
                {
                    onProgress?.Invoke(0.52f, "阶段 2/2 正在展开内层 TAR 归档...");
                    var tarRes = ExtractTarFileToDirectory(
                        innerFile,
                        finalDest,
                        codePage,
                        (p, m) => onProgress?.Invoke(0.52f + p * 0.46f, $"展开 TAR: {m}"),
                        ct);
                    if (!tarRes.Success)
                        return tarRes;

                    return new OperationResult(true, $"解压完成：{finalDest}", OutputPath: finalDest);
                }
            }

            // Otherwise (e.g., plain report.txt.gz -> report.txt), move unpacked entries into finalDest
            MoveDirectoryContents(stageDir, finalDest);
            return new OperationResult(true, $"解压完成：{finalDest}", OutputPath: finalDest);
        }
        finally
        {
            try { if (Directory.Exists(stageDir)) Directory.Delete(stageDir, recursive: true); } catch { }
        }
    }

    private static OperationResult ExtractStreamStage1(
        SplitVolumeGroup group,
        string fmt,
        string stageDir,
        string password,
        uint codePage,
        Action<float, string>? onProgress,
        CancellationToken ct)
    {
        if (group.IsMultiVolume && NativeCoreBridge.IsLoaded)
        {
            var (rc, err) = NativeCoreBridge.DecompressMultiVolume(
                group.OrderedVolumes, stageDir, fmt, password, codePage, onProgress, ct);
            if (rc == 0) return new OperationResult(true, "Stage 1 OK");
            if (rc == 1 || ct.IsCancellationRequested) return new OperationResult(false, "已取消解压", IsCancelled: true);
            return new OperationResult(false, string.IsNullOrWhiteSpace(err) ? "外层分卷解压失败" : err, IsPasswordError: IsPasswordErrorMessage(err));
        }

        if (NativeCoreBridge.IsLoaded)
        {
            var (rc, err) = NativeCoreBridge.Decompress(
                group.PrimaryFile, stageDir, fmt, password, codePage, onProgress, ct);
            if (rc == 0) return new OperationResult(true, "Stage 1 OK");
            if (rc == 1 || ct.IsCancellationRequested) return new OperationResult(false, "已取消解压", IsCancelled: true);
            return new OperationResult(false, string.IsNullOrWhiteSpace(err) ? "外层流解压失败" : err, IsPasswordError: IsPasswordErrorMessage(err));
        }

        // Pure managed GZip fallback (enables Linux/unit-test verification for .tar.gz / .tgz / .gz)
        if (fmt == "gz" || group.PrimaryFile.EndsWith(".gz", StringComparison.OrdinalIgnoreCase) || group.PrimaryFile.EndsWith(".tgz", StringComparison.OrdinalIgnoreCase))
        {
            string outName = Path.GetFileNameWithoutExtension(group.PrimaryFile);
            if (group.PrimaryFile.EndsWith(".tgz", StringComparison.OrdinalIgnoreCase))
                outName += ".tar";
            else if (string.IsNullOrWhiteSpace(outName))
                outName = "payload.bin";

            string outFile = Path.Combine(stageDir, outName);
            using var inFs = File.OpenRead(group.PrimaryFile);
            using var gz = new GZipStream(inFs, CompressionMode.Decompress);
            using var outFs = File.Create(outFile);
            gz.CopyTo(outFs);
            onProgress?.Invoke(1.0f, outName);
            return new OperationResult(true, "Stage 1 GZip OK");
        }

        return new OperationResult(false, "原生压缩引擎 angitq-core.dll 未加载");
    }

    private static OperationResult ExtractTarFileToDirectory(
        string tarFilePath,
        string finalDest,
        uint codePage,
        Action<float, string>? onProgress,
        CancellationToken ct)
    {
        if (NativeCoreBridge.IsLoaded)
        {
            var (rc, err) = NativeCoreBridge.Decompress(
                tarFilePath, finalDest, "tar", "", codePage, onProgress, ct);
            if (rc == 0) return new OperationResult(true, "TAR OK");
            if (rc == 1 || ct.IsCancellationRequested) return new OperationResult(false, "已取消解压", IsCancelled: true);
            return new OperationResult(false, string.IsNullOrWhiteSpace(err) ? "内层 TAR 解压失败" : err);
        }

        // Pure managed .NET 9 System.Formats.Tar fallback
        TarFile.ExtractToDirectory(tarFilePath, finalDest, overwriteFiles: true);
        onProgress?.Invoke(1.0f, "完成");
        return new OperationResult(true, "TAR OK");
    }

    private static T WithCanonicalPkwareStaging<T>(IReadOnlyList<string> orderedVolumes, Func<string, T> action)
    {
        if (orderedVolumes.Count <= 1) return action(orderedVolumes[0]);
        string mainZip = orderedVolumes[^1];
        string? dir = Path.GetDirectoryName(mainZip);
        string mainStem = Path.GetFileNameWithoutExtension(mainZip);
        bool allCanonical = mainZip.EndsWith(".zip", StringComparison.OrdinalIgnoreCase);
        if (allCanonical)
        {
            for (int i = 0; i < orderedVolumes.Count - 1; i++)
            {
                string expected = Path.Combine(dir ?? string.Empty, $"{mainStem}.z{i + 1:D2}");
                if (!string.Equals(orderedVolumes[i], expected, StringComparison.OrdinalIgnoreCase)) { allCanonical = false; break; }
            }
        }
        if (allCanonical) return action(mainZip);
        string stageRoot = Path.Combine(dir ?? Path.GetTempPath(), $".angitq_pkzip_{Guid.NewGuid():N}");
        Directory.CreateDirectory(stageRoot);
        try
        {
            for (int i = 0; i < orderedVolumes.Count - 1; i++)
                CreateZeroCopyHardLinkOrCopy(orderedVolumes[i], Path.Combine(stageRoot, $"archive.z{i + 1:D2}"));
            string stagedZip = Path.Combine(stageRoot, "archive.zip");
            CreateZeroCopyHardLinkOrCopy(mainZip, stagedZip);
            return action(stagedZip);
        }
        finally { try { if (Directory.Exists(stageRoot)) Directory.Delete(stageRoot, recursive: true); } catch { } }
    }

    private static void CreateZeroCopyHardLinkOrCopy(string existingFile, string newLinkFile)
    {
        if (OperatingSystem.IsWindows()) { try { if (CreateHardLinkW(newLinkFile, existingFile, nint.Zero)) return; } catch { } }
        File.Copy(existingFile, newLinkFile, overwrite: true);
    }

    private static OperationResult ExtractRawArchiveDirect(
        SplitVolumeGroup group, SplitStorageMode storageMode, FileMagicResult magic, string fmt,
        string finalDest, string password, uint codePage, Action<float, string>? onProgress, CancellationToken ct)
    {
        if (fmt == "rar")
        {
            long offset = magic.EmbeddedArchiveFormat == "rar" ? magic.EmbeddedArchiveOffset : 0L;
            if (group.IsMultiVolume && storageMode == SplitStorageMode.RawByteSlice && group.OrderedVolumes.Count > 1)
            {
                string tempMerged = Path.Combine(Path.GetTempPath(), $"angitq_rar_merge_{Guid.NewGuid():N}.rar");
                try
                {
                    onProgress?.Invoke(0.05f, "正在流式拼接原始字节切片 RAR 分卷...");
                    byte[] buf = new byte[1024 * 1024];
                    using (var outFs = new FileStream(tempMerged, FileMode.Create, FileAccess.Write, FileShare.None, buf.Length))
                    {
                        foreach (string part in group.OrderedVolumes)
                        {
                            ct.ThrowIfCancellationRequested();
                            using var inFs = new FileStream(part, FileMode.Open, FileAccess.Read, FileShare.Read, buf.Length, FileOptions.SequentialScan);
                            int got;
                            while ((got = inFs.Read(buf, 0, buf.Length)) > 0) outFs.Write(buf, 0, got);
                        }
                    }
                    int rc = NativeCoreBridge.ExtractRar(tempMerged, finalDest, password, offset, (p, m) => onProgress?.Invoke(0.15f + p * 0.85f, m), ct);
                    if (rc == 0) return new OperationResult(true, $"解压完成：{finalDest}", OutputPath: finalDest);
                    if (rc == -999 || ct.IsCancellationRequested) return new OperationResult(false, "已取消解压", IsCancelled: true);
                    if (rc is 22 or 24) return new OperationResult(false, "RAR 密码错误或缺失密码", IsPasswordError: true);
                    return new OperationResult(false, $"UnRAR 解压失败（错误码 {rc}）");
                }
                finally { try { if (File.Exists(tempMerged)) File.Delete(tempMerged); } catch { } }
            }
            int rarCode = group.IsMultiVolume && group.OrderedVolumes.Count > 1
                ? NativeCoreBridge.ExtractRarMultiVolume(group.OrderedVolumes, finalDest, password, offset, null, onProgress, ct)
                : NativeCoreBridge.ExtractRar(group.PrimaryFile, finalDest, password, offset, onProgress, ct);
            if (rarCode == 0) return new OperationResult(true, $"解压完成：{finalDest}", OutputPath: finalDest);
            if (rarCode == -999 || ct.IsCancellationRequested) return new OperationResult(false, "已取消解压", IsCancelled: true);
            if (rarCode is 22 or 24) return new OperationResult(false, "RAR 密码错误或缺失密码", IsPasswordError: true);
            return new OperationResult(false, $"UnRAR 解压失败（错误码 {rarCode}）");
        }
        if (group.IsMultiVolume && storageMode == SplitStorageMode.PkwareZipMultiDisk && NativeCoreBridge.IsLoaded)
        {
            return WithCanonicalPkwareStaging(group.OrderedVolumes, stagedMainZip =>
            {
                var (rc, err) = NativeCoreBridge.Decompress(stagedMainZip, finalDest, "zip", password, codePage, onProgress, ct);
                if (rc == 0) return new OperationResult(true, $"PKWARE 多盘 ZIP 零拷贝解压完成：{finalDest}", OutputPath: finalDest);
                if (rc == 1 || ct.IsCancellationRequested) return new OperationResult(false, "已取消解压", IsCancelled: true);
                return new OperationResult(false, string.IsNullOrWhiteSpace(err) ? "PKWARE ZIP 分卷解压失败" : err, IsPasswordError: IsPasswordErrorMessage(err));
            });
        }
        if (group.IsMultiVolume && NativeCoreBridge.IsLoaded)
        {
            onProgress?.Invoke(0.01f, "正在校验分卷密码与归档结构...");
            int verify = NativeCoreBridge.VerifyPasswordMultiVolume(group.OrderedVolumes, fmt, password);
            if (verify == 1) return new OperationResult(false, "压缩包密码错误或需要密码（0% 秒级预检拦截）", IsPasswordError: true);
            var (rc, err) = NativeCoreBridge.DecompressMultiVolume(group.OrderedVolumes, finalDest, fmt, password, codePage, onProgress, ct);
            if (rc == 0) return new OperationResult(true, $"多分卷零拷贝解压完成：{finalDest}", OutputPath: finalDest);
            if (rc == 1 || ct.IsCancellationRequested) return new OperationResult(false, "已取消解压", IsCancelled: true);
            return new OperationResult(false, string.IsNullOrWhiteSpace(err) ? "多分卷解压失败" : err, IsPasswordError: IsPasswordErrorMessage(err));
        }

        if (NativeCoreBridge.IsLoaded)
        {
            if (fmt == "7z")
            {
                int enc = NativeCoreBridge.Is7zEncrypted(group.PrimaryFile);
                if (enc == 1 && string.IsNullOrEmpty(password))
                    return new OperationResult(false, "该 7z 压缩包已加密，请输入密码", IsPasswordError: true);
            }

            var (rc, err) = NativeCoreBridge.Decompress(
                group.PrimaryFile, finalDest, fmt, password, codePage, onProgress, ct);
            if (rc == 0) return new OperationResult(true, $"解压完成：{finalDest}", OutputPath: finalDest);
            if (rc == 1 || ct.IsCancellationRequested) return new OperationResult(false, "已取消解压", IsCancelled: true);
            return new OperationResult(false, string.IsNullOrWhiteSpace(err) ? "解压失败" : err, IsPasswordError: IsPasswordErrorMessage(err));
        }

        // Pure managed fallbacks when native DLL is not loaded (e.g., Linux CI unit tests)
        if (fmt == "zip")
        {
            ZipFile.ExtractToDirectory(group.PrimaryFile, finalDest, overwriteFiles: true);
            onProgress?.Invoke(1.0f, "完成");
            return new OperationResult(true, $"ZIP 解压完成：{finalDest}", OutputPath: finalDest);
        }
        if (fmt == "tar")
        {
            TarFile.ExtractToDirectory(group.PrimaryFile, finalDest, overwriteFiles: true);
            onProgress?.Invoke(1.0f, "完成");
            return new OperationResult(true, $"TAR 解压完成：{finalDest}", OutputPath: finalDest);
        }

        return new OperationResult(false, "原生压缩引擎 angitq-core.dll 未加载");
    }

    /// <summary>
    /// Recursively detects and unpacks nested archives inside an extracted directory (up to maxDepth).
    /// Protects Office/APK/JAR/media files, respects split volumes, tries outer password + password book,
    /// deletes inner archive on success, and never aborts outer extraction if an inner archive fails.
    /// </summary>
    private static int ExtractNestedArchivesRecursive(
        string rootDir,
        string outerPassword,
        IReadOnlyList<string>? passwordBook,
        uint codePage,
        int maxDepth,
        Action<float, string>? onProgress,
        CancellationToken ct)
    {
        int totalExtracted = 0;
        var attempted = new HashSet<string>(StringComparer.OrdinalIgnoreCase);

        // Build password candidates once: outer password -> empty (if outer non-empty) -> password book
        var pwdCandidates = new List<string>();
        if (!string.IsNullOrEmpty(outerPassword))
            pwdCandidates.Add(outerPassword);
        pwdCandidates.Add(string.Empty);
        if (passwordBook != null)
        {
            foreach (string p in passwordBook)
            {
                if (!string.IsNullOrEmpty(p) && !pwdCandidates.Contains(p))
                    pwdCandidates.Add(p);
            }
        }

        for (int depth = 1; depth <= maxDepth; depth++)
        {
            if (ct.IsCancellationRequested || !Directory.Exists(rootDir)) break;

            var candidates = Directory.EnumerateFiles(rootDir, "*", SearchOption.AllDirectories)
                .Where(f => !attempted.Contains(f))
                .Where(IsNestedArchiveCandidate)
                .ToList();

            if (candidates.Count == 0) break;

            bool anyExtractedThisRound = false;
            int idx = 0;

            foreach (string file in candidates)
            {
                if (ct.IsCancellationRequested) break;
                if (!File.Exists(file) || attempted.Contains(file)) continue;
                if (SplitArchiveHelper.IsContinuationVolume(file)) continue;

                idx++;
                var smart = SplitArchiveAdvancedEngine.Reconstruct(file);
                var group = new SplitVolumeGroup(smart.PrimaryFile, smart.OrderedVolumes, smart.DetectedFormat, smart.IsMultiVolume);
                foreach (string v in group.OrderedVolumes)
                    attempted.Add(v);

                var magic = FileDetector.InspectFile(group.PrimaryFile);
                if (!magic.IsArchive && group.Format == "auto")
                    continue;
                // Do not destroy disguised media (image seeds / videos) during automatic nested unpack
                if (magic.EmbeddedArchiveFormat != null)
                    continue;

                string parentDir = Path.GetDirectoryName(group.PrimaryFile) ?? rootDir;
                string subName = SplitArchiveHelper.GetArchiveBaseName(group.PrimaryFile);
                string subDest = Path.Combine(parentDir, subName);

                // Avoid colliding with an existing file that has the same name as subDest
                if (File.Exists(subDest))
                    subDest += "_extracted";

                bool createdSubDir = !Directory.Exists(subDest);
                Directory.CreateDirectory(subDest);

                float baseProg = 0.85f + 0.14f * ((depth - 1 + (float)idx / Math.Max(1, candidates.Count)) / maxDepth);
                onProgress?.Invoke(Math.Min(0.99f, baseProg), $"嵌套解压 (第{depth}层): {Path.GetFileName(group.PrimaryFile)}");

                bool innerSuccess = false;
                foreach (string pwd in pwdCandidates)
                {
                    if (ct.IsCancellationRequested) break;
                    if (createdSubDir) ResetStagingDirectory(subDest);
                    var res = ExtractSingleArchiveInternal(group, smart.StorageMode, magic, subDest, pwd, codePage, null, ct);
                    if (res.Success)
                    {
                        innerSuccess = true;
                        break;
                    }
                    if (!res.IsPasswordError)
                        break;
                }

                if (innerSuccess)
                {
                    totalExtracted++;
                    anyExtractedThisRound = true;
                    foreach (string vol in group.OrderedVolumes)
                    {
                        try { if (File.Exists(vol)) File.Delete(vol); } catch { }
                    }
                }
                else if (createdSubDir)
                {
                    // Clean up the newly created inner folder completely (including any empty dirs / 0-byte stubs)
                    try
                    {
                        if (Directory.Exists(subDest))
                            Directory.Delete(subDest, recursive: true);
                    }
                    catch { }
                }
            }

            if (!anyExtractedThisRound) break;
        }

        return totalExtracted;
    }

    private static bool IsNestedArchiveCandidate(string filePath)
    {
        try
        {
            var fi = new FileInfo(filePath);
            if (!fi.Exists || fi.Length < 16) return false;
        }
        catch { return false; }

        string name = Path.GetFileName(filePath);
        if (name.StartsWith(".angitq_", StringComparison.OrdinalIgnoreCase)) return false;

        string ext = Path.GetExtension(name).TrimStart('.').ToLowerInvariant();
        if (ProtectedContainerExtensions.Contains(ext)) return false;

        if (SplitArchiveHelper.IsCompoundTarArchiveName(name)) return true;
        if (NestedExtractableExtensions.Contains(ext)) return true;

        // Support first split volumes (.001, .part1.rar, obfuscated splits)
        string normalized = SplitArchiveNameUtils.NormalizeArchiveFileName(name);
        if (normalized.EndsWith(".001", StringComparison.OrdinalIgnoreCase) ||
            normalized.EndsWith(".part1.rar", StringComparison.OrdinalIgnoreCase) ||
            normalized.EndsWith(".part01.rar", StringComparison.OrdinalIgnoreCase) ||
            normalized.EndsWith(".part001.rar", StringComparison.OrdinalIgnoreCase))
            return true;

        return false;
    }

    private static void MoveDirectoryContents(string srcDir, string dstDir)
    {
        Directory.CreateDirectory(dstDir);
        foreach (string dir in Directory.GetDirectories(srcDir))
        {
            string targetSub = Path.Combine(dstDir, Path.GetFileName(dir));
            MoveDirectoryContents(dir, targetSub);
            try { Directory.Delete(dir, false); } catch { }
        }
        foreach (string file in Directory.GetFiles(srcDir))
        {
            string targetFile = Path.Combine(dstDir, Path.GetFileName(file));
            File.Move(file, targetFile, overwrite: true);
        }
    }

    public static string BuildEffectiveMethodHint(string format, CompressOptions options)
    {
        string fmt = format.ToLowerInvariant();
        if (fmt == "zip")
        {
            string m = string.IsNullOrWhiteSpace(options.Method) ? string.Empty : options.Method.Trim();
            if (!string.IsNullOrEmpty(options.Password))
            {
                string enc = string.IsNullOrWhiteSpace(options.ZipEncryptionMode) ? "AES-256" : options.ZipEncryptionMode.Trim();
                return $"{m}|{enc}";
            }
            return m;
        }
        if (fmt == "7z")
            return string.IsNullOrWhiteSpace(options.Method) ? string.Empty : options.Method.Trim();
        return string.Empty;
    }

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

                    string finalOut = destArchivePath;
                    if (postSplit && File.Exists(destArchivePath))
                    {
                        var parts = SplitFileIntoNumberedVolumes(destArchivePath, (long)options.VolumeSizeBytes, ct);
                        File.Delete(destArchivePath);
                        if (parts.Count > 0) finalOut = parts[0];
                    }
                    onProgress?.Invoke(1.0f, "完成");
                    return new OperationResult(true, $"压缩完成：{finalOut}", OutputPath: finalOut);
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
                string methodHint = BuildEffectiveMethodHint(fmt, options);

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

                string finalOut = destArchivePath;
                if ((postSplitZip || postSplitGeneric) && File.Exists(destArchivePath))
                {
                    var parts = SplitFileIntoNumberedVolumes(destArchivePath, (long)options.VolumeSizeBytes, ct);
                    File.Delete(destArchivePath);
                    if (parts.Count > 0) finalOut = parts[0];
                }
                else if (!File.Exists(finalOut) && File.Exists(finalOut + ".001"))
                {
                    finalOut += ".001";
                }

                onProgress?.Invoke(1.0f, "完成");
                return new OperationResult(true, $"压缩完成：{finalOut}", OutputPath: finalOut);
            }

            // Managed ZIP fallback (used in Linux unit tests)
            if (fmt == "zip")
            {
                if (File.Exists(destArchivePath)) File.Delete(destArchivePath);
                using (var archive = ZipFile.Open(destArchivePath, ZipArchiveMode.Create))
                {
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
                }
                string finalOut = destArchivePath;
                if (postSplitZip)
                {
                    var parts = SplitFileIntoNumberedVolumes(destArchivePath, (long)options.VolumeSizeBytes, ct);
                    File.Delete(destArchivePath);
                    if (parts.Count > 0) finalOut = parts[0];
                }
                onProgress?.Invoke(1.0f, "完成");
                return new OperationResult(true, $"ZIP 压缩完成：{finalOut}", OutputPath: finalOut);
            }

            // Managed TAR.GZ fallback (for Linux unit tests)
            if (fmt == "tar.gz")
            {
                if (File.Exists(destArchivePath)) File.Delete(destArchivePath);
                string stageDir = Path.Combine(Path.GetTempPath(), $"angitq_tgz_{Guid.NewGuid():N}");
                Directory.CreateDirectory(stageDir);
                try
                {
                    foreach (string p in inputPaths)
                    {
                        if (File.Exists(p))
                            File.Copy(p, Path.Combine(stageDir, Path.GetFileName(p)), overwrite: true);
                        else if (Directory.Exists(p))
                        {
                            string rootName = Path.GetFileName(p.TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar));
                            foreach (string file in Directory.EnumerateFiles(p, "*", SearchOption.AllDirectories))
                            {
                                string rel = Path.GetRelativePath(p, file);
                                string target = Path.Combine(stageDir, rootName, rel);
                                Directory.CreateDirectory(Path.GetDirectoryName(target)!);
                                File.Copy(file, target, overwrite: true);
                            }
                        }
                    }
                    using var outFs = File.Create(destArchivePath);
                    using var gz = new GZipStream(outFs, CompressionLevel.Optimal);
                    TarFile.CreateFromDirectory(stageDir, gz, includeBaseDirectory: false);
                }
                finally
                {
                    try { Directory.Delete(stageDir, true); } catch { }
                }
                onProgress?.Invoke(1.0f, "完成");
                return new OperationResult(true, $"TAR.GZ 压缩完成：{destArchivePath}", OutputPath: destArchivePath);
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
            if (group.IsMultiVolume && group.OrderedVolumes.Count > 1 && smart.StorageMode != SplitStorageMode.RawByteSlice)
                return NativeCoreBridge.ListRarEntriesMultiVolume(group.OrderedVolumes, password, offset);
            return NativeCoreBridge.ListRarEntries(group.PrimaryFile, password, offset);
        }
        if (group.IsMultiVolume && smart.StorageMode == SplitStorageMode.PkwareZipMultiDisk && NativeCoreBridge.IsLoaded)
            return WithCanonicalPkwareStaging(group.OrderedVolumes, stagedZip => NativeCoreBridge.ListEntries(stagedZip, "zip", password, codePage));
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
        string archivePath,
        string destDir,
        string password = "",
        uint codePage = 0,
        bool extractToSubfolder = true,
        bool smartUnwrapSingleFolder = true,
        IReadOnlyList<string>? selectedEntryNames = null)
    {
        var smart = SplitArchiveAdvancedEngine.Reconstruct(archivePath);
        string finalDest = extractToSubfolder
            ? Path.Combine(destDir, SplitArchiveHelper.GetArchiveBaseName(smart.PrimaryFile))
            : destDir;
        if (!Directory.Exists(finalDest)) return new Tools.ConflictCheckResult(0, [], false);

        var (entries, _) = await ListEntriesAsync(archivePath, password, codePage);
        var filtered = entries.Where(e => !e.IsDirectory).ToList();
        if (selectedEntryNames is { Count: > 0 })
        {
            var normSel = new HashSet<string>(selectedEntryNames.Select(n => n.Replace('\\', '/').Trim('/')), StringComparer.OrdinalIgnoreCase);
            filtered = filtered.Where(e =>
            {
                string norm = e.Name.Replace('\\', '/').Trim('/');
                return normSel.Contains(norm) || normSel.Any(sel => norm.StartsWith(sel + "/", StringComparison.OrdinalIgnoreCase));
            }).ToList();
        }

        string? unwrapPrefix = null;
        if (extractToSubfolder && smartUnwrapSingleFolder && selectedEntryNames is null && filtered.Count > 0)
        {
            var topSegments = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
            bool hasRootFile = false;
            foreach (var e in filtered)
            {
                string norm = e.Name.Replace('\\', '/').Trim('/');
                int slash = norm.IndexOf('/');
                if (slash <= 0) { hasRootFile = true; break; }
                topSegments.Add(norm[..slash]);
                if (topSegments.Count > 1) break;
            }
            if (!hasRootFile && topSegments.Count == 1)
                unwrapPrefix = topSegments.First() + "/";
        }

        var samples = new List<string>();
        var seen = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        int count = 0;
        foreach (var e in filtered)
        {
            string norm = e.Name.Replace('\\', '/').Trim('/');
            if (string.IsNullOrEmpty(norm)) continue;
            string effectiveRel = (unwrapPrefix is not null && norm.StartsWith(unwrapPrefix, StringComparison.OrdinalIgnoreCase))
                ? norm[unwrapPrefix.Length..]
                : norm;
            if (string.IsNullOrEmpty(effectiveRel)) continue;

            string directPath = Path.Combine(finalDest, norm.Replace('/', Path.DirectorySeparatorChar));
            string unwrappedPath = Path.Combine(finalDest, effectiveRel.Replace('/', Path.DirectorySeparatorChar));
            if (File.Exists(unwrappedPath) || File.Exists(directPath))
            {
                if (seen.Add(effectiveRel))
                {
                    count++;
                    if (samples.Count < 8) samples.Add(effectiveRel);
                }
            }
        }

        // Fallback for encrypted/compound/stream archives (.tar.gz/.gz/encrypted header) where ListEntriesAsync returns empty,
        // or when re-extracting into an already non-empty target subfolder.
        if (count == 0 && extractToSubfolder && filtered.Count == 0)
        {
            try
            {
                foreach (string existing in Directory.EnumerateFileSystemEntries(finalDest, "*", SearchOption.TopDirectoryOnly))
                {
                    string name = Path.GetFileName(existing);
                    if (name.StartsWith(".angitq_", StringComparison.OrdinalIgnoreCase)) continue;
                    count++;
                    if (samples.Count < 8) samples.Add(name);
                }
            }
            catch { }
        }

        return new Tools.ConflictCheckResult(count, samples, false);
    }

    public static async Task<Tools.ConflictCheckResult> DetectBatchExtractConflictsAsync(
        IReadOnlyList<string> archivePaths,
        string destDir,
        bool extractToSameFolder,
        string password = "",
        uint codePage = 0)
    {
        var samples = new List<string>();
        var seen = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        int totalCount = 0;
        string actualBaseDest = extractToSameFolder
            ? Path.Combine(destDir, DateTime.Now.ToString("yyyy-MM-dd"))
            : destDir;

        var plannedEntriesInSameFolder = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        foreach (string arch in archivePaths)
        {
            var res = await DetectExtractConflictsAsync(
                arch,
                actualBaseDest,
                password: password,
                codePage: codePage,
                extractToSubfolder: !extractToSameFolder,
                smartUnwrapSingleFolder: !extractToSameFolder);
            if (res.HasConflicts)
            {
                string folderPrefix = extractToSameFolder ? "" : SplitArchiveHelper.GetArchiveBaseName(arch) + "/";
                totalCount += res.TotalConflicts;
                foreach (string s in res.SampleNames)
                {
                    string display = folderPrefix + s;
                    if (samples.Count < 8 && seen.Add(display)) samples.Add(display);
                }
            }

            // When extracting multiple archives into the SAME folder, also detect inter-archive duplicate file names
            if (extractToSameFolder)
            {
                var (entries, _) = await ListEntriesAsync(arch, password, codePage);
                foreach (var e in entries)
                {
                    if (e.IsDirectory) continue;
                    string norm = e.Name.Replace('\\', '/').Trim('/');
                    if (string.IsNullOrEmpty(norm)) continue;
                    if (!plannedEntriesInSameFolder.Add(norm))
                    {
                        totalCount++;
                        if (samples.Count < 8 && seen.Add(norm)) samples.Add(norm);
                    }
                }
            }
        }
        return new Tools.ConflictCheckResult(totalCount, samples, false);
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
