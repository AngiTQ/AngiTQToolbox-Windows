package com.angitq.toolbox.core.tools

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.file.Files
import java.util.Locale

enum class BiliCacheKind(val label: String) {
    ANDROID_ENTRY("Android 缓存 (entry.json)"),
    PC_CLIENT("Windows 客户端缓存 (videoInfo.json)")
}

data class BiliCacheTask(
    val id: String,
    val title: String,
    val subTitle: String,
    val sourceDir: File,
    val videoFile: File,
    val audioFile: File?,
    val kind: BiliCacheKind,
    val totalBytes: Long
)

/**
 * Bilibili Cache Merger for Windows Desktop.
 * Supports BOTH:
 * 1. Android Bilibili cache directories (`entry.json` + `video.m4s` + `audio.m4s`)
 * 2. Windows PC Bilibili Electron/UWP cache directories (`videoInfo.json` / `.videoInfo` + `*-1-*.m4s`)
 *
 * Automatically strips Bilibili's 9-byte `'000000000'` header obfuscation from `.m4s` streams
 * and losslessly remuxes video + audio into a standard `.mp4` via FFmpeg (`-c copy -movflags +faststart`).
 */
object BiliMergeEngine {

    private val JSON_STRING_REGEX_CACHE = HashMap<String, Regex>()

    /**
     * Locates a usable `ffmpeg.exe` / `ffmpeg` executable.
     */
    fun detectFfmpegPath(customPath: String? = null): String? {
        if (!customPath.isNullOrBlank()) {
            val f = File(customPath.trim())
            if (f.exists() && f.isFile) return f.absolutePath
        }
        val isWin = System.getProperty("os.name", "").lowercase().contains("win")
        val exeName = if (isWin) "ffmpeg.exe" else "ffmpeg"

        val localCandidates = buildList {
            System.getProperty("compose.application.resources.dir")?.takeIf { it.isNotBlank() }?.let {
                add(File(it, exeName))
            }
            val userDir = File(System.getProperty("user.dir", "."))
            add(File(userDir, exeName))
            add(File(userDir, "ffmpeg/bin/$exeName"))
            add(File(userDir, "resources/windows-x64/$exeName"))
            if (isWin) {
                add(File("C:\\ffmpeg\\bin\\ffmpeg.exe"))
                add(File(System.getenv("LOCALAPPDATA") ?: "", "Microsoft\\WinGet\\Links\\ffmpeg.exe"))
            }
        }
        for (cand in localCandidates) {
            if (cand.exists() && cand.isFile) return cand.absolutePath
        }

        // Check system PATH
        val pathEnv = System.getenv("PATH") ?: return null
        for (dir in pathEnv.split(File.pathSeparatorChar)) {
            if (dir.isBlank()) continue
            val cand = File(dir.trim(), exeName)
            if (cand.exists() && cand.isFile) return cand.absolutePath
        }
        return null
    }

    /**
     * Returns common Windows PC Bilibili default download directories that exist on disk.
     */
    fun getDefaultPcBiliDirs(): List<File> {
        val home = File(System.getProperty("user.home", "."))
        return listOf(
            File(home, "Videos/bilibili"),
            File(home, "Videos/Bilibili"),
            File(home, "Downloads/bilibili"),
            File(home, "Downloads")
        ).filter { it.exists() && it.isDirectory }.distinctBy { it.absolutePath }
    }

    /**
     * Scans [rootDir] recursively for Android & Windows PC Bilibili cache folders.
     */
    fun scanBiliCaches(rootDir: File): List<BiliCacheTask> {
        if (!rootDir.exists() || !rootDir.isDirectory) return emptyList()
        val tasks = mutableListOf<BiliCacheTask>()
        val visited = HashSet<String>()

        rootDir.walkTopDown().maxDepth(6).forEach { dir ->
            if (!dir.isDirectory) return@forEach
            val canon = dir.absolutePath
            if (canon in visited) return@forEach

            // 1. Android Bilibili cache: entry.json + subdirectory containing video.m4s / audio.m4s
            val entryJson = File(dir, "entry.json")
            if (entryJson.exists() && entryJson.isFile) {
                val parsed = parseAndroidCacheDir(dir, entryJson)
                if (parsed != null) {
                    visited.add(canon)
                    tasks.add(parsed)
                    return@forEach
                }
            }

            // 2. Windows PC Bilibili cache: videoInfo.json or .videoInfo + *.m4s
            val pcInfoFile = listOf(File(dir, "videoInfo.json"), File(dir, ".videoInfo"))
                .firstOrNull { it.exists() && it.isFile }
            if (pcInfoFile != null) {
                val parsed = parsePcCacheDir(dir, pcInfoFile)
                if (parsed != null) {
                    visited.add(canon)
                    tasks.add(parsed)
                    return@forEach
                }
            }
        }

        return tasks.sortedBy { it.title }
    }

    private fun parseAndroidCacheDir(dir: File, entryJson: File): BiliCacheTask? {
        val text = runCatching { entryJson.readText(Charsets.UTF_8) }.getOrNull() ?: return null
        val title = extractJsonField(text, "title").orEmpty().ifBlank { dir.name }
        val partTitle = extractJsonField(text, "part")
            ?: extractJsonField(text, "index_title")
            ?: ""

        // Locate video.m4s and audio.m4s in immediate numeric quality subdir (e.g. 80/, 64/, 112/) or dir itself
        val mediaDirs = buildList {
            add(dir)
            dir.listFiles()?.filter { it.isDirectory }?.let { addAll(it) }
        }
        var videoFile: File? = null
        var audioFile: File? = null
        for (mDir in mediaDirs) {
            val v = File(mDir, "video.m4s")
            val a = File(mDir, "audio.m4s")
            if (v.exists() && v.isFile) {
                videoFile = v
                audioFile = if (a.exists() && a.isFile) a else null
                break
            }
        }
        val validVideo = videoFile ?: return null
        val total = validVideo.length() + (audioFile?.length() ?: 0L)
        return BiliCacheTask(
            id = dir.absolutePath,
            title = title,
            subTitle = partTitle,
            sourceDir = dir,
            videoFile = validVideo,
            audioFile = audioFile,
            kind = BiliCacheKind.ANDROID_ENTRY,
            totalBytes = total
        )
    }

    private fun parsePcCacheDir(dir: File, infoFile: File): BiliCacheTask? {
        val text = runCatching { infoFile.readText(Charsets.UTF_8) }.getOrNull() ?: ""
        val groupTitle = extractJsonField(text, "groupTitle").orEmpty()
        val title = extractJsonField(text, "title").orEmpty()
            .ifBlank { groupTitle }
            .ifBlank { dir.name }
        val subTitle = if (groupTitle.isNotBlank() && groupTitle != title) groupTitle else ""

        val m4sFiles = dir.listFiles()
            ?.filter { it.isFile && it.extension.equals("m4s", ignoreCase = true) && it.length() > 16L }
            ?: emptyList()
        if (m4sFiles.isEmpty()) return null

        // PC Bilibili names streams like <cid>-1-30080.m4s (video) and <cid>-1-30280.m4s (audio, 302xx)
        val audioById = m4sFiles.firstOrNull { Regex("-302\\d{2}\\.m4s$", RegexOption.IGNORE_CASE).containsMatchIn(it.name) }
        val videoById = m4sFiles.firstOrNull { it != audioById && Regex("-1-(?:300\\d{2}|301\\d{2}|100\\d{2}|\\d+)\\.m4s$", RegexOption.IGNORE_CASE).containsMatchIn(it.name) }

        val sortedDesc = m4sFiles.sortedByDescending { it.length() }
        val videoFile = videoById ?: sortedDesc.first()
        val audioFile = audioById ?: sortedDesc.firstOrNull { it != videoFile }

        return BiliCacheTask(
            id = dir.absolutePath,
            title = title,
            subTitle = subTitle,
            sourceDir = dir,
            videoFile = videoFile,
            audioFile = audioFile,
            kind = BiliCacheKind.PC_CLIENT,
            totalBytes = videoFile.length() + (audioFile?.length() ?: 0L)
        )
    }

    /**
     * Strips Bilibili's leading 9-byte `'000000000'` obfuscation prefix (or up to 32 bytes before `ftyp` box)
     * in streaming chunks so huge 4K videos use < 256 KB RAM.
     */
    fun cleanM4sToFile(source: File, dest: File): Boolean {
        if (!source.exists() || !source.isFile) return false
        val head = ByteArray(64)
        val readHead = FileInputStream(source).use { it.read(head) }
        if (readHead < 12) return false

        val skipBytes = detectM4sObfuscationPrefixLength(head, readHead)

        dest.parentFile?.mkdirs()
        BufferedInputStream(FileInputStream(source), 256 * 1024).use { ins ->
            if (skipBytes > 0) {
                var remaining = skipBytes.toLong()
                while (remaining > 0) {
                    val skipped = ins.skip(remaining)
                    if (skipped <= 0) {
                        if (ins.read() == -1) break
                        remaining--
                    } else {
                        remaining -= skipped
                    }
                }
            }
            BufferedOutputStream(FileOutputStream(dest), 256 * 1024).use { out ->
                val buf = ByteArray(256 * 1024)
                var n: Int
                while (ins.read(buf).also { n = it } != -1) {
                    out.write(buf, 0, n)
                }
            }
        }
        return true
    }

    /**
     * Detects how many obfuscated leading bytes Bilibili prepended before the ISO BMFF `....ftyp` header.
     * Standard PC Bilibili prepends 9 ASCII `'0'` bytes (`0x30` × 9).
     */
    fun detectM4sObfuscationPrefixLength(head: ByteArray, length: Int): Int {
        // Already standard MP4/M4S: bytes 4..7 == "ftyp"
        if (length >= 8 && isFtypAt(head, 4)) return 0
        // Standard PC Bilibili 9-byte '000000000' prefix -> ftyp appears at offset 13 (9 + 4)
        if (length >= 17 && (0 until 9).all { head[it] == '0'.code.toByte() } && isFtypAt(head, 13)) {
            return 9
        }
        // Fallback: search for "ftyp" in first 64 bytes -> MP4 box starts 4 bytes before "ftyp"
        for (i in 4..(length - 4)) {
            if (isFtypAt(head, i)) {
                return (i - 4).coerceAtLeast(0)
            }
        }
        return 0
    }

    private fun isFtypAt(b: ByteArray, off: Int): Boolean =
        b[off] == 'f'.code.toByte() &&
            b[off + 1] == 't'.code.toByte() &&
            b[off + 2] == 'y'.code.toByte() &&
            b[off + 3] == 'p'.code.toByte()

    /**
     * Merges a single [BiliCacheTask] into [outputDir] as a standard `.mp4` using FFmpeg lossless copy.
     */
    fun mergeTask(
        task: BiliCacheTask,
        outputDir: File,
        ffmpegPath: String,
        deleteSourceAfterSuccess: Boolean = false,
        onStatus: ((String) -> Unit)? = null
    ): File {
        require(File(ffmpegPath).exists() || ffmpegPath == "ffmpeg" || ffmpegPath == "ffmpeg.exe") {
            "未找到可用的 FFmpeg 可执行文件，请在界面中指定 ffmpeg.exe 路径或将其加入系统 PATH"
        }
        if (!outputDir.exists()) outputDir.mkdirs()

        val rawName = buildString {
            append(task.title)
            if (task.subTitle.isNotBlank() && !task.title.contains(task.subTitle)) {
                append(" - ")
                append(task.subTitle)
            }
        }
        val safeBase = sanitizeWindowsFileName(rawName).ifBlank { "bilibili_video" }
        var outFile = File(outputDir, "$safeBase.mp4")
        var idx = 1
        while (outFile.exists()) {
            outFile = File(outputDir, "${safeBase}_$idx.mp4")
            idx++
        }

        val tempDir = Files.createTempDirectory("angitq_bili_").toFile()
        try {
            onStatus?.invoke("正在清洗视频流头部: ${task.videoFile.name}")
            val cleanVideo = File(tempDir, "video_clean.m4s")
            cleanM4sToFile(task.videoFile, cleanVideo)

            val cleanAudio: File? = task.audioFile?.let { audio ->
                onStatus?.invoke("正在清洗音频流头部: ${audio.name}")
                File(tempDir, "audio_clean.m4s").also { cleanM4sToFile(audio, it) }
            }

            onStatus?.invoke("正在无损封装 MP4 (FFmpeg -c copy)...")
            val cmd = mutableListOf(ffmpegPath, "-y", "-hide_banner", "-loglevel", "error", "-i", cleanVideo.absolutePath)
            if (cleanAudio != null) {
                cmd.addAll(listOf("-i", cleanAudio.absolutePath))
            }
            cmd.addAll(listOf("-c", "copy", "-movflags", "+faststart", outFile.absolutePath))

            val process = ProcessBuilder(cmd)
                .redirectErrorStream(true)
                .start()
            val logOutput = process.inputStream.bufferedReader().readText()
            val exitCode = process.waitFor()
            if (exitCode != 0 || !outFile.exists() || outFile.length() == 0L) {
                if (outFile.exists()) outFile.delete()
                throw IllegalStateException("FFmpeg 封装失败 (退出码 $exitCode): ${logOutput.take(300)}")
            }

            if (deleteSourceAfterSuccess) {
                task.sourceDir.deleteRecursively()
            }
            onStatus?.invoke("合并完成: ${outFile.name}")
            return outFile
        } finally {
            tempDir.deleteRecursively()
        }
    }

    fun sanitizeWindowsFileName(name: String): String {
        return name
            .replace(Regex("[<>:\"/\\\\|?*\\x00-\\x1F]"), "_")
            .replace(Regex("\\s+"), " ")
            .trim()
            .trimEnd('.', ' ')
            .take(150)
    }

    private fun extractJsonField(json: String, field: String): String? {
        val regex = synchronized(JSON_STRING_REGEX_CACHE) {
            JSON_STRING_REGEX_CACHE.getOrPut(field) {
                Regex("\"${Regex.escape(field)}\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"")
            }
        }
        val raw = regex.find(json)?.groupValues?.getOrNull(1) ?: return null
        return unescapeJsonString(raw)
    }

    private fun unescapeJsonString(s: String): String {
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) {
                when (val next = s[i + 1]) {
                    '"' -> { sb.append('"'); i += 2 }
                    '\\' -> { sb.append('\\'); i += 2 }
                    '/' -> { sb.append('/'); i += 2 }
                    'n' -> { sb.append(' '); i += 2 }
                    'r' -> { sb.append(' '); i += 2 }
                    't' -> { sb.append(' '); i += 2 }
                    'u' -> {
                        if (i + 5 < s.length) {
                            val code = s.substring(i + 2, i + 6).toIntOrNull(16)
                            if (code != null) {
                                sb.append(code.toChar())
                                i += 6
                                continue
                            }
                        }
                        sb.append(c)
                        i++
                    }
                    else -> { sb.append(next); i += 2 }
                }
            } else {
                sb.append(c)
                i++
            }
        }
        return sb.toString()
    }
}
