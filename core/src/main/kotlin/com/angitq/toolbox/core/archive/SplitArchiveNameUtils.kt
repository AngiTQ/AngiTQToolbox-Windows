package com.angitq.toolbox.core.archive

import java.io.File
import java.util.Locale

/**
 * Unified normalization, de-obfuscation, and classification utilities for split archive filenames.
 *
 * Handles arbitrary obfuscation injected into archive/split suffixes — including extra letters,
 * digits, symbols, brackets, Chinese words ("删"/"删除", etc.), and extra trailing decoy extensions
 * (e.g. `.mp4`, `.txt`, `.jpg`, `.bak`, `.123`) across 7z, ZIP, RAR, and generic numeric splits:
 * - `123.7z001删`, `123.删除7z001`, `123.7删除z001`, `123.7z001abc`, `123.7z001!@#`,
 *   `123.7z001_123`, `123.7z001(2)`, `123.7z001.mp4`, `123.7z.001.txt`, `123.7-z_001!@#.jpg`,
 *   `123.7abcz001`, `123.abc7z001`, `123.7zabc001`
 * - `123.zip001!@#.mp4`, `123.z_i_p.001_abc.txt`, `123.z01_abc.mp4`, `123.z-01!@#`, `123.zip_删.txt`
 * - `123.part1.rar!@#.mp4`, `123.part02_abc.r_a_r.txt`, `123.abcpart2.r删除ar.jpg`,
 *   `123.r00_abc.mp4`, `123.rar_abc.mp4`, `123.rar001_xyz.txt`
 * - `123.001删`, `123.001!@#`, `123.001_abc.txt`, `123.001.bak`
 *
 * Base filename stems (including dots or "删"/"删除" inside the stem) are strictly preserved,
 * and ordinary non-archive files (`photo.jpg`, `IMG.001.jpg`, `movie.2025.mp4`, `movie.1080p.mkv`,
 * `my.library.txt`, `notes.part1.txt`, `123.rar5`, `video.mp41`) are never altered.
 */
object SplitArchiveNameUtils {

    private val DELETE_OBFUSCATION_REGEX = Regex("""[\(（\[]?\s*删除?\s*[\)）\]]?""")

    // Put longer prefixes (rar5, 7zip, zipx) before shorter prefixes (rar, 7z, zip)
    val NO_DOT_NUMERIC_EXT_REGEX = Regex("""^(7zip|7z|zipx|zip|rar5|rar)(\d{2,5})$""", RegexOption.IGNORE_CASE)
    private val CLEAN_DOTTED_NUMERIC_END_REGEX = Regex(
        """^.+?\.(7zip|7z|zipx|zip|rar5|rar|tar|gz|bz2|xz|zst)\.(\d{2,5})$""",
        RegexOption.IGNORE_CASE
    )
    private val CLEAN_NO_DOT_NUMERIC_END_REGEX = Regex(
        """^.+?\.(7zip|7z|zipx|zip|rar5|rar)(\d{2,5})$""",
        RegexOption.IGNORE_CASE
    )
    private val CLEAN_PART_END_REGEX = Regex(
        """^.+?[._-]part(\d+)\.(rar5|rar|7zip|7z|zipx|zip|tar|gz)$""",
        RegexOption.IGNORE_CASE
    )
    private val CLEAN_LETTER_SPLIT_END_REGEX = Regex(
        """^.+?\.(z|r|s)(\d{2,3})$""",
        RegexOption.IGNORE_CASE
    )
    private val CLEAN_GENERIC_NUMERIC_END_REGEX = Regex("""^.+?\.(\d{3,5})$""")
    private val CLEAN_COMPOUND_TAR_END_REGEX = Regex(
        """^.+?\.tar\.(gz|bz2|xz|zst)$""",
        RegexOption.IGNORE_CASE
    )
    private val CLEAN_STANDARD_ARCHIVE_EXTS = setOf(
        "zip", "zipx", "rar", "rar5", "7z", "7zip",
        "tar", "tgz", "gz", "gzip", "tbz", "tbz2", "bz2", "bzip2", "txz", "xz",
        "tzst", "zstd", "zst", "wim", "swm", "esd", "cab", "iso", "cpio", "rpm", "deb"
    )

    private val NUMBERED_VIDEO_EXT_REGEX = Regex(
        """^(mp4|mkv|avi|mov|flv|3gp|wmv|webm|rmvb|mpeg|mpg)(?:_)?(\d+)$""",
        RegexOption.IGNORE_CASE
    )

    // Protected real words / extensions that contain "rar" or "zip" as substrings
    private val PROTECTED_NON_ARCHIVE_WORDS = setOf(
        "gzip", "bzip", "bzip2", "lzma", "unzip", "zipper", "zipped",
        "library", "temporary", "contrary", "arbitrary", "literary",
        "honorary", "itinerary", "rarity", "rare", "rarely", "primary",
        "summary", "binary", "dictionary", "ordinary", "necessary", "military"
    )

    // Sidecar checksum/metadata extensions that legitimately trail a single archive (e.g. app.zip.sha256)
    private val SIDECAR_META_EXTS = setOf(
        "sha1", "sha256", "sha512", "md5", "crc", "crc32", "sfv",
        "sig", "asc", "gpg", "par", "par2", "torrent", "nfo",
        "json", "xml", "yaml", "yml", "ini", "cfg", "conf", "log"
    )

    // Real media/document/app/code extensions that legitimately follow bare numeric segments (e.g. IMG.001.jpg)
    private val SAFE_REAL_MEDIA_OR_DOC_EXTS = setOf(
        "jpg", "jpeg", "png", "gif", "webp", "bmp", "ico", "tif", "tiff", "heic", "heif", "avif", "svg", "raw", "dng",
        "mp4", "mkv", "avi", "mov", "flv", "wmv", "webm", "m4v", "3gp", "ts", "mts", "m2ts", "rmvb", "mpg", "mpeg",
        "mp3", "wav", "flac", "aac", "m4a", "ogg", "opus", "wma", "amr", "mid", "midi",
        "pdf", "txt", "md", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "epub", "csv", "rtf",
        "apk", "apks", "xapk", "apkm", "aab", "exe", "msi", "dmg", "iso", "img",
        "html", "htm", "css", "js", "jsx", "ts", "tsx", "kt", "java", "py", "c", "cpp", "h", "hpp", "go", "rs", "sh",
        "db", "sqlite", "sqlite3", "dex", "so", "jar", "aar", "ttf", "otf", "woff", "woff2",
        "srt", "ass", "ssa", "vtt", "lrc"
    ) + SIDECAR_META_EXTS

    // Common non-split technical tokens containing 3+ digits (e.g. movie.1080p.mkv, file.x264.mp4, song.320k.mp3)
    private val NON_SPLIT_NUMERIC_TOKEN_REGEX = Regex(
        """^(?:\d{3,4}[pi]|[xh]26[45]|\d{2,4}k(?:bps)?|mp[34]|arm\d+|win\d+|x86|sha\d+|crc\d+|utf\d+|hdr\d+|av\d+|aac\d*|ac3|eac3|dts\d*|v\d+(?:\.\d+)?)$""",
        RegexOption.IGNORE_CASE
    )

    private val NON_ALNUM_REGEX = Regex("""[^a-z0-9]+""")

    // No-dot format+digits regexes (longest/most-specific first)
    private val NO_DOT_OBF_PATTERNS: List<Pair<String, Regex>> = listOf(
        "7zip" to Regex("""7[^0-9]{0,6}z[^0-9]{0,6}i[^0-9]{0,6}p[^0-9]{0,6}(\d{2,})""", RegexOption.IGNORE_CASE),
        "7z" to Regex("""7[^0-9]{0,6}z[^0-9]{0,6}(\d{2,})""", RegexOption.IGNORE_CASE),
        "zipx" to Regex("""(?<![gb])z[^0-9]{0,4}i[^0-9]{0,4}p[^0-9]{0,4}x[^0-9]{0,6}(\d{2,})""", RegexOption.IGNORE_CASE),
        "zip" to Regex("""(?<![gb])z[^0-9]{0,4}i[^0-9]{0,4}p[^0-9]{0,6}(\d{2,})""", RegexOption.IGNORE_CASE),
        "rar5" to Regex("""r[^0-9]{0,4}a[^0-9]{0,4}r[^0-9]{0,2}5[^0-9]{0,4}(\d{2,})""", RegexOption.IGNORE_CASE),
        "rar" to Regex("""r[^0-9]{0,4}a[^0-9]{0,4}r[^0-9]{0,6}(\d{2,})""", RegexOption.IGNORE_CASE)
    )

    // Obfuscated "partN" segment regex (matches part1, part01, 删part1, abcpart2, part_01, p_a_r_t1, part1abc, part1删)
    private val OBF_PART_SEGMENT_REGEX = Regex(
        """p[^a-z0-9]{0,3}a[^a-z0-9]{0,3}r[^a-z0-9]{0,3}t[^0-9]{0,6}(\d{1,5})""",
        RegexOption.IGNORE_CASE
    )

    // Inline _partN / -partN at the end of a stem segment (e.g. "archive_part01" or "archive-part1删")
    private val INLINE_PART_IN_STEM_REGEX = Regex(
        """^(.+?)([_-])p[^a-z0-9]{0,2}a[^a-z0-9]{0,2}r[^a-z0-9]{0,2}t[^0-9]{0,4}(\d{1,5})(?:[^0-9].*)?$""",
        RegexOption.IGNORE_CASE
    )

    // Letter split regexes: z01, r00, s01 with optional noise around/inside
    // Requires non-ASCII-letter boundary before z/r (so hdr10, ver01, series01 do not false-match)
    private val OBF_LETTER_ZR_REGEX = Regex(
        """(?:^|[^a-z])(z|r)[^0-9a-z]{0,6}(\d{2,3})(?![0-9])""",
        RegexOption.IGNORE_CASE
    )
    private val OBF_LETTER_Z_ALPHA_PREFIX_REGEX = Regex(
        """^[a-z]{1,6}z(\d{2,3})(?:[^0-9].*)?$""",
        RegexOption.IGNORE_CASE
    )
    private val OBF_LETTER_S_STRICT_REGEX = Regex(
        """^s(\d{2,3})$""",
        RegexOption.IGNORE_CASE
    )

    private val PURE_NOISE_SEGMENT_REGEX = Regex("""^[^a-zA-Z0-9]+$""")

    private fun isProtectedWord(lower: String): Boolean {
        return lower in PROTECTED_NON_ARCHIVE_WORDS ||
            PROTECTED_NON_ARCHIVE_WORDS.any { it.length >= 5 && lower.contains(it) }
    }

    private fun isLikelyFourDigitYear(digits: String): Boolean {
        if (digits.length != 4) return false
        val num = digits.toIntOrNull() ?: return false
        return num in 1900..2099
    }

    private fun parseArchiveFormatToken(
        raw: String,
        allowTarAndStream: Boolean,
        allowLooseAlpha: Boolean
    ): String? {
        if (raw.isEmpty()) return null
        val lower = raw.lowercase(Locale.ROOT)
        if (lower in setOf("7zip", "7z", "zipx", "zip", "rar5", "rar")) return lower
        if (allowTarAndStream && lower in setOf("tar", "gz", "bz2", "xz", "zst")) return lower
        if (isProtectedWord(lower)) return null

        val noDel = DELETE_OBFUSCATION_REGEX.replace(raw, "").lowercase(Locale.ROOT)
        if (noDel in setOf("7zip", "7z", "zipx", "zip", "rar5", "rar")) return noDel
        if (allowTarAndStream && noDel in setOf("tar", "gz", "bz2", "xz", "zst")) return noDel

        val alnum = noDel.filter { it in 'a'..'z' || it in '0'..'9' }
        if (alnum.isEmpty() || isProtectedWord(alnum)) return null
        if (alnum in setOf("7zip", "7z", "zipx", "zip", "rar5", "rar")) return alnum
        if (allowTarAndStream && alnum in setOf("tar", "gz", "bz2", "xz", "zst")) return alnum

        // Separator-delimited exact format token (e.g. zip_abc, rar-123, 7z(2), abc_zip_xyz)
        val tokens = NON_ALNUM_REGEX.split(noDel).filter { it.isNotEmpty() }
        for (tok in tokens) {
            if (tok in setOf("7zip", "7z", "zipx", "zip", "rar5", "rar")) return tok
            if (allowTarAndStream && tok in setOf("tar", "gz", "bz2", "xz", "zst")) return tok
        }

        // Reject pure ASCII words when loose alpha matching is disallowed (e.g. my.library.txt)
        val isPureAsciiLetters = raw.all { it in 'a'..'z' || it in 'A'..'Z' }
        if (isPureAsciiLetters && !allowLooseAlpha) return null

        // Substring / interstitial obfuscated matching (e.g. 7zabc, abc7z, 7abcz, zipabc, rarxyz, r1a2r, z1i2p)
        if (alnum.contains("7zip")) return "7zip"
        if (alnum.contains("7z") || Regex("""7[a-z]{1,4}z""").containsMatchIn(alnum)) return "7z"
        if (alnum.contains("zipx")) return "zipx"
        if ((alnum.contains("zip") && !alnum.contains("gzip") && !alnum.contains("bzip")) ||
            Regex("""z[0-9]{1,2}i[0-9]{1,2}p""").containsMatchIn(alnum)
        ) return "zip"
        if (alnum.contains("rar5")) return "rar5"
        if (alnum.contains("rar") || Regex("""r[0-9]{1,2}a[0-9]{1,2}r""").containsMatchIn(alnum)) return "rar"

        return null
    }

    /**
     * Extracts canonical volume digits from a contiguous digit run [fullDigits].
     * Valid canonical byte-slice split numbers are 2..5 digits (typically 3-digit `001`..`999`,
     * or 4-digit `0001`..`9999`). When extra noise digits are appended directly to a volume suffix
     * producing 6+ consecutive digits (e.g. `123.7z.002123`, `123.7z002123`, `123.7z.0002999`),
     * recover the leading volume digits (`002`, `0002`) instead of blindly slicing 5 digits (`00212`).
     */
    private fun extractCanonicalVolumeDigits(fullDigits: String, minDigits: Int): String? {
        if (fullDigits.length < minDigits) return null
        if (fullDigits.length <= 5) return fullDigits
        val leadingZeros = fullDigits.takeWhile { it == '0' }.length
        if (leadingZeros >= 5) return null
        val inferredWidth = if (leadingZeros > 0) maxOf(3, leadingZeros + 1) else 3
        return fullDigits.take(inferredWidth)
    }

    private fun parseNoDotNumericSegment(raw: String): Pair<String, String>? {
        if (raw.isEmpty()) return null
        val cleaned = DELETE_OBFUSCATION_REGEX.replace(raw, "").lowercase(Locale.ROOT)
        if (isProtectedWord(cleaned)) return null

        for ((fmt, regex) in NO_DOT_OBF_PATTERNS) {
            val match = regex.find(cleaned)
            if (match != null) {
                val rawDigits = match.groupValues[1]
                // Guard against rar5 being misinterpreted if regex didn't catch it
                if (fmt == "rar" && rawDigits.startsWith("5") && match.value.lowercase(Locale.ROOT).startsWith("rar5") && rawDigits.length == 1) {
                    continue
                }
                val digits = extractCanonicalVolumeDigits(rawDigits, minDigits = 2) ?: continue
                return fmt to digits
            }
        }
        return null
    }

    private fun parseNumericVolumeSegment(raw: String, minDigits: Int): String? {
        if (raw.isEmpty()) return null
        val cleaned = DELETE_OBFUSCATION_REGEX.replace(raw, "")
        if (NON_SPLIT_NUMERIC_TOKEN_REGEX.matches(cleaned)) return null

        val regex = Regex("""(\d{$minDigits,})""")
        val match = regex.find(cleaned) ?: return null
        return extractCanonicalVolumeDigits(match.groupValues[1], minDigits)
    }

    private fun parseLetterSplitSegment(raw: String, hasTrailingSegments: Boolean): Pair<String, String>? {
        if (raw.isEmpty()) return null
        val noDel = DELETE_OBFUSCATION_REGEX.replace(raw, "")
        val lower = noDel.lowercase(Locale.ROOT)

        // Exclude TV episode patterns like s01e01
        if (Regex("""^s\d{2}e\d{2}""", RegexOption.IGNORE_CASE).containsMatchIn(lower)) return null
        if (NON_SPLIT_NUMERIC_TOKEN_REGEX.matches(lower)) return null

        // Strict s01..s999 only when clean or delete-obfuscated without extra media suffix
        if (!hasTrailingSegments) {
            val sMatch = OBF_LETTER_S_STRICT_REGEX.matchEntire(lower)
            if (sMatch != null) return "s" to sMatch.groupValues[1]
        }

        val zrMatch = OBF_LETTER_ZR_REGEX.find(lower)
        if (zrMatch != null) {
            val letter = zrMatch.groupValues[1].lowercase(Locale.ROOT)
            val digits = zrMatch.groupValues[2]
            return letter to digits
        }

        // Allow pure ASCII prefix only for PKWare z01..z999 (e.g. 123.abcz01)
        val zAlpha = OBF_LETTER_Z_ALPHA_PREFIX_REGEX.matchEntire(lower)
        if (zAlpha != null && !isProtectedWord(lower)) {
            return "z" to zAlpha.groupValues[1]
        }
        return null
    }

    private fun hasEarlierSplitStructure(segments: List<String>, lastIndexExclusive: Int): Boolean {
        if (lastIndexExclusive <= 1) return false
        for (i in 1 until lastIndexExclusive) {
            val seg = segments[i]
            if (parseNoDotNumericSegment(seg) != null) return true
            if (parseLetterSplitSegment(seg, hasTrailingSegments = true) != null) return true
            if (i + 1 < lastIndexExclusive) {
                val fmt = parseArchiveFormatToken(seg, allowTarAndStream = true, allowLooseAlpha = true)
                if (fmt != null && parseNumericVolumeSegment(segments[i + 1], minDigits = 2) != null) return true
                if (OBF_PART_SEGMENT_REGEX.containsMatchIn(DELETE_OBFUSCATION_REGEX.replace(seg, "")) &&
                    parseArchiveFormatToken(segments[i + 1], allowTarAndStream = true, allowLooseAlpha = true) != null
                ) return true
            }
        }
        return false
    }

    private fun isAlreadyCleanFilename(fileName: String, segments: List<String>): Boolean {
        if (segments.size < 2) return true
        val last = segments.last().lowercase(Locale.ROOT)
        // Numbered video splits (video.mp41, video.mp4_1) must stay untouched
        if (NUMBERED_VIDEO_EXT_REGEX.matches(last)) return true
        // Standard compound tar archives (.tar.gz, .tar.xz, ...)
        if (CLEAN_COMPOUND_TAR_END_REGEX.matches(fileName)) return true
        // Clean split suffixes
        if (CLEAN_DOTTED_NUMERIC_END_REGEX.matches(fileName) ||
            CLEAN_NO_DOT_NUMERIC_END_REGEX.matches(fileName) ||
            CLEAN_PART_END_REGEX.matches(fileName) ||
            CLEAN_LETTER_SPLIT_END_REGEX.matches(fileName) ||
            CLEAN_GENERIC_NUMERIC_END_REGEX.matches(fileName)
        ) {
            if (CLEAN_GENERIC_NUMERIC_END_REGEX.matches(fileName)) {
                val prev = segments[segments.size - 2]
                // Not clean if prev is an obfuscated archive format (e.g. 123.删除7z.001, 123.7_z.001)
                val prevFmt = parseArchiveFormatToken(prev, allowTarAndStream = true, allowLooseAlpha = true)
                if (prevFmt != null && !prev.equals(prevFmt, ignoreCase = true)) {
                    return false
                }
                // Not clean if prev is a pure-noise segment between archive format and digits (e.g. 123.7z.删除.001)
                if (segments.size >= 3 && PURE_NOISE_SEGMENT_REGEX.matches(prev) &&
                    parseArchiveFormatToken(segments[segments.size - 3], allowTarAndStream = true, allowLooseAlpha = true) != null
                ) {
                    return false
                }
                // Not clean if dot-split format token precedes digits (e.g. 123.7.z.001)
                if (segments.size >= 3 && segments[segments.size - 3].equals("7", ignoreCase = true) &&
                    DELETE_OBFUSCATION_REGEX.replace(prev, "").equals("z", ignoreCase = true)
                ) {
                    return false
                }
                // Not clean if an earlier split suffix is hiding before trailing decoy digits (e.g. 123.7z001.123, 123.7z.001.123, 123.001.123)
                if (parseNoDotNumericSegment(prev) != null ||
                    parseLetterSplitSegment(prev, hasTrailingSegments = true) != null ||
                    (prev.matches(Regex("^0\\d{2,4}$")) && !last.startsWith('0')) ||
                    (segments.size >= 3 && parseArchiveFormatToken(segments[segments.size - 3], allowTarAndStream = true, allowLooseAlpha = true) != null && parseNumericVolumeSegment(prev, 2) != null)
                ) {
                    return false
                }
            }
            return true
        }
        // Clean standard archive (.zip, .rar, .rar5, .7z, ...) ONLY if no earlier split structure exists (e.g. 123.7z.001.zip is obfuscated!)
        if (last in CLEAN_STANDARD_ARCHIVE_EXTS) {
            if (!hasEarlierSplitStructure(segments, segments.size - 1)) {
                // Also ensure previous segment isn't an obfuscated part token (e.g. 123.abcpart1.rar)
                val prev = segments[segments.size - 2]
                if (segments.size >= 3 && OBF_PART_SEGMENT_REGEX.containsMatchIn(DELETE_OBFUSCATION_REGEX.replace(prev, ""))) {
                    return false
                }
                if (INLINE_PART_IN_STEM_REGEX.matches(DELETE_OBFUSCATION_REGEX.replace(prev, "")) &&
                    !prev.matches(Regex("""^.+?[._-]part\d+$""", RegexOption.IGNORE_CASE))
                ) {
                    return false
                }
                return true
            }
        }
        return false
    }

    /**
     * Normalizes an archive or split-volume filename by stripping arbitrary obfuscation
     * (extra letters, digits, symbols, Chinese words like "删"/"删除", or extra trailing extensions)
     * ONLY from its trailing archive/split suffix. Base filename stems are strictly preserved.
     *
     * Examples:
     * - `123.7z001删` -> `123.7z001`
     * - `123.7z001!@#.mp4` -> `123.7z001`
     * - `123.7-z_001_123.txt` -> `123.7z001`
     * - `123.7z.001.mp4` -> `123.7z.001`
     * - `123.z_i_p.001_abc.txt` -> `123.zip.001`
     * - `123.z01_abc.mp4` -> `123.z01`
     * - `123.part1.r_a_r.txt` -> `123.part1.rar`
     * - `123.r00!@#.mp4` -> `123.r00`
     * - `123.zip_删.txt` -> `123.zip`
     * - `测试删除备份.7z001删` -> `测试删除备份.7z001`
     * - `IMG.001.jpg` -> `IMG.001.jpg` (unchanged)
     * - `movie.2025.mp4` -> `movie.2025.mp4` (unchanged)
     * - `my.library.txt` -> `my.library.txt` (unchanged)
     */
    fun normalizeArchiveFileName(fileName: String): String {
        if (fileName.isEmpty() || !fileName.contains('.')) return fileName
        val segments = fileName.split('.')
        if (segments.size < 2 || segments[0].isEmpty()) return fileName

        if (isAlreadyCleanFilename(fileName, segments)) return fileName

        // 1. Part-style splits: <stem>.<obf_partN>.<obf_fmt>[.<extra>...]
        //    OR <stem>[_-]<obf_partN>.<obf_fmt>[.<extra>...]
        for (fmtIdx in 1 until segments.size) {
            val fmt = parseArchiveFormatToken(
                segments[fmtIdx],
                allowTarAndStream = true,
                allowLooseAlpha = true
            ) ?: continue
            if (fmt !in setOf("rar5", "rar", "7zip", "7z", "zipx", "zip", "tar", "gz")) continue

            // Case 1a: Separate dot-segment for partN (e.g. 123.part01.rar!@#.mp4, 123.abcpart2.r_a_r.txt)
            if (fmtIdx >= 2) {
                val partSegCleaned = DELETE_OBFUSCATION_REGEX.replace(segments[fmtIdx - 1], "")
                val partMatch = OBF_PART_SEGMENT_REGEX.find(partSegCleaned)
                if (partMatch != null) {
                    val digits = partMatch.groupValues[1]
                    val stem = segments.subList(0, fmtIdx - 1).joinToString(".")
                    if (stem.isNotEmpty()) {
                        return "$stem.part$digits.$fmt"
                    }
                }
            }

            // Case 1b: Inline _partN / -partN at the tail of preceding segment (e.g. 123_part01.rar_xyz.mp4)
            val prevSegCleaned = DELETE_OBFUSCATION_REGEX.replace(segments[fmtIdx - 1], "")
            val inlineMatch = INLINE_PART_IN_STEM_REGEX.matchEntire(prevSegCleaned)
            if (inlineMatch != null) {
                val stemTail = inlineMatch.groupValues[1]
                val sep = inlineMatch.groupValues[2]
                val digits = inlineMatch.groupValues[3]
                val stemPrefix = if (fmtIdx >= 2) segments.subList(0, fmtIdx - 1).joinToString(".") + "." else ""
                if (stemTail.isNotEmpty()) {
                    return "$stemPrefix$stemTail${sep}part$digits.$fmt"
                }
            }
        }

        // 2. Dotted numeric archive splits: <stem>.<obf_fmt>[.<noise>].<obf_digits>[.<extra>...]
        for (fmtIdx in 1 until segments.size - 1) {
            val fmt = parseArchiveFormatToken(
                segments[fmtIdx],
                allowTarAndStream = true,
                allowLooseAlpha = true
            ) ?: continue

            // Direct next segment is volume digits (e.g. 123.7z.001.mp4, 123.7_z.001_abc.txt)
            val nextDigits = parseNumericVolumeSegment(segments[fmtIdx + 1], minDigits = 2)
            if (nextDigits != null) {
                val stem = segments.subList(0, fmtIdx).joinToString(".")
                if (stem.isNotEmpty()) {
                    return "$stem.$fmt.$nextDigits"
                }
            }

            // One pure-noise dot segment between format and digits (e.g. 123.7z.删除.001, 123.7z.!@#.001)
            if (fmtIdx + 2 < segments.size && PURE_NOISE_SEGMENT_REGEX.matches(segments[fmtIdx + 1])) {
                val skipDigits = parseNumericVolumeSegment(segments[fmtIdx + 2], minDigits = 2)
                if (skipDigits != null) {
                    val stem = segments.subList(0, fmtIdx).joinToString(".")
                    if (stem.isNotEmpty()) {
                        return "$stem.$fmt.$skipDigits"
                    }
                }
            }
        }

        // 2b. Dot-split format token with numeric volume: e.g. 123.7.z.001, 123.7.z001
        for (i in 1 until segments.size - 1) {
            if (segments[i].equals("7", ignoreCase = true)) {
                val nextNoDel = DELETE_OBFUSCATION_REGEX.replace(segments[i + 1], "").lowercase(Locale.ROOT)
                if (nextNoDel == "z" && i + 2 < segments.size) {
                    val digits = parseNumericVolumeSegment(segments[i + 2], minDigits = 2)
                    if (digits != null) {
                        val stem = segments.subList(0, i).joinToString(".")
                        if (stem.isNotEmpty()) return "$stem.7z.$digits"
                    }
                } else {
                    val zDigits = Regex("""^z[^0-9]{0,4}(\d{2,})""").find(nextNoDel)
                    if (zDigits != null) {
                        val digits = extractCanonicalVolumeDigits(zDigits.groupValues[1], minDigits = 2)
                        val stem = segments.subList(0, i).joinToString(".")
                        if (stem.isNotEmpty() && digits != null) return "$stem.7z$digits"
                    }
                }
            }
        }

        // 3. No-dot numeric archive splits: <stem>.<obf_fmt+digits>[.<extra>...]
        //    (e.g. 123.7z001删, 123.7z001!@#.mp4, 123.7abcz001, 123.abc7z001, 123.zip001_123.txt)
        for (idx in 1 until segments.size) {
            val parsed = parseNoDotNumericSegment(segments[idx])
            if (parsed != null) {
                val (fmt, digits) = parsed
                val stem = segments.subList(0, idx).joinToString(".")
                if (stem.isNotEmpty()) {
                    return "$stem.$fmt$digits"
                }
            }
        }

        // 4. PKWare ZIP / Legacy RAR letter splits: <stem>.<obf_z01|r00|s01>[.<extra>...]
        for (idx in 1 until segments.size) {
            val hasTrailing = idx < segments.size - 1
            val parsed = parseLetterSplitSegment(segments[idx], hasTrailingSegments = hasTrailing)
            if (parsed != null) {
                val (letter, digits) = parsed
                val stem = segments.subList(0, idx).joinToString(".")
                if (stem.isNotEmpty()) {
                    return "$stem.$letter$digits"
                }
            }
        }

        // 5. Obfuscated standard archive suffix (including final volume of PKWare ZIP / first volume of legacy RAR):
        //    e.g. 123.zip_删.txt, 123.zip!@#.mp4, 123.r_a_r.jpg, 123.7_z.mp4, 123.7z.bak, 123.rarabc
        for (idx in segments.size - 1 downTo 1) {
            val isLastSegment = idx == segments.size - 1
            val trailingExts = if (isLastSegment) emptyList() else segments.subList(idx + 1, segments.size)
            // Never strip sidecar checksum/metadata extensions off a clean single archive (e.g. app.zip.sha256)
            if (!isLastSegment && trailingExts.size == 1 && trailingExts[0].lowercase(Locale.ROOT) in SIDECAR_META_EXTS) {
                val segLower = segments[idx].lowercase(Locale.ROOT)
                if (segLower in CLEAN_STANDARD_ARCHIVE_EXTS) continue
            }

            val fmt = parseArchiveFormatToken(
                segments[idx],
                allowTarAndStream = false,
                allowLooseAlpha = isLastSegment
            )
            if (fmt != null) {
                val stem = segments.subList(0, idx).joinToString(".")
                if (stem.isNotEmpty()) {
                    return "$stem.$fmt"
                }
            }
        }

        // 6. Obfuscated generic bare-numeric splits: <stem>.<obf_001>[.<decoy>...]
        //    (e.g. 123.001删, 123.001!@#, 123.001_abc.txt, 123.001.bak, 123.001.123)
        //    Guards: never hijack real media/doc files like IMG.001.jpg, photo.jpg_123!@#.txt, movie.2025.mp4, movie.1080p.mkv!
        for (idx in segments.size - 1 downTo 1) {
            val rawSeg = segments[idx]
            val noDelSeg = DELETE_OBFUSCATION_REGEX.replace(rawSeg, "")
            // For bare-numeric splits without an archive format token, require digits at the start
            // (after optional non-ASCII/symbol noise) so segments like "jpg_123!@#" or "mp4_123" are never misparsed
            val bareMatch = Regex("""^[^a-zA-Z0-9]{0,6}(\d{3,5})(?![0-9])""").find(noDelSeg) ?: continue
            if (NON_SPLIT_NUMERIC_TOKEN_REGEX.matches(noDelSeg)) continue
            val digits = bareMatch.groupValues[1]
            if (isLikelyFourDigitYear(digits)) continue

            val isLastSegment = idx == segments.size - 1
            val isCleanNumericSeg = rawSeg == digits
            if (isLastSegment) {
                if (isCleanNumericSeg) continue // Already clean
                val stem = segments.subList(0, idx).joinToString(".")
                if (stem.isNotEmpty()) return "$stem.$digits"
            } else {
                val trailing = segments.subList(idx + 1, segments.size)
                val lastExt = trailing.last().lowercase(Locale.ROOT)
                // If segment itself is clean bare digits (e.g. IMG.001.jpg, notes.001.txt),
                // ONLY strip trailing extension when it is NOT a real media/doc/code extension
                if (isCleanNumericSeg && lastExt in SAFE_REAL_MEDIA_OR_DOC_EXTS) {
                    continue
                }
                val stem = segments.subList(0, idx).joinToString(".")
                if (stem.isNotEmpty()) return "$stem.$digits"
            }
        }

        return fileName
    }

    /**
     * Converts an obfuscated or non-canonical split/archive filename into its canonical form
     * for one-click extension correction ("一键后缀纠错"):
     * - `123.7z001删` -> `123.7z.001`
     * - `123.7z002` -> `123.7z.002`
     * - `123.7z.001.mp4` -> `123.7z.001`
     * - `123.part1.r_a_r.txt` -> `123.part1.rar`
     * - `123.z01_abc.mp4` -> `123.z01`
     * - `123.r00!@#.txt` -> `123.r00`
     * - `123.7z!@#.mp4` -> `123.7z`
     *
     * Returns `null` if [fileName] is already canonical or is not a split/obfuscated archive.
     */
    fun toCanonicalCorrectedSplitFileName(fileName: String): String? {
        val normalized = normalizeArchiveFileName(fileName)
        val canonical = toCanonicalDottedArchiveName(normalized)
        val isRecognized = isSplitArchiveFileName(normalized) || normalized != fileName
        if (!isRecognized) return null
        return if (canonical != fileName) canonical else null
    }

    /**
     * Converts no-dot numeric splits (`123.7z001`) into canonical dotted form (`123.7z.001`)
     * for consistent cross-variant comparison and renaming.
     */
    fun toCanonicalDottedArchiveName(fileName: String): String {
        val normalized = normalizeArchiveFileName(fileName)
        val dot = normalized.lastIndexOf('.')
        if (dot <= 0 || dot >= normalized.length - 1) return normalized
        val ext = normalized.substring(dot + 1)
        val noDot = NO_DOT_NUMERIC_EXT_REGEX.matchEntire(ext)
        if (noDot != null) {
            val stem = normalized.substring(0, dot)
            val prefix = noDot.groupValues[1].lowercase(Locale.ROOT)
            val digits = noDot.groupValues[2]
            return "$stem.$prefix.$digits"
        }
        return normalized
    }

    /**
     * Compares two archive/split filenames using canonical dotted normalization so that
     * `123.7z001删`, `123.7z001`, `123.7z.001`, and `123.7z.001.mp4` all match equally.
     */
    fun areCanonicalArchiveNamesEqual(nameA: String, nameB: String): Boolean {
        return toCanonicalDottedArchiveName(nameA).equals(
            toCanonicalDottedArchiveName(nameB),
            ignoreCase = true
        )
    }

    fun hasObfuscatedArchiveSuffix(fileName: String): Boolean {
        return normalizeArchiveFileName(fileName) != fileName
    }

    fun getNormalizedExtension(fileName: String): String {
        val normalized = normalizeArchiveFileName(fileName)
        val dot = normalized.lastIndexOf('.')
        return if (dot > 0 && dot < normalized.length - 1) {
            normalized.substring(dot + 1).lowercase(Locale.ROOT)
        } else {
            ""
        }
    }

    fun getNormalizedExtension(file: File): String = getNormalizedExtension(file.name)

    fun getNormalizedNameWithoutExtension(fileName: String): String {
        val normalized = normalizeArchiveFileName(fileName)
        val dot = normalized.lastIndexOf('.')
        return if (dot > 0) normalized.substring(0, dot) else normalized
    }

    fun getNormalizedNameWithoutExtension(file: File): String = getNormalizedNameWithoutExtension(file.name)

    /**
     * Returns true when [fileName] represents a raw byte-slice split volume
     * (`.001`, `.7z.001`, `.7z001`, `.zip.001`, `.zip001`, `.rar.001`, `.rar001`,
     * including any obfuscated variants).
     */
    fun isByteSliceSplitPart(fileName: String): Boolean {
        val normExt = getNormalizedExtension(fileName)
        return normExt.matches(Regex("^\\d{2,5}$")) || NO_DOT_NUMERIC_EXT_REGEX.matches(normExt)
    }

    fun isByteSliceSplitPart(file: File): Boolean = isByteSliceSplitPart(file.name)

    fun isNoDotNumericSplitExt(extLower: String): Boolean = NO_DOT_NUMERIC_EXT_REGEX.matches(extLower)

    fun is7zNumericSplitName(fileName: String): Boolean {
        val normLower = normalizeArchiveFileName(fileName).lowercase(Locale.ROOT)
        val normExt = getNormalizedExtension(fileName)
        return normExt.matches(Regex("^(7zip|7z)\\d{2,5}$")) ||
            (normExt.matches(Regex("^\\d{2,5}$")) && (normLower.contains(".7z.") || normLower.contains(".7zip.")))
    }

    fun isZipNumericSplitName(fileName: String): Boolean {
        val normLower = normalizeArchiveFileName(fileName).lowercase(Locale.ROOT)
        val normExt = getNormalizedExtension(fileName)
        return normExt.matches(Regex("^(zipx|zip)\\d{2,5}$")) ||
            (normExt.matches(Regex("^\\d{2,5}$")) && (normLower.contains(".zip.") || normLower.contains(".zipx.")))
    }

    fun isRarNumericSplitName(fileName: String): Boolean {
        val normLower = normalizeArchiveFileName(fileName).lowercase(Locale.ROOT)
        val normExt = getNormalizedExtension(fileName)
        return normExt.matches(Regex("^(rar5|rar)\\d{2,5}$")) ||
            (normExt.matches(Regex("^\\d{2,5}$")) && (normLower.contains(".rar.") || normLower.contains(".rar5.")))
    }

    fun isSplitArchiveFileName(fileName: String): Boolean {
        val normLower = normalizeArchiveFileName(fileName).lowercase(Locale.ROOT)
        val normExt = getNormalizedExtension(fileName)
        if (normExt.matches(Regex("^\\d{3,5}$"))) return true
        if (normExt.matches(Regex("^(z|r|s)\\d{2,3}$"))) return true
        if (NO_DOT_NUMERIC_EXT_REGEX.matches(normExt)) return true
        if (normLower.matches(Regex(".*[._-]part\\d+\\.(rar5|rar|7zip|7z|zipx|zip|tar|gz)$"))) return true
        if (normLower.matches(Regex(".*\\.(rar5|rar|7zip|7z|zipx|zip|tar|gz|bz2|xz|zst)\\.\\d{2,5}$"))) return true
        return false
    }

    /**
     * Parses a bare-numeric filename disguised with a trailing extension (e.g. `123.001.jpg` -> `("123", "001", "jpg")`).
     * Used by file-aware logic (with magic-byte checks) so real photos like `IMG.001.jpg` are never misclassified.
     */
    fun parseBareNumericDisguisedName(fileName: String): Triple<String, String, String>? {
        val match = Regex("""^(.+)\.(\d{3,5})\.([a-zA-Z0-9]{1,8})$""").matchEntire(fileName) ?: return null
        val stem = match.groupValues[1]
        val digits = match.groupValues[2]
        val trailingExt = match.groupValues[3].lowercase(Locale.ROOT)
        if (isLikelyFourDigitYear(digits)) return null
        // Already a known archive split if stem ends with .7z/.zip/.rar (handled by normalizeArchiveFileName)
        val stemLower = stem.lowercase(Locale.ROOT)
        if (stemLower.endsWith(".7z") || stemLower.endsWith(".zip") || stemLower.endsWith(".rar")) return null
        return Triple(stem, digits, trailingExt)
    }

    fun isArchiveFormatForSplitFamily(fileName: String): ArchiveSplitFamily {
        val normLower = normalizeArchiveFileName(fileName).lowercase(Locale.ROOT)
        val normExt = getNormalizedExtension(fileName)

        val isZip = normExt in listOf("zip", "zipx") ||
            normExt.matches(Regex("^z\\d+$")) ||
            isZipNumericSplitName(fileName) ||
            (normLower.contains("part") && normLower.matches(Regex(".*[._-]part\\d+\\.(zip|zipx)$")))
        if (isZip) return ArchiveSplitFamily.ZIP

        val isRar = normExt in listOf("rar", "rar5") ||
            normExt.matches(Regex("^r\\d+$")) ||
            isRarNumericSplitName(fileName) ||
            (normLower.contains("part") && normLower.matches(Regex(".*[._-]part\\d+\\.(rar|rar5)$")))
        if (isRar) return ArchiveSplitFamily.RAR

        val is7z = normExt in listOf("7z", "7zip") ||
            is7zNumericSplitName(fileName) ||
            (normLower.contains("part") && normLower.matches(Regex(".*[._-]part\\d+\\.(7z|7zip)$")))
        if (is7z) return ArchiveSplitFamily.SEVEN_Z

        if (normExt.matches(Regex("^\\d+$"))) return ArchiveSplitFamily.GENERIC_NUMERIC
        if (NUMBERED_VIDEO_EXT_REGEX.matches(normExt)) return ArchiveSplitFamily.NUMBERED_VIDEO
        return ArchiveSplitFamily.OTHER
    }

    enum class ArchiveSplitFamily {
        ZIP,
        RAR,
        SEVEN_Z,
        GENERIC_NUMERIC,
        NUMBERED_VIDEO,
        OTHER
    }

    /**
     * Checks whether [candidateFile] belongs to the same split-volume family as [targetFile],
     * matching on normalized base clean name and compatible archive split family.
     */
    fun matchesSplitFamily(targetFile: File, candidateFile: File): Boolean {
        val targetBase = ArchiveEngine.getBaseCleanName(targetFile).lowercase(Locale.ROOT)
        val candidateBase = ArchiveEngine.getBaseCleanName(candidateFile).lowercase(Locale.ROOT)
        if (targetBase != candidateBase) return false

        val targetFamily = isArchiveFormatForSplitFamily(targetFile.name)
        val candidateFamily = isArchiveFormatForSplitFamily(candidateFile.name)
        return when (targetFamily) {
            ArchiveSplitFamily.OTHER -> candidateFile.absolutePath == targetFile.absolutePath
            else -> targetFamily == candidateFamily
        }
    }
}
