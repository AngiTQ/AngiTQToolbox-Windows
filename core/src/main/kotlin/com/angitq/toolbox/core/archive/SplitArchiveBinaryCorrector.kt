package com.angitq.toolbox.core.archive

import com.angitq.toolbox.core.archive.SplitArchiveBinaryInspector.BinaryArchiveFormat
import com.angitq.toolbox.core.archive.SplitArchiveBinaryInspector.BinarySplitVerdict
import com.angitq.toolbox.core.archive.SplitArchiveBinaryInspector.SplitStorageMode
import java.io.File
import java.util.Locale

/**
 * Binary-level filename & extension corrector for 7Z, ZIP/ZIP64, and RAR4/RAR5 true/false splits.
 *
 * Delegates directory-wide multi-volume reconstruction to [SplitArchiveTopologyReconstructor],
 * translating binary verdicts & cross-volume anchors into canonical target filenames AND structured
 * [ResolvedBinarySplitGroup] topologies that can be consumed directly by split discovery, integrity
 * verification, preview, and decompression without renaming any original file on disk.
 */
object SplitArchiveBinaryCorrector {

    private val PROTECTED_ZIP_SUBCONTAINERS = setOf(
        "apk", "apks", "xapk", "apkm", "jar", "war", "ear",
        "docx", "xlsx", "pptx", "odt", "ods", "odp",
        "epub", "cbz", "xpi", "vsix", "ipa"
    )

    private val ARCHIVE_MAGIC_EXTS = setOf(
        "7z", "zip", "rar"
    )

    private val STANDALONE_NON_SPLIT_MAGIC_EXTS = setOf(
        "tar", "gz", "bz2", "xz", "wim", "zst", "lz4", "cab", "iso", "ar"
    )

    private val STEM_STRIP_PART_REGEX = Regex(
        """(?i)[._-]part\d+\.(rar5|rar|7zip|7z|zipx|zip|tar|gz)$"""
    )
    private val STEM_STRIP_ARCHIVE_NUM_REGEX = Regex(
        """(?i)\.(rar5|rar|7zip|7z|zipx|zip|tar|gz)\.\d{2,5}$"""
    )
    private val STEM_STRIP_LETTER_SPLIT_REGEX = Regex(
        """(?i)\.[zrs]\d{2,3}$"""
    )
    private val STEM_STRIP_BARE_NUM_REGEX = Regex(
        """\.\d{3,5}$"""
    )
    private val STEM_STRIP_ARCHIVE_EXT_REGEX = Regex(
        """(?i)\.(rar5|rar|7zip|7z|zipx|zip)$"""
    )
    private val VERSION_SEGMENT_REGEX = Regex("""(?i)^v\d+$""")

    data class BinaryCorrectionResult(
        val correctedName: String?,
        val handledAuthoritatively: Boolean,
        val summary: String? = null
    )

    /**
     * Structured multi-volume split topology reconstructed purely from binary headers/trailers,
     * cross-volume anchors, and safe sequence clues — usable directly for zero-rename extraction.
     */
    data class ResolvedBinarySplitGroup(
        val format: BinaryArchiveFormat,
        val storageMode: SplitStorageMode,
        val baseStem: String,
        val orderedParts: List<File>,
        val seqByPath: Map<String, Int>,
        val expectedTotalParts: Int?,
        val missingVolumeNumbers: List<Int>,
        val hasAmbiguousMiddleOrder: Boolean,
        val ambiguousCandidateFiles: List<File> = emptyList(),
        val isOldRar4Naming: Boolean = false,
        val summary: String? = null
    ) {
        val isCompleteAndUnambiguous: Boolean
            get() = missingVolumeNumbers.isEmpty() && !hasAmbiguousMiddleOrder && orderedParts.size >= 2
    }

    /**
     * Resolves the structured multi-volume binary split topology containing [file] (whether [file]
     * is Volume 1, a renamed middle volume, a renamed tail volume, or an ambiguous equal-size slice).
     *
     * Fast-exits immediately with `null` (zero directory scanning) for:
     * - protected ZIP sub-containers (`.apk`, `.docx`, etc.)
     * - binary-proved `STANDALONE_COMPLETE` files (false splits)
     * - genuine non-archive media/document files (JPEG, MP4, PNG, PDF, etc.)
     */
    fun resolveBinarySplitGroup(
        file: File,
        siblingFiles: List<File> = emptyList(),
        readableFileProvider: (File) -> File = { it },
        magicExtResolver: (File) -> String? = { FileDetector.detectExtension(it) }
    ): ResolvedBinarySplitGroup? {
        val fileName = file.name
        if (fileName.isEmpty() || isProtectedZipSubContainer(fileName)) return null

        val readableTarget = try { readableFileProvider(file) } catch (_: Throwable) { file }
        if (!readableTarget.exists() || !readableTarget.isFile) return null

        val targetInsp = SplitArchiveBinaryInspector.inspectSingleFile(readableTarget)
        if (targetInsp.verdict == BinarySplitVerdict.STANDALONE_COMPLETE) {
            return null
        }
        if (targetInsp.format == BinaryArchiveFormat.UNKNOWN) {
            val magic = try { magicExtResolver(readableTarget)?.lowercase(Locale.ROOT) } catch (_: Throwable) { null }
            if (magic != null && magic.isNotEmpty() && magic !in ARCHIVE_MAGIC_EXTS) {
                // Genuine standalone non-split TAR/GZ/BZ2/XZ/WIM/ZST/CAB/ISO or media files are never ZIP/7Z/RAR splits
                if (magic !in STANDALONE_NON_SPLIT_MAGIC_EXTS || !SplitArchiveNameUtils.isSplitArchiveFileName(fileName)) {
                    return null
                }
            }
        }

        val parentKey = file.parentFile?.absolutePath
        val dirFiles = LinkedHashMap<String, File>()
        dirFiles[file.absolutePath] = file
        for (s in siblingFiles) {
            if (!s.isDirectory && (parentKey == null || s.parentFile?.absolutePath == parentKey)) {
                dirFiles.putIfAbsent(s.absolutePath, s)
            }
        }
        try {
            file.parentFile?.listFiles()?.forEach { s ->
                if (s.isFile) dirFiles.putIfAbsent(s.absolutePath, s)
            }
        } catch (_: Throwable) {
            // Restricted directory (Android/data): rely on caller-supplied siblingFiles
        }

        val topology = SplitArchiveTopologyReconstructor.reconstructDirectoryTopology(
            directoryFiles = dirFiles.values.toList(),
            readableFileProvider = readableFileProvider,
            magicExtResolver = magicExtResolver
        )
        return topology.groupByPath[file.absolutePath]
    }

    /**
     * Formats a clean canonical display filename for a missing volume number [volNum] belonging to [group].
     */
    fun formatExpectedPartNameForGroup(group: ResolvedBinarySplitGroup, volNum: Int): String {
        val stem = group.baseStem.ifEmpty { "archive" }
        val total = group.expectedTotalParts ?: maxOf(group.orderedParts.size, volNum)
        return when (group.storageMode) {
            SplitStorageMode.PKWARE_ZIP_MULTI_DISK -> {
                if (volNum == total && total >= 2) {
                    "$stem.zip"
                } else {
                    val width = maxOf(2, (total - 1).coerceAtLeast(1).toString().length)
                    "$stem.z${volNum.toString().padStart(width, '0')}"
                }
            }
            SplitStorageMode.NATIVE_RAR_MULTI_VOLUME -> {
                if (group.isOldRar4Naming) {
                    if (volNum == 1) "$stem.rar"
                    else "$stem.r${(volNum - 2).coerceAtLeast(0).toString().padStart(2, '0')}"
                } else {
                    val width = if (total >= 10) total.toString().length else 1
                    val numStr = if (width > 1) volNum.toString().padStart(width, '0') else volNum.toString()
                    "$stem.part$numStr.rar"
                }
            }
            else -> {
                val ext = when (group.format) {
                    BinaryArchiveFormat.SEVEN_Z -> "7z"
                    BinaryArchiveFormat.ZIP -> "zip"
                    BinaryArchiveFormat.RAR4, BinaryArchiveFormat.RAR5 -> "rar"
                    BinaryArchiveFormat.UNKNOWN -> "001"
                }
                val width = maxOf(3, total.toString().length)
                "$stem.$ext.${volNum.toString().padStart(width, '0')}"
            }
        }
    }

    /**
     * Resolves a binary-verified corrected filename for [file] within [siblingFiles] and its
     * parent directory using full multi-volume topology reconstruction.
     *
     * When [BinaryCorrectionResult.handledAuthoritatively] is `true`, the caller should honor
     * [BinaryCorrectionResult.correctedName] directly (`null` means already verified canonical).
     * When `false`, the file was inconclusive or non-split standalone and heuristic rules apply.
     */
    fun resolveBinarySplitCorrection(
        file: File,
        siblingFiles: List<File> = emptyList(),
        readableFileProvider: (File) -> File = { it },
        magicExtResolver: (File) -> String? = { FileDetector.detectExtension(it) }
    ): BinaryCorrectionResult {
        val fileName = file.name
        if (fileName.isEmpty() || isProtectedZipSubContainer(fileName)) {
            return BinaryCorrectionResult(null, false)
        }

        val parentKey = file.parentFile?.absolutePath
        val dirFiles = LinkedHashMap<String, File>()
        dirFiles[file.absolutePath] = file
        for (s in siblingFiles) {
            if (!s.isDirectory && (parentKey == null || s.parentFile?.absolutePath == parentKey)) {
                dirFiles.putIfAbsent(s.absolutePath, s)
            }
        }
        try {
            file.parentFile?.listFiles()?.forEach { s ->
                if (s.isFile) dirFiles.putIfAbsent(s.absolutePath, s)
            }
        } catch (_: Throwable) {
            // Restricted directory (Android/data): rely on caller-supplied siblingFiles
        }

        val topology = SplitArchiveTopologyReconstructor.reconstructDirectory(
            directoryFiles = dirFiles.values.toList(),
            readableFileProvider = readableFileProvider,
            magicExtResolver = magicExtResolver
        )
        return topology[file.absolutePath] ?: BinaryCorrectionResult(null, false)
    }

    /**
     * Pre-plans all binary split corrections for a batch BEFORE any file is renamed on disk.
     * Groups files by parent directory and runs full multi-volume topology reconstruction ONCE
     * per directory, also including unselected sibling files in the same directory so selecting
     * only a subset of volumes (e.g., middle/tail volumes) still locks accurately onto Volume 1.
     */
    fun planBatchBinarySplitCorrections(
        files: List<File>,
        readableFileProvider: (File) -> File = { it },
        magicExtResolver: (File) -> String? = { FileDetector.detectExtension(it) }
    ): Map<String, BinaryCorrectionResult> {
        val result = LinkedHashMap<String, BinaryCorrectionResult>(files.size)
        if (files.isEmpty()) return result

        val groupedByDir = files.groupBy { it.parentFile?.absolutePath ?: "" }
        for ((_, groupFiles) in groupedByDir) {
            val dirFiles = LinkedHashMap<String, File>()
            for (f in groupFiles) {
                if (!f.isDirectory) dirFiles.putIfAbsent(f.absolutePath, f)
            }
            val parentDir = groupFiles.firstOrNull()?.parentFile
            if (parentDir != null) {
                try {
                    parentDir.listFiles()?.forEach { s ->
                        if (s.isFile) dirFiles.putIfAbsent(s.absolutePath, s)
                    }
                } catch (_: Throwable) {
                    // Restricted directory (Android/data): rely on groupFiles
                }
            }

            val topology = SplitArchiveTopologyReconstructor.reconstructDirectory(
                directoryFiles = dirFiles.values.toList(),
                readableFileProvider = readableFileProvider,
                magicExtResolver = magicExtResolver
            )
            for (f in groupFiles) {
                result[f.absolutePath] = topology[f.absolutePath] ?: BinaryCorrectionResult(null, false)
            }
        }
        return result
    }

    /**
     * Executes a pre-planned batch of renames safely using **two-phase temporary staging**
     * whenever any destination path collides with another source file in the same batch
     * (e.g. `123.zip -> 123.z01` alongside `123.zip.002 -> 123.zip`, or case-only renames).
     *
     * Returns the list of `(originalSource, finalDestination)` pairs that were renamed.
     */
    fun executePlannedBatchRenames(
        files: List<File>,
        plannedNames: Map<String, String?>,
        existsCheck: (File) -> Boolean = { it.exists() },
        renameAction: (File, File) -> Boolean = { src, dst -> src.renameTo(dst) },
        autoRenameGenerator: (File, String) -> String = { parentDir, baseName ->
            generateDefaultAutoRename(parentDir, baseName, existsCheck)
        },
        onProgress: ((Int, Int, File) -> Unit)? = null
    ): List<Pair<File, File>> {
        data class RenameJob(
            val originalSrc: File,
            val parentDir: File,
            val targetName: String,
            val targetFile: File
        )

        val jobs = ArrayList<RenameJob>()
        for (file in files) {
            val candidate = plannedNames[file.absolutePath] ?: continue
            if (candidate == file.name) continue
            val parentDir = file.parentFile ?: continue
            if (ArchiveEngine.validateFileName(candidate) != null) continue
            jobs.add(RenameJob(file, parentDir, candidate, File(parentDir, candidate)))
        }
        if (jobs.isEmpty()) return emptyList()

        // Identify all destination paths (case-insensitive for FAT32/exFAT/Android SD safety)
        val allTargetKeys = jobs.map { it.targetFile.absolutePath.lowercase(Locale.ROOT) }.toSet()

        data class StagedJob(
            val job: RenameJob,
            val currentFile: File,
            val wasStaged: Boolean
        )

        val stagedJobs = ArrayList<StagedJob>(jobs.size)
        val ts = System.nanoTime()

        // Phase 1: Stage any source file whose current path is claimed by a target in this batch
        // (covers swaps, chains, cycles, and case-only renames).
        jobs.forEachIndexed { idx, job ->
            val srcKey = job.originalSrc.absolutePath.lowercase(Locale.ROOT)
            val needsStaging = srcKey in allTargetKeys
            if (needsStaging) {
                var attempt = 0
                var tempFile: File
                do {
                    tempFile = File(job.parentDir, ".tmp_extfix_${ts}_${idx}_$attempt")
                    attempt++
                } while (existsCheck(tempFile) && attempt < 100)

                if (renameAction(job.originalSrc, tempFile)) {
                    stagedJobs.add(StagedJob(job, tempFile, wasStaged = true))
                } else {
                    // Staging failed (e.g. read-only); keep original path to attempt direct rename in Phase 2
                    stagedJobs.add(StagedJob(job, job.originalSrc, wasStaged = false))
                }
            } else {
                stagedJobs.add(StagedJob(job, job.originalSrc, wasStaged = false))
            }
        }

        // Phase 2: Move every file to its final canonical destination
        val renamedPairs = ArrayList<Pair<File, File>>(stagedJobs.size)
        stagedJobs.forEachIndexed { idx, staged ->
            onProgress?.invoke(idx, stagedJobs.size, staged.job.originalSrc)
            var finalDst = staged.job.targetFile
            val isSamePath = staged.currentFile.absolutePath.equals(finalDst.absolutePath, ignoreCase = true)
            if (!isSamePath && existsCheck(finalDst)) {
                finalDst = File(staged.job.parentDir, autoRenameGenerator(staged.job.parentDir, staged.job.targetName))
            }
            if (renameAction(staged.currentFile, finalDst)) {
                renamedPairs.add(staged.job.originalSrc to finalDst)
            } else if (staged.wasStaged) {
                // Roll back staged temp file so we never leave `.tmp_extfix_*` orphaned on disk
                renameAction(staged.currentFile, staged.job.originalSrc)
            }
        }

        return renamedPairs
    }

    private fun generateDefaultAutoRename(
        parentDir: File,
        baseName: String,
        existsCheck: (File) -> Boolean
    ): String {
        val dot = baseName.lastIndexOf('.')
        val stem = if (dot > 0) baseName.substring(0, dot) else baseName
        val ext = if (dot > 0) baseName.substring(dot) else ""
        var counter = 1
        while (counter < 10_000) {
            val candidate = "${stem}_$counter$ext"
            if (!existsCheck(File(parentDir, candidate))) return candidate
            counter++
        }
        return "${stem}_${System.currentTimeMillis()}$ext"
    }

    // -------------------------------------------------------------------------
    // Shared Filename & Stem Helpers (used by SplitArchiveTopologyReconstructor)
    // -------------------------------------------------------------------------

    internal fun extractCleanArchiveStem(fileName: String, stripArbitraryExt: Boolean = false): String {
        val bare = SplitArchiveNameUtils.parseBareNumericDisguisedName(fileName)
        if (bare != null) return bare.first

        val strippedArchive = stripArchiveAndSplitSuffixes(fileName)
        if (strippedArchive != fileName) {
            return strippedArchive.trimEnd('.')
        }

        if (stripArbitraryExt) {
            val dot = fileName.lastIndexOf('.')
            if (dot > 0 && dot < fileName.length - 1) {
                val trailing = fileName.substring(dot + 1)
                val isPlausibleExt = trailing.length in 1..10 &&
                    trailing.all { it.isLetterOrDigit() || it == '_' || it in '\u4e00'..'\u9fa5' } &&
                    !VERSION_SEGMENT_REGEX.matches(trailing)
                if (isPlausibleExt) {
                    val withoutTrailing = fileName.substring(0, dot)
                    // Run archive/split stripping once more for names like `123.7z.bak` or `123.part1.rar.mp4`
                    val reStripped = stripArchiveAndSplitSuffixes(withoutTrailing)
                    return reStripped.trimEnd('.')
                }
            }
        }

        return strippedArchive.trimEnd('.')
    }

    private fun stripArchiveAndSplitSuffixes(fileName: String): String {
        val canonical = SplitArchiveNameUtils.toCanonicalDottedArchiveName(fileName)
        var s = canonical
        s = STEM_STRIP_PART_REGEX.replace(s, "")
        s = STEM_STRIP_ARCHIVE_NUM_REGEX.replace(s, "")
        s = STEM_STRIP_LETTER_SPLIT_REGEX.replace(s, "")
        s = STEM_STRIP_BARE_NUM_REGEX.replace(s, "")
        s = STEM_STRIP_ARCHIVE_EXT_REGEX.replace(s, "")
        return s
    }

    internal fun extractNumericDigitsToken(fileName: String): String? {
        val bare = SplitArchiveNameUtils.parseBareNumericDisguisedName(fileName)
        if (bare != null) return bare.second
        val canonical = SplitArchiveNameUtils.toCanonicalDottedArchiveName(fileName)
        val mNum = Regex("""\.(\d{2,5})$""").find(canonical)
        if (mNum != null) return mNum.groupValues[1]
        val mPart = Regex("""(?i)[._-]part(\d+)\.(rar5|rar|7zip|7z|zipx|zip)$""").find(canonical)
        if (mPart != null) return mPart.groupValues[1]
        return null
    }

    internal fun matchesCanonicalNumericSplit(fileName: String, stem: String, ext: String): Boolean {
        val escaped = Regex.escape(stem)
        return Regex("""(?i)^$escaped\.$ext\.\d{3,5}$""").matches(fileName)
    }

    internal fun matchesCanonicalLetterSplit(fileName: String, stem: String, letter: Char): Boolean {
        val escaped = Regex.escape(stem)
        return Regex("""(?i)^$escaped\.$letter\d{2,3}$""").matches(fileName)
    }

    internal fun extractLetterSplitNumber(fileName: String, letter: Char): Int? {
        val m = Regex("""(?i)\.$letter(\d{2,3})$""").find(fileName) ?: return null
        return m.groupValues[1].toIntOrNull()
    }

    internal fun matchesCanonicalPartRar(fileName: String, stem: String, expectedVolNum: Int): Boolean {
        val escaped = Regex.escape(stem)
        val m = Regex("""(?i)^$escaped\.part(\d+)\.rar5?$""").matchEntire(fileName) ?: return false
        return m.groupValues[1].toIntOrNull() == expectedVolNum
    }

    internal fun isProtectedZipSubContainer(fileName: String): Boolean {
        val lower = fileName.lowercase(Locale.ROOT)
        val lastExt = lower.substringAfterLast('.', "")
        if (lastExt in PROTECTED_ZIP_SUBCONTAINERS) return true
        // Also protect obfuscated sub-containers like `app.apk.txt` or `report.docx.bak`
        val segments = lower.split('.')
        if (segments.size >= 3) {
            val prevSeg = segments[segments.size - 2]
            val cleanedPrev = prevSeg.filter { it in 'a'..'z' || it in '0'..'9' }
            if (prevSeg in PROTECTED_ZIP_SUBCONTAINERS || cleanedPrev in PROTECTED_ZIP_SUBCONTAINERS) {
                return true
            }
        }
        return false
    }
}
