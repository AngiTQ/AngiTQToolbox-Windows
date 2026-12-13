package com.angitq.toolbox.core.archive

import java.io.File
import java.io.RandomAccessFile
import java.util.Locale

/**
 * Cross-prefix RAR split-volume chain discovery & verification engine.
 *
 * Solves the case where volumes of a multi-volume RAR4/RAR5 archive have had their
 * filename prefixes renamed to completely different names (e.g., `123.part1.rar`,
 * `123.part2.rar`, `123.part3.rar` renamed to `456.part1.rar`, `336.part2.rar`,
 * `580.part3.rar`, or legacy `456.rar` + `336.r00` + `580.r01`, including obfuscated
 * extensions like `336.part2.r_a_r.mp4`).
 *
 * Matching strategy (strictly ordered to prevent ever mixing unrelated RAR archives):
 * 1. Primary proof (unencrypted headers): RAR4/RAR5 `SPLIT_AFTER ↔ SPLIT_BEFORE` file
 *    header continuation match (exact internal filename bytes/UTF-8 + unpacked size +
 *    mtime/compression method + matching RAR4/RAR5 version + consecutive volume number).
 * 2. Structural consistency: matching RAR version (RAR4 vs RAR5), matching naming style
 *    (new `.partN.rar` vs legacy `.rar/.rXX`), `hasNextVolume != false` on preceding volume,
 *    and excluding volumes that already belong to another complete same-prefix RAR archive.
 * 3. Safe fallback for encrypted headers (`-hp`) or clean file-boundary splits (no split
 *    file crossing the volume boundary): links ONLY when there is a single unique candidate
 *    for the missing volume sequence number with matching encryption profile and consistent
 *    volume size. If two or more candidates compete ambiguously, refuses to guess.
 */
object RarCrossPrefixChainMatcher {

    private val RAR5_SIG = byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x01, 0x00)
    private val RAR4_SIG = byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x00)

    private const val MAX_BLOCKS_TO_SCAN = 25_000
    private const val MAX_SIG_SEARCH_WINDOW = 65_536

    data class SplitFileDescriptor(
        val rawNameKey: String,
        val unpackedSize: Long,
        val mtime: Long,
        val compressionMethod: Int,
        val isDirectory: Boolean
    ) {
        fun matchesContinuation(nextLeading: SplitFileDescriptor): Boolean {
            if (rawNameKey.isEmpty() || rawNameKey != nextLeading.rawNameKey) return false
            if (unpackedSize != nextLeading.unpackedSize) return false
            if (isDirectory != nextLeading.isDirectory) return false
            if (mtime != 0L && nextLeading.mtime != 0L && mtime != nextLeading.mtime) return false
            if (compressionMethod != 0 && nextLeading.compressionMethod != 0 &&
                compressionMethod != nextLeading.compressionMethod
            ) {
                return false
            }
            return true
        }
    }

    data class RarChainNode(
        val file: File,
        val isRar5: Boolean,
        val isMultiVolume: Boolean,
        val isNewNaming: Boolean?,
        val isHeaderEncrypted: Boolean,
        val cryptProfile: String?,
        val headerVolumeNumber: Int?,
        val resolvedSeq: Int,
        val hasNextVolume: Boolean?,
        val leadingSplitFile: SplitFileDescriptor?,
        val trailingSplitFile: SplitFileDescriptor?,
        val fileSize: Long
    )

    /**
     * Quick filename pre-filter to avoid opening non-RAR files when scanning a directory.
     * Supports standard `.partN.rar`, `.rar`, `.rar5`, legacy `.r00`..`.r999`, and
     * obfuscated RAR split filenames normalized by [SplitArchiveNameUtils].
     */
    fun isCandidateRarVolumeFileName(fileName: String): Boolean {
        val norm = SplitArchiveNameUtils.normalizeArchiveFileName(fileName)
        val ext = SplitArchiveNameUtils.getNormalizedExtension(norm)
        if (ext == "rar" || ext == "rar5") return true
        if (ext.matches(Regex("^r\\d{2,4}$"))) return true
        return false
    }

    /**
     * Parses a RAR4 or RAR5 volume file in O(number of headers) using `seek()` to skip
     * compressed payloads, extracting volume metadata and cross-volume `SPLIT_BEFORE` /
     * `SPLIT_AFTER` file header descriptors.
     */
    fun inspectRarChainNode(
        file: File,
        fallbackSeqProvider: (File) -> Int = { resolveFilenameRarSeq(it) }
    ): RarChainNode? {
        if (!file.exists() || !file.isFile) return null
        val fileLen = file.length()
        if (fileLen < 14L) return null

        val sigInfo = findRarSignature(file, fileLen) ?: return null
        val (sigOffset, isRar5) = sigInfo

        return try {
            if (isRar5) {
                parseRar5Node(file, fileLen, sigOffset, fallbackSeqProvider)
            } else {
                parseRar4Node(file, fileLen, sigOffset, fallbackSeqProvider)
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Attempts to discover a cross-prefix RAR split-volume chain anchored on [targetFile]
     * and its [samePrefixParts].
     *
     * Fast path: returns [samePrefixParts] immediately without inspecting directory siblings
     * if [targetFile] is not a multi-volume RAR archive OR if [samePrefixParts] already forms
     * a complete, contiguous RAR chain from volume 1 through its final volume.
     */
    fun findCrossPrefixRarChain(
        targetFile: File,
        dirFiles: List<File>,
        samePrefixParts: List<File>,
        seqProvider: (File) -> Int = { resolveFilenameRarSeq(it) }
    ): List<File> {
        if (dirFiles.size <= 1) return samePrefixParts
        if (!isCandidateRarVolumeFileName(targetFile.name)) return samePrefixParts

        val anchorNode = inspectRarChainNode(targetFile, seqProvider) ?: return samePrefixParts
        if (!anchorNode.isMultiVolume) return samePrefixParts

        // Inspect existing same-prefix parts to verify whether the chain is already complete.
        val seededNodes = mutableMapOf<Int, RarChainNode>()
        val samePrefixNodes = mutableListOf<RarChainNode>()
        for (part in samePrefixParts) {
            val node = if (part.absolutePath == targetFile.absolutePath) {
                anchorNode
            } else {
                inspectRarChainNode(part, seqProvider)
            }
            if (node != null && node.isRar5 == anchorNode.isRar5 && node.resolvedSeq in 1 until Int.MAX_VALUE) {
                samePrefixNodes.add(node)
                seededNodes.putIfAbsent(node.resolvedSeq, node)
            }
        }
        if (anchorNode.resolvedSeq in 1 until Int.MAX_VALUE) {
            seededNodes.putIfAbsent(anchorNode.resolvedSeq, anchorNode)
        }

        if (isChainAlreadyComplete(seededNodes)) {
            return samePrefixParts
        }

        // Gather compatible RAR multi-volume candidates from the same directory.
        val allNodes = mutableListOf<RarChainNode>()
        val seenPaths = HashSet<String>()
        for (node in seededNodes.values) {
            allNodes.add(node)
            seenPaths.add(node.file.absolutePath)
        }

        for (candidateFile in dirFiles) {
            if (!candidateFile.isFile) continue
            if (candidateFile.absolutePath in seenPaths) continue
            if (!isCandidateRarVolumeFileName(candidateFile.name)) continue
            if (candidateFile.length() < 14L) continue

            val node = inspectRarChainNode(candidateFile, seqProvider) ?: continue
            if (!node.isMultiVolume) continue
            if (node.isRar5 != anchorNode.isRar5) continue
            if (node.isHeaderEncrypted != anchorNode.isHeaderEncrypted) continue
            if (anchorNode.isHeaderEncrypted && anchorNode.cryptProfile != null &&
                node.cryptProfile != null && node.cryptProfile != anchorNode.cryptProfile
            ) {
                continue
            }
            if (anchorNode.isNewNaming != null && node.isNewNaming != null &&
                anchorNode.isNewNaming != node.isNewNaming
            ) {
                continue
            }
            if (node.resolvedSeq !in 1 until Int.MAX_VALUE) continue

            allNodes.add(node)
            seenPaths.add(candidateFile.absolutePath)
        }

        if (allNodes.size <= seededNodes.size) return samePrefixParts

        // Protect volumes belonging to OTHER complete same-prefix RAR archives in the same directory
        // so a stray renamed volume never steals parts from an intact sibling archive.
        val anchorPrefixKey = getRarPrefixGroupKey(targetFile)
        val protectedPaths = findProtectedCompleteArchivePaths(allNodes, anchorPrefixKey)

        val candidatePool = allNodes.filter { node ->
            node.file.absolutePath !in protectedPaths &&
                seededNodes.values.none { it.file.absolutePath == node.file.absolutePath }
        }
        if (candidatePool.isEmpty()) return samePrefixParts

        val chainBySeq = seededNodes.toMutableMap()
        val usedPaths = chainBySeq.values.mapTo(HashSet()) { it.file.absolutePath }

        // Iteratively expand forward (seq -> seq + 1) and backward (seq -> seq - 1) until stable.
        var progressed = true
        while (progressed) {
            progressed = false

            // Forward pass (also fills middle gaps, e.g., part1 + part3 -> fills renamed part2).
            val forwardKeys = chainBySeq.keys.sorted()
            for (seq in forwardKeys) {
                val curr = chainBySeq[seq] ?: continue
                if (curr.hasNextVolume == false) continue
                val nextSeq = seq + 1
                if (nextSeq in chainBySeq) continue

                val afterNext = chainBySeq[nextSeq + 1]
                val nextNode = selectBestAdjacentCandidate(
                    left = curr,
                    right = afterNext,
                    targetSeq = nextSeq,
                    candidatePool = candidatePool,
                    usedPaths = usedPaths
                )
                if (nextNode != null) {
                    chainBySeq[nextSeq] = nextNode
                    usedPaths.add(nextNode.file.absolutePath)
                    progressed = true
                }
            }

            // Backward pass (e.g., user tapped renamed part3 -> finds part2 -> finds part1).
            val backwardKeys = chainBySeq.keys.sortedDescending()
            for (seq in backwardKeys) {
                val curr = chainBySeq[seq] ?: continue
                val prevSeq = seq - 1
                if (prevSeq < 1 || prevSeq in chainBySeq) continue

                val beforePrev = chainBySeq[prevSeq - 1]
                val prevNode = selectBestAdjacentCandidate(
                    left = beforePrev,
                    right = curr,
                    targetSeq = prevSeq,
                    candidatePool = candidatePool,
                    usedPaths = usedPaths
                )
                if (prevNode != null) {
                    chainBySeq[prevSeq] = prevNode
                    usedPaths.add(prevNode.file.absolutePath)
                    progressed = true
                }
            }
        }

        if (chainBySeq.size <= samePrefixParts.size) {
            return samePrefixParts
        }
        return chainBySeq.toSortedMap().values.map { it.file }
    }

    /**
     * Checks whether a candidate file has differing prefix from another part in a discovered RAR split list.
     */
    fun hasCrossPrefixParts(parts: List<File>): Boolean {
        if (parts.size <= 1) return false
        val firstKey = getRarPrefixGroupKey(parts.first())
        return parts.any { getRarPrefixGroupKey(it) != firstKey }
    }

    private fun isChainAlreadyComplete(chainBySeq: Map<Int, RarChainNode>): Boolean {
        if (chainBySeq.size <= 1) return false
        val sortedKeys = chainBySeq.keys.sorted()
        if (sortedKeys.first() != 1) return false
        for (i in 1 until sortedKeys.size) {
            if (sortedKeys[i] != sortedKeys[i - 1] + 1) return false
        }
        val last = chainBySeq[sortedKeys.last()] ?: return false
        return last.hasNextVolume == false
    }

    private fun findProtectedCompleteArchivePaths(
        allNodes: List<RarChainNode>,
        anchorPrefixKey: String
    ): Set<String> {
        val protected = HashSet<String>()
        val groups = allNodes.groupBy { getRarPrefixGroupKey(it.file) }
        for ((prefixKey, nodes) in groups) {
            if (prefixKey == anchorPrefixKey || nodes.size < 2) continue
            val bySeq = mutableMapOf<Int, RarChainNode>()
            for (n in nodes) {
                bySeq.putIfAbsent(n.resolvedSeq, n)
            }
            if (isChainAlreadyComplete(bySeq)) {
                nodes.forEach { protected.add(it.file.absolutePath) }
            }
        }
        return protected
    }

    private enum class LinkStrength {
        INCOMPATIBLE,
        FALLBACK_COMPATIBLE,
        STRONG_SPLIT_MATCH
    }

    private fun evaluateLink(left: RarChainNode, right: RarChainNode): LinkStrength {
        if (left.resolvedSeq + 1 != right.resolvedSeq) return LinkStrength.INCOMPATIBLE
        if (left.isRar5 != right.isRar5) return LinkStrength.INCOMPATIBLE
        if (left.hasNextVolume == false) return LinkStrength.INCOMPATIBLE
        if (left.isHeaderEncrypted != right.isHeaderEncrypted) return LinkStrength.INCOMPATIBLE
        if (left.isNewNaming != null && right.isNewNaming != null && left.isNewNaming != right.isNewNaming) {
            return LinkStrength.INCOMPATIBLE
        }

        // Case 1: Encrypted headers (-hp) — file headers are encrypted so split-file metadata is unavailable.
        if (left.isHeaderEncrypted && right.isHeaderEncrypted) {
            if (left.cryptProfile != null && right.cryptProfile != null && left.cryptProfile != right.cryptProfile) {
                return LinkStrength.INCOMPATIBLE
            }
            return if (isSizeConsistentForFallback(left, right)) {
                LinkStrength.FALLBACK_COMPATIBLE
            } else {
                LinkStrength.INCOMPATIBLE
            }
        }

        // Case 2: Unencrypted headers — check SPLIT_AFTER <-> SPLIT_BEFORE proof.
        val leftTrail = left.trailingSplitFile
        val rightLead = right.leadingSplitFile

        if (leftTrail != null || rightLead != null) {
            // If either side declares a split file crossing the boundary, BOTH sides MUST match!
            return if (leftTrail != null && rightLead != null && leftTrail.matchesContinuation(rightLead)) {
                LinkStrength.STRONG_SPLIT_MATCH
            } else {
                LinkStrength.INCOMPATIBLE
            }
        }

        // Case 3: Exact file-boundary split (no file split across the volume boundary).
        return if (isSizeConsistentForFallback(left, right)) {
            LinkStrength.FALLBACK_COMPATIBLE
        } else {
            LinkStrength.INCOMPATIBLE
        }
    }

    private fun isSizeConsistentForFallback(left: RarChainNode, right: RarChainNode): Boolean {
        val leftSize = left.fileSize
        val rightSize = right.fileSize
        if (leftSize <= 0L || rightSize <= 0L) return false

        // Non-tail consecutive RAR volumes created with a fixed volume size are equal (or within tiny header variance).
        // Final volume (hasNextVolume == false) or unknown-end encrypted last volume must not vastly exceed previous volume.
        val maxSize = maxOf(leftSize, rightSize)
        val tolerance = maxOf(65_536L, (maxSize * 0.05).toLong())
        return if (right.hasNextVolume == true) {
            kotlin.math.abs(leftSize - rightSize) <= tolerance
        } else {
            rightSize <= leftSize + tolerance
        }
    }

    private fun selectBestAdjacentCandidate(
        left: RarChainNode?,
        right: RarChainNode?,
        targetSeq: Int,
        candidatePool: List<RarChainNode>,
        usedPaths: Set<String>
    ): RarChainNode? {
        val strongMatches = mutableListOf<RarChainNode>()
        val fallbackMatches = mutableListOf<RarChainNode>()

        for (cand in candidatePool) {
            if (cand.resolvedSeq != targetSeq) continue
            if (cand.file.absolutePath in usedPaths) continue

            val leftStrength = if (left != null) evaluateLink(left, cand) else null
            val rightStrength = if (right != null) evaluateLink(cand, right) else null

            if (leftStrength == LinkStrength.INCOMPATIBLE || rightStrength == LinkStrength.INCOMPATIBLE) {
                continue
            }

            val isStrong = leftStrength == LinkStrength.STRONG_SPLIT_MATCH ||
                rightStrength == LinkStrength.STRONG_SPLIT_MATCH

            if (isStrong) {
                strongMatches.add(cand)
            } else if (leftStrength == LinkStrength.FALLBACK_COMPATIBLE || rightStrength == LinkStrength.FALLBACK_COMPATIBLE) {
                fallbackMatches.add(cand)
            }
        }

        // Tier 1: Strong SPLIT_AFTER <-> SPLIT_BEFORE proof.
        if (strongMatches.size == 1) return strongMatches.first()
        if (strongMatches.size > 1) {
            // Multiple copies of the exact same continuation file (rare duplicate in same folder):
            // disambiguate by closest volume size to neighbor; refuse if still tied.
            val refSize = left?.fileSize ?: right?.fileSize ?: 0L
            val sorted = strongMatches.sortedBy { kotlin.math.abs(it.fileSize - refSize) }
            val bestDiff = kotlin.math.abs(sorted[0].fileSize - refSize)
            val secondDiff = kotlin.math.abs(sorted[1].fileSize - refSize)
            return if (bestDiff < secondDiff) sorted[0] else null
        }

        // Tier 2: Safe fallback (encrypted headers / clean file-boundary cut) — ONLY when unique!
        if (fallbackMatches.size == 1) return fallbackMatches.first()

        // Ambiguous (2+ competing candidates without SPLIT_AFTER/SPLIT_BEFORE proof) -> refuse to guess!
        return null
    }

    private fun findRarSignature(file: File, fileLen: Long): Pair<Long, Boolean>? {
        return try {
            RandomAccessFile(file, "r").use { raf ->
                val headLen = minOf(fileLen, 16L).toInt()
                val head = ByteArray(headLen)
                raf.readFully(head)
                if (matchesBytesAt(head, 0, RAR5_SIG)) return 0L to true
                if (matchesBytesAt(head, 0, RAR4_SIG)) return 0L to false

                // Support SFX / slightly prefixed RAR volume 1
                val winLen = minOf(fileLen, MAX_SIG_SEARCH_WINDOW.toLong()).toInt()
                if (winLen <= headLen) return null
                raf.seek(0L)
                val buf = ByteArray(winLen)
                raf.readFully(buf)
                for (i in 1..winLen - 8) {
                    if (buf[i] == 0x52.toByte() && buf[i + 1] == 0x61.toByte() &&
                        buf[i + 2] == 0x72.toByte() && buf[i + 3] == 0x21.toByte() &&
                        buf[i + 4] == 0x1A.toByte() && buf[i + 5] == 0x07.toByte()
                    ) {
                        if (buf[i + 6] == 0x01.toByte() && buf[i + 7] == 0x00.toByte()) {
                            return i.toLong() to true
                        }
                        if (buf[i + 6] == 0x00.toByte()) {
                            return i.toLong() to false
                        }
                    }
                }
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun parseRar5Node(
        file: File,
        fileLen: Long,
        sigOffset: Long,
        fallbackSeqProvider: (File) -> Int
    ): RarChainNode? {
        var isMultiVolume = false
        var isHeaderEncrypted = false
        var cryptProfile: String? = null
        var headerVolNum: Int? = null
        var hasNextVolume: Boolean? = null
        var leadingSplit: SplitFileDescriptor? = null
        var trailingSplit: SplitFileDescriptor? = null

        RandomAccessFile(file, "r").use { raf ->
            var pos = sigOffset + 8L
            var blocksScanned = 0

            while (pos + 6L <= fileLen && blocksScanned < MAX_BLOCKS_TO_SCAN) {
                blocksScanned++
                raf.seek(pos)
                raf.skipBytes(4) // 4-byte Header CRC32
                val headerSize = readVint(raf) ?: break
                if (headerSize <= 0L || headerSize > 16L * 1024L * 1024L) break

                val headerBodyStart = raf.filePointer
                val headerEnd = headerBodyStart + headerSize
                if (headerEnd > fileLen) break

                val headerType = readVint(raf) ?: break
                val headerFlags = readVint(raf) ?: break
                if ((headerFlags and 0x0001L) != 0L) {
                    readVint(raf) ?: break // extra area size
                }
                val dataSize = if ((headerFlags and 0x0002L) != 0L) {
                    readVint(raf) ?: break
                } else {
                    0L
                }
                if (dataSize < 0L) break

                when (headerType) {
                    1L -> { // HEAD_MAIN
                        val archiveFlags = readVint(raf) ?: 0L
                        isMultiVolume = (archiveFlags and 0x0001L) != 0L
                        val hasVolNum = (archiveFlags and 0x0002L) != 0L
                        headerVolNum = if (hasVolNum) {
                            val v0 = readVint(raf)
                            if (v0 != null && v0 in 0L..999_999L) (v0 + 1L).toInt() else null
                        } else if (isMultiVolume) {
                            1
                        } else {
                            null
                        }
                    }

                    4L -> { // HEAD_CRYPT (RAR5 encrypted headers)
                        isHeaderEncrypted = true
                        val encVersion = readVint(raf) ?: 0L
                        val encFlags = readVint(raf) ?: 0L
                        val kdfCount = if (raf.filePointer < headerEnd) raf.readUnsignedByte() else 0
                        cryptProfile = "rar5:$encVersion:$encFlags:$kdfCount"
                        // In RAR5 with encrypted headers, HEAD_MAIN is encrypted too; infer multi-volume from split filename.
                        if (isExplicitRarSplitFileName(file.name)) {
                            isMultiVolume = true
                        }
                        break
                    }

                    2L -> { // HEAD_FILE
                        val splitBefore = (headerFlags and 0x0008L) != 0L
                        val splitAfter = (headerFlags and 0x0010L) != 0L
                        if (splitBefore || splitAfter) {
                            val desc = parseRar5FileDescriptor(raf, headerEnd)
                            if (desc != null) {
                                if (splitBefore && leadingSplit == null) {
                                    leadingSplit = desc
                                }
                                if (splitAfter) {
                                    trailingSplit = desc
                                }
                            }
                        }
                    }

                    5L -> { // HEAD_ENDARC
                        val endFlags = if (raf.filePointer < headerEnd) (readVint(raf) ?: 0L) else 0L
                        hasNextVolume = (endFlags and 0x0001L) != 0L
                        break
                    }
                }

                val nextPos = headerEnd + dataSize
                if (nextPos <= pos || nextPos > fileLen) break
                pos = nextPos
            }
        }

        val resolvedSeq = headerVolNum ?: fallbackSeqProvider(file)
        val isNewNaming = inferNamingStyleFromFileName(file.name) ?: true

        return RarChainNode(
            file = file,
            isRar5 = true,
            isMultiVolume = isMultiVolume,
            isNewNaming = isNewNaming,
            isHeaderEncrypted = isHeaderEncrypted,
            cryptProfile = cryptProfile,
            headerVolumeNumber = headerVolNum,
            resolvedSeq = resolvedSeq,
            hasNextVolume = hasNextVolume,
            leadingSplitFile = leadingSplit,
            trailingSplitFile = trailingSplit,
            fileSize = fileLen
        )
    }

    private fun parseRar5FileDescriptor(raf: RandomAccessFile, headerEnd: Long): SplitFileDescriptor? {
        val fileFlags = readVint(raf) ?: return null
        val unpackedSize = readVint(raf) ?: return null
        readVint(raf) ?: return null // attributes
        val mtime = if ((fileFlags and 0x0002L) != 0L) {
            if (raf.filePointer + 4L > headerEnd) return null
            readLeU32(raf)
        } else {
            0L
        }
        if ((fileFlags and 0x0004L) != 0L) {
            if (raf.filePointer + 4L > headerEnd) return null
            raf.skipBytes(4) // data CRC32 (differs per volume chunk on split files)
        }
        val compInfo = readVint(raf) ?: return null
        readVint(raf) ?: return null // host OS
        val nameLenLong = readVint(raf) ?: return null
        if (nameLenLong <= 0L || nameLenLong > 8192L) return null
        val nameLen = nameLenLong.toInt()
        if (raf.filePointer + nameLen > headerEnd) return null

        val nameBytes = ByteArray(nameLen)
        raf.readFully(nameBytes)
        val nameKey = String(nameBytes, Charsets.UTF_8)
        val methodBits = ((compInfo shr 7) and 0x07L).toInt()
        val isDir = (fileFlags and 0x0001L) != 0L

        return SplitFileDescriptor(
            rawNameKey = nameKey,
            unpackedSize = unpackedSize,
            mtime = mtime,
            compressionMethod = methodBits,
            isDirectory = isDir
        )
    }

    private fun parseRar4Node(
        file: File,
        fileLen: Long,
        sigOffset: Long,
        fallbackSeqProvider: (File) -> Int
    ): RarChainNode? {
        var isMultiVolume = false
        var isNewNaming: Boolean? = null
        var isHeaderEncrypted = false
        var headerVolNum: Int? = null
        var hasNextVolume: Boolean? = null
        var leadingSplit: SplitFileDescriptor? = null
        var trailingSplit: SplitFileDescriptor? = null

        RandomAccessFile(file, "r").use { raf ->
            var pos = sigOffset + 7L
            var blocksScanned = 0
            val blockHead = ByteArray(7)

            while (pos + 7L <= fileLen && blocksScanned < MAX_BLOCKS_TO_SCAN) {
                blocksScanned++
                raf.seek(pos)
                raf.readFully(blockHead)

                val headType = blockHead[2].toInt() and 0xFF
                val headFlags = (blockHead[3].toInt() and 0xFF) or ((blockHead[4].toInt() and 0xFF) shl 8)
                val headSize = (blockHead[5].toInt() and 0xFF) or ((blockHead[6].toInt() and 0xFF) shl 8)
                if (headSize < 7 || pos + headSize > fileLen) break

                var addSize = 0L
                val hasAddSize = (headFlags and 0x8000) != 0 || headType == 0x74
                if (hasAddSize && headSize >= 11) {
                    addSize = readLeU32(raf)
                }

                when (headType) {
                    0x73 -> { // HEAD_ARC
                        isMultiVolume = (headFlags and 0x0001) != 0
                        isNewNaming = (headFlags and 0x0010) != 0
                        isHeaderEncrypted = (headFlags and 0x0080) != 0
                        if ((headFlags and 0x0100) != 0) { // MHD_FIRSTVOLUME
                            headerVolNum = 1
                        }
                        if (isHeaderEncrypted) {
                            break
                        }
                    }

                    0x74 -> { // HEAD_FILE
                        val isLarge = (headFlags and 0x0100) != 0
                        if (isLarge && headSize >= 40) {
                            raf.seek(pos + 32L)
                            val highPack = readLeU32(raf)
                            addSize = addSize or (highPack shl 32)
                        }

                        val splitBefore = (headFlags and 0x0001) != 0
                        val splitAfter = (headFlags and 0x0002) != 0
                        if ((splitBefore || splitAfter) && headSize >= 32) {
                            val desc = parseRar4FileDescriptor(raf, pos, headFlags, headSize, isLarge)
                            if (desc != null) {
                                if (splitBefore && leadingSplit == null) {
                                    leadingSplit = desc
                                }
                                if (splitAfter) {
                                    trailingSplit = desc
                                }
                            }
                        }
                    }

                    0x7B -> { // HEAD_ENDARC
                        hasNextVolume = (headFlags and 0x0001) != 0
                        if ((headFlags and 0x0008) != 0) { // EARC_VOLNUMBER
                            var cursor = pos + 7L
                            if ((headFlags and 0x0002) != 0) cursor += 4L // EARC_DATACRC
                            if (cursor + 2L <= pos + headSize) {
                                raf.seek(cursor)
                                val vol0 = raf.readUnsignedByte() or (raf.readUnsignedByte() shl 8)
                                headerVolNum = vol0 + 1
                            }
                        }
                        break
                    }
                }

                val nextPos = pos + headSize + addSize
                if (nextPos <= pos || nextPos > fileLen) break
                pos = nextPos
            }
        }

        val resolvedSeq = headerVolNum ?: fallbackSeqProvider(file)
        val effectiveNewNaming = isNewNaming ?: inferNamingStyleFromFileName(file.name)

        return RarChainNode(
            file = file,
            isRar5 = false,
            isMultiVolume = isMultiVolume,
            isNewNaming = effectiveNewNaming,
            isHeaderEncrypted = isHeaderEncrypted,
            cryptProfile = if (isHeaderEncrypted) "rar4:hp" else null,
            headerVolumeNumber = headerVolNum,
            resolvedSeq = resolvedSeq,
            hasNextVolume = hasNextVolume,
            leadingSplitFile = leadingSplit,
            trailingSplitFile = trailingSplit,
            fileSize = fileLen
        )
    }

    private fun parseRar4FileDescriptor(
        raf: RandomAccessFile,
        blockStart: Long,
        headFlags: Int,
        headSize: Int,
        isLarge: Boolean
    ): SplitFileDescriptor? {
        raf.seek(blockStart + 11L)
        val unpLow = readLeU32(raf)
        raf.seek(blockStart + 20L)
        val mtime = readLeU32(raf)
        raf.seek(blockStart + 25L)
        val method = raf.readUnsignedByte()
        val nameLen = raf.readUnsignedByte() or (raf.readUnsignedByte() shl 8)
        if (nameLen <= 0 || nameLen > 8192) return null

        val unpackedSize = if (isLarge && headSize >= 40) {
            raf.seek(blockStart + 36L)
            val highUnp = readLeU32(raf)
            unpLow or (highUnp shl 32)
        } else {
            unpLow
        }

        val nameOffset = if (isLarge) 40 else 32
        val available = headSize - nameOffset
        if (available <= 0) return null
        val bytesToRead = minOf(nameLen, available)
        raf.seek(blockStart + nameOffset)
        val nameBytes = ByteArray(bytesToRead)
        raf.readFully(nameBytes)

        // ISO-8859-1 preserves exact raw bytes (works identically for ASCII, GBK, and RAR4 Unicode headers)
        val nameKey = String(nameBytes, Charsets.ISO_8859_1)
        val isDir = (headFlags and 0x00E0) == 0x00E0

        return SplitFileDescriptor(
            rawNameKey = nameKey,
            unpackedSize = unpackedSize,
            mtime = mtime,
            compressionMethod = method,
            isDirectory = isDir
        )
    }

    private fun isExplicitRarSplitFileName(fileName: String): Boolean {
        val norm = SplitArchiveNameUtils.normalizeArchiveFileName(fileName)
        val lower = norm.lowercase(Locale.ROOT)
        val ext = SplitArchiveNameUtils.getNormalizedExtension(norm)
        if (ext.matches(Regex("^r\\d{2,4}$"))) return true
        return Regex("(?:^|[^a-zA-Z0-9])part[._-]?\\d+").containsMatchIn(lower)
    }

    private fun inferNamingStyleFromFileName(fileName: String): Boolean? {
        val norm = SplitArchiveNameUtils.normalizeArchiveFileName(fileName)
        val lower = norm.lowercase(Locale.ROOT)
        val ext = SplitArchiveNameUtils.getNormalizedExtension(norm)
        if (Regex("(?:^|[^a-zA-Z0-9])part[._-]?\\d+").containsMatchIn(lower)) return true
        if (ext.matches(Regex("^r\\d{2,4}$"))) return false
        return null
    }

    private fun resolveFilenameRarSeq(file: File): Int {
        val norm = SplitArchiveNameUtils.normalizeArchiveFileName(file.name)
        val lower = norm.lowercase(Locale.ROOT)
        val ext = SplitArchiveNameUtils.getNormalizedExtension(norm)
        val partMatch = Regex("(?:^|[^a-zA-Z0-9])part[._-]?(\\d+)", RegexOption.IGNORE_CASE).find(lower)
        if (partMatch != null) {
            return partMatch.groupValues[1].toIntOrNull() ?: Int.MAX_VALUE
        }
        if (ext == "rar" || ext == "rar5") return 1
        if (ext.matches(Regex("^r\\d+$"))) {
            val num = ext.substring(1).toIntOrNull() ?: return Int.MAX_VALUE
            return num + 2
        }
        return Int.MAX_VALUE
    }

    private fun getRarPrefixGroupKey(file: File): String {
        val norm = SplitArchiveNameUtils.normalizeArchiveFileName(file.name)
        val ext = SplitArchiveNameUtils.getNormalizedExtension(norm)
        val partMatch = Regex("^(.*?)(?:\\.part|[-_]part)(\\d+).*$", RegexOption.IGNORE_CASE).find(norm)
        if (partMatch != null) {
            return partMatch.groupValues[1].lowercase(Locale.ROOT)
        }
        if (ext == "rar" || ext == "rar5" || ext.matches(Regex("^r\\d+$"))) {
            return SplitArchiveNameUtils.getNormalizedNameWithoutExtension(norm).lowercase(Locale.ROOT)
        }
        return norm.lowercase(Locale.ROOT)
    }

    private fun matchesBytesAt(buf: ByteArray, offset: Int, sig: ByteArray): Boolean {
        if (offset + sig.size > buf.size) return false
        for (i in sig.indices) {
            if (buf[offset + i] != sig[i]) return false
        }
        return true
    }

    private fun readVint(raf: RandomAccessFile): Long? {
        var result = 0L
        var shift = 0
        for (i in 0 until 10) {
            val b = raf.read()
            if (b == -1) return null
            result = result or ((b.toLong() and 0x7FL) shl shift)
            if ((b and 0x80) == 0) return result
            shift += 7
        }
        return result
    }

    private fun readLeU32(raf: RandomAccessFile): Long {
        val b0 = raf.read()
        val b1 = raf.read()
        val b2 = raf.read()
        val b3 = raf.read()
        if (b0 < 0 || b1 < 0 || b2 < 0 || b3 < 0) return 0L
        return (b0.toLong() and 0xFFL) or
            ((b1.toLong() and 0xFFL) shl 8) or
            ((b2.toLong() and 0xFFL) shl 16) or
            ((b3.toLong() and 0xFFL) shl 24)
    }
}
