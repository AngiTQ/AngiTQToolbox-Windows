package com.angitq.toolbox.core.tools

import com.angitq.toolbox.core.archive.ArchiveEngine
import com.angitq.toolbox.core.archive.DisguisedArchiveDetector
import com.angitq.toolbox.core.archive.FileDetector
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.AesKeyStrength
import net.lingala.zip4j.model.enums.CompressionLevel
import net.lingala.zip4j.model.enums.EncryptionMethod
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.file.Files

sealed class CamouflageProbe {
    data object Clean : CamouflageProbe()
    data object EncryptedVideoPng : CamouflageProbe()
    data class EmbeddedArchive(val format: String, val offset: Long) : CamouflageProbe()
}

/**
 * File Camouflage (图种/视频种/加密伪装PNG) creation & restoration engine,
 * 100% interoperable with Android AngiTQ工具箱.
 */
object FileCamouflageEngine {

    fun probeFile(file: File): CamouflageProbe {
        if (!file.exists() || !file.isFile) return CamouflageProbe.Clean
        if (FileDetector.isEncryptedVideoPng(file)) {
            return CamouflageProbe.EncryptedVideoPng
        }
        val embedded = DisguisedArchiveDetector.detectEmbeddedArchive(file)
        if (embedded != null && embedded.offset > 0L) {
            return CamouflageProbe.EmbeddedArchive(embedded.format, embedded.offset)
        }
        return CamouflageProbe.Clean
    }

    /**
     * Appends a ZIP payload containing [payloadFiles] onto [coverFile] (JPG/PNG/MP4/WebP/etc.)
     * so the output still opens as a normal image/video while hiding the files inside.
     */
    fun createPolyglotDisguise(
        coverFile: File,
        payloadFiles: List<File>,
        outputFile: File,
        password: String = "",
        onProgress: ((Float, String) -> Unit)? = null
    ): File {
        require(coverFile.exists() && coverFile.isFile) { "封面外壳文件不存在" }
        require(payloadFiles.isNotEmpty()) { "请至少选择一个需要伪装隐藏的文件" }

        val tempZip = Files.createTempFile("angitq_camo_", ".zip").toFile()
        tempZip.delete() // Zip4j expects non-existing target for new zip
        try {
            onProgress?.invoke(0.15f, "正在打包隐藏载荷...")
            val zf = if (password.isNotEmpty()) ZipFile(tempZip, password.toCharArray()) else ZipFile(tempZip)
            zf.charset = Charsets.UTF_8
            val params = ZipParameters().apply {
                compressionLevel = CompressionLevel.NORMAL
                if (password.isNotEmpty()) {
                    isEncryptFiles = true
                    encryptionMethod = EncryptionMethod.AES
                    aesKeyStrength = AesKeyStrength.KEY_STRENGTH_256
                }
            }
            payloadFiles.forEachIndexed { idx, f ->
                onProgress?.invoke(0.15f + 0.45f * idx / payloadFiles.size, "打包: ${f.name}")
                if (f.isDirectory) zf.addFolder(f, params) else zf.addFile(f, params)
            }

            onProgress?.invoke(0.65f, "正在与封面外壳合成伪装文件...")
            outputFile.parentFile?.mkdirs()
            val buf = ByteArray(256 * 1024)
            BufferedOutputStream(FileOutputStream(outputFile), 256 * 1024).use { out ->
                BufferedInputStream(FileInputStream(coverFile), 256 * 1024).use { ins ->
                    var r: Int
                    while (ins.read(buf).also { r = it } != -1) out.write(buf, 0, r)
                }
                BufferedInputStream(FileInputStream(tempZip), 256 * 1024).use { ins ->
                    var r: Int
                    while (ins.read(buf).also { r = it } != -1) out.write(buf, 0, r)
                }
            }
            onProgress?.invoke(1f, "伪装合成完成: ${outputFile.name}")
            return outputFile
        } finally {
            if (tempZip.exists()) tempZip.delete()
        }
    }

    /**
     * Encrypts [sourceFile] into an `_ANGITQ_MENC_` AES-256-CBC PNG file.
     */
    fun createEncryptedPngDisguise(
        sourceFile: File,
        password: String,
        outputFile: File,
        onProgress: ((Float, String) -> Unit)? = null
    ): File {
        onProgress?.invoke(0.2f, "正在使用 AES-256-CBC 加密伪装...")
        val out = FileDetector.encryptVideoDisguise(sourceFile, password, outputFile)
        onProgress?.invoke(1f, "加密伪装完成: ${out.name}")
        return out
    }

    /**
     * Restores/extracts hidden contents from either an `_ANGITQ_MENC_` encrypted PNG
     * or a polyglot cover+archive file (ZIP/7z/RAR).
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
            is CamouflageProbe.EncryptedVideoPng -> {
                require(password.isNotEmpty()) { "该文件为加密伪装 PNG (_ANGITQ_MENC_)，请输入解密密码" }
                onProgress?.invoke(0.25f, "正在解密 _ANGITQ_MENC_ 伪装文件...")
                val restored = FileDetector.decryptVideoDisguise(sourceFile, password, outputDir)
                    ?: throw IllegalStateException("解密失败，请检查文件完整性或密码")
                onProgress?.invoke(1f, "解密还原成功: ${restored.name}")
                "已还原加密伪装文件：${restored.name}"
            }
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
                throw IllegalStateException("未在 ${sourceFile.name} 中检测到隐藏压缩包或 _ANGITQ_MENC_ 加密载荷")
            }
        }
    }
}
