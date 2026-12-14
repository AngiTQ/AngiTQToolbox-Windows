package com.angitq.toolbox.core.tools

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class RenameCaseMode(val label: String) {
    KEEP("保持不变"),
    LOWER("全部小写"),
    UPPER("全部大写"),
    TITLE("首字母大写")
}

data class BatchRenameRule(
    val template: String = "{name}", // Supports {name}, {ext}, {num}, {num:3}, {date}, {parent}
    val findText: String = "",
    val replaceText: String = "",
    val useRegex: Boolean = false,
    val startIndex: Int = 1,
    val step: Int = 1,
    val caseMode: RenameCaseMode = RenameCaseMode.KEEP,
    val applyToExtension: Boolean = false
)

data class BatchRenamePreview(
    val source: File,
    val targetName: String,
    val targetFile: File,
    val changed: Boolean,
    val conflictWarning: String? = null
)

data class CompletedRenamePair(
    val originalPath: String,
    val newPath: String
)

object BatchRenameEngine {
    private val DATE_FMT = SimpleDateFormat("yyyyMMdd", Locale.ROOT)
    private val NUM_PAD_REGEX = Regex("\\{num:(\\d+)\\}")
    private val INVALID_WIN_CHARS = Regex("[<>:\"/\\\\|?*\\x00-\\x1F]")

    fun preview(files: List<File>, rule: BatchRenameRule): List<BatchRenamePreview> {
        val seenTargets = mutableMapOf<String, Int>()
        val results = mutableListOf<BatchRenamePreview>()
        files.forEachIndexed { idx, file ->
            val counter = rule.startIndex + idx * rule.step.coerceAtLeast(1)
            val origName = file.name
            val baseName = if (file.isDirectory) origName else file.nameWithoutExtension
            val ext = if (file.isDirectory) "" else file.extension
            val dateStr = synchronized(DATE_FMT) { DATE_FMT.format(Date(file.lastModified())) }
            val parentName = file.parentFile?.name.orEmpty()

            var built = rule.template.ifBlank { "{name}" }
                .replace("{name}", baseName)
                .replace("{ext}", ext)
                .replace("{date}", dateStr)
                .replace("{parent}", parentName)
                .replace("{num}", counter.toString())

            built = NUM_PAD_REGEX.replace(built) { m ->
                val pad = (m.groupValues[1].toIntOrNull() ?: 3).coerceIn(1, 10)
                counter.toString().padStart(pad, '0')
            }

            if (rule.findText.isNotEmpty()) {
                built = if (rule.useRegex) {
                    runCatching { Regex(rule.findText).replace(built, rule.replaceText) }.getOrDefault(built)
                } else {
                    built.replace(rule.findText, rule.replaceText)
                }
            }

            built = applyCase(built, rule.caseMode)
            var finalExt = if (rule.applyToExtension) applyCase(ext, rule.caseMode) else ext
            if (!file.isDirectory && rule.template.contains("{ext}")) {
                finalExt = ""
            }

            var candidateName = if (finalExt.isNotEmpty()) "$built.$finalExt" else built
            candidateName = INVALID_WIN_CHARS.replace(candidateName, "_").trim().trimEnd('.')
            if (candidateName.isBlank()) candidateName = origName

            val targetFile = File(file.parentFile, candidateName)
            val key = targetFile.absolutePath.lowercase(Locale.ROOT)
            val count = (seenTargets[key] ?: 0) + 1
            seenTargets[key] = count

            val changed = candidateName != origName
            val warning = when {
                count > 1 -> "批量目标名称冲突"
                changed && targetFile.exists() && targetFile.canonicalPath.lowercase(Locale.ROOT) != file.canonicalPath.lowercase(Locale.ROOT) ->
                    "目标文件已存在"
                else -> null
            }
            results.add(BatchRenamePreview(file, candidateName, targetFile, changed, warning))
        }
        return results
    }

    fun execute(previews: List<BatchRenamePreview>): List<CompletedRenamePair> {
        val valid = previews.filter { it.changed && it.conflictWarning == null }
        if (valid.isEmpty()) return emptyList()

        val staged = mutableListOf<Triple<File, File, File>>()
        for ((i, item) in valid.withIndex()) {
            if (!item.source.exists()) continue
            val temp = File(item.source.parentFile, ".angitq_ren_${System.nanoTime()}_$i")
            if (item.source.renameTo(temp)) {
                staged.add(Triple(item.source, temp, item.targetFile))
            }
        }
        val completed = mutableListOf<CompletedRenamePair>()
        for ((orig, temp, target) in staged) {
            if (temp.renameTo(target)) {
                completed.add(CompletedRenamePair(orig.absolutePath, target.absolutePath))
            } else {
                temp.renameTo(orig)
            }
        }
        return completed
    }

    fun undo(pairs: List<CompletedRenamePair>): Int {
        var count = 0
        for (pair in pairs.reversed()) {
            val cur = File(pair.newPath)
            val orig = File(pair.originalPath)
            if (cur.exists() && !orig.exists() && cur.renameTo(orig)) {
                count++
            }
        }
        return count
    }

    private fun applyCase(s: String, mode: RenameCaseMode): String = when (mode) {
        RenameCaseMode.KEEP -> s
        RenameCaseMode.LOWER -> s.lowercase(Locale.ROOT)
        RenameCaseMode.UPPER -> s.uppercase(Locale.ROOT)
        RenameCaseMode.TITLE -> s.split(" ").joinToString(" ") { w ->
            w.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString() }
        }
    }
}
