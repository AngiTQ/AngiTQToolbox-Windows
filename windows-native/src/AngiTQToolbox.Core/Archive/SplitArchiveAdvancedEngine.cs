using System.Buffers.Binary;

namespace AngiTQToolbox.Core.Archive;

public enum BinarySplitKind
{
    Unknown,
    Rar5Volume,
    Rar4Volume,
    SevenZipHead,
    ZipSpanningMarker,
    ZipHead,
    ZipEocdTail,
    RawContinuation
}

public sealed record BinaryVolumeProbe(
    string FilePath,
    BinarySplitKind Kind,
    int? VolumeNumber,
    bool IsFirstVolume,
    bool HasVolumeFlag,
    long FileSize,
    string DetectedFormat);

public sealed record ReconstructedSplitGroup(
    string PrimaryFile,
    IReadOnlyList<string> OrderedVolumes,
    string DetectedFormat,
    bool IsMultiVolume,
    bool UsedCrossPrefixChain,
    string DiagnosticNote,
    SplitStorageMode StorageMode = SplitStorageMode.Unknown);

/// <summary>
/// Binary-level split archive inspector & topology reconstructor.
/// Delegates primary resolution to SplitArchiveBinaryInspector (Android parity:
/// 7Z StartHeader/NextHeaderCRC, ZIP/ZIP64 EOCD, RAR4/RAR5 block walk, obfuscated names,
/// and false-split standalone detection).
/// </summary>
public static partial class SplitArchiveAdvancedEngine
{
    private static readonly byte[] SigRar5 = [0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x01, 0x00];
    private static readonly byte[] SigRar4 = [0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x00];
    private static readonly byte[] Sig7z = [0x37, 0x7A, 0xBC, 0xAF, 0x27, 0x1C];
    private static readonly byte[] SigZipSpan = [0x50, 0x4B, 0x07, 0x08];
    private static readonly byte[] SigZip = [0x50, 0x4B, 0x03, 0x04];

    public static BinaryVolumeProbe ProbeFile(string filePath)
    {
        if (!File.Exists(filePath))
            return new BinaryVolumeProbe(filePath, BinarySplitKind.Unknown, null, false, false, 0, "");

        var fi = new FileInfo(filePath);
        long size = fi.Length;
        byte[] head = new byte[(int)Math.Min(512, size)];
        try
        {
            using var fs = new FileStream(filePath, FileMode.Open, FileAccess.Read, FileShare.Read);
            int read = fs.Read(head, 0, head.Length);
            var span = head.AsSpan(0, read);

            if (read >= 16 && span[..8].SequenceEqual(SigRar5))
            {
                var (isVol, volNum) = ParseRar5MainHeader(span);
                bool isFirst = !isVol || volNum == 0;
                return new BinaryVolumeProbe(filePath, BinarySplitKind.Rar5Volume, volNum, isFirst, isVol, size, "rar");
            }

            if (read >= 20 && span[..7].SequenceEqual(SigRar4))
            {
                bool isVol = false, isFirst = true;
                if (span[9] == 0x73)
                {
                    ushort flags = BinaryPrimitives.ReadUInt16LittleEndian(span.Slice(10, 2));
                    isVol = (flags & 0x0001) != 0;
                    bool newNumbering = (flags & 0x0010) != 0;
                    bool firstFlag = (flags & 0x0100) != 0;
                    isFirst = !isVol || firstFlag || !newNumbering;
                }
                return new BinaryVolumeProbe(filePath, BinarySplitKind.Rar4Volume, null, isFirst, isVol, size, "rar");
            }

            if (read >= 6 && span[..6].SequenceEqual(Sig7z))
                return new BinaryVolumeProbe(filePath, BinarySplitKind.SevenZipHead, 1, true, false, size, "7z");

            if (read >= 4 && span[..4].SequenceEqual(SigZipSpan))
                return new BinaryVolumeProbe(filePath, BinarySplitKind.ZipSpanningMarker, 1, true, true, size, "zip");

            if (read >= 4 && span[..4].SequenceEqual(SigZip))
                return new BinaryVolumeProbe(filePath, BinarySplitKind.ZipHead, 1, true, false, size, "zip");

            if (size >= 22)
            {
                int tailLen = (int)Math.Min(4096, size);
                byte[] tail = new byte[tailLen];
                fs.Seek(size - tailLen, SeekOrigin.Begin);
                int tr = fs.Read(tail, 0, tailLen);
                for (int i = tr - 22; i >= 0; i--)
                {
                    if (tail[i] == 0x50 && tail[i + 1] == 0x4B && tail[i + 2] == 0x05 && tail[i + 3] == 0x06)
                    {
                        ushort diskNum = BinaryPrimitives.ReadUInt16LittleEndian(tail.AsSpan(i + 4, 2));
                        return new BinaryVolumeProbe(filePath, BinarySplitKind.ZipEocdTail, diskNum + 1, diskNum == 0, diskNum > 0, size, "zip");
                    }
                }
            }
        }
        catch { }

        return new BinaryVolumeProbe(filePath, BinarySplitKind.RawContinuation, null, false, false, size, "");
    }

    private static (bool IsVolume, int? VolumeNumber) ParseRar5MainHeader(ReadOnlySpan<byte> data)
    {
        int pos = 8 + 4;
        if (!TryReadVint(data, ref pos, out _)) return (false, null);
        if (!TryReadVint(data, ref pos, out ulong hType) || hType != 1) return (false, null);
        if (!TryReadVint(data, ref pos, out ulong hFlags)) return (false, null);
        if ((hFlags & 0x0001) != 0 && !TryReadVint(data, ref pos, out _)) return (false, null);
        if (!TryReadVint(data, ref pos, out ulong arcFlags)) return (false, null);
        bool isVol = (arcFlags & 0x0001) != 0;
        bool hasVolNum = (arcFlags & 0x0002) != 0;
        if (!isVol) return (false, 0);
        if (hasVolNum && TryReadVint(data, ref pos, out ulong vNum))
            return (true, (int)vNum);
        return (true, 0);
    }

    private static bool TryReadVint(ReadOnlySpan<byte> buf, ref int pos, out ulong value)
    {
        value = 0;
        int shift = 0;
        while (pos < buf.Length && shift < 64)
        {
            byte b = buf[pos++];
            value |= (ulong)(b & 0x7F) << shift;
            if ((b & 0x80) == 0) return true;
            shift += 7;
        }
        return false;
    }

    /// <summary>
    /// Reconstructs split archive topology using binary-level verification first:
    /// - False splits (complete standalone archive with .001/.part1.rar suffix) extract standalone!
    /// - True splits (including obfuscated names, cross-prefix RAR5, 7Z CRC32 tail-locked) resolve cleanly.
    /// </summary>
    public static ReconstructedSplitGroup Reconstruct(string filePath)
    {
        string? dir = Path.GetDirectoryName(filePath);
        List<string> siblings = (!string.IsNullOrEmpty(dir) && Directory.Exists(dir)) ? Directory.EnumerateFiles(dir).ToList() : [];

        var resolved = SplitArchiveBinaryInspector.ResolveSplitGroupForExtraction(filePath);
        if (resolved != null && resolved.OrderedParts.Count > 0)
        {
            string resolvedFmt = SplitArchiveBinaryInspector.CanonicalStandaloneExt(resolved.Format) ?? SplitArchiveHelper.InferFormat(resolved.OrderedParts[0]);
            IReadOnlyList<string> parts = resolved.OrderedParts;
            bool crossPrefix = false;
            if (resolved.StorageMode == SplitStorageMode.NativeRarMultiVolume && siblings.Count > 1)
            {
                var augmented = RarCrossPrefixChainMatcher.AugmentRarSplitVolumes(parts[0], parts, siblings);
                if (augmented.Count > parts.Count)
                {
                    parts = augmented;
                    crossPrefix = RarCrossPrefixChainMatcher.HasCrossPrefixParts(parts);
                }
            }
            bool isMulti = !resolved.IsFalseSplitStandalone && parts.Count > 1;
            string primary = resolved.StorageMode == SplitStorageMode.PkwareZipMultiDisk ? parts[^1] : parts[0];
            return new ReconstructedSplitGroup(
                PrimaryFile: primary, OrderedVolumes: parts, DetectedFormat: resolvedFmt, IsMultiVolume: isMulti,
                UsedCrossPrefixChain: crossPrefix || (isMulti && RarCrossPrefixChainMatcher.HasCrossPrefixParts(parts)),
                DiagnosticNote: resolved.Summary ?? (resolved.IsFalseSplitStandalone ? "二进制校验为伪分卷（单卷独立完整包）" : $"二进制分卷重构: {parts.Count} 卷 ({resolved.StorageMode})"),
                StorageMode: resolved.StorageMode);
        }

        var standard = SplitArchiveHelper.ResolveVolumes(filePath);
        if (standard.Format == "rar" && siblings.Count > 1)
        {
            var augmented = RarCrossPrefixChainMatcher.AugmentRarSplitVolumes(standard.PrimaryFile, standard.OrderedVolumes, siblings);
            if (augmented.Count > 1)
            {
                bool cross = RarCrossPrefixChainMatcher.HasCrossPrefixParts(augmented);
                return new ReconstructedSplitGroup(augmented[0], augmented, "rar", true, cross,
                    cross ? $"RAR 跨前缀分卷链路匹配: {augmented.Count} 卷" : $"标准 RAR 多卷识别: {augmented.Count} 卷",
                    SplitStorageMode.NativeRarMultiVolume);
            }
        }
        if (standard.IsMultiVolume && standard.OrderedVolumes.Count > 1)
        {
            var mode = InferStorageModeFromStandard(standard);
            return new ReconstructedSplitGroup(standard.PrimaryFile, standard.OrderedVolumes, standard.Format, true, false,
                $"标准多卷识别: {standard.OrderedVolumes.Count} 卷 ({standard.Format.ToUpperInvariant()})", mode);
        }

        var probe = ProbeFile(filePath);
        if ((probe.Kind is BinarySplitKind.Rar5Volume or BinarySplitKind.Rar4Volume) && probe.HasVolumeFlag && siblings.Count > 1)
        {
            var augmented = RarCrossPrefixChainMatcher.AugmentRarSplitVolumes(filePath, [filePath], siblings);
            if (augmented.Count > 1)
            {
                return new ReconstructedSplitGroup(augmented[0], augmented, "rar", true, true,
                    $"二进制 RAR 跨前缀分卷重构: {augmented.Count} 卷", SplitStorageMode.NativeRarMultiVolume);
            }
        }

        string fmt = !string.IsNullOrEmpty(probe.DetectedFormat) ? probe.DetectedFormat : standard.Format;
        return new ReconstructedSplitGroup(standard.PrimaryFile, standard.OrderedVolumes, fmt, standard.IsMultiVolume, false,
            $"单卷识别 ({fmt.ToUpperInvariant()})",
            standard.IsMultiVolume ? InferStorageModeFromStandard(standard) : SplitStorageMode.SingleStandalone);
    }

    private static SplitStorageMode InferStorageModeFromStandard(SplitVolumeGroup group)
    {
        if (!group.IsMultiVolume || group.OrderedVolumes.Count <= 1) return SplitStorageMode.SingleStandalone;
        if (string.Equals(group.Format, "rar", StringComparison.OrdinalIgnoreCase))
            return group.OrderedVolumes[0].EndsWith(".001", StringComparison.OrdinalIgnoreCase) ? SplitStorageMode.RawByteSlice : SplitStorageMode.NativeRarMultiVolume;
        if (string.Equals(group.Format, "zip", StringComparison.OrdinalIgnoreCase))
        {
            bool hasZPart = group.OrderedVolumes.Any(p => { string ext = Path.GetExtension(p).TrimStart('.').ToLowerInvariant(); return ext.Length >= 3 && ext[0] == 'z' && ext[1..].All(char.IsDigit); });
            return hasZPart ? SplitStorageMode.PkwareZipMultiDisk : SplitStorageMode.RawByteSlice;
        }
        return SplitStorageMode.RawByteSlice;
    }

    /// <summary>
    /// Suggests corrected clean filename for obfuscated / disguised split or archive filenames
    /// (e.g. demo.7z001删 -> demo.7z.001, demo.part1.r_a_r.mp4 -> demo.part1.rar, demo.zip_删.txt -> demo.zip).
    /// </summary>
    public static string? SuggestCleanSplitName(string filePath)
    {
        string name = Path.GetFileName(filePath);
        return SplitArchiveNameUtils.ToCanonicalCorrectedSplitFileName(name);
    }
}
