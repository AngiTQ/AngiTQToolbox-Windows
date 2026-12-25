using System.Runtime.CompilerServices;
using System.Runtime.InteropServices;
using System.Text;

namespace AngiTQToolbox.Core.Native;

public sealed record ArchiveEntryInfo(string Name, ulong Size, bool IsDirectory);

/// <summary>
/// Zero-JVM, 100% NativeAOT-compatible P/Invoke bridge to native C++ angitq-core.dll
/// (7-Zip 26.06 + bit7z 4.1.0 + UnRAR 7.30 Final + Win32 HiDPI Icons/Thumbnails/ShellExecute/Registry).
/// </summary>
public static unsafe partial class NativeCoreBridge
{
    private const string LibName = "angitq-core";

    private static readonly object LoadLock = new();
    private static bool _loadAttempted;
    private static nint _libHandle;

    public static bool IsLoaded
    {
        get
        {
            EnsureLoaded();
            return _libHandle != nint.Zero;
        }
    }

    public static string LoadedLibraryPath { get; private set; } = string.Empty;

    static NativeCoreBridge()
    {
        NativeLibrary.SetDllImportResolver(typeof(NativeCoreBridge).Assembly, ResolveLibrary);
    }

    private static nint ResolveLibrary(string libraryName, System.Reflection.Assembly assembly, DllImportSearchPath? searchPath)
    {
        if (!string.Equals(libraryName, LibName, StringComparison.OrdinalIgnoreCase))
            return nint.Zero;

        EnsureLoaded();
        return _libHandle;
    }

    public static bool EnsureLoaded()
    {
        if (_loadAttempted) return _libHandle != nint.Zero;
        lock (LoadLock)
        {
            if (_loadAttempted) return _libHandle != nint.Zero;
            _loadAttempted = true;

            string fileName = OperatingSystem.IsWindows() ? "angitq-core.dll" : "libangitq-core.so";
            string baseDir = AppContext.BaseDirectory;

            string[] candidates =
            [
                Path.Combine(baseDir, fileName),
                Path.Combine(baseDir, "resources", fileName),
                Path.Combine(baseDir, "native", fileName),
                Path.Combine(Environment.CurrentDirectory, fileName),
                Path.Combine(Environment.CurrentDirectory, "native", "build-v3", "Release", fileName),
                Path.Combine(Environment.CurrentDirectory, "native", "build", "Release", fileName)
            ];

            foreach (string candidate in candidates)
            {
                if (File.Exists(candidate) && NativeLibrary.TryLoad(candidate, out nint handle))
                {
                    _libHandle = handle;
                    LoadedLibraryPath = candidate;
                    return true;
                }
            }

            if (NativeLibrary.TryLoad(fileName, out nint sysHandle))
            {
                _libHandle = sysHandle;
                LoadedLibraryPath = fileName;
                return true;
            }

            return false;
        }
    }

    // ---- Native C ABI imports ----

    [LibraryImport(LibName, EntryPoint = "angitq_get_7z_version")]
    private static partial byte* Get7zVersionRaw();

    [LibraryImport(LibName, EntryPoint = "angitq_get_bit7z_version")]
    private static partial byte* GetBit7zVersionRaw();

    [LibraryImport(LibName, EntryPoint = "angitq_get_unrar_version")]
    private static partial byte* GetUnrarVersionRaw();

    [LibraryImport(LibName, EntryPoint = "angitq_set_zip_codepage")]
    public static partial void SetZipCodePage(uint codepage);

    [LibraryImport(LibName, EntryPoint = "angitq_decompress", StringMarshalling = StringMarshalling.Utf8)]
    private static partial int DecompressRaw(
        string archivePath,
        string destDir,
        string formatName,
        string password,
        uint codepage,
        delegate* unmanaged[Cdecl]<float, byte*, nint, int> progressCb,
        nint userData,
        byte* errBuf,
        nuint errBufLen);

    [LibraryImport(LibName, EntryPoint = "angitq_compress", StringMarshalling = StringMarshalling.Utf8)]
    private static partial int CompressRaw(
        byte** srcPaths,
        int srcCount,
        string destArchive,
        string formatName,
        int level,
        string password,
        int solid,
        ulong volumeSize,
        uint dictSize,
        string methodHint,
        delegate* unmanaged[Cdecl]<float, byte*, nint, int> progressCb,
        nint userData,
        byte* errBuf,
        nuint errBufLen);

    [LibraryImport(LibName, EntryPoint = "angitq_list_entries", StringMarshalling = StringMarshalling.Utf8)]
    private static partial int ListEntriesRaw(
        string archivePath,
        string formatName,
        string password,
        uint codepage,
        delegate* unmanaged[Cdecl]<byte*, ulong, int, nint, int> entryCb,
        nint userData,
        byte* errBuf,
        nuint errBufLen);

    [LibraryImport(LibName, EntryPoint = "angitq_is_7z_encrypted", StringMarshalling = StringMarshalling.Utf8)]
    private static partial int Is7zEncryptedRaw(string archivePath);

    [LibraryImport(LibName, EntryPoint = "angitq_verify_password_multivolume", StringMarshalling = StringMarshalling.Utf8)]
    private static partial int VerifyPasswordMultiVolumeRaw(
        byte** volumePaths,
        int volumeCount,
        string formatName,
        string password);

    [LibraryImport(LibName, EntryPoint = "angitq_decompress_multivolume", StringMarshalling = StringMarshalling.Utf8)]
    private static partial int DecompressMultiVolumeRaw(
        byte** volumePaths,
        int volumeCount,
        string destDir,
        string formatName,
        string password,
        uint codepage,
        delegate* unmanaged[Cdecl]<float, byte*, nint, int> progressCb,
        nint userData,
        byte* errBuf,
        nuint errBufLen);

    [LibraryImport(LibName, EntryPoint = "angitq_list_entries_multivolume", StringMarshalling = StringMarshalling.Utf8)]
    private static partial int ListEntriesMultiVolumeRaw(
        byte** volumePaths,
        int volumeCount,
        string formatName,
        string password,
        uint codepage,
        delegate* unmanaged[Cdecl]<byte*, ulong, int, nint, int> entryCb,
        nint userData,
        byte* errBuf,
        nuint errBufLen);

    [LibraryImport(LibName, EntryPoint = "angitq_extract_selected", StringMarshalling = StringMarshalling.Utf8)]
    private static partial int ExtractSelectedRaw(
        string archivePath, string destDir, string formatName, string password, uint codepage,
        byte** selectedNames, int selectedCount,
        delegate* unmanaged[Cdecl]<float, byte*, nint, int> progressCb, nint userData, byte* errBuf, nuint errBufLen);

    [LibraryImport(LibName, EntryPoint = "angitq_extract_selected_multivolume", StringMarshalling = StringMarshalling.Utf8)]
    private static partial int ExtractSelectedMultiVolumeRaw(
        byte** volumePaths, int volumeCount, string destDir, string formatName, string password, uint codepage,
        byte** selectedNames, int selectedCount,
        delegate* unmanaged[Cdecl]<float, byte*, nint, int> progressCb, nint userData, byte* errBuf, nuint errBufLen);

    [LibraryImport(LibName, EntryPoint = "angitq_rar_list_entries_multivolume", StringMarshalling = StringMarshalling.Utf8)]
    private static partial int RarListEntriesMultiVolumeRaw(
        byte** volumePaths, int volumeCount, string password, long startOffset,
        delegate* unmanaged[Cdecl]<byte*, ulong, int, nint, int> entryCb, nint userData, byte* errBuf, nuint errBufLen);

    [LibraryImport(LibName, EntryPoint = "angitq_rar_extract_multivolume", StringMarshalling = StringMarshalling.Utf8)]
    private static partial int RarExtractMultiVolumeRaw(
        byte** volumePaths, int volumeCount, string destDir, string password, long startOffset,
        byte** selectedNames, int selectedCount,
        delegate* unmanaged[Cdecl]<float, byte*, nint, int> progressCb, nint userData);

    [LibraryImport(LibName, EntryPoint = "angitq_rar_is_encrypted", StringMarshalling = StringMarshalling.Utf8)]
    private static partial int RarIsEncryptedRaw(string archivePath, long startOffset);

    [LibraryImport(LibName, EntryPoint = "angitq_rar_list_entries", StringMarshalling = StringMarshalling.Utf8)]
    private static partial int RarListEntriesRaw(
        string archivePath,
        string password,
        long startOffset,
        delegate* unmanaged[Cdecl]<byte*, ulong, int, nint, int> entryCb,
        nint userData,
        byte* errBuf,
        nuint errBufLen);

    [LibraryImport(LibName, EntryPoint = "angitq_rar_extract", StringMarshalling = StringMarshalling.Utf8)]
    private static partial int RarExtractRaw(
        string archivePath,
        string destDir,
        string password,
        long startOffset,
        delegate* unmanaged[Cdecl]<float, byte*, nint, int> progressCb,
        nint userData);

    [LibraryImport(LibName, EntryPoint = "angitq_win_extract_icon_argb", StringMarshalling = StringMarshalling.Utf8)]
    private static partial int WinExtractIconArgbRaw(string filePath, int iconIndex, int size, uint* outArgb);

    [LibraryImport(LibName, EntryPoint = "angitq_win_extract_shell_thumbnail_argb", StringMarshalling = StringMarshalling.Utf8)]
    private static partial int WinExtractShellThumbnailArgbRaw(string filePath, int maxSize, int* outWidth, int* outHeight, uint** outArgb);

    [LibraryImport(LibName, EntryPoint = "angitq_free_buffer")]
    private static partial void FreeBufferRaw(void* ptr);

    [LibraryImport(LibName, EntryPoint = "angitq_win_shell_execute_open", StringMarshalling = StringMarshalling.Utf8)]
    private static partial int WinShellExecuteOpenRaw(string filePath, string? workingDir);

    [LibraryImport(LibName, EntryPoint = "angitq_win_is_dark_mode")]
    private static partial int WinIsDarkModeRaw();

    // ---- UnmanagedCallersOnly trampolines (100% NativeAOT safe) ----

    private sealed class ProgressContext(Action<float, string>? onProgress, CancellationToken ct)
    {
        public Action<float, string>? OnProgress { get; } = onProgress;
        public CancellationToken Ct { get; } = ct;
    }

    [UnmanagedCallersOnly(CallConvs = [typeof(CallConvCdecl)])]
    private static int OnProgressUnmanaged(float progress, byte* statusUtf8, nint userData)
    {
        if (userData == nint.Zero) return 0;
        var handle = GCHandle.FromIntPtr(userData);
        if (handle.Target is not ProgressContext ctx) return 0;
        if (ctx.Ct.IsCancellationRequested) return 1;
        string status = statusUtf8 != null ? (Marshal.PtrToStringUTF8((nint)statusUtf8) ?? string.Empty) : string.Empty;
        ctx.OnProgress?.Invoke(progress, status);
        return ctx.Ct.IsCancellationRequested ? 1 : 0;
    }

    [UnmanagedCallersOnly(CallConvs = [typeof(CallConvCdecl)])]
    private static int OnEntryUnmanaged(byte* nameUtf8, ulong size, int isDir, nint userData)
    {
        if (userData == nint.Zero) return 0;
        var handle = GCHandle.FromIntPtr(userData);
        if (handle.Target is not List<ArchiveEntryInfo> list) return 0;
        string name = nameUtf8 != null ? (Marshal.PtrToStringUTF8((nint)nameUtf8) ?? string.Empty) : string.Empty;
        list.Add(new ArchiveEntryInfo(name, size, isDir != 0));
        return 0;
    }

    private static byte** AllocUtf8StringArray(IReadOnlyList<string> items, out List<nint> allocated)
    {
        allocated = new List<nint>(items.Count);
        byte** arr = (byte**)NativeMemory.Alloc((nuint)items.Count, (nuint)sizeof(byte*));
        for (int i = 0; i < items.Count; i++)
        {
            byte[] utf8 = Encoding.UTF8.GetBytes(items[i]);
            byte* buf = (byte*)NativeMemory.Alloc((nuint)(utf8.Length + 1));
            fixed (byte* src = utf8)
            {
                Buffer.MemoryCopy(src, buf, utf8.Length + 1, utf8.Length);
            }
            buf[utf8.Length] = 0;
            arr[i] = buf;
            allocated.Add((nint)buf);
        }
        return arr;
    }

    private static void FreeUtf8StringArray(byte** arr, List<nint> allocated)
    {
        foreach (nint ptr in allocated)
        {
            if (ptr != nint.Zero) NativeMemory.Free((void*)ptr);
        }
        if (arr != null) NativeMemory.Free(arr);
    }

    // ---- High-level safe managed wrappers ----

    public static string Get7zVersion() => IsLoaded ? (Marshal.PtrToStringUTF8((nint)Get7zVersionRaw()) ?? "26.06") : "未加载";
    public static string GetBit7zVersion() => IsLoaded ? (Marshal.PtrToStringUTF8((nint)GetBit7zVersionRaw()) ?? "4.1.0") : "未加载";
    public static string GetUnrarVersion() => IsLoaded ? (Marshal.PtrToStringUTF8((nint)GetUnrarVersionRaw()) ?? "7.30") : "未加载";

    public static (int Code, string Error) Decompress(
        string archivePath,
        string destDir,
        string formatName,
        string password,
        uint codepage,
        Action<float, string>? onProgress,
        CancellationToken ct)
    {
        if (!IsLoaded) return (-1, "angitq-core.dll 未加载");
        byte* errBuf = stackalloc byte[1024];
        errBuf[0] = 0;
        var ctx = new ProgressContext(onProgress, ct);
        var handle = GCHandle.Alloc(ctx);
        try
        {
            int rc = DecompressRaw(archivePath, destDir, formatName, password, codepage, &OnProgressUnmanaged, GCHandle.ToIntPtr(handle), errBuf, 1024);
            string err = Marshal.PtrToStringUTF8((nint)errBuf) ?? string.Empty;
            return (rc, err);
        }
        finally
        {
            handle.Free();
        }
    }

    public static (int Code, string Error) Compress(
        IReadOnlyList<string> srcPaths,
        string destArchive,
        string formatName,
        int level,
        string password,
        bool solid,
        ulong volumeSize,
        uint dictSize,
        string methodHint,
        Action<float, string>? onProgress,
        CancellationToken ct)
    {
        if (!IsLoaded) return (-1, "angitq-core.dll 未加载");
        byte* errBuf = stackalloc byte[1024];
        errBuf[0] = 0;
        byte** arr = AllocUtf8StringArray(srcPaths, out var allocated);
        var ctx = new ProgressContext(onProgress, ct);
        var handle = GCHandle.Alloc(ctx);
        try
        {
            int rc = CompressRaw(arr, srcPaths.Count, destArchive, formatName, level, password, solid ? 1 : 0, volumeSize, dictSize, methodHint, &OnProgressUnmanaged, GCHandle.ToIntPtr(handle), errBuf, 1024);
            string err = Marshal.PtrToStringUTF8((nint)errBuf) ?? string.Empty;
            return (rc, err);
        }
        finally
        {
            handle.Free();
            FreeUtf8StringArray(arr, allocated);
        }
    }

    public static (List<ArchiveEntryInfo> Entries, string Error) ListEntries(
        string archivePath,
        string formatName,
        string password,
        uint codepage = 0)
    {
        var list = new List<ArchiveEntryInfo>();
        if (!IsLoaded) return (list, "angitq-core.dll 未加载");
        byte* errBuf = stackalloc byte[1024];
        errBuf[0] = 0;
        var handle = GCHandle.Alloc(list);
        try
        {
            int rc = ListEntriesRaw(archivePath, formatName, password, codepage, &OnEntryUnmanaged, GCHandle.ToIntPtr(handle), errBuf, 1024);
            string err = rc == 0 ? string.Empty : (Marshal.PtrToStringUTF8((nint)errBuf) ?? "读取压缩包目录失败");
            return (list, err);
        }
        finally
        {
            handle.Free();
        }
    }

    public static int Is7zEncrypted(string archivePath) => IsLoaded ? Is7zEncryptedRaw(archivePath) : -1;

    public static int VerifyPasswordMultiVolume(IReadOnlyList<string> volumePaths, string formatName, string password)
    {
        if (!IsLoaded || volumePaths.Count == 0) return 2;
        byte** arr = AllocUtf8StringArray(volumePaths, out var allocated);
        try
        {
            return VerifyPasswordMultiVolumeRaw(arr, volumePaths.Count, formatName, password);
        }
        finally
        {
            FreeUtf8StringArray(arr, allocated);
        }
    }

    public static (int Code, string Error) DecompressMultiVolume(
        IReadOnlyList<string> volumePaths,
        string destDir,
        string formatName,
        string password,
        uint codepage,
        Action<float, string>? onProgress,
        CancellationToken ct)
    {
        if (!IsLoaded) return (-1, "angitq-core.dll 未加载");
        byte* errBuf = stackalloc byte[1024];
        errBuf[0] = 0;
        byte** arr = AllocUtf8StringArray(volumePaths, out var allocated);
        var ctx = new ProgressContext(onProgress, ct);
        var handle = GCHandle.Alloc(ctx);
        try
        {
            int rc = DecompressMultiVolumeRaw(arr, volumePaths.Count, destDir, formatName, password, codepage, &OnProgressUnmanaged, GCHandle.ToIntPtr(handle), errBuf, 1024);
            string err = Marshal.PtrToStringUTF8((nint)errBuf) ?? string.Empty;
            return (rc, err);
        }
        finally
        {
            handle.Free();
            FreeUtf8StringArray(arr, allocated);
        }
    }

    public static (List<ArchiveEntryInfo> Entries, string Error) ListEntriesMultiVolume(
        IReadOnlyList<string> volumePaths,
        string formatName,
        string password,
        uint codepage = 0)
    {
        var list = new List<ArchiveEntryInfo>();
        if (!IsLoaded || volumePaths.Count == 0) return (list, "angitq-core.dll 未加载");
        byte* errBuf = stackalloc byte[1024];
        errBuf[0] = 0;
        byte** arr = AllocUtf8StringArray(volumePaths, out var allocated);
        var handle = GCHandle.Alloc(list);
        try
        {
            int rc = ListEntriesMultiVolumeRaw(arr, volumePaths.Count, formatName, password, codepage, &OnEntryUnmanaged, GCHandle.ToIntPtr(handle), errBuf, 1024);
            string err = rc == 0 ? string.Empty : (Marshal.PtrToStringUTF8((nint)errBuf) ?? "读取分卷目录失败");
            return (list, err);
        }
        finally
        {
            handle.Free();
            FreeUtf8StringArray(arr, allocated);
        }
    }

    public static bool IsRarEncrypted(string archivePath, long startOffset = 0) =>
        IsLoaded && RarIsEncryptedRaw(archivePath, startOffset) != 0;

    public static (List<ArchiveEntryInfo> Entries, string Error) ListRarEntries(
        string archivePath,
        string password,
        long startOffset = 0)
    {
        var list = new List<ArchiveEntryInfo>();
        if (!IsLoaded) return (list, "angitq-core.dll 未加载");
        byte* errBuf = stackalloc byte[1024];
        errBuf[0] = 0;
        var handle = GCHandle.Alloc(list);
        try
        {
            int rc = RarListEntriesRaw(archivePath, password, startOffset, &OnEntryUnmanaged, GCHandle.ToIntPtr(handle), errBuf, 1024);
            string err = rc == 0 ? string.Empty : (Marshal.PtrToStringUTF8((nint)errBuf) ?? $"RAR 错误码 {rc}");
            return (list, err);
        }
        finally
        {
            handle.Free();
        }
    }

    public static int ExtractRar(
        string archivePath,
        string destDir,
        string password,
        long startOffset,
        Action<float, string>? onProgress,
        CancellationToken ct)
    {
        if (!IsLoaded) return -1;
        var ctx = new ProgressContext(onProgress, ct);
        var handle = GCHandle.Alloc(ctx);
        try
        {
            return RarExtractRaw(archivePath, destDir, password, startOffset, &OnProgressUnmanaged, GCHandle.ToIntPtr(handle));
        }
        finally
        {
            handle.Free();
        }
    }

    public static (int Code, string Error) ExtractSelected(
        string archivePath, string destDir, string formatName, string password, uint codepage,
        IReadOnlyList<string> selectedNames, Action<float, string>? onProgress, CancellationToken ct)
    {
        if (!IsLoaded) return (-1, "angitq-core.dll 未加载");
        byte* errBuf = stackalloc byte[1024]; errBuf[0] = 0;
        byte** selArr = AllocUtf8StringArray(selectedNames, out var selAllocated);
        var ctx = new ProgressContext(onProgress, ct);
        var handle = GCHandle.Alloc(ctx);
        try
        {
            int rc = ExtractSelectedRaw(archivePath, destDir, formatName, password, codepage, selArr, selectedNames.Count, &OnProgressUnmanaged, GCHandle.ToIntPtr(handle), errBuf, 1024);
            return (rc, Marshal.PtrToStringUTF8((nint)errBuf) ?? string.Empty);
        }
        finally { handle.Free(); FreeUtf8StringArray(selArr, selAllocated); }
    }

    public static (int Code, string Error) ExtractSelectedMultiVolume(
        IReadOnlyList<string> volumePaths, string destDir, string formatName, string password, uint codepage,
        IReadOnlyList<string> selectedNames, Action<float, string>? onProgress, CancellationToken ct)
    {
        if (!IsLoaded) return (-1, "angitq-core.dll 未加载");
        byte* errBuf = stackalloc byte[1024]; errBuf[0] = 0;
        byte** volArr = AllocUtf8StringArray(volumePaths, out var volAllocated);
        byte** selArr = AllocUtf8StringArray(selectedNames, out var selAllocated);
        var ctx = new ProgressContext(onProgress, ct);
        var handle = GCHandle.Alloc(ctx);
        try
        {
            int rc = ExtractSelectedMultiVolumeRaw(volArr, volumePaths.Count, destDir, formatName, password, codepage, selArr, selectedNames.Count, &OnProgressUnmanaged, GCHandle.ToIntPtr(handle), errBuf, 1024);
            return (rc, Marshal.PtrToStringUTF8((nint)errBuf) ?? string.Empty);
        }
        finally { handle.Free(); FreeUtf8StringArray(selArr, selAllocated); FreeUtf8StringArray(volArr, volAllocated); }
    }

    public static (List<ArchiveEntryInfo> Entries, string Error) ListRarEntriesMultiVolume(
        IReadOnlyList<string> volumePaths, string password, long startOffset = 0)
    {
        var list = new List<ArchiveEntryInfo>();
        if (!IsLoaded || volumePaths.Count == 0) return (list, "angitq-core.dll 未加载");
        byte* errBuf = stackalloc byte[1024]; errBuf[0] = 0;
        byte** volArr = AllocUtf8StringArray(volumePaths, out var volAllocated);
        var handle = GCHandle.Alloc(list);
        try
        {
            int rc = RarListEntriesMultiVolumeRaw(volArr, volumePaths.Count, password, startOffset, &OnEntryUnmanaged, GCHandle.ToIntPtr(handle), errBuf, 1024);
            return (list, rc == 0 ? string.Empty : (Marshal.PtrToStringUTF8((nint)errBuf) ?? $"RAR 错误码 {rc}"));
        }
        finally { handle.Free(); FreeUtf8StringArray(volArr, volAllocated); }
    }

    public static int ExtractRarMultiVolume(
        IReadOnlyList<string> volumePaths, string destDir, string password, long startOffset,
        IReadOnlyList<string>? selectedNames, Action<float, string>? onProgress, CancellationToken ct)
    {
        if (!IsLoaded || volumePaths.Count == 0) return -1;
        byte** volArr = AllocUtf8StringArray(volumePaths, out var volAllocated);
        List<nint>? selAllocated = null;
        byte** selArr = selectedNames is { Count: > 0 } ? AllocUtf8StringArray(selectedNames, out selAllocated) : null;
        var ctx = new ProgressContext(onProgress, ct);
        var handle = GCHandle.Alloc(ctx);
        try
        {
            return RarExtractMultiVolumeRaw(volArr, volumePaths.Count, destDir, password, startOffset, selArr, selectedNames?.Count ?? 0, &OnProgressUnmanaged, GCHandle.ToIntPtr(handle));
        }
        finally
        {
            handle.Free();
            if (selArr != null) FreeUtf8StringArray(selArr, selAllocated!);
            FreeUtf8StringArray(volArr, volAllocated);
        }
    }

    public static uint[]? ExtractWindowsIconArgb(string filePath, int iconIndex = 0, int size = 48)
    {
        if (!IsLoaded || !OperatingSystem.IsWindows()) return null;
        int clamped = Math.Clamp(size, 16, 256);
        uint[] pixels = new uint[clamped * clamped];
        fixed (uint* ptr = pixels)
        {
            return WinExtractIconArgbRaw(filePath, iconIndex, clamped, ptr) == 1 ? pixels : null;
        }
    }

    public static (int Width, int Height, uint[] Pixels)? ExtractWindowsShellThumbnail(string filePath, int maxSize = 180)
    {
        if (!IsLoaded || !OperatingSystem.IsWindows()) return null;
        int w = 0, h = 0;
        uint* rawPtr = null;
        if (WinExtractShellThumbnailArgbRaw(filePath, maxSize, &w, &h, &rawPtr) != 1 || rawPtr == null || w <= 0 || h <= 0)
            return null;
        try
        {
            uint[] copy = new uint[w * h];
            fixed (uint* dst = copy)
            {
                Buffer.MemoryCopy(rawPtr, dst, (long)copy.Length * sizeof(uint), (long)copy.Length * sizeof(uint));
            }
            return (w, h, copy);
        }
        finally
        {
            FreeBufferRaw(rawPtr);
        }
    }

    public static int ShellExecuteOpen(string filePath, string? workingDir = null)
    {
        if (!IsLoaded || !OperatingSystem.IsWindows()) return 0;
        return WinShellExecuteOpenRaw(filePath, workingDir);
    }

    public static bool? IsWindowsDarkMode()
    {
        if (!IsLoaded || !OperatingSystem.IsWindows()) return null;
        int rc = WinIsDarkModeRaw();
        return rc switch
        {
            1 => true,
            0 => false,
            _ => null
        };
    }
}
