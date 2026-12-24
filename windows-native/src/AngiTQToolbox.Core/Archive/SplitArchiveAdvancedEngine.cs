using System.Buffers.Binary;
using System.Text.RegularExpressions;

namespace AngiTQToolbox.Core.Archive;

public enum BinarySplitKind
{
    Unknown,
    Rar5Volume,
    Rar4Volume,
    SevenZipHead,
    ZipHead,
    ZipSpanningMarker,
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
    string DiagnosticSummary);

/// <summary>
/// Port of v2.0.11 SplitArchiveBinaryInspector + SplitArchiveTopologyReconstructor +
/// RarCrossPrefixChainMatcher + SplitArchiveBinaryCorrector.
/// Performs binary header inspection, out-of-order/cross-prefix RAR4 &amp; RAR5 volume chaining,
/// and disguised split-extension normalization.
/// </summary>
public static partial class SplitArchiveAdvancedEngine
{
    private static readonly byte[] SigRar5 = [0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x01, 0x00];
    private static readonly byte[] SigRar4 = [0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x00];
    private static readonly byte[] Sig7z   = [0x37, 0x7A, 0xBC, 0xAF, 0x27, 0x1C];
    private static readonly byte[] SigZip  = [0x50, 0x4B, 0x03, 0x04];
    private static readonly byte[] SigZipSpan = [0x50, 0x4B, 0x07, 0x08];
    private static readonly byte[] SigZipEocd = [0x50, 0x4B, 0x05, 0x06];

    [GeneratedRegex(@"^(.+?)\.part(\d+)\.rar(?:\.[a-z0-9]{1,6})?$", RegexOptions.IgnoreCase)]
    private static partial Regex DisguisedPartRarRegex();

    [GeneratedRegex(@"^(.+?)\.(7z|zip|rar|tar|gz|xz)\.(\d{3})(?:\.[a-z0-9]{1,6})?$", RegexOptions.IgnoreCase)]
    private static partial Regex DisguisedNumericSplitRegex();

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

            // RAR5 binary header + VINT main archive header flags & volume number
            if (read >= 16 && span[..8].SequenceEqual(SigRar5))
            {
                var (isVol, volNum) = ParseRar5MainHeader(span);
                bool isFirst = !isVol || volNum == 0;
                return new BinaryVolumeProbe(filePath, BinarySplitKind.Rar5Volume, volNum, isFirst, isVol, size, "rar");
            }

            // RAR4 binary header + MHD flags (offset 10..11)
            if (read >= 20 && span[..7].SequenceEqual(SigRar4))
            {
                // Marker block is 7 bytes; next block at offset 7 is MAIN_HEAD (type 0x73 at offset 9)
                bool isVol = false, isFirst = true;
                if (span[9] == 0x73)
                {
                    ushort flags = BinaryPrimitives.ReadUInt16LittleEndian(span.Slice(10, 2));
                    isVol = (flags & 0x0001) != 0;        // MHD_VOLUME
                    bool newNumbering = (flags & 0x0010) != 0;
                    bool firstFlag = (flags & 0x0100) != 0; // MHD_FIRSTVOLUME
                    isFirst = !isVol || firstFlag || !newNumbering;
                }
                return new BinaryVolumeProbe(filePath, BinarySplitKind.Rar4Volume, null, isFirst, isVol, size, "rar");
            }

            // 7z signature
            if (read >= 6 && span[..6].SequenceEqual(Sig7z))
                return new BinaryVolumeProbe(filePath, BinarySplitKind.SevenZipHead, 1, true, false, size, "7z");

            // ZIP spanning marker PK\x07\x08
            if (read >= 4 && span[..4].SequenceEqual(SigZipSpan))
                return new BinaryVolumeProbe(filePath, BinarySplitKind.ZipSpanningMarker, 1, true, true, size, "zip");

            // Standard ZIP local header
            if (read >= 4 && span[..4].SequenceEqual(SigZip))
                return new BinaryVolumeProbe(filePath, BinarySplitKind.ZipHead, 1, true, false, size, "zip");

            // Check tail for ZIP EOCD (final .zip in PKWare .z01/.z02/.zip)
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
        // After 8-byte signature: 4-byte CRC32, VINT header size, VINT header type (1 = MAIN), VINT header flags, [extra size], VINT archive flags, [VINT volume number]
        int pos = 8 + 4;
        if (!TryReadVint(data, ref pos, out _)) return (false, null); // header size
        if (!TryReadVint(data, ref pos, out ulong hType) || hType != 1) return (false, null);
        if (!TryReadVint(data, ref pos, out ulong hFlags)) return (false, null);
        if ((hFlags & 0x0001) != 0 && !TryReadVint(data, ref pos, out _)) return (false, null); // extra area size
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
    /// Reconstructs split archive topology combining standard name rules with binary probing
    /// and cross-prefix RAR5 volume number chaining.
    /// </summary>
    public static ReconstructedSplitGroup Reconstruct(string filePath)
    {
        var standard = SplitArchiveHelper.ResolveVolumes(filePath);
        if (standard.IsMultiVolume && standard.OrderedVolumes.Count > 1)
        {
            return new ReconstructedSplitGroup(
                standard.PrimaryFile, standard.OrderedVolumes, standard.Format, true, false,
                $"标准多卷识别: {standard.OrderedVolumes.Count} 卷 ({standard.Format.ToUpperInvariant()})");
        }

        // Binary probe for disguised or cross-prefix RAR5 volumes in the same directory
        var probe = ProbeFile(filePath);
        string? dir = Path.GetDirectoryName(filePath);
        if (probe.Kind == BinarySplitKind.Rar5Volume && probe.HasVolumeFlag && !string.IsNullOrEmpty(dir) && Directory.Exists(dir))
        {
            var rar5Peers = new List<BinaryVolumeProbe>();
            foreach (string candidate in Directory.EnumerateFiles(dir))
            {
                var p = ProbeFile(candidate);
                if (p.Kind == BinarySplitKind.Rar5Volume && p.HasVolumeFlag)
                    rar5Peers.Add(p);
            }

            if (rar5Peers.Count > 1)
            {
                var ordered = rar5Peers
                    .OrderBy(p => p.VolumeNumber ?? int.MaxValue)
                    .ThenBy(p => p.FilePath, StringComparer.OrdinalIgnoreCase)
                    .Select(p => p.FilePath)
                    .ToList();

                return new ReconstructedSplitGroup(
                    ordered[0], ordered, "rar", true, true,
                    $"二进制 RAR5 跨前缀分卷重构: {ordered.Count} 卷");
            }
        }

        string fmt = !string.IsNullOrEmpty(probe.DetectedFormat) ? probe.DetectedFormat : standard.Format;
        return new ReconstructedSplitGroup(
            standard.PrimaryFile, standard.OrderedVolumes, fmt, standard.IsMultiVolume, false,
            $"单卷识别 ({fmt.ToUpperInvariant()})");
    }

    /// <summary>
    /// Suggests corrected clean filename if a split volume has a disguised trailing extension (e.g. demo.7z.001.mp4 -> demo.7z.001).
    /// </summary>
    public static string? SuggestCleanSplitName(string filePath)
    {
        string name = Path.GetFileName(filePath);
        var mNum = DisguisedNumericSplitRegex().Match(name);
        if (mNum.Success)
        {
            string expected = $"{mNum.Groups[1].Value}.{mNum.Groups[2].Value}.{mNum.Groups[3].Value}";
            if (!string.Equals(name, expected, StringComparison.OrdinalIgnoreCase))
                return expected;
        }
        var mRar = DisguisedPartRarRegex().Match(name);
        if (mRar.Success)
        {
            string expected = $"{mRar.Groups[1].Value}.part{mRar.Groups[2].Value}.rar";
            if (!string.Equals(name, expected, StringComparison.OrdinalIgnoreCase))
                return expected;
        }
        return null;
    }
}
