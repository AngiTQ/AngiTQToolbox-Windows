using AngiTQToolbox.Core.Archive;

namespace AngiTQToolbox.Core.Tools;

public enum FileOrganizerMode { ByFormat = 0, ByPhotoDate = 1, ByCameraDevice = 2 }
public sealed record FileOrganizePlanItem(string SourcePath, string DestPath, string CategoryLabel)
{
    public string FileName => Path.GetFileName(SourcePath);
    public string TargetRelative => $"{CategoryLabel}/{Path.GetFileName(DestPath)}";
}
public sealed record FileOrganizeMoveRecord(string MovedPath, string OriginalPath);

public static class FileOrganizerEngine
{
    private static readonly HashSet<string> ImageExts = new(StringComparer.OrdinalIgnoreCase) { "jpg", "jpeg", "png", "gif", "webp", "bmp", "ico", "tif", "tiff", "heic", "heif", "avif", "svg", "raw", "dng", "cr2", "nef", "arw" };
    private static readonly HashSet<string> VideoExts = new(StringComparer.OrdinalIgnoreCase) { "mp4", "mkv", "avi", "mov", "wmv", "flv", "webm", "m4v", "ts", "m2ts", "3gp", "rmvb" };
    private static readonly HashSet<string> AudioExts = new(StringComparer.OrdinalIgnoreCase) { "mp3", "flac", "wav", "aac", "m4a", "ogg", "opus", "wma", "ape", "alac" };
    private static readonly HashSet<string> DocumentExts = new(StringComparer.OrdinalIgnoreCase) { "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "md", "rtf", "csv", "epub", "wps", "ofd" };
    private static readonly HashSet<string> ArchiveExts = new(StringComparer.OrdinalIgnoreCase) { "zip", "7z", "rar", "tar", "gz", "tgz", "bz2", "tbz2", "xz", "txz", "zst", "wim", "cab", "iso", "001", "z01", "r00" };
    private static readonly HashSet<string> InstallerExts = new(StringComparer.OrdinalIgnoreCase) { "exe", "msi", "msix", "appx", "apk", "apks", "xapk", "dmg", "deb", "rpm" };
    private static readonly HashSet<string> CodeExts = new(StringComparer.OrdinalIgnoreCase) { "cs", "cpp", "c", "h", "hpp", "kt", "java", "py", "js", "ts", "tsx", "jsx", "json", "xml", "yaml", "yml", "html", "css", "sql", "sh", "bat", "ps1", "rs", "go" };

    public static List<FileOrganizePlanItem> BuildPlan(string sourceDir, FileOrganizerMode mode, bool includeSubfolders = false)
    {
        var plan = new List<FileOrganizePlanItem>();
        if (string.IsNullOrWhiteSpace(sourceDir) || !Directory.Exists(sourceDir)) return plan;
        var searchOpt = includeSubfolders ? SearchOption.AllDirectories : SearchOption.TopDirectoryOnly;
        foreach (string file in Directory.EnumerateFiles(sourceDir, "*", searchOpt))
        {
            string name = Path.GetFileName(file);
            if (name.StartsWith(".angitq_", StringComparison.OrdinalIgnoreCase)) continue;
            string category = ResolveCategory(file, mode);
            string destPath = Path.Combine(sourceDir, category, name);
            if (string.Equals(Path.GetFullPath(file), Path.GetFullPath(destPath), StringComparison.OrdinalIgnoreCase)) continue;
            plan.Add(new FileOrganizePlanItem(file, destPath, category));
        }
        return plan;
    }

    public static (List<FileOrganizeMoveRecord> UndoRecords, OperationResult Result) ExecutePlan(
        IReadOnlyList<FileOrganizePlanItem> plan, Action<float, string>? onProgress = null, CancellationToken ct = default)
    {
        var undoRecords = new List<FileOrganizeMoveRecord>();
        if (plan.Count == 0) return (undoRecords, new OperationResult(false, "当前目录下没有需要整理移动的文件"));
        int moved = 0, failed = 0;
        for (int i = 0; i < plan.Count; i++)
        {
            ct.ThrowIfCancellationRequested();
            var item = plan[i];
            if (!File.Exists(item.SourcePath)) continue;
            try
            {
                Directory.CreateDirectory(Path.GetDirectoryName(item.DestPath) ?? ".");
                string finalDest = File.Exists(item.DestPath) ? FileOperationsEngine.DeduplicatePath(item.DestPath) : item.DestPath;
                File.Move(item.SourcePath, finalDest);
                undoRecords.Add(new FileOrganizeMoveRecord(finalDest, item.SourcePath));
                moved++;
            }
            catch { failed++; }
            onProgress?.Invoke((float)(i + 1) / plan.Count, $"整理中 ({i + 1}/{plan.Count}): {item.FileName}");
        }
        TroubleshootLogEngine.Info("Organizer", $"智能分类整理完成：成功 {moved} 个，失败 {failed} 个");
        return (undoRecords, new OperationResult(moved > 0, failed == 0 ? $"智能整理完成：已归档 {moved} 个文件（支持一键撤销）" : $"整理完成：成功 {moved} 个，跳过/失败 {failed} 个"));
    }

    public static OperationResult UndoMoves(IReadOnlyList<FileOrganizeMoveRecord> records)
    {
        if (records.Count == 0) return new OperationResult(false, "没有可撤销的整理记录");
        int restored = 0;
        var touchedDirs = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        for (int i = records.Count - 1; i >= 0; i--)
        {
            var rec = records[i];
            if (!File.Exists(rec.MovedPath)) continue;
            try
            {
                string? movedDir = Path.GetDirectoryName(rec.MovedPath);
                if (!string.IsNullOrEmpty(movedDir)) touchedDirs.Add(movedDir);
                string? origDir = Path.GetDirectoryName(rec.OriginalPath);
                if (!string.IsNullOrEmpty(origDir)) Directory.CreateDirectory(origDir);
                string dest = File.Exists(rec.OriginalPath) ? FileOperationsEngine.DeduplicatePath(rec.OriginalPath) : rec.OriginalPath;
                File.Move(rec.MovedPath, dest);
                restored++;
            }
            catch { }
        }
        foreach (string dir in touchedDirs)
            try { if (Directory.Exists(dir) && !Directory.EnumerateFileSystemEntries(dir).Any()) Directory.Delete(dir, false); } catch { }
        TroubleshootLogEngine.Info("Organizer", $"已撤销智能整理，恢复 {restored} 个文件");
        return new OperationResult(restored > 0, $"已撤销整理，恢复 {restored} 个文件到原位置");
    }

    private static string ResolveCategory(string filePath, FileOrganizerMode mode)
    {
        string ext = Path.GetExtension(filePath).TrimStart('.').ToLowerInvariant();
        return mode switch
        {
            FileOrganizerMode.ByFormat => ImageExts.Contains(ext) ? "图片" : VideoExts.Contains(ext) ? "视频" : AudioExts.Contains(ext) ? "音频" : DocumentExts.Contains(ext) ? "文档" : ArchiveExts.Contains(ext) ? "压缩包" : InstallerExts.Contains(ext) ? "安装包" : CodeExts.Contains(ext) ? "代码与脚本" : "其他文件",
            FileOrganizerMode.ByPhotoDate => (ext is "jpg" or "jpeg" ? ExifToolEngine.TryGetExifDateTime(filePath) : null)?.ToString("yyyy-MM") ?? File.GetLastWriteTime(filePath).ToString("yyyy-MM"),
            FileOrganizerMode.ByCameraDevice => SanitizeFolderName((ext is "jpg" or "jpeg" ? ExifToolEngine.TryGetCameraLabel(filePath) : null) ?? "未知设备"),
            _ => "其他文件"
        };
    }

    private static string SanitizeFolderName(string raw)
    {
        string clean = raw.Trim();
        foreach (char c in Path.GetInvalidFileNameChars()) clean = clean.Replace(c, '_');
        return string.IsNullOrWhiteSpace(clean) ? "未知设备" : clean;
    }
}
