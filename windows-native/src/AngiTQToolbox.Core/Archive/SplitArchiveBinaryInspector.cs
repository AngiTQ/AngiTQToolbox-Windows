using System.Buffers.Binary;
using System.Text.RegularExpressions;

namespace AngiTQToolbox.Core.Archive;

public enum BinaryArchiveFormat
{
    Unknown,
    SevenZ,
    Zip,
    Rar4,
    Rar5
}

public enum BinarySplitVerdict
{
    Inconclusive,
    StandaloneComplete,
    TrueMultiVolume,
    ContinuationSlice
}

public enum SplitStorageMode
{
    Unknown,
    SingleStandalone,
    NativeRarMultiVolume,
    PkwareZipMultiDisk,
    RawByteSlice
}

public sealed record BinarySplitInspection(
    string FilePath,
    BinaryArchiveFormat Format,
    BinarySplitVerdict Verdict,
    bool IsHeaderEncrypted = false,
    long? ExpectedTotalSize = null,
    long? SevenZNextHeaderOffset = null,
    long? SevenZNextHeaderSize = null,
    uint? SevenZNextHeaderCrc = null,
    int? RarVolumeNumber1Based = null,
    bool? RarHasNextVolume = null,
    bool? RarNewNaming = null,
    bool IsNativeRarVolumeFlag = false,
    int? ZipDiskNumber = null,
    int? ZipCdStartDisk = null,
    int? ZipTotalDisks = null,
    long? ZipCdSize = null,
    long? ZipCdOffset = null,
    long? ZipEocdSectionStart = null,
    bool ZipHasSpanningSignature = false,
    bool ZipHasValidEocd = false,
    string? Summary = null);

public sealed record SmartCorrectionItem(
    string FilePath,
    string CurrentName,
    string? SuggestedName,
    bool NeedsFix,
    string CategoryBadge,
    string Reason,
    BinaryArchiveFormat BinaryFormat = BinaryArchiveFormat.Unknown,
    BinarySplitVerdict BinaryVerdict = BinarySplitVerdict.Inconclusive,
    string? DetectedMagicExt = null);

public sealed record ResolvedBinarySplitGroup(
    BinaryArchiveFormat Format,
    SplitStorageMode StorageMode,
    string BaseStem,
    IReadOnlyList<string> OrderedParts,
    bool IsFalseSplitStandalone,
    string? Summary);

/// <summary>
/// Binary-level true/false split-volume detector, topology reconstructor, and two-phase staged suffix corrector.
/// 100% synced with Android SplitArchiveBinaryInspector.kt + SplitArchiveBinaryCorrector.kt + SplitArchiveTopologyReconstructor.kt.
/// </summary>
public static class SplitArchiveBinaryInspector
{
    private const long Max7zHeaderCrcVerifyBytes = 4L * 1024 * 1024;
    private const int MaxRarBlocksToWalk = 25_000;
    private const long MaxZipEocdScanBytes = 65_557;

    private static readonly uint[] Crc32Table = BuildCrc32Table();

    private static readonly HashSet<string> ProtectedZipSubContainers = new(StringComparer.OrdinalIgnoreCase)
    {
        "apk", "apks", "xapk", "apkm", "jar", "war", "ear",
        "docx", "docm", "dotx", "xlsx", "xlsm", "xltx", "pptx", "pptm", "potx", "ppsx",
        "odt", "ods", "odp", "epub", "cbz", "xpi", "vsix", "ipa"
    };

    private static uint[] BuildCrc32Table()
    {
        uint[] table = new uint[256];
        for (uint i = 0; i < 256; i++)
        {
            uint c = i;
            for (int k = 0; k < 8; k++)
                c = (c & 1) != 0 ? 0xEDB88320u ^ (c >> 1) : c >> 1;
            table[i] = c;
        }
        return table;
    }

    public static uint ComputeCrc32(ReadOnlySpan<byte> data)
    {
        uint crc = 0xFFFFFFFFu;
        for (int i = 0; i < data.Length; i++)
            crc = Crc32Table[(crc ^ data[i]) & 0xFF] ^ (crc >> 8);
        return crc ^ 0xFFFFFFFFu;
    }

    public static bool VerifyCrc32Range(FileStream fs, long offset, long length, uint expectedCrc)
    {
        if (offset < 0 || length < 0 || offset + length > fs.Length) return false;
        fs.Seek(offset, SeekOrigin.Begin);
        byte[] buf = new byte[(int)Math.Min(65536, Math.Max(1, length))];
        uint crc = 0xFFFFFFFFu;
        long rem = length;
        while (rem > 0)
        {
            int got = fs.Read(buf, 0, (int)Math.Min(buf.Length, rem));
            if (got <= 0) return false;
            for (int i = 0; i < got; i++)
                crc = Crc32Table[(crc ^ buf[i]) & 0xFF] ^ (crc >> 8);
            rem -= got;
        }
        return (crc ^ 0xFFFFFFFFu) == expectedCrc;
    }

    public static bool IsProtectedZipSubContainer(string fileName)
    {
        string lower = fileName.ToLowerInvariant();
        string ext = Path.GetExtension(lower).TrimStart('.');
        if (ProtectedZipSubContainers.Contains(ext)) return true;
        string[] segs = lower.Split('.');
        if (segs.Length >= 3)
        {
            string prev = segs[^2];
            string cleaned = new string(prev.Where(c => (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')).ToArray());
            if (ProtectedZipSubContainers.Contains(prev) || ProtectedZipSubContainers.Contains(cleaned))
                return true;
        }
        return false;
    }

    public static string DisplayLabel(BinaryArchiveFormat fmt) => fmt switch
    {
        BinaryArchiveFormat.SevenZ => "7Z",
        BinaryArchiveFormat.Zip => "ZIP",
        BinaryArchiveFormat.Rar4 => "RAR4",
        BinaryArchiveFormat.Rar5 => "RAR5",
        _ => "未知"
    };

    public static string? CanonicalStandaloneExt(BinaryArchiveFormat fmt) => fmt switch
    {
        BinaryArchiveFormat.SevenZ => "7z",
        BinaryArchiveFormat.Zip => "zip",
        BinaryArchiveFormat.Rar4 or BinaryArchiveFormat.Rar5 => "rar",
        _ => null
    };

    // ===================== SINGLE-FILE BINARY INSPECTION =====================

    public static BinarySplitInspection InspectSingleFile(string filePath)
    {
        if (!File.Exists(filePath))
            return new BinarySplitInspection(filePath, BinaryArchiveFormat.Unknown, BinarySplitVerdict.Inconclusive);

        string name = Path.GetFileName(filePath);
        long fileLen;
        try { fileLen = new FileInfo(filePath).Length; }
        catch { return new BinarySplitInspection(filePath, BinaryArchiveFormat.Unknown, BinarySplitVerdict.Inconclusive); }

        if (fileLen < 12)
        {
            bool looksSplit = SplitArchiveNameUtils.IsSplitArchiveFileName(name);
            return new BinarySplitInspection(filePath, BinaryArchiveFormat.Unknown,
                looksSplit ? BinarySplitVerdict.ContinuationSlice : BinarySplitVerdict.Inconclusive);
        }

        try
        {
            using var fs = new FileStream(filePath, FileMode.Open, FileAccess.Read, FileShare.ReadWrite);
            int headLen = (int)Math.Min(fileLen, 64);
            byte[] head = new byte[headLen];
            int r = fs.Read(head, 0, headLen);
            if (r < headLen) headLen = r;

            // 1. 7Z
            if (headLen >= 32 && head[0] == 0x37 && head[1] == 0x7A && head[2] == 0xBC &&
                head[3] == 0xAF && head[4] == 0x27 && head[5] == 0x1C)
            {
                return Inspect7z(filePath, name, fs, head, fileLen);
            }

            // 2. RAR5
            if (headLen >= 8 && head[0] == 0x52 && head[1] == 0x61 && head[2] == 0x72 &&
                head[3] == 0x21 && head[4] == 0x1A && head[5] == 0x07 && head[6] == 0x01 && head[7] == 0x00)
            {
                return InspectRar5(filePath, name, fs, fileLen);
            }

            // 3. RAR4
            if (headLen >= 7 && head[0] == 0x52 && head[1] == 0x61 && head[2] == 0x72 &&
                head[3] == 0x21 && head[4] == 0x1A && head[5] == 0x07 && head[6] == 0x00)
            {
                return InspectRar4(filePath, name, fs, fileLen);
            }

            // 4. ZIP / ZIP64
            var zipRes = InspectZip(filePath, name, fs, head, headLen, fileLen);
            if (zipRes != null) return zipRes;

            bool isSplitByName = SplitArchiveNameUtils.IsSplitArchiveFileName(name) ||
                                 SplitArchiveNameUtils.ParseBareNumericDisguisedName(name) != null;
            return new BinarySplitInspection(filePath, BinaryArchiveFormat.Unknown,
                isSplitByName ? BinarySplitVerdict.ContinuationSlice : BinarySplitVerdict.Inconclusive);
        }
        catch
        {
            return new BinarySplitInspection(filePath, BinaryArchiveFormat.Unknown, BinarySplitVerdict.Inconclusive);
        }
    }

    private static BinarySplitInspection Inspect7z(string path, string name, FileStream fs, byte[] head, long fileLen)
    {
        uint expectedStartCrc = BinaryPrimitives.ReadUInt32LittleEndian(head.AsSpan(8, 4));
        if (ComputeCrc32(head.AsSpan(12, 20)) != expectedStartCrc)
            return new BinarySplitInspection(path, BinaryArchiveFormat.SevenZ, BinarySplitVerdict.Inconclusive);

        long nextOff = BinaryPrimitives.ReadInt64LittleEndian(head.AsSpan(12, 8));
        long nextSize = BinaryPrimitives.ReadInt64LittleEndian(head.AsSpan(20, 8));
        uint nextCrc = BinaryPrimitives.ReadUInt32LittleEndian(head.AsSpan(28, 4));
        if (nextOff < 0 || nextSize < 0 || nextOff > long.MaxValue - 32 - nextSize)
            return new BinarySplitInspection(path, BinaryArchiveFormat.SevenZ, BinarySplitVerdict.Inconclusive);

        long expectedTotal = 32 + nextOff + nextSize;
        bool looksSplit = SplitArchiveNameUtils.IsSplitArchiveFileName(name) ||
                          SplitArchiveNameUtils.ParseBareNumericDisguisedName(name) != null;

        if (fileLen < expectedTotal)
        {
            string? summary = !looksSplit
                ? $"二进制校验发现该 7Z 归档体不完整（头声明总大小 {expectedTotal:N0} B，当前 {fileLen:N0} B），实为真分卷首卷"
                : "二进制校验确认为 7Z 真分卷首卷";
            return new BinarySplitInspection(path, BinaryArchiveFormat.SevenZ, BinarySplitVerdict.TrueMultiVolume,
                ExpectedTotalSize: expectedTotal, SevenZNextHeaderOffset: nextOff, SevenZNextHeaderSize: nextSize,
                SevenZNextHeaderCrc: nextCrc, Summary: summary);
        }

        bool headerOk = nextSize == 0
            ? nextCrc == 0
            : nextSize > Max7zHeaderCrcVerifyBytes || VerifyCrc32Range(fs, 32 + nextOff, nextSize, nextCrc);

        if (headerOk)
        {
            string? summary = looksSplit
                ? "二进制校验确认为完整独立 7Z 归档（伪分卷），已自动识别为独立归档"
                : null;
            return new BinarySplitInspection(path, BinaryArchiveFormat.SevenZ, BinarySplitVerdict.StandaloneComplete,
                ExpectedTotalSize: expectedTotal, SevenZNextHeaderOffset: nextOff, SevenZNextHeaderSize: nextSize,
                SevenZNextHeaderCrc: nextCrc, Summary: summary);
        }

        return new BinarySplitInspection(path, BinaryArchiveFormat.SevenZ, BinarySplitVerdict.Inconclusive,
            ExpectedTotalSize: expectedTotal, SevenZNextHeaderOffset: nextOff, SevenZNextHeaderSize: nextSize,
            SevenZNextHeaderCrc: nextCrc);
    }

    private static BinarySplitInspection InspectRar5(string path, string name, FileStream fs, long fileLen)
    {
        if (fileLen < 14) return new BinarySplitInspection(path, BinaryArchiveFormat.Rar5, BinarySplitVerdict.Inconclusive);
        fs.Seek(8, SeekOrigin.Begin);
        if (!TryReadU32(fs, out uint firstCrc))
            return new BinarySplitInspection(path, BinaryArchiveFormat.Rar5, BinarySplitVerdict.Inconclusive);
        long sizeStart = fs.Position;
        if (!TryReadVint(fs, out ulong hSize))
            return new BinarySplitInspection(path, BinaryArchiveFormat.Rar5, BinarySplitVerdict.Inconclusive);
        long bodyStart = fs.Position;
        long headerEnd = bodyStart + (long)hSize;
        if (hSize < 2 || headerEnd > fileLen)
            return new BinarySplitInspection(path, BinaryArchiveFormat.Rar5, BinarySplitVerdict.Inconclusive);

        long crcLen = headerEnd - sizeStart;
        if (crcLen <= 256 * 1024 && !VerifyCrc32Range(fs, sizeStart, crcLen, firstCrc))
            return new BinarySplitInspection(path, BinaryArchiveFormat.Rar5, BinarySplitVerdict.Inconclusive);

        fs.Seek(bodyStart, SeekOrigin.Begin);
        if (!TryReadVint(fs, out ulong hType))
            return new BinarySplitInspection(path, BinaryArchiveFormat.Rar5, BinarySplitVerdict.Inconclusive);
        if (hType == 4)
            return new BinarySplitInspection(path, BinaryArchiveFormat.Rar5, BinarySplitVerdict.Inconclusive,
                IsHeaderEncrypted: true, RarNewNaming: true);
        if (hType != 1)
            return new BinarySplitInspection(path, BinaryArchiveFormat.Rar5, BinarySplitVerdict.Inconclusive);

        if (!TryReadVint(fs, out ulong hFlags))
            return new BinarySplitInspection(path, BinaryArchiveFormat.Rar5, BinarySplitVerdict.Inconclusive);
        if ((hFlags & 0x0001) != 0 && !TryReadVint(fs, out _))
            return new BinarySplitInspection(path, BinaryArchiveFormat.Rar5, BinarySplitVerdict.Inconclusive);
        if (!TryReadVint(fs, out ulong arcFlags))
            return new BinarySplitInspection(path, BinaryArchiveFormat.Rar5, BinarySplitVerdict.Inconclusive);

        bool isMulti = (arcFlags & 0x0001) != 0;
        bool hasVolNum = (arcFlags & 0x0002) != 0;
        int volNum1Based = 1;
        if (hasVolNum)
        {
            if (!TryReadVint(fs, out ulong rawVol))
                return new BinarySplitInspection(path, BinaryArchiveFormat.Rar5, BinarySplitVerdict.Inconclusive);
            volNum1Based = (int)Math.Min(int.MaxValue, rawVol + 1);
        }

        bool looksSplit = SplitArchiveNameUtils.IsSplitArchiveFileName(name) ||
                          SplitArchiveNameUtils.ParseBareNumericDisguisedName(name) != null;

        if (isMulti)
        {
            bool? hasNext = ReadRar5EndArcNextVolume(fs, headerEnd, fileLen);
            return new BinarySplitInspection(path, BinaryArchiveFormat.Rar5, BinarySplitVerdict.TrueMultiVolume,
                RarVolumeNumber1Based: volNum1Based, RarHasNextVolume: hasNext, RarNewNaming: true,
                IsNativeRarVolumeFlag: true,
                Summary: $"二进制校验确认为原生 RAR5 多卷归档（第 {volNum1Based} 卷）");
        }

        var walk = WalkRar5Completeness(fs, headerEnd, fileLen);
        return walk switch
        {
            RarWalkState.Complete => new BinarySplitInspection(path, BinaryArchiveFormat.Rar5, BinarySplitVerdict.StandaloneComplete,
                RarHasNextVolume: false, RarNewNaming: true,
                Summary: looksSplit ? "二进制校验确认为完整独立 RAR5 归档（伪分卷），已自动识别为独立归档" : null),
            RarWalkState.Truncated => new BinarySplitInspection(path, BinaryArchiveFormat.Rar5, BinarySplitVerdict.TrueMultiVolume,
                IsNativeRarVolumeFlag: false,
                Summary: "二进制校验发现该 RAR5 归档块链截断，实为字节切分真分卷首卷"),
            _ => new BinarySplitInspection(path, BinaryArchiveFormat.Rar5, BinarySplitVerdict.Inconclusive, RarNewNaming: true)
        };
    }

    private static BinarySplitInspection InspectRar4(string path, string name, FileStream fs, long fileLen)
    {
        if (fileLen < 20) return new BinarySplitInspection(path, BinaryArchiveFormat.Rar4, BinarySplitVerdict.Inconclusive);
        fs.Seek(7, SeekOrigin.Begin);
        byte[] mh = new byte[7];
        if (fs.Read(mh, 0, 7) < 7) return new BinarySplitInspection(path, BinaryArchiveFormat.Rar4, BinarySplitVerdict.Inconclusive);
        byte hType = mh[2];
        ushort hFlags = BinaryPrimitives.ReadUInt16LittleEndian(mh.AsSpan(3, 2));
        ushort hSize = BinaryPrimitives.ReadUInt16LittleEndian(mh.AsSpan(5, 2));
        if (hType != 0x73 || hSize < 13 || 7L + hSize > fileLen)
            return new BinarySplitInspection(path, BinaryArchiveFormat.Rar4, BinarySplitVerdict.Inconclusive);

        bool isMulti = (hFlags & 0x0001) != 0;
        bool isNewNaming = (hFlags & 0x0010) != 0;
        bool isEnc = (hFlags & 0x0080) != 0;
        bool isFirst = (hFlags & 0x0100) != 0;
        bool looksSplit = SplitArchiveNameUtils.IsSplitArchiveFileName(name) ||
                          SplitArchiveNameUtils.ParseBareNumericDisguisedName(name) != null;

        if (isMulti)
        {
            var endInfo = isEnc ? null : ReadRar4EndArcInfo(fs, 7L + hSize, fileLen);
            int? volNum = isFirst ? 1 : endInfo?.VolNum1Based;
            return new BinarySplitInspection(path, BinaryArchiveFormat.Rar4, BinarySplitVerdict.TrueMultiVolume,
                IsHeaderEncrypted: isEnc, RarVolumeNumber1Based: volNum, RarHasNextVolume: endInfo?.HasNext,
                RarNewNaming: isNewNaming, IsNativeRarVolumeFlag: true,
                Summary: volNum != null ? $"二进制校验确认为原生 RAR4 多卷归档（第 {volNum} 卷）" : "二进制校验确认为原生 RAR4 多卷归档");
        }

        if (isEnc)
        {
            bool isByteSlice = SplitArchiveNameUtils.IsByteSliceSplitPart(name);
            if (!isByteSlice && looksSplit)
            {
                return new BinarySplitInspection(path, BinaryArchiveFormat.Rar4, BinarySplitVerdict.StandaloneComplete,
                    IsHeaderEncrypted: true, RarHasNextVolume: false, RarNewNaming: isNewNaming,
                    Summary: "二进制校验确认为完整独立 RAR4 归档（伪分卷）");
            }
            return new BinarySplitInspection(path, BinaryArchiveFormat.Rar4, BinarySplitVerdict.Inconclusive,
                IsHeaderEncrypted: true, RarNewNaming: isNewNaming);
        }

        var walk = WalkRar4Completeness(fs, 7L + hSize, fileLen);
        return walk switch
        {
            RarWalkState.Complete => new BinarySplitInspection(path, BinaryArchiveFormat.Rar4, BinarySplitVerdict.StandaloneComplete,
                RarHasNextVolume: false, RarNewNaming: isNewNaming,
                Summary: looksSplit ? "二进制校验确认为完整独立 RAR4 归档（伪分卷），已自动识别为独立归档" : null),
            RarWalkState.Truncated => new BinarySplitInspection(path, BinaryArchiveFormat.Rar4, BinarySplitVerdict.TrueMultiVolume,
                IsNativeRarVolumeFlag: false,
                Summary: "二进制校验发现该 RAR4 归档块链截断，实为字节切分真分卷首卷"),
            _ => new BinarySplitInspection(path, BinaryArchiveFormat.Rar4, BinarySplitVerdict.Inconclusive, RarNewNaming: isNewNaming)
        };
    }

    private sealed record ZipEocdInfo(int DiskNumber, int CdStartDisk, int TotalDisks, long CdSize, long CdOffset, long EocdSectionStart);

    private static BinarySplitInspection? InspectZip(string path, string name, FileStream fs, byte[] head, int headLen, long fileLen)
    {
        bool startsLfh = headLen >= 30 && FileDetector.IsValidZipLocalHeader(head.AsSpan(0, headLen), 0);
        bool startsEmpty = headLen >= 22 && head[0] == 0x50 && head[1] == 0x4B && head[2] == 0x05 && head[3] == 0x06;
        bool startsSpan = headLen >= 4 && head[0] == 0x50 && head[1] == 0x4B && head[2] == 0x07 && head[3] == 0x08;
        bool startsSingleSpan = headLen >= 4 && head[0] == 0x50 && head[1] == 0x4B && head[2] == 0x30 && head[3] == 0x30;

        var eocd = ParseZipEocd(fs, fileLen);
        bool looksSplit = SplitArchiveNameUtils.IsSplitArchiveFileName(name) ||
                          SplitArchiveNameUtils.ParseBareNumericDisguisedName(name) != null;

        if (eocd != null)
        {
            bool isMultiDisk = eocd.DiskNumber > 0 || eocd.CdStartDisk > 0 || eocd.TotalDisks > 1;
            if (isMultiDisk)
            {
                return new BinarySplitInspection(path, BinaryArchiveFormat.Zip, BinarySplitVerdict.TrueMultiVolume,
                    ZipDiskNumber: eocd.DiskNumber, ZipCdStartDisk: eocd.CdStartDisk, ZipTotalDisks: eocd.TotalDisks,
                    ZipCdSize: eocd.CdSize, ZipCdOffset: eocd.CdOffset, ZipEocdSectionStart: eocd.EocdSectionStart,
                    ZipHasSpanningSignature: startsSpan, ZipHasValidEocd: true,
                    Summary: $"二进制校验确认为 PKWare 跨盘 ZIP 分卷末卷（共 {eocd.TotalDisks} 卷）");
            }

            bool cdValidInFile = eocd.CdSize == 0 ||
                (eocd.CdOffset >= 0 && eocd.CdOffset + eocd.CdSize <= fileLen && HasFourByteSigAt(fs, eocd.CdOffset, 0x50, 0x4B, 0x01, 0x02));
            bool spanningMerged = startsSpan && cdValidInFile && eocd.CdSize > 0 && eocd.CdOffset + eocd.CdSize == eocd.EocdSectionStart;

            if (cdValidInFile && (!startsSpan || spanningMerged))
            {
                return new BinarySplitInspection(path, BinaryArchiveFormat.Zip, BinarySplitVerdict.StandaloneComplete,
                    ZipDiskNumber: 0, ZipCdStartDisk: 0, ZipTotalDisks: 1,
                    ZipCdSize: eocd.CdSize, ZipCdOffset: eocd.CdOffset, ZipEocdSectionStart: eocd.EocdSectionStart,
                    ZipHasSpanningSignature: startsSpan, ZipHasValidEocd: true,
                    Summary: looksSplit ? "二进制校验确认为完整独立 ZIP 归档（伪分卷），已自动识别为独立归档" : null);
            }

            if (!cdValidInFile && eocd.CdOffset >= 0 && eocd.CdSize > 0 && eocd.CdOffset + eocd.CdSize > fileLen)
            {
                return new BinarySplitInspection(path, BinaryArchiveFormat.Zip, BinarySplitVerdict.TrueMultiVolume,
                    ZipDiskNumber: 0, ZipCdStartDisk: 0, ZipTotalDisks: 1,
                    ZipCdSize: eocd.CdSize, ZipCdOffset: eocd.CdOffset, ZipEocdSectionStart: eocd.EocdSectionStart,
                    ZipHasSpanningSignature: startsSpan, ZipHasValidEocd: true,
                    Summary: "二进制校验确认为字节切分 ZIP 分卷末卷");
            }
        }

        if (startsSpan)
        {
            return new BinarySplitInspection(path, BinaryArchiveFormat.Zip, BinarySplitVerdict.TrueMultiVolume,
                ZipHasSpanningSignature: true, ZipHasValidEocd: false,
                Summary: "二进制校验检测到 PKWare 跨盘 ZIP 首卷标记 (PK0708)");
        }

        if (startsLfh || startsSingleSpan)
        {
            return new BinarySplitInspection(path, BinaryArchiveFormat.Zip, BinarySplitVerdict.TrueMultiVolume,
                ZipHasSpanningSignature: false, ZipHasValidEocd: false,
                Summary: "二进制校验发现该 ZIP 缺少尾部中央目录，实为真分卷首卷");
        }

        if (startsEmpty)
        {
            return new BinarySplitInspection(path, BinaryArchiveFormat.Zip, BinarySplitVerdict.StandaloneComplete,
                ZipHasValidEocd: true,
                Summary: looksSplit ? "二进制校验确认为完整独立空 ZIP 归档（伪分卷）" : null);
        }

        return null;
    }

    private static ZipEocdInfo? ParseZipEocd(FileStream fs, long fileLen)
    {
        if (fileLen < 22) return null;
        int scanLen = (int)Math.Min(fileLen, MaxZipEocdScanBytes);
        long start = fileLen - scanLen;
        byte[] buf = new byte[scanLen];
        fs.Seek(start, SeekOrigin.Begin);
        int got = fs.Read(buf, 0, scanLen);
        if (got < 22) return null;

        for (int i = got - 22; i >= 0; i--)
        {
            if (buf[i] == 0x50 && buf[i + 1] == 0x4B && buf[i + 2] == 0x05 && buf[i + 3] == 0x06)
            {
                int commentLen = BinaryPrimitives.ReadUInt16LittleEndian(buf.AsSpan(i + 20, 2));
                if (i + 22 + commentLen != got) continue;

                long eocdOffset = start + i;
                int diskNum = BinaryPrimitives.ReadUInt16LittleEndian(buf.AsSpan(i + 4, 2));
                int cdStartDisk = BinaryPrimitives.ReadUInt16LittleEndian(buf.AsSpan(i + 6, 2));
                long cdSize = BinaryPrimitives.ReadUInt32LittleEndian(buf.AsSpan(i + 12, 4));
                long cdOffset = BinaryPrimitives.ReadUInt32LittleEndian(buf.AsSpan(i + 16, 4));
                int totalDisks = diskNum + 1;
                long sectionStart = eocdOffset;

                // ZIP64 EOCD Locator (20 bytes immediately preceding EOCD)
                if (eocdOffset >= 20)
                {
                    byte[] loc = new byte[20];
                    fs.Seek(eocdOffset - 20, SeekOrigin.Begin);
                    if (fs.Read(loc, 0, 20) == 20 &&
                        loc[0] == 0x50 && loc[1] == 0x4B && loc[2] == 0x06 && loc[3] == 0x07)
                    {
                        long z64Off = BinaryPrimitives.ReadInt64LittleEndian(loc.AsSpan(8, 8));
                        int z64TotalDisks = (int)BinaryPrimitives.ReadUInt32LittleEndian(loc.AsSpan(16, 4));
                        if (z64TotalDisks > 0) totalDisks = z64TotalDisks;
                        sectionStart = eocdOffset - 20;
                        if (z64Off >= 0 && z64Off + 56 <= eocdOffset - 20)
                        {
                            byte[] z64 = new byte[56];
                            fs.Seek(z64Off, SeekOrigin.Begin);
                            if (fs.Read(z64, 0, 56) == 56 &&
                                z64[0] == 0x50 && z64[1] == 0x4B && z64[2] == 0x06 && z64[3] == 0x06)
                            {
                                diskNum = (int)BinaryPrimitives.ReadUInt32LittleEndian(z64.AsSpan(16, 4));
                                cdStartDisk = (int)BinaryPrimitives.ReadUInt32LittleEndian(z64.AsSpan(20, 4));
                                cdSize = BinaryPrimitives.ReadInt64LittleEndian(z64.AsSpan(40, 8));
                                cdOffset = BinaryPrimitives.ReadInt64LittleEndian(z64.AsSpan(48, 8));
                                sectionStart = z64Off;
                            }
                        }
                    }
                }
                return new ZipEocdInfo(diskNum, cdStartDisk, totalDisks, cdSize, cdOffset, sectionStart);
            }
        }
        return null;
    }

    private enum RarWalkState { Complete, Truncated, Inconclusive }

    private static RarWalkState WalkRar5Completeness(FileStream fs, long pos, long fileLen)
    {
        int walked = 0;
        while (pos < fileLen && walked < MaxRarBlocksToWalk)
        {
            if (pos + 6 > fileLen) return RarWalkState.Truncated;
            fs.Seek(pos + 4, SeekOrigin.Begin);
            if (!TryReadVint(fs, out ulong hSize)) return RarWalkState.Truncated;
            long bodyStart = fs.Position;
            long next = bodyStart + (long)hSize;
            if (hSize < 2 || next > fileLen) return RarWalkState.Truncated;
            if (!TryReadVint(fs, out ulong hType)) return RarWalkState.Inconclusive;
            if (!TryReadVint(fs, out ulong hFlags)) return RarWalkState.Inconclusive;
            if ((hFlags & 0x0001) != 0 && !TryReadVint(fs, out _)) return RarWalkState.Inconclusive;
            ulong dataSize = 0;
            if ((hFlags & 0x0002) != 0 && !TryReadVint(fs, out dataSize)) return RarWalkState.Inconclusive;
            if (hType == 5) return RarWalkState.Complete; // ENDARC
            if (dataSize > (ulong)(fileLen - next)) return RarWalkState.Truncated;
            pos = next + (long)dataSize;
            walked++;
        }
        return pos >= fileLen ? RarWalkState.Complete : RarWalkState.Inconclusive;
    }

    private static bool? ReadRar5EndArcNextVolume(FileStream fs, long pos, long fileLen)
    {
        int walked = 0;
        while (pos + 6 <= fileLen && walked < MaxRarBlocksToWalk)
        {
            fs.Seek(pos + 4, SeekOrigin.Begin);
            if (!TryReadVint(fs, out ulong hSize)) return null;
            long bodyStart = fs.Position;
            long next = bodyStart + (long)hSize;
            if (hSize < 2 || next > fileLen) return null;
            if (!TryReadVint(fs, out ulong hType)) return null;
            if (!TryReadVint(fs, out ulong hFlags)) return null;
            if ((hFlags & 0x0001) != 0 && !TryReadVint(fs, out _)) return null;
            ulong dataSize = 0;
            if ((hFlags & 0x0002) != 0 && !TryReadVint(fs, out dataSize)) return null;
            if (hType == 5)
            {
                if (TryReadVint(fs, out ulong endFlags))
                    return (endFlags & 0x0001) != 0; // EHFL_NEXTVOLUME
                return null;
            }
            if (dataSize > (ulong)(fileLen - next)) return null;
            pos = next + (long)dataSize;
            walked++;
        }
        return null;
    }

    private static RarWalkState WalkRar4Completeness(FileStream fs, long pos, long fileLen)
    {
        byte[] hdr = new byte[11];
        int walked = 0;
        while (pos < fileLen && walked < MaxRarBlocksToWalk)
        {
            if (pos + 7 > fileLen) return RarWalkState.Truncated;
            fs.Seek(pos, SeekOrigin.Begin);
            if (fs.Read(hdr, 0, 7) < 7) return RarWalkState.Truncated;
            byte hType = hdr[2];
            ushort hFlags = BinaryPrimitives.ReadUInt16LittleEndian(hdr.AsSpan(3, 2));
            ushort hSize = BinaryPrimitives.ReadUInt16LittleEndian(hdr.AsSpan(5, 2));
            if (hSize < 7 || pos + hSize > fileLen) return RarWalkState.Truncated;
            if (hType == 0x7B) return RarWalkState.Complete; // HEAD_ENDARC
            long addSize = 0;
            if ((hFlags & 0x8000) != 0 || hType == 0x74 || hType == 0x7A)
            {
                if (pos + 11 > fileLen) return RarWalkState.Truncated;
                if (fs.Read(hdr, 7, 4) < 4) return RarWalkState.Truncated;
                addSize = BinaryPrimitives.ReadUInt32LittleEndian(hdr.AsSpan(7, 4));
            }
            long next = pos + hSize + addSize;
            if (next > fileLen) return RarWalkState.Truncated;
            pos = next;
            walked++;
        }
        return pos >= fileLen ? RarWalkState.Complete : RarWalkState.Inconclusive;
    }

    private static (bool HasNext, int? VolNum1Based)? ReadRar4EndArcInfo(FileStream fs, long pos, long fileLen)
    {
        byte[] hdr = new byte[16];
        int walked = 0;
        while (pos + 7 <= fileLen && walked < MaxRarBlocksToWalk)
        {
            fs.Seek(pos, SeekOrigin.Begin);
            if (fs.Read(hdr, 0, 7) < 7) return null;
            byte hType = hdr[2];
            ushort hFlags = BinaryPrimitives.ReadUInt16LittleEndian(hdr.AsSpan(3, 2));
            ushort hSize = BinaryPrimitives.ReadUInt16LittleEndian(hdr.AsSpan(5, 2));
            if (hSize < 7 || pos + hSize > fileLen) return null;
            if (hType == 0x7B)
            {
                bool hasNext = (hFlags & 0x0001) != 0;
                int? volNum = null;
                if ((hFlags & 0x0008) != 0) // EARC_VOLNUMBER
                {
                    int off = 7 + ((hFlags & 0x0002) != 0 ? 4 : 0);
                    if (pos + off + 2 <= fileLen)
                    {
                        fs.Seek(pos + off, SeekOrigin.Begin);
                        byte[] vb = new byte[2];
                        if (fs.Read(vb, 0, 2) == 2)
                            volNum = BinaryPrimitives.ReadUInt16LittleEndian(vb) + 1;
                    }
                }
                return (hasNext, volNum);
            }
            long addSize = 0;
            if ((hFlags & 0x8000) != 0 || hType == 0x74 || hType == 0x7A)
            {
                if (pos + 11 > fileLen || fs.Read(hdr, 7, 4) < 4) return null;
                addSize = BinaryPrimitives.ReadUInt32LittleEndian(hdr.AsSpan(7, 4));
            }
            long next = pos + hSize + addSize;
            if (next > fileLen) return null;
            pos = next;
            walked++;
        }
        return null;
    }

    public static bool VerifyTail7zNextHeaderCrc(string filePath, long nextHeaderSize, uint expectedCrc)
    {
        try
        {
            if (nextHeaderSize <= 0 || nextHeaderSize > Max7zHeaderCrcVerifyBytes) return false;
            var fi = new FileInfo(filePath);
            if (!fi.Exists || fi.Length < nextHeaderSize) return false;
            using var fs = new FileStream(filePath, FileMode.Open, FileAccess.Read, FileShare.ReadWrite);
            return VerifyCrc32Range(fs, fi.Length - nextHeaderSize, nextHeaderSize, expectedCrc);
        }
        catch { return false; }
    }

    private static bool HasFourByteSigAt(FileStream fs, long offset, byte b0, byte b1, byte b2, byte b3)
    {
        if (offset < 0 || offset + 4 > fs.Length) return false;
        fs.Seek(offset, SeekOrigin.Begin);
        byte[] b = new byte[4];
        return fs.Read(b, 0, 4) == 4 && b[0] == b0 && b[1] == b1 && b[2] == b2 && b[3] == b3;
    }

    private static bool TryReadU32(FileStream fs, out uint val)
    {
        byte[] b = new byte[4];
        if (fs.Read(b, 0, 4) < 4) { val = 0; return false; }
        val = BinaryPrimitives.ReadUInt32LittleEndian(b);
        return true;
    }

    private static bool TryReadVint(FileStream fs, out ulong val)
    {
        val = 0;
        int shift = 0;
        while (shift < 64)
        {
            int next = fs.ReadByte();
            if (next < 0) return false;
            val |= (ulong)(next & 0x7F) << shift;
            if ((next & 0x80) == 0) return true;
            shift += 7;
        }
        return false;
    }

    // ===================== STEM & SEQUENCE HELPERS =====================

    public static string ExtractCleanArchiveStem(string fileName, bool stripArbitraryExt = false)
    {
        var bare = SplitArchiveNameUtils.ParseBareNumericDisguisedName(fileName);
        if (bare != null) return bare.Value.Stem;

        string stripped = StripArchiveAndSplitSuffixes(fileName);
        if (!string.Equals(stripped, fileName, StringComparison.Ordinal))
            return stripped.TrimEnd('.');

        if (stripArbitraryExt)
        {
            int dot = fileName.LastIndexOf('.');
            if (dot > 0 && dot < fileName.Length - 1)
            {
                string tail = fileName[(dot + 1)..];
                bool plausible = tail.Length is >= 1 and <= 10 &&
                                 tail.All(c => char.IsLetterOrDigit(c) || c == '_' || (c >= '\u4e00' && c <= '\u9fa5')) &&
                                 !Regex.IsMatch(tail, @"^v\d+$", RegexOptions.IgnoreCase);
                if (plausible)
                    return StripArchiveAndSplitSuffixes(fileName[..dot]).TrimEnd('.');
            }
        }
        return stripped.TrimEnd('.');
    }

    private static string StripArchiveAndSplitSuffixes(string fileName)
    {
        string s = SplitArchiveNameUtils.ToCanonicalDottedArchiveName(fileName);
        s = Regex.Replace(s, @"[._-]part\d+\.(rar5|rar|7zip|7z|zipx|zip|tar|gz)$", "", RegexOptions.IgnoreCase);
        s = Regex.Replace(s, @"\.(rar5|rar|7zip|7z|zipx|zip|tar|gz)\.\d{2,5}$", "", RegexOptions.IgnoreCase);
        s = Regex.Replace(s, @"\.[zrs]\d{2,3}$", "", RegexOptions.IgnoreCase);
        s = Regex.Replace(s, @"\.\d{3,5}$", "");
        s = Regex.Replace(s, @"\.(rar5|rar|7zip|7z|zipx|zip)$", "", RegexOptions.IgnoreCase);
        return s;
    }

    private static int? ExtractFlexibleSequenceClue(string fileName)
    {
        int std = SplitArchiveNameUtils.GetSplitSequenceNumber(fileName);
        if (std is > 0 and < int.MaxValue - 1) return std;

        string stemNoExt = Path.GetFileNameWithoutExtension(fileName);
        var m1 = Regex.Match(fileName, @"(?:^|[._\-\s()\[\]])(?:part|vol|volume|disk|disc|cd|p|v)[._\-\s]?0*(\d{1,5})(?:$|[._\-\s()\[\]])", RegexOptions.IgnoreCase);
        if (m1.Success && int.TryParse(m1.Groups[1].Value, out int n1) && n1 > 0) return n1;
        var m2 = Regex.Match(fileName, @"第\s*0*(\d{1,5})\s*[卷部分集]");
        if (m2.Success && int.TryParse(m2.Groups[1].Value, out int n2) && n2 > 0) return n2;
        var m3 = Regex.Match(stemNoExt, @"[({\[]\s*0*(\d{1,5})\s*[)}\]]$");
        if (m3.Success && int.TryParse(m3.Groups[1].Value, out int n3) && n3 > 0) return n3;
        var m4 = Regex.Match(stemNoExt, @"[._\-\s]0*(\d{1,5})$");
        if (m4.Success && int.TryParse(m4.Groups[1].Value, out int n4) && n4 > 0) return n4;
        return null;
    }

    // ===================== DIRECTORY TOPOLOGY & BATCH SMART CORRECTION =====================

    public static List<SmartCorrectionItem> PlanBatchCorrections(IEnumerable<string> selectedFiles)
    {
        var inputList = selectedFiles.Where(File.Exists).Distinct(StringComparer.OrdinalIgnoreCase).ToList();
        var results = new List<SmartCorrectionItem>(inputList.Count);
        if (inputList.Count == 0) return results;

        var byDir = inputList.GroupBy(f => Path.GetDirectoryName(f) ?? "", StringComparer.OrdinalIgnoreCase);
        var plannedByPath = new Dictionary<string, SmartCorrectionItem>(StringComparer.OrdinalIgnoreCase);

        foreach (var group in byDir)
        {
            string dir = group.Key;
            var dirFiles = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
            foreach (string f in group) dirFiles[f] = f;
            if (!string.IsNullOrEmpty(dir) && Directory.Exists(dir))
            {
                try
                {
                    foreach (string sib in Directory.EnumerateFiles(dir))
                        dirFiles.TryAdd(sib, sib);
                }
                catch { }
            }

            var dirPlans = ReconstructDirectoryPlan(dirFiles.Values.ToList());
            foreach (string f in group)
            {
                if (dirPlans.TryGetValue(f, out var item))
                    plannedByPath[f] = item;
            }
        }

        foreach (string f in inputList)
        {
            if (plannedByPath.TryGetValue(f, out var item))
                results.Add(item);
        }
        return results;
    }

    public static ResolvedBinarySplitGroup? ResolveSplitGroupForExtraction(string targetPath)
    {
        if (!File.Exists(targetPath)) return null;
        string name = Path.GetFileName(targetPath);
        if (IsProtectedZipSubContainer(name)) return null;

        var insp = InspectSingleFile(targetPath);
        if (insp.Verdict == BinarySplitVerdict.StandaloneComplete)
        {
            bool looksSplit = SplitArchiveNameUtils.IsSplitArchiveFileName(name) ||
                              SplitArchiveNameUtils.ParseBareNumericDisguisedName(name) != null;
            return new ResolvedBinarySplitGroup(
                insp.Format, SplitStorageMode.SingleStandalone,
                ExtractCleanArchiveStem(name, stripArbitraryExt: true),
                [targetPath],
                IsFalseSplitStandalone: looksSplit,
                Summary: looksSplit ? $"伪分卷（实为完整独立 {DisplayLabel(insp.Format)} 归档），已自动直接提取" : null);
        }

        string? dir = Path.GetDirectoryName(targetPath);
        if (string.IsNullOrEmpty(dir) || !Directory.Exists(dir)) return null;
        var siblings = Directory.EnumerateFiles(dir).ToList();
        var (_, groups) = ReconstructDirectoryInternal(siblings);
        return groups.TryGetValue(targetPath, out var grp) ? grp : null;
    }

    private static Dictionary<string, SmartCorrectionItem> ReconstructDirectoryPlan(List<string> dirFiles)
    {
        var (plans, _) = ReconstructDirectoryInternal(dirFiles);
        return plans;
    }

    private static (Dictionary<string, SmartCorrectionItem> Plans, Dictionary<string, ResolvedBinarySplitGroup> Groups)
        ReconstructDirectoryInternal(List<string> dirFiles)
    {
        var plans = new Dictionary<string, SmartCorrectionItem>(StringComparer.OrdinalIgnoreCase);
        var groups = new Dictionary<string, ResolvedBinarySplitGroup>(StringComparer.OrdinalIgnoreCase);
        var claimed = new HashSet<string>(StringComparer.OrdinalIgnoreCase);

        var inspCache = new Dictionary<string, BinarySplitInspection>(StringComparer.OrdinalIgnoreCase);
        var magicCache = new Dictionary<string, string?>(StringComparer.OrdinalIgnoreCase);

        BinarySplitInspection GetInsp(string p) => inspCache.TryGetValue(p, out var v) ? v : (inspCache[p] = InspectSingleFile(p));
        string? GetMagic(string p) => magicCache.TryGetValue(p, out var v) ? v : (magicCache[p] = FileDetector.DetectMagicExtension(p));
        long GetLen(string p) { try { return new FileInfo(p).Length; } catch { return 0; } }

        bool IsNonArchiveMagic(string p)
        {
            string? m = GetMagic(p);
            return !string.IsNullOrEmpty(m) && !FileDetector.IsDetectedArchiveExtension(m);
        }

        // Pre-pass: Standalone Complete archives & False Splits (伪分卷)
        foreach (string f in dirFiles)
        {
            string name = Path.GetFileName(f);
            if (IsProtectedZipSubContainer(name)) continue;
            var insp = GetInsp(f);
            if (insp.Verdict != BinarySplitVerdict.StandaloneComplete) continue;

            claimed.Add(f);
            bool looksSplit = SplitArchiveNameUtils.IsSplitArchiveFileName(name) ||
                              SplitArchiveNameUtils.ParseBareNumericDisguisedName(name) != null;
            if (!looksSplit) continue;

            string? realOffice = insp.Format == BinaryArchiveFormat.Zip ? FileDetector.ProbeZipSubtype(f) : null;
            string? targetExt = (realOffice != null && FileDetector.OfficeDocumentExtensions.Contains(realOffice))
                ? realOffice
                : CanonicalStandaloneExt(insp.Format);
            if (string.IsNullOrEmpty(targetExt)) continue;

            string stem = ExtractCleanArchiveStem(name, stripArbitraryExt: true);
            if (string.IsNullOrEmpty(stem)) continue;
            string cand = $"{stem}.{targetExt}";
            bool needsFix = !string.Equals(cand, name, StringComparison.Ordinal);
            plans[f] = new SmartCorrectionItem(
                f, name, needsFix ? cand : null, needsFix,
                CategoryBadge: "伪分卷",
                Reason: $"二进制校验确认为完整独立 {DisplayLabel(insp.Format)} 归档（伪分卷），修正为 {cand}",
                BinaryFormat: insp.Format, BinaryVerdict: BinarySplitVerdict.StandaloneComplete,
                DetectedMagicExt: targetExt);
        }

        // Pass 1: Native RAR5 / RAR4 multi-volume sets
        var nativeRars = dirFiles.Where(f =>
        {
            if (claimed.Contains(f) || IsProtectedZipSubContainer(Path.GetFileName(f))) return false;
            var i = GetInsp(f);
            return (i.Format is BinaryArchiveFormat.Rar4 or BinaryArchiveFormat.Rar5) &&
                   i.Verdict == BinarySplitVerdict.TrueMultiVolume && i.IsNativeRarVolumeFlag;
        }).ToList();

        var rarVol1s = nativeRars.Where(f =>
        {
            var i = GetInsp(f);
            return i.RarVolumeNumber1Based == 1 ||
                   (i.Format == BinaryArchiveFormat.Rar4 && i.RarVolumeNumber1Based == null &&
                    (ExtractFlexibleSequenceClue(Path.GetFileName(f)) == 1 || Path.GetFileName(f).EndsWith(".rar", StringComparison.OrdinalIgnoreCase)));
        }).OrderBy(f => Path.GetFileName(f), StringComparer.OrdinalIgnoreCase).ToList();

        foreach (string vol1 in rarVol1s)
        {
            if (claimed.Contains(vol1)) continue;
            var v1Insp = GetInsp(vol1);
            string stem = ExtractCleanArchiveStem(Path.GetFileName(vol1), stripArbitraryExt: true);
            if (string.IsNullOrEmpty(stem)) continue;

            var chain = new SortedDictionary<int, string> { [1] = vol1 };
            claimed.Add(vol1);

            foreach (string cand in nativeRars)
            {
                if (claimed.Contains(cand)) continue;
                var ci = GetInsp(cand);
                if (ci.Format != v1Insp.Format) continue;
                string cStem = ExtractCleanArchiveStem(Path.GetFileName(cand), stripArbitraryExt: true);
                int? volNum = ci.RarVolumeNumber1Based ?? ExtractFlexibleSequenceClue(Path.GetFileName(cand));
                if (volNum is > 1 && !chain.ContainsKey(volNum.Value) &&
                    (cStem.Equals(stem, StringComparison.OrdinalIgnoreCase) || ci.RarVolumeNumber1Based != null))
                {
                    chain[volNum.Value] = cand;
                    claimed.Add(cand);
                }
            }

            bool oldRar4 = v1Insp.Format == BinaryArchiveFormat.Rar4 && v1Insp.RarNewNaming == false;
            int total = chain.Keys.Max();
            int width = total >= 10 ? total.ToString().Length : 1;
            var ordered = chain.Values.ToList();
            var grp = new ResolvedBinarySplitGroup(v1Insp.Format, SplitStorageMode.NativeRarMultiVolume, stem, ordered, false,
                $"原生 {DisplayLabel(v1Insp.Format)} 多卷归档（{ordered.Count} 卷）");
            foreach (var kv in chain)
            {
                groups[kv.Value] = grp;
                string curName = Path.GetFileName(kv.Value);
                string expected = oldRar4
                    ? (kv.Key == 1 ? $"{stem}.rar" : $"{stem}.r{(kv.Key - 2):D2}")
                    : $"{stem}.part{kv.Key.ToString().PadLeft(width, '0')}.rar";
                bool diff = !string.Equals(curName, expected, StringComparison.OrdinalIgnoreCase);
                plans[kv.Value] = new SmartCorrectionItem(kv.Value, curName, diff ? expected : null, diff,
                    CategoryBadge: diff ? "真分卷纠错" : "真分卷正常",
                    Reason: diff ? $"原生 {DisplayLabel(v1Insp.Format)} 第 {kv.Key} 卷，规范化为 {expected}" : $"原生 {DisplayLabel(v1Insp.Format)} 第 {kv.Key} 卷（命名规范）",
                    BinaryFormat: v1Insp.Format, BinaryVerdict: BinarySplitVerdict.TrueMultiVolume, DetectedMagicExt: "rar");
            }
        }

        // Pass 2: 7Z Multi-Volume Sets (StartHeader totalSize + NextHeaderCRC tail lock!)
        var sevenZVol1s = dirFiles.Where(f =>
        {
            if (claimed.Contains(f) || IsProtectedZipSubContainer(Path.GetFileName(f))) return false;
            var i = GetInsp(f);
            return i.Format == BinaryArchiveFormat.SevenZ && i.Verdict == BinarySplitVerdict.TrueMultiVolume;
        }).OrderBy(f => Path.GetFileName(f), StringComparer.OrdinalIgnoreCase).ToList();

        foreach (string vol1 in sevenZVol1s)
        {
            if (claimed.Contains(vol1)) continue;
            var v1Insp = GetInsp(vol1);
            string stem = ExtractCleanArchiveStem(Path.GetFileName(vol1), stripArbitraryExt: true);
            if (string.IsNullOrEmpty(stem)) continue;

            long partSize = GetLen(vol1);
            long expectedTotal = v1Insp.ExpectedTotalSize ?? 0;
            int expectedParts = (partSize > 0 && expectedTotal > 0)
                ? (int)((expectedTotal + partSize - 1) / partSize)
                : 0;
            long expectedTailLen = (partSize > 0 && expectedTotal > 0)
                ? expectedTotal - partSize * (expectedParts - 1)
                : 0;

            var parts = new SortedDictionary<int, string> { [1] = vol1 };
            claimed.Add(vol1);

            var eligible = dirFiles.Where(c =>
                !claimed.Contains(c) && !IsProtectedZipSubContainer(Path.GetFileName(c)) &&
                GetInsp(c).Format == BinaryArchiveFormat.Unknown && !IsNonArchiveMagic(c)).ToList();

            // 1. Lock Tail Volume mathematically via NextHeaderCRC + exact tail size
            if (expectedParts >= 2 && v1Insp.SevenZNextHeaderSize is > 0 && v1Insp.SevenZNextHeaderCrc.HasValue)
            {
                var tailMatches = eligible.Where(c =>
                    GetLen(c) == expectedTailLen &&
                    VerifyTail7zNextHeaderCrc(c, v1Insp.SevenZNextHeaderSize.Value, v1Insp.SevenZNextHeaderCrc.Value)).ToList();
                if (tailMatches.Count == 1)
                {
                    parts[expectedParts] = tailMatches[0];
                    claimed.Add(tailMatches[0]);
                }
                else if (tailMatches.Count > 1)
                {
                    var sameStemTail = tailMatches.FirstOrDefault(c =>
                        ExtractCleanArchiveStem(Path.GetFileName(c), true).Equals(stem, StringComparison.OrdinalIgnoreCase));
                    if (sameStemTail != null) { parts[expectedParts] = sameStemTail; claimed.Add(sameStemTail); }
                }
            }

            // 2. Match middle/remaining slices by exact partSize + same stem or sequence clue
            foreach (string cand in eligible.Where(c => !claimed.Contains(c)))
            {
                string cName = Path.GetFileName(cand);
                string cStem = ExtractCleanArchiveStem(cName, true);
                bool sameStem = cStem.Equals(stem, StringComparison.OrdinalIgnoreCase);
                int? seq = ExtractFlexibleSequenceClue(cName);
                long cLen = GetLen(cand);

                if (sameStem && seq is >= 2 && !parts.ContainsKey(seq.Value))
                {
                    if (expectedParts == 0 || seq.Value <= expectedParts)
                    {
                        parts[seq.Value] = cand;
                        claimed.Add(cand);
                    }
                }
                else if (expectedParts >= 2 && cLen == partSize && seq is >= 2 && seq.Value < expectedParts && !parts.ContainsKey(seq.Value))
                {
                    parts[seq.Value] = cand;
                    claimed.Add(cand);
                }
            }

            // 3. Unique slot elimination if exactly 1 missing slot remains and 1 exact-size unclaimed candidate exists
            if (expectedParts >= 2 && parts.Count == expectedParts - 1)
            {
                int missingSlot = Enumerable.Range(1, expectedParts).First(s => !parts.ContainsKey(s));
                long neededLen = missingSlot == expectedParts ? expectedTailLen : partSize;
                var rem = eligible.Where(c => !claimed.Contains(c) && GetLen(c) == neededLen).ToList();
                if (rem.Count == 1) { parts[missingSlot] = rem[0]; claimed.Add(rem[0]); }
            }

            int width = Math.Max(3, Math.Max(expectedParts, parts.Keys.Max()).ToString().Length);
            var ordered = parts.Values.ToList();
            var grp = new ResolvedBinarySplitGroup(BinaryArchiveFormat.SevenZ, SplitStorageMode.RawByteSlice, stem, ordered, false,
                $"7Z 真分卷归档（已匹配 {ordered.Count}/{(expectedParts > 0 ? expectedParts : ordered.Count)} 卷）");
            foreach (var kv in parts)
            {
                groups[kv.Value] = grp;
                string curName = Path.GetFileName(kv.Value);
                string expected = $"{stem}.7z.{kv.Key.ToString().PadLeft(width, '0')}";
                bool diff = !string.Equals(curName, expected, StringComparison.OrdinalIgnoreCase);
                plans[kv.Value] = new SmartCorrectionItem(kv.Value, curName, diff ? expected : null, diff,
                    CategoryBadge: diff ? "真分卷纠错" : "真分卷正常",
                    Reason: diff ? $"7Z 真分卷第 {kv.Key} 卷（二进制头校验确认），修正为 {expected}" : $"7Z 真分卷第 {kv.Key} 卷（命名规范）",
                    BinaryFormat: BinaryArchiveFormat.SevenZ, BinaryVerdict: BinarySplitVerdict.TrueMultiVolume, DetectedMagicExt: "7z");
            }
        }

        // Pass 3: PKWare Multi-Disk ZIP & Byte-Sliced ZIP sets
        var zipMultiFiles = dirFiles.Where(f =>
        {
            if (claimed.Contains(f) || IsProtectedZipSubContainer(Path.GetFileName(f))) return false;
            var i = GetInsp(f);
            return i.Format == BinaryArchiveFormat.Zip && i.Verdict == BinarySplitVerdict.TrueMultiVolume;
        }).ToList();

        // 3A: PKWare Multi-Disk ZIP (tail has ZipTotalDisks > 1 or ZipDiskNumber > 0)
        foreach (string tail in zipMultiFiles.Where(f =>
        {
            var i = GetInsp(f);
            return i.ZipHasValidEocd && ((i.ZipTotalDisks ?? 0) > 1 || (i.ZipDiskNumber ?? 0) > 0);
        }))
        {
            if (claimed.Contains(tail)) continue;
            var tInsp = GetInsp(tail);
            int totalDisks = Math.Max(2, tInsp.ZipTotalDisks ?? ((tInsp.ZipDiskNumber ?? 1) + 1));
            string stem = ExtractCleanArchiveStem(Path.GetFileName(tail), stripArbitraryExt: true);
            if (string.IsNullOrEmpty(stem)) continue;

            var parts = new SortedDictionary<int, string> { [totalDisks] = tail };
            claimed.Add(tail);

            // Find disk 1 (PK\x07\x08 spanning marker)
            var vol1Cand = zipMultiFiles.FirstOrDefault(c => !claimed.Contains(c) && GetInsp(c).ZipHasSpanningSignature &&
                ExtractCleanArchiveStem(Path.GetFileName(c), true).Equals(stem, StringComparison.OrdinalIgnoreCase))
                ?? zipMultiFiles.FirstOrDefault(c => !claimed.Contains(c) && GetInsp(c).ZipHasSpanningSignature);
            if (vol1Cand != null) { parts[1] = vol1Cand; claimed.Add(vol1Cand); }

            // Find middle disks by same stem + sequence clue
            foreach (string c in dirFiles)
            {
                if (claimed.Contains(c) || IsProtectedZipSubContainer(Path.GetFileName(c))) continue;
                if (IsNonArchiveMagic(c)) continue;
                string cName = Path.GetFileName(c);
                if (!ExtractCleanArchiveStem(cName, true).Equals(stem, StringComparison.OrdinalIgnoreCase)) continue;
                int? seq = ExtractFlexibleSequenceClue(cName);
                if (seq is >= 1 && seq.Value < totalDisks && !parts.ContainsKey(seq.Value))
                {
                    parts[seq.Value] = c;
                    claimed.Add(c);
                }
            }

            int width = Math.Max(2, (totalDisks - 1).ToString().Length);
            var ordered = parts.Values.ToList();
            var grp = new ResolvedBinarySplitGroup(BinaryArchiveFormat.Zip, SplitStorageMode.PkwareZipMultiDisk, stem, ordered, false,
                $"PKWare 跨盘 ZIP 真分卷（{ordered.Count}/{totalDisks} 卷）");
            foreach (var kv in parts)
            {
                groups[kv.Value] = grp;
                string curName = Path.GetFileName(kv.Value);
                string expected = kv.Key == totalDisks
                    ? $"{stem}.zip"
                    : $"{stem}.z{kv.Key.ToString().PadLeft(width, '0')}";
                bool diff = !string.Equals(curName, expected, StringComparison.OrdinalIgnoreCase);
                plans[kv.Value] = new SmartCorrectionItem(kv.Value, curName, diff ? expected : null, diff,
                    CategoryBadge: diff ? "真分卷纠错" : "真分卷正常",
                    Reason: diff ? $"PKWare 跨盘 ZIP 第 {kv.Key}/{totalDisks} 卷，修正为 {expected}" : $"PKWare 跨盘 ZIP 第 {kv.Key}/{totalDisks} 卷",
                    BinaryFormat: BinaryArchiveFormat.Zip, BinaryVerdict: BinarySplitVerdict.TrueMultiVolume, DetectedMagicExt: "zip");
            }
        }

        // 3B: Byte-Sliced ZIP (Vol 1 starts with PK\x03\x04 without valid EOCD)
        foreach (string vol1 in zipMultiFiles.Where(f => !claimed.Contains(f) && !GetInsp(f).ZipHasValidEocd))
        {
            if (claimed.Contains(vol1)) continue;
            string stem = ExtractCleanArchiveStem(Path.GetFileName(vol1), stripArbitraryExt: true);
            if (string.IsNullOrEmpty(stem)) continue;

            var parts = new SortedDictionary<int, string> { [1] = vol1 };
            claimed.Add(vol1);
            foreach (string c in dirFiles)
            {
                if (claimed.Contains(c) || IsProtectedZipSubContainer(Path.GetFileName(c)) || IsNonArchiveMagic(c)) continue;
                string cName = Path.GetFileName(c);
                if (!ExtractCleanArchiveStem(cName, true).Equals(stem, StringComparison.OrdinalIgnoreCase)) continue;
                int? seq = ExtractFlexibleSequenceClue(cName);
                if (seq is >= 2 && !parts.ContainsKey(seq.Value))
                {
                    parts[seq.Value] = c;
                    claimed.Add(c);
                }
            }

            if (parts.Count >= 2 || SplitArchiveNameUtils.IsSplitArchiveFileName(Path.GetFileName(vol1)))
            {
                int width = Math.Max(3, parts.Keys.Max().ToString().Length);
                var ordered = parts.Values.ToList();
                var grp = new ResolvedBinarySplitGroup(BinaryArchiveFormat.Zip, SplitStorageMode.RawByteSlice, stem, ordered, false,
                    $"ZIP 字节切分真分卷（{ordered.Count} 卷）");
                foreach (var kv in parts)
                {
                    groups[kv.Value] = grp;
                    string curName = Path.GetFileName(kv.Value);
                    string expected = $"{stem}.zip.{kv.Key.ToString().PadLeft(width, '0')}";
                    bool diff = !string.Equals(curName, expected, StringComparison.OrdinalIgnoreCase);
                    plans[kv.Value] = new SmartCorrectionItem(kv.Value, curName, diff ? expected : null, diff,
                        CategoryBadge: diff ? "真分卷纠错" : "真分卷正常",
                        Reason: diff ? $"ZIP 字节切分真分卷第 {kv.Key} 卷，修正为 {expected}" : $"ZIP 字节切分真分卷第 {kv.Key} 卷",
                        BinaryFormat: BinaryArchiveFormat.Zip, BinaryVerdict: BinarySplitVerdict.TrueMultiVolume, DetectedMagicExt: "zip");
                }
            }
        }

        // Pass 4: General single-file & obfuscated split/archive/magic-byte correction (synced with Android AdvancedFileTools.resolveCorrectedFileName)
        foreach (string f in dirFiles)
        {
            if (plans.ContainsKey(f)) continue;
            string name = Path.GetFileName(f);
            string curExt = Path.GetExtension(name).TrimStart('.').ToLowerInvariant();
            string? detectedMagic = GetMagic(f);
            var fullMagic = FileDetector.InspectFile(f);
            var insp = GetInsp(f);

            // Polyglot embedded archive (图种/视频种)
            if (fullMagic.EmbeddedArchiveOffset > 0 && !string.IsNullOrEmpty(fullMagic.EmbeddedArchiveFormat))
            {
                plans[f] = new SmartCorrectionItem(f, name, null, false,
                    CategoryBadge: "图种/内嵌包",
                    Reason: fullMagic.Recommendation ?? $"尾部内嵌 {fullMagic.EmbeddedArchiveFormat.ToUpperInvariant()} 压缩包（可使用图种工具一键还原）",
                    BinaryFormat: insp.Format, BinaryVerdict: insp.Verdict, DetectedMagicExt: fullMagic.DetectedExt);
                continue;
            }

            // Step 1: Obfuscated split / archive filename cleanup (e.g. 123.7z001删 -> 123.7z.001, 123.part1.r_a_r.txt -> 123.part1.rar)
            string normalized = SplitArchiveNameUtils.NormalizeArchiveFileName(name);
            string? canonicalSplitOrArchive = SplitArchiveNameUtils.ToCanonicalCorrectedSplitFileName(name);
            bool isSplitNormalized = SplitArchiveNameUtils.IsSplitArchiveFileName(normalized);
            bool isDetectedNonArchive = !string.IsNullOrEmpty(detectedMagic) && !FileDetector.IsDetectedArchiveExtension(detectedMagic);

            if (!isDetectedNonArchive)
            {
                if (canonicalSplitOrArchive != null)
                {
                    if (isSplitNormalized)
                    {
                        bool genuineNonArchiveTrail = !string.IsNullOrEmpty(detectedMagic) &&
                            !FileDetector.IsDetectedArchiveExtension(detectedMagic) &&
                            !string.IsNullOrEmpty(curExt) && FileDetector.IsExtensionEquivalent(curExt, detectedMagic);
                        if (!genuineNonArchiveTrail)
                        {
                            plans[f] = new SmartCorrectionItem(f, name, canonicalSplitOrArchive, true,
                                CategoryBadge: "混淆分卷",
                                Reason: $"检测到网盘混淆/污染分卷后缀，规范化为 {canonicalSplitOrArchive}",
                                BinaryFormat: insp.Format, BinaryVerdict: insp.Verdict, DetectedMagicExt: detectedMagic);
                            continue;
                        }
                    }
                    else
                    {
                        string canonExt = Path.GetExtension(canonicalSplitOrArchive).TrimStart('.').ToLowerInvariant();
                        if (string.IsNullOrEmpty(detectedMagic) || FileDetector.IsExtensionEquivalent(canonExt, detectedMagic))
                        {
                            plans[f] = new SmartCorrectionItem(f, name, canonicalSplitOrArchive, true,
                                CategoryBadge: "混淆后缀",
                                Reason: $"检测到混淆压缩包后缀，还原为 {canonicalSplitOrArchive}",
                                BinaryFormat: insp.Format, BinaryVerdict: insp.Verdict, DetectedMagicExt: detectedMagic ?? canonExt);
                            continue;
                        }
                    }
                }
                else if (isSplitNormalized)
                {
                    plans[f] = new SmartCorrectionItem(f, name, null, false,
                        CategoryBadge: "分卷正常",
                        Reason: "已为规范分卷文件名",
                        BinaryFormat: insp.Format, BinaryVerdict: insp.Verdict, DetectedMagicExt: detectedMagic);
                    continue;
                }
            }

            // Step 2: Bare-numeric media-disguised split (e.g. 123.001.jpg [7z] + 123.002.jpg [raw])
            var bare = SplitArchiveNameUtils.ParseBareNumericDisguisedName(name);
            if (bare != null)
            {
                var (bStem, bDigits, bTrail) = bare.Value;
                if (!string.IsNullOrEmpty(detectedMagic) && FileDetector.IsExtensionEquivalent(bTrail, detectedMagic))
                {
                    plans[f] = new SmartCorrectionItem(f, name, null, false, "正常", $"格式匹配 ({fullMagic.FormatName})",
                        insp.Format, insp.Verdict, detectedMagic);
                    continue;
                }
                if (!string.IsNullOrEmpty(detectedMagic) && FileDetector.IsDetectedArchiveExtension(detectedMagic))
                {
                    string sug = $"{bStem}.{bDigits}";
                    plans[f] = new SmartCorrectionItem(f, name, sug, true, "伪装分卷",
                        $"检测到伪装分卷首卷（实为 .{detectedMagic}），还原为 {sug}", insp.Format, insp.Verdict, detectedMagic);
                    continue;
                }
                if (string.IsNullOrEmpty(detectedMagic))
                {
                    bool hasArchiveSibling = dirFiles.Any(sib =>
                    {
                        if (sib.Equals(f, StringComparison.OrdinalIgnoreCase)) return false;
                        string sName = Path.GetFileName(sib);
                        string sExt = SplitArchiveNameUtils.GetNormalizedExtension(sName);
                        if (Regex.IsMatch(sExt, @"^\d{3,5}$") &&
                            SplitArchiveNameUtils.GetNormalizedNameWithoutExtension(sName).Equals(bStem, StringComparison.OrdinalIgnoreCase))
                            return true;
                        var sb = SplitArchiveNameUtils.ParseBareNumericDisguisedName(sName);
                        return sb != null && sb.Value.Stem.Equals(bStem, StringComparison.OrdinalIgnoreCase) &&
                               FileDetector.IsDetectedArchiveExtension(GetMagic(sib));
                    });
                    if (hasArchiveSibling)
                    {
                        string sug = $"{bStem}.{bDigits}";
                        plans[f] = new SmartCorrectionItem(f, name, sug, true, "伪装分卷",
                            $"检测到同组伪装分卷后续卷，还原为 {sug}", insp.Format, insp.Verdict, detectedMagic);
                        continue;
                    }
                }
            }

            // Step 3: General magic-byte extension mismatch
            if (!string.IsNullOrEmpty(detectedMagic))
            {
                bool equiv = !string.IsNullOrEmpty(curExt) && FileDetector.IsExtensionEquivalent(curExt, detectedMagic);
                if (!equiv)
                {
                    string suggested = BuildSmartSingleFileSuggestion(name, detectedMagic);
                    bool diff = !string.Equals(suggested, name, StringComparison.Ordinal);
                    plans[f] = new SmartCorrectionItem(f, name, diff ? suggested : null, diff,
                        CategoryBadge: "后缀不符",
                        Reason: $"二进制文件头实为 {FileDetector.GetFormatDisplayName(detectedMagic)} (.{detectedMagic})，与当前后缀不符",
                        BinaryFormat: insp.Format, BinaryVerdict: insp.Verdict, DetectedMagicExt: detectedMagic);
                    continue;
                }
                plans[f] = new SmartCorrectionItem(f, name, null, false,
                    CategoryBadge: "正常",
                    Reason: $"格式匹配 · {fullMagic.FormatName}",
                    BinaryFormat: insp.Format, BinaryVerdict: insp.Verdict, DetectedMagicExt: detectedMagic);
            }
            else
            {
                plans[f] = new SmartCorrectionItem(f, name, null, false,
                    CategoryBadge: "未知/文本",
                    Reason: "未命中二进制魔数头（纯文本或未知格式）",
                    BinaryFormat: insp.Format, BinaryVerdict: insp.Verdict, DetectedMagicExt: null);
            }
        }

        return (plans, groups);
    }

    private static string BuildSmartSingleFileSuggestion(string fileName, string realExt)
    {
        var compatExts = FileDetector.GetCompatibleExtensionsFor(realExt);
        string[] segs = fileName.Split('.');
        if (segs.Length >= 2 && segs[0].Length > 0)
        {
            int minIdx = Math.Max(1, segs.Length - 3);
            for (int idx = segs.Length - 1; idx >= minIdx; idx--)
            {
                string rawSeg = segs[idx];
                string noDel = Regex.Replace(rawSeg, @"[\(（\[]?\s*删除?\s*[\)）\]]?", "").ToLowerInvariant();
                string alnum = new string(noDel.Where(c => (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')).ToArray());
                foreach (string ext in compatExts)
                {
                    if (noDel == ext || alnum == ext ||
                        (alnum.Length <= 14 && (ext.Length >= 3 || ext == "7z") && (alnum.StartsWith(ext) || alnum.EndsWith(ext))))
                    {
                        string stem = string.Join(".", segs, 0, idx);
                        if (stem.Length > 0) return $"{stem}.{ext}";
                    }
                }
            }
            return $"{Path.GetFileNameWithoutExtension(fileName)}.{realExt}";
        }
        return $"{fileName}.{realExt}";
    }

    /// <summary>
    /// Executes pre-planned batch renames via TWO-PHASE temporary staging (identical to Android)
    /// so swap/chain renames (e.g. `123.zip -> 123.z01` + `123.zip.002 -> 123.zip`) NEVER collide!
    /// </summary>
    public static List<(string OriginalPath, string FinalPath)> ExecutePlannedBatchRenames(
        IReadOnlyList<(string SourcePath, string TargetFileName)> jobs)
    {
        var valid = new List<(string Src, string Dir, string TargetName, string TargetPath)>();
        foreach (var (src, targetName) in jobs)
        {
            if (!File.Exists(src) || string.IsNullOrWhiteSpace(targetName)) continue;
            string curName = Path.GetFileName(src);
            if (string.Equals(curName, targetName, StringComparison.Ordinal)) continue;
            string dir = Path.GetDirectoryName(src) ?? ".";
            valid.Add((src, dir, targetName, Path.Combine(dir, targetName)));
        }
        if (valid.Count == 0) return [];

        var allTargets = new HashSet<string>(valid.Select(v => v.TargetPath), StringComparer.OrdinalIgnoreCase);
        var staged = new List<(string OriginalSrc, string CurrentPath, string Dir, string TargetName, string TargetPath, bool WasStaged)>(valid.Count);
        long ts = DateTime.UtcNow.Ticks;

        // Phase 1: Stage any source whose path is claimed by another target in this batch
        for (int i = 0; i < valid.Count; i++)
        {
            var j = valid[i];
            if (allTargets.Contains(j.Src))
            {
                string tmp = Path.Combine(j.Dir, $".tmp_extfix_{ts}_{i}");
                try
                {
                    File.Move(j.Src, tmp);
                    staged.Add((j.Src, tmp, j.Dir, j.TargetName, j.TargetPath, true));
                }
                catch
                {
                    staged.Add((j.Src, j.Src, j.Dir, j.TargetName, j.TargetPath, false));
                }
            }
            else
            {
                staged.Add((j.Src, j.Src, j.Dir, j.TargetName, j.TargetPath, false));
            }
        }

        // Phase 2: Move each file to its final canonical destination
        var completed = new List<(string OriginalPath, string FinalPath)>(staged.Count);
        foreach (var s in staged)
        {
            string finalDst = s.TargetPath;
            bool samePath = s.CurrentPath.Equals(finalDst, StringComparison.OrdinalIgnoreCase);
            if (!samePath && File.Exists(finalDst))
                finalDst = Tools.FileOperationsEngine.DeduplicatePath(finalDst);

            try
            {
                File.Move(s.CurrentPath, finalDst);
                completed.Add((s.OriginalSrc, finalDst));
            }
            catch
            {
                if (s.WasStaged)
                {
                    try { File.Move(s.CurrentPath, s.OriginalSrc); } catch { }
                }
            }
        }
        return completed;
    }
}
