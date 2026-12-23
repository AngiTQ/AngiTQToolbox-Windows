using System.Runtime.InteropServices;

namespace AngiTQToolbox.Core.Tools;

public static partial class FileOperationsEngine
{
    public static string FormatSize(long bytes)
    {
        if (bytes < 0) return "0 B";
        if (bytes < 1024) return $"{bytes} B";
        double kb = bytes / 1024.0;
        if (kb < 1024) return $"{kb:F1} KB";
        double mb = kb / 1024.0;
        if (mb < 1024) return $"{mb:F2} MB";
        return $"{mb / 1024.0:F2} GB";
    }

    public static string DeduplicatePath(string targetPath)
    {
        if (!File.Exists(targetPath) && !Directory.Exists(targetPath)) return targetPath;
        string? parent = Path.GetDirectoryName(targetPath);
        bool isDir = Directory.Exists(targetPath);
        string baseName = isDir ? Path.GetFileName(targetPath) : Path.GetFileNameWithoutExtension(targetPath);
        string ext = isDir ? string.Empty : Path.GetExtension(targetPath);
        for (int i = 1; ; i++)
        {
            string candidate = Path.Combine(parent ?? ".", $"{baseName} ({i}){ext}");
            if (!File.Exists(candidate) && !Directory.Exists(candidate))
                return candidate;
        }
    }

    public static void CopyEntry(string sourcePath, string destDir, bool overwrite = false)
    {
        Directory.CreateDirectory(destDir);
        string target = Path.Combine(destDir, Path.GetFileName(sourcePath));
        if (!overwrite && (File.Exists(target) || Directory.Exists(target)))
            target = DeduplicatePath(target);

        if (File.Exists(sourcePath))
        {
            File.Copy(sourcePath, target, overwrite: true);
        }
        else if (Directory.Exists(sourcePath))
        {
            CopyDirectoryRecursive(sourcePath, target);
        }
    }

    public static void MoveEntry(string sourcePath, string destDir, bool overwrite = false)
    {
        Directory.CreateDirectory(destDir);
        string target = Path.Combine(destDir, Path.GetFileName(sourcePath));
        if (!overwrite && (File.Exists(target) || Directory.Exists(target)))
            target = DeduplicatePath(target);

        if (File.Exists(sourcePath))
        {
            if (overwrite && File.Exists(target)) File.Delete(target);
            File.Move(sourcePath, target);
        }
        else if (Directory.Exists(sourcePath))
        {
            try
            {
                Directory.Move(sourcePath, target);
            }
            catch (IOException)
            {
                CopyDirectoryRecursive(sourcePath, target);
                Directory.Delete(sourcePath, recursive: true);
            }
        }
    }

    public static bool DeleteEntry(string path, bool permanent = false)
    {
        if (!permanent && OperatingSystem.IsWindows())
        {
            if (MoveToWindowsRecycleBin(path)) return true;
        }
        if (File.Exists(path)) { File.Delete(path); return true; }
        if (Directory.Exists(path)) { Directory.Delete(path, recursive: true); return true; }
        return false;
    }

    private static void CopyDirectoryRecursive(string srcDir, string dstDir)
    {
        Directory.CreateDirectory(dstDir);
        foreach (string file in Directory.EnumerateFiles(srcDir))
        {
            File.Copy(file, Path.Combine(dstDir, Path.GetFileName(file)), overwrite: true);
        }
        foreach (string sub in Directory.EnumerateDirectories(srcDir))
        {
            CopyDirectoryRecursive(sub, Path.Combine(dstDir, Path.GetFileName(sub)));
        }
    }

    [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
    private struct ShFileOpStruct
    {
        public nint hwnd;
        public uint wFunc;
        public nint pFrom;
        public nint pTo;
        public ushort fFlags;
        [MarshalAs(UnmanagedType.Bool)]
        public bool fAnyOperationsAborted;
        public nint hNameMappings;
        public nint lpszProgressTitle;
    }

    [LibraryImport("shell32.dll", EntryPoint = "SHFileOperationW")]
    private static unsafe partial int SHFileOperationW(ShFileOpStruct* lpFileOp);

    private static unsafe bool MoveToWindowsRecycleBin(string path)
    {
        try
        {
            string full = Path.GetFullPath(path) + "\0\0";
            fixed (char* pFrom = full)
            {
                var op = new ShFileOpStruct
                {
                    wFunc = 0x0003, // FO_DELETE
                    pFrom = (nint)pFrom,
                    fFlags = 0x0040 | 0x0010 | 0x0004 | 0x0400 // FOF_ALLOWUNDO | FOF_NOCONFIRMATION | FOF_SILENT | FOF_NOERRORUI
                };
                return SHFileOperationW(&op) == 0 && !op.fAnyOperationsAborted;
            }
        }
        catch
        {
            return false;
        }
    }
}
