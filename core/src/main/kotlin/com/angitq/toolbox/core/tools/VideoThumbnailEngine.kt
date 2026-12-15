package com.angitq.toolbox.core.tools

import com.angitq.toolbox.core.archive.NativeArchiveBridge
import java.awt.Color
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.Collections
import java.util.Locale
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.imageio.ImageIO

/**
 * Dual-engine cached video thumbnail extractor for Windows Desktop File Manager:
 *  1. Persistent disk JPEG cache (`~/.angitq_toolbox/thumb_cache`) keyed by path + size + lastModified.
 *  2. Tier 1: Native Windows Shell Thumbnail Cache (`IShellItemImageFactory` with `SIIGBF_THUMBNAILONLY`)
 *     via `unrar-jni.dll` (< 2 ms for Explorer-cached MP4/MOV/WMV/AVI/MKV videos, zero process spawn).
 *  3. Tier 2: Bundled native `ffmpeg.exe` fast input-side keyframe seek (`-ss 1` -> fallback `-ss 0`),
 *     supporting 100% of video codecs/containers (MP4, MKV, AVI, MOV, WMV, FLV, WEBM, TS, RMVB, M4S, HEVC, AV1)
 *     with bounded concurrency (Semaphore) and strict per-video timeout.
 */
object VideoThumbnailEngine {

    val VIDEO_EXTENSIONS: Set<String> = setOf(
        "mp4", "mkv", "avi", "mov", "wmv", "flv", "webm", "m4v", "ts", "m4s",
        "rmvb", "3gp", "mpg", "mpeg", "mts", "m2ts", "f4v", "vob", "ogv", "asf", "divx"
    )

    private const val MAX_CACHE_FILES = 600
    private const val TRIM_CACHE_TARGET = 450
    private const val FFMPEG_TIMEOUT_MS = 6500L

    private val ffmpegSemaphore = Semaphore(3, true)
    private val cacheWriteCounter = AtomicInteger(0)

    private val failedKeys: MutableSet<String> = Collections.synchronizedSet(
        Collections.newSetFromMap(
            object : LinkedHashMap<String, Boolean>(128, 0.75f, true) {
                override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?): Boolean = size > 256
            }
        )
    )

    private val cacheDir: File by lazy {
        val home = System.getProperty("user.home", ".")
        File(home, ".angitq_toolbox/thumb_cache").apply { mkdirs() }
    }

    fun isVideoFile(file: File): Boolean =
        file.isFile && file.extension.lowercase(Locale.ROOT) in VIDEO_EXTENSIONS

    fun buildCacheKey(file: File): String =
        "${file.absolutePath}|${file.length()}|${file.lastModified()}"

    fun getCacheFile(file: File): File {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(buildCacheKey(file).toByteArray(Charsets.UTF_8))
        val hex = digest.joinToString("") { "%02x".format(it) }.take(32)
        return File(cacheDir, "$hex.jpg")
    }

    fun clearDiskCache() {
        failedKeys.clear()
        runCatching {
            cacheDir.listFiles()?.forEach { it.delete() }
        }
    }

    /**
     * Extracts a crisp video frame thumbnail as a [BufferedImage], scaled so its longest side <= [maxDim].
     */
    fun extractVideoThumbnail(
        file: File,
        maxDim: Int = 220,
        customFfmpegPath: String? = null
    ): BufferedImage? {
        if (!file.exists() || !file.isFile || file.length() <= 0L) return null

        val key = buildCacheKey(file)
        if (failedKeys.contains(key)) return null

        val diskCache = getCacheFile(file)
        if (diskCache.exists() && diskCache.length() > 128L) {
            val cached = runCatching { ImageIO.read(diskCache) }.getOrNull()
            if (cached != null && cached.width > 0 && cached.height > 0) {
                diskCache.setLastModified(System.currentTimeMillis())
                return scaleDownIfNeeded(cached, maxDim)
            }
        }

        // Tier 1: Native Win32 Shell Thumbnail (IShellItemImageFactory, SIIGBF_THUMBNAILONLY)
        val shellImg = extractViaWindowsShell(file, maxDim.coerceAtLeast(220))
        if (shellImg != null) {
            writeDiskCache(diskCache, shellImg)
            return scaleDownIfNeeded(shellImg, maxDim)
        }

        // Tier 2: Bundled native FFmpeg fast keyframe seek
        val ffmpegImg = extractViaFfmpeg(file, maxDim.coerceAtLeast(220), customFfmpegPath)
        if (ffmpegImg != null) {
            writeDiskCache(diskCache, ffmpegImg)
            return scaleDownIfNeeded(ffmpegImg, maxDim)
        }

        failedKeys.add(key)
        return null
    }

    internal fun extractViaWindowsShell(file: File, maxDim: Int): BufferedImage? {
        if (!NativeArchiveBridge.isNativeLoaded) return null
        val packed = runCatching {
            NativeArchiveBridge.extractWindowsShellThumbnailArgbNative(file.absolutePath, maxDim.coerceIn(64, 384))
        }.getOrNull() ?: return null

        if (packed.size < 3) return null
        val w = packed[0]
        val h = packed[1]
        if (w <= 0 || h <= 0 || packed.size < 2 + w * h) return null

        return runCatching {
            val img = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
            img.setRGB(0, 0, w, h, packed, 2, w)
            img
        }.getOrNull()
    }

    internal fun extractViaFfmpeg(
        file: File,
        maxDim: Int,
        customFfmpegPath: String? = null
    ): BufferedImage? {
        val ffmpeg = FfmpegLocator.findFfmpeg(
            customFfmpegPath ?: AppSettingsStore.getCustomFfmpegPath().ifBlank { null }
        ) ?: return null

        var acquired = false
        try {
            acquired = ffmpegSemaphore.tryAcquire(4, TimeUnit.SECONDS)
            if (!acquired) return null
            if (Thread.currentThread().isInterrupted) return null

            val targetMax = maxDim.coerceIn(96, 320)
            // First try fast keyframe seek at 1s (avoids black fade-in intro frames)
            val at1s = runFfmpegSingleFrame(ffmpeg, file, "00:00:01", targetMax)
            if (at1s != null) return at1s

            if (Thread.currentThread().isInterrupted) return null
            // Fallback for short clips (< 1s) or streams without keyframe seek table: frame at 0s
            return runFfmpegSingleFrame(ffmpeg, file, "00:00:00", targetMax)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            return null
        } finally {
            if (acquired) ffmpegSemaphore.release()
        }
    }

    private fun runFfmpegSingleFrame(
        ffmpegPath: String,
        file: File,
        seekTimestamp: String,
        maxDim: Int
    ): BufferedImage? {
        var process: Process? = null
        try {
            val scaleFilter = "scale='min($maxDim,iw)':'min($maxDim,ih)':force_original_aspect_ratio=decrease"
            val cmd = listOf(
                ffmpegPath,
                "-hide_banner",
                "-loglevel", "error",
                "-nostdin",
                "-ss", seekTimestamp,
                "-i", file.absolutePath,
                "-an", "-sn", "-dn",
                "-frames:v", "1",
                "-vf", scaleFilter,
                "-q:v", "4",
                "-f", "image2pipe",
                "-vcodec", "mjpeg",
                "pipe:1"
            )
            process = ProcessBuilder(cmd)
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start()

            val out = ByteArrayOutputStream(16384)
            val readerThread = Thread({
                runCatching {
                    process.inputStream.use { input ->
                        val buf = ByteArray(8192)
                        var total = 0
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            total += n
                            if (total > 2 * 1024 * 1024) break // safety cap: 2 MB max thumbnail frame
                            out.write(buf, 0, n)
                        }
                    }
                }
            }, "angitq-vthumb-reader").apply {
                isDaemon = true
                start()
            }

            val finished = process.waitFor(FFMPEG_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            if (!finished) {
                process.destroyForcibly()
                readerThread.join(300)
                return null
            }
            readerThread.join(1000)

            val bytes = out.toByteArray()
            if (bytes.size < 128) return null
            val img = ImageIO.read(bytes.inputStream()) ?: return null
            return if (img.width > 0 && img.height > 0) img else null
        } catch (_: InterruptedException) {
            process?.destroyForcibly()
            Thread.currentThread().interrupt()
            return null
        } catch (_: Throwable) {
            process?.destroyForcibly()
            return null
        } finally {
            if (process?.isAlive == true) {
                process.destroyForcibly()
            }
        }
    }

    private fun scaleDownIfNeeded(src: BufferedImage, maxDim: Int): BufferedImage {
        val maxSide = maxOf(src.width, src.height)
        if (maxSide <= maxDim) return src
        val scale = maxDim.toDouble() / maxSide.toDouble()
        val targetW = (src.width * scale).toInt().coerceAtLeast(1)
        val targetH = (src.height * scale).toInt().coerceAtLeast(1)
        val out = BufferedImage(targetW, targetH, BufferedImage.TYPE_INT_RGB)
        val g = out.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
        g.drawImage(src, 0, 0, targetW, targetH, Color.BLACK, null)
        g.dispose()
        return out
    }

    private fun writeDiskCache(target: File, image: BufferedImage) {
        runCatching {
            val rgbImage = if (image.type == BufferedImage.TYPE_INT_RGB) {
                image
            } else {
                BufferedImage(image.width, image.height, BufferedImage.TYPE_INT_RGB).also { dst ->
                    val g = dst.createGraphics()
                    g.drawImage(image, 0, 0, Color.BLACK, null)
                    g.dispose()
                }
            }
            val tmp = File(target.parentFile, "${target.name}.${Thread.currentThread().id}.tmp")
            if (ImageIO.write(rgbImage, "jpg", tmp)) {
                if (target.exists()) target.delete()
                if (!tmp.renameTo(target)) {
                    tmp.copyTo(target, overwrite = true)
                    tmp.delete()
                }
            } else {
                tmp.delete()
            }
            if (cacheWriteCounter.incrementAndGet() % 40 == 0) {
                pruneDiskCacheIfNeeded()
            }
        }
    }

    private fun pruneDiskCacheIfNeeded() {
        runCatching {
            val files = cacheDir.listFiles { f -> f.isFile && f.name.endsWith(".jpg") } ?: return
            if (files.size > MAX_CACHE_FILES) {
                files.sortBy { it.lastModified() }
                val toDelete = files.size - TRIM_CACHE_TARGET
                for (i in 0 until toDelete.coerceAtMost(files.size)) {
                    files[i].delete()
                }
            }
        }
    }
}
