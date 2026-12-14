package com.angitq.toolbox.core.tools

import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.util.Locale

data class MediaProbeInfo(
    val file: File,
    val durationSec: Double,
    val width: Int,
    val height: Int,
    val videoCodec: String,
    val audioCodec: String,
    val bitrateKbps: Int
)

enum class ConvertTaskMode(val label: String) {
    VIDEO_CONVERT("视频格式转换 / 压缩"),
    AUDIO_EXTRACT("音频提取 / 格式转换"),
    TRIM_CUT("音视频片段裁剪"),
    VIDEO_TO_GIF("视频转 GIF 动图")
}

data class ConvertOptions(
    val mode: ConvertTaskMode = ConvertTaskMode.VIDEO_CONVERT,
    val targetFormat: String = "mp4",
    val videoCodec: String = "libx264", // libx264, libx265, copy
    val crf: Int = 23,                  // 18=高清, 23=标准, 28=高压缩
    val maxHeight: Int = 0,             // 0=保持原分辨率, 1080, 720, 480
    val audioBitrate: String = "192k",  // 128k, 192k, 320k
    val trimStart: String = "00:00:00",
    val trimEnd: String = "",
    val gifFps: Int = 12,
    val gifWidth: Int = 480,
    val losslessTrim: Boolean = true
)

/**
 * FFmpeg-powered desktop media conversion engine matching Android EzConvertPage capabilities.
 */
object EzConvertEngine {

    private val DURATION_REGEX = Regex("""Duration:\s*(\d{2}):(\d{2}):(\d{2})\.(\d+)""")
    private val RES_REGEX = Regex(""",\s*(\d{2,5})x(\d{2,5})(?:\s|\[|,)""")
    private val VCODEC_REGEX = Regex("""Video:\s*([^,\s(]+)""")
    private val ACODEC_REGEX = Regex("""Audio:\s*([^,\s(]+)""")
    private val BITRATE_REGEX = Regex("""bitrate:\s*(\d+)\s*kb/s""")

    fun probeMedia(file: File, customFfmpegPath: String? = null): MediaProbeInfo {
        val ffmpeg = FfmpegLocator.findFfmpeg(customFfmpegPath)
            ?: return MediaProbeInfo(file, 0.0, 0, 0, "", "", 0)
        return try {
            val p = ProcessBuilder(ffmpeg, "-hide_banner", "-i", file.absolutePath)
                .redirectErrorStream(true)
                .start()
            val text = p.inputStream.bufferedReader().readText()
            p.waitFor()
            val dur = DURATION_REGEX.find(text)?.let { m ->
                val h = m.groupValues[1].toDouble()
                val min = m.groupValues[2].toDouble()
                val s = m.groupValues[3].toDouble()
                val frac = ("0." + m.groupValues[4]).toDoubleOrNull() ?: 0.0
                h * 3600.0 + min * 60.0 + s + frac
            } ?: 0.0
            val res = RES_REGEX.find(text)
            val w = res?.groupValues?.get(1)?.toIntOrNull() ?: 0
            val h = res?.groupValues?.get(2)?.toIntOrNull() ?: 0
            val vc = VCODEC_REGEX.find(text)?.groupValues?.get(1).orEmpty()
            val ac = ACODEC_REGEX.find(text)?.groupValues?.get(1).orEmpty()
            val br = BITRATE_REGEX.find(text)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            MediaProbeInfo(file, dur, w, h, vc, ac, br)
        } catch (_: Throwable) {
            MediaProbeInfo(file, 0.0, 0, 0, "", "", 0)
        }
    }

    fun convertFile(
        input: File,
        outputDir: File,
        options: ConvertOptions,
        customFfmpegPath: String? = null,
        onProgress: ((Float, String) -> Unit)? = null,
        onLog: ((String) -> Unit)? = null,
        cancelCheck: (() -> Boolean)? = null
    ): File {
        val ffmpeg = FfmpegLocator.findFfmpeg(customFfmpegPath)
            ?: throw IllegalStateException("未检测到可用的 FFmpeg 可执行文件")
        if (!outputDir.exists()) outputDir.mkdirs()

        val probe = probeMedia(input, ffmpeg)
        val ext = when (options.mode) {
            ConvertTaskMode.VIDEO_TO_GIF -> "gif"
            ConvertTaskMode.TRIM_CUT -> input.extension.ifBlank { options.targetFormat }.lowercase(Locale.ROOT)
            else -> options.targetFormat.lowercase(Locale.ROOT).trimStart('.')
        }
        val suffix = when (options.mode) {
            ConvertTaskMode.VIDEO_CONVERT -> "_converted"
            ConvertTaskMode.AUDIO_EXTRACT -> "_audio"
            ConvertTaskMode.TRIM_CUT -> "_trimmed"
            ConvertTaskMode.VIDEO_TO_GIF -> "_anim"
        }
        val base = input.nameWithoutExtension
        var outFile = File(outputDir, "$base$suffix.$ext")
        var idx = 1
        while (outFile.exists()) {
            outFile = File(outputDir, "${base}${suffix}_$idx.$ext")
            idx++
        }

        val cmd = mutableListOf(ffmpeg, "-y", "-hide_banner", "-progress", "pipe:1", "-nostats")
        when (options.mode) {
            ConvertTaskMode.TRIM_CUT -> {
                if (options.trimStart.isNotBlank() && options.trimStart != "00:00:00") {
                    cmd.addAll(listOf("-ss", options.trimStart.trim()))
                }
                cmd.addAll(listOf("-i", input.absolutePath))
                if (options.trimEnd.isNotBlank()) {
                    cmd.addAll(listOf("-to", options.trimEnd.trim()))
                }
                if (options.losslessTrim) {
                    cmd.addAll(listOf("-c", "copy", "-avoid_negative_ts", "make_zero"))
                } else {
                    cmd.addAll(listOf("-c:v", "libx264", "-crf", options.crf.toString(), "-c:a", "aac", "-b:a", options.audioBitrate))
                }
            }
            ConvertTaskMode.AUDIO_EXTRACT -> {
                cmd.addAll(listOf("-i", input.absolutePath, "-vn"))
                when (ext) {
                    "mp3" -> cmd.addAll(listOf("-c:a", "libmp3lame", "-b:a", options.audioBitrate))
                    "flac" -> cmd.addAll(listOf("-c:a", "flac"))
                    "wav" -> cmd.addAll(listOf("-c:a", "pcm_s16le"))
                    "m4a", "aac" -> cmd.addAll(listOf("-c:a", "aac", "-b:a", options.audioBitrate))
                    "ogg" -> cmd.addAll(listOf("-c:a", "libvorbis", "-b:a", options.audioBitrate))
                    "opus" -> cmd.addAll(listOf("-c:a", "libopus", "-b:a", options.audioBitrate))
                    else -> cmd.addAll(listOf("-c:a", "aac", "-b:a", options.audioBitrate))
                }
            }
            ConvertTaskMode.VIDEO_TO_GIF -> {
                if (options.trimStart.isNotBlank() && options.trimStart != "00:00:00") {
                    cmd.addAll(listOf("-ss", options.trimStart.trim()))
                }
                cmd.addAll(listOf("-i", input.absolutePath))
                if (options.trimEnd.isNotBlank()) {
                    cmd.addAll(listOf("-to", options.trimEnd.trim()))
                }
                val vf = "fps=${options.gifFps.coerceIn(5, 30)},scale=${options.gifWidth.coerceIn(160, 1280)}:-1:flags=lanczos,split[s0][s1];[s0]palettegen[p];[s1][p]paletteuse"
                cmd.addAll(listOf("-vf", vf, "-loop", "0"))
            }
            ConvertTaskMode.VIDEO_CONVERT -> {
                cmd.addAll(listOf("-i", input.absolutePath))
                if (options.videoCodec == "copy" && options.maxHeight == 0) {
                    cmd.addAll(listOf("-c", "copy"))
                } else {
                    val vcodec = when {
                        ext == "webm" -> "libvpx-vp9"
                        options.videoCodec == "libx265" -> "libx265"
                        else -> "libx264"
                    }
                    cmd.addAll(listOf("-c:v", vcodec))
                    if (vcodec == "libvpx-vp9") {
                        cmd.addAll(listOf("-crf", options.crf.toString(), "-b:v", "0"))
                    } else {
                        cmd.addAll(listOf("-crf", options.crf.toString(), "-preset", "medium", "-pix_fmt", "yuv420p"))
                    }
                    if (options.maxHeight > 0) {
                        cmd.addAll(listOf("-vf", "scale=-2:min(ih\\,${options.maxHeight})"))
                    }
                    val acodec = if (ext == "webm") "libopus" else "aac"
                    cmd.addAll(listOf("-c:a", acodec, "-b:a", options.audioBitrate))
                }
                if (ext == "mp4" || ext == "mov") {
                    cmd.addAll(listOf("-movflags", "+faststart"))
                }
            }
        }
        cmd.add(outFile.absolutePath)

        onLog?.invoke("执行命令: ${cmd.joinToString(" ")}")
        onProgress?.invoke(0.02f, "正在处理: ${input.name}")

        val process = ProcessBuilder(cmd).redirectErrorStream(true).start()
        val tailLog = ArrayDeque<String>()
        BufferedReader(InputStreamReader(process.inputStream, Charsets.UTF_8)).use { reader ->
            var line: String?
            while (reader.readLine().also { line = it } != null) {
                if (cancelCheck?.invoke() == true) {
                    process.destroyForcibly()
                    if (outFile.exists()) outFile.delete()
                    throw IllegalStateException("任务已取消")
                }
                val l = line!!.trim()
                if (l.startsWith("out_time_us=")) {
                    val us = l.removePrefix("out_time_us=").toLongOrNull() ?: 0L
                    if (probe.durationSec > 0.1 && us > 0L) {
                        val frac = ((us / 1_000_000.0) / probe.durationSec).toFloat().coerceIn(0.02f, 0.99f)
                        onProgress?.invoke(frac, "正在转换 ${input.name} (${(frac * 100).toInt()}%)")
                    }
                } else if (l.isNotEmpty() && !l.startsWith("frame=") && !l.startsWith("fps=") && !l.startsWith("stream_") && !l.startsWith("bitrate=") && !l.startsWith("total_size=") && !l.startsWith("out_time=") && !l.startsWith("out_time_ms=") && !l.startsWith("dup_frames=") && !l.startsWith("drop_frames=") && !l.startsWith("speed=") && !l.startsWith("progress=")) {
                    if (tailLog.size >= 40) tailLog.removeFirst()
                    tailLog.addLast(l)
                    onLog?.invoke(l)
                }
            }
        }
        val exitCode = process.waitFor()
        if (exitCode != 0 || !outFile.exists() || outFile.length() == 0L) {
            if (outFile.exists()) outFile.delete()
            throw IllegalStateException("FFmpeg 处理失败 (退出码 $exitCode): ${tailLog.takeLast(4).joinToString(" | ")}")
        }
        onProgress?.invoke(1f, "转换完成: ${outFile.name}")
        return outFile
    }

    fun formatDuration(sec: Double): String {
        if (sec <= 0.0) return "--:--"
        val total = sec.toLong()
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return if (h > 0) String.format(Locale.ROOT, "%02d:%02d:%02d", h, m, s)
        else String.format(Locale.ROOT, "%02d:%02d", m, s)
    }
}
