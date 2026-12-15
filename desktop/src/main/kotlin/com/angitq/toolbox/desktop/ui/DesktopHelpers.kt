package com.angitq.toolbox.desktop.ui

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.angitq.toolbox.core.tools.AppSettingsStore
import com.angitq.toolbox.core.tools.VideoThumbnailEngine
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
import javax.swing.JFileChooser
import javax.swing.SwingUtilities
import javax.swing.filechooser.FileNameExtensionFilter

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

    fun loadImageBitmapFromBytes(bytes: ByteArray): ImageBitmap? = runCatching {
        ImageIO.read(bytes.inputStream())?.toComposeImageBitmap()
    }.getOrNull()

    fun copyToClipboard(text: String) {
        runCatching {
            Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text), null)
        }
    }

    fun pickFiles(
        title: String = "选择文件",
        multiSelect: Boolean = true,
        directoriesOnly: Boolean = false,
        initialDir: File? = null,
        filterDesc: String? = null,
        extensions: List<String> = emptyList()
    ): List<File> {
        var result: List<File> = emptyList()
        val task = Runnable {
            val chooser = JFileChooser(initialDir ?: File(System.getProperty("user.home", "."))).apply {
                dialogTitle = title
                isMultiSelectionEnabled = multiSelect
                fileSelectionMode = if (directoriesOnly) JFileChooser.DIRECTORIES_ONLY else JFileChooser.FILES_AND_DIRECTORIES
                if (!directoriesOnly && filterDesc != null && extensions.isNotEmpty()) {
                    fileFilter = FileNameExtensionFilter(filterDesc, *extensions.toTypedArray())
                }
            }
            if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) {
                result = if (multiSelect) chooser.selectedFiles.toList() else listOfNotNull(chooser.selectedFile)
            }
        }
        if (SwingUtilities.isEventDispatchThread()) task.run() else SwingUtilities.invokeAndWait(task)
        return result
    }

    fun pickSingleFile(
        title: String = "选择文件",
        initialDir: File? = null,
        filterDesc: String? = null,
        extensions: List<String> = emptyList()
    ): File? = pickFiles(title, multiSelect = false, directoriesOnly = false, initialDir, filterDesc, extensions).firstOrNull()

    fun pickMultipleFiles(
        title: String = "选择文件",
        initialDir: File? = null,
        allowDirectories: Boolean = false,
        filterDesc: String? = null,
        extensions: List<String> = emptyList()
    ): List<File> {
        var result: List<File> = emptyList()
        val task = Runnable {
            val chooser = JFileChooser(initialDir ?: File(System.getProperty("user.home", "."))).apply {
                dialogTitle = title
                isMultiSelectionEnabled = true
                fileSelectionMode = if (allowDirectories) JFileChooser.FILES_AND_DIRECTORIES else JFileChooser.FILES_ONLY
                if (!allowDirectories && filterDesc != null && extensions.isNotEmpty()) {
                    fileFilter = FileNameExtensionFilter(filterDesc, *extensions.toTypedArray())
                }
            }
            if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) {
                result = chooser.selectedFiles.toList()
            }
        }
        if (SwingUtilities.isEventDispatchThread()) task.run() else SwingUtilities.invokeAndWait(task)
        return result
    }

    fun pickSaveFile(title: String = "保存文件", defaultFile: File? = null): File? {
        var result: File? = null
        val task = Runnable {
            val chooser = JFileChooser(defaultFile?.parentFile ?: File(System.getProperty("user.home", "."))).apply {
                dialogTitle = title
                if (defaultFile != null) selectedFile = defaultFile
            }
            if (chooser.showSaveDialog(null) == JFileChooser.APPROVE_OPTION) {
                result = chooser.selectedFile
            }
        }
        if (SwingUtilities.isEventDispatchThread()) task.run() else SwingUtilities.invokeAndWait(task)
        return result
    }

    fun openInSystemExplorer(file: File) = revealInExplorer(file)

    fun pickDirectory(title: String = "选择文件夹", initialDir: File? = null): File? =
        pickFiles(title, multiSelect = false, directoriesOnly = true, initialDir).firstOrNull()

    fun openWithSystemDefault(file: File): Boolean {
        return runCatching {
            if (Desktop.isDesktopSupported()) {
                Desktop.getDesktop().open(file)
                true
            } else false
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
