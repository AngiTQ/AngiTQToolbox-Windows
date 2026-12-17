package com.angitq.toolbox.core.tools

import java.io.File

data class FfmpegStatus(
    val ffmpegPath: String?,
    val ffprobePath: String? = null,
    val isBundled: Boolean,
    val versionLine: String
) {
    val isAvailable: Boolean get() = !ffmpegPath.isNullOrBlank()
}

/**
 * Locates the bundled custom-slimmed `ffmpeg.exe` shipped inside jpackage app resources first,
 * falling back to local app directories or system PATH.
 * All media probing (EzConvertEngine), thumbnail extraction (VideoThumbnailEngine), and
 * Bilibili stream merging (BiliMergeEngine) invoke `ffmpeg.exe` directly — `ffprobe.exe` is not used.
 */
object FfmpegLocator {

    private val isWindows: Boolean = System.getProperty("os.name", "").lowercase().contains("win")
    private val isArm64: Boolean = System.getProperty("os.arch", "").lowercase().let {
        it.contains("aarch64") || it.contains("arm64")
    }
    private val windowsArchFolder: String = if (isArm64) "windows-arm64" else "windows-x64"
    private val ffmpegExe: String = if (isWindows) "ffmpeg.exe" else "ffmpeg"
    private val ffprobeExe: String = if (isWindows) "ffprobe.exe" else "ffprobe"

    @Volatile
    private var cachedStatus: FfmpegStatus? = null

    fun invalidateCache() {
        cachedStatus = null
    }

    fun findBundledBinary(exeName: String): File? {
        val candidates = buildList {
            System.getProperty("compose.application.resources.dir")?.takeIf { it.isNotBlank() }?.let { dir ->
                add(File(dir, exeName))
                add(File(dir, "ffmpeg/$exeName"))
                add(File(dir, "bin/$exeName"))
            }
            val userDir = File(System.getProperty("user.dir", "."))
            add(File(userDir, exeName))
            add(File(userDir, "bin/$exeName"))
            add(File(userDir, "resources/$windowsArchFolder/$exeName"))
            add(File(userDir, "desktop/resources/$windowsArchFolder/$exeName"))
            add(File(userDir, "../desktop/resources/$windowsArchFolder/$exeName"))
            try {
                val loc = FfmpegLocator::class.java.protectionDomain?.codeSource?.location?.toURI()?.let { File(it) }
                val baseDir = if (loc?.isFile == true) loc.parentFile else loc
                if (baseDir != null) {
                    add(File(baseDir, exeName))
                    add(File(baseDir, "resources/$exeName"))
                    baseDir.parentFile?.let { p ->
                        add(File(p, exeName))
                        add(File(p, "resources/$exeName"))
                    }
                }
            } catch (_: Throwable) {
            }
        }
        return candidates.firstOrNull { it.exists() && it.isFile && it.length() > 0L }
    }

    fun findFfmpeg(customPath: String? = null): String? {
        if (!customPath.isNullOrBlank()) {
            val f = File(customPath)
            if (f.exists() && f.isFile) return f.absolutePath
        }
        findBundledBinary(ffmpegExe)?.let { return it.absolutePath }
        val commonSystem = if (isWindows) {
            listOf(
                File("C:\\ffmpeg\\bin\\ffmpeg.exe"),
                File("C:\\Program Files\\ffmpeg\\bin\\ffmpeg.exe")
            )
        } else {
            listOf(File("/usr/bin/ffmpeg"), File("/usr/local/bin/ffmpeg"))
        }
        commonSystem.firstOrNull { it.exists() && it.isFile }?.let { return it.absolutePath }
        return if (probeCommand(ffmpegExe) != null) ffmpegExe else null
    }

    fun findFfprobe(ffmpegPath: String? = null): String? {
        if (!ffmpegPath.isNullOrBlank()) {
            val parent = File(ffmpegPath).parentFile
            if (parent != null) {
                val sibling = File(parent, ffprobeExe)
                if (sibling.exists() && sibling.isFile && sibling.length() > 64 * 1024L) return sibling.absolutePath
            }
        }
        findBundledBinary(ffprobeExe)?.takeIf { it.length() > 64 * 1024L }?.let { return it.absolutePath }
        return null
    }

    fun detectStatus(customPath: String? = null, forceRefresh: Boolean = false): FfmpegStatus {
        if (!forceRefresh && customPath.isNullOrBlank()) {
            cachedStatus?.let { return it }
        }
        val bundled = if (customPath.isNullOrBlank()) findBundledBinary(ffmpegExe) else null
        val path = findFfmpeg(customPath)
        val version = if (path != null) probeCommand(path) ?: "可用" else "未检测到 FFmpeg"
        val status = FfmpegStatus(
            ffmpegPath = path,
            ffprobePath = null,
            isBundled = bundled != null && path == bundled.absolutePath,
            versionLine = version
        )
        if (customPath.isNullOrBlank()) {
            cachedStatus = status
        }
        return status
    }

    private fun probeCommand(cmd: String): String? {
        return try {
            val p = ProcessBuilder(cmd, "-version").redirectErrorStream(true).start()
            val firstLine = p.inputStream.bufferedReader().readLine()?.trim()
            val ok = p.waitFor() == 0
            if (ok && !firstLine.isNullOrBlank()) firstLine else null
        } catch (_: Throwable) {
            null
        }
    }
}
