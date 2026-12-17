package com.angitq.toolbox.desktop.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.focus.FocusRequester
import com.angitq.toolbox.desktop.theme.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.angitq.toolbox.core.archive.ArchiveEngine
import com.angitq.toolbox.core.tools.BiliCacheTask
import com.angitq.toolbox.core.tools.BiliMergeEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun BiliMergeTab(
    droppedFiles: List<File>,
    onConsumeDropped: () -> Unit,
    onShowMessage: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    val defaultDirs = remember { BiliMergeEngine.getDefaultPcBiliDirs() }
    var scanDir by remember {
        mutableStateOf(defaultDirs.firstOrNull() ?: File(System.getProperty("user.home"), "Downloads"))
    }
    var outputDir by remember {
        mutableStateOf(File(System.getProperty("user.home"), "Videos/AngiTQ_BiliMerged"))
    }
    var ffmpegPath by remember { mutableStateOf(BiliMergeEngine.detectFfmpegPath().orEmpty()) }
    var deleteSourceAfterMerge by remember { mutableStateOf(false) }

    var tasks by remember { mutableStateOf<List<BiliCacheTask>>(emptyList()) }
    var selectedIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var isScanning by remember { mutableStateOf(false) }
    var isMerging by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf("选择 B 站缓存目录并点击“扫描缓存”（同时支持 Android 手机拷入缓存与 Windows 客户端缓存）") }
    var mergeProgress by remember { mutableStateOf(0f) }

    fun triggerScan(dir: File) {
        scope.launch {
            isScanning = true
            statusText = "正在扫描 ${dir.absolutePath}..."
            val found = withContext(Dispatchers.IO) { BiliMergeEngine.scanBiliCaches(dir) }
            tasks = found
            selectedIds = found.map { it.id }.toSet()
            isScanning = false
            statusText = if (found.isEmpty()) "未在该目录中发现 B 站缓存（entry.json / videoInfo.json）" else "共扫描到 ${found.size} 个可合并视频缓存"
        }
    }

    LaunchedEffect(droppedFiles) {
        if (droppedFiles.isNotEmpty()) {
            val first = droppedFiles.first()
            val dir = if (first.isDirectory) first else first.parentFile
            if (dir != null && dir.exists()) {
                scanDir = dir
                triggerScan(dir)
            }
            onConsumeDropped()
        }
    }

    Column(modifier = Modifier.fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("B 站缓存无损合并 (MP4)", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text(
            "自动剥离 PC 客户端 .m4s 头部 9 字节 '000000000' 混淆并支持 Android entry.json 缓存，通过 FFmpeg (-c copy) 无损极速封装 MP4。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        // FFmpeg status bar
        Card(
            shape = RoundedCornerShape(10.dp),
            colors = CardDefaults.cardColors(
                containerColor = if (ffmpegPath.isNotBlank()) MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f)
                else MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f)
            )
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = if (ffmpegPath.isNotBlank()) Icons.Default.CheckCircle else Icons.Default.Warning,
                    contentDescription = null,
                    tint = if (ffmpegPath.isNotBlank()) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.error
                )
                Text(
                    text = if (ffmpegPath.isNotBlank()) "FFmpeg 已就绪：$ffmpegPath"
                    else "未检测到 ffmpeg.exe，请安装 FFmpeg 或手动指定 ffmpeg.exe 路径",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                OutlinedButton(onClick = {
                    LiquidGlassFilePicker.pickSingleFile("选择 ffmpeg.exe", filterDesc = "可执行文件", extensions = listOf("exe")) { picked ->
                        if (picked != null) ffmpegPath = picked.absolutePath
                    }
                }) { Text("指定 FFmpeg") }
            }
        }

        // Quick PC Bilibili paths
        if (defaultDirs.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("常用目录：", style = MaterialTheme.typography.labelMedium)
                defaultDirs.forEach { d ->
                    AssistChip(
                        onClick = { scanDir = d; triggerScan(d) },
                        label = { Text(d.name) },
                        leadingIcon = { Icon(Icons.Default.VideoLibrary, contentDescription = null, modifier = Modifier.size(16.dp)) }
                    )
                }
            }
        }

        // Scan & Output directory controls
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = scanDir.absolutePath,
                onValueChange = { scanDir = File(it) },
                label = { Text("缓存扫描目录") },
                singleLine = true,
                modifier = Modifier.weight(1f),
                trailingIcon = {
                    IconButton(onClick = {
                        LiquidGlassFilePicker.pickDirectory("选择 B 站缓存目录", scanDir) { dir ->
                            if (dir != null) scanDir = dir
                        }
                    }) { Icon(Icons.Default.FolderOpen, contentDescription = "浏览") }
                }
            )
            Button(onClick = { triggerScan(scanDir) }, enabled = !isScanning && !isMerging) {
                Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(if (isScanning) "扫描中..." else "扫描缓存")
            }
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = outputDir.absolutePath,
                onValueChange = { outputDir = File(it) },
                label = { Text("MP4 输出目录") },
                singleLine = true,
                modifier = Modifier.weight(1f),
                trailingIcon = {
                    IconButton(onClick = {
                        LiquidGlassFilePicker.pickDirectory("选择 MP4 输出目录", outputDir) { dir ->
                            if (dir != null) outputDir = dir
                        }
                    }) { Icon(Icons.Default.FolderOpen, contentDescription = "浏览") }
                }
            )
            OutlinedButton(onClick = {
                outputDir.mkdirs()
                DesktopHelpers.openInSystemExplorer(outputDir)
            }) {
                Icon(Icons.Default.OpenInNew, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("打开输出目录")
            }
        }

        // Selection & Action bar
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(onClick = { selectedIds = tasks.map { it.id }.toSet() }, enabled = tasks.isNotEmpty()) {
                Text("全选 (${tasks.size})")
            }
            TextButton(
                onClick = { selectedIds = tasks.map { it.id }.toSet() - selectedIds },
                enabled = tasks.isNotEmpty()
            ) {
                Text("反选")
            }
            TextButton(onClick = { selectedIds = emptySet() }, enabled = selectedIds.isNotEmpty()) {
                Text("取消全选")
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = deleteSourceAfterMerge, onCheckedChange = { deleteSourceAfterMerge = it })
                Text("合并成功后删除原缓存", style = MaterialTheme.typography.bodySmall)
            }
            Spacer(Modifier.weight(1f))
            Button(
                onClick = {
                    val chosen = tasks.filter { it.id in selectedIds }
                    if (chosen.isEmpty()) return@Button
                    val ff = ffmpegPath.ifBlank { BiliMergeEngine.detectFfmpegPath().orEmpty() }
                    if (ff.isBlank()) {
                        onShowMessage("请先安装或指定 ffmpeg.exe 路径")
                        return@Button
                    }
                    isMerging = true
                    mergeProgress = 0f
                    DesktopTaskManager.launchTask(
                        title = "合并 B 站缓存 (${chosen.size} 项)",
                        initialDetail = "准备合并音视频轨道...",
                        refreshFilesOnSuccess = true,
                        successTitle = "B 站缓存合并完成",
                        successMessage = { it },
                        successActionLabel = "打开输出目录",
                        successAction = { DesktopHelpers.revealInExplorer(outputDir) }
                    ) { report ->
                        var okCount = 0
                        val errors = mutableListOf<String>()
                        try {
                            chosen.forEachIndexed { idx, task ->
                                val msg = "正在合并 (${idx + 1}/${chosen.size}): ${task.title}"
                                val frac = idx.toFloat() / chosen.size
                                statusText = msg
                                mergeProgress = frac
                                report(frac, msg)
                                val err = runCatching {
                                    BiliMergeEngine.mergeTask(
                                        task = task,
                                        outputDir = outputDir,
                                        ffmpegPath = ff,
                                        deleteSourceAfterSuccess = deleteSourceAfterMerge
                                    ) { s ->
                                        val stepMsg = "(${idx + 1}/${chosen.size}) $s"
                                        statusText = stepMsg
                                        report(frac, stepMsg)
                                    }
                                }.exceptionOrNull()
                                if (err == null) okCount++ else errors.add("${task.title}: ${err.message}")
                            }
                        } finally {
                            isMerging = false
                        }
                        mergeProgress = 1f
                        if (deleteSourceAfterMerge && okCount > 0) {
                            scope.launch { triggerScan(scanDir) }
                        }
                        if (okCount > 0) {
                            val summary = if (errors.isEmpty()) "全部合并完成！成功 $okCount 个视频"
                            else "完成 $okCount/${chosen.size}，失败 ${errors.size} 个（${errors.first()}）"
                            statusText = summary
                            summary
                        } else {
                            val failMsg = errors.firstOrNull() ?: "合并失败"
                            statusText = "合并失败：$failMsg"
                            throw RuntimeException(failMsg)
                        }
                    }
                },
                enabled = selectedIds.isNotEmpty() && !isMerging && !isScanning
            ) {
                Icon(Icons.Default.MovieCreation, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("开始合并 (${selectedIds.size})")
            }
        }

        // Status / Progress
        Text(statusText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        if (isMerging) {
            LinearProgressIndicator(progress = { mergeProgress.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
        }

        // Task list
        Card(modifier = Modifier.weight(1f).fillMaxWidth(), shape = RoundedCornerShape(12.dp)) {
            if (tasks.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("暂无缓存任务（支持直接把 B 站缓存文件夹拖进窗口）", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                val listState = rememberLazyListState()
                val listFocus = remember { FocusRequester() }
                LaunchedEffect(tasks.size) {
                    if (tasks.isNotEmpty()) runCatching { listFocus.requestFocus() }
                }
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .keyboardListScroll(listState, scope, tasks.size, listFocus)
                ) {
                LazyColumn(state = listState, modifier = Modifier.fillMaxSize().padding(end = 14.dp)) {
                    items(tasks, key = { it.id }) { task ->
                        val checked = task.id in selectedIds
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = checked,
                                onCheckedChange = { c ->
                                    selectedIds = if (c) selectedIds + task.id else selectedIds - task.id
                                }
                            )
                            Spacer(Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(task.title, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                val sub = buildString {
                                    if (task.subTitle.isNotBlank()) append("${task.subTitle} · ")
                                    append(task.kind.label)
                                    append(" · ")
                                    append(if (task.audioFile != null) "音视频双轨" else "仅视频轨")
                                }
                                Text(sub, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Text(
                                text = ArchiveEngine.formatFileSize(task.totalBytes),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))
                    }
                }
                    LiquidVerticalScrollbar(listState)
                }
            }
        }
    }
}
