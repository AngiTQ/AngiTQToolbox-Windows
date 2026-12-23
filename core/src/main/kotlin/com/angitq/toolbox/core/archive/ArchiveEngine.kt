package com.angitq.toolbox.core.archive

import com.angitq.toolbox.core.tools.ConflictCheckResult
import com.angitq.toolbox.core.tools.ConflictStrategy
import com.angitq.toolbox.core.tools.FileOperationsEngine
import com.angitq.toolbox.core.tools.MergeStats
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.exception.ZipException
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.AesKeyStrength
import net.lingala.zip4j.model.enums.CompressionLevel
import net.lingala.zip4j.model.enums.CompressionMethod
import net.lingala.zip4j.model.enums.EncryptionMethod
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.charset.Charset
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class ZipDiskInfo(
    val thisDiskNumber: Int,
    val cdStartDiskNumber: Int,
    val isMultiDisk: Boolean
)

data class RenamePlanItem(
    val sourceFile: File,
    val targetName: String,
    val reason: String
)

/**
 * Pure-JVM + Native JNI archive engine for Windows AngiTQ工具箱.
 * Combines 7-Zip 26.06 + bit7z 4.1.0 + UnRAR 7.30 beta 2 (via NativeArchiveBridge)
 * with Zip4j 2.12.0 and the full 6-class binary split-archive inspector/corrector/reconstructor.
 */

enum class ZipSplitMode(val label: String, val desc: String) {
    NUMBERED(".zip.001, .zip.002... (数字分卷)", "7-Zip/bit7z 原生连续分卷，速度极快且兼容 7-Zip/WinRAR"),
    PKWARE(".z01, .z02 ... .zip (PKWare 传统分卷)", "标准跨盘分卷格式，自动调度 Zip4j 引擎打包")
}

enum class ZipEnginePreference(val label: String) {
    NATIVE("高速原生 7-Zip 引擎 (多线程推荐)"),
    ZIP4J("Zip4j 引擎 (备用兼容)")
}

enum class ZipEncryptionMode(val label: String) {
    AES_256("AES-256 (高强度推荐)"),
    ZIP_STANDARD("ZipCrypto (传统兼容)")
}

enum class SplitSizeUnit(val label: String, val multiplier: Long) {
    KB("KB", 1024L),
    MB("MB", 1024L * 1024L),
    GB("GB", 1024L * 1024L * 1024L)
}

object ArchiveEngine {

    private val INVALID_WIN_CHARS = setOf('<', '>', ':', '"', '/', '\\', '|', '?', '*')
    private val RESERVED_WIN_NAMES = setOf(
        "CON", "PRN", "AUX", "NUL",
        "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
        "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9"
    )

    val SUPPORTED_ARCHIVE_EXTS = setOf(
        "7z", "zip", "zipx", "rar", "rar5", "tar", "gz", "tgz", "bz2", "tbz", "tbz2",
        "xz", "txz", "zst", "tzst", "wim", "cab", "iso", "img", "arj", "lzh", "lha",
        "cpio", "rpm", "deb", "chm", "nsis", "xar", "dmg", "udf", "msi", "jar", "cbz", "cbr"
    )

    /**
     * File extensions that may internally contain ZIP/PE/SFX headers but represent dedicated
     * application packages, Windows executables, or Office documents rather than generic archives.
     */
    val NON_ARCHIVE_CONTAINER_EXTS = setOf(
        "apk", "apks", "xapk", "apkm",
        "exe", "msi", "lnk", "ico", "bat", "cmd", "com", "scr",
        "doc", "docx", "docm", "dot", "dotx", "wps", "wpt", "rtf", "odt",
        "xls", "xlsx", "xlsm", "xlsb", "xlt", "xltx", "et", "ett", "ods",
        "ppt", "pptx", "pptm", "pot", "potx", "pps", "ppsx", "dps", "odp"
    )

    /**
     * 100% synced with Android FileManagerArchiveDialogs.kt (10 supported compression formats).
     */
    val SUPPORTED_COMPRESS_FORMATS = listOf(
        "zip", "7z", "tar", "tar.gz", "tar.bz2", "tar.xz", "gz", "bz2", "xz", "wim"
    )

    val STREAM_ONLY_FORMATS = setOf("gz", "bz2", "xz")
    val COMPOUND_TAR_FORMATS = setOf("tar.gz", "tar.bz2", "tar.xz")

    /**
     * Returns true when compressing [sourceFiles] into [format] requires a two-stage TAR + stream pipeline.
     * Matches Android ArchiveTaskManager / FileUtils behavior.
     */
    fun isCompoundTarNeeded(format: String, sourceFiles: List<File>): Boolean {
        val fmt = format.lowercase(Locale.ROOT).trimStart('.')
        if (fmt in COMPOUND_TAR_FORMATS) return true
        if (fmt in STREAM_ONLY_FORMATS) {
            return sourceFiles.size != 1 || sourceFiles.firstOrNull()?.isDirectory == true
        }
        return false
    }

    /**
     * Resolves the final archive output file name matching Android ArchiveTaskManager rules:
     * - Single regular file with gz/bz2/xz keeps original extension (e.g. "report.txt" -> "report.txt.gz").
     * - Multiple files or directory with gz/bz2/xz automatically upgrades to ".tar.gz" / ".tar.bz2" / ".tar.xz".
     * - All other formats append ".$format" without duplicating an already-present extension.
     */
    /**
     * Resolves the default archive base name (without extension), 100% synced with Android:
     * - Single directory: directory name as-is (e.g. "Photos")
     * - Single file: file name without last extension (e.g. "report.pdf" -> "report")
     * - Multiple files/folders: today's compact date "yyyyMMdd" (e.g. "20261216")
     */
    fun resolveDefaultArchiveBaseName(sourceFiles: List<File>, date: Date = Date()): String {
        if (sourceFiles.size == 1) {
            val f = sourceFiles.first()
            return if (f.isDirectory) f.name else f.nameWithoutExtension.ifBlank { f.name }
        }
        return SimpleDateFormat("yyyyMMdd", Locale.getDefault()).format(date)
    }

    /**
     * Returns true if [file] is a secondary (non-first) split volume part such as .002, .part2.rar, .z01, .r00,
     * so batch decompression automatically skips duplicate split parts just like Android FileUtils.isSecondarySplitPart.
     */
    fun isSecondarySplitPart(file: File): Boolean {
        if (!file.isFile) return false
        val parts = findSplitParts(file)
        if (parts.size <= 1) return false
        val first = parts.firstOrNull() ?: return false
        return !first.absolutePath.equals(file.absolutePath, ignoreCase = true)
    }

    /**
     * Detects password-related extraction errors across 7-Zip / bit7z / Zip4j / UnRAR engines.
     */
    const val PASSWORD_CHECK_OK = 0
    const val PASSWORD_CHECK_WRONG = 1
    const val PASSWORD_CHECK_NEED = 2
    const val PASSWORD_CHECK_UNKNOWN = -1

    /**
     * Sub-second zero-merge password pre-check for single or multi-volume 7z/ZIP archives.
     * Catches wrong/missing password at 0% progress without copying 15GB+ split volumes.
     */
    fun verifyArchivePasswordFast(
        parts: List<File>,
        password: String,
        format: String,
        codePage: Int = 0
    ): Int {
        if (!NativeArchiveBridge.isNativeLoaded || parts.isEmpty()) return PASSWORD_CHECK_UNKNOWN
        return try {
            NativeArchiveBridge.verifyArchivePasswordMultiVolumeNative(
                libPath = NativeArchiveBridge.loadedLibraryPath,
                partPaths = parts.map { it.absolutePath }.toTypedArray(),
                password = password,
                formatName = format,
                codePage = codePage
            )
        } catch (_: Throwable) {
            PASSWORD_CHECK_UNKNOWN
        }
    }

    /**
     * Returns true when multi-part ZIP files are raw byte-slices (e.g. `.zip.001/.zip.002/...`
     * starting with `PK\x03\x04` rather than PKWare `.z01/.zip` split marker `PK\x07\x08`),
     * so they can be streamed directly via 64-bit MultiVolumeIStream without merging.
     */
    fun isRawByteSliceZip(parts: List<File>): Boolean {
        if (parts.size <= 1) return false
        val first = parts.first()
        if (!first.exists() || first.length() < 4L) return false
        val hasPkwarePartName = parts.any {
            val lower = SplitArchiveNameUtils.normalizeArchiveFileName(it.name).lowercase(Locale.ROOT)
            Regex("\\.z\\d{2,}$").containsMatchIn(lower)
        }
        if (hasPkwarePartName) return false
        val header = ByteArray(4)
        val read = runCatching {
            first.inputStream().use { it.read(header) }
        }.getOrDefault(0)
        if (read < 4) return false
        return header[0] == 0x50.toByte() &&
            header[1] == 0x4B.toByte() &&
            header[2] == 0x03.toByte() &&
            header[3] == 0x04.toByte()
    }

    private fun extractMultiVolumeStreamNatively(
        parts: List<File>,
        destDir: File,
        password: String,
        format: String,
        codePage: Int,
        onProgress: ((Float, String) -> Unit)?
    ) {
        onProgress?.invoke(0.005f, "正在极速校验分卷密码...")
        when (verifyArchivePasswordFast(parts, password, format, codePage)) {
            PASSWORD_CHECK_WRONG -> throw IllegalStateException("密码错误")
            PASSWORD_CHECK_NEED -> throw IllegalStateException("需要密码")
        }
        val ok = NativeArchiveBridge.decompressMultiVolumeNativeWithCodePage(
            libPath = NativeArchiveBridge.loadedLibraryPath,
            partPaths = parts.map { it.absolutePath }.toTypedArray(),
            destDir = destDir.absolutePath,
            password = password,
            formatName = format,
            codePage = codePage,
            onProgress = onProgress
        )
        if (!ok) {
            throw IllegalStateException("原生零拷贝分卷解压失败")
        }
    }

    fun isPasswordRelatedError(err: Throwable?): Boolean {
        if (err == null) return false
        var cur: Throwable? = err
        val sb = StringBuilder()
        var depth = 0
        while (cur != null && depth++ < 6) {
            cur.message?.let { sb.append(' ').append(it) }
            cur = cur.cause
        }
        val msg = sb.toString().lowercase(Locale.ROOT)
        return msg.contains("wrong password") ||
            msg.contains("password") ||
            msg.contains("encrypted") ||
            msg.contains("密码") ||
            msg.contains("口令") ||
            msg.contains("crc failed") ||
            msg.contains("data error") ||
            msg.contains("wrong_password") ||
            msg.contains("checksum")
    }

    /**
     * Moves a skipped/failed archive (and all of its associated split volume parts) into [targetDir]
     * (e.g. "批量解压失败存档"), avoiding filename collisions and supporting cross-drive fallback.
     */
    fun moveArchiveToDirectory(archiveFile: File, targetDir: File): List<File> {
        if (!targetDir.exists()) targetDir.mkdirs()
        val parts = findSplitParts(archiveFile).ifEmpty { listOf(archiveFile) }.filter { it.exists() }
        val moved = mutableListOf<File>()
        for (part in parts) {
            var dest = File(targetDir, part.name)
            if (dest.exists()) {
                val stem = part.nameWithoutExtension.ifBlank { part.name }
                val ext = part.extension
                var idx = 1
                while (dest.exists()) {
                    dest = File(targetDir, if (ext.isNotEmpty()) "${stem}_$idx.$ext" else "${stem}_$idx")
                    idx++
                }
            }
            val ok = part.renameTo(dest) || runCatching {
                part.copyTo(dest, overwrite = false)
                part.delete()
            }.getOrDefault(false)
            if (ok && dest.exists()) {
                moved.add(dest)
            }
        }
        return moved
    }

    /**
     * Cleans up partially extracted files after a failed/skipped extraction attempt.
     */
    fun cleanupFailedExtraction(destDir: File, existedInitially: Boolean, initialSnapshot: Set<String>) {
        runCatching {
            if (!existedInitially) {
                if (destDir.exists()) destDir.deleteRecursively()
            } else if (destDir.exists() && destDir.isDirectory) {
                destDir.walkBottomUp().forEach { f ->
                    if (f != destDir && f.absolutePath !in initialSnapshot) {
                        if (f.isFile) {
                            f.delete()
                        } else if (f.isDirectory && f.listFiles().isNullOrEmpty()) {
                            f.delete()
                        }
                    }
                }
            }
        }
    }

    fun resolveCompressOutputFile(
        targetDir: File,
        baseName: String,
        format: String,
        sourceFiles: List<File>
    ): File {
        val fmt = format.lowercase(Locale.ROOT).trimStart('.')
        var clean = baseName.trim()
        val lower = clean.lowercase(Locale.ROOT)
        if (lower.endsWith(".$fmt")) {
            clean = clean.substring(0, clean.length - fmt.length - 1)
        }
        val finalName = when {
            fmt in STREAM_ONLY_FORMATS && sourceFiles.size == 1 && sourceFiles[0].isFile -> {
                val origExt = sourceFiles[0].extension
                if (origExt.isNotEmpty() && !clean.lowercase(Locale.ROOT).endsWith(".${origExt.lowercase(Locale.ROOT)}")) {
                    "$clean.$origExt.$fmt"
                } else {
                    "$clean.$fmt"
                }
            }
            fmt in STREAM_ONLY_FORMATS -> {
                if (clean.lowercase(Locale.ROOT).endsWith(".tar")) "$clean.$fmt" else "$clean.tar.$fmt"
            }
            fmt in COMPOUND_TAR_FORMATS -> {
                val stem = if (clean.lowercase(Locale.ROOT).endsWith(".tar")) {
                    clean.substring(0, clean.length - 4)
                } else clean
                "$stem.$fmt"
            }
            else -> "$clean.$fmt"
        }
        return File(targetDir, finalName)
    }

    /**
     * If [fileName] represents a compound TAR archive (.tar.gz/.tgz/.tar.bz2/.tbz/.tbz2/.tar.xz/.txz),
     * returns the outer stream format ("gz", "bz2", or "xz"); otherwise null.
     */
    fun detectCompoundTarOuterFormat(fileName: String): String? {
        val lower = SplitArchiveNameUtils.normalizeArchiveFileName(fileName).lowercase(Locale.ROOT)
        return when {
            lower.endsWith(".tar.gz") || lower.endsWith(".tgz") -> "gz"
            lower.endsWith(".tar.bz2") || lower.endsWith(".tbz2") || lower.endsWith(".tbz") -> "bz2"
            lower.endsWith(".tar.xz") || lower.endsWith(".txz") -> "xz"
            else -> null
        }
    }

    fun validateFileName(name: String): String? {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return "文件名不能为空"
        if (trimmed == "." || trimmed == "..") return "文件名不能为 . 或 .."
        if (trimmed.any { it in INVALID_WIN_CHARS || it.code < 32 }) return "文件名包含 Windows 非法字符"
        val stem = trimmed.substringBefore('.').uppercase(Locale.ROOT)
        if (stem in RESERVED_WIN_NAMES) return "不能使用 Windows 保留设备名"
        if (trimmed.endsWith('.') || trimmed.endsWith(' ')) return "文件名不能以空格或点结尾"
        return null
    }

    fun formatFileSize(size: Long): String {
        if (size < 0) return "0 B"
        val units = arrayOf("B", "KB", "MB", "GB", "TB")
        var v = size.toDouble()
        var idx = 0
        while (v >= 1024.0 && idx < units.lastIndex) {
            v /= 1024.0
            idx++
        }
        return if (idx == 0) "$size B" else String.format(Locale.US, "%.2f %s", v, units[idx])
    }

    fun isArchiveOrSplitFile(file: File): Boolean {
        if (!file.isFile) return false
        val rawExt = file.extension.lowercase(Locale.ROOT)
        if (rawExt in NON_ARCHIVE_CONTAINER_EXTS) return false
        val normName = SplitArchiveNameUtils.normalizeArchiveFileName(file.name)
        val ext = SplitArchiveNameUtils.getNormalizedExtension(normName)
        if (ext in NON_ARCHIVE_CONTAINER_EXTS) return false
        if (ext in SUPPORTED_ARCHIVE_EXTS) return true
        if (SplitArchiveNameUtils.isSplitArchiveFileName(normName)) return true
        val magic = FileDetector.detectExtension(file)
        if (FileDetector.isDetectedArchiveExtension(magic)) return true
        return false
    }

    fun isSplitArchive(file: File): Boolean {
        if (!file.isFile) return false
        val inspection = SplitArchiveBinaryInspector.inspectSingleFile(file)
        if (inspection.verdict == SplitArchiveBinaryInspector.BinarySplitVerdict.STANDALONE_COMPLETE) {
            return false
        }
        val normName = SplitArchiveNameUtils.normalizeArchiveFileName(file.name)
        if (SplitArchiveNameUtils.isSplitArchiveFileName(normName)) return true
        val parts = findSplitParts(file)
        return parts.size > 1
    }

    fun getZipDiskInfo(file: File): ZipDiskInfo? {
        if (!file.exists() || !file.isFile || file.length() < 22L) return null
        return try {
            RandomAccessFile(file, "r").use { raf ->
                val len = raf.length()
                val maxScan = minOf(len, 65557L)
                val scanStart = len - maxScan
                val buf = ByteArray(maxScan.toInt())
                raf.seek(scanStart)
                raf.readFully(buf)
                val eocdIdx = findStandardEocdIndex(buf, scanStart, len)
                if (eocdIdx < 0) return null
                val thisDisk = readLeU16(buf, eocdIdx + 4)
                val cdDisk = readLeU16(buf, eocdIdx + 6)
                ZipDiskInfo(
                    thisDiskNumber = thisDisk,
                    cdStartDiskNumber = cdDisk,
                    isMultiDisk = thisDisk > 0 || cdDisk > 0
                )
            }
        } catch (_: Throwable) {
            null
        }
    }

    fun getSplitSequenceNumber(file: File): Int {
        val normalizedName = SplitArchiveNameUtils.normalizeArchiveFileName(file.name)
        val nameLower = normalizedName.lowercase(Locale.ROOT)
        val extLower = SplitArchiveNameUtils.getNormalizedExtension(normalizedName)

        val partMatch = Regex("(?:^|[^a-zA-Z0-9])part[._-]?(\\d+)", RegexOption.IGNORE_CASE).find(nameLower)
        if (partMatch != null) {
            return partMatch.groupValues[1].toIntOrNull() ?: Int.MAX_VALUE
        }
        if (extLower == "rar" || extLower == "rar5") return 1

        if (extLower == "zip" || extLower == "zipx") {
            val diskInfo = getZipDiskInfo(file)
            if (diskInfo != null && diskInfo.thisDiskNumber > 0) {
                return diskInfo.thisDiskNumber + 1
            }
            val baseNameLower = SplitArchiveNameUtils.getNormalizedNameWithoutExtension(normalizedName).lowercase(Locale.ROOT)
            val parentDir = file.parentFile ?: file
            var maxZ = 0
            parentDir.listFiles()?.forEach { f ->
                if (f.isFile) {
                    val fNorm = SplitArchiveNameUtils.normalizeArchiveFileName(f.name)
                    val fExt = SplitArchiveNameUtils.getNormalizedExtension(fNorm)
                    val fBase = SplitArchiveNameUtils.getNormalizedNameWithoutExtension(fNorm).lowercase(Locale.ROOT)
                    if (fBase == baseNameLower && fExt.matches(Regex("^z\\d+$"))) {
                        val num = fExt.substring(1).toIntOrNull()
                        if (num != null && num > maxZ) maxZ = num
                    }
                }
            }
            if (maxZ > 0) return maxZ + 1
            return 1
        }

        val noDotMatch = SplitArchiveNameUtils.NO_DOT_NUMERIC_EXT_REGEX.find(extLower)
        if (noDotMatch != null) return noDotMatch.groupValues[2].toIntOrNull() ?: Int.MAX_VALUE

        if (extLower.matches(Regex("[a-z]\\d+"))) {
            val num = extLower.substring(1).toIntOrNull() ?: Int.MAX_VALUE
            return if (extLower.startsWith("r")) num + 2 else num
        }
        if (extLower.matches(Regex("\\d+"))) return extLower.toIntOrNull() ?: Int.MAX_VALUE

        val videoNumMatch = Regex("^(mp4|mkv|avi|mov|flv|3gp|wmv|webm|rmvb|mpeg|mpg)(\\d+)$").find(extLower)
        if (videoNumMatch != null) return videoNumMatch.groupValues[2].toIntOrNull() ?: Int.MAX_VALUE

        val videoUnderscoreMatch = Regex("^(mp4|mkv|avi|mov|flv|3gp|wmv|webm|rmvb|mpeg|mpg)_(\\d+)$").find(extLower)
        if (videoUnderscoreMatch != null) return videoUnderscoreMatch.groupValues[2].toIntOrNull() ?: Int.MAX_VALUE

        SplitArchiveNameUtils.parseBareNumericDisguisedName(file.name)?.second?.toIntOrNull()?.let { return it }
        return Int.MAX_VALUE
    }

    fun getBaseCleanName(file: File): String {
        val normName = SplitArchiveNameUtils.normalizeArchiveFileName(file.name)
        val extLower = SplitArchiveNameUtils.getNormalizedExtension(normName)
        val normNameWithoutExt = SplitArchiveNameUtils.getNormalizedNameWithoutExtension(normName)

        val noDotMatch = SplitArchiveNameUtils.NO_DOT_NUMERIC_EXT_REGEX.find(extLower)
        if (noDotMatch != null) {
            val prefix = noDotMatch.groupValues[1].lowercase(Locale.ROOT)
            return "$normNameWithoutExt.$prefix"
        }

        return when {
            extLower.matches(Regex("\\d+")) -> {
                val idx = normName.lastIndexOf(".")
                if (idx != -1) normName.substring(0, idx) else normName
            }
            extLower.matches(Regex("^(mp4|mkv|avi|mov|flv|3gp|wmv|webm|rmvb|mpeg|mpg)\\d+$")) -> normNameWithoutExt
            extLower.matches(Regex("^(mp4|mkv|avi|mov|flv|3gp|wmv|webm|rmvb|mpeg|mpg)_\\d+$")) -> normNameWithoutExt
            else -> {
                val partMatch = Regex("^(.*?)(?:\\.part|[-_]part)(\\d+).*$", RegexOption.IGNORE_CASE).find(normName)
                if (partMatch != null) {
                    partMatch.groupValues[1].ifEmpty { "part" }
                } else if (extLower.matches(Regex("r\\d+")) || extLower == "rar" || extLower == "rar5") {
                    normNameWithoutExt
                } else if (extLower.matches(Regex("z\\d+")) || extLower == "zip" || extLower == "zipx") {
                    normNameWithoutExt
                } else if (extLower == "7z" || extLower == "7zip") {
                    normNameWithoutExt
                } else {
                    normName
                }
            }
        }
    }

    private val EXTRACT_STRIP_COMPOUND_EXTS = listOf(
        ".tar.gz", ".tar.bz2", ".tar.xz", ".tar.zst", ".tar.lz4"
    )

    private val EXTRACT_STRIP_SINGLE_EXTS = setOf(
        "7z", "7zip", "zip", "zipx", "rar", "rar5",
        "tar", "gz", "gzip", "tgz", "bz2", "bzip2", "tbz", "tbz2",
        "xz", "txz", "zst", "zstd", "tzst",
        "wim", "swm", "esd", "cab", "iso", "img",
        "arj", "lzh", "lha", "cpio", "rpm", "deb", "chm", "nsis",
        "xar", "dmg", "udf", "msi", "jar", "apk", "apks", "xapk", "cbz", "cbr"
    )

    /**
     * Resolves a clean subfolder name for "独立同名文件夹" extraction across ALL supported archive formats
     * (including TAR, TAR.GZ, TAR.BZ2, TAR.XZ, GZ, BZ2, XZ, WIM, 7Z, ZIP, RAR, split volumes, etc.).
     */
    fun resolveExtractSubfolderName(file: File): String {
        var name = getBaseCleanName(file).trim()
        // Pass 1: strip compound TAR suffixes (.tar.gz / .tar.bz2 / .tar.xz / .tar.zst / .tar.lz4)
        for (compound in EXTRACT_STRIP_COMPOUND_EXTS) {
            if (name.lowercase(Locale.ROOT).endsWith(compound) && name.length > compound.length) {
                name = name.substring(0, name.length - compound.length)
                break
            }
        }
        // Pass 2: strip up to 3 trailing archive extensions (e.g. foo.tar.gz.001 -> foo.tar.gz -> foo.tar -> foo)
        repeat(3) {
            val dot = name.lastIndexOf('.')
            if (dot > 0 && dot < name.length - 1) {
                val ext = name.substring(dot + 1).lowercase(Locale.ROOT)
                if (ext in EXTRACT_STRIP_SINGLE_EXTS) {
                    name = name.substring(0, dot)
                }
            }
        }
        // Windows forbids directory names ending with '.' or whitespace
        name = name.trim().trimEnd('.', ' ')
        if (name.isEmpty() || name.equals(file.name, ignoreCase = true)) {
            val stem = file.nameWithoutExtension.trim().trimEnd('.', ' ')
            name = if (stem.isNotEmpty() && !stem.equals(file.name, ignoreCase = true)) stem else "${file.name}_extracted"
        }
        return name
    }

    /**
     * Resolves the target directory for "独立同名文件夹" extraction, guaranteeing that the resulting
     * path NEVER collides with the archive file itself or any existing regular file in [parentDir].
     */
    fun resolveExtractSubfolderDir(archiveFile: File, parentDir: File = archiveFile.parentFile ?: File(".")): File {
        val base = resolveExtractSubfolderName(archiveFile)
        val direct = File(parentDir, base)
        if (!direct.exists() || direct.isDirectory) {
            return direct
        }
        // Direct candidate collides with an existing regular file (e.g., report.txt already exists next to report.txt.gz)
        val dot = base.lastIndexOf('.')
        if (dot > 0) {
            val stem = base.substring(0, dot).trim().trimEnd('.', ' ')
            if (stem.isNotEmpty()) {
                val stemDir = File(parentDir, stem)
                if (!stemDir.exists() || stemDir.isDirectory) {
                    return stemDir
                }
            }
        }
        var suffix = 1
        while (suffix <= 999) {
            val altName = if (suffix == 1) "${base}_extracted" else "${base}_extracted ($suffix)"
            val alt = File(parentDir, altName)
            if (!alt.exists() || alt.isDirectory) return alt
            suffix++
        }
        return File(parentDir, "${base}_${System.currentTimeMillis()}")
    }

    private val STANDALONE_NON_SPLIT_FORMATS = setOf(
        "tar", "gz", "gzip", "tgz", "bz2", "bzip2", "tbz", "tbz2",
        "xz", "txz", "wim", "swm", "esd", "zst", "zstd", "tzst",
        "cab", "iso", "cpio", "rpm", "deb"
    )

    private fun isStandaloneNonSplitArchive(file: File): Boolean {
        if (!file.exists() || !file.isFile) return false
        if (SplitArchiveNameUtils.isSplitArchiveFileName(file.name)) return false
        val magic = FileDetector.detectExtension(file)?.lowercase(Locale.ROOT)
        if (magic != null && magic in STANDALONE_NON_SPLIT_FORMATS) return true
        val lower = file.name.lowercase(Locale.ROOT)
        if (lower.endsWith(".tar.gz") || lower.endsWith(".tar.bz2") || lower.endsWith(".tar.xz") || lower.endsWith(".tar.zst")) {
            return true
        }
        val ext = file.extension.lowercase(Locale.ROOT)
        return ext in STANDALONE_NON_SPLIT_FORMATS
    }

    fun findSplitParts(file: File): List<File> {
        if (file.exists() && file.isFile) {
            if (isStandaloneNonSplitArchive(file)) {
                return listOf(file)
            }
            val binaryCheck = SplitArchiveBinaryInspector.inspectSingleFile(file)
            if (binaryCheck.verdict == SplitArchiveBinaryInspector.BinarySplitVerdict.STANDALONE_COMPLETE) {
                return listOf(file)
            }
        }
        val parentDir = file.parentFile ?: return emptyList()
        val dirFiles = parentDir.listFiles()?.filter { it.isFile } ?: emptyList()

        val targetNormExt = SplitArchiveNameUtils.getNormalizedExtension(file)
        val targetDisguised = SplitArchiveNameUtils.parseBareNumericDisguisedName(file.name)
        val bareNumericStemLower: String? = when {
            targetNormExt.matches(Regex("^\\d{3,5}$")) ->
                SplitArchiveNameUtils.getNormalizedNameWithoutExtension(file).lowercase(Locale.ROOT)
            targetDisguised != null -> {
                val detected = FileDetector.detectExtension(file)
                val isGenuineDeclared = detected != null && FileDetector.isExtensionEquivalent(targetDisguised.third, detected)
                if (!isGenuineDeclared) targetDisguised.first.lowercase(Locale.ROOT) else null
            }
            else -> null
        }

        val list = dirFiles.filter { f ->
            if (SplitArchiveNameUtils.matchesSplitFamily(file, f)) return@filter true
            if (bareNumericStemLower != null) {
                val candNormExt = SplitArchiveNameUtils.getNormalizedExtension(f)
                if (candNormExt.matches(Regex("^\\d{3,5}$")) &&
                    SplitArchiveNameUtils.getNormalizedNameWithoutExtension(f).equals(bareNumericStemLower, ignoreCase = true)
                ) return@filter true
                val candDisguised = SplitArchiveNameUtils.parseBareNumericDisguisedName(f.name)
                if (candDisguised != null && candDisguised.first.equals(bareNumericStemLower, ignoreCase = true)) {
                    val candDetected = FileDetector.detectExtension(f)
                    val candIsGenuineDeclared = candDetected != null &&
                        FileDetector.isExtensionEquivalent(candDisguised.third, candDetected)
                    if (!candIsGenuineDeclared) return@filter true
                }
            }
            false
        }

        val sortedSamePrefix = list.sortedWith { f1, f2 ->
            val seq1 = getSplitSequenceNumber(f1)
            val seq2 = getSplitSequenceNumber(f2)
            if (seq1 != seq2) seq1.compareTo(seq2) else f1.name.compareTo(f2.name)
        }

        val binaryGroup = SplitArchiveBinaryCorrector.resolveBinarySplitGroup(
            file = file,
            siblingFiles = dirFiles
        )
        if (binaryGroup != null) {
            when {
                binaryGroup.orderedParts.size > sortedSamePrefix.size -> return binaryGroup.orderedParts
                binaryGroup.orderedParts.size == sortedSamePrefix.size && binaryGroup.orderedParts.size >= 2 -> {
                    val sameOrder = binaryGroup.orderedParts.zip(sortedSamePrefix).all { (a, b) ->
                        a.absolutePath == b.absolutePath
                    }
                    if (!sameOrder) return binaryGroup.orderedParts
                }
                sortedSamePrefix.isEmpty() && binaryGroup.orderedParts.isNotEmpty() -> return binaryGroup.orderedParts
            }
        }

        if (RarCrossPrefixChainMatcher.isCandidateRarVolumeFileName(file.name)) {
            val crossChain = RarCrossPrefixChainMatcher.findCrossPrefixRarChain(file, dirFiles, sortedSamePrefix)
            if (crossChain.size > sortedSamePrefix.size) {
                return crossChain
            }
        }

        return sortedSamePrefix
    }

    fun findFirstPart(file: File): File {
        val parts = findSplitParts(file)
        return parts.firstOrNull() ?: file
    }

    /**
     * Merges ordered split parts into [destFile] and returns each part's start byte offset in [destFile].
     */
    fun mergeFiles(
        parts: List<File>,
        destFile: File,
        onProgress: ((Float, String) -> Unit)? = null
    ): List<Long> {
        val totalBytes = parts.sumOf { it.length() }.coerceAtLeast(1L)
        var copied = 0L
        val offsets = ArrayList<Long>(parts.size)
        val buffer = ByteArray(256 * 1024)
        destFile.parentFile?.mkdirs()

        BufferedOutputStream(FileOutputStream(destFile), 256 * 1024).use { out ->
            parts.forEachIndexed { index, part ->
                offsets.add(copied)
                onProgress?.invoke(copied.toFloat() / totalBytes, "正在合并分卷 (${index + 1}/${parts.size}): ${part.name}")
                BufferedInputStream(FileInputStream(part), 256 * 1024).use { ins ->
                    var read: Int
                    while (ins.read(buffer).also { read = it } != -1) {
                        out.write(buffer, 0, read)
                        copied += read
                    }
                }
            }
        }
        onProgress?.invoke(1f, "分卷合并完成")
        return offsets
    }

    /**
     * Rebases merged multi-disk PKWare ZIP EOCD/ZIP64/Central Directory offsets in-place
     * and converts PK\x07\x08 spanning marker to single-segment PK\x30\x30 (APPNOTE 8.5.3).
     */
    fun fixMergedZipSignature(file: File, partOffsets: List<Long> = emptyList()) {
        if (!file.exists() || file.isDirectory || file.length() < 22L) return
        try {
            RandomAccessFile(file, "rw").use { raf ->
                val length = raf.length()
                if (length < 22L) return

                fun hasSigAt(offset: Long, b0: Int, b1: Int, b2: Int, b3: Int): Boolean {
                    if (offset < 0L || offset + 4L > length) return false
                    val s = ByteArray(4)
                    raf.seek(offset)
                    raf.readFully(s)
                    return (s[0].toInt() and 0xFF) == b0 &&
                        (s[1].toInt() and 0xFF) == b1 &&
                        (s[2].toInt() and 0xFF) == b2 &&
                        (s[3].toInt() and 0xFF) == b3
                }

                val maxScan = minOf(length, 65557L)
                val scanStart = length - maxScan
                val buffer = ByteArray(maxScan.toInt())
                raf.seek(scanStart)
                raf.readFully(buffer)

                val eocdPos = findStandardEocdIndex(buffer, scanStart, length)
                if (eocdPos == -1) return
                val absoluteEocdPos = scanStart + eocdPos

                val stdThisDisk = readLeU16(buffer, eocdPos + 4)
                val stdCdDisk = readLeU16(buffer, eocdPos + 6)
                val stdRecordsOnDisk = readLeU16(buffer, eocdPos + 8)
                val stdTotalRecords = readLeU16(buffer, eocdPos + 10)
                val stdCdSize32 = readLeU32(buffer, eocdPos + 12)
                val stdCdOffset32 = readLeU32(buffer, eocdPos + 16)

                var zip64LocatorPos = -1
                val expectedLocPos = eocdPos - 20
                if (expectedLocPos >= 0 &&
                    buffer[expectedLocPos] == 0x50.toByte() &&
                    buffer[expectedLocPos + 1] == 0x4B.toByte() &&
                    buffer[expectedLocPos + 2] == 0x06.toByte() &&
                    buffer[expectedLocPos + 3] == 0x07.toByte()
                ) {
                    zip64LocatorPos = expectedLocPos
                } else {
                    for (i in minOf(eocdPos - 20, buffer.size - 20) downTo 0) {
                        if (buffer[i] == 0x50.toByte() && buffer[i + 1] == 0x4B.toByte() &&
                            buffer[i + 2] == 0x06.toByte() && buffer[i + 3] == 0x07.toByte()
                        ) {
                            zip64LocatorPos = i
                            break
                        }
                    }
                }
                val absoluteLocatorPos = if (zip64LocatorPos != -1) scanStart + zip64LocatorPos else -1L

                var absoluteZip64Pos = -1L
                var locatorDisk = 0L
                var locatorZip64Offset = -1L
                var locatorTotalDisks = 1L
                if (zip64LocatorPos != -1) {
                    locatorDisk = readLeU32(buffer, zip64LocatorPos + 4)
                    locatorZip64Offset = readLeI64(buffer, zip64LocatorPos + 8)
                    locatorTotalDisks = readLeU32(buffer, zip64LocatorPos + 16)
                    if (locatorZip64Offset in 0L..(length - 56L) &&
                        hasSigAt(locatorZip64Offset, 0x50, 0x4B, 0x06, 0x06)
                    ) {
                        absoluteZip64Pos = locatorZip64Offset
                    }
                }
                if (absoluteZip64Pos == -1L) {
                    val searchUpper = if (zip64LocatorPos != -1) minOf(zip64LocatorPos - 56, buffer.size - 56) else minOf(eocdPos - 56, buffer.size - 56)
                    for (i in searchUpper downTo 0) {
                        if (buffer[i] == 0x50.toByte() && buffer[i + 1] == 0x4B.toByte() &&
                            buffer[i + 2] == 0x06.toByte() && buffer[i + 3] == 0x06.toByte()
                        ) {
                            absoluteZip64Pos = scanStart + i
                            break
                        }
                    }
                }

                var zip64ThisDisk = 0L
                var zip64CdDisk = 0L
                var zip64EntriesOnDisk = 0L
                var zip64TotalEntries = 0L
                var zip64CdSize = 0L
                var zip64OldCdOffset = -1L
                val hasZip64Eocd = absoluteZip64Pos != -1L && absoluteZip64Pos + 56L <= length
                if (hasZip64Eocd) {
                    val z64 = ByteArray(56)
                    raf.seek(absoluteZip64Pos)
                    raf.readFully(z64)
                    zip64ThisDisk = readLeU32(z64, 16)
                    zip64CdDisk = readLeU32(z64, 20)
                    zip64EntriesOnDisk = readLeI64(z64, 24)
                    zip64TotalEntries = readLeI64(z64, 32)
                    zip64CdSize = readLeI64(z64, 40)
                    zip64OldCdOffset = readLeI64(z64, 48)
                }

                val effectiveThisDisk = if (hasZip64Eocd && stdThisDisk == 0xFFFF) zip64ThisDisk else stdThisDisk.toLong()
                val effectiveCdDisk = if (hasZip64Eocd && stdCdDisk == 0xFFFF) zip64CdDisk else stdCdDisk.toLong()
                val effectiveCdSize = if (hasZip64Eocd && (stdCdSize32 == 0xFFFFFFFFL || zip64CdSize > 0L)) zip64CdSize else stdCdSize32
                val effectiveOldCdOffset = if (hasZip64Eocd && (stdCdOffset32 == 0xFFFFFFFFL || zip64OldCdOffset >= 0L)) zip64OldCdOffset else stdCdOffset32
                val effectiveTotalEntries = if (hasZip64Eocd && (stdTotalRecords == 0xFFFF || zip64TotalEntries > 0L)) zip64TotalEntries else stdTotalRecords.toLong()

                val locatorAlreadyValid = (absoluteLocatorPos == -1L) || (
                    locatorDisk == 0L && locatorTotalDisks <= 1L && hasZip64Eocd && locatorZip64Offset == absoluteZip64Pos
                )
                val diskNumbersAlreadyZero = effectiveThisDisk == 0L && effectiveCdDisk == 0L &&
                    (!hasZip64Eocd || (zip64ThisDisk == 0L && zip64CdDisk == 0L && zip64EntriesOnDisk == zip64TotalEntries)) &&
                    (stdThisDisk == 0 || stdThisDisk == 0xFFFF) &&
                    (stdCdDisk == 0 || stdCdDisk == 0xFFFF) &&
                    (stdRecordsOnDisk == stdTotalRecords)

                if (diskNumbersAlreadyZero && locatorAlreadyValid &&
                    effectiveOldCdOffset in 0L until length &&
                    hasSigAt(effectiveOldCdOffset, 0x50, 0x4B, 0x01, 0x02)
                ) {
                    if (hasSigAt(0L, 0x50, 0x4B, 0x07, 0x08)) {
                        raf.seek(0L)
                        raf.write(byteArrayOf(0x50, 0x4B, 0x30, 0x30))
                    }
                    return
                }

                val cdEndAnchor = if (hasZip64Eocd) absoluteZip64Pos else absoluteEocdPos
                val computedCdOffset = cdEndAnchor - effectiveCdSize
                val actualCdOffset = when {
                    computedCdOffset in 0L until cdEndAnchor && hasSigAt(computedCdOffset, 0x50, 0x4B, 0x01, 0x02) -> computedCdOffset
                    effectiveOldCdOffset in 0L until cdEndAnchor && hasSigAt(effectiveOldCdOffset, 0x50, 0x4B, 0x01, 0x02) -> effectiveOldCdOffset
                    else -> -1L
                }
                val cdShift = if (actualCdOffset >= 0L && effectiveOldCdOffset >= 0L) effectiveOldCdOffset - actualCdOffset else 0L

                raf.seek(absoluteEocdPos + 4)
                raf.write(byteArrayOf(0, 0, 0, 0))
                val patchedStdRecords = if (effectiveTotalEntries >= 0xFFFFL) 0xFFFF else effectiveTotalEntries.toInt()
                raf.seek(absoluteEocdPos + 8)
                raf.write(patchedStdRecords and 0xFF)
                raf.write((patchedStdRecords shr 8) and 0xFF)
                if (actualCdOffset >= 0L) {
                    val stdCdOffsetToWrite = if (actualCdOffset >= 0xFFFFFFFFL || (hasZip64Eocd && stdCdOffset32 == 0xFFFFFFFFL)) 0xFFFFFFFFL else actualCdOffset
                    writeRafLeU32(raf, absoluteEocdPos + 16, stdCdOffsetToWrite)
                }

                if (hasZip64Eocd) {
                    writeRafLeU32(raf, absoluteZip64Pos + 16, 0L)
                    writeRafLeU32(raf, absoluteZip64Pos + 20, 0L)
                    writeRafLeI64(raf, absoluteZip64Pos + 24, zip64TotalEntries)
                    if (actualCdOffset >= 0L) writeRafLeI64(raf, absoluteZip64Pos + 48, actualCdOffset)
                }

                if (absoluteLocatorPos != -1L) {
                    writeRafLeU32(raf, absoluteLocatorPos + 4, 0L)
                    if (hasZip64Eocd) writeRafLeI64(raf, absoluteLocatorPos + 8, absoluteZip64Pos)
                    writeRafLeU32(raf, absoluteLocatorPos + 16, 1L)
                }

                if (actualCdOffset in 0L until length) {
                    val totalEntriesInt = if (effectiveTotalEntries in 1L..Int.MAX_VALUE.toLong()) effectiveTotalEntries.toInt() else -1
                    patchCentralDirectoryHeaders(raf, actualCdOffset, effectiveCdSize, totalEntriesInt, partOffsets, cdShift)
                }

                // APPNOTE 8.5.3: Replace leading PK\x07\x08 multi-disk marker with single-segment PK\x30\x30
                if (hasSigAt(0L, 0x50, 0x4B, 0x07, 0x08)) {
                    raf.seek(0L)
                    raf.write(byteArrayOf(0x50, 0x4B, 0x30, 0x30))
                }
            }
        } catch (_: Throwable) {
        }
    }

    private fun patchCentralDirectoryHeaders(
        raf: RandomAccessFile,
        cdOffset: Long,
        cdSize: Long,
        totalEntries: Int,
        partOffsets: List<Long>,
        cdShift: Long
    ) {
        val fileSize = raf.length()
        val actualCdSize = if (cdSize > 0L) minOf(cdSize, fileSize - cdOffset) else (fileSize - cdOffset)
        if (actualCdSize <= 0L) return

        fun isLfhAt(offset: Long): Boolean {
            if (offset !in 0L..(fileSize - 4L)) return false
            val h = ByteArray(4)
            raf.seek(offset)
            raf.readFully(h)
            return h[0] == 0x50.toByte() && h[1] == 0x4B.toByte() && h[2] == 0x03.toByte() && h[3] == 0x04.toByte()
        }

        fun resolveValidLfhOffset(oldOffset: Long, diskStart: Int): Long? {
            if (isLfhAt(oldOffset)) return oldOffset
            if (cdShift != 0L && isLfhAt(oldOffset - cdShift)) return oldOffset - cdShift
            if (partOffsets.isNotEmpty()) {
                if (diskStart in partOffsets.indices) {
                    val cand = partOffsets[diskStart] + oldOffset
                    if (isLfhAt(cand)) return cand
                }
                for (pOff in partOffsets) {
                    val cand = pOff + oldOffset
                    if (isLfhAt(cand)) return cand
                }
            }
            return null
        }

        var cursor = cdOffset
        val cdEnd = cdOffset + actualCdSize
        var count = 0
        val hdr = ByteArray(46)
        while (cursor + 46L <= cdEnd && (totalEntries < 0 || count < totalEntries)) {
            raf.seek(cursor)
            raf.readFully(hdr)
            if (hdr[0] != 0x50.toByte() || hdr[1] != 0x4B.toByte() ||
                hdr[2] != 0x01.toByte() || hdr[3] != 0x02.toByte()
            ) break

            val nameLen = readLeU16(hdr, 28)
            val extraLen = readLeU16(hdr, 30)
            val commentLen = readLeU16(hdr, 32)
            val diskStart16 = readLeU16(hdr, 34)
            val lfhOff32 = readLeU32(hdr, 42)
            val resolved = resolveValidLfhOffset(lfhOff32, diskStart16)

            // Zero diskStart in standard CD header
            if (diskStart16 != 0 && diskStart16 != 0xFFFF) {
                raf.seek(cursor + 34)
                raf.write(0)
                raf.write(0)
            }
            if (resolved != null && resolved < 0xFFFFFFFFL && lfhOff32 != resolved) {
                writeRafLeU32(raf, cursor + 42, resolved)
            }
            cursor += 46L + nameLen + extraLen + commentLen
            count++
        }
    }

    /**
     * Scans [archiveFile] entries against existing files in [destDir] to detect potential overwrite conflicts.
     */
    fun detectExtractConflicts(
        archiveFile: File,
        destDir: File,
        password: String = "",
        codePage: Int = 0
    ): ConflictCheckResult {
        if (!destDir.exists()) return ConflictCheckResult(emptyList(), 0)
        val entries = runCatching { listArchiveEntries(archiveFile, password, codePage) }.getOrNull()
        if (!entries.isNullOrEmpty()) {
            val names = mutableListOf<String>()
            var total = 0
            val destCanonical = runCatching { destDir.canonicalFile }.getOrDefault(destDir)
            for (e in entries) {
                if (e.isDirectory) continue
                val cleanRel = e.name.replace('\\', '/').trimStart('/')
                if (cleanRel.isEmpty() || cleanRel.split('/').any { it == ".." }) continue
                val candidate = File(destCanonical, cleanRel)
                if (candidate.exists()) {
                    total++
                    if (names.size < 20) names.add(cleanRel)
                }
            }
            return ConflictCheckResult(names, total, hasSamePathConflict = false)
        }
        val existingChildren = destDir.listFiles()
        if (destDir.isDirectory && !existingChildren.isNullOrEmpty()) {
            return ConflictCheckResult(
                conflictNames = listOf("${destDir.name}/ (目标文件夹已存在且包含 ${existingChildren.size} 项)"),
                totalConflicts = existingChildren.size,
                hasSamePathConflict = false
            )
        }
        return ConflictCheckResult(emptyList(), 0)
    }

    /**
     * Conflict-aware archive extraction supporting OVERWRITE, SKIP, and RENAME across all archive formats
     * (ZIP / 7z / RAR / TAR / WIM / GZ / BZ2 / XZ / Split / Polyglot).
     */
    fun extractArchiveWithStrategy(
        archiveFile: File,
        destDir: File,
        password: String = "",
        codePage: Int = 0,
        conflictStrategy: ConflictStrategy = ConflictStrategy.OVERWRITE,
        onProgress: ((Float, String) -> Unit)? = null
    ): MergeStats {
        if (destDir.exists() && destDir.isFile) {
            throw IllegalStateException("解压目标路径与已有文件同名冲突，无法创建文件夹: ${destDir.absolutePath}")
        }
        val destHasExistingFiles = destDir.exists() && destDir.isDirectory && !destDir.listFiles().isNullOrEmpty()
        if (conflictStrategy == ConflictStrategy.OVERWRITE || conflictStrategy == ConflictStrategy.ASK || !destHasExistingFiles) {
            extractArchive(archiveFile, destDir, password, codePage, onProgress)
            return MergeStats(movedCount = -1, skippedCount = 0, renamedCount = 0)
        }
        val stageParent = destDir.parentFile?.takeIf { it.exists() && it.canWrite() } ?: destDir
        val stageDir = File(stageParent, ".angitq_extract_stage_${System.currentTimeMillis()}_${System.nanoTime() and 0xFFFF}")
        stageDir.mkdirs()
        return try {
            extractArchive(archiveFile, stageDir, password, codePage) { p, msg ->
                onProgress?.invoke((p * 0.85f).coerceIn(0f, 0.85f), msg)
            }
            FileOperationsEngine.mergeExtractedDirectory(stageDir, destDir, conflictStrategy) { p, msg ->
                onProgress?.invoke((0.85f + p * 0.15f).coerceIn(0.85f, 1f), msg)
            }
        } finally {
            stageDir.deleteRecursively()
        }
    }

    /**
     * Extracts single, split (including modified-suffix zero-rename PKWare ZIP/7z/RAR splits),
     * or disguised polyglot archives into [destDir].
     */
    fun extractArchive(
        archiveFile: File,
        destDir: File,
        password: String = "",
        codePage: Int = 0,
        onProgress: ((Float, String) -> Unit)? = null
    ) {
        require(archiveFile.exists() && archiveFile.isFile) { "压缩包不存在: ${archiveFile.name}" }
        if (destDir.exists() && destDir.isFile) {
            throw IllegalStateException("解压目标路径与已有文件同名冲突，无法创建文件夹: ${destDir.absolutePath}")
        }
        if (!destDir.exists() && !destDir.mkdirs() && !destDir.isDirectory) {
            throw IllegalStateException("无法创建解压目标文件夹: ${destDir.absolutePath}")
        }

        // 1. Check split archive topology
        val parts = findSplitParts(archiveFile)
        val isMultiPart = parts.size > 1
        val firstPart = parts.firstOrNull() ?: archiveFile

        val detectedFormat = detectEffectiveArchiveFormat(firstPart, parts)

        // 2. Native multi-volume RAR (RAR4/RAR5): pass directly to UnRAR if filenames are native,
        //    or copy/link to clean temp naming if suffixes were modified, or merge if byte-sliced.
        if (detectedFormat == "rar") {
            extractRarArchive(firstPart, parts, destDir, password, onProgress)
            return
        }

        // 3. Multi-part ZIP or 7z/other split archive:
        if (isMultiPart) {
            val isZipFamily = detectedFormat == "zip"
            val canStreamMultiVolume = NativeArchiveBridge.isNativeLoaded && (
                detectedFormat == "7z" ||
                    (isZipFamily && isRawByteSliceZip(parts))
            )
            if (canStreamMultiVolume) {
                try {
                    extractMultiVolumeStreamNatively(
                        parts = parts,
                        destDir = destDir,
                        password = password,
                        format = detectedFormat,
                        codePage = codePage,
                        onProgress = onProgress
                    )
                    return
                } catch (e: Throwable) {
                    if (e is kotlinx.coroutines.CancellationException || isPasswordRelatedError(e)) {
                        throw e
                    }
                    // Non-password streaming fallback to legacy merge path below
                }
            }
            val tempMerged = File(destDir, ".angitq_merge_${System.currentTimeMillis()}.${if (isZipFamily) "zip" else detectedFormat}")
            try {
                val offsets = mergeFiles(parts, tempMerged) { p, msg ->
                    onProgress?.invoke(p * 0.45f, msg)
                }
                if (isZipFamily) {
                    fixMergedZipSignature(tempMerged, offsets)
                }
                extractSingleArchiveFile(
                    file = tempMerged,
                    format = detectedFormat,
                    destDir = destDir,
                    password = password,
                    codePage = codePage,
                    embeddedOffset = 0L
                ) { p, msg ->
                    onProgress?.invoke(0.45f + p * 0.55f, msg)
                }
            } finally {
                if (tempMerged.exists()) tempMerged.delete()
            }
            return
        }

        // 4. Check for disguised/polyglot embedded archive (e.g., MP4/PNG/JPG + appended ZIP/7z/RAR)
        //    NEVER scan genuine offset-0 archives (TAR/TAR.GZ/TAR.BZ2/TAR.XZ/GZ/BZ2/XZ/WIM/7Z/ZIP/ZST/CAB)
        val offset0Magic = FileDetector.detectExtension(archiveFile)?.lowercase(Locale.ROOT)
        val isAlreadyGenuineArchive = (offset0Magic != null && FileDetector.isDetectedArchiveExtension(offset0Magic)) ||
            isStandaloneNonSplitArchive(archiveFile)
        val embedded = if (!isAlreadyGenuineArchive) {
            DisguisedArchiveDetector.detectEmbeddedArchive(archiveFile)
        } else {
            null
        }
        if (embedded != null && embedded.offset > 0L) {
            if (embedded.format == "rar") {
                extractRarDirect(archiveFile, destDir, password, embedded.offset, onProgress)
                return
            }
            val sliced = File(destDir, ".angitq_slice_${System.currentTimeMillis()}.${embedded.format}")
            try {
                sliceFileFromOffset(archiveFile, embedded.offset, sliced)
                if (embedded.format == "zip") {
                    fixMergedZipSignature(sliced)
                }
                extractSingleArchiveFile(sliced, embedded.format, destDir, password, codePage, 0L, onProgress)
            } finally {
                if (sliced.exists()) sliced.delete()
            }
            return
        }

        // 5. Standard single-file archive
        extractSingleArchiveFile(archiveFile, detectedFormat, destDir, password, codePage, 0L, onProgress)
    }

    private fun extractRarArchive(
        firstPart: File,
        parts: List<File>,
        destDir: File,
        password: String,
        onProgress: ((Float, String) -> Unit)?
    ) {
        if (!NativeArchiveBridge.isNativeLoaded) {
            throw IllegalStateException("解压 RAR 需要原生引擎 unrar-jni.dll，请使用 Windows 完整构建包或执行 build-windows.bat 编译 DLL。")
        }

        // Check if byte-sliced RAR (only part 1 has RAR magic, other parts do not)
        val isByteSliced = parts.size > 1 && parts.drop(1).all { FileDetector.detectExtension(it) != "rar" }
        if (isByteSliced) {
            val tempMerged = File(destDir, ".angitq_rar_merge_${System.currentTimeMillis()}.rar")
            try {
                mergeFiles(parts, tempMerged) { p, msg -> onProgress?.invoke(p * 0.45f, msg) }
                extractRarDirect(tempMerged, destDir, password, 0L) { p, msg -> onProgress?.invoke(0.45f + p * 0.55f, msg) }
            } finally {
                if (tempMerged.exists()) tempMerged.delete()
            }
            return
        }

        // Native multi-volume RAR: check if filenames are canonical (same stem .partN.rar or .rar/.r00)
        val needsStaging = parts.size > 1 && parts.any {
            val norm = SplitArchiveNameUtils.normalizeArchiveFileName(it.name)
            norm != it.name || getBaseCleanName(it).lowercase(Locale.ROOT) != getBaseCleanName(firstPart).lowercase(Locale.ROOT)
        }
        if (needsStaging) {
            val stageDir = File(destDir, ".angitq_rar_stage_${System.currentTimeMillis()}").apply { mkdirs() }
            try {
                val stagedParts = parts.mapIndexed { idx, part ->
                    val target = File(stageDir, "archive.part${idx + 1}.rar")
                    part.copyTo(target, overwrite = true)
                    target
                }
                extractRarDirect(stagedParts.first(), destDir, password, 0L, onProgress)
            } finally {
                stageDir.deleteRecursively()
            }
        } else {
            extractRarDirect(firstPart, destDir, password, 0L, onProgress)
        }
    }

    private fun extractRarDirect(
        rarFile: File,
        destDir: File,
        password: String,
        startOffset: Long,
        onProgress: ((Float, String) -> Unit)?
    ) {
        if (!NativeArchiveBridge.isNativeLoaded) {
            throw IllegalStateException("未加载原生 UnRAR 引擎 (unrar-jni.dll)")
        }
        val code = NativeArchiveBridge.extractRarNativeWithCode(
            archivePath = rarFile.absolutePath,
            destDir = destDir.absolutePath,
            password = password,
            startOffset = startOffset,
            onProgress = onProgress
        )
        if (code != 0) {
            val reason = when (code) {
                24, 22 -> "RAR 密码错误或需要密码"
                12, 13 -> "压缩包数据校验失败（可能损坏或分卷缺失）"
                15 -> "无法打开 RAR 文件或分卷缺失"
                else -> "UnRAR 解压失败 (错误码: $code)"
            }
            throw IllegalStateException(reason)
        }
    }

    private fun extractSingleArchiveFile(
        file: File,
        format: String,
        destDir: File,
        password: String,
        codePage: Int,
        embeddedOffset: Long,
        onProgress: ((Float, String) -> Unit)?
    ) {
        if (format == "zip") {
            extractZipWithFallback(file, destDir, password, codePage, onProgress)
            return
        }
        // Handle compound TAR archives (.tar.gz / .tgz / .tar.bz2 / .tbz2 / .tar.xz / .txz) in 2 stages like Android
        val compoundOuter = detectCompoundTarOuterFormat(file.name)
        if (compoundOuter != null && (format == compoundOuter || format.startsWith("tar."))) {
            val stageDir = File(destDir, ".angitq_tar_stage_${System.nanoTime()}").apply { mkdirs() }
            try {
                onProgress?.invoke(0.02f, "阶段 1/2：正在解压外层 ${compoundOuter.uppercase()} 数据流...")
                extractSingleStreamFile(
                    file = file,
                    streamFormat = compoundOuter,
                    destDir = stageDir,
                    password = password,
                    codePage = codePage,
                    onProgress = { p, msg -> onProgress?.invoke((p * 0.45f).coerceIn(0.01f, 0.45f), msg) }
                )
                val innerTar = stageDir.walkTopDown().firstOrNull { it.isFile && it.length() > 0L }
                    ?: throw IllegalStateException("外层 ${compoundOuter.uppercase()} 解压后未找到内部 TAR 归档")
                val innerMagic = FileDetector.detectExtension(innerTar)
                val looksLikeTar = innerMagic == "tar" ||
                    innerTar.name.lowercase(Locale.ROOT).endsWith(".tar") ||
                    FileDetector.isLikelyTarFile(innerTar)
                if (looksLikeTar && NativeArchiveBridge.isNativeLoaded) {
                    onProgress?.invoke(0.46f, "阶段 2/2：正在解包内部 TAR 归档...")
                    val ok = NativeArchiveBridge.decompressNativeWithCodePage(
                        libPath = NativeArchiveBridge.loadedLibraryPath,
                        archivePath = innerTar.absolutePath,
                        destDir = destDir.absolutePath,
                        password = password,
                        formatName = "tar",
                        codePage = codePage,
                        onProgress = { p, msg -> onProgress?.invoke((0.46f + p * 0.54f).coerceIn(0.46f, 0.99f), msg) }
                    )
                    if (!ok) throw IllegalStateException("内部 TAR 归档解包失败")
                } else {
                    // Fallback: outer stream held a regular file rather than a TAR
                    val outName = innerTar.name.ifBlank { file.nameWithoutExtension }
                    innerTar.copyTo(File(destDir, outName), overwrite = true)
                }
                onProgress?.invoke(1f, "解压完成")
            } finally {
                stageDir.deleteRecursively()
            }
            return
        }
        if (format in STREAM_ONLY_FORMATS) {
            extractSingleStreamFile(file, format, destDir, password, codePage, onProgress)
            return
        }
        if (NativeArchiveBridge.isNativeLoaded) {
            if (format == "7z") {
                when (verifyArchivePasswordFast(listOf(file), password, "7z", codePage)) {
                    PASSWORD_CHECK_WRONG -> throw IllegalStateException("密码错误")
                    PASSWORD_CHECK_NEED -> throw IllegalStateException("需要密码")
                }
            }
            val ok = NativeArchiveBridge.decompressNativeWithCodePage(
                libPath = NativeArchiveBridge.loadedLibraryPath,
                archivePath = file.absolutePath,
                destDir = destDir.absolutePath,
                password = password,
                formatName = format,
                codePage = codePage,
                onProgress = onProgress
            )
            if (!ok) throw IllegalStateException("原生 7-Zip 引擎解压失败")
        } else {
            throw IllegalStateException("格式 .$format 需要原生引擎 unrar-jni.dll（当前仅纯 JVM ZIP/GZ 引擎可用）")
        }
    }

    private fun extractSingleStreamFile(
        file: File,
        streamFormat: String,
        destDir: File,
        password: String,
        codePage: Int,
        onProgress: ((Float, String) -> Unit)?
    ) {
        if (NativeArchiveBridge.isNativeLoaded) {
            val nativeOk = runCatching {
                NativeArchiveBridge.decompressNativeWithCodePage(
                    libPath = NativeArchiveBridge.loadedLibraryPath,
                    archivePath = file.absolutePath,
                    destDir = destDir.absolutePath,
                    password = password,
                    formatName = streamFormat,
                    codePage = codePage,
                    onProgress = onProgress
                )
            }.getOrElse { err ->
                if (streamFormat != "gz") throw err
                false
            }
            if (nativeOk) {
                onProgress?.invoke(1f, "${streamFormat.uppercase()} 解压完成")
                return
            }
        }
        if (streamFormat == "gz") {
            val rawName = file.name
            val outName = when {
                rawName.lowercase(Locale.ROOT).endsWith(".tgz") -> rawName.dropLast(4) + ".tar"
                rawName.lowercase(Locale.ROOT).endsWith(".gz") -> rawName.dropLast(3).ifBlank { "extracted" }
                else -> "${rawName}.out"
            }
            val outFile = File(destDir, outName)
            decompressGzipJvm(file, outFile, onProgress)
            return
        }
        throw IllegalStateException("格式 .$streamFormat 需要原生引擎 unrar-jni.dll")
    }

    private fun compressGzipJvm(
        sourceFile: File,
        destFile: File,
        onProgress: ((Float, String) -> Unit)?
    ) {
        val totalBytes = sourceFile.length().coerceAtLeast(1L)
        val buf = ByteArray(256 * 1024)
        var processed = 0L
        var lastEmit = 0L
        onProgress?.invoke(0.02f, "正在使用 GZIP 压缩: ${sourceFile.name}")
        BufferedInputStream(FileInputStream(sourceFile), 256 * 1024).use { ins ->
            GZIPOutputStream(BufferedOutputStream(FileOutputStream(destFile), 256 * 1024), 65536).use { gzos ->
                while (true) {
                    val n = ins.read(buf)
                    if (n <= 0) break
                    gzos.write(buf, 0, n)
                    processed += n
                    val now = System.currentTimeMillis()
                    if (now - lastEmit >= 80L) {
                        lastEmit = now
                        val ratio = (processed.toDouble() / totalBytes.toDouble()).toFloat().coerceIn(0.02f, 0.98f)
                        onProgress?.invoke(ratio, "正在 GZIP 压缩: ${sourceFile.name}")
                    }
                }
            }
        }
        onProgress?.invoke(1f, "GZIP 压缩完成")
    }

    private fun decompressGzipJvm(
        sourceFile: File,
        destFile: File,
        onProgress: ((Float, String) -> Unit)?
    ) {
        val buf = ByteArray(256 * 1024)
        onProgress?.invoke(0.05f, "正在使用 GZIP 解压: ${sourceFile.name}")
        GZIPInputStream(BufferedInputStream(FileInputStream(sourceFile), 256 * 1024), 65536).use { gzis ->
            BufferedOutputStream(FileOutputStream(destFile), 256 * 1024).use { out ->
                while (true) {
                    val n = gzis.read(buf)
                    if (n <= 0) break
                    out.write(buf, 0, n)
                }
            }
        }
        onProgress?.invoke(1f, "GZIP 解压完成")
    }

    private fun extractZipWithFallback(
        zipFile: File,
        destDir: File,
        password: String,
        codePage: Int,
        onProgress: ((Float, String) -> Unit)?
    ) {
        // Safety guard: never allow Zip4j to open a non-ZIP archive (TAR/GZ/BZ2/XZ/WIM/7Z/RAR)
        val realMagic = FileDetector.detectExtension(zipFile)?.lowercase(Locale.ROOT)
        if (realMagic != null && realMagic != "zip" && FileDetector.isDetectedArchiveExtension(realMagic)) {
            if (realMagic == "rar") {
                extractRarDirect(zipFile, destDir, password, 0L, onProgress)
            } else {
                extractSingleArchiveFile(zipFile, realMagic, destDir, password, codePage, 0L, onProgress)
            }
            return
        }

        // Priority #1: High-speed Native 7-Zip 26.06 / bit7z C++ engine (optimized for Windows throughput & many small files)
        if (NativeArchiveBridge.isNativeLoaded) {
            try {
                val ok = NativeArchiveBridge.decompressNativeWithCodePage(
                    libPath = NativeArchiveBridge.loadedLibraryPath,
                    archivePath = zipFile.absolutePath,
                    destDir = destDir.absolutePath,
                    password = password,
                    formatName = "zip",
                    codePage = codePage,
                    onProgress = onProgress
                )
                if (ok) {
                    onProgress?.invoke(1f, "ZIP 解压完成")
                    return
                }
            } catch (nativeErr: Throwable) {
                val msg = nativeErr.message.orEmpty().lowercase(Locale.ROOT)
                val isPasswordIssue = msg.contains("wrong password") ||
                    msg.contains("password") ||
                    msg.contains("encrypted")
                if (isPasswordIssue) {
                    throw IllegalStateException("ZIP 密码错误或需要密码")
                }
                // Non-password edge case: gracefully fall back to Zip4j 2.12.0 backup engine
            }
        }

        // Priority #2 (Fallback): Pure-JVM Zip4j 2.12.0 engine
        val charset: Charset = when (codePage) {
            936, 54936 -> runCatching { Charset.forName("GB18030") }.getOrDefault(Charsets.UTF_8)
            950 -> runCatching { Charset.forName("Big5") }.getOrDefault(Charsets.UTF_8)
            932 -> runCatching { Charset.forName("Shift_JIS") }.getOrDefault(Charsets.UTF_8)
            else -> detectBestZipCharset(zipFile)
        }
        try {
            val zf = if (password.isNotEmpty()) ZipFile(zipFile, password.toCharArray()) else ZipFile(zipFile)
            zf.charset = charset
            val headers = zf.fileHeaders
            val totalCount = headers.size.coerceAtLeast(1)
            val totalBytes = headers.sumOf { it.uncompressedSize.coerceAtLeast(0L) }
            var doneBytes = 0L
            var lastEmitMs = 0L
            onProgress?.invoke(0.01f, "备用引擎 Zip4j 正在提取（共 $totalCount 项）...")
            headers.forEachIndexed { idx, header ->
                zf.extractFile(header, destDir.absolutePath)
                doneBytes += header.uncompressedSize.coerceAtLeast(0L)
                val now = System.currentTimeMillis()
                if (now - lastEmitMs >= 80L || idx == headers.lastIndex) {
                    lastEmitMs = now
                    val fileRatio = (idx + 1).toFloat() / totalCount.toFloat()
                    val byteRatio = if (totalBytes > 0L) (doneBytes.toDouble() / totalBytes.toDouble()).toFloat() else fileRatio
                    val p = (0.70f * byteRatio + 0.30f * fileRatio).coerceIn(0.01f, 0.99f)
                    onProgress?.invoke(p, "正在提取 (${idx + 1}/$totalCount): ${header.fileName}")
                }
            }
            onProgress?.invoke(1f, "ZIP 解压完成")
        } catch (e: ZipException) {
            if (e.type == ZipException.Type.WRONG_PASSWORD) {
                throw IllegalStateException("ZIP 密码错误或需要密码")
            }
            throw e
        }
    }

    /**
     * Parses custom split size input (supports decimals like "1.5" + GB, "500" + KB, "100" + MB).
     * Returns 0 if disabled/invalid, or clamps to minimum 64 KB when positive.
     */
    fun parseCustomSplitSizeBytes(sizeText: String, unit: SplitSizeUnit): Long {
        val v = sizeText.trim().toDoubleOrNull() ?: return 0L
        if (v <= 0.0) return 0L
        val raw = (v * unit.multiplier.toDouble()).toLong()
        return raw.coerceAtLeast(65536L)
    }

    /**
     * Compresses [sourceFiles] into [destFile] supporting 7z/zip/tar/gz/bz2/xz/wim, password,
     * compression level (0-9), solid mode, ZIP engine choice, ZIP encryption mode,
     * and BOTH numbered (.zip.001) and PKWare (.z01+.zip) split formats with custom sizes.
     */
    fun compressArchive(
        sourceFiles: List<File>,
        destFile: File,
        format: String = "7z",
        password: String = "",
        level: Int = 5,
        solid: Boolean = true,
        volumeSizeBytes: Long = 0L,
        methodAlgo: String = "LZMA2",
        dictSize: Int = 0,
        zipSplitMode: ZipSplitMode = ZipSplitMode.NUMBERED,
        zipEnginePreference: ZipEnginePreference = ZipEnginePreference.NATIVE,
        zipEncryptionMode: ZipEncryptionMode = ZipEncryptionMode.AES_256,
        onProgress: ((Float, String) -> Unit)? = null
    ) {
        require(sourceFiles.isNotEmpty()) { "请至少选择一个文件或文件夹" }
        val fmt = format.lowercase(Locale.ROOT).trimStart('.')
        destFile.parentFile?.mkdirs()

        val splitEnabled = volumeSizeBytes >= 65536L
        val useZip4j = fmt == "zip" && (
            !NativeArchiveBridge.isNativeLoaded ||
                (splitEnabled && zipSplitMode == ZipSplitMode.PKWARE) ||
                (!splitEnabled && zipEnginePreference == ZipEnginePreference.ZIP4J)
            )

        if (useZip4j) {
            val zf = if (password.isNotEmpty()) ZipFile(destFile, password.toCharArray()) else ZipFile(destFile)
            zf.charset = Charsets.UTF_8
            val params = ZipParameters().apply {
                if (level <= 0) {
                    compressionMethod = CompressionMethod.STORE
                } else {
                    compressionMethod = CompressionMethod.DEFLATE
                    compressionLevel = when {
                        level <= 2 -> CompressionLevel.FASTEST
                        level <= 4 -> CompressionLevel.FAST
                        level <= 6 -> CompressionLevel.NORMAL
                        else -> CompressionLevel.MAXIMUM
                    }
                }
                if (password.isNotEmpty()) {
                    isEncryptFiles = true
                    if (zipEncryptionMode == ZipEncryptionMode.ZIP_STANDARD) {
                        encryptionMethod = EncryptionMethod.ZIP_STANDARD
                    } else {
                        encryptionMethod = EncryptionMethod.AES
                        aesKeyStrength = AesKeyStrength.KEY_STRENGTH_256
                    }
                }
            }

            if (splitEnabled && zipSplitMode == ZipSplitMode.PKWARE) {
                onProgress?.invoke(0.15f, "正在使用 Zip4j 创建 PKWare 标准分卷 (.z01 ... .zip)...")
                if (sourceFiles.size == 1 && sourceFiles[0].isDirectory) {
                    zf.createSplitZipFileFromFolder(sourceFiles[0], params, true, volumeSizeBytes)
                } else {
                    // Stage mixed files/folders cleanly or add files directly
                    val hasDir = sourceFiles.any { it.isDirectory }
                    if (!hasDir) {
                        zf.createSplitZipFile(sourceFiles, params, true, volumeSizeBytes)
                    } else {
                        val allFiles = mutableListOf<File>()
                        sourceFiles.forEach { f ->
                            if (f.isFile) allFiles.add(f) else f.walkTopDown().filter { it.isFile }.forEach { allFiles.add(it) }
                        }
                        require(allFiles.isNotEmpty()) { "所选目录中没有可压缩的文件" }
                        zf.createSplitZipFile(allFiles, params, true, volumeSizeBytes)
                    }
                }
                onProgress?.invoke(1f, "PKWare 标准 ZIP 分卷压缩完成")
                return
            }

            if (splitEnabled && zipSplitMode == ZipSplitMode.NUMBERED) {
                // Pure-JVM fallback when native DLL isn't loaded (e.g. unit test on Linux): build ZIP then split into .zip.001, .zip.002...
                val tempZip = File(destFile.parentFile, ".tmp_num_${System.currentTimeMillis()}_${destFile.name}")
                try {
                    val tz = if (password.isNotEmpty()) ZipFile(tempZip, password.toCharArray()) else ZipFile(tempZip)
                    tz.charset = Charsets.UTF_8
                    sourceFiles.forEachIndexed { idx, src ->
                        onProgress?.invoke((idx.toFloat() / sourceFiles.size) * 0.7f, "正在打包: ${src.name}")
                        if (src.isDirectory) tz.addFolder(src, params) else tz.addFile(src, params)
                    }
                    onProgress?.invoke(0.75f, "正在切分数字连续分卷 (.zip.001)...")
                    splitFileIntoNumberedVolumes(tempZip, destFile, volumeSizeBytes)
                    onProgress?.invoke(1f, "数字分卷 ZIP 压缩完成")
                } finally {
                    tempZip.delete()
                }
                return
            }

            val totalBytes = sourceFiles.sumOf { f ->
                if (f.isFile) f.length().coerceAtLeast(1L)
                else f.walkTopDown().filter { it.isFile }.sumOf { it.length() }.coerceAtLeast(1L)
            }.coerceAtLeast(1L)
            var doneBytes = 0L
            zf.isRunInThread = true
            sourceFiles.forEachIndexed { idx, src ->
                val srcBytes = if (src.isFile) src.length().coerceAtLeast(1L)
                else src.walkTopDown().filter { it.isFile }.sumOf { it.length() }.coerceAtLeast(1L)
                if (src.isDirectory) zf.addFolder(src, params) else zf.addFile(src, params)
                val pm = zf.progressMonitor
                while (pm.state == net.lingala.zip4j.progress.ProgressMonitor.State.BUSY) {
                    val itemFrac = (pm.percentDone.coerceIn(0, 100) / 100f)
                    val overall = ((doneBytes + srcBytes * itemFrac) / totalBytes.toFloat()).coerceIn(0.01f, 0.99f)
                    onProgress?.invoke(overall, "正在压缩 (${idx + 1}/${sourceFiles.size}): ${src.name}")
                    Thread.sleep(60)
                }
                if (pm.result == net.lingala.zip4j.progress.ProgressMonitor.Result.ERROR) {
                    throw pm.exception ?: IllegalStateException("Zip4j 压缩失败: ${src.name}")
                }
                doneBytes += srcBytes
            }
            onProgress?.invoke(1f, "ZIP 压缩完成")
            return
        }

        // Handle compound TAR formats (tar.gz / tar.bz2 / tar.xz) and single-file stream formats (gz / bz2 / xz)
        // 100% aligned with Android FileUtils.kt two-stage TAR + stream architecture.
        if (fmt in COMPOUND_TAR_FORMATS || fmt in STREAM_ONLY_FORMATS) {
            val baseStreamFmt = when (fmt) {
                "gz", "tar.gz" -> "gz"
                "bz2", "tar.bz2" -> "bz2"
                else -> "xz"
            }
            val needTarStage = isCompoundTarNeeded(fmt, sourceFiles)
            val streamLevel = level.coerceIn(1, 9)
            val parentDir = destFile.parentFile ?: File(".")
            val tempTar = if (needTarStage) File(parentDir, ".angitq_tmp_${System.nanoTime()}.tar") else null
            val tempSplitRaw = if (splitEnabled) File(parentDir, ".angitq_split_${System.nanoTime()}.${baseStreamFmt}") else null
            val streamOutFile = tempSplitRaw ?: destFile
            try {
                val fileToCompress: File = if (needTarStage) {
                    if (!NativeArchiveBridge.isNativeLoaded) {
                        throw IllegalStateException("打包 .$fmt 需要原生 7-Zip 引擎 unrar-jni.dll 以先创建 TAR 归档")
                    }
                    onProgress?.invoke(0.02f, "阶段 1/2：正在打包 TAR 归档（共 ${sourceFiles.size} 项）...")
                    val tarOk = NativeArchiveBridge.compressNative(
                        libPath = NativeArchiveBridge.loadedLibraryPath,
                        sourcePaths = sourceFiles.map { it.absolutePath }.toTypedArray(),
                        destPath = tempTar!!.absolutePath,
                        password = "",
                        level = 0,
                        dictSize = 0,
                        solid = false,
                        formatName = "tar",
                        volumeSize = 0L,
                        methodAlgo = "",
                        onProgress = { p, msg -> onProgress?.invoke((p * 0.40f).coerceIn(0.01f, 0.40f), msg) }
                    )
                    if (!tarOk || !tempTar.exists()) {
                        throw IllegalStateException("原生 TAR 归档阶段失败")
                    }
                    tempTar
                } else {
                    sourceFiles[0]
                }

                val stageStart = if (needTarStage) 0.40f else 0.0f
                val stageSpan = if (splitEnabled) (0.85f - stageStart) else (1.0f - stageStart)
                val mapProgress: (Float, String) -> Unit = { p, msg ->
                    val mapped = (stageStart + p.coerceIn(0f, 1f) * stageSpan).coerceIn(0.01f, if (splitEnabled) 0.85f else 0.99f)
                    onProgress?.invoke(mapped, msg)
                }

                when (baseStreamFmt) {
                    "gz" -> {
                        val nativeDone = if (NativeArchiveBridge.isNativeLoaded) {
                            runCatching {
                                NativeArchiveBridge.compressNative(
                                    libPath = NativeArchiveBridge.loadedLibraryPath,
                                    sourcePaths = arrayOf(fileToCompress.absolutePath),
                                    destPath = streamOutFile.absolutePath,
                                    password = "",
                                    level = streamLevel,
                                    dictSize = 0,
                                    solid = false,
                                    formatName = "gz",
                                    volumeSize = 0L,
                                    methodAlgo = "",
                                    onProgress = mapProgress
                                )
                            }.getOrDefault(false)
                        } else false
                        if (!nativeDone || !streamOutFile.exists() || streamOutFile.length() == 0L) {
                            compressGzipJvm(fileToCompress, streamOutFile, mapProgress)
                        }
                    }
                    "bz2", "xz" -> {
                        if (!NativeArchiveBridge.isNativeLoaded) {
                            throw IllegalStateException("压缩 .$fmt 格式需要原生引擎 unrar-jni.dll")
                        }
                        val ok = NativeArchiveBridge.compressNative(
                            libPath = NativeArchiveBridge.loadedLibraryPath,
                            sourcePaths = arrayOf(fileToCompress.absolutePath),
                            destPath = streamOutFile.absolutePath,
                            password = "",
                            level = streamLevel,
                            dictSize = 0,
                            solid = false,
                            formatName = baseStreamFmt,
                            volumeSize = 0L,
                            methodAlgo = if (baseStreamFmt == "xz") "LZMA2" else "",
                            onProgress = mapProgress
                        )
                        if (!ok) throw IllegalStateException("原生 ${baseStreamFmt.uppercase()} 压缩失败")
                    }
                }

                if (splitEnabled && tempSplitRaw != null) {
                    onProgress?.invoke(0.88f, "正在切分连续数字分卷 (.001)...")
                    splitFileIntoNumberedVolumes(tempSplitRaw, destFile, volumeSizeBytes)
                }
                onProgress?.invoke(1f, "${fmt.uppercase()} 压缩完成")
            } finally {
                if (tempTar != null && tempTar.exists()) tempTar.delete()
                if (tempSplitRaw != null && tempSplitRaw.exists()) tempSplitRaw.delete()
            }
            return
        }

        if (!NativeArchiveBridge.isNativeLoaded) {
            throw IllegalStateException("压缩 .$fmt 格式需要原生引擎 unrar-jni.dll（未加载时仅支持 .zip / 单文件 .gz 压缩）")
        }
        val effectiveLevel = when (fmt) {
            "tar" -> 0
            else -> level
        }
        val effectiveMethod = when (fmt) {
            "zip" -> {
                val base = if (level <= 0) "Copy" else "Deflate"
                if (password.isNotEmpty()) {
                    val encHint = if (zipEncryptionMode == ZipEncryptionMode.ZIP_STANDARD) "ZipCrypto" else "AES256"
                    "$base|$encHint"
                } else {
                    base
                }
            }
            "7z" -> if (level <= 0) "Copy" else methodAlgo
            else -> ""
        }
        val effectivePassword = if (fmt == "zip" || fmt == "7z") password else ""
        if (fmt == "wim" && splitEnabled) {
            val tempWim = File(destFile.parentFile ?: File("."), ".angitq_wim_${System.nanoTime()}.wim")
            try {
                val ok = NativeArchiveBridge.compressNative(
                    libPath = NativeArchiveBridge.loadedLibraryPath,
                    sourcePaths = sourceFiles.map { it.absolutePath }.toTypedArray(),
                    destPath = tempWim.absolutePath,
                    password = "",
                    level = 0,
                    dictSize = 0,
                    solid = false,
                    formatName = "wim",
                    volumeSize = 0L,
                    methodAlgo = "",
                    onProgress = { p, msg -> onProgress?.invoke((p * 0.85f).coerceIn(0.01f, 0.85f), msg) }
                )
                if (!ok || !tempWim.exists()) throw IllegalStateException("原生 WIM 打包失败")
                onProgress?.invoke(0.88f, "正在切分 WIM 数字分卷 (.wim.001)...")
                splitFileIntoNumberedVolumes(tempWim, destFile, volumeSizeBytes)
                onProgress?.invoke(1f, "WIM 分卷打包完成")
            } finally {
                if (tempWim.exists()) tempWim.delete()
            }
            return
        }
        val ok = NativeArchiveBridge.compressNative(
            libPath = NativeArchiveBridge.loadedLibraryPath,
            sourcePaths = sourceFiles.map { it.absolutePath }.toTypedArray(),
            destPath = destFile.absolutePath,
            password = effectivePassword,
            level = effectiveLevel,
            dictSize = if (fmt == "7z") dictSize else 0,
            solid = if (fmt == "7z") solid else false,
            formatName = fmt,
            volumeSize = if (splitEnabled) volumeSizeBytes else 0L,
            methodAlgo = effectiveMethod,
            onProgress = onProgress
        )
        if (!ok) throw IllegalStateException("原生压缩引擎执行失败")
    }

    private fun splitFileIntoNumberedVolumes(source: File, baseDest: File, chunkSize: Long) {
        val buf = ByteArray(1024 * 1024)
        BufferedInputStream(FileInputStream(source), 1024 * 1024).use { ins ->
            var partIndex = 1
            var remainingInFile = source.length()
            while (remainingInFile > 0L) {
                val partFile = File(baseDest.parentFile, "${baseDest.name}.${String.format(Locale.ROOT, "%03d", partIndex)}")
                var written = 0L
                BufferedOutputStream(FileOutputStream(partFile), 256 * 1024).use { out ->
                    while (written < chunkSize && remainingInFile > 0L) {
                        val toRead = minOf(buf.size.toLong(), chunkSize - written, remainingInFile).toInt()
                        val n = ins.read(buf, 0, toRead)
                        if (n <= 0) {
                            remainingInFile = 0L
                            break
                        }
                        out.write(buf, 0, n)
                        written += n
                        remainingInFile -= n
                    }
                }
                partIndex++
            }
        }
    }

    /**
     * Lists entries inside an archive for preview.
     */
    fun listArchiveEntries(
        archiveFile: File,
        password: String = "",
        codePage: Int = 0
    ): List<ArchivePreviewEntry> {
        val parts = findSplitParts(archiveFile)
        val first = parts.firstOrNull() ?: archiveFile
        val fmt = detectEffectiveArchiveFormat(first, parts)

        if (fmt == "rar" && NativeArchiveBridge.isNativeLoaded) {
            val offset = DisguisedArchiveDetector.detectEmbeddedArchive(first)?.offset ?: 0L
            return NativeArchiveBridge.listRarEntriesNativeAt(first.absolutePath, password, offset)
        }
        if (fmt == "zip" && parts.size <= 1) {
            if (NativeArchiveBridge.isNativeLoaded) {
                val nativeEntries = runCatching {
                    NativeArchiveBridge.listArchiveEntriesNativeWithCodePage(
                        NativeArchiveBridge.loadedLibraryPath, first.absolutePath, password, "zip", codePage
                    )
                }.getOrNull()
                if (!nativeEntries.isNullOrEmpty()) return nativeEntries
            }
            return try {
                val zf = if (password.isNotEmpty()) ZipFile(first, password.toCharArray()) else ZipFile(first)
                zf.charset = detectBestZipCharset(first)
                zf.fileHeaders.map { h ->
                    ArchivePreviewEntry(h.fileName, h.uncompressedSize, h.isDirectory)
                }
            } catch (_: Throwable) {
                emptyList()
            }
        }
        if (NativeArchiveBridge.isNativeLoaded) {
            if (parts.size > 1 && (fmt == "7z" || (fmt == "zip" && isRawByteSliceZip(parts)))) {
                val mvEntries = runCatching {
                    NativeArchiveBridge.listArchiveEntriesMultiVolumeNativeWithCodePage(
                        NativeArchiveBridge.loadedLibraryPath,
                        parts.map { it.absolutePath }.toTypedArray(),
                        password,
                        fmt,
                        codePage
                    )
                }.getOrNull()
                if (!mvEntries.isNullOrEmpty()) return mvEntries
            }
            return NativeArchiveBridge.listArchiveEntriesNativeWithCodePage(
                NativeArchiveBridge.loadedLibraryPath, first.absolutePath, password, fmt, codePage
            )
        }
        return emptyList()
    }

    /**
     * Builds a smart true/false split & magic-byte filename correction plan for a batch of files.
     */
    fun planBatchCorrection(files: List<File>): List<RenamePlanItem> {
        val fileOnly = files.filter { it.isFile }
        val map = FileDetector.resolveBatchCorrectedFileNames(fileOnly)
        return fileOnly.mapNotNull { file ->
            val target = map[file.absolutePath] ?: return@mapNotNull null
            if (target == file.name) return@mapNotNull null
            val inspection = SplitArchiveBinaryInspector.inspectSingleFile(file)
            val reason = inspection.correctionSummary.orEmpty().ifBlank { "文件头魔数/分卷结构自动纠错" }
            RenamePlanItem(file, target, reason)
        }
    }

    /**
     * Executes a batch rename plan safely using a two-phase temporary rename to prevent target collisions.
     */
    fun applyBatchRenamePlan(items: List<RenamePlanItem>): Int {
        if (items.isEmpty()) return 0
        val tempPairs = mutableListOf<Pair<File, File>>()
        val stamp = System.currentTimeMillis()
        items.forEachIndexed { idx, item ->
            val parent = item.sourceFile.parentFile ?: return@forEachIndexed
            val tmp = File(parent, ".angitq_rename_${stamp}_${idx}_${item.sourceFile.name}")
            if (item.sourceFile.renameTo(tmp)) {
                tempPairs.add(tmp to File(parent, item.targetName))
            }
        }
        var renamedCount = 0
        for ((tmp, finalTarget) in tempPairs) {
            val dest = if (finalTarget.exists()) deduplicateTarget(finalTarget) else finalTarget
            if (tmp.renameTo(dest)) {
                renamedCount++
            }
        }
        return renamedCount
    }

    private fun deduplicateTarget(target: File): File {
        val parent = target.parentFile ?: return target
        val base = target.nameWithoutExtension
        val ext = target.extension
        val dotExt = if (ext.isNotEmpty()) ".$ext" else ""
        var n = 1
        while (true) {
            val cand = File(parent, "${base}_$n$dotExt")
            if (!cand.exists()) return cand
            n++
        }
    }

    fun sliceFileFromOffset(source: File, startOffset: Long, dest: File) {
        RandomAccessFile(source, "r").use { raf ->
            raf.seek(startOffset)
            BufferedOutputStream(FileOutputStream(dest), 256 * 1024).use { out ->
                val buf = ByteArray(256 * 1024)
                var read: Int
                while (raf.read(buf).also { read = it } != -1) {
                    out.write(buf, 0, read)
                }
            }
        }
    }

    internal fun detectEffectiveArchiveFormat(firstPart: File, parts: List<File>): String {
        val magic = FileDetector.detectExtension(firstPart)
        if (magic != null && FileDetector.isDetectedArchiveExtension(magic)) return magic
        val rawLower = firstPart.name.lowercase(Locale.ROOT)
        // Always honor clean compound TAR & outer single-archive extensions BEFORE split substring checks
        // so archives like "backup.zip.tar.gz" or "data.zip.wim" are never misclassified as "zip".
        when {
            rawLower.endsWith(".tar.gz") || rawLower.endsWith(".tgz") -> return "gz"
            rawLower.endsWith(".tar.bz2") || rawLower.endsWith(".tbz2") || rawLower.endsWith(".tbz") -> return "bz2"
            rawLower.endsWith(".tar.xz") || rawLower.endsWith(".txz") -> return "xz"
            rawLower.endsWith(".tar.zst") || rawLower.endsWith(".tzst") -> return "zst"
        }
        val rawExt = firstPart.extension.lowercase(Locale.ROOT)
        when (rawExt) {
            "tar" -> return "tar"
            "gz", "gzip" -> return "gz"
            "bz2", "bzip2" -> return "bz2"
            "xz" -> return "xz"
            "wim", "swm", "esd" -> return "wim"
            "zst", "zstd" -> return "zst"
            "cab" -> return "cab"
            "iso" -> return "iso"
            "cpio" -> return "cpio"
            "rpm" -> return "rpm"
            "deb" -> return "deb"
        }
        if (parts.size > 1) {
            // Check last part for PKWare ZIP EOCD
            val last = parts.last()
            if (getZipDiskInfo(last) != null) return "zip"
        }
        val norm = SplitArchiveNameUtils.normalizeArchiveFileName(firstPart.name).lowercase(Locale.ROOT)
        return when {
            norm.endsWith(".tar.gz") || norm.endsWith(".tgz") -> "gz"
            norm.endsWith(".tar.bz2") || norm.endsWith(".tbz2") || norm.endsWith(".tbz") -> "bz2"
            norm.endsWith(".tar.xz") || norm.endsWith(".txz") -> "xz"
            norm.endsWith(".tar") -> "tar"
            norm.endsWith(".gz") || norm.endsWith(".gzip") -> "gz"
            norm.endsWith(".bz2") || norm.endsWith(".bzip2") -> "bz2"
            norm.endsWith(".xz") -> "xz"
            norm.endsWith(".wim") || norm.endsWith(".swm") || norm.endsWith(".esd") -> "wim"
            norm.endsWith(".7z") || norm.endsWith(".7zip") || SplitArchiveNameUtils.is7zNumericSplitName(firstPart.name) -> "7z"
            norm.endsWith(".rar") || norm.endsWith(".rar5") || norm.matches(Regex(".*\\.r\\d+$")) || SplitArchiveNameUtils.isRarNumericSplitName(firstPart.name) -> "rar"
            norm.endsWith(".zip") || norm.endsWith(".zipx") || norm.matches(Regex(".*\\.z\\d+$")) || SplitArchiveNameUtils.isZipNumericSplitName(firstPart.name) -> "zip"
            else -> SplitArchiveNameUtils.getNormalizedExtension(norm).ifEmpty { "7z" }
        }
    }

    private fun detectBestZipCharset(zipFile: File): Charset {
        return try {
            val zf = ZipFile(zipFile)
            zf.charset = Charsets.UTF_8
            val hasNonUtf8 = zf.fileHeaders.any { !it.isFileNameUTF8Encoded }
            if (hasNonUtf8) Charset.forName("GB18030") else Charsets.UTF_8
        } catch (_: Throwable) {
            Charsets.UTF_8
        }
    }

    private fun findStandardEocdIndex(buffer: ByteArray, scanStart: Long, fileLen: Long): Int {
        for (i in buffer.size - 22 downTo 0) {
            if (buffer[i] == 0x50.toByte() && buffer[i + 1] == 0x4B.toByte() &&
                buffer[i + 2] == 0x05.toByte() && buffer[i + 3] == 0x06.toByte()
            ) {
                val commentLen = readLeU16(buffer, i + 20)
                if (scanStart + i + 22L + commentLen == fileLen) return i
            }
        }
        return -1
    }

    private fun readLeU16(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8)

    private fun readLeU32(b: ByteArray, off: Int): Long =
        (b[off].toLong() and 0xFFL) or
            ((b[off + 1].toLong() and 0xFFL) shl 8) or
            ((b[off + 2].toLong() and 0xFFL) shl 16) or
            ((b[off + 3].toLong() and 0xFFL) shl 24)

    private fun readLeI64(b: ByteArray, off: Int): Long {
        var v = 0L
        for (k in 0..7) v = v or ((b[off + k].toLong() and 0xFFL) shl (k * 8))
        return v
    }

    private fun writeRafLeU32(raf: RandomAccessFile, pos: Long, value: Long) {
        raf.seek(pos)
        raf.write((value and 0xFF).toInt())
        raf.write(((value shr 8) and 0xFF).toInt())
        raf.write(((value shr 16) and 0xFF).toInt())
        raf.write(((value shr 24) and 0xFF).toInt())
    }

    private fun writeRafLeI64(raf: RandomAccessFile, pos: Long, value: Long) {
        raf.seek(pos)
        for (k in 0..7) raf.write(((value shr (k * 8)) and 0xFF).toInt())
    }
}
