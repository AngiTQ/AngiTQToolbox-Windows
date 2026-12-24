using System.Text.RegularExpressions;

namespace AngiTQToolbox.Core.Archive;

public enum ArchiveSplitFamily
{
    Zip,
    Rar,
    SevenZ,
    GenericNumeric,
    NumberedVideo,
    Other
}

/// <summary>
/// Unified normalization, de-obfuscation, and classification utilities for split archive filenames.
/// 100% synced with Android SplitArchiveNameUtils.kt.
/// </summary>
public static partial class SplitArchiveNameUtils
{
    [GeneratedRegex(@"[\(（\[]?\s*删除?\s*[\)）\]]?")]
    private static partial Regex DeleteObfuscationRegex();

    [GeneratedRegex(@"^(7zip|7z|zipx|zip|rar5|rar)(\d{2,5})$", RegexOptions.IgnoreCase)]
    public static partial Regex NoDotNumericExtRegex();

    [GeneratedRegex(@"^.+?\.(7zip|7z|zipx|zip|rar5|rar|tar|gz|bz2|xz|zst)\.(\d{2,5})$", RegexOptions.IgnoreCase)]
    private static partial Regex CleanDottedNumericEndRegex();

    [GeneratedRegex(@"^.+?\.(7zip|7z|zipx|zip|rar5|rar)(\d{2,5})$", RegexOptions.IgnoreCase)]
    private static partial Regex CleanNoDotNumericEndRegex();

    [GeneratedRegex(@"^.+?[._-]part(\d+)\.(rar5|rar|7zip|7z|zipx|zip|tar|gz)$", RegexOptions.IgnoreCase)]
    private static partial Regex CleanPartEndRegex();

    [GeneratedRegex(@"^.+?\.(z|r|s)(\d{2,3})$", RegexOptions.IgnoreCase)]
    private static partial Regex CleanLetterSplitEndRegex();

    [GeneratedRegex(@"^.+?\.(\d{3,5})$")]
    private static partial Regex CleanGenericNumericEndRegex();

    [GeneratedRegex(@"^.+?\.tar\.(gz|bz2|xz|zst)$", RegexOptions.IgnoreCase)]
    private static partial Regex CleanCompoundTarEndRegex();

    [GeneratedRegex(@"^(mp4|mkv|avi|mov|flv|3gp|wmv|webm|rmvb|mpeg|mpg)(?:_)?(\d+)$", RegexOptions.IgnoreCase)]
    private static partial Regex NumberedVideoExtRegex();

    [GeneratedRegex(@"^(?:\d{3,4}[pi]|[xh]26[45]|\d{2,4}k(?:bps)?|mp[34]|arm\d+|win\d+|x86|sha\d+|crc\d+|utf\d+|hdr\d+|av\d+|aac\d*|ac3|eac3|dts\d*|v\d+(?:\.\d+)?)$", RegexOptions.IgnoreCase)]
    private static partial Regex NonSplitNumericTokenRegex();

    [GeneratedRegex(@"[^a-z0-9]+")]
    private static partial Regex NonAlnumRegex();

    [GeneratedRegex(@"p[^a-z0-9]{0,3}a[^a-z0-9]{0,3}r[^a-z0-9]{0,3}t[^0-9]{0,6}(\d{1,5})", RegexOptions.IgnoreCase)]
    private static partial Regex ObfPartSegmentRegex();

    [GeneratedRegex(@"^(.+?)([_-])p[^a-z0-9]{0,2}a[^a-z0-9]{0,2}r[^a-z0-9]{0,2}t[^0-9]{0,4}(\d{1,5})(?:[^0-9].*)?$", RegexOptions.IgnoreCase)]
    private static partial Regex InlinePartInStemRegex();

    [GeneratedRegex(@"(?:^|[^a-z])(z|r)[^0-9a-z]{0,6}(\d{2,3})(?![0-9])", RegexOptions.IgnoreCase)]
    private static partial Regex ObfLetterZrRegex();

    [GeneratedRegex(@"^[a-z]{1,6}z(\d{2,3})(?:[^0-9].*)?$", RegexOptions.IgnoreCase)]
    private static partial Regex ObfLetterZAlphaPrefixRegex();

    [GeneratedRegex(@"^s(\d{2,3})$", RegexOptions.IgnoreCase)]
    private static partial Regex ObfLetterSStrictRegex();

    [GeneratedRegex(@"^[^a-zA-Z0-9]+$")]
    private static partial Regex PureNoiseSegmentRegex();

    [GeneratedRegex(@"^(.+)\.(\d{3,5})\.([a-zA-Z0-9]{1,8})$")]
    private static partial Regex BareNumericDisguisedRegex();

    private static readonly (string Format, Regex Pattern)[] NoDotObfPatterns =
    [
        ("7zip", new Regex(@"7[^0-9]{0,6}z[^0-9]{0,6}i[^0-9]{0,6}p[^0-9]{0,6}(\d{2,})", RegexOptions.IgnoreCase | RegexOptions.Compiled)),
        ("7z", new Regex(@"7[^0-9]{0,6}z[^0-9]{0,6}(\d{2,})", RegexOptions.IgnoreCase | RegexOptions.Compiled)),
        ("zipx", new Regex(@"(?<![gb])z[^0-9]{0,4}i[^0-9]{0,4}p[^0-9]{0,4}x[^0-9]{0,6}(\d{2,})", RegexOptions.IgnoreCase | RegexOptions.Compiled)),
        ("zip", new Regex(@"(?<![gb])z[^0-9]{0,4}i[^0-9]{0,4}p[^0-9]{0,6}(\d{2,})", RegexOptions.IgnoreCase | RegexOptions.Compiled)),
        ("rar5", new Regex(@"r[^0-9]{0,4}a[^0-9]{0,4}r[^0-9]{0,2}5[^0-9]{0,4}(\d{2,})", RegexOptions.IgnoreCase | RegexOptions.Compiled)),
        ("rar", new Regex(@"r[^0-9]{0,4}a[^0-9]{0,4}r[^0-9]{0,6}(\d{2,})", RegexOptions.IgnoreCase | RegexOptions.Compiled)),
    ];

    private static readonly HashSet<string> CleanStandardArchiveExts = new(StringComparer.OrdinalIgnoreCase)
    {
        "zip", "zipx", "rar", "rar5", "7z", "7zip",
        "tar", "tgz", "gz", "tbz", "tbz2", "bz2", "txz", "xz", "tzst", "zstd", "zst"
    };

    private static readonly HashSet<string> CoreArchiveTokens = new(StringComparer.OrdinalIgnoreCase)
    {
        "7zip", "7z", "zipx", "zip", "rar5", "rar"
    };

    private static readonly HashSet<string> StreamArchiveTokens = new(StringComparer.OrdinalIgnoreCase)
    {
        "tar", "gz", "bz2", "xz", "zst"
    };

    private static readonly HashSet<string> ProtectedNonArchiveWords = new(StringComparer.OrdinalIgnoreCase)
    {
        "gzip", "bzip", "bzip2", "lzma", "unzip", "zipper", "zipped",
        "library", "temporary", "contrary", "arbitrary", "literary",
        "honorary", "itinerary", "rarity", "rare", "rarely", "primary",
        "summary", "binary", "dictionary", "ordinary", "necessary", "military"
    };

    private static readonly HashSet<string> SidecarMetaExts = new(StringComparer.OrdinalIgnoreCase)
    {
        "sha1", "sha256", "sha512", "md5", "crc", "crc32", "sfv",
        "sig", "asc", "gpg", "par", "par2", "torrent", "nfo",
        "json", "xml", "yaml", "yml", "ini", "cfg", "conf", "log"
    };

    private static readonly HashSet<string> SafeRealMediaOrDocExts = new(StringComparer.OrdinalIgnoreCase)
    {
        "jpg", "jpeg", "png", "gif", "webp", "bmp", "ico", "tif", "tiff", "heic", "heif", "avif", "svg", "raw", "dng",
        "mp4", "mkv", "avi", "mov", "flv", "wmv", "webm", "m4v", "3gp", "ts", "mts", "m2ts", "rmvb", "mpg", "mpeg",
        "mp3", "wav", "flac", "aac", "m4a", "ogg", "opus", "wma", "amr", "mid", "midi",
        "pdf", "txt", "md", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "epub", "csv", "rtf",
        "apk", "apks", "xapk", "apkm", "aab", "exe", "msi", "dmg", "iso", "img",
        "html", "htm", "css", "js", "jsx", "tsx", "kt", "java", "py", "c", "cpp", "h", "hpp", "go", "rs", "sh",
        "db", "sqlite", "sqlite3", "dex", "so", "jar", "aar", "ttf", "otf", "woff", "woff2",
        "srt", "ass", "ssa", "vtt", "lrc",
        "sha1", "sha256", "sha512", "md5", "crc", "crc32", "sfv", "sig", "asc", "gpg", "par", "par2", "torrent", "nfo",
        "json", "xml", "yaml", "yml", "ini", "cfg", "conf", "log"
    };

    private static bool IsProtectedWord(string lower)
    {
        if (ProtectedNonArchiveWords.Contains(lower)) return true;
        foreach (string w in ProtectedNonArchiveWords)
        {
            if (w.Length >= 5 && lower.Contains(w, StringComparison.Ordinal)) return true;
        }
        return false;
    }

    private static bool IsLikelyFourDigitYear(string digits) =>
        digits.Length == 4 && int.TryParse(digits, out int num) && num is >= 1900 and <= 2099;

    private static string? ParseArchiveFormatToken(string raw, bool allowTarAndStream, bool allowLooseAlpha)
    {
        if (string.IsNullOrEmpty(raw)) return null;
        string lower = raw.ToLowerInvariant();
        if (CoreArchiveTokens.Contains(lower)) return lower;
        if (allowTarAndStream && StreamArchiveTokens.Contains(lower)) return lower;
        if (IsProtectedWord(lower)) return null;

        string noDel = DeleteObfuscationRegex().Replace(raw, "").ToLowerInvariant();
        if (CoreArchiveTokens.Contains(noDel)) return noDel;
        if (allowTarAndStream && StreamArchiveTokens.Contains(noDel)) return noDel;

        string alnum = new string(noDel.Where(c => (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')).ToArray());
        if (alnum.Length == 0 || IsProtectedWord(alnum)) return null;
        if (CoreArchiveTokens.Contains(alnum)) return alnum;
        if (allowTarAndStream && StreamArchiveTokens.Contains(alnum)) return alnum;

        foreach (string tok in NonAlnumRegex().Split(noDel))
        {
            if (tok.Length == 0) continue;
            if (CoreArchiveTokens.Contains(tok)) return tok;
            if (allowTarAndStream && StreamArchiveTokens.Contains(tok)) return tok;
        }

        bool isPureAsciiLetters = raw.All(c => (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z'));
        if (isPureAsciiLetters && !allowLooseAlpha) return null;

        if (alnum.Contains("7zip", StringComparison.Ordinal)) return "7zip";
        if (alnum.Contains("7z", StringComparison.Ordinal) || Regex.IsMatch(alnum, @"7[a-z]{1,4}z")) return "7z";
        if (alnum.Contains("zipx", StringComparison.Ordinal)) return "zipx";
        if ((alnum.Contains("zip", StringComparison.Ordinal) && !alnum.Contains("gzip", StringComparison.Ordinal) && !alnum.Contains("bzip", StringComparison.Ordinal)) ||
            Regex.IsMatch(alnum, @"z[0-9]{1,2}i[0-9]{1,2}p"))
            return "zip";
        if (alnum.Contains("rar5", StringComparison.Ordinal)) return "rar5";
        if (alnum.Contains("rar", StringComparison.Ordinal) || Regex.IsMatch(alnum, @"r[0-9]{1,2}a[0-9]{1,2}r")) return "rar";

        return null;
    }

    private static string? ExtractCanonicalVolumeDigits(string fullDigits, int minDigits)
    {
        if (fullDigits.Length < minDigits) return null;
        if (fullDigits.Length <= 5) return fullDigits;
        int leadingZeros = 0;
        while (leadingZeros < fullDigits.Length && fullDigits[leadingZeros] == '0') leadingZeros++;
        if (leadingZeros >= 5) return null;
        int inferredWidth = leadingZeros > 0 ? Math.Max(3, leadingZeros + 1) : 3;
        return fullDigits[..inferredWidth];
    }

    private static (string Format, string Digits)? ParseNoDotNumericSegment(string raw)
    {
        if (string.IsNullOrEmpty(raw)) return null;
        string cleaned = DeleteObfuscationRegex().Replace(raw, "").ToLowerInvariant();
        if (IsProtectedWord(cleaned)) return null;

        foreach (var (fmt, regex) in NoDotObfPatterns)
        {
            var m = regex.Match(cleaned);
            if (!m.Success) continue;
            string rawDigits = m.Groups[1].Value;
            if (fmt == "rar" && rawDigits.StartsWith('5') && m.Value.StartsWith("rar5", StringComparison.OrdinalIgnoreCase) && rawDigits.Length == 1)
                continue;
            string? digits = ExtractCanonicalVolumeDigits(rawDigits, minDigits: 2);
            if (digits != null) return (fmt, digits);
        }
        return null;
    }

    private static string? ParseNumericVolumeSegment(string raw, int minDigits)
    {
        if (string.IsNullOrEmpty(raw)) return null;
        string cleaned = DeleteObfuscationRegex().Replace(raw, "");
        if (NonSplitNumericTokenRegex().IsMatch(cleaned)) return null;
        var m = Regex.Match(cleaned, $@"(\d{{{minDigits},}})");
        return m.Success ? ExtractCanonicalVolumeDigits(m.Groups[1].Value, minDigits) : null;
    }

    private static (string Letter, string Digits)? ParseLetterSplitSegment(string raw, bool hasTrailingSegments)
    {
        if (string.IsNullOrEmpty(raw)) return null;
        string lower = DeleteObfuscationRegex().Replace(raw, "").ToLowerInvariant();
        if (Regex.IsMatch(lower, @"^s\d{2}e\d{2}", RegexOptions.IgnoreCase)) return null;
        if (NonSplitNumericTokenRegex().IsMatch(lower)) return null;

        if (!hasTrailingSegments)
        {
            var sMatch = ObfLetterSStrictRegex().Match(lower);
            if (sMatch.Success) return ("s", sMatch.Groups[1].Value);
        }

        var zr = ObfLetterZrRegex().Match(lower);
        if (zr.Success) return (zr.Groups[1].Value.ToLowerInvariant(), zr.Groups[2].Value);

        var zAlpha = ObfLetterZAlphaPrefixRegex().Match(lower);
        if (zAlpha.Success && !IsProtectedWord(lower)) return ("z", zAlpha.Groups[1].Value);

        return null;
    }

    private static bool HasEarlierSplitStructure(string[] segments, int lastIndexExclusive)
    {
        if (lastIndexExclusive <= 1) return false;
        for (int i = 1; i < lastIndexExclusive; i++)
        {
            string seg = segments[i];
            if (ParseNoDotNumericSegment(seg) != null) return true;
            if (ParseLetterSplitSegment(seg, hasTrailingSegments: true) != null) return true;
            if (i + 1 < lastIndexExclusive)
            {
                string? fmt = ParseArchiveFormatToken(seg, allowTarAndStream: true, allowLooseAlpha: true);
                if (fmt != null && ParseNumericVolumeSegment(segments[i + 1], 2) != null) return true;
                if (ObfPartSegmentRegex().IsMatch(DeleteObfuscationRegex().Replace(seg, "")) &&
                    ParseArchiveFormatToken(segments[i + 1], allowTarAndStream: true, allowLooseAlpha: true) != null)
                    return true;
            }
        }
        return false;
    }

    private static bool IsAlreadyCleanFilename(string fileName, string[] segments)
    {
        if (segments.Length < 2) return true;
        string last = segments[^1].ToLowerInvariant();
        if (NumberedVideoExtRegex().IsMatch(last)) return true;
        if (CleanCompoundTarEndRegex().IsMatch(fileName)) return true;

        if (CleanDottedNumericEndRegex().IsMatch(fileName) ||
            CleanNoDotNumericEndRegex().IsMatch(fileName) ||
            CleanPartEndRegex().IsMatch(fileName) ||
            CleanLetterSplitEndRegex().IsMatch(fileName) ||
            CleanGenericNumericEndRegex().IsMatch(fileName))
        {
            if (CleanGenericNumericEndRegex().IsMatch(fileName))
            {
                string prev = segments[^2];
                string? prevFmt = ParseArchiveFormatToken(prev, allowTarAndStream: true, allowLooseAlpha: true);
                if (prevFmt != null && !prev.Equals(prevFmt, StringComparison.OrdinalIgnoreCase)) return false;
                if (segments.Length >= 3 && PureNoiseSegmentRegex().IsMatch(prev) &&
                    ParseArchiveFormatToken(segments[^3], allowTarAndStream: true, allowLooseAlpha: true) != null)
                    return false;
                if (segments.Length >= 3 && segments[^3].Equals("7", StringComparison.OrdinalIgnoreCase) &&
                    DeleteObfuscationRegex().Replace(prev, "").Equals("z", StringComparison.OrdinalIgnoreCase))
                    return false;
                if (ParseNoDotNumericSegment(prev) != null ||
                    ParseLetterSplitSegment(prev, hasTrailingSegments: true) != null ||
                    (Regex.IsMatch(prev, @"^0\d{2,4}$") && !last.StartsWith('0')) ||
                    (segments.Length >= 3 && ParseArchiveFormatToken(segments[^3], allowTarAndStream: true, allowLooseAlpha: true) != null && ParseNumericVolumeSegment(prev, 2) != null))
                    return false;
            }
            return true;
        }

        if (CleanStandardArchiveExts.Contains(last))
        {
            if (!HasEarlierSplitStructure(segments, segments.Length - 1))
            {
                string prev = segments[^2];
                if (segments.Length >= 3 && ObfPartSegmentRegex().IsMatch(DeleteObfuscationRegex().Replace(prev, "")))
                    return false;
                if (InlinePartInStemRegex().IsMatch(DeleteObfuscationRegex().Replace(prev, "")) &&
                    !Regex.IsMatch(prev, @"^.+?[._-]part\d+$", RegexOptions.IgnoreCase))
                    return false;
                return true;
            }
        }
        return false;
    }

    public static string NormalizeArchiveFileName(string fileName)
    {
        if (string.IsNullOrEmpty(fileName) || !fileName.Contains('.')) return fileName;
        string[] segments = fileName.Split('.');
        if (segments.Length < 2 || segments[0].Length == 0) return fileName;
        if (IsAlreadyCleanFilename(fileName, segments)) return fileName;

        // 1. Part-style splits
        for (int fmtIdx = 1; fmtIdx < segments.Length; fmtIdx++)
        {
            string? fmt = ParseArchiveFormatToken(segments[fmtIdx], allowTarAndStream: true, allowLooseAlpha: true);
            if (fmt == null || fmt is not ("rar5" or "rar" or "7zip" or "7z" or "zipx" or "zip" or "tar" or "gz")) continue;

            if (fmtIdx >= 2)
            {
                string partClean = DeleteObfuscationRegex().Replace(segments[fmtIdx - 1], "");
                var pm = ObfPartSegmentRegex().Match(partClean);
                if (pm.Success)
                {
                    string stem = string.Join(".", segments, 0, fmtIdx - 1);
                    if (stem.Length > 0) return $"{stem}.part{pm.Groups[1].Value}.{fmt}";
                }
            }

            string prevClean = DeleteObfuscationRegex().Replace(segments[fmtIdx - 1], "");
            var im = InlinePartInStemRegex().Match(prevClean);
            if (im.Success)
            {
                string stemTail = im.Groups[1].Value;
                string sep = im.Groups[2].Value;
                string digits = im.Groups[3].Value;
                string prefix = fmtIdx >= 2 ? string.Join(".", segments, 0, fmtIdx - 1) + "." : "";
                if (stemTail.Length > 0) return $"{prefix}{stemTail}{sep}part{digits}.{fmt}";
            }
        }

        // 2. Dotted numeric splits
        for (int fmtIdx = 1; fmtIdx < segments.Length - 1; fmtIdx++)
        {
            string? fmt = ParseArchiveFormatToken(segments[fmtIdx], allowTarAndStream: true, allowLooseAlpha: true);
            if (fmt == null) continue;

            string? nextDigits = ParseNumericVolumeSegment(segments[fmtIdx + 1], 2);
            if (nextDigits != null)
            {
                string stem = string.Join(".", segments, 0, fmtIdx);
                if (stem.Length > 0) return $"{stem}.{fmt}.{nextDigits}";
            }

            if (fmtIdx + 2 < segments.Length && PureNoiseSegmentRegex().IsMatch(segments[fmtIdx + 1]))
            {
                string? skipDigits = ParseNumericVolumeSegment(segments[fmtIdx + 2], 2);
                if (skipDigits != null)
                {
                    string stem = string.Join(".", segments, 0, fmtIdx);
                    if (stem.Length > 0) return $"{stem}.{fmt}.{skipDigits}";
                }
            }
        }

        // 2b. Dot-split 7.z.001 / 7.z001
        for (int i = 1; i < segments.Length - 1; i++)
        {
            if (segments[i].Equals("7", StringComparison.OrdinalIgnoreCase))
            {
                string nextNoDel = DeleteObfuscationRegex().Replace(segments[i + 1], "").ToLowerInvariant();
                if (nextNoDel == "z" && i + 2 < segments.Length)
                {
                    string? digits = ParseNumericVolumeSegment(segments[i + 2], 2);
                    if (digits != null)
                    {
                        string stem = string.Join(".", segments, 0, i);
                        if (stem.Length > 0) return $"{stem}.7z.{digits}";
                    }
                }
                else
                {
                    var zd = Regex.Match(nextNoDel, @"^z[^0-9]{0,4}(\d{2,})");
                    if (zd.Success)
                    {
                        string? digits = ExtractCanonicalVolumeDigits(zd.Groups[1].Value, 2);
                        string stem = string.Join(".", segments, 0, i);
                        if (stem.Length > 0 && digits != null) return $"{stem}.7z{digits}";
                    }
                }
            }
        }

        // 3. No-dot numeric splits (123.7z001删, 123.7abcz001)
        for (int idx = 1; idx < segments.Length; idx++)
        {
            var parsed = ParseNoDotNumericSegment(segments[idx]);
            if (parsed != null)
            {
                string stem = string.Join(".", segments, 0, idx);
                if (stem.Length > 0) return $"{stem}.{parsed.Value.Format}{parsed.Value.Digits}";
            }
        }

        // 4. Letter splits (z01, r00, s01)
        for (int idx = 1; idx < segments.Length; idx++)
        {
            var parsed = ParseLetterSplitSegment(segments[idx], hasTrailingSegments: idx < segments.Length - 1);
            if (parsed != null)
            {
                string stem = string.Join(".", segments, 0, idx);
                if (stem.Length > 0) return $"{stem}.{parsed.Value.Letter}{parsed.Value.Digits}";
            }
        }

        // 5. Obfuscated standard archive suffix (123.zip_删.txt, 123.7_z.mp4, 123.r_a_r.jpg)
        for (int idx = segments.Length - 1; idx >= 1; idx--)
        {
            bool isLast = idx == segments.Length - 1;
            if (!isLast && segments.Length - idx == 2 && SidecarMetaExts.Contains(segments[^1]))
            {
                if (CleanStandardArchiveExts.Contains(segments[idx])) continue;
            }
            string? fmt = ParseArchiveFormatToken(segments[idx], allowTarAndStream: false, allowLooseAlpha: isLast);
            if (fmt != null)
            {
                string stem = string.Join(".", segments, 0, idx);
                if (stem.Length > 0) return $"{stem}.{fmt}";
            }
        }

        // 6. Obfuscated generic bare-numeric splits (123.001删, 123.001!@#, 123.001.bak)
        for (int idx = segments.Length - 1; idx >= 1; idx--)
        {
            string rawSeg = segments[idx];
            string noDelSeg = DeleteObfuscationRegex().Replace(rawSeg, "");
            var bareMatch = Regex.Match(noDelSeg, @"^[^a-zA-Z0-9]{0,6}(\d{3,5})(?![0-9])");
            if (!bareMatch.Success) continue;
            if (NonSplitNumericTokenRegex().IsMatch(noDelSeg)) continue;
            string digits = bareMatch.Groups[1].Value;
            if (IsLikelyFourDigitYear(digits)) continue;

            bool isLast = idx == segments.Length - 1;
            bool isCleanNumeric = rawSeg == digits;
            if (isLast)
            {
                if (isCleanNumeric) continue;
                string stem = string.Join(".", segments, 0, idx);
                if (stem.Length > 0) return $"{stem}.{digits}";
            }
            else
            {
                string lastExt = segments[^1].ToLowerInvariant();
                if (isCleanNumeric && SafeRealMediaOrDocExts.Contains(lastExt)) continue;
                string stem = string.Join(".", segments, 0, idx);
                if (stem.Length > 0) return $"{stem}.{digits}";
            }
        }

        return fileName;
    }

    public static string ToCanonicalDottedArchiveName(string fileName)
    {
        string normalized = NormalizeArchiveFileName(fileName);
        int dot = normalized.LastIndexOf('.');
        if (dot <= 0 || dot >= normalized.Length - 1) return normalized;
        string ext = normalized[(dot + 1)..];
        var m = NoDotNumericExtRegex().Match(ext);
        if (m.Success)
        {
            string stem = normalized[..dot];
            return $"{stem}.{m.Groups[1].Value.ToLowerInvariant()}.{m.Groups[2].Value}";
        }
        return normalized;
    }

    public static string? ToCanonicalCorrectedSplitFileName(string fileName)
    {
        string normalized = NormalizeArchiveFileName(fileName);
        string canonical = ToCanonicalDottedArchiveName(normalized);
        bool isRecognized = IsSplitArchiveFileName(normalized) || !string.Equals(normalized, fileName, StringComparison.Ordinal);
        if (!isRecognized) return null;
        return !string.Equals(canonical, fileName, StringComparison.Ordinal) ? canonical : null;
    }

    public static string GetNormalizedExtension(string fileName)
    {
        string normalized = NormalizeArchiveFileName(fileName);
        int dot = normalized.LastIndexOf('.');
        return (dot > 0 && dot < normalized.Length - 1) ? normalized[(dot + 1)..].ToLowerInvariant() : string.Empty;
    }

    public static string GetNormalizedNameWithoutExtension(string fileName)
    {
        string normalized = NormalizeArchiveFileName(fileName);
        int dot = normalized.LastIndexOf('.');
        return dot > 0 ? normalized[..dot] : normalized;
    }

    public static bool IsByteSliceSplitPart(string fileName)
    {
        string ext = GetNormalizedExtension(fileName);
        return Regex.IsMatch(ext, @"^\d{2,5}$") || NoDotNumericExtRegex().IsMatch(ext);
    }

    public static bool Is7zNumericSplitName(string fileName)
    {
        string normLower = NormalizeArchiveFileName(fileName).ToLowerInvariant();
        string ext = GetNormalizedExtension(fileName);
        return Regex.IsMatch(ext, @"^(7zip|7z)\d{2,5}$") ||
               (Regex.IsMatch(ext, @"^\d{2,5}$") && (normLower.Contains(".7z.", StringComparison.Ordinal) || normLower.Contains(".7zip.", StringComparison.Ordinal)));
    }

    public static bool IsZipNumericSplitName(string fileName)
    {
        string normLower = NormalizeArchiveFileName(fileName).ToLowerInvariant();
        string ext = GetNormalizedExtension(fileName);
        return Regex.IsMatch(ext, @"^(zipx|zip)\d{2,5}$") ||
               (Regex.IsMatch(ext, @"^\d{2,5}$") && (normLower.Contains(".zip.", StringComparison.Ordinal) || normLower.Contains(".zipx.", StringComparison.Ordinal)));
    }

    public static bool IsRarNumericSplitName(string fileName)
    {
        string normLower = NormalizeArchiveFileName(fileName).ToLowerInvariant();
        string ext = GetNormalizedExtension(fileName);
        return Regex.IsMatch(ext, @"^(rar5|rar)\d{2,5}$") ||
               (Regex.IsMatch(ext, @"^\d{2,5}$") && (normLower.Contains(".rar.", StringComparison.Ordinal) || normLower.Contains(".rar5.", StringComparison.Ordinal)));
    }

    public static bool IsSplitArchiveFileName(string fileName)
    {
        string normLower = NormalizeArchiveFileName(fileName).ToLowerInvariant();
        string ext = GetNormalizedExtension(fileName);
        if (Regex.IsMatch(ext, @"^\d{3,5}$")) return true;
        if (Regex.IsMatch(ext, @"^(z|r|s)\d{2,3}$")) return true;
        if (NoDotNumericExtRegex().IsMatch(ext)) return true;
        if (Regex.IsMatch(normLower, @".*[._-]part\d+\.(rar5|rar|7zip|7z|zipx|zip|tar|gz)$")) return true;
        if (Regex.IsMatch(normLower, @".*\.(rar5|rar|7zip|7z|zipx|zip|tar|gz|bz2|xz|zst)\.\d{2,5}$")) return true;
        return false;
    }

    public static (string Stem, string Digits, string TrailingExt)? ParseBareNumericDisguisedName(string fileName)
    {
        var m = BareNumericDisguisedRegex().Match(fileName);
        if (!m.Success) return null;
        string stem = m.Groups[1].Value;
        string digits = m.Groups[2].Value;
        string ext = m.Groups[3].Value.ToLowerInvariant();
        if (IsLikelyFourDigitYear(digits)) return null;
        string stemLower = stem.ToLowerInvariant();
        if (stemLower.EndsWith(".7z", StringComparison.Ordinal) ||
            stemLower.EndsWith(".zip", StringComparison.Ordinal) ||
            stemLower.EndsWith(".rar", StringComparison.Ordinal))
            return null;
        return (stem, digits, ext);
    }

    public static int GetSplitSequenceNumber(string fileName)
    {
        string norm = ToCanonicalDottedArchiveName(fileName);
        string lower = norm.ToLowerInvariant();
        var pm = Regex.Match(lower, @"[._-]part(\d+)\.(rar5|rar|7zip|7z|zipx|zip|tar|gz)$");
        if (pm.Success && int.TryParse(pm.Groups[1].Value, out int p)) return p;
        var nm = Regex.Match(lower, @"\.(\d{2,5})$");
        if (nm.Success && int.TryParse(nm.Groups[1].Value, out int n)) return n;
        var zm = Regex.Match(lower, @"\.z(\d{2,3})$");
        if (zm.Success && int.TryParse(zm.Groups[1].Value, out int z)) return z;
        var rm = Regex.Match(lower, @"\.r(\d{2,3})$");
        if (rm.Success && int.TryParse(rm.Groups[1].Value, out int r)) return r + 2; // .rar is 1, .r00 is 2
        if (lower.EndsWith(".zip", StringComparison.Ordinal)) return int.MaxValue - 1; // PKWare final disk
        if (lower.EndsWith(".rar", StringComparison.Ordinal)) return 1;
        return int.MaxValue;
    }
}
