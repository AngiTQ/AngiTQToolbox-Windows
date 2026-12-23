using System.IO.Compression;
using System.Text;

namespace AngiTQToolbox.Core.Archive;

public sealed record FileMagicResult(
    string DetectedExt,
    string FormatName,
    string MimeType,
    bool IsArchive,
    bool IsOfficeDocument,
    bool IsDisguised,
    long EmbeddedArchiveOffset = 0,
    string? EmbeddedArchiveFormat = null,
    string? Recommendation = null);

public static class FileDetector
{
    public static readonly HashSet<string> OfficeExtensions = new(StringComparer.OrdinalIgnoreCase)
    {
        "docx", "xlsx", "pptx", "docm", "xlsm", "pptm", "dotx", "xltx", "potx",
        "odt", "ods", "odp", "doc", "xls", "ppt", "rtf"
    };

    public static readonly HashSet<string> ArchiveExtensions = new(StringComparer.OrdinalIgnoreCase)
    {
        "zip", "7z", "rar", "tar", "gz", "tgz", "bz2", "tbz2", "xz", "txz",
        "wim", "esd", "cab", "iso", "zst", "lzma", "001", "z01", "r00"
    };

    public static readonly HashSet<string> ImageExtensions = new(StringComparer.OrdinalIgnoreCase)
    {
        "png", "jpg", "jpeg", "bmp", "gif", "webp", "ico", "tif", "tiff"
    };

    public static readonly HashSet<string> VideoExtensions = new(StringComparer.OrdinalIgnoreCase)
    {
        "mp4", "mkv", "avi", "mov", "wmv", "flv", "webm", "m4v", "ts", "mts", "m4s"
    };

    public static readonly HashSet<string> AudioExtensions = new(StringComparer.OrdinalIgnoreCase)
    {
        "mp3", "flac", "wav", "aac", "m4a", "ogg", "opus", "wma"
    };

    public static readonly HashSet<string> ApkExtensions = new(StringComparer.OrdinalIgnoreCase)
    {
        "apk", "apks", "xapk", "apkm"
    };

    private static readonly byte[] Sig7z = [0x37, 0x7A, 0xBC, 0xAF, 0x27, 0x1C];
    private static readonly byte[] SigRar5 = [0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x01, 0x00];
    private static readonly byte[] SigRar4 = [0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x00];
    private static readonly byte[] SigZip = [0x50, 0x4B, 0x03, 0x04];
    private static readonly byte[] SigZipEmpty = [0x50, 0x4B, 0x05, 0x06];
    private static readonly byte[] SigZipSpan = [0x50, 0x4B, 0x07, 0x08];
    private static readonly byte[] SigGzip = [0x1F, 0x8B];
    private static readonly byte[] SigBzip2 = [0x42, 0x5A, 0x68];
    private static readonly byte[] SigXz = [0xFD, 0x37, 0x7A, 0x58, 0x5A, 0x00];
    private static readonly byte[] SigZstd = [0x28, 0xB5, 0x2F, 0xFD];
    private static readonly byte[] SigOle2 = [0xD0, 0xCF, 0x11, 0xE0, 0xA1, 0xB1, 0x1A, 0xE1];
    private static readonly byte[] SigPng = [0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A];
    private static readonly byte[] SigJpg = [0xFF, 0xD8, 0xFF];
    private static readonly byte[] SigGif = [0x47, 0x49, 0x46, 0x38];
    private static readonly byte[] SigPdf = [0x25, 0x50, 0x44, 0x46];
    private static readonly byte[] SigCab = [0x4D, 0x53, 0x43, 0x46];
    private static readonly byte[] SigWim = [0x4D, 0x53, 0x57, 0x49, 0x4D, 0x00, 0x00, 0x00];

    public static bool StartsWith(ReadOnlySpan<byte> data, ReadOnlySpan<byte> sig) =>
        data.Length >= sig.Length && data[..sig.Length].SequenceEqual(sig);

    public static FileMagicResult InspectFile(string filePath)
    {
        string ext = Path.GetExtension(filePath).TrimStart('.').ToLowerInvariant();
        if (!File.Exists(filePath))
            return new FileMagicResult(ext, "不存在", "application/octet-stream", false, false, false);

        byte[] header = new byte[512];
        int read;
        long fileLen;
        using (var fs = new FileStream(filePath, FileMode.Open, FileAccess.Read, FileShare.ReadWrite))
        {
            fileLen = fs.Length;
            read = fs.Read(header, 0, header.Length);
        }
        ReadOnlySpan<byte> span = header.AsSpan(0, read);

        // Exclude PE executables (.exe/.dll) from Office/archive false positives
        if (read >= 2 && span[0] == 0x4D && span[1] == 0x5A)
        {
            return new FileMagicResult("exe", "Windows 可执行文件 (PE)", "application/vnd.microsoft.portable-executable", false, false, false);
        }

        // 7-Zip
        if (StartsWith(span, Sig7z))
        {
            bool disguised = OfficeExtensions.Contains(ext) || (!ArchiveExtensions.Contains(ext) && ext != "7z");
            return new FileMagicResult("7z", "7-Zip 归档", "application/x-7z-compressed", true, false, disguised,
                Recommendation: disguised ? "检测到真实格式为 7z 压缩包，可直接解压或还原 .7z 后缀" : null);
        }

        // RAR5 / RAR4
        if (StartsWith(span, SigRar5) || StartsWith(span, SigRar4))
        {
            string fmt = StartsWith(span, SigRar5) ? "RAR5 归档" : "RAR4 归档";
            bool disguised = OfficeExtensions.Contains(ext) || (!ArchiveExtensions.Contains(ext) && ext != "rar");
            return new FileMagicResult("rar", fmt, "application/vnd.rar", true, false, disguised,
                Recommendation: disguised ? "检测到真实格式为 RAR 压缩包，可直接解压或还原 .rar 后缀" : null);
        }

        // ZIP family: distinguish OOXML Office / ODF / Android APK / real ZIP!
        if (StartsWith(span, SigZip) || StartsWith(span, SigZipEmpty) || StartsWith(span, SigZipSpan))
        {
            string? ooxmlExt = ProbeZipSubtype(filePath);
            if (ooxmlExt != null && OfficeExtensions.Contains(ooxmlExt))
            {
                bool disguisedAsArchive = ArchiveExtensions.Contains(ext);
                return new FileMagicResult(
                    ooxmlExt,
                    $"Office 文档 (.{ooxmlExt})",
                    "application/vnd.openxmlformats-officedocument",
                    IsArchive: false,
                    IsOfficeDocument: true,
                    IsDisguised: disguisedAsArchive,
                    Recommendation: disguisedAsArchive ? $"检测到该压缩包实为 .{ooxmlExt} Office 文档，可一键还原后缀" : null);
            }
            if (ooxmlExt == "apk")
            {
                return new FileMagicResult("apk", "Android 安装包 (APK)", "application/vnd.android.package-archive", true, false, ext != "apk" && !ApkExtensions.Contains(ext));
            }
            bool disguisedOffice = OfficeExtensions.Contains(ext);
            return new FileMagicResult(
                "zip",
                "ZIP 归档",
                "application/zip",
                IsArchive: true,
                IsOfficeDocument: false,
                IsDisguised: disguisedOffice || (!ArchiveExtensions.Contains(ext) && !ApkExtensions.Contains(ext)),
                Recommendation: disguisedOffice ? "该文件虽为 Office 后缀，实为普通 ZIP 压缩包，可直接解压或还原 .zip" : null);
        }

        // OLE2 Compound Document (.doc/.xls/.ppt/.msi)
        if (StartsWith(span, SigOle2))
        {
            if (ext == "msi")
                return new FileMagicResult("msi", "Windows 安装包 (MSI)", "application/x-msi", false, false, false);
            bool disguisedAsArchive = ArchiveExtensions.Contains(ext);
            return new FileMagicResult(
                OfficeExtensions.Contains(ext) ? ext : "doc",
                "传统 Office 文档 (OLE2)",
                "application/msword",
                IsArchive: false,
                IsOfficeDocument: true,
                IsDisguised: disguisedAsArchive,
                Recommendation: disguisedAsArchive ? "检测到真实内容为传统 Office 文档，建议还原后缀" : null);
        }

        if (StartsWith(span, SigGzip)) return new FileMagicResult("gz", "GZIP 压缩流", "application/gzip", true, false, !ArchiveExtensions.Contains(ext));
        if (StartsWith(span, SigBzip2)) return new FileMagicResult("bz2", "BZip2 压缩流", "application/x-bzip2", true, false, !ArchiveExtensions.Contains(ext));
        if (StartsWith(span, SigXz)) return new FileMagicResult("xz", "XZ / LZMA2 压缩流", "application/x-xz", true, false, !ArchiveExtensions.Contains(ext));
        if (StartsWith(span, SigZstd)) return new FileMagicResult("zst", "Zstandard 压缩流", "application/zstd", true, false, !ArchiveExtensions.Contains(ext));
        if (StartsWith(span, SigWim)) return new FileMagicResult("wim", "Windows 映像 (WIM)", "application/x-ms-wim", true, false, !ArchiveExtensions.Contains(ext));
        if (StartsWith(span, SigCab)) return new FileMagicResult("cab", "Windows Cabinet (CAB)", "application/vnd.ms-cab-compressed", true, false, !ArchiveExtensions.Contains(ext));
        if (read >= 262 && Encoding.ASCII.GetString(header, 257, 5) == "ustar")
            return new FileMagicResult("tar", "TAR 归档", "application/x-tar", true, false, !ArchiveExtensions.Contains(ext));
        if (StartsWith(span, SigPdf))
            return new FileMagicResult("pdf", "PDF 文档", "application/pdf", false, false, ext != "pdf");

        // Image / Video containers — check for embedded disguised archive (图种 / 视频种)
        string? mediaExt = null;
        string? mediaName = null;
        if (StartsWith(span, SigPng)) { mediaExt = "png"; mediaName = "PNG 图片"; }
        else if (StartsWith(span, SigJpg)) { mediaExt = "jpg"; mediaName = "JPEG 图片"; }
        else if (StartsWith(span, SigGif)) { mediaExt = "gif"; mediaName = "GIF 动图"; }
        else if (read >= 12 && Encoding.ASCII.GetString(header, 0, 4) == "RIFF" && Encoding.ASCII.GetString(header, 8, 4) == "WEBP") { mediaExt = "webp"; mediaName = "WebP 图片"; }
        else if (read >= 12 && Encoding.ASCII.GetString(header, 4, 4) == "ftyp") { mediaExt = "mp4"; mediaName = "MP4 视频"; }
        else if (read >= 4 && span[0] == 0x1A && span[1] == 0x45 && span[2] == 0xDF && span[3] == 0xA3) { mediaExt = "mkv"; mediaName = "MKV/WebM 视频"; }

        if (mediaExt != null)
        {
            var embedded = ScanEmbeddedArchive(filePath, fileLen);
            if (embedded != null)
            {
                return new FileMagicResult(
                    mediaExt,
                    $"{mediaName}（内嵌隐藏 {embedded.Value.Format.ToUpperInvariant()} 压缩包）",
                    "application/octet-stream",
                    IsArchive: true,
                    IsOfficeDocument: false,
                    IsDisguised: true,
                    EmbeddedArchiveOffset: embedded.Value.Offset,
                    EmbeddedArchiveFormat: embedded.Value.Format,
                    Recommendation: $"检测到伪装{mediaName}尾部内嵌 {embedded.Value.Format.ToUpperInvariant()} 归档（偏移 0x{embedded.Value.Offset:X}），可一键还原或直接解压");
            }
            bool extMismatch = !string.Equals(ext, mediaExt, StringComparison.OrdinalIgnoreCase) &&
                               !(mediaExt == "jpg" && ext == "jpeg") &&
                               !(mediaExt == "mp4" && ext is "m4v" or "mov" or "m4a" or "m4s");
            return new FileMagicResult(mediaExt, mediaName!, "application/octet-stream", false, false, extMismatch,
                Recommendation: extMismatch ? $"真实格式为 .{mediaExt}，建议修复后缀" : null);
        }

        if (read >= 5 && Encoding.ASCII.GetString(header, 0, 5) == "{\\rtf")
            return new FileMagicResult("rtf", "RTF 文档", "application/rtf", false, true, ext != "rtf");

        return new FileMagicResult(ext, "未知二进制 / 文本文件", "application/octet-stream", false, false, false);
    }

    private static string? ProbeZipSubtype(string filePath)
    {
        try
        {
            using var zip = ZipFile.OpenRead(filePath);
            bool hasContentTypes = false, hasWord = false, hasExcel = false, hasPpt = false, hasApk = false, hasMimetype = false;
            int checkedCount = 0;
            foreach (var entry in zip.Entries)
            {
                string n = entry.FullName.Replace('\\', '/');
                if (n == "[Content_Types].xml") hasContentTypes = true;
                else if (n.StartsWith("word/", StringComparison.OrdinalIgnoreCase)) hasWord = true;
                else if (n.StartsWith("xl/", StringComparison.OrdinalIgnoreCase)) hasExcel = true;
                else if (n.StartsWith("ppt/", StringComparison.OrdinalIgnoreCase)) hasPpt = true;
                else if (n == "AndroidManifest.xml") hasApk = true;
                else if (n == "mimetype") hasMimetype = true;
                if (++checkedCount > 200) break;
            }
            if (hasContentTypes)
            {
                if (hasWord) return "docx";
                if (hasExcel) return "xlsx";
                if (hasPpt) return "pptx";
            }
            if (hasMimetype)
            {
                var mimeEntry = zip.GetEntry("mimetype");
                if (mimeEntry != null)
                {
                    using var sr = new StreamReader(mimeEntry.Open(), Encoding.ASCII);
                    string mime = sr.ReadToEnd().Trim();
                    if (mime.Contains("opendocument.text")) return "odt";
                    if (mime.Contains("opendocument.spreadsheet")) return "ods";
                    if (mime.Contains("opendocument.presentation")) return "odp";
                }
            }
            if (hasApk) return "apk";
        }
        catch { }
        return null;
    }

    /// <summary>
    /// Scans a media file (up to 128 MB) for an embedded ZIP/7Z/RAR4/RAR5 archive signature appended after offset 64.
    /// </summary>
    public static (long Offset, string Format)? ScanEmbeddedArchive(string filePath, long fileLen = -1)
    {
        try
        {
            using var fs = new FileStream(filePath, FileMode.Open, FileAccess.Read, FileShare.ReadWrite);
            if (fileLen < 0) fileLen = fs.Length;
            long maxScan = Math.Min(fileLen, 128L * 1024 * 1024);
            if (maxScan <= 64) return null;

            const int chunkSize = 256 * 1024;
            const int overlap = 16;
            byte[] buf = new byte[chunkSize + overlap];
            long pos = 64;
            fs.Seek(pos, SeekOrigin.Begin);

            while (pos < maxScan)
            {
                int toRead = (int)Math.Min(chunkSize, maxScan - pos);
                int got = fs.Read(buf, 0, toRead);
                if (got <= 0) break;

                for (int i = 0; i <= got - 8; i++)
                {
                    byte b0 = buf[i];
                    if (b0 == 0x37 && buf[i + 1] == 0x7A && buf[i + 2] == 0xBC && buf[i + 3] == 0xAF && buf[i + 4] == 0x27 && buf[i + 5] == 0x1C)
                        return (pos + i, "7z");
                    if (b0 == 0x52 && buf[i + 1] == 0x61 && buf[i + 2] == 0x72 && buf[i + 3] == 0x21 && buf[i + 4] == 0x1A && buf[i + 5] == 0x07 && (buf[i + 6] == 0x00 || (buf[i + 6] == 0x01 && buf[i + 7] == 0x00)))
                        return (pos + i, "rar");
                    if (b0 == 0x50 && buf[i + 1] == 0x4B && buf[i + 2] == 0x03 && buf[i + 3] == 0x04)
                    {
                        // Verify ZIP EOCD exists near file tail so random PK\x03\x04 inside JPEG/MP4 isn't a false positive
                        if (HasZipEocdNearEnd(fs, fileLen))
                            return (pos + i, "zip");
                    }
                }
                if (got < chunkSize) break;
                pos += got - overlap;
                fs.Seek(pos, SeekOrigin.Begin);
            }
        }
        catch { }
        return null;
    }

    private static bool HasZipEocdNearEnd(FileStream fs, long fileLen)
    {
        long saved = fs.Position;
        try
        {
            int tailLen = (int)Math.Min(fileLen, 65557);
            byte[] tail = new byte[tailLen];
            fs.Seek(fileLen - tailLen, SeekOrigin.Begin);
            int got = fs.Read(tail, 0, tailLen);
            for (int i = got - 22; i >= 0; i--)
            {
                if (tail[i] == 0x50 && tail[i + 1] == 0x4B && tail[i + 2] == 0x05 && tail[i + 3] == 0x06)
                    return true;
            }
            return false;
        }
        finally
        {
            fs.Seek(saved, SeekOrigin.Begin);
        }
    }
}
