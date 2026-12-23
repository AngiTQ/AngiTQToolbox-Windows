package com.angitq.toolbox.core.tools

import java.awt.Desktop
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.charset.Charset
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale
import java.util.Properties

enum class ConflictStrategy(val label: String) {
    ASK("逐个询问"),
    OVERWRITE("覆盖目标"),
    SKIP("跳过冲突"),
    RENAME("自动重命名")
}

data class ConflictCheckResult(
    val conflictNames: List<String>,
    val totalConflicts: Int,
    val hasSamePathConflict: Boolean = false
) {
    val hasConflicts: Boolean get() = totalConflicts > 0
}

data class MergeStats(
    val movedCount: Int,
    val skippedCount: Int,
    val renamedCount: Int
)

sealed class UndoRecord(val label: String) {
    data class Rename(val oldPath: String, val newPath: String) : UndoRecord("重命名: ${File(newPath).name}")
    data class BatchRename(val pairs: List<CompletedRenamePair>) : UndoRecord("批量重命名 (${pairs.size} 项)")
    data class Move(val pairs: List<Pair<String, String>>) : UndoRecord("移动 (${pairs.size} 项)")
}

object DesktopUndoManager {
    private val stack = ArrayDeque<UndoRecord>()
    private const val MAX_SIZE = 40

    @Synchronized
    fun push(record: UndoRecord) {
        if (stack.size >= MAX_SIZE) stack.removeFirst()
        stack.addLast(record)
    }

    @Synchronized
    fun peekLabel(): String? = stack.lastOrNull()?.label

    @Synchronized
    fun size(): Int = stack.size

    @Synchronized
    fun undoLast(): String? {
        val rec = stack.removeLastOrNull() ?: return null
        return when (rec) {
            is UndoRecord.Rename -> {
                val cur = File(rec.newPath)
                val old = File(rec.oldPath)
                if (cur.exists() && !old.exists() && cur.renameTo(old)) "已撤销重命名 -> ${old.name}"
                else "无法撤销重命名（目标已变化）"
            }
            is UndoRecord.BatchRename -> {
                val n = BatchRenameEngine.undo(rec.pairs)
                "已撤销批量重命名，恢复 $n 项"
            }
            is UndoRecord.Move -> {
                var n = 0
                for ((orig, dest) in rec.pairs.reversed()) {
                    val c = File(dest)
                    val o = File(orig)
                    if (c.exists() && !o.exists()) {
                        o.parentFile?.mkdirs()
                        if (runCatching { Files.move(c.toPath(), o.toPath()) }.isSuccess) n++
                    }
                }
                "已撤销移动，恢复 $n 项"
            }

        }
    }
}

object AppSettingsStore {
    private val configDir: File by lazy {
        val appData = System.getenv("APPDATA")?.takeIf { it.isNotBlank() }
            ?: System.getProperty("user.home", ".")
        File(appData, "AngiTQToolbox").apply { mkdirs() }
    }
    private val configFile: File get() = File(configDir, "settings.properties")
    private val propsLock = Any()

    @Volatile
    private var cachedProps: Properties? = null

    private fun loadProps(): Properties {
        cachedProps?.let { existing ->
            return Properties().apply { putAll(existing) }
        }
        synchronized(propsLock) {
            cachedProps?.let { existing ->
                return Properties().apply { putAll(existing) }
            }
            val p = Properties()
            if (configFile.exists()) {
                runCatching { FileInputStream(configFile).use { p.load(it) } }
            }
            cachedProps = p
            return Properties().apply { putAll(p) }
        }
    }

    private fun saveProps(p: Properties) {
        synchronized(propsLock) {
            val copy = Properties().apply { putAll(p) }
            cachedProps = copy
            runCatching { FileOutputStream(configFile).use { copy.store(it, "AngiTQToolbox Desktop Settings") } }
        }
    }

    fun getCachedSystemDarkMode(): Boolean = loadProps().getProperty("last_sys_dark", "false").toBoolean()

    fun setCachedSystemDarkMode(dark: Boolean) {
        val p = loadProps()
        if (p.getProperty("last_sys_dark", "false").toBoolean() == dark && p.containsKey("last_sys_dark")) return
        p.setProperty("last_sys_dark", dark.toString())
        saveProps(p)
    }

    // 0 = System, 1 = Light, 2 = Dark
    fun getThemeMode(): Int = loadProps().getProperty("theme_mode", "0").toIntOrNull() ?: 0
    fun setThemeMode(mode: Int) {
        val p = loadProps()
        p.setProperty("theme_mode", mode.toString())
        saveProps(p)
    }

    fun isGridView(): Boolean = loadProps().getProperty("grid_view", "false").toBoolean()
    fun setGridView(grid: Boolean) {
        val p = loadProps()
        p.setProperty("grid_view", grid.toString())
        saveProps(p)
    }

    fun isShowHidden(): Boolean = loadProps().getProperty("show_hidden", "false").toBoolean()
    fun setShowHidden(show: Boolean) {
        val p = loadProps()
        p.setProperty("show_hidden", show.toString())
        saveProps(p)
    }

    fun isRememberPassword(): Boolean = loadProps().getProperty("remember_pwd", "false").toBoolean()
    fun getSavedPassword(): String = loadProps().getProperty("saved_pwd", "")
    fun setPasswordMemory(remember: Boolean, password: String) {
        val p = loadProps()
        p.setProperty("remember_pwd", remember.toString())
        p.setProperty("saved_pwd", if (remember) password else "")
        saveProps(p)
    }

    // ---- Android-synced Decompress Password Memory & Saved Common Password Book ----
    private fun encryptPwdEntry(plain: String): String {
        return try {
            val key = javax.crypto.spec.SecretKeySpec("ANGITQ_WIN_PWD16".toByteArray(Charsets.UTF_8), "AES")
            val cipher = javax.crypto.Cipher.getInstance("AES/ECB/PKCS5Padding")
            cipher.init(javax.crypto.Cipher.ENCRYPT_MODE, key)
            val enc = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
            "ENC:" + java.util.Base64.getEncoder().encodeToString(enc)
        } catch (_: Throwable) {
            "B64:" + java.util.Base64.getEncoder().encodeToString(plain.toByteArray(Charsets.UTF_8))
        }
    }

    private fun decryptPwdEntry(encoded: String): String {
        return try {
            when {
                encoded.startsWith("ENC:") -> {
                    val raw = java.util.Base64.getDecoder().decode(encoded.removePrefix("ENC:"))
                    val key = javax.crypto.spec.SecretKeySpec("ANGITQ_WIN_PWD16".toByteArray(Charsets.UTF_8), "AES")
                    val cipher = javax.crypto.Cipher.getInstance("AES/ECB/PKCS5Padding")
                    cipher.init(javax.crypto.Cipher.DECRYPT_MODE, key)
                    String(cipher.doFinal(raw), Charsets.UTF_8)
                }
                encoded.startsWith("B64:") -> {
                    String(java.util.Base64.getDecoder().decode(encoded.removePrefix("B64:")), Charsets.UTF_8)
                }
                else -> encoded
            }
        } catch (_: Throwable) {
            ""
        }
    }

    fun isRememberDecompressPassword(): Boolean {
        val p = loadProps()
        return if (p.containsKey("decompress_remember_pwd")) {
            p.getProperty("decompress_remember_pwd", "false").toBoolean()
        } else {
            p.getProperty("remember_pwd", "false").toBoolean()
        }
    }

    fun getSavedDecompressPassword(): String {
        val p = loadProps()
        val enc = p.getProperty("decompress_saved_pwd", "")
        if (enc.isNotEmpty()) return decryptPwdEntry(enc)
        return p.getProperty("saved_pwd", "")
    }

    fun setDecompressPasswordMemory(remember: Boolean, password: String) {
        val p = loadProps()
        p.setProperty("decompress_remember_pwd", remember.toString())
        p.setProperty("decompress_saved_pwd", if (remember && password.isNotEmpty()) encryptPwdEntry(password) else "")
        saveProps(p)
    }

    fun getSavedCommonPasswords(): List<String> {
        val raw = loadProps().getProperty("secure_saved_passwords", "")
        if (raw.isBlank()) return emptyList()
        return raw.split("\n")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { decryptPwdEntry(it) }
            .filter { it.isNotEmpty() }
            .distinct()
    }

    fun saveCommonPassword(password: String): List<String> {
        val trimmed = password.trim()
        if (trimmed.isEmpty()) return getSavedCommonPasswords()
        val current = getSavedCommonPasswords().toMutableList()
        current.remove(trimmed)
        current.add(0, trimmed)
        val limited = current.take(20)
        val p = loadProps()
        p.setProperty("secure_saved_passwords", limited.joinToString("\n") { encryptPwdEntry(it) })
        saveProps(p)
        return limited
    }

    fun deleteCommonPassword(password: String): List<String> {
        val current = getSavedCommonPasswords().toMutableList()
        current.remove(password)
        val p = loadProps()
        p.setProperty("secure_saved_passwords", current.joinToString("\n") { encryptPwdEntry(it) })
        saveProps(p)
        return current
    }

    fun clearSavedCommonPasswords() {
        val p = loadProps()
        p.setProperty("secure_saved_passwords", "")
        saveProps(p)
    }

    fun getFavoritesRaw(): List<String> {
        val raw = loadProps().getProperty("favorites", "")
        return raw.split("|").map { it.trim() }.filter { it.isNotEmpty() }
    }

    fun getFavorites(): List<String> {
        return getFavoritesRaw().filter { File(it).exists() }
    }

    fun toggleFavorite(path: String): List<String> {
        val cur = getFavorites().toMutableList()
        if (cur.any { it.equals(path, ignoreCase = true) }) {
            cur.removeAll { it.equals(path, ignoreCase = true) }
        } else {
            cur.add(path)
        }
        val p = loadProps()
        p.setProperty("favorites", cur.joinToString("|"))
        saveProps(p)
        return cur
    }

    fun getCustomFfmpegPath(): String = loadProps().getProperty("custom_ffmpeg", "")
    fun getSavedWindowSize(): Pair<Int, Int>? {
        val p = loadProps()
        val w = p.getProperty("win_w", "").toIntOrNull() ?: return null
        val h = p.getProperty("win_h", "").toIntOrNull() ?: return null
        return if (w >= 640 && h >= 480) w to h else null
    }

    fun setSavedWindowSize(width: Int, height: Int) {
        if (width < 640 || height < 480) return
        val p = loadProps()
        p.setProperty("win_w", width.toString())
        p.setProperty("win_h", height.toString())
        saveProps(p)
    }

    fun isWindowMaximized(): Boolean = loadProps().getProperty("win_max", "false").toBoolean()

    fun setWindowMaximized(maximized: Boolean) {
        val p = loadProps()
        p.setProperty("win_max", maximized.toString())
        saveProps(p)
    }

    fun setCustomFfmpegPath(path: String) {
        val p = loadProps()
        p.setProperty("custom_ffmpeg", path.trim())
        saveProps(p)
        FfmpegLocator.invalidateCache()
    }
}

object FileOperationsEngine {

    fun deduplicateTarget(target: File): File {
        if (!target.exists()) return target
        val parent = target.parentFile
        val base = if (target.isDirectory) target.name else target.nameWithoutExtension
        val ext = if (target.isDirectory || target.extension.isEmpty()) "" else ".${target.extension}"
        var idx = 1
        while (true) {
            val cand = File(parent, "${base} ($idx)$ext")
            if (!cand.exists()) return cand
            idx++
        }
    }

    /**
     * Detects name collisions before pasting [sources] into [destDir],
     * including same-directory copy/cut collisions and folder-to-folder nested collisions.
     */
    fun detectPasteConflicts(sources: List<File>, destDir: File): ConflictCheckResult {
        val names = mutableListOf<String>()
        var total = 0
        var hasSamePath = false

        for (src in sources) {
            if (!src.exists()) continue
            val target = File(destDir, src.name)
            if (!target.exists()) continue

            val samePath = runCatching {
                target.canonicalPath.equals(src.canonicalPath, ignoreCase = true)
            }.getOrDefault(false)

            if (samePath) {
                hasSamePath = true
                total++
                if (names.size < 20) names.add(if (src.isDirectory) "${src.name}/ (同目录)" else "${src.name} (同目录)")
            } else if (src.isDirectory && target.isDirectory) {
                var nestedHits = 0
                val basePath = src.toPath()
                val stack = ArrayDeque<File>()
                stack.add(src)
                while (stack.isNotEmpty() && nestedHits < 5000) {
                    val cur = stack.removeFirst()
                    val children = cur.listFiles() ?: continue
                    for (c in children) {
                        val rel = basePath.relativize(c.toPath()).toString().replace('\\', '/')
                        val dstChild = File(target, rel)
                        if (c.isDirectory) {
                            if (dstChild.exists() && dstChild.isDirectory) {
                                stack.add(c)
                            } else if (dstChild.exists()) {
                                nestedHits++
                                if (names.size < 20) names.add("${src.name}/$rel")
                            }
                        } else if (dstChild.exists()) {
                            nestedHits++
                            if (names.size < 20) names.add("${src.name}/$rel")
                        }
                    }
                }
                if (nestedHits > 0) {
                    total += nestedHits
                } else {
                    total++
                    if (names.size < 20) names.add("${src.name}/")
                }
            } else {
                total++
                if (names.size < 20) names.add(if (target.isDirectory) "${src.name}/" else src.name)
            }
        }
        return ConflictCheckResult(names, total, hasSamePath)
    }

    private fun moveSingleFileSafe(src: File, target: File, overwrite: Boolean) {
        target.parentFile?.let { if (!it.exists()) it.mkdirs() }
        if (overwrite && target.exists()) {
            if (target.isDirectory) target.deleteRecursively() else target.delete()
        }
        val moved = runCatching {
            if (overwrite) Files.move(src.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            else Files.move(src.toPath(), target.toPath())
            true
        }.getOrDefault(false)
        if (!moved) {
            if (src.isDirectory) {
                src.copyRecursively(target, overwrite = overwrite)
                src.deleteRecursively()
            } else {
                src.copyTo(target, overwrite = overwrite)
                src.delete()
            }
        }
    }

    /**
     * Merges a staged extraction directory [stageDir] into [destDir] honoring [strategy]
     * (RENAME / SKIP / OVERWRITE) atomically on the same filesystem volume.
     */
    fun mergeExtractedDirectory(
        stageDir: File,
        destDir: File,
        strategy: ConflictStrategy,
        onProgress: ((Float, String) -> Unit)? = null
    ): MergeStats {
        if (!destDir.exists()) destDir.mkdirs()
        val basePath = stageDir.toPath()
        val stagedFiles = mutableListOf<File>()
        val emptyDirs = mutableListOf<File>()

        val stack = ArrayDeque<File>()
        stack.add(stageDir)
        while (stack.isNotEmpty()) {
            val cur = stack.removeFirst()
            val children = cur.listFiles()
            if (children == null || children.isEmpty()) {
                if (cur != stageDir) emptyDirs.add(cur)
                continue
            }
            for (c in children) {
                if (c.isDirectory) stack.add(c) else stagedFiles.add(c)
            }
        }

        for (ed in emptyDirs) {
            val rel = basePath.relativize(ed.toPath()).toString()
            val targetDir = File(destDir, rel)
            if (!targetDir.exists()) targetDir.mkdirs()
        }

        var movedCount = 0
        var skippedCount = 0
        var renamedCount = 0
        val total = stagedFiles.size.coerceAtLeast(1)

        stagedFiles.forEachIndexed { idx, sf ->
            val rel = basePath.relativize(sf.toPath()).toString()
            onProgress?.invoke(idx.toFloat() / total, "整理文件: ${sf.name}")
            var destFile = File(destDir, rel)
            if (destFile.exists()) {
                when (strategy) {
                    ConflictStrategy.SKIP -> {
                        skippedCount++
                        return@forEachIndexed
                    }
                    ConflictStrategy.RENAME -> {
                        destFile = deduplicateTarget(destFile)
                        renamedCount++
                    }
                    ConflictStrategy.OVERWRITE, ConflictStrategy.ASK -> {
                        if (destFile.isDirectory) destFile.deleteRecursively() else destFile.delete()
                    }
                }
            }
            moveSingleFileSafe(sf, destFile, overwrite = (strategy == ConflictStrategy.OVERWRITE || strategy == ConflictStrategy.ASK))
            movedCount++
        }
        onProgress?.invoke(1f, "整理完成")
        return MergeStats(movedCount, skippedCount, renamedCount)
    }

    private fun mergeFolderIntoExisting(
        srcDir: File,
        destDir: File,
        isMove: Boolean,
        strategy: ConflictStrategy
    ): Pair<Int, Int> {
        var ok = 0
        var skip = 0
        val children = srcDir.listFiles() ?: return 0 to 0
        for (child in children) {
            var target = File(destDir, child.name)
            if (child.isDirectory && target.exists() && target.isDirectory) {
                val (subOk, subSkip) = mergeFolderIntoExisting(child, target, isMove, strategy)
                ok += subOk
                skip += subSkip
                if (isMove && child.listFiles()?.isEmpty() == true) {
                    child.delete()
                }
                continue
            }
            if (target.exists()) {
                when (strategy) {
                    ConflictStrategy.SKIP -> {
                        skip++
                        continue
                    }
                    ConflictStrategy.RENAME -> {
                        target = deduplicateTarget(target)
                    }
                    ConflictStrategy.OVERWRITE, ConflictStrategy.ASK -> {
                        if (target.isDirectory) target.deleteRecursively() else target.delete()
                    }
                }
            }
            if (isMove) {
                moveSingleFileSafe(child, target, overwrite = true)
            } else {
                if (child.isDirectory) child.copyRecursively(target, overwrite = true)
                else child.copyTo(target, overwrite = true)
            }
            ok++
        }
        if (isMove && srcDir.listFiles()?.isEmpty() == true) {
            srcDir.delete()
        }
        return ok to skip
    }

    fun copyOrMoveItems(
        sources: List<File>,
        destDir: File,
        isMove: Boolean,
        strategy: ConflictStrategy,
        onProgress: ((Float, String) -> Unit)? = null
    ): Pair<Int, Int> {
        if (!destDir.exists()) destDir.mkdirs()
        var okCount = 0
        var skipCount = 0
        val movedPairs = mutableListOf<Pair<String, String>>()

        sources.forEachIndexed { idx, src ->
            onProgress?.invoke(idx.toFloat() / sources.size.coerceAtLeast(1), "${if (isMove) "移动" else "复制"}: ${src.name}")
            if (!src.exists()) return@forEachIndexed
            var target = File(destDir, src.name)
            val isSamePath = runCatching {
                target.canonicalPath.equals(src.canonicalPath, ignoreCase = true)
            }.getOrDefault(false)

            if (isSamePath) {
                when (strategy) {
                    ConflictStrategy.RENAME -> {
                        target = deduplicateTarget(target)
                    }
                    ConflictStrategy.SKIP, ConflictStrategy.OVERWRITE, ConflictStrategy.ASK -> {
                        // Never delete a source file onto itself
                        skipCount++
                        return@forEachIndexed
                    }
                }
            } else if (target.exists()) {
                if (src.isDirectory && target.isDirectory && strategy != ConflictStrategy.RENAME) {
                    val (mergedOk, mergedSkip) = mergeFolderIntoExisting(src, target, isMove, strategy)
                    if (mergedOk > 0) okCount++
                    if (mergedSkip > 0 && mergedOk == 0) skipCount++
                    return@forEachIndexed
                }
                when (strategy) {
                    ConflictStrategy.SKIP -> {
                        skipCount++
                        return@forEachIndexed
                    }
                    ConflictStrategy.RENAME -> {
                        target = deduplicateTarget(target)
                    }
                    ConflictStrategy.OVERWRITE, ConflictStrategy.ASK -> {
                        if (target.isDirectory) target.deleteRecursively() else target.delete()
                    }
                }
            }
            if (isMove) {
                val moved = runCatching {
                    Files.move(src.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
                    true
                }.getOrElse {
                    if (src.isDirectory) src.copyRecursively(target, overwrite = true) else src.copyTo(target, overwrite = true)
                    if (src.isDirectory) src.deleteRecursively() else src.delete()
                    true
                }
                if (moved) {
                    movedPairs.add(src.absolutePath to target.absolutePath)
                    okCount++
                }
            } else {
                if (src.isDirectory) {
                    src.copyRecursively(target, overwrite = true)
                } else {
                    src.copyTo(target, overwrite = true)
                }
                okCount++
            }
        }
        if (isMove && movedPairs.isNotEmpty()) {
            DesktopUndoManager.push(UndoRecord.Move(movedPairs))
        }
        onProgress?.invoke(1f, "完成")
        return okCount to skipCount
    }

    private fun countFilesRecursively(file: File, limit: Int = 50_000): Int {
        if (!file.exists()) return 0
        if (!file.isDirectory) return 1
        var total = 1
        val stack = ArrayDeque<File>()
        stack.add(file)
        while (stack.isNotEmpty() && total < limit) {
            val cur = stack.removeFirst()
            val children = cur.listFiles() ?: continue
            for (c in children) {
                total++
                if (c.isDirectory) stack.add(c)
                if (total >= limit) break
            }
        }
        return total
    }

    private fun deleteRecursivelyWithProgress(
        root: File,
        onUnitDone: (String) -> Unit
    ): Boolean {
        if (!root.exists()) return true
        if (!root.isDirectory) {
            val ok = root.delete()
            onUnitDone(root.name)
            return ok
        }
        var allOk = true
        val children = root.listFiles()
        if (children != null) {
            for (c in children) {
                if (!deleteRecursivelyWithProgress(c, onUnitDone)) {
                    allOk = false
                }
            }
        }
        val ok = root.delete()
        onUnitDone(root.name)
        return allOk && ok
    }

    fun deleteItems(
        files: List<File>,
        permanent: Boolean,
        onProgress: ((Float, String) -> Unit)? = null
    ): Int {
        var count = 0
        val canNativeTrash = !permanent && Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.MOVE_TO_TRASH)
        val totalUnits = if (permanent || !canNativeTrash) {
            files.sumOf { countFilesRecursively(it) }.coerceAtLeast(1)
        } else {
            files.size.coerceAtLeast(1)
        }
        var doneUnits = 0
        for (f in files) {
            if (!f.exists()) {
                doneUnits++
                continue
            }
            if (permanent || !canNativeTrash) {
                val ok = deleteRecursivelyWithProgress(f) { name ->
                    doneUnits++
                    onProgress?.invoke((doneUnits.toFloat() / totalUnits).coerceIn(0f, 0.99f), "正在删除：$name")
                }
                if (ok) count++
            } else {
                onProgress?.invoke((doneUnits.toFloat() / totalUnits).coerceIn(0f, 0.99f), "正在移至系统回收站：${f.name}")
                val trashedNative = runCatching { Desktop.getDesktop().moveToTrash(f) }.getOrDefault(false)
                if (trashedNative) {
                    count++
                } else if (if (f.isDirectory) f.deleteRecursively() else f.delete()) {
                    count++
                }
                doneUnits++
                onProgress?.invoke((doneUnits.toFloat() / totalUnits).coerceIn(0f, 0.99f), "已处理：${f.name}")
            }
        }
        onProgress?.invoke(1f, "删除完成")
        return count
    }

    fun scanRecentFiles(roots: List<File>, maxDepth: Int = 3, maxResults: Int = 120): List<File> {
        val found = mutableListOf<File>()
        fun walk(dir: File, depth: Int) {
            if (depth > maxDepth || found.size >= 800) return
            val children = dir.listFiles() ?: return
            for (c in children) {
                if (c.isHidden || c.name.startsWith(".")) continue
                if (c.isFile) {
                    found.add(c)
                } else if (c.isDirectory) {
                    val lower = c.name.lowercase(Locale.ROOT)
                    if (lower !in setOf("node_modules", ".git", "windows", "program files", "program files (x86)", "appdata", "\$recycle.bin")) {
                        walk(c, depth + 1)
                    }
                }
            }
        }
        roots.forEach { if (it.exists() && it.isDirectory) walk(it, 0) }
        return found.sortedByDescending { it.lastModified() }.take(maxResults)
    }

    fun readFileChunk(file: File, offset: Long, maxBytes: Int = 64 * 1024): ByteArray {
        if (!file.exists() || !file.isFile) return ByteArray(0)
        RandomAccessFile(file, "r").use { raf ->
            val safeOffset = offset.coerceIn(0L, file.length())
            raf.seek(safeOffset)
            val len = minOf(maxBytes.toLong(), file.length() - safeOffset).toInt().coerceAtLeast(0)
            val buf = ByteArray(len)
            val n = raf.read(buf)
            return if (n <= 0) ByteArray(0) else if (n == len) buf else buf.copyOf(n)
        }
    }

    fun formatTextChunk(bytes: ByteArray, charsetName: String = "UTF-8"): String {
        val cs = runCatching { Charset.forName(charsetName) }.getOrDefault(Charsets.UTF_8)
        return String(bytes, cs)
    }

    fun formatHexDump(bytes: ByteArray, baseOffset: Long = 0L): String {
        val sb = StringBuilder(bytes.size * 4)
        var i = 0
        while (i < bytes.size) {
            sb.append(String.format(Locale.ROOT, "%08X  ", baseOffset + i))
            for (j in 0 until 16) {
                if (i + j < bytes.size) {
                    sb.append(String.format(Locale.ROOT, "%02X ", bytes[i + j].toInt() and 0xFF))
                } else {
                    sb.append("   ")
                }
                if (j == 7) sb.append(' ')
            }
            sb.append(" |")
            for (j in 0 until 16) {
                if (i + j < bytes.size) {
                    val b = bytes[i + j].toInt() and 0xFF
                    sb.append(if (b in 32..126) b.toChar() else '.')
                }
            }
            sb.append("|\n")
            i += 16
        }
        return sb.toString()
    }
}
