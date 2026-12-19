package com.angitq.toolbox.core.archive

import com.angitq.toolbox.core.archive.SplitArchiveBinaryCorrector.BinaryCorrectionResult
import com.angitq.toolbox.core.archive.SplitArchiveBinaryCorrector.ResolvedBinarySplitGroup
import com.angitq.toolbox.core.archive.SplitArchiveBinaryInspector.BinaryArchiveFormat
import com.angitq.toolbox.core.archive.SplitArchiveBinaryInspector.BinarySplitInspection
import com.angitq.toolbox.core.archive.SplitArchiveBinaryInspector.BinarySplitVerdict
import com.angitq.toolbox.core.archive.SplitArchiveBinaryInspector.SplitStorageMode
import java.io.File
import java.util.Locale

/**
 * Directory-level multi-volume topology reconstructor for 7Z, ZIP/ZIP64, and RAR4/RAR5 archives.
 *
 * Reconstructs complete split sets (Volume 1 + Middle Volumes + Tail Volume) even when individual
 * volumes have had their split extensions stripped (`123.7z.001` -> `123.7z`), disguised as other
 * formats (`123.mp4`, `123_2.dat`, `123(3).bin`), or completely renamed (`random_tail.bin`):
 *
 * 1. **Native RAR5 / RAR4**: Uses binary `MHFL_VOLNUMBER` / `EARC_VOLNUMBER` / `MHD_FIRSTVOLUME`
 *    plus `RarCrossPrefixChainMatcher.inspectRarChainNode()` (`SPLIT_AFTER <-> SPLIT_BEFORE`) to
 *    reconstruct volume chains and align all volumes to Volume 1's clean stem.
 * 2. **7Z Multi-Volume**: Anchors on Volume 1's StartHeader (`expectedTotalSize`, `NextHeaderSize`,
 *    `NextHeaderCRC`), mathematically locks the Tail Volume via `verifyTail7zNextHeaderCrc`, and
 *    reconstructs Middle Volumes via exact `partSize` + flexible sequence clues or unique slot
 *    elimination (never guessing ambiguous equal-size middle slices).
 * 3. **PKWare Multi-Disk ZIP & Byte-Sliced ZIP**: Pairs Volume 1 with Tail EOCD/ZIP64-EOCD via
 *    Central Directory Local File Header anchors (`parseZipCentralDirectoryAnchors` +
 *    `verifyZipLocalHeaderAnchorAt`), mathematically locking middle volumes even with scrambled
 *    filenames, with safe size + sequence-clue fallback.
 * 4. **Byte-Sliced RAR4 / RAR5**: Anchors on truncated non-volume RAR Vol 1 and restores
 *    same-stem continuation slices to `.rar.001`, `.rar.002`, ...
 * 5. **False Splits (伪分卷)**: Any file proved `STANDALONE_COMPLETE` carrying a split-like
 *    filename is immediately isolated and restored to `<stem>.7z` / `<stem>.zip` / `<stem>.rar`.
 */
internal object SplitArchiveTopologyReconstructor {

    private val ARCHIVE_MAGIC_EXTS = setOf(
        "7z", "zip", "rar"
    )

    private val NON_ARCHIVE_TRAILING_MAGIC = setOf(
        "jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "avif", "tif", "tiff",
        "mp4", "mkv", "avi", "mov", "webm", "flv", "mp3", "flac", "wav", "ogg", "m4a",
        "pdf", "elf", "dex", "sqlite"
    )

    private val EXPLICIT_PART_TOKEN_REGEX = Regex(
        """(?i)(?:^|[._\-\s()\[\]])(?:part|vol|volume|disk|disc|cd|p|v)[._\-\s]?0*(\d{1,5})(?:$|[._\-\s()\[\]])"""
    )
    private val CHINESE_VOL_TOKEN_REGEX = Regex("""第\s*0*(\d{1,5})\s*[卷部分集]""")
    private val TRAILING_SEP_NUMBER_REGEX = Regex("""[._\-\s]0*(\d{1,5})$""")
    private val TRAILING_PARENS_NUMBER_REGEX = Regex("""[({\[]\s*0*(\d{1,5})\s*[)}\]]$""")

    data class DirectoryTopologyResult(
        val corrections: Map<String, BinaryCorrectionResult>,
        val groupByPath: Map<String, ResolvedBinarySplitGroup>
    )

    private data class DirContext(
        val files: List<File>,
        val readableProvider: (File) -> File,
        val magicExtResolver: (File) -> String?
    ) {
        private val readableCache = HashMap<String, File>()
        private val inspectionCache = HashMap<String, BinarySplitInspection>()
        private val rarNodeCache = HashMap<String, RarCrossPrefixChainMatcher.RarChainNode?>()
        private val magicCache = HashMap<String, String?>()

        val claimed = HashSet<String>()
        val results = LinkedHashMap<String, BinaryCorrectionResult>()
        val groupByPath = LinkedHashMap<String, ResolvedBinarySplitGroup>()

        fun readable(file: File): File = readableCache.getOrPut(file.absolutePath) {
            try {
                readableProvider(file)
            } catch (_: Throwable) {
                file
            }
        }

        fun lengthOf(file: File): Long = readable(file).length()

        fun inspect(file: File): BinarySplitInspection = inspectionCache.getOrPut(file.absolutePath) {
            SplitArchiveBinaryInspector.inspectSingleFile(readable(file))
        }

        fun rarNode(file: File): RarCrossPrefixChainMatcher.RarChainNode? = rarNodeCache.getOrPut(file.absolutePath) {
            RarCrossPrefixChainMatcher.inspectRarChainNode(readable(file)) { f ->
                extractFlexibleSequenceClue(f.name, null) ?: Int.MAX_VALUE
            }
        }

        fun isGenuineNonArchive(file: File): Boolean {
            val magic = magicCache.getOrPut(file.absolutePath) {
                try {
                    magicExtResolver(readable(file))?.lowercase(Locale.ROOT)
                } catch (_: Throwable) {
                    null
                }
            }
            if (magic == null) return false
            if (magic in ARCHIVE_MAGIC_EXTS) return false
            // Any recognized media/document/executable magic proves it is NOT a raw archive slice
            return magic in NON_ARCHIVE_TRAILING_MAGIC || magic.isNotEmpty()
        }

        fun isEligibleContinuationCandidate(file: File): Boolean {
            if (file.absolutePath in claimed) return false
            if (SplitArchiveBinaryCorrector.isProtectedZipSubContainer(file.name)) return false
            val insp = inspect(file)
            if (insp.verdict == BinarySplitVerdict.STANDALONE_COMPLETE) return false
            if (insp.format != BinaryArchiveFormat.UNKNOWN) return false
            if (isGenuineNonArchive(file)) return false
            return true
        }

        fun isEligibleZipMiddleCandidate(file: File): Boolean {
            if (file.absolutePath in claimed) return false
            if (SplitArchiveBinaryCorrector.isProtectedZipSubContainer(file.name)) return false
            val insp = inspect(file)
            if (insp.verdict == BinarySplitVerdict.STANDALONE_COMPLETE) return false
            if (insp.format == BinaryArchiveFormat.UNKNOWN) {
                return !isGenuineNonArchive(file)
            }
            // A middle ZIP disk/slice can start right on a Local File Header (PK\x03\x04)
            return insp.format == BinaryArchiveFormat.ZIP &&
                insp.verdict == BinarySplitVerdict.TRUE_MULTI_VOLUME &&
                !insp.zipHasSpanningSignature &&
                !insp.zipHasValidEocd
        }

        fun claimResult(file: File, result: BinaryCorrectionResult) {
            claimed.add(file.absolutePath)
            results[file.absolutePath] = result
        }

        fun registerGroup(group: ResolvedBinarySplitGroup, extraFiles: List<File> = emptyList()) {
            for (member in group.orderedParts) {
                groupByPath[member.absolutePath] = group
            }
            for (extra in extraFiles) {
                groupByPath.putIfAbsent(extra.absolutePath, group)
            }
        }
    }

    /**
     * Reconstructs all binary split-volume topologies inside a single directory [directoryFiles]
     * and returns authoritative correction results for every matched volume and false split.
     */
    fun reconstructDirectory(
        directoryFiles: List<File>,
        readableFileProvider: (File) -> File,
        magicExtResolver: (File) -> String?
    ): Map<String, BinaryCorrectionResult> =
        reconstructDirectoryTopology(directoryFiles, readableFileProvider, magicExtResolver).corrections

    /**
     * Reconstructs all binary split-volume topologies inside a single directory [directoryFiles],
     * returning BOTH authoritative rename suggestions AND structured [ResolvedBinarySplitGroup]
     * topologies indexed by absolute file path for direct zero-rename split discovery and extraction.
     */
    fun reconstructDirectoryTopology(
        directoryFiles: List<File>,
        readableFileProvider: (File) -> File,
        magicExtResolver: (File) -> String?
    ): DirectoryTopologyResult {
        val eligibleFiles = directoryFiles
            .filter { it.isFile && it.name.isNotEmpty() && !SplitArchiveBinaryCorrector.isProtectedZipSubContainer(it.name) }
            .distinctBy { it.absolutePath }
        if (eligibleFiles.isEmpty()) return DirectoryTopologyResult(emptyMap(), emptyMap())

        val ctx = DirContext(eligibleFiles, readableFileProvider, magicExtResolver)

        // Pre-Pass: Isolate all binary-proved STANDALONE_COMPLETE files (including false splits)
        resolveStandaloneAndFalseSplits(ctx)

        // Pass 1: Native RAR5 & RAR4 multi-volume chains (strongest per-volume header signals)
        reconstructNativeRarChains(ctx)

        // Pass 2: 7Z multi-volume sets (StartHeader totalSize + NextHeaderCRC tail lock)
        reconstruct7zSets(ctx)

        // Pass 3A: PKWare multi-disk ZIP sets (PK\x07\x08 + multi-disk EOCD + CD LFH anchors)
        reconstructPkwareZipSets(ctx)

        // Pass 3B: Byte-sliced ZIP sets (truncated Vol 1 + tail EOCD + CD global-offset anchors)
        reconstructByteSlicedZipSets(ctx)

        // Pass 4: Byte-sliced RAR4/RAR5 sets (truncated non-volume RAR Vol 1 + slices)
        reconstructByteSlicedRarSets(ctx)

        return DirectoryTopologyResult(
            corrections = ctx.results,
            groupByPath = ctx.groupByPath
        )
    }

    // =========================================================================
    // Pre-Pass: Standalone Complete Archives & False Splits (伪分卷)
    // =========================================================================

    private fun resolveStandaloneAndFalseSplits(ctx: DirContext) {
        for (file in ctx.files) {
            val insp = ctx.inspect(file)
            if (insp.verdict != BinarySplitVerdict.STANDALONE_COMPLETE) continue

            // Always claim standalone archives so they are never mis-assigned as another set's slice
            ctx.claimed.add(file.absolutePath)

            val fileName = file.name
            val looksSplitByName = SplitArchiveNameUtils.isSplitArchiveFileName(fileName) ||
                SplitArchiveNameUtils.parseBareNumericDisguisedName(fileName) != null
            if (!looksSplitByName) {
                // Non-split standalone archive (e.g. valid.zip or archive.7z!@#.mp4):
                // leave for AdvancedFileTools normal extension fixer.
                continue
            }

            val disguisedOfficeExt = if (insp.format == BinaryArchiveFormat.ZIP) {
                try { FileDetector.detectRealOfficeDocumentExtension(ctx.readable(file)) } catch (_: Throwable) { null }
            } else {
                null
            }
            val targetExt = disguisedOfficeExt ?: insp.format.canonicalStandaloneExt() ?: continue
            val stem = SplitArchiveBinaryCorrector.extractCleanArchiveStem(fileName, stripArbitraryExt = true)
            if (stem.isEmpty()) continue
            val candidate = "$stem.$targetExt"
            ctx.results[file.absolutePath] = BinaryCorrectionResult(
                correctedName = candidate.takeIf { it != fileName },
                handledAuthoritatively = true,
                summary = insp.correctionSummary
                    ?: "二进制校验确认为完整独立 ${insp.format.displayLabel()} 归档（伪分卷），修正为 $candidate"
            )
        }
    }

    // =========================================================================
    // Pass 1: Native RAR5 & RAR4 Multi-Volume Reconstruction
    // =========================================================================

    private fun reconstructNativeRarChains(ctx: DirContext) {
        val nativeRarFiles = ctx.files.filter { f ->
            if (f.absolutePath in ctx.claimed) return@filter false
            val insp = ctx.inspect(f)
            (insp.format == BinaryArchiveFormat.RAR4 || insp.format == BinaryArchiveFormat.RAR5) &&
                insp.verdict == BinarySplitVerdict.TRUE_MULTI_VOLUME &&
                insp.isNativeRarVolumeFlag
        }
        if (nativeRarFiles.isEmpty()) return

        // Identify Volume 1 anchors first
        val vol1Anchors = nativeRarFiles.filter { f ->
            val insp = ctx.inspect(f)
            val node = ctx.rarNode(f)
            insp.rarVolumeNumber1Based == 1 ||
                node?.headerVolumeNumber == 1 ||
                (insp.format == BinaryArchiveFormat.RAR4 &&
                    insp.rarVolumeNumber1Based == null &&
                    node?.leadingSplitFile == null &&
                    (extractFlexibleSequenceClue(f.name, null) == 1 ||
                        ArchiveEngine.getSplitSequenceNumber(f) == 1 ||
                        f.name.lowercase(Locale.ROOT).endsWith(".rar")))
        }.sortedBy { it.name }

        for (vol1 in vol1Anchors) {
            if (vol1.absolutePath in ctx.claimed) continue
            val vol1Insp = ctx.inspect(vol1)
            val vol1Node = ctx.rarNode(vol1)
            val vol1Stem = SplitArchiveBinaryCorrector.extractCleanArchiveStem(vol1.name, stripArbitraryExt = true)
            if (vol1Stem.isEmpty()) continue
            val vol1Size = ctx.lengthOf(vol1)

            val chain = LinkedHashMap<Int, File>()
            chain[1] = vol1
            ctx.claimed.add(vol1.absolutePath)

            var curSeq = 1
            var curNode = vol1Node
            var curInsp = vol1Insp

            while (curInsp.rarHasNextVolume != false && curNode?.hasNextVolume != false && curSeq < 5000) {
                val nextSeq = curSeq + 1
                val pool = nativeRarFiles.filter { cand ->
                    if (cand.absolutePath in ctx.claimed) return@filter false
                    val cInsp = ctx.inspect(cand)
                    if (cInsp.format != vol1Insp.format) return@filter false
                    if (cInsp.isHeaderEncrypted != vol1Insp.isHeaderEncrypted) return@filter false
                    if (vol1Insp.rarNewNaming != null && cInsp.rarNewNaming != null &&
                        vol1Insp.rarNewNaming != cInsp.rarNewNaming
                    ) {
                        return@filter false
                    }
                    true
                }
                if (pool.isEmpty()) break

                val nextFile = pickNextNativeRarVolume(
                    ctx = ctx,
                    pool = pool,
                    curNode = curNode,
                    vol1Stem = vol1Stem,
                    vol1Size = vol1Size,
                    nextSeq = nextSeq
                ) ?: break

                chain[nextSeq] = nextFile
                ctx.claimed.add(nextFile.absolutePath)
                curSeq = nextSeq
                curNode = ctx.rarNode(nextFile)
                curInsp = ctx.inspect(nextFile)
            }

            // Also attach any remaining same-stem RAR volumes that carry an explicit binary volume number
            // (handles cases where a middle volume is missing on disk, e.g. vol1 + vol3 present)
            for (cand in nativeRarFiles) {
                if (cand.absolutePath in ctx.claimed) continue
                val cInsp = ctx.inspect(cand)
                if (cInsp.format != vol1Insp.format) continue
                val cVol = cInsp.rarVolumeNumber1Based ?: continue
                if (cVol <= 1 || cVol in chain) continue
                val cStem = SplitArchiveBinaryCorrector.extractCleanArchiveStem(cand.name, stripArbitraryExt = true)
                if (cStem.equals(vol1Stem, ignoreCase = true)) {
                    chain[cVol] = cand
                    ctx.claimed.add(cand.absolutePath)
                }
            }

            emitNativeRarChainResults(ctx, chain, vol1Stem, vol1Insp)
        }

        // Orphan native RAR volumes (Vol 1 not present in directory, e.g. standalone renamed vol 3 `abc.mp4`)
        for (orphan in nativeRarFiles) {
            if (orphan.absolutePath in ctx.claimed) continue
            val insp = ctx.inspect(orphan)
            val stem = SplitArchiveBinaryCorrector.extractCleanArchiveStem(orphan.name, stripArbitraryExt = true)
            if (stem.isEmpty()) continue
            val volNum = insp.rarVolumeNumber1Based
                ?: extractFlexibleSequenceClue(orphan.name, stem)
                ?: ArchiveEngine.getSplitSequenceNumber(orphan).takeIf { it in 1 until Int.MAX_VALUE }
                ?: continue

            val singleChain = linkedMapOf(volNum to orphan)
            emitNativeRarChainResults(ctx, singleChain, stem, insp)
        }
    }

    private fun pickNextNativeRarVolume(
        ctx: DirContext,
        pool: List<File>,
        curNode: RarCrossPrefixChainMatcher.RarChainNode?,
        vol1Stem: String,
        vol1Size: Long,
        nextSeq: Int
    ): File? {
        // Priority 1: Exact binary SPLIT_AFTER <-> SPLIT_BEFORE file continuation match
        val trailing = curNode?.trailingSplitFile
        if (trailing != null) {
            val contMatches = pool.filter { cand ->
                val cNode = ctx.rarNode(cand) ?: return@filter false
                val leading = cNode.leadingSplitFile ?: return@filter false
                val cVol = ctx.inspect(cand).rarVolumeNumber1Based ?: cNode.headerVolumeNumber
                (cVol == null || cVol == nextSeq) && trailing.matchesContinuation(leading)
            }
            if (contMatches.size == 1) return contMatches.first()
            if (contMatches.size > 1) {
                // When a single large file spans 3+ RAR4 volumes without EARC_VOLNUMBER, both middle
                // volumes (hasNextVolume != false) and the final volume (hasNextVolume == false) share
                // the same leadingSplitFile. A final volume cannot be chosen while continuing volumes exist.
                val continuing = contMatches.filter { cand ->
                    ctx.inspect(cand).rarHasNextVolume != false && ctx.rarNode(cand)?.hasNextVolume != false
                }
                if (continuing.size == 1) return continuing.first()
                val preferredPool = if (continuing.isNotEmpty()) continuing else contMatches
                val sameStem = preferredPool.filter {
                    SplitArchiveBinaryCorrector.extractCleanArchiveStem(it.name, true).equals(vol1Stem, ignoreCase = true)
                }
                if (sameStem.size == 1) return sameStem.first()
            }
        }

        // Priority 2: Exact binary volume number (MHFL_VOLNUMBER / EARC_VOLNUMBER) + same clean stem
        val exactVolMatches = pool.filter { cand ->
            val cVol = ctx.inspect(cand).rarVolumeNumber1Based ?: ctx.rarNode(cand)?.headerVolumeNumber
            cVol == nextSeq
        }
        if (exactVolMatches.isNotEmpty()) {
            val sameStem = exactVolMatches.filter {
                SplitArchiveBinaryCorrector.extractCleanArchiveStem(it.name, true).equals(vol1Stem, ignoreCase = true)
            }
            if (sameStem.size == 1) return sameStem.first()
            // Priority 3: Unique cross-prefix candidate with exact binary volume number & consistent size
            if (exactVolMatches.size == 1) {
                val only = exactVolMatches.first()
                val onlySize = ctx.lengthOf(only)
                val isTail = ctx.inspect(only).rarHasNextVolume == false
                val sizeOk = onlySize == vol1Size ||
                    (isTail && onlySize <= vol1Size) ||
                    kotlin.math.abs(onlySize - vol1Size) <= 64L * 1024L
                if (sizeOk) return only
            }
        }

        // Priority 4: Same clean stem + flexible sequence clue (RAR4 without EARC_VOLNUMBER)
        val sameStemClue = pool.filter { cand ->
            val cStem = SplitArchiveBinaryCorrector.extractCleanArchiveStem(cand.name, true)
            if (!cStem.equals(vol1Stem, ignoreCase = true)) return@filter false
            val clue = extractFlexibleSequenceClue(cand.name, vol1Stem)
                ?: ArchiveEngine.getSplitSequenceNumber(cand).takeIf { it in 1 until Int.MAX_VALUE }
            clue == nextSeq
        }
        if (sameStemClue.size == 1) return sameStemClue.first()

        // Priority 5: Unique tail volume fallback (RAR4 with hasNextVolume == false)
        // Never bind a tail whose explicit filename sequence clue contradicts `nextSeq` (e.g. `part3.rar` when `part2` is missing!)
        val tailCandidates = pool.filter { cand ->
            val cInsp = ctx.inspect(cand)
            val cVol = cInsp.rarVolumeNumber1Based
            if (cInsp.rarHasNextVolume != false) return@filter false
            if (cVol != null && cVol != nextSeq) return@filter false
            val clue = extractFlexibleSequenceClue(cand.name, vol1Stem)
                ?: ArchiveEngine.getSplitSequenceNumber(cand).takeIf { it in 1 until Int.MAX_VALUE }
            clue == null || clue == nextSeq
        }
        if (tailCandidates.size == 1) {
            val onlyTail = tailCandidates.first()
            val sameStem = SplitArchiveBinaryCorrector.extractCleanArchiveStem(onlyTail.name, true)
                .equals(vol1Stem, ignoreCase = true)
            if (sameStem || (pool.size == 1 && ctx.lengthOf(onlyTail) <= vol1Size)) {
                return onlyTail
            }
        }

        return null
    }

    private fun emitNativeRarChainResults(
        ctx: DirContext,
        chain: Map<Int, File>,
        vol1Stem: String,
        vol1Insp: BinarySplitInspection
    ) {
        val isOldRar4 = vol1Insp.format == BinaryArchiveFormat.RAR4 && vol1Insp.rarNewNaming == false
        val sortedEntries = chain.entries.sortedBy { it.key }
        val maxVol = sortedEntries.lastOrNull()?.key ?: 1
        val lastFile = sortedEntries.lastOrNull()?.value
        val lastHasNext = lastFile != null && (
            ctx.inspect(lastFile).rarHasNextVolume == true ||
                ctx.rarNode(lastFile)?.hasNextVolume == true
            )
        val expectedTotal = if (lastHasNext) maxVol + 1 else maxVol
        val missingVols = (1..expectedTotal).filter { it !in chain }
        val orderedParts = sortedEntries.map { it.value }
        val seqByPath = sortedEntries.associate { it.value.absolutePath to it.key }
        ctx.registerGroup(
            ResolvedBinarySplitGroup(
                format = vol1Insp.format,
                storageMode = SplitStorageMode.NATIVE_RAR_MULTI_VOLUME,
                baseStem = vol1Stem,
                orderedParts = orderedParts,
                seqByPath = seqByPath,
                expectedTotalParts = expectedTotal,
                missingVolumeNumbers = missingVols,
                hasAmbiguousMiddleOrder = false,
                isOldRar4Naming = isOldRar4,
                summary = if (missingVols.isEmpty()) {
                    "已通过二进制头自动匹配原生 ${vol1Insp.format.displayLabel()} 分卷（共 ${orderedParts.size} 卷）"
                } else {
                    "已识别为原生 ${vol1Insp.format.displayLabel()} 分卷（已匹配 ${orderedParts.size} 卷，缺少第 ${missingVols.joinToString("/")} 卷）"
                }
            )
        )

        if (isOldRar4) {
            for ((volNum, member) in chain) {
                val target = if (volNum == 1) {
                    "$vol1Stem.rar"
                } else {
                    val rIdx = (volNum - 2).coerceAtLeast(0)
                    val rPad = if (rIdx >= 100) rIdx.toString() else rIdx.toString().padStart(2, '0')
                    "$vol1Stem.r$rPad"
                }
                val alreadyOk = member.name.equals(target, ignoreCase = true)
                ctx.claimResult(
                    member,
                    BinaryCorrectionResult(
                        correctedName = if (alreadyOk) null else target.takeIf { it != member.name },
                        handledAuthoritatively = true,
                        summary = "二进制确认为原生 RAR4 旧式多卷分包（第 $volNum 卷），修正为 $target"
                    )
                )
            }
            return
        }

        val existingPartWidth = chain.entries.mapNotNull { (volNum, member) ->
            val digits = Regex("""(?i)[._-]part(\d+)\.rar5?$""").find(member.name)?.groupValues?.get(1)
            if (digits != null && digits.toIntOrNull() == volNum) digits.length else null
        }.maxOrNull() ?: 1
        val partWidth = if (maxVol >= 10) maxOf(existingPartWidth, maxVol.toString().length) else existingPartWidth.coerceAtMost(1)

        for ((volNum, member) in chain) {
            if (SplitArchiveBinaryCorrector.matchesCanonicalPartRar(member.name, vol1Stem, volNum)) {
                ctx.claimResult(member, BinaryCorrectionResult(null, true))
            } else {
                val numStr = if (partWidth > 1) volNum.toString().padStart(partWidth, '0') else volNum.toString()
                val candidate = "$vol1Stem.part$numStr.rar"
                ctx.claimResult(
                    member,
                    BinaryCorrectionResult(
                        correctedName = candidate.takeIf { it != member.name },
                        handledAuthoritatively = true,
                        summary = "二进制确认为原生 ${vol1Insp.format.displayLabel()} 多卷分包（第 $volNum 卷），修正为 $candidate"
                    )
                )
            }
        }
    }

    // =========================================================================
    // Pass 2: 7Z Multi-Volume Reconstruction (StartHeader + NextHeaderCRC)
    // =========================================================================

    private fun reconstruct7zSets(ctx: DirContext) {
        val vol1Anchors = ctx.files.filter { f ->
            if (f.absolutePath in ctx.claimed) return@filter false
            val insp = ctx.inspect(f)
            insp.format == BinaryArchiveFormat.SEVEN_Z &&
                insp.verdict == BinarySplitVerdict.TRUE_MULTI_VOLUME &&
                insp.expectedTotalSize != null
        }.sortedBy { it.name }

        for (vol1 in vol1Anchors) {
            if (vol1.absolutePath in ctx.claimed) continue
            val insp = ctx.inspect(vol1)
            val vol1Stem = SplitArchiveBinaryCorrector.extractCleanArchiveStem(vol1.name, stripArbitraryExt = true)
            if (vol1Stem.isEmpty()) continue

            val partSize = ctx.lengthOf(vol1)
            val expectedTotalSize = insp.expectedTotalSize ?: continue
            if (partSize <= 0L || expectedTotalSize <= partSize) continue

            val totalPartsLong = (expectedTotalSize + partSize - 1L) / partSize
            if (totalPartsLong !in 2L..99_999L) {
                ctx.registerGroup(
                    ResolvedBinarySplitGroup(
                        format = BinaryArchiveFormat.SEVEN_Z,
                        storageMode = SplitStorageMode.RAW_BYTE_SLICE,
                        baseStem = vol1Stem,
                        orderedParts = listOf(vol1),
                        seqByPath = mapOf(vol1.absolutePath to 1),
                        expectedTotalParts = null,
                        missingVolumeNumbers = listOf(2),
                        hasAmbiguousMiddleOrder = false,
                        summary = "已识别为 7Z 多卷首卷，缺少后续分卷"
                    )
                )
                emitNumericSliceSet(ctx, linkedMapOf(1 to vol1), vol1Stem, "7z", "7Z", 3)
                continue
            }

            val totalParts = totalPartsLong.toInt()
            val expectedLastSize = expectedTotalSize - (totalParts - 1L) * partSize
            val assigned = LinkedHashMap<Int, File>()
            assigned[1] = vol1
            ctx.claimed.add(vol1.absolutePath)

            // Step 2A: Lock Tail Volume via NextHeaderCRC + exact expectedLastSize
            val nextHeaderSize = insp.sevenZNextHeaderSize
            val nextHeaderCrc = insp.sevenZNextHeaderCrc
            val tailPool = ctx.files.filter { cand ->
                ctx.isEligibleContinuationCandidate(cand) && ctx.lengthOf(cand) == expectedLastSize
            }
            var effectiveTotalParts = totalParts
            if (tailPool.isNotEmpty()) {
                val crcVerified = if (nextHeaderSize != null && nextHeaderSize > 0L &&
                    nextHeaderSize <= expectedLastSize && nextHeaderCrc != null
                ) {
                    tailPool.filter { cand ->
                        SplitArchiveBinaryInspector.verifyTail7zNextHeaderCrc(
                            candidateFile = ctx.readable(cand),
                            nextHeaderSize = nextHeaderSize,
                            expectedNextHeaderCrc = nextHeaderCrc
                        )
                    }
                } else {
                    emptyList()
                }

                val lockedTail = when {
                    crcVerified.size == 1 -> crcVerified.first()
                    crcVerified.size > 1 -> pickBestCandidateForSlot(crcVerified, vol1Stem, totalParts)
                    else -> {
                        // NextHeader spanned across part N-1 and N, or size == 0: fallback to same-stem exact-size match,
                        // NEVER picking a candidate whose explicit sequence clue contradicts `totalParts` (e.g. `.7z002` when totalParts=3!)
                        val vol1CleanWidth = extractCleanNumericSuffixForWidth(vol1.name)
                            ?.takeIf { it.toIntOrNull() == 1 }?.length ?: 3
                        val sameStemTail = tailPool.filter { cand ->
                            if (!isStemCompatible(cand.name, vol1Stem)) return@filter false
                            val clue = extractFlexibleSequenceClue(cand.name, vol1Stem)
                            if (clue == null || clue == totalParts) return@filter true
                            val rawTailDigits = extractRawTrailingArchiveDigits(cand.name)
                            rawTailDigits != null &&
                                rawTailDigits.length > vol1CleanWidth &&
                                rawTailDigits.take(vol1CleanWidth).toIntOrNull() == totalParts
                        }
                        when {
                            sameStemTail.size == 1 -> sameStemTail.first()
                            sameStemTail.size > 1 -> pickBestCandidateForSlot(sameStemTail, vol1Stem, totalParts)
                            else -> null
                        }
                    }
                }
                if (lockedTail != null) {
                    assigned[totalParts] = lockedTail
                    ctx.claimed.add(lockedTail.absolutePath)
                }
            }

            // Step 2A-fallback: Handle unequal 2-part 7Z slices (where part2 > part1, e.g. split at midpoint)
            // mathematically verified via part1.len + part2.len == expectedTotalSize + NextHeaderCRC!
            if (totalParts !in assigned && nextHeaderSize != null && nextHeaderSize > 0L && nextHeaderCrc != null) {
                val remainderForTwoPart = expectedTotalSize - partSize
                if (remainderForTwoPart > 0L && remainderForTwoPart != expectedLastSize) {
                    val unequalTwoPartTails = ctx.files.filter { cand ->
                        ctx.isEligibleContinuationCandidate(cand) &&
                            ctx.lengthOf(cand) == remainderForTwoPart &&
                            SplitArchiveBinaryInspector.verifyTail7zNextHeaderCrc(
                                candidateFile = ctx.readable(cand),
                                nextHeaderSize = nextHeaderSize,
                                expectedNextHeaderCrc = nextHeaderCrc
                            )
                    }
                    val lockedTwoPartTail = when {
                        unequalTwoPartTails.size == 1 -> unequalTwoPartTails.first()
                        unequalTwoPartTails.size > 1 -> pickBestCandidateForSlot(unequalTwoPartTails, vol1Stem, 2)
                        else -> null
                    }
                    if (lockedTwoPartTail != null) {
                        assigned[2] = lockedTwoPartTail
                        ctx.claimed.add(lockedTwoPartTail.absolutePath)
                        effectiveTotalParts = 2
                    }
                }
            }

            // Step 2B: Lock Middle Volumes (2 .. effectiveTotalParts - 1)
            if (effectiveTotalParts > 2) {
                assignMiddleSlicesByCluesAndElimination(
                    ctx = ctx,
                    assigned = assigned,
                    openSlotsRange = 2 until effectiveTotalParts,
                    vol1Stem = vol1Stem,
                    partSize = partSize,
                    candidateFilter = { cand ->
                        ctx.isEligibleContinuationCandidate(cand) && ctx.lengthOf(cand) == partSize
                    }
                )
            }

            val remainingOpenMiddle = (2 until effectiveTotalParts).filter { it !in assigned }
            val ambiguousMiddleCands = if (remainingOpenMiddle.isNotEmpty()) {
                ctx.files.filter { cand ->
                    ctx.isEligibleContinuationCandidate(cand) && ctx.lengthOf(cand) == partSize
                }
            } else {
                emptyList()
            }
            val hasAmbiguousMiddle = remainingOpenMiddle.isNotEmpty() && ambiguousMiddleCands.size >= 2
            val sortedAssigned = assigned.entries.sortedBy { it.key }
            val missingVols = (1..effectiveTotalParts).filter { it !in assigned }
            ctx.registerGroup(
                group = ResolvedBinarySplitGroup(
                    format = BinaryArchiveFormat.SEVEN_Z,
                    storageMode = SplitStorageMode.RAW_BYTE_SLICE,
                    baseStem = vol1Stem,
                    orderedParts = sortedAssigned.map { it.value },
                    seqByPath = sortedAssigned.associate { it.value.absolutePath to it.key },
                    expectedTotalParts = effectiveTotalParts,
                    missingVolumeNumbers = missingVols,
                    hasAmbiguousMiddleOrder = hasAmbiguousMiddle,
                    ambiguousCandidateFiles = if (hasAmbiguousMiddle) ambiguousMiddleCands else emptyList(),
                    summary = when {
                        hasAmbiguousMiddle -> "检测到 ${ambiguousMiddleCands.size} 个等大且无序号线索的 7Z 中间分卷，无法自动确定拼接顺序"
                        missingVols.isEmpty() -> "已通过 StartHeader + NextHeaderCRC 自动匹配同目录全部 7Z 分卷（共 ${sortedAssigned.size} 卷）"
                        else -> "已识别为 7Z 分卷（已匹配 ${sortedAssigned.size}/$effectiveTotalParts 卷，缺少第 ${missingVols.joinToString("/")} 卷）"
                    }
                ),
                extraFiles = if (hasAmbiguousMiddle) ambiguousMiddleCands else emptyList()
            )

            val numWidth = computeNumericSliceWidth(assigned, effectiveTotalParts)
            emitNumericSliceSet(ctx, assigned, vol1Stem, "7z", "7Z", numWidth)
        }
    }

    // =========================================================================
    // Pass 3A: PKWare Multi-Disk ZIP Reconstruction (CD LFH Anchor Locking)
    // =========================================================================

    private fun reconstructPkwareZipSets(ctx: DirContext) {
        val pkVol1List = ctx.files.filter { f ->
            if (f.absolutePath in ctx.claimed) return@filter false
            val insp = ctx.inspect(f)
            insp.format == BinaryArchiveFormat.ZIP &&
                insp.verdict == BinarySplitVerdict.TRUE_MULTI_VOLUME &&
                insp.zipHasSpanningSignature &&
                !insp.zipHasValidEocd
        }.sortedBy { it.name }

        val pkTailList = ctx.files.filter { f ->
            if (f.absolutePath in ctx.claimed) return@filter false
            val insp = ctx.inspect(f)
            insp.format == BinaryArchiveFormat.ZIP &&
                insp.verdict == BinarySplitVerdict.TRUE_MULTI_VOLUME &&
                insp.zipHasValidEocd &&
                ((insp.zipDiskNumber ?: 0) > 0 || (insp.zipTotalDisks ?: 0) > 1)
        }.sortedBy { it.name }

        val anchorsCache = HashMap<String, List<SplitArchiveBinaryInspector.ZipCentralDirectoryAnchor>>()
        fun tailAnchors(tail: File): List<SplitArchiveBinaryInspector.ZipCentralDirectoryAnchor> =
            anchorsCache.getOrPut(tail.absolutePath) {
                SplitArchiveBinaryInspector.parseZipCentralDirectoryAnchors(ctx.readable(tail))
            }

        // Pair each Vol 1 with its matching PKWare Tail
        for (vol1 in pkVol1List) {
            if (vol1.absolutePath in ctx.claimed) continue
            val vol1Stem = SplitArchiveBinaryCorrector.extractCleanArchiveStem(vol1.name, stripArbitraryExt = true)
            if (vol1Stem.isEmpty()) continue
            val partSize = ctx.lengthOf(vol1)

            val unclaimedTails = pkTailList.filter { it.absolutePath !in ctx.claimed }
            val matchedTail = findMatchingPkwareTail(ctx, vol1, vol1Stem, unclaimedTails, ::tailAnchors)

            if (matchedTail == null) {
                // Single PKWare Vol 1 without tail in folder -> `<stem>.z01`
                ctx.registerGroup(
                    ResolvedBinarySplitGroup(
                        format = BinaryArchiveFormat.ZIP,
                        storageMode = SplitStorageMode.PKWARE_ZIP_MULTI_DISK,
                        baseStem = vol1Stem,
                        orderedParts = listOf(vol1),
                        seqByPath = mapOf(vol1.absolutePath to 1),
                        expectedTotalParts = 2,
                        missingVolumeNumbers = listOf(2),
                        hasAmbiguousMiddleOrder = false,
                        summary = "已识别为 PKWare 跨盘 ZIP 首卷，缺少末尾索引卷 $vol1Stem.zip"
                    )
                )
                val target = "$vol1Stem.z01"
                val alreadyOk = SplitArchiveBinaryCorrector.matchesCanonicalLetterSplit(vol1.name, vol1Stem, 'z') &&
                    SplitArchiveBinaryCorrector.extractLetterSplitNumber(vol1.name, 'z') == 1
                ctx.claimResult(
                    vol1,
                    BinaryCorrectionResult(
                        correctedName = if (alreadyOk) null else target.takeIf { it != vol1.name },
                        handledAuthoritatively = true,
                        summary = "二进制确认为 PKWare 跨盘 ZIP 首卷，修正为 $target"
                    )
                )
                continue
            }

            val tailInsp = ctx.inspect(matchedTail)
            val totalDisks = maxOf(
                tailInsp.zipTotalDisks ?: 2,
                (tailInsp.zipDiskNumber ?: 1) + 1
            ).coerceIn(2, 999)

            val assignedDisk = LinkedHashMap<Int, File>()
            assignedDisk[0] = vol1
            assignedDisk[totalDisks - 1] = matchedTail
            ctx.claimed.add(vol1.absolutePath)
            ctx.claimed.add(matchedTail.absolutePath)

            // Lock Middle Disks (0-based diskIdx in 1 .. totalDisks - 2)
            if (totalDisks > 2) {
                val anchors = tailAnchors(matchedTail)
                val anchorsByDisk = anchors.groupBy { it.diskNumberStart }

                // Step A: Pure-binary Central Directory LFH anchor lock!
                for (diskIdx in 1 until (totalDisks - 1)) {
                    val diskAnchors = anchorsByDisk[diskIdx].orEmpty().take(3)
                    if (diskAnchors.isEmpty()) continue
                    val matches = ctx.files.filter { cand ->
                        if (!ctx.isEligibleZipMiddleCandidate(cand)) return@filter false
                        diskAnchors.all { anchor ->
                            SplitArchiveBinaryInspector.verifyZipLocalHeaderAnchorAt(
                                candidateFile = ctx.readable(cand),
                                inPartOffset = anchor.localHeaderOffset,
                                expectedFileNameBytes = anchor.fileNameBytes
                            )
                        }
                    }
                    val locked = when {
                        matches.size == 1 -> matches.first()
                        matches.size > 1 -> pickBestCandidateForSlot(matches, vol1Stem, diskIdx + 1)
                        else -> null
                    }
                    if (locked != null) {
                        assignedDisk[diskIdx] = locked
                        ctx.claimed.add(locked.absolutePath)
                    }
                }

                // Step B: Fallback for anchorless middle disks (huge single entry spanning disk)
                val assigned1Based = LinkedHashMap<Int, File>()
                for ((d, f) in assignedDisk) assigned1Based[d + 1] = f
                assignMiddleSlicesByCluesAndElimination(
                    ctx = ctx,
                    assigned = assigned1Based,
                    openSlotsRange = 2 until totalDisks,
                    vol1Stem = vol1Stem,
                    partSize = partSize,
                    candidateFilter = { cand ->
                        ctx.isEligibleZipMiddleCandidate(cand) && (
                            ctx.lengthOf(cand) == partSize ||
                                SplitArchiveNameUtils.isSplitArchiveFileName(cand.name)
                            )
                    }
                )
                for ((seq1, f) in assigned1Based) {
                    if (seq1 in 2 until totalDisks) {
                        assignedDisk[seq1 - 1] = f
                    }
                }
            }

            val assigned1BasedFinal = LinkedHashMap<Int, File>()
            for ((diskIdx, member) in assignedDisk.entries.sortedBy { it.key }) {
                assigned1BasedFinal[diskIdx + 1] = member
            }
            val remainingOpenMiddle = (2 until totalDisks).filter { it !in assigned1BasedFinal }
            val ambiguousMiddleCands = if (remainingOpenMiddle.isNotEmpty()) {
                ctx.files.filter { cand ->
                    ctx.isEligibleZipMiddleCandidate(cand) && ctx.lengthOf(cand) == partSize
                }
            } else {
                emptyList()
            }
            val hasAmbiguousMiddle = remainingOpenMiddle.isNotEmpty() && ambiguousMiddleCands.size >= 2
            val missingVols = (1..totalDisks).filter { it !in assigned1BasedFinal }
            ctx.registerGroup(
                group = ResolvedBinarySplitGroup(
                    format = BinaryArchiveFormat.ZIP,
                    storageMode = SplitStorageMode.PKWARE_ZIP_MULTI_DISK,
                    baseStem = vol1Stem,
                    orderedParts = assigned1BasedFinal.values.toList(),
                    seqByPath = assigned1BasedFinal.entries.associate { it.value.absolutePath to it.key },
                    expectedTotalParts = totalDisks,
                    missingVolumeNumbers = missingVols,
                    hasAmbiguousMiddleOrder = hasAmbiguousMiddle,
                    ambiguousCandidateFiles = if (hasAmbiguousMiddle) ambiguousMiddleCands else emptyList(),
                    summary = when {
                        hasAmbiguousMiddle -> "检测到 ${ambiguousMiddleCands.size} 个等大且无序号线索的 PKWare ZIP 中间分卷，无法自动确定拼接顺序"
                        missingVols.isEmpty() -> "已通过中央目录锚点自动匹配同目录全部 PKWare ZIP 分卷（共 ${assigned1BasedFinal.size} 卷）"
                        else -> "已识别为 PKWare 跨盘 ZIP（已匹配 ${assigned1BasedFinal.size}/$totalDisks 卷，缺少第 ${missingVols.joinToString("/")} 卷）"
                    }
                ),
                extraFiles = if (hasAmbiguousMiddle) ambiguousMiddleCands else emptyList()
            )

            // Emit PKWare ZIP results (.z01 .. .zNN + .zip)
            val nonFinalCount = (totalDisks - 1).coerceAtLeast(1)
            val zWidth = maxOf(2, nonFinalCount.toString().length)
            for ((diskIdx, member) in assignedDisk) {
                if (diskIdx == totalDisks - 1) {
                    val target = "$vol1Stem.zip"
                    val alreadyOk = member.name.equals(target, ignoreCase = true)
                    ctx.claimResult(
                        member,
                        BinaryCorrectionResult(
                            correctedName = if (alreadyOk) null else target.takeIf { it != member.name },
                            handledAuthoritatively = true,
                            summary = "二进制确认为 PKWare 跨盘 ZIP 末尾索引卷，修正为 $target"
                        )
                    )
                } else {
                    val zNum = diskIdx + 1
                    val target = "$vol1Stem.z${zNum.toString().padStart(zWidth, '0')}"
                    val alreadyOk = SplitArchiveBinaryCorrector.matchesCanonicalLetterSplit(member.name, vol1Stem, 'z') &&
                        SplitArchiveBinaryCorrector.extractLetterSplitNumber(member.name, 'z') == zNum
                    ctx.claimResult(
                        member,
                        BinaryCorrectionResult(
                            correctedName = if (alreadyOk) null else target.takeIf { it != member.name },
                            handledAuthoritatively = true,
                            summary = "二进制确认为 PKWare 跨盘 ZIP 第 $zNum 卷，修正为 $target"
                        )
                    )
                }
            }
        }

        // Unpaired PKWare Tail disks (Vol 1 absent in folder -> `<stem>.zip`)
        for (tail in pkTailList) {
            if (tail.absolutePath in ctx.claimed) continue
            val stem = SplitArchiveBinaryCorrector.extractCleanArchiveStem(tail.name, stripArbitraryExt = true)
            if (stem.isEmpty()) continue
            val tailInsp = ctx.inspect(tail)
            val totalDisks = maxOf(
                tailInsp.zipTotalDisks ?: 2,
                (tailInsp.zipDiskNumber ?: 1) + 1
            ).coerceIn(2, 999)
            ctx.registerGroup(
                ResolvedBinarySplitGroup(
                    format = BinaryArchiveFormat.ZIP,
                    storageMode = SplitStorageMode.PKWARE_ZIP_MULTI_DISK,
                    baseStem = stem,
                    orderedParts = listOf(tail),
                    seqByPath = mapOf(tail.absolutePath to totalDisks),
                    expectedTotalParts = totalDisks,
                    missingVolumeNumbers = (1 until totalDisks).toList(),
                    hasAmbiguousMiddleOrder = false,
                    summary = "已识别为 PKWare 跨盘 ZIP 末尾索引卷，缺少前 ${totalDisks - 1} 个分卷"
                )
            )
            val target = "$stem.zip"
            val alreadyOk = tail.name.equals(target, ignoreCase = true)
            ctx.claimResult(
                tail,
                BinaryCorrectionResult(
                    correctedName = if (alreadyOk) null else target.takeIf { it != tail.name },
                    handledAuthoritatively = true,
                    summary = "二进制确认为 PKWare 跨盘 ZIP 末尾索引卷，修正为 $target"
                )
            )
        }
    }

    private fun findMatchingPkwareTail(
        ctx: DirContext,
        vol1: File,
        vol1Stem: String,
        unclaimedTails: List<File>,
        tailAnchors: (File) -> List<SplitArchiveBinaryInspector.ZipCentralDirectoryAnchor>
    ): File? {
        if (unclaimedTails.isEmpty()) return null

        // Priority 1: Pure-binary disk-0 LFH anchor verification
        val anchorVerified = unclaimedTails.filter { tail ->
            val disk0Anchors = tailAnchors(tail).filter { it.diskNumberStart == 0 }.take(3)
            if (disk0Anchors.isEmpty()) return@filter false
            disk0Anchors.all { anchor ->
                SplitArchiveBinaryInspector.verifyZipLocalHeaderAnchorAt(
                    candidateFile = ctx.readable(vol1),
                    inPartOffset = anchor.localHeaderOffset,
                    expectedFileNameBytes = anchor.fileNameBytes
                ) || (anchor.localHeaderOffset == 0L && SplitArchiveBinaryInspector.verifyZipLocalHeaderAnchorAt(
                    candidateFile = ctx.readable(vol1),
                    inPartOffset = 4L,
                    expectedFileNameBytes = anchor.fileNameBytes
                ))
            }
        }
        if (anchorVerified.size == 1) return anchorVerified.first()
        if (anchorVerified.size > 1) {
            val sameStem = anchorVerified.filter { isStemCompatible(it.name, vol1Stem) }
            if (sameStem.size == 1) return sameStem.first()
        }

        // Priority 2: Same clean stem match
        val sameStemTails = unclaimedTails.filter { isStemCompatible(it.name, vol1Stem) }
        if (sameStemTails.size == 1) return sameStemTails.first()

        // Priority 3: Only 1 unclaimed PKWare tail in the entire directory
        if (unclaimedTails.size == 1) {
            val onlyTail = unclaimedTails.first()
            val anchors = tailAnchors(onlyTail)
            val disk0Anchors = anchors.filter { it.diskNumberStart == 0 }
            // Only accept cross-prefix unique tail if disk-0 had no contradicting anchors
            if (disk0Anchors.isEmpty()) return onlyTail
        }

        return null
    }

    // =========================================================================
    // Pass 3B: Byte-Sliced ZIP Reconstruction (CD Global-Offset Anchor Locking)
    // =========================================================================

    private fun reconstructByteSlicedZipSets(ctx: DirContext) {
        val vol1Anchors = ctx.files.filter { f ->
            if (f.absolutePath in ctx.claimed) return@filter false
            val insp = ctx.inspect(f)
            insp.format == BinaryArchiveFormat.ZIP &&
                insp.verdict == BinarySplitVerdict.TRUE_MULTI_VOLUME &&
                !insp.zipHasSpanningSignature &&
                !insp.zipHasValidEocd
        }.sortedBy { it.name }

        val tailAnchorsList = ctx.files.filter { f ->
            if (f.absolutePath in ctx.claimed) return@filter false
            val insp = ctx.inspect(f)
            insp.format == BinaryArchiveFormat.ZIP &&
                insp.verdict == BinarySplitVerdict.TRUE_MULTI_VOLUME &&
                insp.zipHasValidEocd &&
                (insp.zipDiskNumber ?: 0) == 0 &&
                (insp.zipTotalDisks ?: 1) == 1 &&
                insp.expectedTotalSize != null
        }.sortedBy { it.name }

        for (vol1 in vol1Anchors) {
            if (vol1.absolutePath in ctx.claimed) continue
            val vol1Stem = SplitArchiveBinaryCorrector.extractCleanArchiveStem(vol1.name, stripArbitraryExt = true)
            if (vol1Stem.isEmpty()) continue
            val partSize = ctx.lengthOf(vol1)
            if (partSize <= 0L) continue

            // Try to match a byte-sliced ZIP Tail via exact expectedTotalSize + CD vol1 LFH anchor!
            val candidateTails = tailAnchorsList.mapNotNull { tail ->
                if (tail.absolutePath in ctx.claimed) return@mapNotNull null
                val tInsp = ctx.inspect(tail)
                val expectedTotal = tInsp.expectedTotalSize ?: return@mapNotNull null
                if (expectedTotal <= partSize) return@mapNotNull null
                val tailLen = ctx.lengthOf(tail)
                val totalPartsLong = (expectedTotal + partSize - 1L) / partSize
                val uniformLastSize = expectedTotal - (totalPartsLong - 1L) * partSize
                val effectiveTotalParts = when {
                    totalPartsLong in 2L..99_999L && tailLen == uniformLastSize -> totalPartsLong.toInt()
                    partSize + tailLen == expectedTotal -> 2
                    else -> return@mapNotNull null
                }
                tail to effectiveTotalParts
            }

            var matchedTail: File? = null
            var matchedTotalParts = 0
            var matchedCdAnchors: List<SplitArchiveBinaryInspector.ZipCentralDirectoryAnchor> = emptyList()

            if (candidateTails.isNotEmpty()) {
                val verifiedPairs = candidateTails.mapNotNull { (tail, effectiveParts) ->
                    val anchors = SplitArchiveBinaryInspector.parseZipCentralDirectoryAnchors(ctx.readable(tail))
                    val vol1CheckAnchors = anchors.filter { anchor ->
                        anchor.localHeaderOffset in 0L until partSize &&
                            anchor.localHeaderOffset + 30L + anchor.fileNameBytes.size <= partSize
                    }.take(3)
                    if (vol1CheckAnchors.isNotEmpty()) {
                        val allPass = vol1CheckAnchors.all { anchor ->
                            SplitArchiveBinaryInspector.verifyZipLocalHeaderAnchorAt(
                                candidateFile = ctx.readable(vol1),
                                inPartOffset = anchor.localHeaderOffset,
                                expectedFileNameBytes = anchor.fileNameBytes
                            )
                        }
                        if (allPass) Triple(tail, effectiveParts, anchors) else null
                    } else if (isStemCompatible(tail.name, vol1Stem)) {
                        Triple(tail, effectiveParts, anchors)
                    } else {
                        null
                    }
                }
                val chosen = when {
                    verifiedPairs.size == 1 -> verifiedPairs.first()
                    verifiedPairs.size > 1 -> verifiedPairs.firstOrNull { isStemCompatible(it.first.name, vol1Stem) }
                    else -> null
                }
                if (chosen != null) {
                    matchedTail = chosen.first
                    matchedTotalParts = chosen.second
                    matchedCdAnchors = chosen.third
                }
            }

            if (matchedTail != null) {
                val totalParts = matchedTotalParts
                val assigned = LinkedHashMap<Int, File>()
                assigned[1] = vol1
                assigned[totalParts] = matchedTail
                ctx.claimed.add(vol1.absolutePath)
                ctx.claimed.add(matchedTail.absolutePath)

                // Lock Middle Slices (2 .. totalParts - 1)
                if (totalParts > 2) {
                    // Step A: Pure-binary Central Directory global-offset LFH anchors!
                    val anchorsByPart = matchedCdAnchors
                        .mapNotNull { anchor ->
                            val partIdx = (anchor.localHeaderOffset / partSize).toInt() + 1
                            val inPartOffset = anchor.localHeaderOffset % partSize
                            if (partIdx in 2 until totalParts &&
                                inPartOffset + 30L + anchor.fileNameBytes.size <= partSize
                            ) {
                                partIdx to Pair(inPartOffset, anchor.fileNameBytes)
                            } else {
                                null
                            }
                        }
                        .groupBy({ it.first }, { it.second })

                    for (partIdx in 2 until totalParts) {
                        val checks = anchorsByPart[partIdx].orEmpty().take(3)
                        if (checks.isEmpty()) continue
                        val matches = ctx.files.filter { cand ->
                            if (!ctx.isEligibleZipMiddleCandidate(cand)) return@filter false
                            if (ctx.lengthOf(cand) != partSize) return@filter false
                            checks.all { (inPartOffset, nameBytes) ->
                                SplitArchiveBinaryInspector.verifyZipLocalHeaderAnchorAt(
                                    candidateFile = ctx.readable(cand),
                                    inPartOffset = inPartOffset,
                                    expectedFileNameBytes = nameBytes
                                )
                            }
                        }
                        val locked = when {
                            matches.size == 1 -> matches.first()
                            matches.size > 1 -> pickBestCandidateForSlot(matches, vol1Stem, partIdx)
                            else -> null
                        }
                        if (locked != null) {
                            assigned[partIdx] = locked
                            ctx.claimed.add(locked.absolutePath)
                        }
                    }

                    // Step B: Fallback for anchorless middle slices
                    assignMiddleSlicesByCluesAndElimination(
                        ctx = ctx,
                        assigned = assigned,
                        openSlotsRange = 2 until totalParts,
                        vol1Stem = vol1Stem,
                        partSize = partSize,
                        candidateFilter = { cand ->
                            ctx.isEligibleZipMiddleCandidate(cand) && ctx.lengthOf(cand) == partSize
                        }
                    )
                }

                val remainingOpenMiddle = (2 until totalParts).filter { it !in assigned }
                val ambiguousMiddleCands = if (remainingOpenMiddle.isNotEmpty()) {
                    ctx.files.filter { cand ->
                        ctx.isEligibleZipMiddleCandidate(cand) && ctx.lengthOf(cand) == partSize
                    }
                } else {
                    emptyList()
                }
                val hasAmbiguousMiddle = remainingOpenMiddle.isNotEmpty() && ambiguousMiddleCands.size >= 2
                val sortedAssigned = assigned.entries.sortedBy { it.key }
                val missingVols = (1..totalParts).filter { it !in assigned }
                ctx.registerGroup(
                    group = ResolvedBinarySplitGroup(
                        format = BinaryArchiveFormat.ZIP,
                        storageMode = SplitStorageMode.RAW_BYTE_SLICE,
                        baseStem = vol1Stem,
                        orderedParts = sortedAssigned.map { it.value },
                        seqByPath = sortedAssigned.associate { it.value.absolutePath to it.key },
                        expectedTotalParts = totalParts,
                        missingVolumeNumbers = missingVols,
                        hasAmbiguousMiddleOrder = hasAmbiguousMiddle,
                        ambiguousCandidateFiles = if (hasAmbiguousMiddle) ambiguousMiddleCands else emptyList(),
                        summary = when {
                            hasAmbiguousMiddle -> "检测到 ${ambiguousMiddleCands.size} 个等大且无序号线索的 ZIP 切分中间分卷，无法自动确定拼接顺序"
                            missingVols.isEmpty() -> "已通过 EOCD + 中央目录偏移锚点自动匹配同目录全部 ZIP 分卷（共 ${sortedAssigned.size} 卷）"
                            else -> "已识别为字节切分 ZIP 分卷（已匹配 ${sortedAssigned.size}/$totalParts 卷，缺少第 ${missingVols.joinToString("/")} 卷）"
                        }
                    ),
                    extraFiles = if (hasAmbiguousMiddle) ambiguousMiddleCands else emptyList()
                )

                val numWidth = computeNumericSliceWidth(assigned, totalParts)
                emitNumericSliceSet(ctx, assigned, vol1Stem, "zip", "ZIP", numWidth)
            } else {
                // Fallback when EOCD was split across the last 2 slices or tail is missing:
                // match same-stem continuation slices safely.
                val assigned = LinkedHashMap<Int, File>()
                assigned[1] = vol1
                ctx.claimed.add(vol1.absolutePath)
                attachSameStemByteSlices(ctx, assigned, vol1Stem, partSize)
                val maxSeq = assigned.keys.maxOrNull() ?: 1
                val sortedAssigned = assigned.entries.sortedBy { it.key }
                val missingVols = if (assigned.size == 1) listOf(2) else (1..maxSeq).filter { it !in assigned }
                ctx.registerGroup(
                    ResolvedBinarySplitGroup(
                        format = BinaryArchiveFormat.ZIP,
                        storageMode = SplitStorageMode.RAW_BYTE_SLICE,
                        baseStem = vol1Stem,
                        orderedParts = sortedAssigned.map { it.value },
                        seqByPath = sortedAssigned.associate { it.value.absolutePath to it.key },
                        expectedTotalParts = if (assigned.size == 1) 2 else null,
                        missingVolumeNumbers = missingVols,
                        hasAmbiguousMiddleOrder = false,
                        summary = if (missingVols.isEmpty()) {
                            "已自动匹配同目录字节切分 ZIP 分卷（共 ${sortedAssigned.size} 卷）"
                        } else {
                            "已识别为字节切分 ZIP 分卷（已匹配 ${sortedAssigned.size} 卷，缺少第 ${missingVols.joinToString("/")} 卷）"
                        }
                    )
                )
                val numWidth = computeNumericSliceWidth(assigned, maxSeq)
                emitNumericSliceSet(ctx, assigned, vol1Stem, "zip", "ZIP", numWidth)
            }
        }
    }

    // =========================================================================
    // Pass 4: Byte-Sliced RAR4 / RAR5 Multi-Volume Reconstruction
    // =========================================================================

    private fun reconstructByteSlicedRarSets(ctx: DirContext) {
        val vol1Anchors = ctx.files.filter { f ->
            if (f.absolutePath in ctx.claimed) return@filter false
            val insp = ctx.inspect(f)
            (insp.format == BinaryArchiveFormat.RAR4 || insp.format == BinaryArchiveFormat.RAR5) &&
                insp.verdict == BinarySplitVerdict.TRUE_MULTI_VOLUME &&
                !insp.isNativeRarVolumeFlag
        }.sortedBy { it.name }

        for (vol1 in vol1Anchors) {
            if (vol1.absolutePath in ctx.claimed) continue
            val insp = ctx.inspect(vol1)
            val vol1Stem = SplitArchiveBinaryCorrector.extractCleanArchiveStem(vol1.name, stripArbitraryExt = true)
            if (vol1Stem.isEmpty()) continue
            val partSize = ctx.lengthOf(vol1)

            val assigned = LinkedHashMap<Int, File>()
            assigned[1] = vol1
            ctx.claimed.add(vol1.absolutePath)

            attachSameStemByteSlices(ctx, assigned, vol1Stem, partSize)

            val maxSeq = assigned.keys.maxOrNull() ?: 1
            val sortedAssigned = assigned.entries.sortedBy { it.key }
            val missingVols = if (assigned.size == 1) listOf(2) else (1..maxSeq).filter { it !in assigned }
            ctx.registerGroup(
                ResolvedBinarySplitGroup(
                    format = insp.format,
                    storageMode = SplitStorageMode.RAW_BYTE_SLICE,
                    baseStem = vol1Stem,
                    orderedParts = sortedAssigned.map { it.value },
                    seqByPath = sortedAssigned.associate { it.value.absolutePath to it.key },
                    expectedTotalParts = if (assigned.size == 1) 2 else null,
                    missingVolumeNumbers = missingVols,
                    hasAmbiguousMiddleOrder = false,
                    summary = if (missingVols.isEmpty()) {
                        "已自动匹配同目录字节切分 ${insp.format.displayLabel()} 分卷（共 ${sortedAssigned.size} 卷）"
                    } else {
                        "已识别为字节切分 ${insp.format.displayLabel()} 分卷（已匹配 ${sortedAssigned.size} 卷，缺少第 ${missingVols.joinToString("/")} 卷）"
                    }
                )
            )
            val numWidth = computeNumericSliceWidth(assigned, maxSeq)
            emitNumericSliceSet(ctx, assigned, vol1Stem, "rar", insp.format.displayLabel(), numWidth)
        }
    }

    // =========================================================================
    // Shared Middle-Volume & Byte-Slice Matching Helpers
    // =========================================================================

    /**
     * Fills remaining open middle slots in [openSlotsRange] using:
     * 1. Same-stem flexible sequence clues (`123_2.mp4`, `123(3).dat`, `123.zip.002`, `123.002.jpg`, etc.)
     * 2. Strong standalone volume tokens (`part2.dat`, `vol3.bin`) when unique
     * 3. Unique last-remaining-slot elimination (1 open slot + 1 unclaimed equal-size candidate)
     *
     * Never guesses when >= 2 ambiguous equal-size middle slices lack sequence clues.
     */
    private fun assignMiddleSlicesByCluesAndElimination(
        ctx: DirContext,
        assigned: MutableMap<Int, File>,
        openSlotsRange: IntRange,
        vol1Stem: String,
        partSize: Long,
        candidateFilter: (File) -> Boolean
    ) {
        if (openSlotsRange.isEmpty()) return

        // Step 1: Same-stem flexible sequence clues
        val sameStemPool = ctx.files.filter { cand ->
            candidateFilter(cand) && isStemCompatible(cand.name, vol1Stem)
        }
        val bySameStemSeq = LinkedHashMap<Int, MutableList<File>>()
        for (cand in sameStemPool) {
            val seq = extractFlexibleSequenceClue(cand.name, vol1Stem) ?: continue
            if (seq in openSlotsRange && seq !in assigned) {
                bySameStemSeq.getOrPut(seq) { mutableListOf() }.add(cand)
            }
        }
        for ((seq, cands) in bySameStemSeq) {
            if (cands.size == 1 && seq !in assigned && cands.first().absolutePath !in ctx.claimed) {
                val chosen = cands.first()
                assigned[seq] = chosen
                ctx.claimed.add(chosen.absolutePath)
            }
        }

        // Step 1b: Same-stem extra-digit-appended volume clues (e.g. `123.7z.0021` / `123.7z.00299`
        // alongside clean 3-digit `123.7z.001` & `123.7z.004`): check leading sibling-width prefix
        // ONLY for slots still open after exact clue matching.
        val openAfterStep1 = openSlotsRange.filter { it !in assigned }
        if (openAfterStep1.isNotEmpty()) {
            val anchorWidth = computeNumericSliceWidth(assigned, openSlotsRange.last + 1)
            val byPrefixSeq = LinkedHashMap<Int, MutableList<File>>()
            for (cand in sameStemPool) {
                if (cand.absolutePath in ctx.claimed) continue
                val rawDigits = extractRawTrailingArchiveDigits(cand.name) ?: continue
                if (rawDigits.length <= anchorWidth) continue
                val prefixSeq = rawDigits.take(anchorWidth).toIntOrNull() ?: continue
                if (prefixSeq in openSlotsRange && prefixSeq !in assigned) {
                    byPrefixSeq.getOrPut(prefixSeq) { mutableListOf() }.add(cand)
                }
            }
            for ((seq, cands) in byPrefixSeq) {
                if (cands.size == 1 && seq !in assigned && cands.first().absolutePath !in ctx.claimed) {
                    val chosen = cands.first()
                    assigned[seq] = chosen
                    ctx.claimed.add(chosen.absolutePath)
                }
            }
        }

        // Step 2: Cross-prefix strong explicit volume tokens (e.g. `part2.mp4`, `vol3.dat`, `第2卷.bin`)
        val remainingSlotsAfterStep1 = openSlotsRange.filter { it !in assigned }
        if (remainingSlotsAfterStep1.isNotEmpty()) {
            val crossPool = ctx.files.filter { cand -> candidateFilter(cand) }
            val byStrongSeq = LinkedHashMap<Int, MutableList<File>>()
            for (cand in crossPool) {
                val seq = extractStrongStandaloneSeqClue(cand.name) ?: continue
                if (seq in openSlotsRange && seq !in assigned) {
                    byStrongSeq.getOrPut(seq) { mutableListOf() }.add(cand)
                }
            }
            for ((seq, cands) in byStrongSeq) {
                if (cands.size == 1 && seq !in assigned && cands.first().absolutePath !in ctx.claimed) {
                    val chosen = cands.first()
                    assigned[seq] = chosen
                    ctx.claimed.add(chosen.absolutePath)
                }
            }
        }

        // Step 3: Unique last-remaining-slot mathematical elimination (no guessing!)
        val finalOpenSlots = openSlotsRange.filter { it !in assigned }
        if (finalOpenSlots.size == 1 && partSize > 0L) {
            val remainingEqualSize = ctx.files.filter { cand -> candidateFilter(cand) }
            if (remainingEqualSize.size == 1) {
                val onlySlot = finalOpenSlots.first()
                val onlyCand = remainingEqualSize.first()
                assigned[onlySlot] = onlyCand
                ctx.claimed.add(onlyCand.absolutePath)
            }
        }
    }

    /**
     * Attaches same-stem continuation slices (for byte-sliced RAR or EOCD-less ZIP)
     * when total archive size isn't known upfront.
     */
    private fun attachSameStemByteSlices(
        ctx: DirContext,
        assigned: MutableMap<Int, File>,
        vol1Stem: String,
        partSize: Long
    ) {
        val candidates = ctx.files.filter { cand ->
            if (!ctx.isEligibleContinuationCandidate(cand)) return@filter false
            if (!isStemCompatible(cand.name, vol1Stem)) return@filter false
            val candLen = ctx.lengthOf(cand)
            // Either continuation slice size <= partSize, OR explicit split-archive filename
            candLen <= partSize || SplitArchiveNameUtils.isSplitArchiveFileName(cand.name)
        }
        if (candidates.isEmpty()) return

        val bySeq = LinkedHashMap<Int, MutableList<File>>()
        val noClue = mutableListOf<File>()
        for (cand in candidates) {
            val seq = extractFlexibleSequenceClue(cand.name, vol1Stem)
                ?: ArchiveEngine.getSplitSequenceNumber(cand).takeIf { it in 2 until Int.MAX_VALUE }
            if (seq != null && seq >= 2) {
                bySeq.getOrPut(seq) { mutableListOf() }.add(cand)
            } else {
                noClue.add(cand)
            }
        }

        for ((seq, list) in bySeq) {
            if (list.size == 1 && seq !in assigned) {
                val chosen = list.first()
                assigned[seq] = chosen
                ctx.claimed.add(chosen.absolutePath)
            }
        }

        // If 2-part byte-sliced archive has exactly 1 same-stem unnumbered tail slice <= partSize
        if (assigned.size == 1 && noClue.size == 1 && ctx.lengthOf(noClue.first()) <= partSize) {
            val tail = noClue.first()
            assigned[2] = tail
            ctx.claimed.add(tail.absolutePath)
        }
    }

    /**
     * Computes the zero-padding width for a reconstructed numeric byte-slice set.
     *
     * Only trusts digit widths from volumes whose ACTUAL filename already carries a clean
     * numeric split suffix matching their assigned sequence number (e.g. `123.7z.001` for seq=1,
     * or `123.7z.0001` for seq=1). Corrupted/obfuscated suffixes with extra digits appended
     * (e.g. `123.7z.002123`, `123.7z.00212`, `123.7z.0021`) are strictly excluded so they never
     * inflate the set's padding width (e.g. turning `123.7z.002123` into `123.7z.00002`).
     */
    private fun computeNumericSliceWidth(assigned: Map<Int, File>, totalCount: Int): Int {
        val cleanCanonicalWidth = assigned.entries
            .mapNotNull { (seq, member) ->
                val rawDigits = extractCleanNumericSuffixForWidth(member.name) ?: return@mapNotNull null
                if (rawDigits.toIntOrNull() == seq) rawDigits.length else null
            }
            .maxOrNull()
            ?: 3
        return maxOf(3, cleanCanonicalWidth, totalCount.toString().length)
    }

    private fun extractCleanNumericSuffixForWidth(fileName: String): String? {
        SplitArchiveNameUtils.parseBareNumericDisguisedName(fileName)?.let { return it.second }
        Regex("""(?i)\.(?:7zip|7z|zipx|zip|rar5|rar|tar|gz|bz2|xz|zst)\.(\d{3,5})$""")
            .find(fileName)?.let { return it.groupValues[1] }
        Regex("""(?i)\.(?:7zip|7z|zipx|zip|rar5|rar)(\d{3,5})$""")
            .find(fileName)?.let { return it.groupValues[1] }
        Regex("""\.(\d{3,5})$""")
            .find(fileName)?.let { return it.groupValues[1] }
        return null
    }

    private fun extractRawTrailingArchiveDigits(fileName: String): String? {
        Regex("""(?i)\.(?:7zip|7z|zipx|zip|rar5|rar|tar|gz|bz2|xz|zst)\.(\d{2,})(?:[^0-9].*)?$""")
            .find(fileName)?.let { return it.groupValues[1] }
        Regex("""(?i)\.(?:7zip|7z|zipx|zip|rar5|rar)(\d{2,})(?:[^0-9].*)?$""")
            .find(fileName)?.let { return it.groupValues[1] }
        return null
    }

    private fun emitNumericSliceSet(
        ctx: DirContext,
        assigned: Map<Int, File>,
        vol1Stem: String,
        canonicalExt: String,
        formatDisplay: String,
        numWidth: Int
    ) {
        for ((seq, member) in assigned) {
            val padded = seq.toString().padStart(numWidth, '0')
            val target = "$vol1Stem.$canonicalExt.$padded"
            val alreadyOk = SplitArchiveBinaryCorrector.matchesCanonicalNumericSplit(member.name, vol1Stem, canonicalExt) &&
                SplitArchiveBinaryCorrector.extractNumericDigitsToken(member.name)?.toIntOrNull() == seq
            ctx.claimResult(
                member,
                BinaryCorrectionResult(
                    correctedName = if (alreadyOk) null else target.takeIf { it != member.name },
                    handledAuthoritatively = true,
                    summary = "二进制确认为 $formatDisplay 字节切分真分卷（第 $seq 卷），修正为 $target"
                )
            )
        }
    }

    private fun pickBestCandidateForSlot(
        candidates: List<File>,
        vol1Stem: String,
        expectedSeq: Int
    ): File? {
        val sameStem = candidates.filter { isStemCompatible(it.name, vol1Stem) }
        if (sameStem.size == 1) return sameStem.first()
        val matchingSeq = (if (sameStem.isNotEmpty()) sameStem else candidates).filter {
            extractFlexibleSequenceClue(it.name, vol1Stem) == expectedSeq
        }
        return if (matchingSeq.size == 1) matchingSeq.first() else null
    }

    // =========================================================================
    // Stem Compatibility & Flexible Sequence Clue Parsing
    // =========================================================================

    internal fun isStemCompatible(fileName: String, vol1Stem: String): Boolean {
        if (vol1Stem.isEmpty()) return false
        val cleanStem = SplitArchiveBinaryCorrector.extractCleanArchiveStem(fileName, stripArbitraryExt = true)
        if (cleanStem.equals(vol1Stem, ignoreCase = true)) return true

        // Strip trailing separator+number / parenthesized number / partN / Chinese vol marker from stem
        val stripped = stripTrailingSequenceMarker(cleanStem)
        if (stripped.equals(vol1Stem, ignoreCase = true)) return true

        // Also handle `<vol1Stem>_2.mp4`, `<vol1Stem>(3).dat`, `<vol1Stem>第2卷.bin`, `<vol1Stem>002.dat`
        val lowerName = fileName.lowercase(Locale.ROOT)
        val lowerStem = vol1Stem.lowercase(Locale.ROOT)
        if (lowerName.startsWith(lowerStem) && lowerName.length > lowerStem.length) {
            val nextChar = lowerName[lowerStem.length]
            if (nextChar in charArrayOf('.', '_', '-', ' ', '(', '[', '{', '第') ||
                (nextChar.isDigit() && !lowerStem.last().isDigit())
            ) {
                return true
            }
        }
        return false
    }

    private fun stripTrailingSequenceMarker(stem: String): String {
        var s = stem.trim()
        s = CHINESE_VOL_TOKEN_REGEX.replace(s, "").trimEnd('.', '_', '-', ' ')
        s = Regex("""(?i)[._\-\s]*(?:part|vol|volume|disk|disc|cd|p|v)[._\-\s]*\d{1,5}$""").replace(s, "")
        s = TRAILING_PARENS_NUMBER_REGEX.replace(s, "").trimEnd('.', '_', '-', ' ')
        s = TRAILING_SEP_NUMBER_REGEX.replace(s, "").trimEnd('.', '_', '-', ' ')
        return s
    }

    /**
     * Extracts a 1-based split sequence clue from standard, obfuscated, OR arbitrarily renamed
     * filenames (e.g. `123.zip.002`, `123.002.jpg`, `123_2.mp4`, `123(3).dat`, `123-part4.bin`,
     * `123第2卷.mp4`, `123.r00` -> 2, `123.z02` -> 2).
     */
    internal fun extractFlexibleSequenceClue(fileName: String, vol1Stem: String?): Int? {
        // 1. Bare numeric disguised (`123.002.jpg`)
        SplitArchiveNameUtils.parseBareNumericDisguisedName(fileName)?.let { (_, digits, _) ->
            digits.toIntOrNull()?.takeIf { it >= 1 }?.let { return it }
        }

        // 2. Standard / obfuscated archive split name (`123.7z002删`, `123.zip.002`, `123.part2.rar`, `123.z02`, `123.r00`)
        val norm = SplitArchiveNameUtils.normalizeArchiveFileName(fileName)
        if (SplitArchiveNameUtils.isSplitArchiveFileName(norm)) {
            val seq = ArchiveEngine.getSplitSequenceNumber(File(norm))
            if (seq in 1 until Int.MAX_VALUE) return seq
        }

        // 3. Work on base name without single trailing arbitrary extension (`123_2.mp4` -> `123_2`)
        val baseWithoutExt = stripSingleArbitraryExtension(fileName)

        // 4. Chinese volume marker (`123第2卷.mp4`, `第3部分.bin`)
        CHINESE_VOL_TOKEN_REGEX.find(baseWithoutExt)?.groupValues?.get(1)?.toIntOrNull()
            ?.takeIf { it >= 1 }?.let { return it }

        // 5. Explicit part/vol/disk marker (`123_part2.mp4`, `123-vol03.dat`, `123_p2.bin`)
        EXPLICIT_PART_TOKEN_REGEX.find(baseWithoutExt)?.groupValues?.get(1)?.toIntOrNull()
            ?.takeIf { it >= 1 }?.let { return it }

        // 6. If vol1Stem is known, inspect the exact suffix after vol1Stem (`123_2`, `123(3)`, `123.2`, `123-004`)
        if (!vol1Stem.isNullOrEmpty() && baseWithoutExt.length > vol1Stem.length &&
            baseWithoutExt.startsWith(vol1Stem, ignoreCase = true)
        ) {
            val suffix = baseWithoutExt.substring(vol1Stem.length).trim()
            val cleaned = suffix.trimStart('.', '_', '-', ' ', '(', '[', '{')
                .trimEnd(')', ']', '}', ' ')
            if (cleaned.matches(Regex("""^\d{1,5}$"""))) {
                cleaned.toIntOrNull()?.takeIf { it >= 1 }?.let { return it }
            }
        }

        // 7. Trailing parenthesized or separator-delimited number (`foo(2).dat`, `foo_003.mp4`, `foo.2.bin`)
        TRAILING_PARENS_NUMBER_REGEX.find(baseWithoutExt)?.groupValues?.get(1)?.toIntOrNull()
            ?.takeIf { it >= 1 }?.let { return it }
        TRAILING_SEP_NUMBER_REGEX.find(baseWithoutExt)?.groupValues?.get(1)?.toIntOrNull()
            ?.takeIf { it >= 1 }?.let { return it }

        return null
    }

    /**
     * Stricter clue extractor for cross-prefix candidates (only explicit `partN`/`volN`/`第N卷`/
     * archive split extensions or purely numeric base names like `002.bin`).
     */
    private fun extractStrongStandaloneSeqClue(fileName: String): Int? {
        val norm = SplitArchiveNameUtils.normalizeArchiveFileName(fileName)
        if (SplitArchiveNameUtils.isSplitArchiveFileName(norm)) {
            val seq = ArchiveEngine.getSplitSequenceNumber(File(norm))
            if (seq in 1 until Int.MAX_VALUE) return seq
        }
        val base = stripSingleArbitraryExtension(fileName)
        CHINESE_VOL_TOKEN_REGEX.find(base)?.groupValues?.get(1)?.toIntOrNull()
            ?.takeIf { it >= 1 }?.let { return it }
        EXPLICIT_PART_TOKEN_REGEX.find(base)?.groupValues?.get(1)?.toIntOrNull()
            ?.takeIf { it >= 1 }?.let { return it }
        if (base.matches(Regex("""^0*\d{1,5}$"""))) {
            return base.toIntOrNull()?.takeIf { it >= 1 }
        }
        return null
    }

    private fun stripSingleArbitraryExtension(fileName: String): String {
        val dot = fileName.lastIndexOf('.')
        if (dot <= 0 || dot >= fileName.length - 1) return fileName
        val ext = fileName.substring(dot + 1)
        if (ext.length in 1..10 && ext.all { it.isLetterOrDigit() || it == '_' || it in '\u4e00'..'\u9fa5' }) {
            return fileName.substring(0, dot)
        }
        return fileName
    }

    private fun BinaryArchiveFormat.canonicalStandaloneExt(): String? = when (this) {
        BinaryArchiveFormat.SEVEN_Z -> "7z"
        BinaryArchiveFormat.ZIP -> "zip"
        BinaryArchiveFormat.RAR4, BinaryArchiveFormat.RAR5 -> "rar"
        BinaryArchiveFormat.UNKNOWN -> null
    }
}
