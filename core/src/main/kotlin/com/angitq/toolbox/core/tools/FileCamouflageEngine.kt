package com.angitq.toolbox.core.tools

import com.angitq.toolbox.core.archive.ArchiveEngine
import com.angitq.toolbox.core.archive.DisguisedArchiveDetector
import com.angitq.toolbox.core.archive.NativeArchiveBridge
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Locale

sealed class CamouflageProbe {
    data class EmbeddedArchive(val format: String, val offset: Long) : CamouflageProbe()
    data object Clean : CamouflageProbe()
}

/**
 * Polyglot file camouflage (图种/视频种: image/video cover + appended ZIP/7Z/RAR archive)
 * with native multi-threaded 7-Zip packaging for ZIP/7Z and zero-recompression direct append
 * for official RAR (RAR4/RAR5) or pre-built encrypted ZIP/7Z archives.
 */
object FileCamouflageEngine {

    private val SUPPORTED_ARCHIVE_FORMATS = setOf("zip", "7z", "rar")

    fun probeFile(file: File): CamouflageProbe {
        val embedded = DisguisedArchiveDetector.detectEmbeddedArchive(file)
        if (embedded != null && embedded.offset > 0L) {
            return CamouflageProbe.EmbeddedArchive(embedded.format, embedded.offset)
        }
        return CamouflageProbe.Clean
    }

    /**
     * Creates a polyglot cover + archive file (图种 / 视频种) by packaging [payloadFiles]
     * with native multi-threaded 7-Zip 26.06 (`compressNative`) into ZIP or 7Z (never Zip4j),
     * then streaming [coverFile] + archive into [outputFile].
     */
    fun createPolyglotDisguise(
        coverFile: File,
        payloadFiles: List<File>,
        outputFile: File,
        password: String = "",
        archiveFormat: String = "zip",
        onProgress: ((Float, String) -> Unit)? = null
    ): File {
        require(coverFile.exists() && coverFile.isFile) { "封面外壳文件不存在" }
        require(payloadFiles.isNotEmpty()) { "请至少选择一个要隐藏的文件或文件夹" }
        val fmt = archiveFormat.lowercase(Locale.ROOT).trimStart('.')
        require(fmt == "zip" || fmt == "7z") {
            "自动打包仅支持原生 7-Zip (ZIP / 7Z)；RAR 请使用官方 WinRAR/RAR 打包后通过「直接拼接已有压缩包」模式合成"
        }
        if (!NativeArchiveBridge.isNativeLoaded) {
            throw IllegalStateException("原生 7-Zip 引擎 (unrar-jni.dll) 未加载，无法打包 ${fmt.uppercase()}；若已有压缩包请使用「直接拼接已有压缩包」模式")
        }

        val tempArchive = File(
            outputFile.parentFile ?: coverFile.parentFile ?: File("."),
            ".angitq_camo_${System.nanoTime()}.$fmt"
        )
        try {
            onProgress?.invoke(0.05f, "正在使用原生多线程 7-Zip 打包隐藏 ${fmt.uppercase()} 载荷...")
            val ok = NativeArchiveBridge.compressNative(
                libPath = NativeArchiveBridge.loadedLibraryPath,
                sourcePaths = payloadFiles.map { it.absolutePath }.toTypedArray(),
                destPath = tempArchive.absolutePath,
                password = password,
                level = 5,
                dictSize = 0,
                solid = (fmt == "7z"),
                formatName = fmt,
                volumeSize = 0L,
                methodAlgo = if (fmt == "7z") "LZMA2" else "Deflate",
                onProgress = { p, msg ->
                    onProgress?.invoke((0.05f + p.coerceIn(0f, 1f) * 0.65f).coerceIn(0.05f, 0.70f), msg)
                }
            )
            if (!ok || !tempArchive.exists() || tempArchive.length() == 0L) {
                throw IllegalStateException("原生 7-Zip 打包隐藏 ${fmt.uppercase()} 失败")
            }

            streamConcatenate(
                coverFile = coverFile,
                archiveFile = tempArchive,
                outputFile = outputFile,
                progressStart = 0.70f,
                progressEnd = 1.0f,
                onProgress = onProgress
            )
            onProgress?.invoke(1f, "伪装合成完成 (${fmt.uppercase()}): ${outputFile.name}")
            return outputFile
        } finally {
            if (tempArchive.exists()) tempArchive.delete()
        }
    }

    /**
     * Zero-recompression polyglot creation: validates that [archiveFile] is a genuine offset-0
     * ZIP / 7Z / RAR (RAR4/RAR5, encrypted or unencrypted, e.g. created by official WinRAR/RAR)
     * and streams [coverFile] + [archiveFile] directly into [outputFile].
     */
    fun createPolyglotFromExistingArchive(
        coverFile: File,
        archiveFile: File,
        outputFile: File,
        expectedFormat: String? = null,
        onProgress: ((Float, String) -> Unit)? = null
    ): File {
        require(coverFile.exists() && coverFile.isFile) { "封面外壳文件不存在" }
        require(archiveFile.exists() && archiveFile.isFile) { "待拼接的压缩包文件不存在" }
        require(archiveFile.length() > 0L) { "待拼接的压缩包文件为空" }

        onProgress?.invoke(0.05f, "正在校验压缩包魔数头...")
        val detected = DisguisedArchiveDetector.detectEmbeddedArchive(archiveFile)
        require(detected != null && detected.offset == 0L && detected.format in SUPPORTED_ARCHIVE_FORMATS) {
            "所选文件不是有效的标准 ZIP / 7Z / RAR 压缩包，无法安全拼接"
        }
        val expected = expectedFormat?.lowercase(Locale.ROOT)?.trimStart('.')
        if (!expected.isNullOrEmpty()) {
            require(detected.format == expected) {
                "格式不匹配：当前选择 ${expected.uppercase()} 模式，但检测到文件真实格式为 ${detected.format.uppercase()}"
            }
        }

        streamConcatenate(
            coverFile = coverFile,
            archiveFile = archiveFile,
            outputFile = outputFile,
            progressStart = 0.10f,
            progressEnd = 1.0f,
            onProgress = onProgress
        )
        onProgress?.invoke(1f, "零重压伪装合成完成 (${detected.format.uppercase()}): ${outputFile.name}")
        return outputFile
    }

    private fun streamConcatenate(
        coverFile: File,
        archiveFile: File,
        outputFile: File,
        progressStart: Float,
        progressEnd: Float,
        onProgress: ((Float, String) -> Unit)?
    ) {
        outputFile.parentFile?.mkdirs()
        val totalBytes = (coverFile.length() + archiveFile.length()).coerceAtLeast(1L)
        var written = 0L
        var lastEmitMs = 0L
        val buf = ByteArray(256 * 1024)

        fun copyStream(src: File, out: BufferedOutputStream, label: String) {
            BufferedInputStream(FileInputStream(src), 256 * 1024).use { ins ->
                var r: Int
                while (ins.read(buf).also { r = it } != -1) {
                    out.write(buf, 0, r)
                    written += r
                    val now = System.currentTimeMillis()
                    if (now - lastEmitMs >= 80L) {
                        lastEmitMs = now
                        val frac = (written.toDouble() / totalBytes.toDouble()).toFloat().coerceIn(0f, 1f)
                        val mapped = progressStart + frac * (progressEnd - progressStart)
                        onProgress?.invoke(mapped, label)
                    }
                }
            }
        }

        BufferedOutputStream(FileOutputStream(outputFile), 256 * 1024).use { out ->
            copyStream(coverFile, out, "正在写入封面外壳...")
            copyStream(archiveFile, out, "正在拼接隐藏压缩包载荷...")
        }
    }

    /**
     * Restores/extracts hidden contents from a polyglot cover+archive file (ZIP / 7Z / RAR4 / RAR5).
     */
    fun restoreDisguisedFile(
        sourceFile: File,
        outputDir: File,
        password: String = "",
        onProgress: ((Float, String) -> Unit)? = null
    ): String {
        require(sourceFile.exists() && sourceFile.isFile) { "源文件不存在" }
        if (!outputDir.exists()) outputDir.mkdirs()

        return when (val probe = probeFile(sourceFile)) {
            is CamouflageProbe.EmbeddedArchive -> {
                onProgress?.invoke(0.1f, "检测到隐藏 ${probe.format.uppercase()} 载荷 (偏移 ${probe.offset} B)，正在提取...")
                ArchiveEngine.extractArchive(
                    archiveFile = sourceFile,
                    destDir = outputDir,
                    password = password,
                    onProgress = onProgress
                )
                "已成功提取隐藏 ${probe.format.uppercase()} 内容至 ${outputDir.absolutePath}"
            }
            is CamouflageProbe.Clean -> {
                throw IllegalStateException("未在 ${sourceFile.name} 中检测到隐藏 ZIP / 7Z / RAR 压缩包载荷")
            }
        }
    }
}
