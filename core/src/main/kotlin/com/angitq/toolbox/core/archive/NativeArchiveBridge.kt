package com.angitq.toolbox.core.archive

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

data class ArchivePreviewEntry(
    val name: String,
    val size: Long,
    val isDirectory: Boolean
)

/**
 * JNI Bridge to the bundled native C++ library (`unrar-jni.dll` on Windows / `libunrar-jni.so` on Linux)
 * containing 7-Zip 26.06 + bit7z 4.1.0 + UnRAR 7.30 Final + LegacyEncoding (GBK/GB18030/Big5) + Win32 HiDPI Icon Extractor.
 *
 * Gracefully degrades to pure-JVM engines (Zip4j 2.12.0 + java.util.zip) when the native library
 * is not present (e.g., running JVM unit tests on a Linux host without native build).
 */
object NativeArchiveBridge {
    private val isWindows: Boolean = System.getProperty("os.name", "").lowercase().contains("win")
    private val isArm64: Boolean = System.getProperty("os.arch", "").lowercase().let {
        it.contains("aarch64") || it.contains("arm64")
    }
    private val windowsArchFolder: String = if (isArm64) "windows-arm64" else "windows-x64"
    private val nativeLibFileName: String = if (isWindows) "unrar-jni.dll" else "libunrar-jni.so"

    @Volatile
    var isNativeLoaded: Boolean = false
        private set

    @Volatile
    var loadedLibraryPath: String = ""
        private set

    @Volatile
    var loadFailureReason: String? = null
        private set

    init {
        loadNativeLibrary()
    }

    @Synchronized
    fun loadNativeLibrary(): Boolean {
        if (isNativeLoaded) return true

        val candidates = buildList {
            // 1. Compose Desktop jpackage resources directory
            System.getProperty("compose.application.resources.dir")?.takeIf { it.isNotBlank() }?.let { dir ->
                add(File(dir, nativeLibFileName))
            }
            // 2. Application working directory & local native/resources folders
            val userDir = File(System.getProperty("user.dir", "."))
            add(File(userDir, nativeLibFileName))
            add(File(userDir, "resources/$windowsArchFolder/$nativeLibFileName"))
            add(File(userDir, "desktop/resources/$windowsArchFolder/$nativeLibFileName"))
            add(File(userDir, "../desktop/resources/$windowsArchFolder/$nativeLibFileName"))
            add(File(userDir, "native/build/Release/$nativeLibFileName"))
            add(File(userDir, "native/build/$nativeLibFileName"))
            // 3. Adjacent to JAR / executable location
            try {
                val codeSource = NativeArchiveBridge::class.java.protectionDomain?.codeSource?.location?.toURI()
                if (codeSource != null) {
                    val loc = File(codeSource)
                    val baseDir = if (loc.isFile) loc.parentFile else loc
                    if (baseDir != null) {
                        add(File(baseDir, nativeLibFileName))
                        add(File(baseDir, "resources/$nativeLibFileName"))
                    }
                }
            } catch (_: Throwable) {
            }
        }

        for (candidate in candidates) {
            if (candidate.exists() && candidate.isFile) {
                try {
                    System.load(candidate.absolutePath)
                    loadedLibraryPath = candidate.absolutePath
                    isNativeLoaded = true
                    loadFailureReason = null
                    return true
                } catch (e: Throwable) {
                    loadFailureReason = e.message
                }
            }
        }

        // 4. Fallback: extract from classpath resource if packaged into JAR
        try {
            val stream = NativeArchiveBridge::class.java.getResourceAsStream("/native/$nativeLibFileName")
                ?: NativeArchiveBridge::class.java.getResourceAsStream("/$nativeLibFileName")
            if (stream != null) {
                val tempDir = Files.createTempDirectory("angitq-native-").toFile()
                tempDir.deleteOnExit()
                val extracted = File(tempDir, nativeLibFileName)
                extracted.deleteOnExit()
                stream.use { Files.copy(it, extracted.toPath(), StandardCopyOption.REPLACE_EXISTING) }
                System.load(extracted.absolutePath)
                loadedLibraryPath = extracted.absolutePath
                isNativeLoaded = true
                loadFailureReason = null
                return true
            }
        } catch (e: Throwable) {
            loadFailureReason = e.message
        }

        // 5. System java.library.path
        try {
            System.loadLibrary("unrar-jni")
            loadedLibraryPath = nativeLibFileName
            isNativeLoaded = true
            loadFailureReason = null
            return true
        } catch (e: Throwable) {
            loadFailureReason = e.message ?: "未找到原生引擎 $nativeLibFileName"
        }

        return false
    }

    fun get7zVersion(): String = if (isNativeLoaded) runCatching { get7zVersionNative() }.getOrDefault("26.06") else "未加载 (需编译 unrar-jni.dll)"
    fun getBit7zVersion(): String = if (isNativeLoaded) runCatching { getBit7zVersionNative() }.getOrDefault("4.1.0") else "未加载"
    fun getUnrarVersion(): String = if (isNativeLoaded) runCatching { getUnrarVersionNative() }.getOrDefault("7.30") else "未加载"

    external fun setZipCodePageNative(codePage: Int)
    external fun getBit7zVersionNative(): String
    external fun get7zVersionNative(): String
    external fun getUnrarVersionNative(): String

    external fun decompressNativeWithCodePage(
        libPath: String,
        archivePath: String,
        destDir: String,
        password: String,
        formatName: String,
        codePage: Int,
        onProgress: ((Float, String) -> Unit)?
    ): Boolean

    external fun compressNative(
        libPath: String,
        sourcePaths: Array<String>,
        destPath: String,
        password: String,
        level: Int,
        dictSize: Int,
        solid: Boolean,
        formatName: String,
        volumeSize: Long,
        methodAlgo: String,
        onProgress: ((Float, String) -> Unit)?
    ): Boolean

    external fun listArchiveEntriesNativeWithCodePage(
        libPath: String,
        archivePath: String,
        password: String,
        formatName: String,
        codePage: Int
    ): ArrayList<ArchivePreviewEntry>

    external fun verifyArchivePasswordMultiVolumeNative(
        libPath: String,
        partPaths: Array<String>,
        password: String,
        formatName: String,
        codePage: Int
    ): Int

    external fun decompressMultiVolumeNativeWithCodePage(
        libPath: String,
        partPaths: Array<String>,
        destDir: String,
        password: String,
        formatName: String,
        codePage: Int,
        onProgress: ((Float, String) -> Unit)?
    ): Boolean

    external fun listArchiveEntriesMultiVolumeNativeWithCodePage(
        libPath: String,
        partPaths: Array<String>,
        password: String,
        formatName: String,
        codePage: Int
    ): ArrayList<ArchivePreviewEntry>

    external fun is7zEncryptedNative(
        libPath: String,
        archivePath: String,
        formatName: String
    ): Boolean

    external fun isRarEncryptedNativeAt(archivePath: String, startOffset: Long): Boolean

    external fun listRarEntriesNativeAt(
        archivePath: String,
        password: String,
        startOffset: Long
    ): ArrayList<ArchivePreviewEntry>

    external fun extractRarNativeWithCode(
        archivePath: String,
        destDir: String,
        password: String,
        startOffset: Long,
        onProgress: ((Float, String) -> Unit)?
    ): Int

    /**
     * Extracts crisp high-DPI 32-bit ARGB icon pixels (size x size) from Windows .exe/.dll/.ico via Win32 API.
     */
    external fun extractWindowsIconArgbNative(
        filePath: String,
        iconIndex: Int,
        size: Int
    ): IntArray?

    /**
     * Extracts a real Windows Shell cached/generated thumbnail (SIIGBF_THUMBNAILONLY) via IShellItemImageFactory.
     * Returned IntArray layout: [width, height, argb0, argb1, ...] or null if no native thumbnail is available.
     */
    external fun extractWindowsShellThumbnailArgbNative(
        filePath: String,
        maxSize: Int
    ): IntArray?

    /**
     * Launches a file or installer via Windows ShellExecuteExW (supports .exe/.msi UAC elevation & Unicode paths).
     * Returns 1 on success, 2 if cancelled by user (e.g. UAC dismissed), 0 on failure.
     */
    external fun shellExecuteOpenNative(
        filePath: String,
        workingDir: String?
    ): Int

    /**
     * Queries Windows dark theme setting via Win32 RegGetValueW (<0.05ms, zero subprocess spawn).
     * Returns 1 for dark mode, 0 for light mode, -1 if unavailable.
     */
    external fun isWindowsDarkModeNative(): Int
}
