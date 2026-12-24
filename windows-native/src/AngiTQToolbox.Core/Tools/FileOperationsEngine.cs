using System.Diagnostics;
using System.Runtime.InteropServices;
using System.Security.Cryptography;
using System.Text;

namespace AngiTQToolbox.Core.Tools;

public enum ConflictStrategy
{
    Overwrite,
    Rename,
    Skip
}

public sealed record ConflictCheckResult(
    int TotalConflicts,
    IReadOnlyList<string> SampleNames,
    bool HasSamePathConflict)
{
    public bool HasConflicts => TotalConflicts > 0;
}

public static partial class FileOperationsEngine
{
    public static string FormatSize(long bytes)
    {
        if (bytes < 0) return "0 B";
        string[] units = ["B", "KB", "MB", "GB", "TB"];
        double val = bytes;
        int idx = 0;
        while (val >= 1024 && idx < units.Length - 1) { val /= 1024.0; idx++; }
        return idx == 0 ? $"{bytes} B" : $"{val:F2} {units[idx]}";
    }

    public static string DeduplicatePath(string targetPath)
    {
        if (!File.Exists(targetPath) && !Directory.Exists(targetPath)) return targetPath;
        string dir = Path.GetDirectoryName(targetPath) ?? ".";
        string name = Path.GetFileNameWithoutExtension(targetPath);
        string ext = Path.GetExtension(targetPath);
        for (int i = 1; i < 10000; i++)
        {
            string candidate = Path.Combine(dir, $"{name} ({i}){ext}");
            if (!File.Exists(candidate) && !Directory.Exists(candidate)) return candidate;
        }
        return Path.Combine(dir, $"{name}_{Guid.NewGuid():N}{ext}");
    }

    public static ConflictCheckResult DetectPasteConflicts(IReadOnlyList<string> sourcePaths, string targetDir)
    {
        var samples = new List<string>();
        int count = 0;
        bool samePath = false;
        foreach (string src in sourcePaths)
        {
            string name = Path.GetFileName(src.TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar));
            string dst = Path.Combine(targetDir, name);
            if (string.Equals(Path.GetFullPath(src), Path.GetFullPath(dst), StringComparison.OrdinalIgnoreCase))
            {
                samePath = true;
                count++;
                if (samples.Count < 6) samples.Add(name);
            }
            else if (File.Exists(dst) || Directory.Exists(dst))
            {
                count++;
                if (samples.Count < 6) samples.Add(name);
            }
        }
        return new ConflictCheckResult(count, samples, samePath);
    }

    public static void CopyEntry(string sourcePath, string destDir, bool overwrite = false) =>
        ExecuteTransfer(sourcePath, destDir, isMove: false, overwrite ? ConflictStrategy.Overwrite : ConflictStrategy.Rename);

    public static void MoveEntry(string sourcePath, string destDir, bool overwrite = false) =>
        ExecuteTransfer(sourcePath, destDir, isMove: true, overwrite ? ConflictStrategy.Overwrite : ConflictStrategy.Rename);

    public static void ExecuteTransfer(string sourcePath, string destDir, bool isMove, ConflictStrategy strategy)
    {
        Directory.CreateDirectory(destDir);
        string name = Path.GetFileName(sourcePath.TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar));
        string target = Path.Combine(destDir, name);
        bool samePath = string.Equals(Path.GetFullPath(sourcePath), Path.GetFullPath(target), StringComparison.OrdinalIgnoreCase);

        if (samePath)
        {
            if (isMove || strategy == ConflictStrategy.Skip || strategy == ConflictStrategy.Overwrite) return;
            target = DeduplicatePath(target);
        }
        else if (File.Exists(target) || Directory.Exists(target))
        {
            if (strategy == ConflictStrategy.Skip) return;
            if (strategy == ConflictStrategy.Rename) target = DeduplicatePath(target);
        }

        if (File.Exists(sourcePath))
        {
            if (isMove)
            {
                if (File.Exists(target)) File.Delete(target);
                File.Move(sourcePath, target);
            }
            else
            {
                File.Copy(sourcePath, target, overwrite: true);
            }
        }
        else if (Directory.Exists(sourcePath))
        {
            if (isMove && string.Equals(Path.GetPathRoot(sourcePath), Path.GetPathRoot(target), StringComparison.OrdinalIgnoreCase) && !Directory.Exists(target))
            {
                Directory.Move(sourcePath, target);
            }
            else
            {
                CopyDirectoryRecursive(sourcePath, target, strategy);
                if (isMove) Directory.Delete(sourcePath, recursive: true);
            }
        }
    }

    private static void CopyDirectoryRecursive(string srcDir, string dstDir, ConflictStrategy strategy)
    {
        Directory.CreateDirectory(dstDir);
        foreach (string file in Directory.EnumerateFiles(srcDir))
        {
            string dst = Path.Combine(dstDir, Path.GetFileName(file));
            if (File.Exists(dst))
            {
                if (strategy == ConflictStrategy.Skip) continue;
                if (strategy == ConflictStrategy.Rename) dst = DeduplicatePath(dst);
            }
            File.Copy(file, dst, overwrite: true);
        }
        foreach (string sub in Directory.EnumerateDirectories(srcDir))
            CopyDirectoryRecursive(sub, Path.Combine(dstDir, Path.GetFileName(sub)), strategy);
    }

    public static bool DeleteEntry(string path, bool permanent = false)
    {
        if (!File.Exists(path) && !Directory.Exists(path)) return false;
        if (!permanent && OperatingSystem.IsWindows())
        {
            if (MoveToWindowsRecycleBin(path)) return true;
        }
        if (Directory.Exists(path)) Directory.Delete(path, recursive: true);
        else File.Delete(path);
        return true;
    }

    public static void RevealInExplorer(string path)
    {
        if (!OperatingSystem.IsWindows()) return;
        try
        {
            if (File.Exists(path))
            {
                Process.Start(new ProcessStartInfo("explorer.exe", $"/select,\"{path}\"") { UseShellExecute = true });
            }
            else if (Directory.Exists(path))
            {
                Process.Start(new ProcessStartInfo("explorer.exe", $"\"{path}\"") { UseShellExecute = true });
            }
        }
        catch { }
    }

    public static Task<string> ComputeSha256Async(string filePath, CancellationToken ct = default) => Task.Run(async () =>
    {
        using var fs = new FileStream(filePath, FileMode.Open, FileAccess.Read, FileShare.Read, 128 * 1024, useAsync: true);
        using var sha = SHA256.Create();
        byte[] hash = await sha.ComputeHashAsync(fs, ct);
        return Convert.ToHexString(hash).ToLowerInvariant();
    }, ct);

    public static string ReadHexDump(string filePath, int maxBytes = 8192)
    {
        if (!File.Exists(filePath)) return string.Empty;
        byte[] buf = new byte[maxBytes];
        int read;
        using (var fs = new FileStream(filePath, FileMode.Open, FileAccess.Read, FileShare.Read))
            read = fs.Read(buf, 0, buf.Length);

        var sb = new StringBuilder(read * 4);
        for (int off = 0; off < read; off += 16)
        {
            sb.Append($"{off:X8}  ");
            int lineLen = Math.Min(16, read - off);
            for (int i = 0; i < 16; i++)
            {
                if (i < lineLen) sb.Append($"{buf[off + i]:X2} ");
                else sb.Append("   ");
                if (i == 7) sb.Append(' ');
            }
            sb.Append(" |");
            for (int i = 0; i < lineLen; i++)
            {
                byte b = buf[off + i];
                sb.Append(b is >= 32 and <= 126 ? (char)b : '.');
            }
            sb.AppendLine("|");
        }
        return sb.ToString();
    }

    public static string ReadTextPreview(string filePath, int maxBytes = 65536)
    {
        if (!File.Exists(filePath)) return string.Empty;
        byte[] buf = new byte[maxBytes];
        int read;
        using (var fs = new FileStream(filePath, FileMode.Open, FileAccess.Read, FileShare.Read))
            read = fs.Read(buf, 0, buf.Length);
        return Encoding.UTF8.GetString(buf, 0, read);
    }

    [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
    private struct SHFILEOPSTRUCTW
    {
        public nint hwnd;
        public uint wFunc;
        public nint pFrom;
        public nint pTo;
        public ushort fFlags;
        public int fAnyOperationsAborted;
        public nint hNameMappings;
        public nint lpszProgressTitle;
    }

    [LibraryImport("shell32.dll", EntryPoint = "SHFileOperationW")]
    private static unsafe partial int SHFileOperationW(SHFILEOPSTRUCTW* lpFileOp);

    private static unsafe bool MoveToWindowsRecycleBin(string path)
    {
        const uint FO_DELETE = 0x0003;
        const ushort FOF_ALLOWUNDO = 0x0040;
        const ushort FOF_NOCONFIRMATION = 0x0010;
        const ushort FOF_SILENT = 0x0004;
        string doubleNull = path + "\0\0";
        fixed (char* pFrom = doubleNull)
        {
            var op = new SHFILEOPSTRUCTW
            {
                wFunc = FO_DELETE,
                pFrom = (nint)pFrom,
                fFlags = FOF_ALLOWUNDO | FOF_NOCONFIRMATION | FOF_SILENT
            };
            return SHFileOperationW(&op) == 0 && op.fAnyOperationsAborted == 0;
        }
    }
}
