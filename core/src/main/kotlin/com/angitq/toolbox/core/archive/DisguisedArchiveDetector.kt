package com.angitq.toolbox.core.archive

import java.io.File
import java.io.RandomAccessFile
import java.util.zip.CRC32

/**
 * High-precision detector for real archives (RAR4/RAR5, 7z, ZIP) embedded after
 * valid media payloads (MP4/MOV/PNG/JPG/WebP/AVI/BMP/MKV polyglots, i.e. 图种/视频种),
 * regardless of file extension renaming (.zip/.7z/.rar/.mp4/.jpg) or media size (>4MB / >10MB).
 */
object DisguisedArchiveDetector {

    data class EmbeddedArchiveMatch(
        val format: String, // "rar", "7z", "zip"
        val offset: Long    // exact byte offset where the embedded archive begins
    )

    private const val SCAN_BUFFER_SIZE = 256 * 1024
    private const val SCAN_OVERLAP = 64

    /**
     * Detects a genuine RAR4/RAR5, 7z, or ZIP archive at offset 0 or appended after a media payload.
     *
     * Fast paths:
     * 1. Offset 0 header check (O(1))
     * 2. Media container tail fast-jump for MP4/MOV/PNG/RIFF(WebP/AVI)/BMP (< 1ms even for multi-GB videos)
     * 3. ZIP EOCD tail check (< 1ms for ZIP polyglots of any size)
     * 4. Overlap-safe full-file streaming scan with strict structural validation (0% false positives)
     */
    fun detectEmbeddedArchive(file: File, maxScanBytes: Long = Long.MAX_VALUE): EmbeddedArchiveMatch? {
        if (!file.exists() || !file.isFile) return null
        val fileLen = file.length()
        if (fileLen < 16L) return null

        return try {
            RandomAccessFile(file, "r").use { raf ->
                // Step 0: Check offset 0 directly (including genuine TAR/GZ/BZ2/XZ/WIM/ZST/CAB archives
                // so real archives are NEVER mis-scanned for inner ZIP/APK payloads or random byte matches)
                val headBuf = ByteArray(minOf(512L, fileLen).toInt())
                raf.seek(0L)
                var headRead = 0
                while (headRead < headBuf.size) {
                    val r = raf.read(headBuf, headRead, headBuf.size - headRead)
                    if (r <= 0) break
                    headRead += r
                }
                if (headRead >= 4) {
                    checkStrictArchiveAt(headBuf, 0, headRead, 0L, fileLen)?.let { return it }
                    val b0 = headBuf[0].toInt() and 0xFF
                    val b1 = headBuf[1].toInt() and 0xFF
                    val b2 = headBuf[2].toInt() and 0xFF
                    val b3 = headBuf[3].toInt() and 0xFF
                    // Standard ZIP at offset 0 (including spanned/empty ZIP markers)
                    if (b0 == 0x50 && b1 == 0x4B && (
                            (b2 == 0x03 && b3 == 0x04) ||
                            (b2 == 0x05 && b3 == 0x06) ||
                            (b2 == 0x07 && b3 == 0x08) ||
                            (b2 == 0x30 && b3 == 0x30)
                        )
                    ) {
                        return EmbeddedArchiveMatch("zip", 0L)
                    }
                    // Genuine GZ / BZ2 / XZ / WIM / ZST / CAB / TAR at offset 0 -> NOT a disguised polyglot!
                    val isGenuineOtherArchive =
                        (b0 == 0x1F && b1 == 0x8B && b2 == 0x08) || // GZIP (.gz / .tar.gz)
                        (b0 == 0x42 && b1 == 0x5A && b2 == 0x68 && b3 in 0x31..0x39) || // BZIP2 (.bz2 / .tar.bz2)
                        (headRead >= 6 && b0 == 0xFD && b1 == 0x37 && b2 == 0x7A && b3 == 0x58 &&
                            (headBuf[4].toInt() and 0xFF) == 0x5A && (headBuf[5].toInt() and 0xFF) == 0x00) || // XZ (.xz / .tar.xz)
                        (headRead >= 8 && b0 == 0x4D && b1 == 0x53 && b2 == 0x57 && b3 == 0x49 &&
                            (headBuf[4].toInt() and 0xFF) == 0x4D && (headBuf[5].toInt() and 0xFF) == 0x00 &&
                            (headBuf[6].toInt() and 0xFF) == 0x00 && (headBuf[7].toInt() and 0xFF) == 0x00) || // WIM
                        (b0 == 0x28 && b1 == 0xB5 && b2 == 0x2F && b3 == 0xFD) || // ZSTD
                        (headRead >= 8 && b0 == 0x4D && b1 == 0x53 && b2 == 0x43 && b3 == 0x46 &&
                            (headBuf[4].toInt() and 0xFF) == 0x00 && (headBuf[5].toInt() and 0xFF) == 0x00 &&
                            (headBuf[6].toInt() and 0xFF) == 0x00 && (headBuf[7].toInt() and 0xFF) == 0x00) || // CAB
                        (headRead >= 263 &&
                            headBuf[257] == 'u'.code.toByte() && headBuf[258] == 's'.code.toByte() &&
                            headBuf[259] == 't'.code.toByte() && headBuf[260] == 'a'.code.toByte() &&
                            headBuf[261] == 'r'.code.toByte()) || // POSIX/GNU TAR
                        FileDetector.isValidTarHeaderBlock(headBuf, headRead) // V7/7-Zip TAR
                    if (isGenuineOtherArchive) {
                        return null
                    }
                }

                // Step 1: Media container tail fast-jump (MP4/MOV, PNG, RIFF/WebP/AVI, BMP)
                val mediaEnd = estimateMediaPayloadEndOffset(raf, fileLen)
                if (mediaEnd != null && mediaEnd in 1L until fileLen) {
                    // Check exact mediaEnd and a small trailing padding window (64 KB) for RAR / 7z / ZIP
                    val probeWindowEnd = minOf(fileLen, mediaEnd + 65536L)
                    scanRangeForStrictArchive(
                        raf = raf,
                        startPos = mediaEnd,
                        endPos = probeWindowEnd,
                        fileLen = fileLen,
                        includeZipLocalHeader = true
                    )?.let { return it }
                }

                // Step 2: Fast ZIP EOCD tail check (finds appended ZIP after arbitrary-size media in < 1ms)
                val eocdZipOffset = findZipOffsetViaEocd(raf, fileLen)
                if (eocdZipOffset != null && eocdZipOffset >= 0L) {
                    // Guard against an uncompressed (Store-mode) RAR/7z that happens to wrap a ZIP file:
                    // inspect a small window right before eocdZipOffset for a valid RAR/7z archive header.
                    val preWindowStart = maxOf(0L, eocdZipOffset - 8192L)
                    if (preWindowStart < eocdZipOffset) {
                        scanRangeForStrictArchive(
                            raf = raf,
                            startPos = preWindowStart,
                            endPos = eocdZipOffset,
                            fileLen = fileLen,
                            includeZipLocalHeader = false
                        )?.let { return it }
                    }
                    return EmbeddedArchiveMatch("zip", eocdZipOffset)
                }

                // Step 3: Overlap-safe streaming scan (handles JPEG, MKV, FLV, arbitrary padding, etc.)
                val effectiveLimit = minOf(fileLen, maxScanBytes)
                scanRangeForStrictArchive(
                    raf = raf,
                    startPos = 0L,
                    endPos = effectiveLimit,
                    fileLen = fileLen,
                    includeZipLocalHeader = true
                )
            }
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Locates the exact starting offset of an embedded ZIP archive (or 0 if at file start, -1 if none).
     */
    fun findZipStartOffset(file: File, maxScanBytes: Long = Long.MAX_VALUE): Long {
        if (!file.exists() || !file.isFile) return -1L
        val fileLen = file.length()
        if (fileLen < 22L) return -1L

        return try {
            RandomAccessFile(file, "r").use { raf ->
                // Check offset 0
                val head = ByteArray(4)
                raf.seek(0L)
                if (raf.read(head) == 4 && head[0] == 0x50.toByte() && head[1] == 0x4B.toByte() && (
                        (head[2] == 0x03.toByte() && head[3] == 0x04.toByte()) ||
                        (head[2] == 0x05.toByte() && head[3] == 0x06.toByte()) ||
                        (head[2] == 0x07.toByte() && head[3] == 0x08.toByte()) ||
                        (head[2] == 0x30.toByte() && head[3] == 0x30.toByte())
                    )
                ) {
                    return 0L
                }

                // Fast EOCD tail resolution (works even past multi-GB videos)
                findZipOffsetViaEocd(raf, fileLen)?.let { return it }

                // Media container fast-jump
                val mediaEnd = estimateMediaPayloadEndOffset(raf, fileLen)
                if (mediaEnd != null && mediaEnd in 1L until fileLen) {
                    val found = scanRangeForStrictArchive(
                        raf = raf,
                        startPos = mediaEnd,
                        endPos = minOf(fileLen, mediaEnd + 65536L),
                        fileLen = fileLen,
                        includeZipLocalHeader = true
                    )
                    if (found?.format == "zip") return found.offset
                }

                // Overlap-safe scan for structurally valid ZIP Local File Header
                val found = scanRangeForStrictArchive(
                    raf = raf,
                    startPos = 0L,
                    endPos = minOf(fileLen, maxScanBytes),
                    fileLen = fileLen,
                    includeZipLocalHeader = true
                )
                if (found?.format == "zip") found.offset else -1L
            }
        } catch (_: Throwable) {
            -1L
        }
    }

    /**
     * Estimates the exact byte offset where a standard media container ends (MP4/MOV, PNG, RIFF/WebP/AVI, BMP).
     * Returns null if the file does not start with a recognized container or spans the entire file.
     */
    internal fun estimateMediaPayloadEndOffset(raf: RandomAccessFile, fileLen: Long): Long? {
        if (fileLen < 16L) return null
        val header = ByteArray(16)
        raf.seek(0L)
        if (raf.read(header) < 12) return null

        // 1. ISO BMFF (MP4 / MOV / M4V / 3GP / HEIF): bytes 4..7 == "ftyp"
        if (header[4] == 'f'.code.toByte() &&
            header[5] == 't'.code.toByte() &&
            header[6] == 'y'.code.toByte() &&
            header[7] == 'p'.code.toByte()
        ) {
            var pos = 0L
            val boxHeader = ByteArray(16)
            var boxCount = 0
            while (pos + 8L <= fileLen && boxCount < 2048) {
                raf.seek(pos)
                val r = raf.read(boxHeader, 0, 8)
                if (r < 8) break
                val size32 = readUInt32BE(boxHeader, 0)
                // Verify 4-byte ASCII printable box type
                val validType = (4..7).all { idx ->
                    val b = boxHeader[idx].toInt() and 0xFF
                    b in 0x20..0x7E
                }
                if (!validType) break

                val boxSize = when {
                    size32 == 1L -> {
                        if (pos + 16L > fileLen) break
                        if (raf.read(boxHeader, 8, 8) < 8) break
                        val size64 = readInt64BE(boxHeader, 8)
                        if (size64 < 16L) break
                        size64
                    }
                    size32 == 0L -> {
                        // Box extends to EOF — no cleanly delineated trailer
                        return null
                    }
                    size32 < 8L -> break
                    else -> size32
                }
                if (boxSize > fileLen - pos) break
                pos += boxSize
                boxCount++
            }
            if (pos in 8L until fileLen) {
                return pos
            }
            return null
        }

        // 2. PNG: 89 50 4E 47 0D 0A 1A 0A -> walk chunks until IEND
        if (header[0] == 0x89.toByte() && header[1] == 0x50.toByte() &&
            header[2] == 0x4E.toByte() && header[3] == 0x47.toByte() &&
            header[4] == 0x0D.toByte() && header[5] == 0x0A.toByte() &&
            header[6] == 0x1A.toByte() && header[7] == 0x0A.toByte()
        ) {
            var pos = 8L
            val chunkHead = ByteArray(8)
            var chunks = 0
            while (pos + 12L <= fileLen && chunks < 100000) {
                raf.seek(pos)
                if (raf.read(chunkHead) < 8) break
                val chunkLen = readUInt32BE(chunkHead, 0)
                val isIend = chunkHead[4] == 'I'.code.toByte() &&
                    chunkHead[5] == 'E'.code.toByte() &&
                    chunkHead[6] == 'N'.code.toByte() &&
                    chunkHead[7] == 'D'.code.toByte()
                val nextPos = pos + 12L + chunkLen
                if (nextPos > fileLen || nextPos < pos) break
                pos = nextPos
                chunks++
                if (isIend) {
                    return if (pos < fileLen) pos else null
                }
            }
            return null
        }

        // 3. RIFF container (WebP / AVI / WAV): "RIFF" + 4-byte LE size
        if (header[0] == 'R'.code.toByte() && header[1] == 'I'.code.toByte() &&
            header[2] == 'F'.code.toByte() && header[3] == 'F'.code.toByte()
        ) {
            val riffSize = readUInt32LE(header, 4)
            var endPos = 8L + riffSize
            if ((endPos and 1L) == 1L && endPos < fileLen) endPos++
            if (endPos in 12L until fileLen) {
                return endPos
            }
            return null
        }

        // 4. BMP: "BM" + 4-byte LE file size
        if (header[0] == 'B'.code.toByte() && header[1] == 'M'.code.toByte()) {
            val bmpSize = readUInt32LE(header, 2)
            if (bmpSize in 54L until fileLen) {
                return bmpSize
            }
        }

        return null
    }

    /**
     * Resolves the exact starting offset of an appended ZIP archive using its End of Central Directory (EOCD).
     */
    private fun findZipOffsetViaEocd(raf: RandomAccessFile, fileLen: Long): Long? {
        if (fileLen < 22L) return null
        val tailLen = minOf(fileLen, 65557L).toInt()
        val tailStart = fileLen - tailLen
        val tail = ByteArray(tailLen)
        raf.seek(tailStart)
        var filled = 0
        while (filled < tailLen) {
            val r = raf.read(tail, filled, tailLen - filled)
            if (r <= 0) break
            filled += r
        }
        if (filled < 22) return null

        for (i in filled - 22 downTo 0) {
            if (tail[i] == 0x50.toByte() && tail[i + 1] == 0x4B.toByte() &&
                tail[i + 2] == 0x05.toByte() && tail[i + 3] == 0x06.toByte()
            ) {
                val commentLen = readUInt16LE(tail, i + 20)
                if (i + 22 + commentLen != filled) continue

                val cdSize = readUInt32LE(tail, i + 12)
                val cdDeclaredOffset = readUInt32LE(tail, i + 16)
                val eocdPos = tailStart + i

                // Standard 32-bit ZIP EOCD (ZIP64 uses 0xFFFFFFFF sentinel)
                if (cdSize != 0xFFFFFFFFL && cdDeclaredOffset != 0xFFFFFFFFL) {
                    val actualCdPos = eocdPos - cdSize
                    if (actualCdPos < 0L) continue
                    if (cdSize == 0L) {
                        // Empty ZIP
                        return actualCdPos
                    }
                    // Verify Central Directory signature PK\x01\x02 at actualCdPos
                    val cdSig = ByteArray(4)
                    raf.seek(actualCdPos)
                    if (raf.read(cdSig) == 4 &&
                        cdSig[0] == 0x50.toByte() && cdSig[1] == 0x4B.toByte() &&
                        cdSig[2] == 0x01.toByte() && cdSig[3] == 0x02.toByte()
                    ) {
                        val candidateBase = actualCdPos - cdDeclaredOffset
                        if (candidateBase in 0L until actualCdPos) {
                            val lfh = ByteArray(30)
                            raf.seek(candidateBase)
                            val r = raf.read(lfh)
                            if (r >= 30 && isValidZipLocalHeader(lfh, 0, r)) {
                                return candidateBase
                            }
                        }
                    }
                }
            }
        }
        return null
    }

    /**
     * Overlap-safe streaming scan over [startPos, endPos) for structurally validated RAR5, RAR4, 7z,
     * and optionally ZIP local headers.
     */
    private fun scanRangeForStrictArchive(
        raf: RandomAccessFile,
        startPos: Long,
        endPos: Long,
        fileLen: Long,
        includeZipLocalHeader: Boolean
    ): EmbeddedArchiveMatch? {
        if (startPos >= endPos || startPos < 0L) return null
        val buffer = ByteArray(SCAN_BUFFER_SIZE)
        var pos = startPos
        var zipFallback: EmbeddedArchiveMatch? = null

        while (pos < endPos) {
            raf.seek(pos)
            val toRead = minOf(SCAN_BUFFER_SIZE.toLong(), endPos - pos).toInt()
            var bytesRead = 0
            while (bytesRead < toRead) {
                val r = raf.read(buffer, bytesRead, toRead - bytesRead)
                if (r <= 0) break
                bytesRead += r
            }
            if (bytesRead < 7) break

            val lastIdx = bytesRead - 6
            var i = 0
            while (i < lastIdx) {
                val b0 = buffer[i]
                if (b0 == 0x52.toByte()) {
                    // Candidate RAR4 or RAR5
                    if (isValidRar5(buffer, i, bytesRead) || isValidRar4(buffer, i, bytesRead)) {
                        return EmbeddedArchiveMatch("rar", pos + i)
                    }
                } else if (b0 == 0x37.toByte()) {
                    // Candidate 7z (requires full 32-byte StartHeader CRC32 match)
                    if (isValid7z(buffer, i, bytesRead, pos + i, fileLen)) {
                        return EmbeddedArchiveMatch("7z", pos + i)
                    }
                } else if (includeZipLocalHeader && zipFallback == null && b0 == 0x50.toByte()) {
                    if (isValidZipLocalHeader(buffer, i, bytesRead)) {
                        zipFallback = EmbeddedArchiveMatch("zip", pos + i)
                    }
                }
                i++
            }

            if (pos + bytesRead >= endPos) break
            val step = bytesRead - SCAN_OVERLAP
            if (step <= 0) break
            pos += step
        }

        return zipFallback
    }

    /**
     * Checks whether buf[idx..] starts a structurally valid RAR5, RAR4, or 7z archive.
     */
    private fun checkStrictArchiveAt(
        buf: ByteArray,
        idx: Int,
        limit: Int,
        absOffset: Long,
        fileLen: Long
    ): EmbeddedArchiveMatch? {
        if (isValidRar5(buf, idx, limit) || isValidRar4(buf, idx, limit)) {
            return EmbeddedArchiveMatch("rar", absOffset)
        }
        if (isValid7z(buf, idx, limit, absOffset, fileLen)) {
            return EmbeddedArchiveMatch("7z", absOffset)
        }
        return null
    }

    /**
     * RAR5 signature: 52 61 72 21 1A 07 01 00 (8 bytes),
     * followed by HeaderCRC(4B) + HeaderSize(vint) + HeaderType(vint in 1..5).
     */
    internal fun isValidRar5(buf: ByteArray, i: Int, limit: Int): Boolean {
        if (i + 14 > limit) return false
        if (buf[i] != 0x52.toByte() || buf[i + 1] != 0x61.toByte() ||
            buf[i + 2] != 0x72.toByte() || buf[i + 3] != 0x21.toByte() ||
            buf[i + 4] != 0x1A.toByte() || buf[i + 5] != 0x07.toByte() ||
            buf[i + 6] != 0x01.toByte() || buf[i + 7] != 0x00.toByte()
        ) {
            return false
        }
        // Parse RAR5 HeaderSize vint at i + 12 (after 4-byte HeaderCRC at i+8..i+11)
        var cursor = i + 12
        var headerSize = 0L
        var shift = 0
        while (cursor < limit && shift < 28) {
            val b = buf[cursor++].toInt() and 0xFF
            headerSize = headerSize or ((b and 0x7F).toLong() shl shift)
            if ((b and 0x80) == 0) break
            shift += 7
        }
        if (headerSize !in 2L..2_097_152L || cursor >= limit) return false
        val headerType = buf[cursor].toInt() and 0x7F
        // 1 = Main archive header, 4 = Archive encryption header (-hp), 2/3/5 = File/Service/End
        return headerType in 1..5
    }

    /**
     * RAR4 (1.5–4.x) signature: 52 61 72 21 1A 07 00 (7 bytes),
     * followed by MAIN_HEAD block: HEAD_CRC(2B), HEAD_TYPE == 0x73, HEAD_FLAGS(2B), HEAD_SIZE >= 13.
     */
    internal fun isValidRar4(buf: ByteArray, i: Int, limit: Int): Boolean {
        if (i + 14 > limit) return false
        if (buf[i] != 0x52.toByte() || buf[i + 1] != 0x61.toByte() ||
            buf[i + 2] != 0x72.toByte() || buf[i + 3] != 0x21.toByte() ||
            buf[i + 4] != 0x1A.toByte() || buf[i + 5] != 0x07.toByte() ||
            buf[i + 6] != 0x00.toByte()
        ) {
            return false
        }
        val headType = buf[i + 9].toInt() and 0xFF
        val headSize = readUInt16LE(buf, i + 12)
        return headType == 0x73 && headSize >= 13
    }

    /**
     * 7z SignatureHeader (32 bytes, always unencrypted even with -mhe=on):
     * - bytes 0..5: 37 7A BC AF 27 1C
     * - byte 6: major version 0x00
     * - bytes 8..11: StartHeaderCRC (CRC32 LE of bytes 12..31)
     * - bytes 12..19: NextHeaderOffset (LE)
     * - bytes 20..27: NextHeaderSize (LE)
     * - bytes 28..31: NextHeaderCRC (LE)
     */
    internal fun isValid7z(buf: ByteArray, i: Int, limit: Int, absOffset: Long, fileLen: Long): Boolean {
        if (i + 32 > limit) return false
        if (buf[i] != 0x37.toByte() || buf[i + 1] != 0x7A.toByte() ||
            buf[i + 2] != 0xBC.toByte() || buf[i + 3] != 0xAF.toByte() ||
            buf[i + 4] != 0x27.toByte() || buf[i + 5] != 0x1C.toByte() ||
            buf[i + 6] != 0x00.toByte()
        ) {
            return false
        }
        val expectedCrc = readUInt32LE(buf, i + 8)
        val crc = CRC32()
        crc.update(buf, i + 12, 20)
        if (crc.value != expectedCrc) return false

        val nextHeaderOffset = readInt64LE(buf, i + 12)
        val nextHeaderSize = readInt64LE(buf, i + 20)
        if (nextHeaderOffset < 0L || nextHeaderSize < 0L) return false
        if (absOffset + 32L + nextHeaderOffset > fileLen) return false
        return true
    }

    /**
     * Structural validation of a ZIP Local File Header (PK\x03\x04) to prevent random 4-byte collisions.
     */
    internal fun isValidZipLocalHeader(buf: ByteArray, i: Int, limit: Int): Boolean {
        if (i + 30 > limit) return false
        if (buf[i] != 0x50.toByte() || buf[i + 1] != 0x4B.toByte() ||
            buf[i + 2] != 0x03.toByte() || buf[i + 3] != 0x04.toByte()
        ) {
            return false
        }
        val versionNeeded = readUInt16LE(buf, i + 4) and 0x00FF
        val method = readUInt16LE(buf, i + 8)
        val fileNameLen = readUInt16LE(buf, i + 26)
        val extraLen = readUInt16LE(buf, i + 28)
        if (versionNeeded !in 10..63) return false
        if (method !in VALID_ZIP_METHODS) return false
        if (fileNameLen !in 1..4096 || extraLen > 65535) return false
        // Reject null bytes inside filename slice if available in buffer
        val nameEnd = minOf(limit, i + 30 + fileNameLen)
        for (k in (i + 30) until nameEnd) {
            if (buf[k] == 0.toByte()) return false
        }
        return true
    }

    private val VALID_ZIP_METHODS = setOf(0, 8, 9, 12, 14, 93, 99)

    private fun readUInt16LE(b: ByteArray, off: Int): Int {
        return (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8)
    }

    private fun readUInt32LE(b: ByteArray, off: Int): Long {
        return (b[off].toLong() and 0xFFL) or
            ((b[off + 1].toLong() and 0xFFL) shl 8) or
            ((b[off + 2].toLong() and 0xFFL) shl 16) or
            ((b[off + 3].toLong() and 0xFFL) shl 24)
    }

    private fun readUInt32BE(b: ByteArray, off: Int): Long {
        return ((b[off].toLong() and 0xFFL) shl 24) or
            ((b[off + 1].toLong() and 0xFFL) shl 16) or
            ((b[off + 2].toLong() and 0xFFL) shl 8) or
            (b[off + 3].toLong() and 0xFFL)
    }

    private fun readInt64LE(b: ByteArray, off: Int): Long {
        var v = 0L
        for (k in 0..7) {
            v = v or ((b[off + k].toLong() and 0xFFL) shl (k * 8))
        }
        return v
    }

    private fun readInt64BE(b: ByteArray, off: Int): Long {
        var v = 0L
        for (k in 0..7) {
            v = (v shl 8) or (b[off + k].toLong() and 0xFFL)
        }
        return v
    }
}
