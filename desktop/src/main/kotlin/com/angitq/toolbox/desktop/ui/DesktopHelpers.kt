package com.angitq.toolbox.desktop.ui

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.angitq.toolbox.core.archive.FileDetector
import com.angitq.toolbox.core.archive.NativeArchiveBridge
import com.angitq.toolbox.core.tools.AppSettingsStore
import com.angitq.toolbox.core.tools.ApkAnalyzerEngine
import com.angitq.toolbox.core.tools.VideoThumbnailEngine
import com.angitq.toolbox.core.tools.WindowsAppManagerEngine
import org.jetbrains.skia.Image as SkiaImage
import java.awt.Desktop
import java.awt.GraphicsEnvironment
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.awt.dnd.DnDConstants
import java.awt.dnd.DropTarget
import java.awt.dnd.DropTargetAdapter
import java.awt.dnd.DropTargetDropEvent
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.imageio.ImageIO

object DesktopHelpers {
    /**
     * Computes an adaptive startup window size that fits the current display's usable bounds
     * (accounting for Windows taskbar & HiDPI scale) and restores the user's saved window size if valid.
     */
    fun computeAdaptiveStartupWindowSize(): DpSize {
        return runCatching {
            val ge = GraphicsEnvironment.getLocalGraphicsEnvironment()
            val maxBounds = ge.maximumWindowBounds
            // In Java 21 on Windows HiDPI, maximumWindowBounds is already in logical device-independent units (dp-equivalent).
            val usableW = maxBounds.width.coerceAtLeast(800)
            val usableH = maxBounds.height.coerceAtLeast(600)

            val saved = AppSettingsStore.getSavedWindowSize()
            if (saved != null) {
                val w = saved.first.coerceIn(760, (usableW - 16).coerceAtLeast(760))
                val h = saved.second.coerceIn(520, (usableH - 16).coerceAtLeast(520))
                DpSize(w.dp, h.dp)
            } else {
                val targetW = (usableW * 0.86f).toInt().coerceIn(820, minOf(1360, usableW - 24).coerceAtLeast(820))
                val targetH = (usableH * 0.86f).toInt().coerceIn(560, minOf(860, usableH - 24).coerceAtLeast(560))
                DpSize(targetW.dp, targetH.dp)
            }
        }.getOrElse {
            DpSize(1120.dp, 720.dp)
        }
    }


    val isWindows: Boolean = System.getProperty("os.name", "").lowercase(Locale.ROOT).contains("win")
    private val DATE_FMT = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT)

    fun formatDateTime(millis: Long): String = synchronized(DATE_FMT) { DATE_FMT.format(Date(millis)) }

    fun detectSystemDarkMode(): Boolean {
        if (!isWindows) return false
        // Fast path: native Win32 RegGetValueW (<0.05ms, zero subprocess creation)
        if (NativeArchiveBridge.isNativeLoaded) {
            val nativeRes = runCatching { NativeArchiveBridge.isWindowsDarkModeNative() }.getOrDefault(-1)
            if (nativeRes == 1) return true
            if (nativeRes == 0) return false
        }
        return runCatching {
            val p = ProcessBuilder(
                "reg", "query",
                "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Themes\\Personalize",
                "/v", "AppsUseLightTheme"
            ).redirectErrorStream(true).start()
            val out = p.inputStream.bufferedReader().readText()
            p.waitFor()
            out.contains("0x0")
        }.getOrDefault(false)
    }

    fun getQuickAccessDirs(): List<Pair<String, File>> {
        val home = File(System.getProperty("user.home", "."))
        val candidates = listOf(
            "桌面" to File(home, "Desktop"),
            "下载" to File(home, "Downloads"),
            "文档" to File(home, "Documents"),
            "图片" to File(home, "Pictures"),
            "视频" to File(home, "Videos"),
            "音乐" to File(home, "Music"),
            "用户主目录" to home
        )
        return candidates.filter { it.second.exists() && it.second.isDirectory }
    }

    fun getSystemDrives(): List<File> =
        File.listRoots()?.filter { it.exists() }?.sortedBy { it.absolutePath } ?: listOf(File(System.getProperty("user.home", ".")))

    fun isImageFile(file: File): Boolean =
        file.isFile && file.extension.lowercase(Locale.ROOT) in setOf("png", "jpg", "jpeg", "bmp", "gif", "webp")

    fun isVideoFile(file: File): Boolean = VideoThumbnailEngine.isVideoFile(file)

    fun isAudioFile(file: File): Boolean =
        file.isFile && file.extension.lowercase(Locale.ROOT) in setOf("mp3", "flac", "wav", "aac", "m4a", "ogg", "opus", "wma")

    fun isTextFile(file: File): Boolean =
        file.isFile && file.extension.lowercase(Locale.ROOT) in setOf("txt", "log", "json", "xml", "yml", "yaml", "md", "ini", "cfg", "properties", "csv", "kt", "java", "cpp", "h", "py", "js", "ts", "html", "css", "bat", "ps1", "sh")

    fun isApkFile(file: File): Boolean =
        file.isFile && file.extension.lowercase(Locale.ROOT) in setOf("apk", "apks", "xapk", "apkm")

    fun isApkFileName(name: String): Boolean =
        name.substringAfterLast('.', "").lowercase(Locale.ROOT) in setOf("apk", "apks", "xapk", "apkm")

    fun isWindowsExecutableFile(file: File): Boolean =
        file.isFile && file.extension.lowercase(Locale.ROOT) == "exe"

    fun isWindowsLaunchableInstallerOrApp(file: File): Boolean =
        file.isFile && file.extension.lowercase(Locale.ROOT) in setOf("exe", "msi", "lnk", "com", "scr")

    fun isOfficeDocumentFile(file: File): Boolean =
        file.isFile && file.extension.lowercase(Locale.ROOT) in FileDetector.OFFICE_DOCUMENT_EXTS

    fun isWindowsIconSourceFile(file: File): Boolean =
        file.isFile && file.extension.lowercase(Locale.ROOT) in setOf("exe", "ico", "lnk")

    fun isWindowsExecutableName(name: String): Boolean =
        name.substringAfterLast('.', "").lowercase(Locale.ROOT) == "exe"

    fun loadImageBitmap(file: File): ImageBitmap? = runCatching {
        ImageIO.read(file)?.toComposeImageBitmap()
    }.getOrNull()

    private val thumbMemoryCache: MutableMap<String, ImageBitmap> =
        java.util.Collections.synchronizedMap(
            object : LinkedHashMap<String, ImageBitmap>(256, 0.75f, true) {
                override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ImageBitmap>?): Boolean = size > 320
            }
        )

    private fun thumbCacheKey(file: File, maxDim: Int): String =
        "${file.absolutePath}|${file.length()}|${file.lastModified()}|$maxDim"

    fun getCachedThumbnail(file: File, maxDim: Int): ImageBitmap? =
        thumbMemoryCache[thumbCacheKey(file, maxDim)]

    fun loadThumbnailBitmap(file: File, maxDim: Int = 144): ImageBitmap? {
        val key = thumbCacheKey(file, maxDim)
        thumbMemoryCache[key]?.let { return it }
        val bmp = runCatching {
            val src = ImageIO.read(file) ?: return@runCatching null
            val maxSide = maxOf(src.width, src.height)
            if (maxSide <= maxDim) return@runCatching src.toComposeImageBitmap()
            val scale = maxDim.toDouble() / maxSide.toDouble()
            val targetW = (src.width * scale).toInt().coerceAtLeast(1)
            val targetH = (src.height * scale).toInt().coerceAtLeast(1)
            var current = src
            var w = src.width
            var h = src.height
            while (w / 2 >= targetW && h / 2 >= targetH) {
                w = (w / 2).coerceAtLeast(targetW)
                h = (h / 2).coerceAtLeast(targetH)
                val tmp = java.awt.image.BufferedImage(w, h, java.awt.image.BufferedImage.TYPE_INT_ARGB)
                val g = tmp.createGraphics()
                g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BICUBIC)
                g.setRenderingHint(java.awt.RenderingHints.KEY_RENDERING, java.awt.RenderingHints.VALUE_RENDER_QUALITY)
                g.drawImage(current, 0, 0, w, h, null)
                g.dispose()
                current = tmp
            }
            val out = java.awt.image.BufferedImage(targetW, targetH, java.awt.image.BufferedImage.TYPE_INT_ARGB)
            val g = out.createGraphics()
            g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BICUBIC)
            g.setRenderingHint(java.awt.RenderingHints.KEY_RENDERING, java.awt.RenderingHints.VALUE_RENDER_QUALITY)
            g.drawImage(current, 0, 0, targetW, targetH, null)
            g.dispose()
            out.toComposeImageBitmap()
        }.getOrNull()
        if (bmp != null) thumbMemoryCache[key] = bmp
        return bmp
    }

    fun loadVideoThumbnailBitmap(file: File, maxDim: Int = 180): ImageBitmap? {
        val key = thumbCacheKey(file, maxDim)
        thumbMemoryCache[key]?.let { return it }
        val bmp = runCatching {
            VideoThumbnailEngine.extractVideoThumbnail(file, maxDim = maxDim)?.toComposeImageBitmap()
        }.getOrNull()
        if (bmp != null) thumbMemoryCache[key] = bmp
        return bmp
    }

    private val iconMissCache: MutableMap<String, Boolean> =
        java.util.Collections.synchronizedMap(
            object : LinkedHashMap<String, Boolean>(256, 0.75f, true) {
                override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?): Boolean = size > 512
            }
        )

    private fun winExeCacheKey(file: File, size: Int): String =
        "winexe|${file.absolutePath}|${file.length()}|${file.lastModified()}|$size"

    private fun apkIconCacheKey(file: File): String =
        "apkicon|${file.absolutePath}|${file.length()}|${file.lastModified()}"

    fun getCachedWindowsExeIcon(file: File, size: Int = 96): ImageBitmap? =
        thumbMemoryCache[winExeCacheKey(file, size)]

    fun isWindowsExeIconKnownMissing(file: File, size: Int = 96): Boolean =
        iconMissCache.containsKey(winExeCacheKey(file, size))

    fun loadWindowsExecutableIconBitmap(file: File, size: Int = 96): ImageBitmap? {
        if (!file.exists() || !file.isFile) return null
        val key = winExeCacheKey(file, size)
        thumbMemoryCache[key]?.let { return it }
        if (iconMissCache.containsKey(key)) return null
        val bmp = runCatching {
            WindowsAppManagerEngine.extractIconFromFile(file, 0, size)?.toComposeImageBitmap()
        }.getOrNull()
        if (bmp != null) {
            thumbMemoryCache[key] = bmp
        } else {
            iconMissCache[key] = true
        }
        return bmp
    }

    fun getCachedApkIcon(file: File): ImageBitmap? =
        thumbMemoryCache[apkIconCacheKey(file)]

    fun isApkIconKnownMissing(file: File): Boolean =
        iconMissCache.containsKey(apkIconCacheKey(file))

    fun loadApkIconBitmap(file: File): ImageBitmap? {
        if (!file.exists() || !file.isFile) return null
        val key = apkIconCacheKey(file)
        thumbMemoryCache[key]?.let { return it }
        if (iconMissCache.containsKey(key)) return null
        val bmp = runCatching {
            val bytes = ApkAnalyzerEngine.extractApkIconBytes(file) ?: return@runCatching null
            loadImageBitmapFromBytes(bytes)
        }.getOrNull()
        if (bmp != null) {
            thumbMemoryCache[key] = bmp
        } else {
            iconMissCache[key] = true
        }
        return bmp
    }

    fun loadImageBitmapFromBytes(bytes: ByteArray): ImageBitmap? {
        if (bytes.isEmpty()) return null
        // Skia natively decodes PNG, WebP, JPEG, GIF, and BMP (crucial for modern Android .webp APK icons)
        val skiaBmp = runCatching {
            SkiaImage.makeFromEncoded(bytes).toComposeImageBitmap()
        }.getOrNull()
        if (skiaBmp != null) return skiaBmp
        return runCatching {
            ImageIO.read(bytes.inputStream())?.toComposeImageBitmap()
        }.getOrNull()
    }

    fun copyToClipboard(text: String) {
        runCatching {
            Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text), null)
        }
    }

    fun openInSystemExplorer(file: File) = revealInExplorer(file)

    private fun escapePowerShellSingleQuoted(value: String): String =
        value.replace("'", "''")

    private fun launchViaPowerShellStartProcess(file: File): Boolean {
        return runCatching {
            val sysRoot = System.getenv("SystemRoot") ?: "C:\\Windows"
            val psExe = File(sysRoot, "System32\\WindowsPowerShell\\v1.0\\powershell.exe")
                .takeIf { it.exists() }?.absolutePath ?: "powershell.exe"
            val escapedFile = escapePowerShellSingleQuoted(file.absolutePath)
            val parent = file.parentFile?.takeIf { it.exists() && it.isDirectory }
            val cmd = if (parent != null) {
                val escapedDir = escapePowerShellSingleQuoted(parent.absolutePath)
                "Start-Process -FilePath '$escapedFile' -WorkingDirectory '$escapedDir'"
            } else {
                "Start-Process -FilePath '$escapedFile'"
            }
            val pb = ProcessBuilder(
                psExe, "-NoProfile", "-NonInteractive", "-WindowStyle", "Hidden", "-Command", cmd
            )
            if (parent != null) pb.directory(parent)
            pb.start()
            true
        }.getOrDefault(false)
    }

    /**
     * Launches a Windows executable/installer (.exe/.msi/.lnk/.com/.scr) using Win32 ShellExecuteExW
     * (identical to Windows Explorer double-click, supporting UAC elevation prompts and Unicode paths),
     * with automatic explorer.exe / PowerShell Start-Process fallback.
     * Returns:
     *   1 -> launched successfully
     *   2 -> user cancelled UAC prompt
     *   0 -> launch failed
     */
    fun launchWindowsExecutableStatus(file: File): Int {
        if (!file.exists() || !file.isFile) return 0
        if (isWindows) {
            if (NativeArchiveBridge.isNativeLoaded) {
                val nativeResult = runCatching {
                    NativeArchiveBridge.shellExecuteOpenNative(
                        file.absolutePath,
                        file.parentFile?.absolutePath
                    )
                }.getOrDefault(0)
                if (nativeResult == 1 || nativeResult == 2) return nativeResult
            }
            // Pure-JVM Windows fallback: explorer.exe handles UAC & Unicode cleanly when path has no commas;
            // otherwise use PowerShell Start-Process (which calls ShellExecuteExW directly).
            if (!file.absolutePath.contains(',')) {
                val explorerOk = runCatching {
                    val pb = ProcessBuilder("explorer.exe", file.absolutePath)
                    file.parentFile?.takeIf { it.exists() && it.isDirectory }?.let { pb.directory(it) }
                    pb.start()
                    true
                }.getOrDefault(false)
                if (explorerOk) return 1
            }
            if (launchViaPowerShellStartProcess(file)) return 1
        }
        val desktopOk = runCatching {
            if (Desktop.isDesktopSupported()) {
                Desktop.getDesktop().open(file)
                true
            } else false
        }.getOrDefault(false)
        return if (desktopOk) 1 else 0
    }

    fun openWithSystemDefault(file: File): Boolean {
        if (!file.exists()) return false
        if (isWindows && file.isFile && isWindowsLaunchableInstallerOrApp(file)) {
            return launchWindowsExecutableStatus(file) != 0
        }
        if (isWindows && file.isFile && NativeArchiveBridge.isNativeLoaded) {
            val nativeRes = runCatching {
                NativeArchiveBridge.shellExecuteOpenNative(
                    file.absolutePath,
                    file.parentFile?.absolutePath
                )
            }.getOrDefault(0)
            if (nativeRes == 1 || nativeRes == 2) return true
        }
        val desktopOk = runCatching {
            if (Desktop.isDesktopSupported()) {
                Desktop.getDesktop().open(file)
                true
            } else false
        }.getOrDefault(false)
        if (desktopOk) return true
        if (isWindows && file.isFile) {
            if (!file.absolutePath.contains(',')) {
                val explorerOk = runCatching {
                    ProcessBuilder("explorer.exe", file.absolutePath).start()
                    true
                }.getOrDefault(false)
                if (explorerOk) return true
            }
            return launchViaPowerShellStartProcess(file)
        }
        return false
    }

    /**
     * Opens an Office document whose filename currently carries a disguised/mismatched extension (e.g. report.zip
     * that is actually a Word .docx) by materializing a clean temporary copy with the real Office extension
     * and handing it to Windows default Office application, without modifying the original file.
     */
    fun openOfficeDocumentWithRealExtension(file: File, realOfficeExt: String): Boolean {
        if (!file.exists() || !file.isFile) return false
        val cleanExt = realOfficeExt.lowercase(Locale.ROOT).trimStart('.')
        if (cleanExt.isEmpty()) return openWithSystemDefault(file)
        if (file.extension.equals(cleanExt, ignoreCase = true)) {
            return openWithSystemDefault(file)
        }
        return runCatching {
            val previewDir = File(System.getProperty("java.io.tmpdir"), "angitq_office_preview")
            if (!previewDir.exists()) previewDir.mkdirs()
            // Clean up stale preview files older than 24h (best effort)
            val cutoff = System.currentTimeMillis() - 24L * 3600L * 1000L
            previewDir.listFiles()?.forEach { old ->
                if (old.isFile && old.lastModified() < cutoff) runCatching { old.delete() }
            }
            val baseStem = file.nameWithoutExtension
                .replace(Regex("[\\\\/:*?\"<>|]"), "_")
                .ifBlank { "office_document" }
                .take(80)
            val hashSuffix = (file.absolutePath.hashCode() and 0xFFFF).toString(16)
            val previewFile = File(previewDir, "${baseStem}_${hashSuffix}.$cleanExt")
            file.copyTo(previewFile, overwrite = true)
            openWithSystemDefault(previewFile)
        }.getOrDefault(false)
    }

    fun revealInExplorer(file: File) {
        runCatching {
            if (isWindows) {
                if (file.isFile) {
                    ProcessBuilder("explorer.exe", "/select,${file.absolutePath}").start()
                } else {
                    ProcessBuilder("explorer.exe", file.absolutePath).start()
                }
            } else if (Desktop.isDesktopSupported()) {
                Desktop.getDesktop().open(if (file.isDirectory) file else file.parentFile)
            }
        }
    }

    fun installGlobalFileDropTarget(
        window: java.awt.Window,
        onFilesDropped: (List<File>) -> Unit
    ) {
        DropTarget(window, DnDConstants.ACTION_COPY, object : DropTargetAdapter() {
            override fun drop(event: DropTargetDropEvent) {
                try {
                    event.acceptDrop(DnDConstants.ACTION_COPY)
                    val transferable = event.transferable
                    if (transferable.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) {
                        @Suppress("UNCHECKED_CAST")
                        val dropped = transferable.getTransferData(DataFlavor.javaFileListFlavor) as? List<File>
                        if (!dropped.isNullOrEmpty()) {
                            onFilesDropped(dropped)
                        }
                    }
                    event.dropComplete(true)
                } catch (_: Throwable) {
                    event.dropComplete(false)
                }
            }
        }, true)
    }
}
