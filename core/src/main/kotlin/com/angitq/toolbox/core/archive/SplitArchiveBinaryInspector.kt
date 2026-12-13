package com.angitq.toolbox.core.archive

import java.io.File
import java.io.RandomAccessFile
import java.util.Locale
import java.util.zip.CRC32

/**
 * Binary-level true/false split-volume detector and structural analyzer for 7Z, ZIP/ZIP64,
 * and RAR4/RAR5 archives.
 *
 * Uses O(1) / O(headers) RandomAccessFile seeks (< 1 ms per file, zero compressed payload scans):
 * 1. **7Z**: 32-byte StartHeader CRC32 + `expectedTotalSize = 32 + nextHeaderOffset + nextHeaderSize`
 *    + `NextHeaderCRC` check (for both standalone false-split verification AND tail-volume locking!).
 * 2. **ZIP / ZIP64**: Offset-0 `PK\x03\x04` / `PK\x07\x08` / `PK\x30\x30` + tail EOCD / ZIP64 EOCD
 *    Locator & ZIP64 EOCD + Central Directory `PK\x01\x02` verification, plus Central Directory
 *    `(diskNumberStart, localHeaderOffset, fileNameBytes)` anchor extraction for pure-binary
 *    middle-volume localization.
 * 3. **RAR5**: Header CRC32 + HeaderType (`4` = `-hp` encrypted -> INCONCLUSIVE, `1` = Main Archive
 *    Header -> `MHFL_VOLUME` / `MHFL_VOLNUMBER` + `ENDARC` `EHFL_NEXTVOLUME`) + non-volume block
 *    walk to distinguish standalone RAR5 from byte-sliced truncated RAR5.
 * 4. **RAR4**: `MAIN_HEAD` (`0x73`) `MHD_VOLUME` / `MHD_NEWNUMBERING` / `MHD_FIRSTVOLUME` /
 *    `MHD_PASSWORD` + `HEAD_ENDARC` (`0x7B`, `EARC_NEXT_VOLUME` & `EARC_VOLNUMBER`) + non-volume
 *    block walk to distinguish standalone RAR4 from byte-sliced truncated RAR4.
 */
object SplitArchiveBinaryInspector {

    enum class BinaryArchiveFormat {
        SEVEN_Z,
        ZIP,
        RAR4,
        RAR5,
        UNKNOWN;

        fun toArchiveTypeString(): String? = when (this) {
            SEVEN_Z -> "7z"
            ZIP -> "zip"
            RAR4 -> "rar"
            RAR5 -> "rar5"
            UNKNOWN -> null
        }

        fun displayLabel(): String = when (this) {
            SEVEN_Z -> "7Z"
            ZIP -> "ZIP"
            RAR4 -> "RAR4"
            RAR5 -> "RAR5"
            UNKNOWN -> "未知"
        }
    }

    enum class BinarySplitVerdict {
        STANDALONE_COMPLETE,
        TRUE_MULTI_VOLUME,
        CONTINUATION_SLICE,
        INCONCLUSIVE
    }

    enum class SplitStorageMode {
        SINGLE_STANDALONE,
        NATIVE_RAR_MULTI_VOLUME,
        PKWARE_ZIP_MULTI_DISK,
        RAW_BYTE_SLICE,
        UNKNOWN
    }

    data class BinarySplitInspection(
        val file: File,
        val format: BinaryArchiveFormat,
        val verdict: BinarySplitVerdict,
        val isHeaderEncrypted: Boolean = false,
        val expectedTotalSize: Long? = null,
        val sevenZNextHeaderOffset: Long? = null,
        val sevenZNextHeaderSize: Long? = null,
        val sevenZNextHeaderCrc: Long? = null,
        val rarVolumeNumber1Based: Int? = null,
        val rarHasNextVolume: Boolean? = null,
        val rarNewNaming: Boolean? = null,
        val isNativeRarVolumeFlag: Boolean = false,
        val zipDiskNumber: Int? = null,
        val zipCdStartDisk: Int? = null,
        val zipTotalDisks: Int? = null,
        val zipCdSize: Long? = null,
        val zipCdOffset: Long? = null,
        val zipEocdTotalSize: Long? = null,
        val zipHasSpanningSignature: Boolean = false,
        val zipHasValidEocd: Boolean = false,
        val correctionSummary: String? = null
    )

    data class SplitSetBinaryDiagnosis(
        val detectedFormat: BinaryArchiveFormat,
        val storageMode: SplitStorageMode,
        val isFalseSplitStandalone: Boolean,
        val effectiveParts: List<File>,
        val isFormatMismatchCorrected: Boolean,
        val isStorageModeCorrected: Boolean,
        val correctionSummary: String?
    )

    data class ZipCentralDirectoryAnchor(
        val diskNumberStart: Int,
        val localHeaderOffset: Long,
        val fileNameBytes: ByteArray
    )

    private const val MAX_7Z_HEADER_CRC_VERIFY_BYTES = 4L * 1024L * 1024L
    private const val MAX_ZIP_CD_PARSE_BYTES = 16L * 1024L * 1024L
    private const val MAX_RAR_BLOCKS_TO_WALK = 25_000
    private const val MAX_ZIP_EOCD_SCAN_BYTES = 65_557L

    /**
     * Inspects a single file's binary headers/trailers to determine its real format and
     * whether it is a complete standalone archive (伪分卷), a true multi-volume archive,
     * a continuation slice, or inconclusive.
     */
    fun inspectSingleFile(file: File): BinarySplitInspection {
        if (!file.exists() || !file.isFile) {
            return BinarySplitInspection(file, BinaryArchiveFormat.UNKNOWN, BinarySplitVerdict.INCONCLUSIVE)
        }
        val fileLen = file.length()
        if (fileLen < 12L) {
            val looksLikeSplit = SplitArchiveNameUtils.isSplitArchiveFileName(file.name)
            return BinarySplitInspection(
                file = file,
                format = BinaryArchiveFormat.UNKNOWN,
                verdict = if (looksLikeSplit) BinarySplitVerdict.CONTINUATION_SLICE else BinarySplitVerdict.INCONCLUSIVE
            )
        }

        return try {
            RandomAccessFile(file, "r").use { raf ->
                val headLen = minOf(fileLen, 64L).toInt()
                val head = ByteArray(headLen)
                raf.readFully(head)

                // 1. 7Z signature: 37 7A BC AF 27 1C
                if (headLen >= 32 &&
                    head[0] == 0x37.toByte() && head[1] == 0x7A.toByte() &&
                    head[2] == 0xBC.toByte() && head[3] == 0xAF.toByte() &&
                    head[4] == 0x27.toByte() && head[5] == 0x1C.toByte()
                ) {
                    return inspect7z(file, raf, head, fileLen)
                }

                // 2. RAR5 signature: 52 61 72 21 1A 07 01 00
                if (headLen >= 8 &&
                    head[0] == 0x52.toByte() && head[1] == 0x61.toByte() &&
                    head[2] == 0x72.toByte() && head[3] == 0x21.toByte() &&
                    head[4] == 0x1A.toByte() && head[5] == 0x07.toByte() &&
                    head[6] == 0x01.toByte() && head[7] == 0x00.toByte()
                ) {
                    return inspectRar5(file, raf, fileLen)
                }

                // 3. RAR4 signature: 52 61 72 21 1A 07 00
                if (headLen >= 7 &&
                    head[0] == 0x52.toByte() && head[1] == 0x61.toByte() &&
                    head[2] == 0x72.toByte() && head[3] == 0x21.toByte() &&
                    head[4] == 0x1A.toByte() && head[5] == 0x07.toByte() &&
                    head[6] == 0x00.toByte()
                ) {
                    return inspectRar4(file, raf, fileLen)
                }

                // 4. ZIP / ZIP64 (offset-0 PK.. OR tail EOCD for final disk / byte-sliced tail)
                val zipResult = inspectZip(file, raf, head, headLen, fileLen)
                if (zipResult != null) {
                    return zipResult
                }

                val looksLikeSplit = SplitArchiveNameUtils.isSplitArchiveFileName(file.name) ||
                    SplitArchiveNameUtils.parseBareNumericDisguisedName(file.name) != null
                BinarySplitInspection(
                    file = file,
                    format = BinaryArchiveFormat.UNKNOWN,
                    verdict = if (looksLikeSplit) BinarySplitVerdict.CONTINUATION_SLICE else BinarySplitVerdict.INCONCLUSIVE
                )
            }
        } catch (_: Throwable) {
            BinarySplitInspection(file, BinaryArchiveFormat.UNKNOWN, BinarySplitVerdict.INCONCLUSIVE)
        }
    }

    /**
     * Diagnoses a candidate split-volume set (or single file) using binary headers of the
     * target, first, second, and last volumes (O(1) I/O regardless of volume count).
     */
    fun diagnoseSplitSet(
        targetFile: File,
        candidateParts: List<File>,
        seqProvider: (File) -> Int = { ArchiveEngine.getSplitSequenceNumber(it) }
    ): SplitSetBinaryDiagnosis {
        val targetInspection = inspectSingleFile(targetFile)

        // Rule 1: Target file itself is binary-proved to be a complete standalone archive (伪分卷).
        if (targetInspection.verdict == BinarySplitVerdict.STANDALONE_COMPLETE) {
            val looksSplitByName = SplitArchiveNameUtils.isSplitArchiveFileName(targetFile.name) ||
                SplitArchiveNameUtils.parseBareNumericDisguisedName(targetFile.name) != null ||
                candidateParts.size > 1
            val declaredFormat = inferDeclaredFormatFromName(targetFile.name)
            val formatMismatch = declaredFormat != BinaryArchiveFormat.UNKNOWN &&
                !isFormatFamilyCompatible(declaredFormat, targetInspection.format)
            val summary = buildString {
                if (looksSplitByName) {
                    append("二进制校验确认为完整独立 ${targetInspection.format.displayLabel()} 归档（伪分卷），已自动跳过分卷合并直接提取")
                } else if (formatMismatch) {
                    append("二进制校验发现实际格式为 ${targetInspection.format.displayLabel()}（原后缀为 ${declaredFormat.displayLabel()}），已自动纠错")
                }
            }.ifEmpty { targetInspection.correctionSummary }

            return SplitSetBinaryDiagnosis(
                detectedFormat = targetInspection.format,
                storageMode = SplitStorageMode.SINGLE_STANDALONE,
                isFalseSplitStandalone = looksSplitByName,
                effectiveParts = listOf(targetFile),
                isFormatMismatchCorrected = formatMismatch,
                isStorageModeCorrected = looksSplitByName,
                correctionSummary = summary
            )
        }

        val effectiveList = if (candidateParts.isNotEmpty()) {
            candidateParts.sortedWith { f1, f2 ->
                val s1 = seqProvider(f1)
                val s2 = seqProvider(f2)
                if (s1 != s2) s1.compareTo(s2) else f1.name.compareTo(f2.name)
            }
        } else {
            listOf(targetFile)
        }

        if (effectiveList.size <= 1) {
            val single = effectiveList.firstOrNull() ?: targetFile
            val insp = if (single.absolutePath == targetFile.absolutePath) targetInspection else inspectSingleFile(single)
            val storageMode = when {
                insp.verdict == BinarySplitVerdict.STANDALONE_COMPLETE -> SplitStorageMode.SINGLE_STANDALONE
                insp.verdict == BinarySplitVerdict.TRUE_MULTI_VOLUME &&
                    (insp.format == BinaryArchiveFormat.RAR4 || insp.format == BinaryArchiveFormat.RAR5) -> {
                    if (insp.isNativeRarVolumeFlag) {
                        SplitStorageMode.NATIVE_RAR_MULTI_VOLUME
                    } else {
                        SplitStorageMode.RAW_BYTE_SLICE
                    }
                }
                insp.verdict == BinarySplitVerdict.TRUE_MULTI_VOLUME &&
                    insp.format == BinaryArchiveFormat.ZIP &&
                    (insp.zipHasSpanningSignature || (insp.zipDiskNumber ?: 0) > 0 || (insp.zipTotalDisks ?: 0) > 1) ->
                    SplitStorageMode.PKWARE_ZIP_MULTI_DISK
                insp.verdict == BinarySplitVerdict.TRUE_MULTI_VOLUME -> SplitStorageMode.RAW_BYTE_SLICE
                else -> SplitStorageMode.UNKNOWN
            }
            val declaredFormat = inferDeclaredFormatFromName(single.name)
            val formatMismatch = insp.format != BinaryArchiveFormat.UNKNOWN &&
                declaredFormat != BinaryArchiveFormat.UNKNOWN &&
                !isFormatFamilyCompatible(declaredFormat, insp.format)

            return SplitSetBinaryDiagnosis(
                detectedFormat = insp.format,
                storageMode = storageMode,
                isFalseSplitStandalone = insp.verdict == BinarySplitVerdict.STANDALONE_COMPLETE &&
                    (SplitArchiveNameUtils.isSplitArchiveFileName(single.name) || SplitArchiveNameUtils.parseBareNumericDisguisedName(single.name) != null),
                effectiveParts = effectiveList,
                isFormatMismatchCorrected = formatMismatch,
                isStorageModeCorrected = false,
                correctionSummary = insp.correctionSummary
            )
        }

        // Rule 2: Multi-volume set (size >= 2) -> inspect first, second, and last volumes.
        val first = effectiveList.first()
        val second = effectiveList[1]
        val last = effectiveList.last()

        val firstInsp = if (first.absolutePath == targetFile.absolutePath) targetInspection else inspectSingleFile(first)
        val secondInsp = if (second.absolutePath == targetFile.absolutePath) targetInspection else inspectSingleFile(second)
        val lastInsp = when (last.absolutePath) {
            targetFile.absolutePath -> targetInspection
            second.absolutePath -> secondInsp
            else -> inspectSingleFile(last)
        }

        if (firstInsp.verdict == BinarySplitVerdict.STANDALONE_COMPLETE &&
            targetFile.absolutePath == first.absolutePath
        ) {
            return SplitSetBinaryDiagnosis(
                detectedFormat = firstInsp.format,
                storageMode = SplitStorageMode.SINGLE_STANDALONE,
                isFalseSplitStandalone = true,
                effectiveParts = listOf(first),
                isFormatMismatchCorrected = false,
                isStorageModeCorrected = true,
                correctionSummary = "二进制校验确认为完整独立 ${firstInsp.format.displayLabel()} 归档（伪分卷），已自动跳过分卷合并直接提取"
            )
        }

        val declaredFormat = inferDeclaredFormatFromName(first.name)
        val isByteSliceByName = effectiveList.any { SplitArchiveNameUtils.isByteSliceSplitPart(it) }
        val isPkwareByName = effectiveList.any {
            SplitArchiveNameUtils.getNormalizedExtension(it).matches(Regex("^z\\d+$"))
        }

        // Case 2A: RAR4/RAR5 first volume -> distinguish Native Multi-Volume vs Raw Byte-Slice
        if (firstInsp.format == BinaryArchiveFormat.RAR4 || firstInsp.format == BinaryArchiveFormat.RAR5) {
            val secondIsRar = secondInsp.format == BinaryArchiveFormat.RAR4 || secondInsp.format == BinaryArchiveFormat.RAR5
            val formatMismatch = declaredFormat != BinaryArchiveFormat.UNKNOWN &&
                !isFormatFamilyCompatible(declaredFormat, firstInsp.format)

            if (secondIsRar) {
                val modeCorrected = isByteSliceByName || isPkwareByName
                val summary = when {
                    formatMismatch -> "二进制纠错：原后缀疑似 ${declaredFormat.displayLabel()}，实为原生 ${firstInsp.format.displayLabel()} 多卷归档，已自动切换原生分卷引擎"
                    modeCorrected -> "二进制纠错：检测到各分卷均含独立 RAR 卷头，已从字节切分模式自动纠正为原生 RAR 多卷引擎"
                    else -> null
                }
                return SplitSetBinaryDiagnosis(
                    detectedFormat = firstInsp.format,
                    storageMode = SplitStorageMode.NATIVE_RAR_MULTI_VOLUME,
                    isFalseSplitStandalone = false,
                    effectiveParts = effectiveList,
                    isFormatMismatchCorrected = formatMismatch,
                    isStorageModeCorrected = modeCorrected,
                    correctionSummary = summary
                )
            } else {
                val modeCorrected = !isByteSliceByName
                val summary = when {
                    formatMismatch -> "二进制纠错：原后缀疑似 ${declaredFormat.displayLabel()}，实为 ${firstInsp.format.displayLabel()} 字节切分分卷，已自动切换拼接重塑模式"
                    modeCorrected -> "二进制纠错：后续分卷无独立 RAR 卷头，实为字节切分分卷，已自动纠正为二进制合并提取模式"
                    else -> null
                }
                return SplitSetBinaryDiagnosis(
                    detectedFormat = firstInsp.format,
                    storageMode = SplitStorageMode.RAW_BYTE_SLICE,
                    isFalseSplitStandalone = false,
                    effectiveParts = effectiveList,
                    isFormatMismatchCorrected = formatMismatch,
                    isStorageModeCorrected = modeCorrected,
                    correctionSummary = summary
                )
            }
        }

        // Case 2B: PKWare Multi-Disk ZIP
        val isBinaryPkwareZip =
            (firstInsp.format == BinaryArchiveFormat.ZIP && firstInsp.zipHasSpanningSignature) ||
                (lastInsp.format == BinaryArchiveFormat.ZIP && ((lastInsp.zipDiskNumber ?: 0) > 0 || (lastInsp.zipTotalDisks ?: 0) > 1))
        if (isBinaryPkwareZip) {
            val formatMismatch = declaredFormat != BinaryArchiveFormat.UNKNOWN && declaredFormat != BinaryArchiveFormat.ZIP
            val modeCorrected = isByteSliceByName && !isPkwareByName
            val summary = when {
                formatMismatch -> "二进制纠错：原后缀疑似 ${declaredFormat.displayLabel()}，实为 PKWare 跨盘 ZIP 分卷，已自动修正索引提取"
                modeCorrected -> "二进制纠错：检测到 PKWare 跨盘 ZIP 特征，已启用中央目录偏置修复"
                else -> null
            }
            return SplitSetBinaryDiagnosis(
                detectedFormat = BinaryArchiveFormat.ZIP,
                storageMode = SplitStorageMode.PKWARE_ZIP_MULTI_DISK,
                isFalseSplitStandalone = false,
                effectiveParts = effectiveList,
                isFormatMismatchCorrected = formatMismatch,
                isStorageModeCorrected = modeCorrected,
                correctionSummary = summary
            )
        }

        // Case 2C: 7Z Byte-Slice Split
        if (firstInsp.format == BinaryArchiveFormat.SEVEN_Z) {
            val formatMismatch = declaredFormat != BinaryArchiveFormat.UNKNOWN && declaredFormat != BinaryArchiveFormat.SEVEN_Z
            val summary = if (formatMismatch) {
                "二进制纠错：原后缀疑似 ${declaredFormat.displayLabel()}，实为 7Z 分卷归档，已自动按 7Z 结构校验并提取"
            } else {
                null
            }
            return SplitSetBinaryDiagnosis(
                detectedFormat = BinaryArchiveFormat.SEVEN_Z,
                storageMode = SplitStorageMode.RAW_BYTE_SLICE,
                isFalseSplitStandalone = false,
                effectiveParts = effectiveList,
                isFormatMismatchCorrected = formatMismatch,
                isStorageModeCorrected = false,
                correctionSummary = summary
            )
        }

        // Case 2D: Byte-Sliced ZIP
        if (firstInsp.format == BinaryArchiveFormat.ZIP || (lastInsp.format == BinaryArchiveFormat.ZIP && lastInsp.zipHasValidEocd)) {
            val formatMismatch = declaredFormat != BinaryArchiveFormat.UNKNOWN && declaredFormat != BinaryArchiveFormat.ZIP
            val summary = if (formatMismatch) {
                "二进制纠错：原后缀疑似 ${declaredFormat.displayLabel()}，实为 ZIP 分卷归档，已自动按 ZIP 结构校验并提取"
            } else {
                null
            }
            return SplitSetBinaryDiagnosis(
                detectedFormat = BinaryArchiveFormat.ZIP,
                storageMode = SplitStorageMode.RAW_BYTE_SLICE,
                isFalseSplitStandalone = false,
                effectiveParts = effectiveList,
                isFormatMismatchCorrected = formatMismatch,
                isStorageModeCorrected = false,
                correctionSummary = summary
            )
        }

        return SplitSetBinaryDiagnosis(
            detectedFormat = BinaryArchiveFormat.UNKNOWN,
            storageMode = SplitStorageMode.UNKNOWN,
            isFalseSplitStandalone = false,
            effectiveParts = effectiveList,
            isFormatMismatchCorrected = false,
            isStorageModeCorrected = false,
            correctionSummary = null
        )
    }

    // -------------------------------------------------------------------------
    // Public Cross-Volume Binary Verification Helpers (for Tail & Middle Volume Locking)
    // -------------------------------------------------------------------------

    /**
     * Verifies whether the trailing [nextHeaderSize] bytes of [candidateFile] match the 7Z
     * `NextHeaderCRC` declared in Volume 1's 32-byte StartHeader.
     *
     * Used to mathematically lock the final 7Z volume even when completely renamed.
     */
    fun verifyTail7zNextHeaderCrc(
        candidateFile: File,
        nextHeaderSize: Long,
        expectedNextHeaderCrc: Long
    ): Boolean {
        if (!candidateFile.exists() || !candidateFile.isFile) return false
        if (nextHeaderSize <= 0L || nextHeaderSize > MAX_7Z_HEADER_CRC_VERIFY_BYTES) return false
        val len = candidateFile.length()
        if (len < nextHeaderSize) return false
        return try {
            RandomAccessFile(candidateFile, "r").use { raf ->
                verifyCrc32Range(raf, len - nextHeaderSize, nextHeaderSize, expectedNextHeaderCrc)
            }
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Parses Central Directory entries from a ZIP/ZIP64 final disk (either PKWare `.zip` or
     * byte-sliced tail volume whose entire Central Directory sits inside [tailFile]), returning
     * `(diskNumberStart, localHeaderOffset, fileNameBytes)` anchors for binary middle-volume locking.
     */
    fun parseZipCentralDirectoryAnchors(tailFile: File): List<ZipCentralDirectoryAnchor> {
        if (!tailFile.exists() || !tailFile.isFile) return emptyList()
        val fileLen = tailFile.length()
        if (fileLen < 22L) return emptyList()

        return try {
            RandomAccessFile(tailFile, "r").use { raf ->
                val eocd = parseZipEocd(raf, fileLen) ?: return emptyList()
                val cdSize = eocd.cdSize
                if (cdSize <= 0L || cdSize > MAX_ZIP_CD_PARSE_BYTES) return emptyList()

                // Locate CD start inside this tail file:
                // - For PKWare final disk (cdStartDisk == diskNumber), cdOffset is directly inside this file.
                // - For byte-sliced tail volume (diskNumber == 0, cdOffset > fileLen), CD immediately precedes EOCD/ZIP64-EOCD.
                val localCdOffset = when {
                    eocd.cdOffset in 0L until fileLen && eocd.cdOffset + cdSize <= fileLen &&
                        hasFourByteSigAt(raf, eocd.cdOffset, 0x50, 0x4B, 0x01, 0x02) -> eocd.cdOffset
                    else -> {
                        val candidateStart = eocd.eocdSectionStartOffset - cdSize
                        if (candidateStart in 0L until fileLen &&
                            hasFourByteSigAt(raf, candidateStart, 0x50, 0x4B, 0x01, 0x02)
                        ) {
                            candidateStart
                        } else {
                            return emptyList()
                        }
                    }
                }

                val cdBuf = ByteArray(cdSize.toInt())
                raf.seek(localCdOffset)
                raf.readFully(cdBuf)

                val anchors = ArrayList<ZipCentralDirectoryAnchor>()
                var pos = 0
                val limit = cdBuf.size
                while (pos + 46 <= limit) {
                    if (cdBuf[pos] != 0x50.toByte() || cdBuf[pos + 1] != 0x4B.toByte() ||
                        cdBuf[pos + 2] != 0x01.toByte() || cdBuf[pos + 3] != 0x02.toByte()
                    ) {
                        break
                    }
                    val fileNameLen = readLeU16(cdBuf, pos + 28)
                    val extraLen = readLeU16(cdBuf, pos + 30)
                    val commentLen = readLeU16(cdBuf, pos + 32)
                    var diskStart = readLeU16(cdBuf, pos + 34)
                    var localOffset = readLeU32(cdBuf, pos + 42)
                    val uncompSize = readLeU32(cdBuf, pos + 24)
                    val compSize = readLeU32(cdBuf, pos + 20)

                    val nameStart = pos + 46
                    val extraStart = nameStart + fileNameLen
                    val nextPos = extraStart + extraLen + commentLen
                    if (nextPos > limit) break

                    // Resolve ZIP64 extra field (header ID 0x0001) when sentinel values appear
                    if (localOffset == 0xFFFFFFFFL || diskStart == 0xFFFF) {
                        var ex = extraStart
                        val exEnd = extraStart + extraLen
                        while (ex + 4 <= exEnd) {
                            val headerId = readLeU16(cdBuf, ex)
                            val dataSize = readLeU16(cdBuf, ex + 2)
                            ex += 4
                            if (ex + dataSize > exEnd) break
                            if (headerId == 0x0001) {
                                var cursor = ex
                                if (uncompSize == 0xFFFFFFFFL && cursor + 8 <= ex + dataSize) cursor += 8
                                if (compSize == 0xFFFFFFFFL && cursor + 8 <= ex + dataSize) cursor += 8
                                if (localOffset == 0xFFFFFFFFL && cursor + 8 <= ex + dataSize) {
                                    localOffset = readLeI64(cdBuf, cursor)
                                    cursor += 8
                                }
                                if (diskStart == 0xFFFF && cursor + 4 <= ex + dataSize) {
                                    diskStart = readLeU32(cdBuf, cursor).toInt()
                                }
                                break
                            }
                            ex += dataSize
                        }
                    }

                    if (fileNameLen > 0) {
                        val nameBytes = cdBuf.copyOfRange(nameStart, nameStart + fileNameLen)
                        anchors.add(ZipCentralDirectoryAnchor(diskStart, localOffset, nameBytes))
                    }
                    pos = nextPos
                }
                anchors
            }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    /**
     * Verifies that [candidateFile] contains a valid ZIP Local File Header (`PK\x03\x04`)
     * at [inPartOffset] whose embedded filename matches [expectedFileNameBytes].
     */
    fun verifyZipLocalHeaderAnchorAt(
        candidateFile: File,
        inPartOffset: Long,
        expectedFileNameBytes: ByteArray
    ): Boolean {
        if (inPartOffset < 0L || expectedFileNameBytes.isEmpty()) return false
        if (!candidateFile.exists() || !candidateFile.isFile) return false
        val fileLen = candidateFile.length()
        val needed = 30L + expectedFileNameBytes.size
        if (inPartOffset + needed > fileLen) return false

        return try {
            RandomAccessFile(candidateFile, "r").use { raf ->
                raf.seek(inPartOffset)
                val hdr = ByteArray(30 + expectedFileNameBytes.size)
                raf.readFully(hdr)
                if (hdr[0] != 0x50.toByte() || hdr[1] != 0x4B.toByte() ||
                    hdr[2] != 0x03.toByte() || hdr[3] != 0x04.toByte()
                ) {
                    return false
                }
                val nameLen = readLeU16(hdr, 26)
                if (nameLen != expectedFileNameBytes.size) return false
                for (i in expectedFileNameBytes.indices) {
                    if (hdr[30 + i] != expectedFileNameBytes[i]) return false
                }
                true
            }
        } catch (_: Throwable) {
            false
        }
    }

    // -------------------------------------------------------------------------
    // Format-Specific Binary Inspectors
    // -------------------------------------------------------------------------

    private fun inspect7z(
        file: File,
        raf: RandomAccessFile,
        head: ByteArray,
        fileLen: Long
    ): BinarySplitInspection {
        val expectedStartCrc = readLeU32(head, 8)
        val crc = CRC32()
        crc.update(head, 12, 20)
        if (crc.value != expectedStartCrc) {
            return BinarySplitInspection(
                file = file,
                format = BinaryArchiveFormat.SEVEN_Z,
                verdict = BinarySplitVerdict.INCONCLUSIVE
            )
        }

        val nextHeaderOffset = readLeI64(head, 12)
        val nextHeaderSize = readLeI64(head, 20)
        val expectedNextHeaderCrc = readLeU32(head, 28)

        if (nextHeaderOffset < 0L || nextHeaderSize < 0L || nextHeaderOffset > Long.MAX_VALUE - 32L - nextHeaderSize) {
            return BinarySplitInspection(
                file = file,
                format = BinaryArchiveFormat.SEVEN_Z,
                verdict = BinarySplitVerdict.INCONCLUSIVE
            )
        }

        val expectedTotalSize = 32L + nextHeaderOffset + nextHeaderSize
        val looksSplitByName = SplitArchiveNameUtils.isSplitArchiveFileName(file.name) ||
            SplitArchiveNameUtils.parseBareNumericDisguisedName(file.name) != null

        if (fileLen < expectedTotalSize) {
            val summary = if (!looksSplitByName) {
                "二进制校验发现该 7Z 归档体不完整（头声明总大小 ${ArchiveEngine.formatFileSize(expectedTotalSize)}，当前仅 ${ArchiveEngine.formatFileSize(fileLen)}），实为真分卷首卷"
            } else {
                null
            }
            return BinarySplitInspection(
                file = file,
                format = BinaryArchiveFormat.SEVEN_Z,
                verdict = BinarySplitVerdict.TRUE_MULTI_VOLUME,
                expectedTotalSize = expectedTotalSize,
                sevenZNextHeaderOffset = nextHeaderOffset,
                sevenZNextHeaderSize = nextHeaderSize,
                sevenZNextHeaderCrc = expectedNextHeaderCrc,
                correctionSummary = summary
            )
        }

        val nextHeaderValid = if (nextHeaderSize == 0L) {
            expectedNextHeaderCrc == 0L
        } else if (nextHeaderSize <= MAX_7Z_HEADER_CRC_VERIFY_BYTES) {
            verifyCrc32Range(raf, 32L + nextHeaderOffset, nextHeaderSize, expectedNextHeaderCrc)
        } else {
            true
        }

        if (nextHeaderValid) {
            val summary = if (looksSplitByName) {
                "二进制校验确认为完整独立 7Z 归档（伪分卷），已自动跳过分卷合并直接提取"
            } else {
                null
            }
            return BinarySplitInspection(
                file = file,
                format = BinaryArchiveFormat.SEVEN_Z,
                verdict = BinarySplitVerdict.STANDALONE_COMPLETE,
                expectedTotalSize = expectedTotalSize,
                sevenZNextHeaderOffset = nextHeaderOffset,
                sevenZNextHeaderSize = nextHeaderSize,
                sevenZNextHeaderCrc = expectedNextHeaderCrc,
                correctionSummary = summary
            )
        }

        return BinarySplitInspection(
            file = file,
            format = BinaryArchiveFormat.SEVEN_Z,
            verdict = BinarySplitVerdict.INCONCLUSIVE,
            expectedTotalSize = expectedTotalSize,
            sevenZNextHeaderOffset = nextHeaderOffset,
            sevenZNextHeaderSize = nextHeaderSize,
            sevenZNextHeaderCrc = expectedNextHeaderCrc
        )
    }

    private fun inspectRar5(
        file: File,
        raf: RandomAccessFile,
        fileLen: Long
    ): BinarySplitInspection {
        raf.seek(8L)
        if (fileLen < 14L) {
            return BinarySplitInspection(file, BinaryArchiveFormat.RAR5, BinarySplitVerdict.INCONCLUSIVE)
        }

        val firstCrc = readLeU32Raf(raf) ?: return BinarySplitInspection(file, BinaryArchiveFormat.RAR5, BinarySplitVerdict.INCONCLUSIVE)
        val headerSizeStart = raf.filePointer
        val headerSize = readRar5Vint(raf) ?: return BinarySplitInspection(file, BinaryArchiveFormat.RAR5, BinarySplitVerdict.INCONCLUSIVE)
        val headerBodyStart = raf.filePointer
        val headerEnd = headerBodyStart + headerSize
        if (headerSize < 2L || headerEnd > fileLen) {
            return BinarySplitInspection(file, BinaryArchiveFormat.RAR5, BinarySplitVerdict.INCONCLUSIVE)
        }

        val crcLen = headerEnd - headerSizeStart
        if (crcLen <= 256L * 1024L && !verifyCrc32Range(raf, headerSizeStart, crcLen, firstCrc)) {
            return BinarySplitInspection(file, BinaryArchiveFormat.RAR5, BinarySplitVerdict.INCONCLUSIVE)
        }

        raf.seek(headerBodyStart)
        val headerType = readRar5Vint(raf) ?: return BinarySplitInspection(file, BinaryArchiveFormat.RAR5, BinarySplitVerdict.INCONCLUSIVE)

        // HeaderType 4 == Archive Encryption Header (-hp): preserve RarCrossPrefixChainMatcher
        if (headerType == 4L) {
            return BinarySplitInspection(
                file = file,
                format = BinaryArchiveFormat.RAR5,
                verdict = BinarySplitVerdict.INCONCLUSIVE,
                isHeaderEncrypted = true,
                rarNewNaming = true
            )
        }

        if (headerType != 1L) {
            return BinarySplitInspection(file, BinaryArchiveFormat.RAR5, BinarySplitVerdict.INCONCLUSIVE)
        }

        val headerFlags = readRar5Vint(raf) ?: return BinarySplitInspection(file, BinaryArchiveFormat.RAR5, BinarySplitVerdict.INCONCLUSIVE)
        if ((headerFlags and 0x0001L) != 0L) {
            readRar5Vint(raf) ?: return BinarySplitInspection(file, BinaryArchiveFormat.RAR5, BinarySplitVerdict.INCONCLUSIVE)
        }
        val archiveFlags = readRar5Vint(raf) ?: return BinarySplitInspection(file, BinaryArchiveFormat.RAR5, BinarySplitVerdict.INCONCLUSIVE)

        val isMultiVolume = (archiveFlags and 0x0001L) != 0L
        val hasVolNumber = (archiveFlags and 0x0002L) != 0L
        val volNumber1Based = if (hasVolNumber) {
            val raw = readRar5Vint(raf) ?: return BinarySplitInspection(file, BinaryArchiveFormat.RAR5, BinarySplitVerdict.INCONCLUSIVE)
            (raw + 1L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        } else {
            1
        }

        val looksSplitByName = SplitArchiveNameUtils.isSplitArchiveFileName(file.name) ||
            SplitArchiveNameUtils.parseBareNumericDisguisedName(file.name) != null

        if (isMultiVolume) {
            val hasNextVolume = readRar5EndArcNextVolume(raf, headerEnd, fileLen)
            val summary = if (!looksSplitByName) {
                "二进制校验发现该 RAR5 归档主头携带多卷标记（第 $volNumber1Based 卷），实为真分卷归档"
            } else {
                null
            }
            return BinarySplitInspection(
                file = file,
                format = BinaryArchiveFormat.RAR5,
                verdict = BinarySplitVerdict.TRUE_MULTI_VOLUME,
                rarVolumeNumber1Based = volNumber1Based,
                rarHasNextVolume = hasNextVolume,
                rarNewNaming = true,
                isNativeRarVolumeFlag = true,
                correctionSummary = summary
            )
        }

        val walkState = walkRar5BlockCompleteness(raf, headerEnd, fileLen)
        return when (walkState) {
            RarWalkResult.COMPLETE -> {
                val summary = if (looksSplitByName) {
                    "二进制校验确认为完整独立 RAR5 归档（伪分卷），已自动跳过分卷合并直接提取"
                } else {
                    null
                }
                BinarySplitInspection(
                    file = file,
                    format = BinaryArchiveFormat.RAR5,
                    verdict = BinarySplitVerdict.STANDALONE_COMPLETE,
                    rarHasNextVolume = false,
                    rarNewNaming = true,
                    correctionSummary = summary
                )
            }
            RarWalkResult.TRUNCATED -> {
                BinarySplitInspection(
                    file = file,
                    format = BinaryArchiveFormat.RAR5,
                    verdict = BinarySplitVerdict.TRUE_MULTI_VOLUME,
                    rarNewNaming = null,
                    isNativeRarVolumeFlag = false,
                    correctionSummary = if (!looksSplitByName) {
                        "二进制校验发现该 RAR5 归档块链截断，实为字节切分真分卷首卷"
                    } else {
                        null
                    }
                )
            }
            RarWalkResult.INCONCLUSIVE -> {
                BinarySplitInspection(
                    file = file,
                    format = BinaryArchiveFormat.RAR5,
                    verdict = BinarySplitVerdict.INCONCLUSIVE,
                    rarNewNaming = true
                )
            }
        }
    }

    private fun inspectRar4(
        file: File,
        raf: RandomAccessFile,
        fileLen: Long
    ): BinarySplitInspection {
        if (fileLen < 20L) {
            return BinarySplitInspection(file, BinaryArchiveFormat.RAR4, BinarySplitVerdict.INCONCLUSIVE)
        }
        raf.seek(7L)
        val mainHead = ByteArray(7)
        raf.readFully(mainHead)
        val headType = mainHead[2].toInt() and 0xFF
        val headFlags = readLeU16(mainHead, 3)
        val headSize = readLeU16(mainHead, 5)
        if (headType != 0x73 || headSize < 13 || 7L + headSize > fileLen) {
            return BinarySplitInspection(file, BinaryArchiveFormat.RAR4, BinarySplitVerdict.INCONCLUSIVE)
        }

        val isMultiVolume = (headFlags and 0x0001) != 0
        val isNewNaming = (headFlags and 0x0010) != 0
        val isHeaderEncrypted = (headFlags and 0x0080) != 0
        val isFirstVolume = (headFlags and 0x0100) != 0
        val looksSplitByName = SplitArchiveNameUtils.isSplitArchiveFileName(file.name) ||
            SplitArchiveNameUtils.parseBareNumericDisguisedName(file.name) != null

        if (isMultiVolume) {
            val endArcInfo = if (isHeaderEncrypted) null else readRar4EndArcInfo(raf, 7L + headSize, fileLen)
            val volNum1Based = when {
                isFirstVolume -> 1
                endArcInfo?.second != null -> endArcInfo.second
                else -> null
            }
            val summary = if (!looksSplitByName) {
                val volTag = volNum1Based?.let { "（第 $it 卷）" } ?: ""
                "二进制校验发现该 RAR4 归档主头携带多卷标记$volTag，实为真分卷归档"
            } else {
                null
            }
            return BinarySplitInspection(
                file = file,
                format = BinaryArchiveFormat.RAR4,
                verdict = BinarySplitVerdict.TRUE_MULTI_VOLUME,
                isHeaderEncrypted = isHeaderEncrypted,
                rarVolumeNumber1Based = volNum1Based,
                rarHasNextVolume = endArcInfo?.first,
                rarNewNaming = isNewNaming,
                isNativeRarVolumeFlag = true,
                correctionSummary = summary
            )
        }

        if (isHeaderEncrypted) {
            val isByteSliceName = SplitArchiveNameUtils.isByteSliceSplitPart(file)
            return if (!isByteSliceName && looksSplitByName) {
                BinarySplitInspection(
                    file = file,
                    format = BinaryArchiveFormat.RAR4,
                    verdict = BinarySplitVerdict.STANDALONE_COMPLETE,
                    isHeaderEncrypted = true,
                    rarHasNextVolume = false,
                    rarNewNaming = isNewNaming,
                    correctionSummary = "二进制校验确认为完整独立 RAR4 归档（伪分卷），已自动跳过分卷合并直接提取"
                )
            } else {
                BinarySplitInspection(
                    file = file,
                    format = BinaryArchiveFormat.RAR4,
                    verdict = BinarySplitVerdict.INCONCLUSIVE,
                    isHeaderEncrypted = true,
                    rarNewNaming = isNewNaming
                )
            }
        }

        val walkState = walkRar4BlockCompleteness(raf, 7L + headSize, fileLen)
        return when (walkState) {
            RarWalkResult.COMPLETE -> {
                val summary = if (looksSplitByName) {
                    "二进制校验确认为完整独立 RAR4 归档（伪分卷），已自动跳过分卷合并直接提取"
                } else {
                    null
                }
                BinarySplitInspection(
                    file = file,
                    format = BinaryArchiveFormat.RAR4,
                    verdict = BinarySplitVerdict.STANDALONE_COMPLETE,
                    rarHasNextVolume = false,
                    rarNewNaming = isNewNaming,
                    correctionSummary = summary
                )
            }
            RarWalkResult.TRUNCATED -> {
                BinarySplitInspection(
                    file = file,
                    format = BinaryArchiveFormat.RAR4,
                    verdict = BinarySplitVerdict.TRUE_MULTI_VOLUME,
                    rarNewNaming = null,
                    isNativeRarVolumeFlag = false,
                    correctionSummary = if (!looksSplitByName) {
                        "二进制校验发现该 RAR4 归档块链截断，实为字节切分真分卷首卷"
                    } else {
                        null
                    }
                )
            }
            RarWalkResult.INCONCLUSIVE -> {
                BinarySplitInspection(
                    file = file,
                    format = BinaryArchiveFormat.RAR4,
                    verdict = BinarySplitVerdict.INCONCLUSIVE,
                    rarNewNaming = isNewNaming
                )
            }
        }
    }

    private fun inspectZip(
        file: File,
        raf: RandomAccessFile,
        head: ByteArray,
        headLen: Int,
        fileLen: Long
    ): BinarySplitInspection? {
        val startsWithLfh = headLen >= 30 &&
            head[0] == 0x50.toByte() && head[1] == 0x4B.toByte() &&
            head[2] == 0x03.toByte() && head[3] == 0x04.toByte() &&
            DisguisedArchiveDetector.isValidZipLocalHeader(head, 0, headLen)
        val startsWithEmptyEocd = headLen >= 22 &&
            head[0] == 0x50.toByte() && head[1] == 0x4B.toByte() &&
            head[2] == 0x05.toByte() && head[3] == 0x06.toByte()
        val startsWithSpanning = headLen >= 4 &&
            head[0] == 0x50.toByte() && head[1] == 0x4B.toByte() &&
            head[2] == 0x07.toByte() && head[3] == 0x08.toByte()
        val startsWithSingleSpan = headLen >= 4 &&
            head[0] == 0x50.toByte() && head[1] == 0x4B.toByte() &&
            head[2] == 0x30.toByte() && head[3] == 0x30.toByte()

        val eocd = parseZipEocd(raf, fileLen)
        val looksSplitByName = SplitArchiveNameUtils.isSplitArchiveFileName(file.name) ||
            SplitArchiveNameUtils.parseBareNumericDisguisedName(file.name) != null

        if (eocd != null) {
            val isMultiDisk = eocd.diskNumber > 0 || eocd.cdStartDisk > 0 || eocd.totalDisks > 1
            if (isMultiDisk) {
                val summary = if (!looksSplitByName) {
                    "二进制校验发现该 ZIP 中央目录声明跨盘分卷（共 ${eocd.totalDisks} 卷），实为 PKWare 真分卷"
                } else {
                    null
                }
                return BinarySplitInspection(
                    file = file,
                    format = BinaryArchiveFormat.ZIP,
                    verdict = BinarySplitVerdict.TRUE_MULTI_VOLUME,
                    zipDiskNumber = eocd.diskNumber,
                    zipCdStartDisk = eocd.cdStartDisk,
                    zipTotalDisks = eocd.totalDisks,
                    zipCdSize = eocd.cdSize,
                    zipCdOffset = eocd.cdOffset,
                    zipEocdTotalSize = fileLen - eocd.eocdSectionStartOffset,
                    zipHasSpanningSignature = startsWithSpanning,
                    zipHasValidEocd = true,
                    correctionSummary = summary
                )
            }

            // Single-disk EOCD: check if Central Directory resides inside this file & starts with PK\x01\x02
            val cdValidInThisFile = if (eocd.cdSize == 0L) {
                true
            } else if (eocd.cdOffset in 0L until fileLen && eocd.cdOffset + eocd.cdSize <= fileLen) {
                hasFourByteSigAt(raf, eocd.cdOffset, 0x50, 0x4B, 0x01, 0x02)
            } else {
                false
            }

            val spanningMergedSingleVolume = startsWithSpanning && cdValidInThisFile &&
                (eocd.cdSize > 0L && eocd.cdOffset + eocd.cdSize == eocd.eocdSectionStartOffset)

            if (cdValidInThisFile && (!startsWithSpanning || spanningMergedSingleVolume)) {
                val summary = if (looksSplitByName) {
                    "二进制校验确认为完整独立 ZIP 归档（伪分卷），已自动跳过分卷合并直接提取"
                } else {
                    null
                }
                return BinarySplitInspection(
                    file = file,
                    format = BinaryArchiveFormat.ZIP,
                    verdict = BinarySplitVerdict.STANDALONE_COMPLETE,
                    zipDiskNumber = 0,
                    zipCdStartDisk = 0,
                    zipTotalDisks = 1,
                    zipCdSize = eocd.cdSize,
                    zipCdOffset = eocd.cdOffset,
                    zipEocdTotalSize = fileLen - eocd.eocdSectionStartOffset,
                    zipHasSpanningSignature = startsWithSpanning,
                    zipHasValidEocd = true,
                    correctionSummary = summary
                )
            }

            // Single-disk EOCD whose cdOffset exceeds this file length -> byte-sliced ZIP final volume!
            if (!cdValidInThisFile && eocd.cdOffset >= 0L && eocd.cdSize > 0L && eocd.cdOffset + eocd.cdSize > fileLen) {
                val eocdSectionSize = fileLen - eocd.eocdSectionStartOffset
                val expectedTotal = eocd.cdOffset + eocd.cdSize + eocdSectionSize
                return BinarySplitInspection(
                    file = file,
                    format = BinaryArchiveFormat.ZIP,
                    verdict = BinarySplitVerdict.TRUE_MULTI_VOLUME,
                    expectedTotalSize = expectedTotal,
                    zipDiskNumber = 0,
                    zipCdStartDisk = 0,
                    zipTotalDisks = 1,
                    zipCdSize = eocd.cdSize,
                    zipCdOffset = eocd.cdOffset,
                    zipEocdTotalSize = eocdSectionSize,
                    zipHasSpanningSignature = false,
                    zipHasValidEocd = true,
                    correctionSummary = if (!looksSplitByName) {
                        "二进制校验发现该文件为 ZIP 字节切分尾卷（完整总大小 ${ArchiveEngine.formatFileSize(expectedTotal)}）"
                    } else {
                        null
                    }
                )
            }
        }

        if (startsWithSpanning) {
            return BinarySplitInspection(
                file = file,
                format = BinaryArchiveFormat.ZIP,
                verdict = BinarySplitVerdict.TRUE_MULTI_VOLUME,
                zipHasSpanningSignature = true,
                zipHasValidEocd = false,
                correctionSummary = if (!looksSplitByName) {
                    "二进制校验发现文件头含 PKWare 跨盘分卷标记 (PK\\x07\\x08)，实为 ZIP 真分卷首卷"
                } else {
                    null
                }
            )
        }

        if (startsWithLfh || startsWithSingleSpan) {
            return BinarySplitInspection(
                file = file,
                format = BinaryArchiveFormat.ZIP,
                verdict = BinarySplitVerdict.TRUE_MULTI_VOLUME,
                zipHasSpanningSignature = false,
                zipHasValidEocd = false,
                correctionSummary = if (!looksSplitByName) {
                    "二进制校验发现该 ZIP 缺少尾部中央目录结束记录 (EOCD)，实为字节切分真分卷首卷"
                } else {
                    null
                }
            )
        }

        if (startsWithEmptyEocd) {
            return BinarySplitInspection(
                file = file,
                format = BinaryArchiveFormat.ZIP,
                verdict = BinarySplitVerdict.STANDALONE_COMPLETE,
                zipDiskNumber = 0,
                zipTotalDisks = 1,
                zipHasValidEocd = true
            )
        }

        return null
    }

    // -------------------------------------------------------------------------
    // Low-Level Binary Parsing Helpers
    // -------------------------------------------------------------------------

    private enum class RarWalkResult { COMPLETE, TRUNCATED, INCONCLUSIVE }

    private fun walkRar5BlockCompleteness(
        raf: RandomAccessFile,
        firstBlockAfterMain: Long,
        fileLen: Long
    ): RarWalkResult {
        var pos = firstBlockAfterMain
        var blocks = 0
        while (pos < fileLen && blocks < MAX_RAR_BLOCKS_TO_WALK) {
            if (pos + 6L > fileLen) return RarWalkResult.TRUNCATED
            raf.seek(pos)
            readLeU32Raf(raf) ?: return RarWalkResult.TRUNCATED
            val headerSize = readRar5Vint(raf) ?: return RarWalkResult.TRUNCATED
            val bodyStart = raf.filePointer
            val bodyEnd = bodyStart + headerSize
            if (headerSize < 2L || bodyEnd > fileLen) return RarWalkResult.TRUNCATED

            val headerType = readRar5Vint(raf) ?: return RarWalkResult.TRUNCATED
            val headerFlags = readRar5Vint(raf) ?: return RarWalkResult.TRUNCATED
            if ((headerFlags and 0x0001L) != 0L) {
                readRar5Vint(raf) ?: return RarWalkResult.TRUNCATED
            }
            val dataSize = if ((headerFlags and 0x0002L) != 0L) {
                readRar5Vint(raf) ?: return RarWalkResult.TRUNCATED
            } else {
                0L
            }
            if (dataSize < 0L || bodyEnd > Long.MAX_VALUE - dataSize) return RarWalkResult.TRUNCATED
            val nextPos = bodyEnd + dataSize
            if (nextPos > fileLen) return RarWalkResult.TRUNCATED

            if (headerType == 5L) {
                val endFlags = readRar5Vint(raf) ?: 0L
                val hasNextVol = (endFlags and 0x0001L) != 0L
                return if (hasNextVol) RarWalkResult.TRUNCATED else RarWalkResult.COMPLETE
            }

            if (nextPos <= pos) return RarWalkResult.INCONCLUSIVE
            pos = nextPos
            blocks++
        }
        return if (pos == fileLen && blocks > 0) RarWalkResult.COMPLETE else RarWalkResult.INCONCLUSIVE
    }

    private fun readRar5EndArcNextVolume(
        raf: RandomAccessFile,
        firstBlockAfterMain: Long,
        fileLen: Long
    ): Boolean? {
        var pos = firstBlockAfterMain
        var blocks = 0
        while (pos + 6L <= fileLen && blocks < MAX_RAR_BLOCKS_TO_WALK) {
            raf.seek(pos)
            readLeU32Raf(raf) ?: break
            val headerSize = readRar5Vint(raf) ?: break
            val bodyStart = raf.filePointer
            val bodyEnd = bodyStart + headerSize
            if (headerSize < 2L || bodyEnd > fileLen) break

            val headerType = readRar5Vint(raf) ?: break
            val headerFlags = readRar5Vint(raf) ?: break
            if ((headerFlags and 0x0001L) != 0L) {
                readRar5Vint(raf) ?: break
            }
            val dataSize = if ((headerFlags and 0x0002L) != 0L) {
                readRar5Vint(raf) ?: break
            } else {
                0L
            }
            if (headerType == 5L) {
                val endFlags = readRar5Vint(raf) ?: return null
                return (endFlags and 0x0001L) != 0L
            }
            if (dataSize < 0L || bodyEnd > Long.MAX_VALUE - dataSize) break
            val nextPos = bodyEnd + dataSize
            if (nextPos <= pos || nextPos > fileLen) break
            pos = nextPos
            blocks++
        }
        return null
    }

    private fun walkRar4BlockCompleteness(
        raf: RandomAccessFile,
        firstBlockAfterMain: Long,
        fileLen: Long
    ): RarWalkResult {
        var pos = firstBlockAfterMain
        var blocks = 0
        val hdr = ByteArray(11)
        while (pos < fileLen && blocks < MAX_RAR_BLOCKS_TO_WALK) {
            if (pos + 7L > fileLen) return RarWalkResult.TRUNCATED
            raf.seek(pos)
            raf.readFully(hdr, 0, 7)
            val headType = hdr[2].toInt() and 0xFF
            val headFlags = readLeU16(hdr, 3)
            val headSize = readLeU16(hdr, 5)
            if (headSize < 7 || pos + headSize > fileLen) return RarWalkResult.TRUNCATED

            if (headType == 0x7B) {
                val hasNextVol = (headFlags and 0x0001) != 0
                return if (hasNextVol) RarWalkResult.TRUNCATED else RarWalkResult.COMPLETE
            }

            var addSize = 0L
            val hasAddSize = (headFlags and 0x8000) != 0 || headType == 0x74
            if (hasAddSize) {
                if (headSize < 11 || pos + 11L > fileLen) return RarWalkResult.TRUNCATED
                raf.readFully(hdr, 7, 4)
                addSize = readLeU32(hdr, 7)
                if (headType == 0x74 && (headFlags and 0x0100) != 0 && headSize >= 36 && pos + 36L <= fileLen) {
                    val hiBuf = ByteArray(4)
                    raf.seek(pos + 32L)
                    raf.readFully(hiBuf)
                    val highPack = readLeU32(hiBuf, 0)
                    addSize = addSize or (highPack shl 32)
                }
            }

            if (addSize < 0L || pos + headSize > Long.MAX_VALUE - addSize) return RarWalkResult.TRUNCATED
            val nextPos = pos + headSize + addSize
            if (nextPos > fileLen) return RarWalkResult.TRUNCATED
            if (nextPos <= pos) return RarWalkResult.INCONCLUSIVE
            pos = nextPos
            blocks++
        }
        return if (pos == fileLen && blocks > 0) RarWalkResult.COMPLETE else RarWalkResult.INCONCLUSIVE
    }

    /**
     * Walks RAR4 blocks to `HEAD_ENDARC` (`0x7B`) and extracts `(hasNextVolume, volumeNumber1Based?)`.
     * Supports optional `EARC_VOLNUMBER` (`0x0008`) field (2-byte little-endian 0-based volume index).
     */
    private fun readRar4EndArcInfo(
        raf: RandomAccessFile,
        firstBlockAfterMain: Long,
        fileLen: Long
    ): Pair<Boolean, Int?>? {
        var pos = firstBlockAfterMain
        var blocks = 0
        val hdr = ByteArray(11)
        while (pos + 7L <= fileLen && blocks < MAX_RAR_BLOCKS_TO_WALK) {
            raf.seek(pos)
            raf.readFully(hdr, 0, 7)
            val headType = hdr[2].toInt() and 0xFF
            val headFlags = readLeU16(hdr, 3)
            val headSize = readLeU16(hdr, 5)
            if (headSize < 7 || pos + headSize > fileLen) break
            if (headType == 0x7B) {
                val hasNext = (headFlags and 0x0001) != 0
                var volNum1Based: Int? = null
                if ((headFlags and 0x0008) != 0) {
                    var cursor = pos + 7L
                    if ((headFlags and 0x0002) != 0) cursor += 4L // EARC_DATACRC
                    if (cursor + 2L <= pos + headSize) {
                        raf.seek(cursor)
                        val vBuf = ByteArray(2)
                        raf.readFully(vBuf)
                        volNum1Based = readLeU16(vBuf, 0) + 1
                    }
                }
                return hasNext to volNum1Based
            }
            var addSize = 0L
            val hasAddSize = (headFlags and 0x8000) != 0 || headType == 0x74
            if (hasAddSize) {
                if (headSize < 11 || pos + 11L > fileLen) break
                raf.readFully(hdr, 7, 4)
                addSize = readLeU32(hdr, 7)
                if (headType == 0x74 && (headFlags and 0x0100) != 0 && headSize >= 36 && pos + 36L <= fileLen) {
                    val hiBuf = ByteArray(4)
                    raf.seek(pos + 32L)
                    raf.readFully(hiBuf)
                    val highPack = readLeU32(hiBuf, 0)
                    addSize = addSize or (highPack shl 32)
                }
            }
            if (addSize < 0L || pos + headSize > Long.MAX_VALUE - addSize) break
            val nextPos = pos + headSize + addSize
            if (nextPos <= pos || nextPos > fileLen) break
            pos = nextPos
            blocks++
        }
        return null
    }

    private data class ParsedZipEocd(
        val diskNumber: Int,
        val cdStartDisk: Int,
        val totalDisks: Int,
        val cdSize: Long,
        val cdOffset: Long,
        val eocdSectionStartOffset: Long
    )

    private fun parseZipEocd(raf: RandomAccessFile, fileLen: Long): ParsedZipEocd? {
        if (fileLen < 22L) return null
        val tailLen = minOf(fileLen, MAX_ZIP_EOCD_SCAN_BYTES).toInt()
        val tailStart = fileLen - tailLen
        val tail = ByteArray(tailLen)
        raf.seek(tailStart)
        raf.readFully(tail)

        var eocdIdx = -1
        for (i in tailLen - 22 downTo 0) {
            if (tail[i] == 0x50.toByte() && tail[i + 1] == 0x4B.toByte() &&
                tail[i + 2] == 0x05.toByte() && tail[i + 3] == 0x06.toByte()
            ) {
                val commentLen = readLeU16(tail, i + 20)
                if (tailStart + i + 22L + commentLen == fileLen) {
                    eocdIdx = i
                    break
                }
            }
        }
        if (eocdIdx == -1) return null

        var diskNumber = readLeU16(tail, eocdIdx + 4)
        var cdStartDisk = readLeU16(tail, eocdIdx + 6)
        var cdSize = readLeU32(tail, eocdIdx + 12)
        var cdOffset = readLeU32(tail, eocdIdx + 16)
        var totalDisks = if (diskNumber == 0xFFFF) 1 else (diskNumber + 1)
        var eocdSectionStartOffset = tailStart + eocdIdx

        // Check ZIP64 EOCD Locator immediately preceding standard EOCD
        val locatorIdx = eocdIdx - 20
        if (locatorIdx >= 0 &&
            tail[locatorIdx] == 0x50.toByte() && tail[locatorIdx + 1] == 0x4B.toByte() &&
            tail[locatorIdx + 2] == 0x06.toByte() && tail[locatorIdx + 3] == 0x07.toByte()
        ) {
            val z64CdDisk = readLeU32(tail, locatorIdx + 4).toInt()
            val z64EocdOffset = readLeI64(tail, locatorIdx + 8)
            val z64TotalDisks = readLeU32(tail, locatorIdx + 16)
            if (z64TotalDisks in 1L until Int.MAX_VALUE.toLong()) {
                totalDisks = z64TotalDisks.toInt()
            }
            if (cdStartDisk == 0xFFFF) {
                cdStartDisk = z64CdDisk
            }
            eocdSectionStartOffset = tailStart + locatorIdx
            if (z64EocdOffset in 0L..(fileLen - 56L)) {
                val z64 = ByteArray(56)
                raf.seek(z64EocdOffset)
                raf.readFully(z64)
                if (z64[0] == 0x50.toByte() && z64[1] == 0x4B.toByte() &&
                    z64[2] == 0x06.toByte() && z64[3] == 0x06.toByte()
                ) {
                    val dNum = readLeU32(z64, 16)
                    val cdDisk = readLeU32(z64, 20)
                    if (dNum in 0L until Int.MAX_VALUE.toLong()) diskNumber = dNum.toInt()
                    if (cdDisk in 0L until Int.MAX_VALUE.toLong()) cdStartDisk = cdDisk.toInt()
                    cdSize = readLeI64(z64, 40)
                    cdOffset = readLeI64(z64, 48)
                    totalDisks = if (z64TotalDisks in 1L until Int.MAX_VALUE.toLong()) {
                        maxOf(z64TotalDisks.toInt(), diskNumber + 1)
                    } else {
                        maxOf(1, diskNumber + 1)
                    }
                    eocdSectionStartOffset = minOf(eocdSectionStartOffset, z64EocdOffset)
                }
            }
        }

        return ParsedZipEocd(
            diskNumber = diskNumber,
            cdStartDisk = cdStartDisk,
            totalDisks = totalDisks,
            cdSize = cdSize,
            cdOffset = cdOffset,
            eocdSectionStartOffset = eocdSectionStartOffset
        )
    }

    private fun inferDeclaredFormatFromName(fileName: String): BinaryArchiveFormat {
        val norm = SplitArchiveNameUtils.normalizeArchiveFileName(fileName).lowercase(Locale.ROOT)
        val ext = SplitArchiveNameUtils.getNormalizedExtension(norm)
        return when {
            SplitArchiveNameUtils.is7zNumericSplitName(norm) || ext == "7z" || ext == "7zip" ->
                BinaryArchiveFormat.SEVEN_Z
            SplitArchiveNameUtils.isZipNumericSplitName(norm) || ext == "zip" || ext == "zipx" || ext.matches(Regex("^z\\d+$")) ->
                BinaryArchiveFormat.ZIP
            SplitArchiveNameUtils.isRarNumericSplitName(norm) || ext == "rar" || ext == "rar5" || ext.matches(Regex("^r\\d+$")) ->
                BinaryArchiveFormat.RAR5
            else -> BinaryArchiveFormat.UNKNOWN
        }
    }

    private fun isFormatFamilyCompatible(declared: BinaryArchiveFormat, actual: BinaryArchiveFormat): Boolean {
        if (declared == actual) return true
        val rarFamily = setOf(BinaryArchiveFormat.RAR4, BinaryArchiveFormat.RAR5)
        return declared in rarFamily && actual in rarFamily
    }

    private fun verifyCrc32Range(
        raf: RandomAccessFile,
        startOffset: Long,
        length: Long,
        expectedCrc: Long
    ): Boolean {
        if (startOffset < 0L || length < 0L) return false
        raf.seek(startOffset)
        val crc = CRC32()
        val buf = ByteArray(minOf(length, 65536L).toInt().coerceAtLeast(1))
        var remaining = length
        while (remaining > 0L) {
            val toRead = minOf(remaining, buf.size.toLong()).toInt()
            val read = raf.read(buf, 0, toRead)
            if (read <= 0) return false
            crc.update(buf, 0, read)
            remaining -= read
        }
        return crc.value == expectedCrc
    }

    private fun hasFourByteSigAt(
        raf: RandomAccessFile,
        offset: Long,
        b0: Int,
        b1: Int,
        b2: Int,
        b3: Int
    ): Boolean {
        val sig = ByteArray(4)
        raf.seek(offset)
        val read = raf.read(sig)
        return read == 4 &&
            (sig[0].toInt() and 0xFF) == b0 &&
            (sig[1].toInt() and 0xFF) == b1 &&
            (sig[2].toInt() and 0xFF) == b2 &&
            (sig[3].toInt() and 0xFF) == b3
    }

    private fun readRar5Vint(raf: RandomAccessFile): Long? {
        var result = 0L
        var shift = 0
        for (i in 0 until 10) {
            val b = raf.read()
            if (b == -1) return null
            result = result or ((b.toLong() and 0x7FL) shl shift)
            if ((b and 0x80) == 0) return result
            shift += 7
        }
        return null
    }

    private fun readLeU32Raf(raf: RandomAccessFile): Long? {
        val b = ByteArray(4)
        val read = raf.read(b)
        if (read < 4) return null
        return readLeU32(b, 0)
    }

    private fun readLeU16(buf: ByteArray, offset: Int): Int =
        (buf[offset].toInt() and 0xFF) or ((buf[offset + 1].toInt() and 0xFF) shl 8)

    private fun readLeU32(buf: ByteArray, offset: Int): Long =
        (buf[offset].toLong() and 0xFFL) or
            ((buf[offset + 1].toLong() and 0xFFL) shl 8) or
            ((buf[offset + 2].toLong() and 0xFFL) shl 16) or
            ((buf[offset + 3].toLong() and 0xFFL) shl 24)

    private fun readLeI64(buf: ByteArray, offset: Int): Long =
        (buf[offset].toLong() and 0xFFL) or
            ((buf[offset + 1].toLong() and 0xFFL) shl 8) or
            ((buf[offset + 2].toLong() and 0xFFL) shl 16) or
            ((buf[offset + 3].toLong() and 0xFFL) shl 24) or
            ((buf[offset + 4].toLong() and 0xFFL) shl 32) or
            ((buf[offset + 5].toLong() and 0xFFL) shl 40) or
            ((buf[offset + 6].toLong() and 0xFFL) shl 48) or
            ((buf[offset + 7].toLong() and 0xFFL) shl 56)
}
