using System.Buffers.Binary;
using System.IO.Compression;
using System.Text;
using System.Text.RegularExpressions;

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
    public static readonly HashSet<string> ArchiveExtensions = new(StringComparer.OrdinalIgnoreCase)
    {
        "7z", "7zip", "zip", "zipx", "rar", "rar5", "tar", "gz", "gzip", "tgz", "bz2", "bzip2", "tbz", "tbz2",
        "xz", "txz", "zst", "zstd", "tzst", "wim", "cab", "iso", "img", "arj", "lzh", "lha", "lz4", "ar",
        "001", "z01", "r00", "r01", "s01"
    };

    public static readonly HashSet<string> OfficeDocumentExtensions = new(StringComparer.OrdinalIgnoreCase)
    {
        "docx", "docm", "dotx", "dotm", "xlsx", "xlsm", "xltx", "xltm", "xlsb",
        "pptx", "pptm", "potx", "potm", "ppsx", "ppsm",
        "doc", "dot", "wps", "wpt", "xls", "xlt", "et", "ett", "ppt", "pot", "pps", "dps",
        "odt", "ods", "odp", "rtf"
    };

    public static readonly HashSet<string> ImageExtensions = new(StringComparer.OrdinalIgnoreCase)
    {
        "png", "jpg", "jpeg", "jfif", "webp", "bmp", "gif", "ico", "tif", "tiff", "avif", "heic", "heif"
    };

    public static readonly HashSet<string> VideoExtensions = new(StringComparer.OrdinalIgnoreCase)
    {
        "mp4", "mkv", "avi", "mov", "wmv", "flv", "webm", "m4v", "ts", "mts", "m2ts", "3gp", "rmvb", "mpg", "mpeg", "f4v", "asf"
    };

    public static readonly HashSet<string> AudioExtensions = new(StringComparer.OrdinalIgnoreCase)
    {
        "mp3", "wav", "flac", "aac", "ogg", "oga", "m4a", "wma", "opus", "ape", "amr", "aiff", "mid", "midi"
    };

    public static readonly HashSet<string> ArchiveMagicExtensions = new(StringComparer.OrdinalIgnoreCase)
    {
        "7z", "rar", "rar5", "zip", "gz", "bz2", "xz", "zst", "tar", "cab", "wim", "iso", "lz4"
    };

    private static readonly string[][] OfficeEquivalentFamilies =
    [
        ["docx", "docm", "dotx", "dotm"],
        ["xlsx", "xlsm", "xltx", "xltm", "xlsb"],
        ["pptx", "pptm", "potx", "potm", "ppsx", "ppsm"],
        ["doc", "dot", "wps", "wpt"],
        ["xls", "xlt", "et", "ett"],
        ["ppt", "pot", "pps", "dps"],
        ["odt"], ["ods"], ["odp"], ["rtf"]
    ];

    private static readonly string[][] CompatibleExtGroups =
    [
        ["jpeg", "jfif", "jpe", "jpg"],
        ["tiff", "tif"],
        ["heif", "heic"],
        ["avif"],
        ["apks", "xapk", "apkm", "docx", "docm", "dotx", "xlsx", "xlsm", "xltx", "pptx", "pptm", "potx", "ppsx",
         "epub", "zipx", "apk", "aab", "jar", "war", "ear", "aar", "odt", "ods", "odp", "cbz", "crx", "xpi",
         "ipa", "kmz", "vsix", "whl", "zip"],
        ["rar5", "cbr", "rar"],
        ["7zip", "cb7", "7z"],
        ["gzip", "tgz", "gz"],
        ["bzip2", "tbz2", "tbz", "bz2"],
        ["txz", "xz"],
        ["zstd", "tzst", "zst"],
        ["mp4", "m4v", "mov", "m4a", "m4s", "3gp", "3g2", "f4v"],
        ["webm", "mkv", "mka", "mks"],
        ["opus", "oga", "ogv", "ogg"],
        ["midi", "mid"],
        ["sqlite3", "sqlite", "db3", "db"],
        ["exe", "dll", "sys", "scr"]
    ];

    private static readonly HashSet<int> ValidZipMethods = [0, 8, 9, 12, 14, 93, 99];

    private static readonly byte[] Sig7z = [0x37, 0x7A, 0xBC, 0xAF, 0x27, 0x1C];
    private static readonly byte[] SigRar5 = [0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x01, 0x00];
    private static readonly byte[] SigRar4 = [0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x00];
    private static readonly byte[] SigGzip = [0x1F, 0x8B, 0x08];
    private static readonly byte[] SigXz = [0xFD, 0x37, 0x7A, 0x58, 0x5A, 0x00];
    private static readonly byte[] SigZstd = [0x28, 0xB5, 0x2F, 0xFD];
    private static readonly byte[] SigWim = [0x4D, 0x53, 0x57, 0x49, 0x4D, 0x00, 0x00, 0x00];
    private static readonly byte[] SigCab = [0x4D, 0x53, 0x43, 0x46, 0x00, 0x00, 0x00, 0x00];
    private static readonly byte[] SigPng = [0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A];
    private static readonly byte[] SigJpg = [0xFF, 0xD8, 0xFF];
    private static readonly byte[] SigGif87 = "GIF87a"u8.ToArray();
    private static readonly byte[] SigGif89 = "GIF89a"u8.ToArray();
    private static readonly byte[] SigPdf = "%PDF-"u8.ToArray();
    private static readonly byte[] SigAsf = [0x30, 0x26, 0xB2, 0x75, 0x8E, 0x66, 0xCF, 0x11];

    public static bool IsDetectedArchiveExtension(string? ext) =>
        !string.IsNullOrWhiteSpace(ext) && ArchiveMagicExtensions.Contains(ext.TrimStart('.'));

    public static bool IsExtensionEquivalent(string? declaredExt, string? detectedExt)
    {
        string e1 = (declaredExt ?? "").TrimStart('.').ToLowerInvariant();
        string e2 = (detectedExt ?? "").TrimStart('.').ToLowerInvariant();
        if (e1.Length == 0 || e2.Length == 0) return false;
        if (e1 == e2) return true;
        if (OfficeDocumentExtensions.Contains(e2))
            return OfficeEquivalentFamilies.Any(f => f.Contains(e1) && f.Contains(e2));
        if (OfficeDocumentExtensions.Contains(e1) && e2 == "zip")
            return false;
        return CompatibleExtGroups.Any(g => g.Contains(e1) && g.Contains(e2));
    }

    public static IReadOnlyList<string> GetCompatibleExtensionsFor(string detectedExt)
    {
        string lower = detectedExt.ToLowerInvariant();
        if (OfficeDocumentExtensions.Contains(lower))
        {
            var fam = OfficeEquivalentFamilies.FirstOrDefault(f => f.Contains(lower));
            return fam != null ? fam.OrderByDescending(x => x.Length).ToArray() : [lower];
        }
        var grp = CompatibleExtGroups.FirstOrDefault(g => g.Contains(lower));
        return grp != null ? grp.OrderByDescending(x => x.Length).ToArray() : [lower];
    }

    public static bool HasValidTarHeader(string filePath)
    {
        try
        {
            var fi = new FileInfo(filePath);
            if (!fi.Exists || fi.Length < 512) return false;
            byte[] header = new byte[512];
            using var fs = new FileStream(filePath, FileMode.Open, FileAccess.Read, FileShare.ReadWrite);
            if (fs.Read(header, 0, 512) < 512) return false;
            if (header[257] == 'u' && header[258] == 's' && header[259] == 't' && header[260] == 'a' && header[261] == 'r')
                return true;
            string checksumStr = Encoding.ASCII.GetString(header, 148, 8).Trim('\0', ' ');
            if (checksumStr.Length == 0) return false;
            long stored = Convert.ToInt64(checksumStr, 8);
            long unsignedSum = 0;
            for (int i = 0; i < 512; i++)
                unsignedSum += (i >= 148 && i <= 155) ? 32L : header[i];
            return unsignedSum == stored;
        }
        catch { return false; }
    }

    public static string? DetectMagicExtension(string filePath)
    {
        if (!File.Exists(filePath)) return null;
        try
        {
            byte[] header = new byte[512];
            int read;
            using (var fs = new FileStream(filePath, FileMode.Open, FileAccess.Read, FileShare.ReadWrite))
                read = fs.Read(header, 0, header.Length);
            if (read < 3) return null;

            var span = header.AsSpan(0, read);
            if (StartsWith(span, Sig7z)) return "7z";
            if (StartsWith(span, SigRar5) || StartsWith(span, SigRar4)) return "rar";

            if (read >= 4 && span[0] == 0x50 && span[1] == 0x4B &&
                ((span[2] == 0x03 && span[3] == 0x04) || (span[2] == 0x05 && span[3] == 0x06) ||
                 (span[2] == 0x07 && span[3] == 0x08) || (span[2] == 0x30 && span[3] == 0x30)))
            {
                if (span[2] == 0x03 && span[3] == 0x04 && read >= 70 && AsciiAt(header, read, 30, "mimetype"))
                {
                    string probe = Encoding.Latin1.GetString(header, 38, Math.Min(read - 38, 96)).ToLowerInvariant();
                    if (probe.Contains("opendocument.text")) return "odt";
                    if (probe.Contains("opendocument.spreadsheet")) return "ods";
                    if (probe.Contains("opendocument.presentation")) return "odp";
                }
                string? officeOrSub = ProbeZipSubtype(filePath);
                if (officeOrSub != null && OfficeDocumentExtensions.Contains(officeOrSub)) return officeOrSub;
                return "zip";
            }

            if (StartsWith(span, SigGzip)) return "gz";
            if (read >= 4 && span[0] == 0x42 && span[1] == 0x5A && span[2] == 0x68 && span[3] is >= 0x31 and <= 0x39) return "bz2";
            if (StartsWith(span, SigXz)) return "xz";
            if (StartsWith(span, SigZstd)) return "zst";
            if (StartsWith(span, SigCab)) return "cab";
            if (StartsWith(span, SigWim)) return "wim";

            if (StartsWith(span, SigJpg)) return "jpg";
            if (read >= 4 && span[0] == 0x89 && span[1] == 0x50 && span[2] == 0x4E && span[3] == 0x47) return "png";
            if (StartsWith(span, SigGif87) || StartsWith(span, SigGif89)) return "gif";
            if (read >= 4 && ((span[0] == 0x49 && span[1] == 0x49 && span[2] == 0x2A && span[3] == 0x00) ||
                              (span[0] == 0x4D && span[1] == 0x4D && span[2] == 0x00 && span[3] == 0x2A))) return "tif";
            if (read >= 18 && span[0] == 0x42 && span[1] == 0x4D)
            {
                int dib = BinaryPrimitives.ReadInt32LittleEndian(span.Slice(14, 4));
                if (dib is 12 or 40 or 52 or 56 or 108 or 124) return "bmp";
            }
            if (read >= 6 && span[0] == 0x00 && span[1] == 0x00 && span[2] == 0x01 && span[3] == 0x00)
            {
                int cnt = BinaryPrimitives.ReadUInt16LittleEndian(span.Slice(4, 2));
                if (cnt is >= 1 and <= 256) return "ico";
            }
            if (read >= 12 && AsciiAt(header, read, 0, "RIFF"))
            {
                if (AsciiAt(header, read, 8, "WEBP")) return "webp";
                if (AsciiAt(header, read, 8, "AVI ")) return "avi";
                if (AsciiAt(header, read, 8, "WAVE")) return "wav";
            }
            if (read >= 12 && AsciiAt(header, read, 4, "ftyp"))
            {
                string major = Encoding.ASCII.GetString(header, 8, 4);
                int boxSize = BinaryPrimitives.ReadInt32BigEndian(span[..4]);
                int brandEnd = (boxSize >= 16 && boxSize <= read) ? boxSize : Math.Min(read, 64);
                var allBrands = new List<string> { major };
                for (int off = 16; off + 4 <= brandEnd; off += 4)
                    allBrands.Add(Encoding.ASCII.GetString(header, off, 4));

                if (major is "avif" or "avis" || allBrands.Any(b => b is "avif" or "avis")) return "avif";
                if (major is "heic" or "heix" or "hevc" or "hevx" ||
                    (major is "mif1" or "msf1" && allBrands.Any(b => b is "heic" or "heix" or "hevc" or "hevx")))
                    return "heic";
                if (major == "qt  ") return "mov";
                if (major.Equals("M4V ", StringComparison.OrdinalIgnoreCase)) return "m4v";
                if (major.Equals("M4A ", StringComparison.OrdinalIgnoreCase) ||
                    major.Equals("M4B ", StringComparison.OrdinalIgnoreCase) ||
                    major.Equals("M4P ", StringComparison.OrdinalIgnoreCase)) return "m4a";
                if (major.StartsWith("3gp", StringComparison.OrdinalIgnoreCase) || major.StartsWith("3g2", StringComparison.OrdinalIgnoreCase)) return "3gp";
                return "mp4";
            }
            if (read >= 4 && span[0] == 0x1A && span[1] == 0x45 && span[2] == 0xDF && span[3] == 0xA3)
            {
                string probe = Encoding.Latin1.GetString(header, 0, Math.Min(read, 128)).ToLowerInvariant();
                return probe.Contains("webm") ? "webm" : "mkv";
            }
            if (read >= 4 && span[0] == 0x46 && span[1] == 0x4C && span[2] == 0x56 && span[3] == 0x01) return "flv";
            if (StartsWith(span, SigAsf)) return "wmv";
            if (read >= 4 && span[0] == 0x2E && span[1] == 0x52 && span[2] == 0x4D && span[3] == 0x46) return "rmvb";
            if (read >= 5 && span[0] == 0x00 && span[1] == 0x00 && span[2] == 0x01 && span[3] == 0xBA)
            {
                byte b4 = span[4];
                if ((b4 & 0xC4) == 0x44 || (b4 & 0xF1) == 0x21) return "mpg";
            }
            if (read >= 377 && span[0] == 0x47 && span[188] == 0x47 && span[376] == 0x47) return "ts";
            if (AsciiAt(header, read, 0, "fLaC")) return "flac";
            if (AsciiAt(header, read, 0, "OggS")) return "ogg";
            if (AsciiAt(header, read, 0, "MAC ")) return "ape";
            if (AsciiAt(header, read, 0, "#!AMR\n") || AsciiAt(header, read, 0, "#!AMR-WB\n")) return "amr";
            if (read >= 12 && AsciiAt(header, read, 0, "FORM") && (AsciiAt(header, read, 8, "AIFF") || AsciiAt(header, read, 8, "AIFC"))) return "aiff";
            if (AsciiAt(header, read, 0, "ID3")) return "mp3";
            if (span[0] == 0xFF && span[1] is 0xFB or 0xF3 or 0xF2 or 0xFA)
            {
                int br = (span[2] >> 4) & 0x0F;
                int sr = (span[2] >> 2) & 0x03;
                if (br is >= 1 and <= 14 && sr is >= 0 and <= 2) return "mp3";
            }
            if (read >= 7 && span[0] == 0xFF && span[1] is 0xF1 or 0xF9)
            {
                int sr = (span[2] >> 2) & 0x0F;
                int frameLen = ((span[3] & 0x03) << 11) | (span[4] << 3) | ((span[5] >> 5) & 0x07);
                if (sr is >= 0 and <= 12 && frameLen >= 7) return "aac";
            }
            if (AsciiAt(header, read, 0, "MThd")) return "mid";
            if (AsciiAt(header, read, 0, "{\\rtf")) return "rtf";
            if (StartsWith(span, SigPdf)) return "pdf";
            if (AsciiAt(header, read, 0, "SQLite format 3\0")) return "db";
            if (read >= 6 && span[0] == 0x64 && span[1] == 0x65 && span[2] == 0x78 && span[3] == 0x0A && span[4] == 0x30 && span[5] == 0x33) return "dex";
            if (read >= 263 && AsciiAt(header, read, 257, "ustar")) return "tar";
            return null;
        }
        catch { return null; }
    }

    public static FileMagicResult InspectFile(string filePath)
    {
        if (!File.Exists(filePath))
            return new FileMagicResult("", "文件不存在", "application/octet-stream", false, false, false);

        string ext = Path.GetExtension(filePath).TrimStart('.').ToLowerInvariant();
        string? detected = DetectMagicExtension(filePath);
        long fileLen = 0;
        try { fileLen = new FileInfo(filePath).Length; } catch { }

        if (string.IsNullOrEmpty(detected))
            return new FileMagicResult(ext, "未知二进制 / 文本文件", "application/octet-stream", false, false, false);

        bool isOffice = OfficeDocumentExtensions.Contains(detected);
        bool isArchive = ArchiveMagicExtensions.Contains(detected) && !isOffice;
        string displayName = GetFormatDisplayName(detected);
        bool mismatch = !string.IsNullOrEmpty(ext) ? !IsExtensionEquivalent(ext, detected) : true;

        if (isOffice)
        {
            return new FileMagicResult(detected, displayName, "application/octet-stream", false, true, mismatch,
                Recommendation: mismatch ? $"内部结构确认为 {displayName} (.{detected})，建议修正后缀" : null);
        }

        // Check ZIP subcontainers like APK/EPUB/JAR
        if (detected == "zip")
        {
            string? sub = ProbeZipSubtype(filePath);
            if (sub == "apk")
                return new FileMagicResult("apk", "Android 安装包 (APK)", "application/vnd.android.package-archive", false, false,
                    ext is not ("apk" or "apks" or "xapk" or "apkm" or "zip"));
        }

        // Media containers: check for embedded polyglot archive (图种 / 视频种)
        if (ImageExtensions.Contains(detected) || VideoExtensions.Contains(detected))
        {
            var embedded = ScanEmbeddedArchive(filePath, fileLen);
            if (embedded != null && embedded.Value.Offset > 0)
            {
                return new FileMagicResult(
                    detected,
                    $"{displayName}（内嵌隐藏 {embedded.Value.Format.ToUpperInvariant()} 压缩包）",
                    "application/octet-stream",
                    IsArchive: true,
                    IsOfficeDocument: false,
                    IsDisguised: true,
                    EmbeddedArchiveOffset: embedded.Value.Offset,
                    EmbeddedArchiveFormat: embedded.Value.Format,
                    Recommendation: $"检测到伪装{displayName}尾部内嵌 {embedded.Value.Format.ToUpperInvariant()} 归档（偏移 0x{embedded.Value.Offset:X}），可一键还原或直接解压");
            }
        }

        return new FileMagicResult(
            detected,
            displayName,
            "application/octet-stream",
            IsArchive: isArchive,
            IsOfficeDocument: false,
            IsDisguised: mismatch,
            Recommendation: mismatch ? $"真实格式为 {displayName} (.{detected})，建议修复后缀" : null);
    }

    public static string GetFormatDisplayName(string ext) => ext.ToLowerInvariant() switch
    {
        "7z" => "7-Zip 压缩包",
        "rar" or "rar5" => "RAR 压缩包",
        "zip" => "ZIP 压缩包",
        "gz" => "GZIP 压缩流",
        "bz2" => "BZIP2 压缩流",
        "xz" => "XZ / LZMA2 压缩流",
        "zst" => "Zstandard 压缩流",
        "tar" => "TAR 归档",
        "wim" => "Windows 映像 (WIM)",
        "cab" => "Windows CAB 归档",
        "docx" => "Word 文档 (DOCX)",
        "xlsx" => "Excel 表格 (XLSX)",
        "pptx" => "PowerPoint 演示 (PPTX)",
        "odt" => "OpenDocument 文档 (ODT)",
        "ods" => "OpenDocument 表格 (ODS)",
        "odp" => "OpenDocument 演示 (ODP)",
        "rtf" => "RTF 文档",
        "pdf" => "PDF 文档",
        "jpg" or "jpeg" => "JPEG 图片",
        "png" => "PNG 图片",
        "gif" => "GIF 动图",
        "webp" => "WebP 图片",
        "bmp" => "BMP 位图",
        "ico" => "ICO 图标",
        "tif" or "tiff" => "TIFF 图片",
        "avif" => "AVIF 图片",
        "heic" => "HEIC 图片",
        "mp4" => "MP4 视频",
        "mov" => "MOV 视频",
        "m4v" => "M4V 视频",
        "3gp" => "3GP 视频",
        "mkv" => "MKV 视频",
        "webm" => "WebM 视频",
        "avi" => "AVI 视频",
        "flv" => "FLV 视频",
        "wmv" => "WMV 视频",
        "rmvb" => "RMVB 视频",
        "mpg" => "MPEG 视频",
        "ts" => "MPEG-TS 视频",
        "mp3" => "MP3 音频",
        "flac" => "FLAC 无损音频",
        "wav" => "WAV 音频",
        "m4a" => "M4A 音频",
        "ogg" => "OGG 音频",
        "aac" => "AAC 音频",
        "ape" => "APE 无损音频",
        "db" => "SQLite 数据库",
        "dex" => "Android DEX 字节码",
        "apk" => "Android 安装包 (APK)",
        _ => ext.ToUpperInvariant() + " 文件"
    };

    public static string? ProbeZipSubtype(string filePath)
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

    public static bool IsValidZipLocalHeader(ReadOnlySpan<byte> buf, int i)
    {
        if (i + 30 > buf.Length) return false;
        if (buf[i] != 0x50 || buf[i + 1] != 0x4B || buf[i + 2] != 0x03 || buf[i + 3] != 0x04) return false;
        int versionNeeded = BinaryPrimitives.ReadUInt16LittleEndian(buf.Slice(i + 4, 2)) & 0xFF;
        int method = BinaryPrimitives.ReadUInt16LittleEndian(buf.Slice(i + 8, 2));
        int nameLen = BinaryPrimitives.ReadUInt16LittleEndian(buf.Slice(i + 26, 2));
        if (versionNeeded is < 10 or > 63) return false;
        if (!ValidZipMethods.Contains(method)) return false;
        if (nameLen is < 1 or > 4096) return false;
        int nameEnd = Math.Min(buf.Length, i + 30 + nameLen);
        for (int k = i + 30; k < nameEnd; k++)
            if (buf[k] == 0) return false;
        return true;
    }

    /// <summary>
    /// Fast high-precision polyglot embedded archive detector synced with Android DisguisedArchiveDetector.kt.
    /// Uses media container tail fast-jump (MP4/PNG/RIFF/BMP) + ZIP EOCD tail check + overlap-safe streaming scan.
    /// </summary>
    public static (long Offset, string Format)? ScanEmbeddedArchive(string filePath, long fileLen = -1)
    {
        try
        {
            using var fs = new FileStream(filePath, FileMode.Open, FileAccess.Read, FileShare.ReadWrite);
            if (fileLen < 0) fileLen = fs.Length;
            if (fileLen <= 32) return null;

            // Step 1: Media container tail fast-jump (MP4/MOV, PNG, RIFF, BMP)
            long? mediaEnd = EstimateMediaPayloadEndOffset(fs, fileLen);
            if (mediaEnd is > 0 && mediaEnd.Value < fileLen)
            {
                var fast = ScanRangeForStrictArchive(fs, mediaEnd.Value, Math.Min(fileLen, mediaEnd.Value + 65536), fileLen, true);
                if (fast != null) return fast;
            }

            // Step 2: Fast ZIP EOCD tail check (<1ms even for multi-GB videos)
            long? eocdOffset = FindZipOffsetViaEocd(fs, fileLen);
            if (eocdOffset is > 0)
            {
                long preStart = Math.Max(64, eocdOffset.Value - 8192);
                if (preStart < eocdOffset.Value)
                {
                    var rarOr7z = ScanRangeForStrictArchive(fs, preStart, eocdOffset.Value, fileLen, false);
                    if (rarOr7z != null) return rarOr7z;
                }
                return (eocdOffset.Value, "zip");
            }

            // Step 3: Streaming scan up to 128 MB
            return ScanRangeForStrictArchive(fs, 64, Math.Min(fileLen, 128L * 1024 * 1024), fileLen, true);
        }
        catch { return null; }
    }

    private static long? EstimateMediaPayloadEndOffset(FileStream fs, long fileLen)
    {
        byte[] header = new byte[16];
        fs.Seek(0, SeekOrigin.Begin);
        if (fs.Read(header, 0, 16) < 12) return null;

        // MP4/MOV ISO BMFF
        if (header[4] == 'f' && header[5] == 't' && header[6] == 'y' && header[7] == 'p')
        {
            long pos = 0;
            byte[] bh = new byte[16];
            int count = 0;
            while (pos + 8 <= fileLen && count < 2048)
            {
                fs.Seek(pos, SeekOrigin.Begin);
                if (fs.Read(bh, 0, 8) < 8) break;
                uint sz32 = BinaryPrimitives.ReadUInt32BigEndian(bh.AsSpan(0, 4));
                bool validType = true;
                for (int k = 4; k < 8; k++) if (bh[k] is < 0x20 or > 0x7E) { validType = false; break; }
                if (!validType) break;
                long boxSize;
                if (sz32 == 1)
                {
                    if (pos + 16 > fileLen || fs.Read(bh, 8, 8) < 8) break;
                    boxSize = BinaryPrimitives.ReadInt64BigEndian(bh.AsSpan(8, 8));
                    if (boxSize < 16) break;
                }
                else if (sz32 == 0) return null;
                else if (sz32 < 8) break;
                else boxSize = sz32;
                if (boxSize > fileLen - pos) break;
                pos += boxSize;
                count++;
            }
            return (pos >= 8 && pos < fileLen) ? pos : null;
        }

        // PNG chunk walk to IEND
        if (StartsWith(header.AsSpan(0, 8), SigPng))
        {
            long pos = 8;
            byte[] ch = new byte[8];
            int chunks = 0;
            while (pos + 12 <= fileLen && chunks < 100000)
            {
                fs.Seek(pos, SeekOrigin.Begin);
                if (fs.Read(ch, 0, 8) < 8) break;
                long chunkLen = BinaryPrimitives.ReadUInt32BigEndian(ch.AsSpan(0, 4));
                bool isIend = ch[4] == 'I' && ch[5] == 'E' && ch[6] == 'N' && ch[7] == 'D';
                long nextPos = pos + 12 + chunkLen;
                if (nextPos > fileLen || nextPos < pos) break;
                pos = nextPos;
                chunks++;
                if (isIend) return pos < fileLen ? pos : null;
            }
            return null;
        }

        // RIFF (WebP / AVI / WAV)
        if (header[0] == 'R' && header[1] == 'I' && header[2] == 'F' && header[3] == 'F')
        {
            long riffSize = BinaryPrimitives.ReadUInt32LittleEndian(header.AsSpan(4, 4));
            long endPos = 8 + riffSize;
            if ((endPos & 1) == 1 && endPos < fileLen) endPos++;
            return (endPos >= 12 && endPos < fileLen) ? endPos : null;
        }

        // BMP
        if (header[0] == 'B' && header[1] == 'M')
        {
            long bmpSize = BinaryPrimitives.ReadUInt32LittleEndian(header.AsSpan(2, 4));
            return (bmpSize >= 54 && bmpSize < fileLen) ? bmpSize : null;
        }

        return null;
    }

    private static long? FindZipOffsetViaEocd(FileStream fs, long fileLen)
    {
        if (fileLen < 22) return null;
        int tailLen = (int)Math.Min(fileLen, 65557);
        long tailStart = fileLen - tailLen;
        byte[] tail = new byte[tailLen];
        fs.Seek(tailStart, SeekOrigin.Begin);
        int filled = fs.Read(tail, 0, tailLen);
        if (filled < 22) return null;

        for (int i = filled - 22; i >= 0; i--)
        {
            if (tail[i] == 0x50 && tail[i + 1] == 0x4B && tail[i + 2] == 0x05 && tail[i + 3] == 0x06)
            {
                int commentLen = BinaryPrimitives.ReadUInt16LittleEndian(tail.AsSpan(i + 20, 2));
                if (i + 22 + commentLen != filled) continue;
                uint cdSize = BinaryPrimitives.ReadUInt32LittleEndian(tail.AsSpan(i + 12, 4));
                uint cdDeclaredOffset = BinaryPrimitives.ReadUInt32LittleEndian(tail.AsSpan(i + 16, 4));
                long eocdPos = tailStart + i;
                if (cdSize != 0xFFFFFFFFu && cdDeclaredOffset != 0xFFFFFFFFu)
                {
                    long actualCdPos = eocdPos - cdSize;
                    if (actualCdPos < 0) continue;
                    if (cdSize == 0) return actualCdPos;
                    byte[] cdSig = new byte[4];
                    fs.Seek(actualCdPos, SeekOrigin.Begin);
                    if (fs.Read(cdSig, 0, 4) == 4 && cdSig[0] == 0x50 && cdSig[1] == 0x4B && cdSig[2] == 0x01 && cdSig[3] == 0x02)
                    {
                        long basePos = actualCdPos - cdDeclaredOffset;
                        if (basePos >= 0 && basePos < actualCdPos)
                        {
                            byte[] lfh = new byte[30];
                            fs.Seek(basePos, SeekOrigin.Begin);
                            int r = fs.Read(lfh, 0, 30);
                            if (r >= 30 && IsValidZipLocalHeader(lfh, 0)) return basePos;
                        }
                    }
                }
            }
        }
        return null;
    }

    private static (long Offset, string Format)? ScanRangeForStrictArchive(
        FileStream fs, long startPos, long endPos, long fileLen, bool includeZip)
    {
        if (startPos >= endPos || startPos < 0) return null;
        const int chunkSize = 256 * 1024;
        const int overlap = 64;
        byte[] buf = new byte[chunkSize];
        long pos = startPos;
        (long Offset, string Format)? zipFallback = null;

        while (pos < endPos)
        {
            fs.Seek(pos, SeekOrigin.Begin);
            int toRead = (int)Math.Min(chunkSize, endPos - pos);
            int got = fs.Read(buf, 0, toRead);
            if (got < 14) break;
            var span = buf.AsSpan(0, got);
            int last = got - 6;
            for (int i = 0; i < last; i++)
            {
                byte b0 = span[i];
                if (b0 == 0x52)
                {
                    if (IsValidRar5At(span, i) || IsValidRar4At(span, i)) return (pos + i, "rar");
                }
                else if (b0 == 0x37)
                {
                    if (IsValid7zAt(span, i, pos + i, fileLen)) return (pos + i, "7z");
                }
                else if (includeZip && zipFallback == null && b0 == 0x50 && IsValidZipLocalHeader(span, i))
                {
                    zipFallback = (pos + i, "zip");
                }
            }
            if (pos + got >= endPos) break;
            int step = got - overlap;
            if (step <= 0) break;
            pos += step;
        }
        return zipFallback;
    }

    private static bool IsValidRar5At(ReadOnlySpan<byte> buf, int i)
    {
        if (i + 14 > buf.Length) return false;
        if (!buf.Slice(i, 8).SequenceEqual(SigRar5)) return false;
        int cur = i + 12;
        long hSize = 0;
        int shift = 0;
        while (cur < buf.Length && shift < 28)
        {
            byte b = buf[cur++];
            hSize |= (long)(b & 0x7F) << shift;
            if ((b & 0x80) == 0) break;
            shift += 7;
        }
        if (hSize is < 2 or > 2_097_152 || cur >= buf.Length) return false;
        int hType = buf[cur] & 0x7F;
        return hType is >= 1 and <= 5;
    }

    private static bool IsValidRar4At(ReadOnlySpan<byte> buf, int i)
    {
        if (i + 14 > buf.Length) return false;
        if (!buf.Slice(i, 7).SequenceEqual(SigRar4)) return false;
        return buf[i + 9] == 0x73 && BinaryPrimitives.ReadUInt16LittleEndian(buf.Slice(i + 12, 2)) >= 13;
    }

    private static bool IsValid7zAt(ReadOnlySpan<byte> buf, int i, long absOffset, long fileLen)
    {
        if (i + 32 > buf.Length) return false;
        if (!buf.Slice(i, 6).SequenceEqual(Sig7z) || buf[i + 6] != 0x00) return false;
        uint expectedCrc = BinaryPrimitives.ReadUInt32LittleEndian(buf.Slice(i + 8, 4));
        if (SplitArchiveBinaryInspector.ComputeCrc32(buf.Slice(i + 12, 20)) != expectedCrc) return false;
        long nextOff = BinaryPrimitives.ReadInt64LittleEndian(buf.Slice(i + 12, 8));
        long nextSz = BinaryPrimitives.ReadInt64LittleEndian(buf.Slice(i + 20, 8));
        if (nextOff < 0 || nextSz < 0) return false;
        return absOffset + 32 + nextOff <= fileLen;
    }

    private static bool StartsWith(ReadOnlySpan<byte> span, byte[] sig) =>
        span.Length >= sig.Length && span[..sig.Length].SequenceEqual(sig);

    private static bool AsciiAt(byte[] buf, int totalRead, int offset, string expected)
    {
        if (offset < 0 || offset + expected.Length > totalRead) return false;
        for (int i = 0; i < expected.Length; i++)
            if (buf[offset + i] != (byte)expected[i]) return false;
        return true;
    }
}
