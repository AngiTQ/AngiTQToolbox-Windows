using System.Text.RegularExpressions;

namespace AngiTQToolbox.Core.Archive;

public sealed record SplitVolumeGroup(
    string PrimaryFile,
    IReadOnlyList<string> OrderedVolumes,
    string Format,
    bool IsMultiVolume);

public static partial class SplitArchiveHelper
{
    [GeneratedRegex(@"^(.+?)\.(7z|zip|rar|tar|gz|xz|bz2)?\.?(\d{3,4})$", RegexOptions.IgnoreCase)]
    private static partial Regex NumericSplitRegex();

    [GeneratedRegex(@"^(.+?)\.part(\d+)\.rar$", RegexOptions.IgnoreCase)]
    private static partial Regex RarPartRegex();

    [GeneratedRegex(@"^(.+?)\.z(\d{2,3})$", RegexOptions.IgnoreCase)]
    private static partial Regex PkwareZipSplitRegex();

    [GeneratedRegex(@"^(.+?)\.r(\d{2,3})$", RegexOptions.IgnoreCase)]
    private static partial Regex LegacyRarSplitRegex();

    /// <summary>
    /// Returns true if the file is a secondary/continuation split volume (e.g. .002, .part2.rar, .z01, .r00)
    /// so batch decompression automatically skips duplicate continuation parts.
    /// </summary>
    public static bool IsContinuationVolume(string filePath)
    {
        string name = Path.GetFileName(filePath);
        var num = NumericSplitRegex().Match(name);
        if (num.Success && int.TryParse(num.Groups[3].Value, out int n))
            return n > 1;

        var rarPart = RarPartRegex().Match(name);
        if (rarPart.Success && int.TryParse(rarPart.Groups[2].Value, out int p))
            return p > 1;

        if (PkwareZipSplitRegex().IsMatch(name)) return true;
        if (LegacyRarSplitRegex().IsMatch(name)) return true;
        return false;
    }

    /// <summary>
    /// Resolves all sibling volumes belonging to the same split archive in exact ascending byte order.
    /// </summary>
    public static SplitVolumeGroup ResolveVolumes(string filePath)
    {
        string full = Path.GetFullPath(filePath);
        string? dir = Path.GetDirectoryName(full);
        string name = Path.GetFileName(full);
        if (string.IsNullOrEmpty(dir) || !Directory.Exists(dir))
            return new SplitVolumeGroup(full, [full], InferFormat(full), false);

        // 1. Numeric splits: foo.7z.001 / foo.zip.001 / foo.001
        var numMatch = NumericSplitRegex().Match(name);
        if (numMatch.Success)
        {
            string stem = numMatch.Groups[1].Value;
            string midExt = numMatch.Groups[2].Value;
            string prefix = string.IsNullOrEmpty(midExt) ? $"{stem}." : $"{stem}.{midExt}.";
            var siblings = Directory.EnumerateFiles(dir)
                .Select(f => (Path: f, Name: Path.GetFileName(f)))
                .Where(x => x.Name.StartsWith(prefix, StringComparison.OrdinalIgnoreCase))
                .Select(x =>
                {
                    string tail = x.Name[prefix.Length..];
                    return int.TryParse(tail, out int idx) ? (x.Path, Index: idx) : (x.Path, Index: -1);
                })
                .Where(x => x.Index >= 0)
                .OrderBy(x => x.Index)
                .Select(x => x.Path)
                .ToList();

            if (siblings.Count > 1)
            {
                string first = siblings[0];
                string fmt = string.IsNullOrEmpty(midExt) ? InferFormat(first) : midExt.ToLowerInvariant();
                return new SplitVolumeGroup(first, siblings, fmt, true);
            }
        }

        // 2. RAR partN.rar splits
        var rarPart = RarPartRegex().Match(name);
        if (rarPart.Success)
        {
            string stem = rarPart.Groups[1].Value;
            var siblings = Directory.EnumerateFiles(dir)
                .Select(f => (Path: f, M: RarPartRegex().Match(Path.GetFileName(f))))
                .Where(x => x.M.Success && x.M.Groups[1].Value.Equals(stem, StringComparison.OrdinalIgnoreCase))
                .OrderBy(x => int.TryParse(x.M.Groups[2].Value, out int n) ? n : int.MaxValue)
                .Select(x => x.Path)
                .ToList();
            if (siblings.Count > 1)
                return new SplitVolumeGroup(siblings[0], siblings, "rar", true);
        }

        // 3. PKWare split ZIP (.z01/.z02 + .zip)
        if (name.EndsWith(".zip", StringComparison.OrdinalIgnoreCase) || PkwareZipSplitRegex().IsMatch(name))
        {
            string stem = PkwareZipSplitRegex().IsMatch(name)
                ? PkwareZipSplitRegex().Match(name).Groups[1].Value
                : Path.GetFileNameWithoutExtension(name);
            var zParts = Directory.EnumerateFiles(dir)
                .Select(f => (Path: f, M: PkwareZipSplitRegex().Match(Path.GetFileName(f))))
                .Where(x => x.M.Success && x.M.Groups[1].Value.Equals(stem, StringComparison.OrdinalIgnoreCase))
                .OrderBy(x => int.TryParse(x.M.Groups[2].Value, out int n) ? n : int.MaxValue)
                .Select(x => x.Path)
                .ToList();
            string mainZip = Path.Combine(dir, $"{stem}.zip");
            if (zParts.Count > 0 && File.Exists(mainZip))
            {
                zParts.Add(mainZip);
                return new SplitVolumeGroup(mainZip, zParts, "zip", true);
            }
        }

        return new SplitVolumeGroup(full, [full], InferFormat(full), false);
    }

    public static string InferFormat(string filePath)
    {
        var magic = FileDetector.InspectFile(filePath);
        if (magic.IsArchive)
        {
            return magic.EmbeddedArchiveFormat ?? magic.DetectedExt;
        }
        string ext = Path.GetExtension(filePath).TrimStart('.').ToLowerInvariant();
        return ext switch
        {
            "7z" or "zip" or "rar" or "tar" or "gz" or "bz2" or "xz" or "wim" or "cab" or "iso" => ext,
            _ => "auto"
        };
    }

    public static string GetArchiveBaseName(string archivePath)
    {
        string name = Path.GetFileName(archivePath);
        var num = NumericSplitRegex().Match(name);
        if (num.Success) return num.Groups[1].Value;
        var rp = RarPartRegex().Match(name);
        if (rp.Success) return rp.Groups[1].Value;
        return Path.GetFileNameWithoutExtension(name);
    }
}
