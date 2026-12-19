package com.angitq.toolbox.core.archive

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.CipherInputStream
import javax.crypto.CipherOutputStream
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Pure-JVM magic-byte file type detector, smart extension & split-volume filename corrector,
 * and `_ANGITQ_MENC_` AES-256-CBC video disguise PNG encryptor/decryptor
 * (100% binary-interoperable with Android AngiTQ工具箱).
 */
object FileDetector {
    private val ARCHIVE_MAGIC_EXTS = setOf("7z", "rar", "rar5", "zip", "gz", "bz2", "xz", "zst", "tar", "cab", "wim", "iso", "lz4")
    private val IMAGE_MAGIC_EXTS = setOf("png", "jpg", "jpeg", "webp", "gif", "avif", "bmp", "heic", "heif", "ico", "tif", "tiff")
    private val VIDEO_MAGIC_EXTS = setOf("mp4", "mkv", "avi", "mov", "3gp", "wmv", "webm", "flv", "rmvb", "vob", "ts", "m4v", "f4v", "asf", "mpg", "mpeg")
    private val AUDIO_MAGIC_EXTS = setOf("mp3", "wav", "m4a", "ogg", "flac", "aac", "ac3", "oga", "wma", "ape", "opus", "amr", "mid", "midi", "aiff")

    val OFFICE_DOCUMENT_EXTS: Set<String> = setOf(
        "doc", "docx", "docm", "dot", "dotx", "wps", "wpt", "rtf", "odt",
        "xls", "xlsx", "xlsm", "xlsb", "xlt", "xltx", "et", "ett", "ods",
        "ppt", "pptx", "pptm", "pot", "potx", "pps", "ppsx", "dps", "odp"
    )

    private val OFFICE_EQUIVALENT_FAMILIES: List<List<String>> = listOf(
        listOf("docx", "docm", "dotx", "doc", "dot", "wps", "wpt", "odt", "rtf"),
        listOf("xlsx", "xlsm", "xlsb", "xltx", "xls", "xlt", "et", "ett", "ods"),
        listOf("pptx", "pptm", "potx", "ppsx", "ppt", "pot", "pps", "dps", "odp")
    )

    private val COMPATIBLE_EXT_GROUPS: List<List<String>> = listOf(
        listOf("jpeg", "jfif", "jpe", "jpg"),
        listOf("tiff", "tif"),
        listOf("heif", "heic"),
        listOf("avif"),
        listOf("apks", "xapk", "apkm", "epub", "zipx", "apk", "aab", "jar", "war", "ear", "aar", "cbz", "crx", "xpi", "ipa", "kmz", "vsix", "whl", "zip"),
        listOf("rar5", "cbr", "rar"),
        listOf("7zip", "cb7", "7z"),
        listOf("gzip", "tgz", "gz"),
        listOf("bzip2", "tbz2", "tbz", "bz2"),
        listOf("txz", "xz"),
        listOf("zstd", "tzst", "zst"),
        listOf("mp4", "m4v", "mov", "m4a", "3gp", "3g2", "f4v"),
        listOf("webm", "mkv", "mka", "mks"),
        listOf("opus", "oga", "ogv", "ogg"),
        listOf("midi", "mid"),
        listOf("sqlite3", "sqlite", "db3", "db")
    )

    private val NON_ALNUM_SEP_REGEX = Regex("""[^a-z0-9]+""")
    private val DELETE_NOISE_REGEX = Regex("""[\(（\[]?\s*删除?\s*[\)）\]]?""")

    private val PNG_1X1_HEADER = byteArrayOf(
        0x89.toByte(), 0x50.toByte(), 0x4E.toByte(), 0x47.toByte(),
        0x0D.toByte(), 0x0A.toByte(), 0x1A.toByte(), 0x0A.toByte(),
        0x00.toByte(), 0x00.toByte(), 0x00.toByte(), 0x0D.toByte(),
        0x49.toByte(), 0x48.toByte(), 0x44.toByte(), 0x52.toByte(),
        0x00.toByte(), 0x00.toByte(), 0x00.toByte(), 0x01.toByte(),
        0x00.toByte(), 0x00.toByte(), 0x00.toByte(), 0x01.toByte(),
        0x08.toByte(), 0x06.toByte(), 0x00.toByte(), 0x00.toByte(),
        0x00.toByte(), 0x1F.toByte(), 0x15.toByte(), 0xC4.toByte(),
        0x89.toByte(), 0x00.toByte(), 0x00.toByte(), 0x00.toByte(),
        0x0B.toByte(), 0x49.toByte(), 0x44.toByte(), 0x41.toByte(),
        0x54.toByte(), 0x78.toByte(), 0x9C.toByte(), 0x63.toByte(),
        0x60.toByte(), 0x00.toByte(), 0x02.toByte(), 0x00.toByte(),
        0x00.toByte(), 0x05.toByte(), 0x00.toByte(), 0x01.toByte(),
        0xE7.toByte(), 0x26.toByte(), 0xEF.toByte(), 0xDE.toByte(),
        0x00.toByte(), 0x00.toByte(), 0x00.toByte(), 0x00.toByte(),
        0x49.toByte(), 0x45.toByte(), 0x4E.toByte(), 0x44.toByte(),
        0xAE.toByte(), 0x42.toByte(), 0x60.toByte(), 0x82.toByte()
    )
    private const val MENC_SIGNATURE = "_ANGITQ_MENC_"

    fun isDetectedArchiveExtension(ext: String?): Boolean =
        ext?.lowercase(Locale.ROOT)?.trimStart('.') in ARCHIVE_MAGIC_EXTS

    fun isDetectedImageExtension(ext: String?): Boolean =
        ext?.lowercase(Locale.ROOT)?.trimStart('.') in IMAGE_MAGIC_EXTS

    fun isDetectedVideoExtension(ext: String?): Boolean =
        ext?.lowercase(Locale.ROOT)?.trimStart('.') in VIDEO_MAGIC_EXTS

    fun isDetectedAudioExtension(ext: String?): Boolean =
        ext?.lowercase(Locale.ROOT)?.trimStart('.') in AUDIO_MAGIC_EXTS

    fun isDetectedOfficeExtension(ext: String?): Boolean =
        ext?.lowercase(Locale.ROOT)?.trimStart('.') in OFFICE_DOCUMENT_EXTS

    fun getOfficeDocumentDisplayLabel(ext: String): String = when (ext.lowercase(Locale.ROOT).trimStart('.')) {
        "doc", "docx", "docm", "dot", "dotx", "wps", "wpt", "rtf", "odt" -> "Word 文档"
        "xls", "xlsx", "xlsm", "xlsb", "xlt", "xltx", "et", "ett", "ods" -> "Excel 表格"
        "ppt", "pptx", "pptm", "pot", "potx", "pps", "ppsx", "dps", "odp" -> "PowerPoint 演示文稿"
        else -> "Office 文档"
    }

    private fun asciiAt(buf: ByteArray, totalRead: Int, offset: Int, expected: String): Boolean {
        if (offset < 0 || offset + expected.length > totalRead) return false
        for (i in expected.indices) {
            if ((buf[offset + i].toInt() and 0xFF) != expected[i].code) return false
        }
        return true
    }

    private fun bytesMatch(buf: ByteArray, totalRead: Int, offset: Int, vararg expected: Int): Boolean {
        if (offset < 0 || offset + expected.size > totalRead) return false
        for (i in expected.indices) {
            if ((buf[offset + i].toInt() and 0xFF) != expected[i]) return false
        }
        return true
    }

    fun detectExtension(inputStream: InputStream): String? {
        return try {
            val header = ByteArray(512)
            var totalRead = 0
            while (totalRead < header.size) {
                val read = inputStream.read(header, totalRead, header.size - totalRead)
                if (read <= 0) break
                totalRead += read
            }
            if (totalRead < 3) return null

            val b0 = header[0].toInt() and 0xFF
            val b1 = header[1].toInt() and 0xFF
            val b2 = header[2].toInt() and 0xFF
            val b3 = if (totalRead >= 4) header[3].toInt() and 0xFF else -1

            if (bytesMatch(header, totalRead, 0, 0x37, 0x7A, 0xBC, 0xAF, 0x27, 0x1C)) return "7z"
            if (bytesMatch(header, totalRead, 0, 0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x00) ||
                bytesMatch(header, totalRead, 0, 0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x01, 0x00)
            ) return "rar"
            if (b0 == 0x50 && b1 == 0x4B && (
                    (b2 == 0x03 && b3 == 0x04) ||
                    (b2 == 0x05 && b3 == 0x06) ||
                    (b2 == 0x07 && b3 == 0x08) ||
                    (b2 == 0x30 && b3 == 0x30)
                )
            ) {
                if (b2 == 0x03 && b3 == 0x04 && totalRead >= 68 && asciiAt(header, totalRead, 30, "mimetype")) {
                    val mimeProbe = String(header, 38, minOf(totalRead - 38, 96), Charsets.ISO_8859_1).lowercase(Locale.ROOT)
                    when {
                        mimeProbe.startsWith("application/vnd.oasis.opendocument.text") -> return "odt"
                        mimeProbe.startsWith("application/vnd.oasis.opendocument.spreadsheet") -> return "ods"
                        mimeProbe.startsWith("application/vnd.oasis.opendocument.presentation") -> return "odp"
                    }
                }
                return "zip"
            }
            if (b0 == 0x1F && b1 == 0x8B && b2 == 0x08) return "gz"
            if (b0 == 0x42 && b1 == 0x5A && b2 == 0x68 && b3 in 0x31..0x39) return "bz2"
            if (bytesMatch(header, totalRead, 0, 0xFD, 0x37, 0x7A, 0x58, 0x5A, 0x00)) return "xz"
            if (bytesMatch(header, totalRead, 0, 0x28, 0xB5, 0x2F, 0xFD)) return "zst"
            if (bytesMatch(header, totalRead, 0, 0x4D, 0x53, 0x43, 0x46, 0x00, 0x00, 0x00, 0x00)) return "cab"
            if (bytesMatch(header, totalRead, 0, 0x4D, 0x53, 0x57, 0x49, 0x4D, 0x00, 0x00, 0x00)) return "wim"

            if (b0 == 0xFF && b1 == 0xD8 && b2 == 0xFF) return "jpg"
            if (bytesMatch(header, totalRead, 0, 0x89, 0x50, 0x4E, 0x47)) return "png"
            if (asciiAt(header, totalRead, 0, "GIF87a") || asciiAt(header, totalRead, 0, "GIF89a")) return "gif"
            if (bytesMatch(header, totalRead, 0, 0x49, 0x49, 0x2A, 0x00) ||
                bytesMatch(header, totalRead, 0, 0x4D, 0x4D, 0x00, 0x2A)
            ) return "tif"
            if (b0 == 0x42 && b1 == 0x4D && totalRead >= 18) {
                val dibSize = (header[14].toInt() and 0xFF) or
                    ((header[15].toInt() and 0xFF) shl 8) or
                    ((header[16].toInt() and 0xFF) shl 16) or
                    ((header[17].toInt() and 0xFF) shl 24)
                if (dibSize in listOf(12, 40, 52, 56, 108, 124)) return "bmp"
            }
            if (bytesMatch(header, totalRead, 0, 0x00, 0x00, 0x01, 0x00) && totalRead >= 6) {
                val count = (header[4].toInt() and 0xFF) or ((header[5].toInt() and 0xFF) shl 8)
                if (count in 1..256) return "ico"
            }

            if (asciiAt(header, totalRead, 0, "RIFF") && totalRead >= 12) {
                if (asciiAt(header, totalRead, 8, "WEBP")) return "webp"
                if (asciiAt(header, totalRead, 8, "AVI ")) return "avi"
                if (asciiAt(header, totalRead, 8, "WAVE")) return "wav"
            }

            if (totalRead >= 12 && asciiAt(header, totalRead, 4, "ftyp")) {
                val majorBrand = String(header, 8, 4, Charsets.US_ASCII)
                val boxSize = ((header[0].toInt() and 0xFF) shl 24) or
                    ((header[1].toInt() and 0xFF) shl 16) or
                    ((header[2].toInt() and 0xFF) shl 8) or
                    (header[3].toInt() and 0xFF)
                val brandEnd = if (boxSize in 16..totalRead) boxSize else minOf(totalRead, 64)
                val compatBrands = mutableListOf<String>()
                var off = 16
                while (off + 4 <= brandEnd) {
                    compatBrands.add(String(header, off, 4, Charsets.US_ASCII))
                    off += 4
                }
                val allBrands = listOf(majorBrand) + compatBrands
                if (majorBrand == "avif" || majorBrand == "avis" || allBrands.any { it == "avif" || it == "avis" }) return "avif"
                if (majorBrand in setOf("heic", "heix", "hevc", "hevx") ||
                    (majorBrand in setOf("mif1", "msf1") && allBrands.any { it in setOf("heic", "heix", "hevc", "hevx") })
                ) return "heic"
                if (majorBrand == "qt  ") return "mov"
                if (majorBrand.equals("M4V ", ignoreCase = true)) return "m4v"
                if (majorBrand.equals("M4A ", ignoreCase = true) ||
                    majorBrand.equals("M4B ", ignoreCase = true) ||
                    majorBrand.equals("M4P ", ignoreCase = true)
                ) return "m4a"
                if (majorBrand.startsWith("3gp", ignoreCase = true) || majorBrand.startsWith("3g2", ignoreCase = true)) return "3gp"
                return "mp4"
            }

            if (bytesMatch(header, totalRead, 0, 0x1A, 0x45, 0xDF, 0xA3)) {
                val probeStr = String(header, 0, minOf(totalRead, 128), Charsets.ISO_8859_1).lowercase(Locale.ROOT)
                return if (probeStr.contains("webm")) "webm" else "mkv"
            }
            if (bytesMatch(header, totalRead, 0, 0x46, 0x4C, 0x56, 0x01)) return "flv"
            if (bytesMatch(header, totalRead, 0, 0x30, 0x26, 0xB2, 0x75, 0x8E, 0x66, 0xCF, 0x11)) return "wmv"
            if (bytesMatch(header, totalRead, 0, 0x2E, 0x52, 0x4D, 0x46)) return "rmvb"
            if (totalRead >= 5 && bytesMatch(header, totalRead, 0, 0x00, 0x00, 0x01, 0xBA)) {
                val b4 = header[4].toInt() and 0xFF
                if ((b4 and 0xC4) == 0x44 || (b4 and 0xF1) == 0x21) return "mpg"
            }
            if (totalRead >= 377 &&
                (header[0].toInt() and 0xFF) == 0x47 &&
                (header[188].toInt() and 0xFF) == 0x47 &&
                (header[376].toInt() and 0xFF) == 0x47
            ) return "ts"
            if (asciiAt(header, totalRead, 0, "fLaC")) return "flac"
            if (asciiAt(header, totalRead, 0, "OggS")) return "ogg"
            if (asciiAt(header, totalRead, 0, "MAC ")) return "ape"
            if (asciiAt(header, totalRead, 0, "#!AMR\n") || asciiAt(header, totalRead, 0, "#!AMR-WB\n")) return "amr"
            if (asciiAt(header, totalRead, 0, "FORM") && totalRead >= 12 &&
                (asciiAt(header, totalRead, 8, "AIFF") || asciiAt(header, totalRead, 8, "AIFC"))
            ) return "aiff"
            if (asciiAt(header, totalRead, 0, "ID3")) return "mp3"
            if (b0 == 0xFF && (b1 == 0xFB || b1 == 0xF3 || b1 == 0xF2 || b1 == 0xFA)) {
                val bitrateIdx = (b2 ushr 4) and 0x0F
                val sampleRateIdx = (b2 ushr 2) and 0x03
                if (bitrateIdx in 1..14 && sampleRateIdx in 0..2) return "mp3"
            }
            if (totalRead >= 7 && b0 == 0xFF && (b1 == 0xF1 || b1 == 0xF9)) {
                val sampleRateIdx = (b2 ushr 2) and 0x0F
                val b4 = header[4].toInt() and 0xFF
                val b5 = header[5].toInt() and 0xFF
                val frameLen = ((b3 and 0x03) shl 11) or (b4 shl 3) or ((b5 ushr 5) and 0x07)
                if (sampleRateIdx in 0..12 && frameLen >= 7) return "aac"
            }
            if (asciiAt(header, totalRead, 0, "MThd")) return "mid"
            if (asciiAt(header, totalRead, 0, "%PDF-")) return "pdf"
            if (asciiAt(header, totalRead, 0, "{\\rtf")) return "rtf"
            if (asciiAt(header, totalRead, 0, "SQLite format 3\u0000")) return "db"
            if (bytesMatch(header, totalRead, 0, 0x64, 0x65, 0x78, 0x0A, 0x30, 0x33)) return "dex"
            if (totalRead >= 263 && asciiAt(header, totalRead, 257, "ustar")) return "tar"
            if (isValidTarHeaderBlock(header, totalRead)) return "tar"

            null
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Validates a 512-byte POSIX/GNU/V7 TAR header block by verifying its octal header checksum
     * at bytes 148..155 (handles 7-Zip/V7 TAR archives that omit the "ustar" magic at offset 257).
     */
    fun isValidTarHeaderBlock(header: ByteArray, totalRead: Int): Boolean {
        if (totalRead < 512) return false
        // Must have a non-empty printable ASCII/UTF-8 filename in bytes 0..99
        val firstByte = header[0].toInt() and 0xFF
        if (firstByte == 0) return false
        // Parse stored octal checksum at bytes 148..155
        var storedSum = 0L
        var sawDigit = false
        for (i in 148..155) {
            val c = header[i].toInt() and 0xFF
            when {
                c in '0'.code..'7'.code -> {
                    storedSum = (storedSum shl 3) + (c - '0'.code)
                    sawDigit = true
                }
                c == 0 || c == ' '.code -> if (sawDigit) break
                else -> return false
            }
        }
        if (!sawDigit || storedSum <= 0L) return false
        var unsignedSum = 0L
        var signedSum = 0L
        for (i in 0 until 512) {
            val u = if (i in 148..155) 32L else (header[i].toInt() and 0xFF).toLong()
            val s = if (i in 148..155) 32L else header[i].toLong()
            unsignedSum += u
            signedSum += s
        }
        return storedSum == unsignedSum || storedSum == signedSum
    }

    fun isLikelyTarFile(file: File): Boolean {
        if (!file.exists() || !file.isFile || file.length() < 512L) return false
        return try {
            FileInputStream(file).use { ins ->
                val buf = ByteArray(512)
                var read = 0
                while (read < 512) {
                    val r = ins.read(buf, read, 512 - read)
                    if (r <= 0) break
                    read += r
                }
                (read >= 263 && asciiAt(buf, read, 257, "ustar")) || isValidTarHeaderBlock(buf, read)
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun readLeUInt16(buf: ByteArray, offset: Int): Int =
        (buf[offset].toInt() and 0xFF) or ((buf[offset + 1].toInt() and 0xFF) shl 8)

    private fun readLeUInt32(buf: ByteArray, offset: Int): Long =
        (buf[offset].toLong() and 0xFFL) or
            ((buf[offset + 1].toLong() and 0xFFL) shl 8) or
            ((buf[offset + 2].toLong() and 0xFFL) shl 16) or
            ((buf[offset + 3].toLong() and 0xFFL) shl 24)

    private fun inferOfficeHintFromFileName(fileName: String, candidates: Set<String>): String? {
        val tokens = fileName.lowercase(Locale.ROOT).split('.')
        for (i in tokens.size - 1 downTo 1) {
            val tok = tokens[i]
            if (tok in candidates) return tok
        }
        return null
    }

    /**
     * Parses OLE2 Compound File Binary Format (CFBF, magic D0 CF 11 E0 A1 B1 1A E1) directory sectors
     * to distinguish legacy Office documents (.doc/.xls/.ppt) and password-encrypted OOXML documents
     * from non-Office OLE2 containers such as .msi installers.
     */
    private fun detectOle2OfficeDocumentExtension(file: File): String? {
        return try {
            RandomAccessFile(file, "r").use { raf ->
                val fileLen = raf.length()
                if (fileLen < 512L) return null
                val header = ByteArray(512)
                raf.readFully(header)
                if (!bytesMatch(header, 512, 0, 0xD0, 0xCF, 0x11, 0xE0, 0xA1, 0xB1, 0x1A, 0xE1)) {
                    return null
                }
                val sectorShift = readLeUInt16(header, 30)
                if (sectorShift != 9 && sectorShift != 12) return null
                val sectorSize = 1 shl sectorShift
                val firstDirSector = readLeUInt32(header, 48)
                if (firstDirSector >= 0xFFFFFFFEL) return null

                val difat = LongArray(109) { idx -> readLeUInt32(header, 76 + idx * 4) }
                val entriesPerFatSector = (sectorSize / 4).toLong()
                val visitedSectors = HashSet<Long>()
                val sectorBuf = ByteArray(sectorSize)
                val fatEntryBuf = ByteArray(4)

                var hasWordDocument = false
                var hasExcelWorkbook = false
                var hasPowerPoint = false
                var hasEncryptionInfo = false
                var hasEncryptedPackage = false

                var currentSector = firstDirSector
                var sectorsScanned = 0
                while (currentSector < 0xFFFFFFFEL && sectorsScanned < 32 && visitedSectors.add(currentSector)) {
                    val sectorOffset = (currentSector + 1L) * sectorSize.toLong()
                    if (sectorOffset < 512L || sectorOffset + 128L > fileLen) break
                    val toRead = minOf(sectorSize.toLong(), fileLen - sectorOffset).toInt()
                    raf.seek(sectorOffset)
                    raf.readFully(sectorBuf, 0, toRead)
                    sectorsScanned++

                    val entryCount = toRead / 128
                    for (i in 0 until entryCount) {
                        val base = i * 128
                        val objType = sectorBuf[base + 66].toInt() and 0xFF
                        if (objType != 1 && objType != 2 && objType != 5) continue
                        val nameByteLen = readLeUInt16(sectorBuf, base + 64)
                        if (nameByteLen < 2 || nameByteLen > 64 || (nameByteLen and 1) != 0) continue
                        val entryName = String(sectorBuf, base, nameByteLen - 2, Charsets.UTF_16LE)
                            .trim('\u0000')
                            .lowercase(Locale.ROOT)
                        when (entryName) {
                            "worddocument" -> hasWordDocument = true
                            "workbook", "book" -> hasExcelWorkbook = true
                            "powerpoint document" -> hasPowerPoint = true
                            "encryptioninfo" -> hasEncryptionInfo = true
                            "encryptedpackage" -> hasEncryptedPackage = true
                        }
                    }

                    if (hasWordDocument || hasExcelWorkbook || hasPowerPoint || (hasEncryptionInfo && hasEncryptedPackage)) {
                        break
                    }

                    val fatIdx = (currentSector / entriesPerFatSector).toInt()
                    if (fatIdx !in 0 until difat.size) break
                    val fatSector = difat[fatIdx]
                    if (fatSector >= 0xFFFFFFFEL) break
                    val fatOffset = (fatSector + 1L) * sectorSize.toLong() + (currentSector % entriesPerFatSector) * 4L
                    if (fatOffset < 512L || fatOffset + 4L > fileLen) break
                    raf.seek(fatOffset)
                    raf.readFully(fatEntryBuf)
                    currentSector = readLeUInt32(fatEntryBuf, 0)
                }

                when {
                    hasWordDocument -> inferOfficeHintFromFileName(file.name, setOf("doc", "dot", "wps", "wpt")) ?: "doc"
                    hasExcelWorkbook -> inferOfficeHintFromFileName(file.name, setOf("xls", "xlt", "et", "ett")) ?: "xls"
                    hasPowerPoint -> inferOfficeHintFromFileName(file.name, setOf("ppt", "pot", "pps", "dps")) ?: "ppt"
                    hasEncryptionInfo && hasEncryptedPackage -> {
                        inferOfficeHintFromFileName(
                            file.name,
                            setOf("docx", "docm", "dotx", "xlsx", "xlsm", "xlsb", "xltx", "pptx", "pptm", "potx", "ppsx")
                        ) ?: "docx"
                    }
                    else -> null
                }
            }
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Deep-structure detector that identifies a genuine Office document REGARDLESS of its current
     * filename extension (e.g., a .docx/.xlsx/.pptx/.doc/.xls/.ppt/.odt/.ods/.odp/.rtf file whose
     * extension was renamed to .zip/.7z/.rar/.tar/.001/.bin).
     */
    fun detectRealOfficeDocumentExtension(file: File): String? {
        if (!file.exists() || !file.isFile || file.length() < 5L) return null

        val header = ByteArray(8)
        val bytesRead = try {
            FileInputStream(file).use { it.read(header) }
        } catch (_: Throwable) {
            0
        }
        if (bytesRead < 4) return null

        // 1. RTF document: {\rtf
        if (bytesRead >= 5 && asciiAt(header, bytesRead, 0, "{\\rtf")) {
            return "rtf"
        }

        // 2. OLE2 Compound Document (.doc/.xls/.ppt/.wps/.et/.dps & encrypted OOXML)
        if (bytesRead >= 8 && bytesMatch(header, bytesRead, 0, 0xD0, 0xCF, 0x11, 0xE0, 0xA1, 0xB1, 0x1A, 0xE1)) {
            return detectOle2OfficeDocumentExtension(file)
        }

        // 3. Standard ZIP container (PK\x03\x04) -> OOXML or OpenDocument
        if (!bytesMatch(header, bytesRead, 0, 0x50, 0x4B, 0x03, 0x04)) {
            return null
        }

        return try {
            java.util.zip.ZipFile(file).use { zf ->
                var hasContentTypes = false
                var hasRels = false
                var hasWordDoc = false
                var hasWordDir = false
                var hasWordVba = false
                var hasXlWorkbook = false
                var hasXlBinary = false
                var hasXlDir = false
                var hasXlVba = false
                var hasPptPres = false
                var hasPptDir = false
                var hasPptVba = false
                var mimetypeEntry: java.util.zip.ZipEntry? = null
                var hasOdfContentXml = false
                var hasOdfManifest = false

                var scanned = 0
                val entries = zf.entries()
                while (entries.hasMoreElements() && scanned < 512) {
                    val entry = entries.nextElement()
                    val name = entry.name.replace('\\', '/').lowercase(Locale.ROOT)
                    scanned++
                    when {
                        name == "[content_types].xml" -> hasContentTypes = true
                        name == "_rels/.rels" -> hasRels = true
                        name == "word/document.xml" -> {
                            hasWordDoc = true
                            hasWordDir = true
                        }
                        name == "word/vbaproject.bin" -> {
                            hasWordVba = true
                            hasWordDir = true
                        }
                        name.startsWith("word/") -> hasWordDir = true
                        name == "xl/workbook.xml" -> {
                            hasXlWorkbook = true
                            hasXlDir = true
                        }
                        name == "xl/workbook.bin" -> {
                            hasXlBinary = true
                            hasXlDir = true
                        }
                        name == "xl/vbaproject.bin" -> {
                            hasXlVba = true
                            hasXlDir = true
                        }
                        name.startsWith("xl/") -> hasXlDir = true
                        name == "ppt/presentation.xml" -> {
                            hasPptPres = true
                            hasPptDir = true
                        }
                        name == "ppt/vbaproject.bin" -> {
                            hasPptVba = true
                            hasPptDir = true
                        }
                        name.startsWith("ppt/") -> hasPptDir = true
                        name == "mimetype" && !entry.isDirectory -> mimetypeEntry = entry
                        name == "content.xml" -> hasOdfContentXml = true
                        name == "meta-inf/manifest.xml" -> hasOdfManifest = true
                    }
                }

                if (hasContentTypes) {
                    when {
                        hasWordDoc || (hasWordDir && hasRels) -> {
                            if (hasWordVba) return "docm"
                            return inferOfficeHintFromFileName(file.name, setOf("docx", "dotx")) ?: "docx"
                        }
                        hasXlBinary -> return "xlsb"
                        hasXlWorkbook || (hasXlDir && hasRels) -> {
                            if (hasXlVba) return "xlsm"
                            return inferOfficeHintFromFileName(file.name, setOf("xlsx", "xltx")) ?: "xlsx"
                        }
                        hasPptPres || (hasPptDir && hasRels) -> {
                            if (hasPptVba) return "pptm"
                            return inferOfficeHintFromFileName(file.name, setOf("pptx", "potx", "ppsx")) ?: "pptx"
                        }
                    }
                }

                if (mimetypeEntry != null && mimetypeEntry.size in 1L..256L) {
                    val mimeStr = try {
                        zf.getInputStream(mimetypeEntry).use { ins ->
                            val buf = ByteArray(128)
                            val n = ins.read(buf)
                            if (n > 0) String(buf, 0, n, Charsets.UTF_8).trim().lowercase(Locale.ROOT) else ""
                        }
                    } catch (_: Throwable) {
                        ""
                    }
                    when {
                        mimeStr.startsWith("application/vnd.oasis.opendocument.text") -> return "odt"
                        mimeStr.startsWith("application/vnd.oasis.opendocument.spreadsheet") -> return "ods"
                        mimeStr.startsWith("application/vnd.oasis.opendocument.presentation") -> return "odp"
                    }
                }
                if (hasOdfContentXml && hasOdfManifest) {
                    return inferOfficeHintFromFileName(file.name, setOf("odt", "ods", "odp")) ?: "odt"
                }
                null
            }
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Distinguishes a genuine Office document (.docx/.xlsx/.pptx/.doc/.xls/.ppt/.wps/.odt/etc.)
     * from a real compressed archive whose suffix was renamed to an Office extension.
     * Returns the detected archive extension (e.g. "zip", "7z", "rar") if disguised, or null if genuine Office.
     */
    fun detectDisguisedArchiveInOfficeFile(file: File): String? {
        if (!file.exists() || !file.isFile) return null
        val extLower = file.extension.lowercase(Locale.ROOT)
        if (extLower !in OFFICE_DOCUMENT_EXTS) return null

        val header = ByteArray(16)
        val bytesRead = try {
            FileInputStream(file).use { it.read(header) }
        } catch (_: Throwable) {
            0
        }
        if (bytesRead < 4) return null

        // Legacy OLE2 Office (.doc/.xls/.ppt/.wps/.et/.dps) and encrypted OOXML (.docx/.xlsx/.pptx)
        if (bytesMatch(header, bytesRead, 0, 0xD0, 0xCF, 0x11, 0xE0)) {
            return null
        }

        val magicExt = try {
            FileInputStream(file).use { detectExtension(it) }?.lowercase(Locale.ROOT)
        } catch (_: Throwable) {
            null
        } ?: return null

        if (!isDetectedArchiveExtension(magicExt)) {
            return null
        }

        // Non-ZIP archive magic (7z, rar, gz, bz2, xz, zst, tar, cab, wim) cannot be a genuine Office file
        if (magicExt != "zip") {
            return magicExt
        }

        // ZIP magic (PK..): check split ZIP first
        val splitInsp = try {
            SplitArchiveBinaryInspector.inspectSingleFile(file)
        } catch (_: Throwable) {
            null
        }
        if (splitInsp?.format == SplitArchiveBinaryInspector.BinaryArchiveFormat.ZIP &&
            splitInsp.verdict == SplitArchiveBinaryInspector.BinarySplitVerdict.TRUE_MULTI_VOLUME
        ) {
            return "zip"
        }

        // Inspect ZIP Central Directory entry names only (zero decompression)
        return try {
            java.util.zip.ZipFile(file).use { zf ->
                var hasContentTypes = false
                var hasOfficePayload = false
                var hasOdfMimetype = false
                var hasOdfContentXml = false
                var hasOdfManifest = false
                var scanned = 0
                val entries = zf.entries()
                while (entries.hasMoreElements() && scanned < 256) {
                    val name = entries.nextElement().name.replace('\\', '/').lowercase(Locale.ROOT)
                    scanned++
                    if (name == "[content_types].xml") hasContentTypes = true
                    if (name.startsWith("word/") || name.startsWith("xl/") || name.startsWith("ppt/") ||
                        name.startsWith("docprops/") || name == "_rels/.rels"
                    ) {
                        hasOfficePayload = true
                    }
                    if (name == "mimetype") hasOdfMimetype = true
                    if (name == "content.xml") hasOdfContentXml = true
                    if (name == "meta-inf/manifest.xml") hasOdfManifest = true
                    if ((hasContentTypes && hasOfficePayload) || (hasOdfMimetype && hasOdfContentXml) || (hasOdfContentXml && hasOdfManifest)) {
                        return null
                    }
                }
                if (scanned == 0) {
                    null
                } else if (hasContentTypes || hasOdfMimetype) {
                    null
                } else {
                    "zip"
                }
            }
        } catch (_: Throwable) {
            null
        }
    }

    fun detectExtension(file: File): String? {
        if (!file.exists() || file.isDirectory) return null
        val officeExt = try {
            detectRealOfficeDocumentExtension(file)
        } catch (_: Throwable) {
            null
        }
        if (officeExt != null) return officeExt
        return try {
            FileInputStream(file).use { detectExtension(it) }
        } catch (_: Exception) {
            null
        }
    }

    fun isExtensionEquivalent(declaredExt: String, detectedExt: String): Boolean {
        val e1 = declaredExt.lowercase(Locale.ROOT).trimStart('.')
        val e2 = detectedExt.lowercase(Locale.ROOT).trimStart('.')
        if (e1.isEmpty() || e2.isEmpty()) return false
        if (e1 == e2) return true
        if (e2 in OFFICE_DOCUMENT_EXTS) {
            return OFFICE_EQUIVALENT_FAMILIES.any { family -> e1 in family && e2 in family }
        }
        return COMPATIBLE_EXT_GROUPS.any { group -> e1 in group && e2 in group }
    }

    private fun getCompatibleExtensionsFor(detectedExt: String): List<String> {
        val lower = detectedExt.lowercase(Locale.ROOT)
        if (lower in OFFICE_DOCUMENT_EXTS) {
            val family = OFFICE_EQUIVALENT_FAMILIES.firstOrNull { lower in it }
            return family?.sortedByDescending { it.length } ?: listOf(lower)
        }
        val group = COMPATIBLE_EXT_GROUPS.firstOrNull { lower in it }
        return group?.sortedByDescending { it.length } ?: listOf(lower)
    }

    private fun matchObfuscatedSegmentToCompatibleExt(
        rawSegment: String,
        compatExts: List<String>,
        isLastSegment: Boolean
    ): String? {
        if (rawSegment.isEmpty()) return null
        val lower = rawSegment.lowercase(Locale.ROOT)
        val noDel = DELETE_NOISE_REGEX.replace(rawSegment, "").lowercase(Locale.ROOT)
        val alnum = noDel.filter { it in 'a'..'z' || it in '0'..'9' }
        val tokens = NON_ALNUM_SEP_REGEX.split(noDel).filter { it.isNotEmpty() }

        for (ext in compatExts) {
            if (lower == ext || noDel == ext || alnum == ext) return ext
        }
        if (tokens.size <= 3 && rawSegment.length <= 20) {
            for (ext in compatExts) {
                if (tokens.any { it == ext }) return ext
            }
        }
        if (alnum.length <= 14 && (isLastSegment || rawSegment.length <= 14)) {
            for (ext in compatExts) {
                if (ext.length < 3 && ext != "7z") continue
                if (alnum.startsWith(ext) || alnum.endsWith(ext)) return ext
            }
        }
        return null
    }

    fun resolveCorrectedFileName(
        file: File,
        detectedMagicExt: String?,
        siblingFiles: List<File> = emptyList(),
        siblingMagicResolver: (File) -> String? = { detectExtension(it) },
        readableFileProvider: (File) -> File = { it }
    ): String? {
        val fileName = file.name
        if (fileName.isEmpty()) return null

        val binaryResult = try {
            SplitArchiveBinaryCorrector.resolveBinarySplitCorrection(
                file = file,
                siblingFiles = siblingFiles,
                readableFileProvider = readableFileProvider,
                magicExtResolver = siblingMagicResolver
            )
        } catch (_: Throwable) {
            null
        }
        if (binaryResult != null && binaryResult.handledAuthoritatively) {
            return binaryResult.correctedName
        }

        val normalizedArchive = SplitArchiveNameUtils.normalizeArchiveFileName(fileName)
        val canonicalSplitOrArchive = SplitArchiveNameUtils.toCanonicalCorrectedSplitFileName(fileName)
        val isSplitNormalized = SplitArchiveNameUtils.isSplitArchiveFileName(normalizedArchive)
        val isDetectedNonArchive = detectedMagicExt != null && !isDetectedArchiveExtension(detectedMagicExt)

        if (!isDetectedNonArchive) {
            if (canonicalSplitOrArchive != null) {
                val rawLastExt = file.extension.lowercase(Locale.ROOT)
                if (isSplitNormalized) {
                    val isGenuineNonArchiveTrailing = detectedMagicExt != null &&
                        detectedMagicExt !in ARCHIVE_MAGIC_EXTS &&
                        rawLastExt.isNotEmpty() &&
                        isExtensionEquivalent(rawLastExt, detectedMagicExt)
                    if (!isGenuineNonArchiveTrailing) {
                        return canonicalSplitOrArchive
                    }
                } else {
                    val canonicalExt = canonicalSplitOrArchive.substringAfterLast('.', "").lowercase(Locale.ROOT)
                    if (detectedMagicExt == null || isExtensionEquivalent(canonicalExt, detectedMagicExt)) {
                        return canonicalSplitOrArchive
                    }
                }
            } else if (isSplitNormalized) {
                return null
            }
        }

        val bareDisguised = SplitArchiveNameUtils.parseBareNumericDisguisedName(fileName)
        if (bareDisguised != null) {
            val (stem, digits, trailingExt) = bareDisguised
            if (detectedMagicExt != null && isExtensionEquivalent(trailingExt, detectedMagicExt)) return null
            if (detectedMagicExt != null && detectedMagicExt in ARCHIVE_MAGIC_EXTS) return "$stem.$digits"
            if (detectedMagicExt == null) {
                val allSiblings = buildList {
                    addAll(siblingFiles)
                    file.parentFile?.listFiles()?.let { addAll(it) }
                }.distinctBy { it.absolutePath }

                val hasArchiveSplitSibling = allSiblings.any { sibling ->
                    if (sibling.isDirectory || sibling.absolutePath == file.absolutePath) return@any false
                    val sibNormExt = SplitArchiveNameUtils.getNormalizedExtension(sibling)
                    if (sibNormExt.matches(Regex("^\\d{3,5}$")) &&
                        SplitArchiveNameUtils.getNormalizedNameWithoutExtension(sibling).equals(stem, ignoreCase = true)
                    ) return@any true
                    val sibDisguised = SplitArchiveNameUtils.parseBareNumericDisguisedName(sibling.name)
                    if (sibDisguised != null && sibDisguised.first.equals(stem, ignoreCase = true)) {
                        val sibMagic = siblingMagicResolver(sibling)
                        if (sibMagic != null && sibMagic in ARCHIVE_MAGIC_EXTS) return@any true
                    }
                    false
                }
                if (hasArchiveSplitSibling) return "$stem.$digits"
            }
        }

        val currentExt = file.extension.lowercase(Locale.ROOT)
        val disguisedArchiveInOffice = if (currentExt in OFFICE_DOCUMENT_EXTS) {
            try {
                detectDisguisedArchiveInOfficeFile(readableFileProvider(file))
            } catch (_: Throwable) {
                null
            }
        } else {
            null
        }

        if (currentExt in OFFICE_DOCUMENT_EXTS &&
            disguisedArchiveInOffice == null &&
            detectedMagicExt?.lowercase(Locale.ROOT) == "zip"
        ) {
            return null
        }

        val realExt = (disguisedArchiveInOffice ?: detectedMagicExt)?.lowercase(Locale.ROOT) ?: return null
        if (disguisedArchiveInOffice == null && currentExt.isNotEmpty() && isExtensionEquivalent(currentExt, realExt)) {
            return null
        }

        val compatExts = getCompatibleExtensionsFor(realExt)
        val segments = fileName.split('.')
        if (segments.size >= 2 && segments[0].isNotEmpty()) {
            val minIdx = maxOf(1, segments.size - 3)
            for (idx in segments.size - 1 downTo minIdx) {
                val matchedExt = matchObfuscatedSegmentToCompatibleExt(
                    rawSegment = segments[idx],
                    compatExts = compatExts,
                    isLastSegment = idx == segments.size - 1
                )
                if (matchedExt != null) {
                    val stem = segments.subList(0, idx).joinToString(".")
                    if (stem.isNotEmpty()) {
                        val candidate = "$stem.$matchedExt"
                        return if (candidate != fileName) candidate else null
                    }
                }
            }
            val candidate = "${file.nameWithoutExtension}.$realExt"
            return if (candidate != fileName) candidate else null
        }

        return "$fileName.$realExt"
    }

    fun resolveBatchCorrectedFileNames(files: List<File>): Map<String, String?> {
        val magicCache = HashMap<String, String?>(files.size)
        val magicResolver: (File) -> String? = { target ->
            magicCache.getOrPut(target.absolutePath) { detectExtension(target) }
        }
        val binaryPlan = try {
            SplitArchiveBinaryCorrector.planBatchBinarySplitCorrections(
                files = files,
                magicExtResolver = magicResolver
            )
        } catch (_: Throwable) {
            emptyMap()
        }

        val result = LinkedHashMap<String, String?>(files.size)
        for (file in files) {
            val binRes = binaryPlan[file.absolutePath]
            result[file.absolutePath] = if (binRes != null && binRes.handledAuthoritatively) {
                binRes.correctedName
            } else {
                resolveCorrectedFileName(
                    file = file,
                    detectedMagicExt = magicResolver(file),
                    siblingFiles = files,
                    siblingMagicResolver = magicResolver
                )
            }
        }
        return result
    }

    /**
     * Checks whether [file] is an `_ANGITQ_MENC_` AES-256-CBC encrypted disguised PNG created by AngiTQ工具箱.
     */
    fun isEncryptedVideoPng(file: File): Boolean {
        if (!file.exists() || file.isDirectory || file.length() < 81) return false
        return try {
            FileInputStream(file).use { fis ->
                val buffer = ByteArray(81)
                if (fis.read(buffer) < 81) return false
                for (i in 0 until 68) {
                    if (buffer[i] != PNG_1X1_HEADER[i]) return false
                }
                val sigBytes = MENC_SIGNATURE.toByteArray(Charsets.UTF_8)
                for (i in 0 until 13) {
                    if (buffer[68 + i] != sigBytes[i]) return false
                }
                true
            }
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Encrypts any file into an `_ANGITQ_MENC_` AES-256-CBC disguised PNG (100% compatible with Android AngiTQ工具箱).
     */
    fun encryptVideoDisguise(sourceFile: File, password: String, outFile: File): File {
        require(sourceFile.exists() && sourceFile.isFile) { "源文件不存在" }
        require(password.isNotEmpty()) { "加密密码不能为空" }
        val nameBytes = sourceFile.name.toByteArray(Charsets.UTF_8)
        require(nameBytes.size in 1..255) { "文件名过长（UTF-8 需不超过 255 字节）" }

        val iv = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val keyBytes = MessageDigest.getInstance("SHA-256").digest(password.toByteArray(Charsets.UTF_8))
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding").apply {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(keyBytes, "AES"), IvParameterSpec(iv))
        }

        outFile.parentFile?.mkdirs()
        FileOutputStream(outFile).use { fos ->
            fos.write(PNG_1X1_HEADER)
            fos.write(MENC_SIGNATURE.toByteArray(Charsets.UTF_8))
            fos.write(nameBytes.size)
            fos.write(nameBytes)
            fos.write(iv)
            CipherOutputStream(fos, cipher).use { cos ->
                FileInputStream(sourceFile).use { fis ->
                    val buffer = ByteArray(65536)
                    var read: Int
                    while (fis.read(buffer).also { read = it } != -1) {
                        cos.write(buffer, 0, read)
                    }
                }
            }
        }
        return outFile
    }

    /**
     * Decrypts an `_ANGITQ_MENC_` AES-256-CBC disguised PNG back to its original filename and content.
     */
    fun decryptVideoDisguise(sourceFile: File, password: String, outDir: File): File? {
        if (!sourceFile.exists() || sourceFile.isDirectory) return null
        FileInputStream(sourceFile).use { fis ->
            val headerBuffer = ByteArray(81)
            if (fis.read(headerBuffer) < 81) return null
            val sigBytes = MENC_SIGNATURE.toByteArray(Charsets.UTF_8)
            for (i in 0 until 13) {
                if (headerBuffer[68 + i] != sigBytes[i]) return null
            }
            val fileLen = fis.read()
            if (fileLen <= 0 || fileLen > 255) return null
            val filenameBytes = ByteArray(fileLen)
            if (fis.read(filenameBytes) < fileLen) return null
            val rawName = String(filenameBytes, Charsets.UTF_8)
            val safeName = File(rawName).name.ifBlank { "restored_file.bin" }

            val iv = ByteArray(16)
            if (fis.read(iv) < 16) return null

            val keyBytes = MessageDigest.getInstance("SHA-256").digest(password.toByteArray(Charsets.UTF_8))
            val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding").apply {
                init(Cipher.DECRYPT_MODE, SecretKeySpec(keyBytes, "AES"), IvParameterSpec(iv))
            }

            if (!outDir.exists()) outDir.mkdirs()
            var finalDestFile = File(outDir, safeName)
            if (finalDestFile.exists()) {
                val base = safeName.substringBeforeLast('.')
                val ext = safeName.substringAfterLast('.', "")
                val extDot = if (ext.isNotEmpty() && ext != safeName) ".$ext" else ""
                var count = 1
                while (finalDestFile.exists()) {
                    finalDestFile = File(outDir, "${base}_$count$extDot")
                    count++
                }
            }

            FileOutputStream(finalDestFile).use { fos ->
                CipherInputStream(fis, cipher).use { cis ->
                    val buffer = ByteArray(65536)
                    var bytesRead: Int
                    try {
                        while (cis.read(buffer).also { bytesRead = it } != -1) {
                            fos.write(buffer, 0, bytesRead)
                        }
                    } catch (e: Exception) {
                        runCatching { fos.close() }
                        runCatching { cis.close() }
                        finalDestFile.delete()
                        throw e
                    }
                }
            }
            return finalDestFile
        }
    }
}
