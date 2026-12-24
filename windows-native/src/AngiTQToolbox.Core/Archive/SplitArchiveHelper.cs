using System.Text.RegularExpressions;

namespace AngiTQToolbox.Core.Archive;

public sealed record SplitVolumeGroup(
    string PrimaryFile,
    IReadOnlyList<string> OrderedVolumes,
    string Format,
    bool IsMultiVolume);

public static partial class SplitArchiveHelper
{
    [GeneratedRegex(@"^(.+?)\.(7z|zip|rar|tar|gz|xz|bz2|zst|tgz|tbz|tbz2|txz|tzst)?\.?(\d{3,4})$", RegexOptions.IgnoreCase)]
    private static partial Regex NumericSplitRegex();

    [GeneratedRegex(@"^(.+?)\.part(\d+)\.rar$", RegexOptions.IgnoreCase)]
    private static partial Regex RarPartRegex();

    [GeneratedRegex(@"^(.+?)\.z(\d{2,3})$", RegexOptions.IgnoreCase)]
    private static partial Regex PkwareZipSplitRegex();

    [GeneratedRegex(@"^(.+?)\.r(\d{2,3})$", RegexOptions.IgnoreCase)]
    private static partial Regex LegacyRarSplitRegex();

    private static readonly string[] CompoundTarExtensions =
    [
        ".tar.gz", ".tar.bz2", ".tar.xz", ".tar.zst", ".tar.lz4", ".tar.lzma", ".tar.z",
        ".tgz", ".tbz2", ".tbz", ".txz", ".tzst", ".tz"
    ];

    private static readonly string[] StreamExtensions =
    [
        ".gz", ".bz2", ".xz", ".zst", ".lzma", ".lz4"
    ];

    private static readonly string[] SingleArchiveExtensions =
    [
        ".zip", ".7z", ".rar", ".tar", ".iso", ".wim", ".cab", ".arj", ".lzh", ".lha",
        ".cpio", ".rpm", ".deb", ".apk", ".jar", ".xpi", ".epub", ".cbz", ".cbr", ".cb7",
        ".cbt", ".xapk", ".apks", ".apkm", ".dmg", ".vhd", ".vhdx", ".chm", ".nsis", ".msi", ".z"
    ];

    /// <summary>
    /// Returns true if the file is a secondary/continuation split volume (e.g. .002, .part2.rar, .z01, .r00)
    /// so batch decompression automatically skips duplicate continuation parts.
    /// </summary>
    public static bool IsContinuationVolume(string filePath)
    {
        string rawName = Path.GetFileName(filePath);
        string name = SplitArchiveNameUtils.NormalizeArchiveFileName(rawName);

        var num = NumericSplitRegex().Match(name);
        if (num.Success && int.TryParse(num.Groups[3].Value, out int n))
            return n > 1;

        var rarPart = RarPartRegex().Match(name);
        if (rarPart.Success && int.TryParse(rarPart.Groups[2].Value, out int p))
            return p > 1;

        if (PkwareZipSplitRegex().IsMatch(name)) return true;
        if (LegacyRarSplitRegex().IsMatch(name)) return true;

        var bare = SplitArchiveNameUtils.ParseBareNumericDisguisedName(rawName);
        if (bare != null && int.TryParse(bare.Value.Digits, out int bareSeq) && bareSeq > 1) return true;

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

        // 1. Numeric splits: foo.7z.001 / foo.zip.001 / foo.tar.gz.001 / foo.001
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

        // 4. Legacy RAR (.rar + .r00/.r01)
        if (name.EndsWith(".rar", StringComparison.OrdinalIgnoreCase) || LegacyRarSplitRegex().IsMatch(name))
        {
            string stem = LegacyRarSplitRegex().IsMatch(name)
                ? LegacyRarSplitRegex().Match(name).Groups[1].Value
                : Path.GetFileNameWithoutExtension(name);
            var rParts = Directory.EnumerateFiles(dir)
                .Select(f => (Path: f, M: LegacyRarSplitRegex().Match(Path.GetFileName(f))))
                .Where(x => x.M.Success && x.M.Groups[1].Value.Equals(stem, StringComparison.OrdinalIgnoreCase))
                .OrderBy(x => int.TryParse(x.M.Groups[2].Value, out int n) ? n : int.MaxValue)
                .Select(x => x.Path)
                .ToList();
            string mainRar = Path.Combine(dir, $"{stem}.rar");
            if (rParts.Count > 0 && File.Exists(mainRar))
            {
                var ordered = new List<string>(rParts.Count + 1) { mainRar };
                ordered.AddRange(rParts);
                return new SplitVolumeGroup(mainRar, ordered, "rar", true);
            }
        }

        return new SplitVolumeGroup(full, [full], InferFormat(full), false);
    }

    public static string InferFormat(string filePath)
    {
        var magic = FileDetector.InspectFile(filePath);
        if (magic.IsArchive)
            return magic.EmbeddedArchiveFormat ?? magic.DetectedExt;

        string normalized = SplitArchiveNameUtils.NormalizeArchiveFileName(Path.GetFileName(filePath)).ToLowerInvariant();
        if (normalized.EndsWith(".tar.gz") || normalized.EndsWith(".tgz")) return "gz";
        if (normalized.EndsWith(".tar.bz2") || normalized.EndsWith(".tbz") || normalized.EndsWith(".tbz2")) return "bz2";
        if (normalized.EndsWith(".tar.xz") || normalized.EndsWith(".txz")) return "xz";
        if (normalized.EndsWith(".tar.zst") || normalized.EndsWith(".tzst")) return "zst";

        string ext = Path.GetExtension(normalized).TrimStart('.');
        return ext switch
        {
            "7z" or "zip" or "rar" or "tar" or "gz" or "bz2" or "xz" or "zst" or "wim" or "cab" or "iso" => ext,
            _ => "auto"
        };
    }

    public static bool IsCompoundTarArchiveName(string filePath)
    {
        string name = SplitArchiveNameUtils.NormalizeArchiveFileName(Path.GetFileName(filePath));
        // Strip trailing numeric split suffix if present (e.g. demo.tar.gz.001 -> demo.tar.gz)
        name = Regex.Replace(name, @"\.\d{3,4}$", "", RegexOptions.IgnoreCase);
        foreach (string ext in CompoundTarExtensions)
        {
            if (name.EndsWith(ext, StringComparison.OrdinalIgnoreCase))
                return true;
        }
        return false;
    }

    /// <summary>
    /// Computes clean extraction folder name matching Android FileUtils.getArchiveFolderName:
    /// - demo.tar.gz -> demo (NEVER demo.tar!)
    /// - demo.tar.bz2 -> demo
    /// - demo.tar.xz -> demo
    /// - demo.tgz / .tbz2 / .txz -> demo
    /// - demo.tar.gz.001 -> demo
    /// - demo.7z.001 / demo.part1.rar / demo.z01 -> demo
    /// - demo.7z001删 / demo.part1.rar.mp4 -> demo
    /// - report.txt.gz -> report
    /// </summary>
    public static string GetArchiveBaseName(string archivePath)
    {
        string rawName = Path.GetFileName(archivePath);
        if (string.IsNullOrWhiteSpace(rawName)) return "extracted";

        string name = SplitArchiveNameUtils.NormalizeArchiveFileName(rawName).Trim();

        // 1. Strip split suffixes first (handles .part1.rar, .z01, .r00, .7z.001, .tar.gz.001, .001)
        var rp = RarPartRegex().Match(name);
        if (rp.Success)
        {
            name = rp.Groups[1].Value;
        }
        else if (PkwareZipSplitRegex().IsMatch(name))
        {
            name = PkwareZipSplitRegex().Match(name).Groups[1].Value;
        }
        else if (LegacyRarSplitRegex().IsMatch(name))
        {
            name = LegacyRarSplitRegex().Match(name).Groups[1].Value;
        }
        else
        {
            // Strip trailing .001/.002 first so demo.tar.gz.001 becomes demo.tar.gz
            string withoutSeq = Regex.Replace(name, @"\.\d{3,4}$", "", RegexOptions.IgnoreCase);
            if (!withoutSeq.Equals(name, StringComparison.OrdinalIgnoreCase) && !string.IsNullOrWhiteSpace(withoutSeq))
                name = withoutSeq;
            else
            {
                var num = NumericSplitRegex().Match(name);
                if (num.Success)
                    name = num.Groups[1].Value;
            }
        }

        // 2. Strip compound TAR extensions FIRST (.tar.gz, .tar.bz2, .tar.xz, .tgz, .tbz2, .txz, etc.)
        bool strippedCompound = false;
        foreach (string ext in CompoundTarExtensions)
        {
            if (name.EndsWith(ext, StringComparison.OrdinalIgnoreCase) && name.Length > ext.Length)
            {
                name = name[..^ext.Length];
                strippedCompound = true;
                break;
            }
        }

        // 3. Strip single-file stream extensions (.gz, .bz2, .xz, .zst) and any trailing .tar or inner single-file ext
        if (!strippedCompound)
        {
            bool strippedStream = false;
            foreach (string ext in StreamExtensions)
            {
                if (name.EndsWith(ext, StringComparison.OrdinalIgnoreCase) && name.Length > ext.Length)
                {
                    name = name[..^ext.Length];
                    strippedStream = true;
                    break;
                }
            }

            if (strippedStream)
            {
                // e.g. archive.tar -> archive, or test.txt -> test
                if (name.EndsWith(".tar", StringComparison.OrdinalIgnoreCase) && name.Length > 4)
                    name = name[..^4];
                else
                {
                    string innerNoExt = Path.GetFileNameWithoutExtension(name);
                    if (!string.IsNullOrWhiteSpace(innerNoExt))
                        name = innerNoExt;
                }
            }
            else
            {
                // 4. Strip single archive extensions (.zip, .7z, .rar, .tar, .wim, .iso, etc.)
                bool strippedArchive = false;
                foreach (string ext in SingleArchiveExtensions)
                {
                    if (name.EndsWith(ext, StringComparison.OrdinalIgnoreCase) && name.Length > ext.Length)
                    {
                        name = name[..^ext.Length];
                        strippedArchive = true;
                        break;
                    }
                }

                if (!strippedArchive)
                {
                    string noExt = Path.GetFileNameWithoutExtension(name);
                    if (!string.IsNullOrWhiteSpace(noExt))
                        name = noExt;
                }
            }
        }

        // 5. Final guard: never leave a lingering ".tar" tail on the extracted folder name
        if (name.EndsWith(".tar", StringComparison.OrdinalIgnoreCase) && name.Length > 4)
            name = name[..^4];

        name = name.Trim().TrimEnd('.');
        if (string.IsNullOrWhiteSpace(name))
            return "extracted";

        char[] invalid = Path.GetInvalidFileNameChars();
        foreach (char c in invalid)
            name = name.Replace(c, '_');

        return name;
    }
}
