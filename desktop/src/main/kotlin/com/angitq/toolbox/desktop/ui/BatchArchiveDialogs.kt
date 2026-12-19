package com.angitq.toolbox.desktop.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.angitq.toolbox.core.archive.ArchiveEngine
import com.angitq.toolbox.core.archive.NativeArchiveBridge
import com.angitq.toolbox.core.archive.ZipEncryptionMode
import com.angitq.toolbox.core.archive.ZipEnginePreference
import com.angitq.toolbox.core.tools.AppSettingsStore
import com.angitq.toolbox.core.tools.ConflictStrategy
import com.angitq.toolbox.desktop.theme.BouncyGlassDialog
import com.angitq.toolbox.desktop.theme.LiquidGlassCard
import com.angitq.toolbox.desktop.theme.LiquidVerticalScrollbar
import com.angitq.toolbox.desktop.theme.LocalDarkTheme
import com.angitq.toolbox.desktop.theme.keyboardColumnScroll
import com.angitq.toolbox.desktop.theme.keyboardListScroll
import kotlinx.coroutines.*
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class BatchCompressMode {
    SINGLE,
    SEPARATE
}

/**
 * Shared Android-synced Batch Compress execution engine.
 * - SINGLE mode: packs all [sourceFiles] into one archive (defaulting to single-item stem or yyyyMMdd date).
 * - SEPARATE mode: packs each selected item into its own independent archive in [targetDir].
 */
private suspend fun executeBatchCompress(
    sourceFiles: List<File>,
    targetDir: File,
    format: String,
    mode: BatchCompressMode,
    singleArchiveName: String,
    password: String,
    onProgress: (Float, String) -> Unit
): List<File> = withContext(Dispatchers.IO) {
    require(sourceFiles.isNotEmpty()) { "未选择任何待压缩的文件或文件夹" }
    if (!targetDir.exists()) targetDir.mkdirs()

    val created = mutableListOf<File>()
    if (mode == BatchCompressMode.SINGLE) {
        val baseName = singleArchiveName.trim().ifBlank {
            ArchiveEngine.resolveDefaultArchiveBaseName(sourceFiles)
        }
        val err = ArchiveEngine.validateFileName(baseName)
        if (err != null) throw IllegalArgumentException(err)
        val destFile = ArchiveEngine.resolveCompressOutputFile(targetDir, baseName, format, sourceFiles)
        onProgress(0.01f, "准备合并压缩 ${sourceFiles.size} 项 -> ${destFile.name}")
        ArchiveEngine.compressArchive(
            sourceFiles = sourceFiles,
            destFile = destFile,
            format = format,
            password = password,
            level = 5,
            solid = (format == "7z"),
            methodAlgo = if (format == "7z") "LZMA2" else "Deflate",
            zipEnginePreference = ZipEnginePreference.NATIVE,
            zipEncryptionMode = ZipEncryptionMode.AES_256,
            onProgress = { p, msg ->
                onProgress(p.coerceIn(0.01f, 0.99f), msg)
            }
        )
        created.add(destFile)
        onProgress(1f, "合并压缩完成：${destFile.name}")
    } else {
        val total = sourceFiles.size
        sourceFiles.forEachIndexed { idx, item ->
            ensureActive()
            val itemBase = if (item.isDirectory) item.name else item.nameWithoutExtension.ifBlank { item.name }
            val destFile = ArchiveEngine.resolveCompressOutputFile(targetDir, itemBase, format, listOf(item))
            onProgress(
                (idx.toFloat() / total.toFloat()).coerceIn(0.01f, 0.99f),
                "正在分别压缩 (${idx + 1}/$total): ${item.name} -> ${destFile.name}"
            )
            ArchiveEngine.compressArchive(
                sourceFiles = listOf(item),
                destFile = destFile,
                format = format,
                password = password,
                level = 5,
                solid = (format == "7z"),
                methodAlgo = if (format == "7z") "LZMA2" else "Deflate",
                zipEnginePreference = ZipEnginePreference.NATIVE,
                zipEncryptionMode = ZipEncryptionMode.AES_256,
                onProgress = { p, msg ->
                    val overall = ((idx.toFloat() + p.coerceIn(0f, 1f)) / total.toFloat()).coerceIn(0.01f, 0.99f)
                    onProgress(overall, "正在分别压缩 (${idx + 1}/$total): ${item.name} · $msg")
                }
            )
            created.add(destFile)
        }
        onProgress(1f, "全部 $total 个对象已分别打包完成")
    }
    created
}

/**
 * Android-synced Batch Compress Panel inside Advanced Tools Tab ("批量压缩").
 * Matches Android AdvancedToolsTab.kt layout and functional options 1:1.
 */
@Composable
fun BatchCompressTab(
    incomingFiles: List<File>,
    onConsumeIncoming: () -> Unit,
    onShowMessage: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    var selectedFiles by remember { mutableStateOf<List<File>>(emptyList()) }
    var targetDir by remember {
        mutableStateOf(File(System.getProperty("user.home", "."), "Desktop").takeIf { it.exists() }
            ?: File(System.getProperty("user.home", ".")))
    }

    var format by remember { mutableStateOf("zip") } // "zip" or "7z" (matching Android)
    var mode by remember { mutableStateOf(BatchCompressMode.SINGLE) }
    var archiveName by remember { mutableStateOf(ArchiveEngine.resolveDefaultArchiveBaseName(emptyList())) }
    var userEditedName by remember { mutableStateOf(false) }

    var rememberPwd by remember { mutableStateOf(AppSettingsStore.isRememberPassword()) }
    var password by remember { mutableStateOf(if (rememberPwd) AppSettingsStore.getSavedPassword() else "") }
    var showPwd by remember { mutableStateOf(false) }

    var isRunning by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf(0f) }
    var statusText by remember { mutableStateOf("") }
    var lastOutputs by remember { mutableStateOf<List<File>>(emptyList()) }
    var activeJob by remember { mutableStateOf<Job?>(null) }

    fun syncDefaultArchiveName(list: List<File>) {
        if (!userEditedName) {
            archiveName = ArchiveEngine.resolveDefaultArchiveBaseName(list)
        }
    }

    LaunchedEffect(incomingFiles) {
        if (incomingFiles.isNotEmpty()) {
            val merged = (selectedFiles + incomingFiles).distinctBy { it.absolutePath }
            selectedFiles = merged
            incomingFiles.firstOrNull()?.parentFile?.let { targetDir = it }
            syncDefaultArchiveName(merged)
            onConsumeIncoming()
        }
    }

    val totalSizeBytes = remember(selectedFiles) {
        selectedFiles.sumOf { if (it.isFile) it.length() else 0L }
    }
    val folderCount = remember(selectedFiles) { selectedFiles.count { it.isDirectory } }

    Row(
        modifier = Modifier.fillMaxSize().padding(18.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Left: Selected Files / Folders List
        LiquidGlassCard(
            modifier = Modifier.weight(1.1f).fillMaxHeight(),
            cornerRadius = 20.dp
        ) {
            Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.FolderZip, null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text("待压缩对象列表", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        Text(
                            if (selectedFiles.isEmpty()) "请添加文件或文件夹，或从文件管理右键发送"
                            else "已选 ${selectedFiles.size} 项${if (folderCount > 0) "（含 $folderCount 个文件夹）" else ""} · 文件合计 ${ArchiveEngine.formatFileSize(totalSizeBytes)}",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    FilledTonalButton(
                        enabled = !isRunning,
                        onClick = {
                            LiquidGlassFilePicker.pickMultipleFiles(
                                title = "添加待压缩的文件或文件夹",
                                initialDir = targetDir,
                                allowDirectories = true
                            ) { picked ->
                                if (picked.isNotEmpty()) {
                                    val merged = (selectedFiles + picked).distinctBy { it.absolutePath }
                                    selectedFiles = merged
                                    picked.firstOrNull()?.parentFile?.let { targetDir = it }
                                    syncDefaultArchiveName(merged)
                                }
                            }
                        }
                    ) {
                        Icon(Icons.Default.Add, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("添加文件 / 文件夹", fontSize = 12.sp)
                    }
                    OutlinedButton(
                        enabled = !isRunning,
                        onClick = {
                            LiquidGlassFilePicker.pickDirectory("添加整个文件夹", targetDir) { dir ->
                                if (dir != null) {
                                    val merged = (selectedFiles + dir).distinctBy { it.absolutePath }
                                    selectedFiles = merged
                                    dir.parentFile?.let { targetDir = it }
                                    syncDefaultArchiveName(merged)
                                }
                            }
                        }
                    ) {
                        Icon(Icons.Default.CreateNewFolder, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("添加文件夹", fontSize = 12.sp)
                    }
                    Spacer(Modifier.weight(1f))
                    if (selectedFiles.isNotEmpty() && !isRunning) {
                        TextButton(onClick = {
                            selectedFiles = emptyList()
                            userEditedName = false
                            syncDefaultArchiveName(emptyList())
                        }) {
                            Text("清空", color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
                        }
                    }
                }

                HorizontalDivider()

                if (selectedFiles.isEmpty()) {
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(
                                Icons.Default.FolderZip,
                                null,
                                modifier = Modifier.size(48.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
                            )
                            Text("暂无待压缩对象", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
                            Text("支持同时多选多个文件与文件夹进行合并打包或分别打包", color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f), fontSize = 11.sp)
                        }
                    }
                } else {
                    val listState = rememberLazyListState()
                    val leftFocusRequester = remember { FocusRequester() }
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier
                                .fillMaxSize()
                                .keyboardListScroll(listState, scope, selectedFiles.size, leftFocusRequester)
                                .padding(end = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            items(selectedFiles, key = { it.absolutePath }) { item ->
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        when {
                                            item.isDirectory -> Icon(
                                                Icons.Default.Folder,
                                                null,
                                                tint = Color(0xFFF59E0B),
                                                modifier = Modifier.size(22.dp)
                                            )
                                            DesktopHelpers.isWindowsIconSourceFile(item) -> WindowsExeFileIcon(
                                                file = item,
                                                size = 26.dp,
                                                showFormatBadge = false
                                            )
                                            DesktopHelpers.isApkFile(item) -> AndroidApkFileIcon(
                                                file = item,
                                                size = 26.dp,
                                                showFormatBadge = false
                                            )
                                            ArchiveEngine.isArchiveOrSplitFile(item) -> ArchiveTypeFileIcon(
                                                file = item,
                                                modifier = Modifier.size(26.dp),
                                                iconSize = 15.dp
                                            )
                                            resolveDocumentFileIconType(item.name) != null -> ModernDocumentFileIcon(
                                                extensionOrName = item.name,
                                                size = 26.dp
                                            )
                                            else -> Icon(
                                                Icons.Default.InsertDriveFile,
                                                null,
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(20.dp)
                                            )
                                        }
                                        Spacer(Modifier.width(10.dp))
                                        Column(Modifier.weight(1f)) {
                                            Text(item.name, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Text(
                                                if (item.isDirectory) "文件夹 · ${item.parentFile?.absolutePath.orEmpty()}"
                                                else "${ArchiveEngine.formatFileSize(item.length())} · ${item.parentFile?.absolutePath.orEmpty()}",
                                                fontSize = 11.sp,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        if (!isRunning) {
                                            IconButton(
                                                onClick = {
                                                    val next = selectedFiles.filterNot { it.absolutePath == item.absolutePath }
                                                    selectedFiles = next
                                                    syncDefaultArchiveName(next)
                                                },
                                                modifier = Modifier.size(28.dp)
                                            ) {
                                                Icon(Icons.Default.Close, "移除", modifier = Modifier.size(16.dp))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        LiquidVerticalScrollbar(listState)
                    }
                }
            }
        }

        // Right: Android-Aligned Batch Compress Options & Execution
        LiquidGlassCard(
            modifier = Modifier.weight(1f).fillMaxHeight(),
            cornerRadius = 20.dp
        ) {
            val optScroll = rememberScrollState()
            val optFocusRequester = remember { FocusRequester() }
            val isDarkTab = LocalDarkTheme.current
            val nativeLoaded = remember { NativeArchiveBridge.isNativeLoaded }
            Box(Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .keyboardColumnScroll(optScroll, scope, optFocusRequester, allowHomeEnd = false)
                    .verticalScroll(optScroll)
                    .padding(start = 18.dp, top = 18.dp, bottom = 18.dp, end = 24.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Archive, null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(8.dp))
                    Text("批量打包配置（与 Android 端一致）", fontWeight = FontWeight.Bold, fontSize = 15.sp, modifier = Modifier.weight(1f))
                    if (nativeLoaded) {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = (if (isDarkTab) Color(0xFF34D399) else Color(0xFF10B981)).copy(alpha = 0.16f)
                        ) {
                            Text(
                                "原生 7-Zip 多线程优先",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (isDarkTab) Color(0xFF34D399) else Color(0xFF047857),
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                    }
                }

                // Output Directory
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Default.FolderOpen, null, modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(8.dp))
                        Column(Modifier.weight(1f)) {
                            Text("输出目录", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(targetDir.absolutePath, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        TextButton(
                            enabled = !isRunning,
                            onClick = {
                                LiquidGlassFilePicker.pickDirectory("选择压缩输出目录", targetDir) { dir ->
                                    if (dir != null) targetDir = dir
                                }
                            }
                        ) { Text("更改", fontSize = 12.sp) }
                    }
                }

                // Android-aligned Unified Format (ZIP / 7Z)
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("统一压缩格式:", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        listOf("zip" to "ZIP 归档", "7z" to "7Z 归档").forEach { (fmtKey, fmtLabel) ->
                            val selected = format == fmtKey
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f)
                                else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                                border = BorderStroke(
                                    1.2.dp,
                                    if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable(enabled = !isRunning) { format = fmtKey }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    RadioButton(selected = selected, onClick = { if (!isRunning) format = fmtKey })
                                    Text(fmtLabel, fontSize = 13.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium)
                                }
                            }
                        }
                    }
                }

                // Android-aligned Batch Compress Mode (SINGLE vs SEPARATE)
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("打包模式:", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                    listOf(
                        BatchCompressMode.SINGLE to ("合并打包" to "所有对象合并归档压缩到一个总包"),
                        BatchCompressMode.SEPARATE to ("分别打包" to "每个选择的单项分别压缩为独立的同名包")
                    ).forEach { (m, pair) ->
                        val selected = mode == m
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                            else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                            border = BorderStroke(
                                1.2.dp,
                                if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable(enabled = !isRunning) { mode = m }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                RadioButton(selected = selected, onClick = { if (!isRunning) mode = m })
                                Column {
                                    Text(pair.first, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                    Text(pair.second, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }

                // Archive Name (SINGLE mode)
                if (mode == BatchCompressMode.SINGLE) {
                    val previewName = "${archiveName.trim().ifBlank { ArchiveEngine.resolveDefaultArchiveBaseName(selectedFiles) }}.$format"
                    OutlinedTextField(
                        value = archiveName,
                        onValueChange = {
                            archiveName = it
                            userEditedName = true
                        },
                        enabled = !isRunning,
                        label = { Text("压缩包名称 (不含扩展名)") },
                        suffix = { Text(".$format", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary) },
                        supportingText = {
                            Text("输出：$previewName（单文件默认取原文件名，多文件默认按日期命名如 20261216）", fontSize = 11.sp)
                        },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                // Password & Remember Password
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        enabled = !isRunning,
                        label = { Text("压缩密码 (选填，留空则不加密)") },
                        singleLine = true,
                        visualTransformation = if (showPwd) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            IconButton(onClick = { showPwd = !showPwd }) {
                                Icon(if (showPwd) Icons.Default.VisibilityOff else Icons.Default.Visibility, "显隐密码")
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(enabled = !isRunning) { rememberPwd = !rememberPwd }
                            .padding(end = 8.dp)
                    ) {
                        Checkbox(checked = rememberPwd, onCheckedChange = { if (!isRunning) rememberPwd = it })
                        Text("记住压缩密码（自动同步至常用口令本）", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }

                // Live Progress Section
                if (isRunning) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("正在批量压缩...", fontWeight = FontWeight.Bold, fontSize = 13.sp, color = MaterialTheme.colorScheme.primary)
                                Text("${(progress * 100).toInt().coerceIn(0, 100)}%", fontWeight = FontWeight.Bold, fontSize = 13.sp, color = MaterialTheme.colorScheme.primary)
                            }
                            LinearProgressIndicator(progress = { progress.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth().height(7.dp))
                            Text(statusText, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                } else if (lastOutputs.isNotEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = Color(0xFF10B981).copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, Color(0xFF10B981).copy(alpha = 0.4f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.CheckCircle, null, tint = Color(0xFF10B981))
                            Spacer(Modifier.width(8.dp))
                            Column(Modifier.weight(1f)) {
                                Text("批量压缩完成（共生成 ${lastOutputs.size} 个压缩包）", fontWeight = FontWeight.Bold, fontSize = 13.sp, color = if (isDarkTab) Color(0xFF34D399) else Color(0xFF059669))
                                Text(lastOutputs.first().name + if (lastOutputs.size > 1) " 等" else "", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            TextButton(onClick = { DesktopHelpers.revealInExplorer(lastOutputs.first()) }) {
                                Text("打开目录", fontSize = 12.sp)
                            }
                        }
                    }
                }

                Spacer(Modifier.weight(1f, fill = false))

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (isRunning) {
                        OutlinedButton(
                            onClick = {
                                activeJob?.cancel()
                                isRunning = false
                                statusText = "已取消批量压缩"
                                onShowMessage("已取消批量压缩")
                            },
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                            modifier = Modifier.fillMaxWidth().height(44.dp)
                        ) {
                            Icon(Icons.Default.Stop, null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("停止任务")
                        }
                    } else {
                        Button(
                            enabled = selectedFiles.isNotEmpty(),
                            onClick = {
                                AppSettingsStore.setPasswordMemory(rememberPwd, password)
                                if (rememberPwd && password.isNotBlank()) {
                                    AppSettingsStore.saveCommonPassword(password)
                                }
                                isRunning = true
                                progress = 0.01f
                                statusText = "初始化批量压缩任务..."
                                lastOutputs = emptyList()
                                val snapshot = selectedFiles.toList()
                                val outDir = targetDir
                                activeJob = scope.launch {
                                    val res = runCatching {
                                        executeBatchCompress(
                                            sourceFiles = snapshot,
                                            targetDir = outDir,
                                            format = format,
                                            mode = mode,
                                            singleArchiveName = archiveName,
                                            password = password,
                                            onProgress = { p, msg ->
                                                progress = p
                                                statusText = msg
                                            }
                                        )
                                    }
                                    isRunning = false
                                    res.onSuccess { filesCreated ->
                                        lastOutputs = filesCreated
                                        DesktopTaskManager.notifyFilesChanged()
                                        onShowMessage("批量压缩完成：共生成 ${filesCreated.size} 个 ${format.uppercase()} 压缩包")
                                    }.onFailure { err ->
                                        if (err !is CancellationException) {
                                            onShowMessage("批量压缩失败：${err.message ?: err.javaClass.simpleName}")
                                        }
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxWidth().height(44.dp)
                        ) {
                            Icon(Icons.Default.Archive, null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(
                                if (mode == BatchCompressMode.SINGLE) "开始合并压缩 (${selectedFiles.size} 项)"
                                else "开始分别打包 (${selectedFiles.size} 个独立包)",
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }
            LiquidVerticalScrollbar(optScroll)
            }
        }
    }
}

/**
 * Android-synced Batch Compress Modal Dialog launched directly from File Manager
 * (right-click context menu & bottom selection bar).
 */
@Composable
fun BatchCompressDialog(
    sourceFiles: List<File>,
    defaultDir: File,
    onDismiss: () -> Unit,
    onCompleted: (List<File>) -> Unit
) {
    val scope = rememberCoroutineScope()
    val isDark = LocalDarkTheme.current
    val nativeLoaded = remember { NativeArchiveBridge.isNativeLoaded }
    val defaultBase = remember(sourceFiles) { ArchiveEngine.resolveDefaultArchiveBaseName(sourceFiles) }
    var format by remember { mutableStateOf("zip") }
    var mode by remember { mutableStateOf(if (sourceFiles.size > 1) BatchCompressMode.SEPARATE else BatchCompressMode.SINGLE) }
    var archiveName by remember { mutableStateOf(defaultBase) }
    var rememberPwd by remember { mutableStateOf(AppSettingsStore.isRememberPassword()) }
    var password by remember { mutableStateOf(if (rememberPwd) AppSettingsStore.getSavedPassword() else "") }
    var showPwd by remember { mutableStateOf(false) }
    var validationError by remember { mutableStateOf<String?>(null) }
    val scrollFocusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { scrollFocusRequester.requestFocus() } }

    BouncyGlassDialog(onDismissRequest = onDismiss, width = 580.dp, maxHeight = 720.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.FolderZip, null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("批量压缩 (${sourceFiles.size} 项)", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    if (nativeLoaded) {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = (if (isDark) Color(0xFF34D399) else Color(0xFF10B981)).copy(alpha = 0.16f)
                        ) {
                            Text(
                                "原生 7-Zip 多线程优先",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (isDark) Color(0xFF34D399) else Color(0xFF047857),
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
                Text(
                    "输出目录：${defaultDir.absolutePath}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, "关闭") }
        }
        Spacer(Modifier.height(12.dp))

        val scroll = rememberScrollState()
        Box(modifier = Modifier.weight(1f, fill = false).fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .keyboardColumnScroll(scroll, scope, scrollFocusRequester, allowHomeEnd = false)
                .verticalScroll(scroll)
                .padding(end = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Selected preview pill strip
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    val previewNames = sourceFiles.take(4).joinToString("、") { it.name }
                    Text(
                        if (sourceFiles.size > 4) "$previewNames 等共 ${sourceFiles.size} 项" else previewNames,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // Format selection (ZIP / 7Z — matching Android)
            Text("统一压缩格式:", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                listOf("zip" to "ZIP 归档", "7z" to "7Z 归档").forEach { (fmtKey, fmtLabel) ->
                    val selected = format == fmtKey
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f)
                        else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                        border = BorderStroke(1.2.dp, if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
                        modifier = Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).clickable { format = fmtKey }
                    ) {
                        Row(Modifier.padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = selected, onClick = { format = fmtKey })
                            Text(fmtLabel, fontSize = 13.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium)
                        }
                    }
                }
            }

            // Mode selection (SINGLE vs SEPARATE — matching Android)
            Text("压缩模式:", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            listOf(
                BatchCompressMode.SINGLE to ("合并打包：所有对象合并归档压缩到一个总包"),
                BatchCompressMode.SEPARATE to ("分别打包：每个选择的单项分别压缩为独立的同名包")
            ).forEach { (m, label) ->
                val selected = mode == m
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                    else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                    border = BorderStroke(1.2.dp, if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { mode = m }
                ) {
                    Row(Modifier.padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = selected, onClick = { mode = m })
                        Text(label, fontSize = 12.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
                    }
                }
            }

            if (mode == BatchCompressMode.SINGLE) {
                OutlinedTextField(
                    value = archiveName,
                    onValueChange = { archiveName = it; validationError = null },
                    label = { Text("压缩包名称 (不含扩展名)") },
                    suffix = { Text(".$format", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary) },
                    supportingText = { Text("单文件默认取原文件名，多文件默认按日期命名（如 $defaultBase）", fontSize = 11.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            OutlinedTextField(
                value = password,
                onValueChange = { password = it },
                label = { Text("压缩密码 (选填，留空则不加密)") },
                singleLine = true,
                visualTransformation = if (showPwd) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = { showPwd = !showPwd }) {
                        Icon(if (showPwd) Icons.Default.VisibilityOff else Icons.Default.Visibility, "显隐密码")
                    }
                },
                modifier = Modifier.fillMaxWidth()
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { rememberPwd = !rememberPwd }.padding(end = 6.dp)
            ) {
                Checkbox(checked = rememberPwd, onCheckedChange = { rememberPwd = it }, modifier = Modifier.size(32.dp))
                Text("记住密码", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            validationError?.let { err ->
                Text(err, color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
            }
        }
        LiquidVerticalScrollbar(scroll)
        }

        Spacer(Modifier.height(14.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = onDismiss) { Text("取消") }
            Spacer(Modifier.width(8.dp))
            Button(onClick = {
                if (mode == BatchCompressMode.SINGLE) {
                    val clean = archiveName.trim().ifBlank { defaultBase }
                    val err = ArchiveEngine.validateFileName(clean)
                    if (err != null) {
                        validationError = err
                        return@Button
                    }
                }
                AppSettingsStore.setPasswordMemory(rememberPwd, password)
                if (rememberPwd && password.isNotBlank()) {
                    AppSettingsStore.saveCommonPassword(password)
                }
                val sourcesCopy = sourceFiles.toList()
                val chosenMode = mode
                val chosenFormat = format
                val chosenName = archiveName.trim().ifBlank { defaultBase }
                val chosenPwd = password
                onDismiss()

                DesktopTaskManager.launchTask(
                    title = if (chosenMode == BatchCompressMode.SINGLE) "批量合并压缩 ($chosenName.$chosenFormat)"
                    else "批量分别压缩 (${sourcesCopy.size} 项 -> ${chosenFormat.uppercase()})",
                    initialDetail = "共 ${sourcesCopy.size} 项",
                    successTitle = "批量压缩完成",
                    errorTitle = "批量压缩失败",
                    successMessage = { created ->
                        if (created.size == 1) "已生成：${created.first().name}"
                        else "已生成 ${created.size} 个 ${chosenFormat.uppercase()} 压缩包"
                    },
                    successActionLabel = "打开所在目录",
                    successAction = { created -> DesktopHelpers.revealInExplorer(created.firstOrNull() ?: defaultDir) },
                    onCompleted = { res -> res.onSuccess { onCompleted(it) } }
                ) { onProgress ->
                    executeBatchCompress(
                        sourceFiles = sourcesCopy,
                        targetDir = defaultDir,
                        format = chosenFormat,
                        mode = chosenMode,
                        singleArchiveName = chosenName,
                        password = chosenPwd,
                        onProgress = onProgress
                    )
                }
            }) {
                Icon(Icons.Default.Archive, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("开始批量压缩")
            }
        }
    }
}

private data class BatchDecompressPrompt(
    val file: File,
    val index: Int,
    val total: Int,
    val isPasswordError: Boolean,
    val errorMessage: String
)

private sealed interface BatchDecompressAction {
    data class Retry(val newPassword: String, val applyToRemaining: Boolean) : BatchDecompressAction
    data object Skip : BatchDecompressAction
    data object Cancel : BatchDecompressAction
}

private data class BatchDecompressSummary(
    val isCancelled: Boolean,
    val successCount: Int,
    val skippedCount: Int,
    val autoSkippedParts: Int,
    val targetDir: File,
    val errorMessage: String? = null
)

/**
 * Android-synced Smart Batch Decompress Dialog ("智能批量解压").
 * Mirrors Android FileManagerArchiveDialogs.kt + ArchiveTaskManager.kt:
 * - Auto-skips secondary split volume parts
 * - Extract into individual subfolders OR one shared date folder (yyyy-MM-dd)
 * - Unified password + common password pills + password manager
 * - Live circular progress + ETA
 * - Interactive failure/password retry prompt with "应用至后续压缩包" checkbox,
 *   "跳过继续解压" (quarantining skipped archive & split parts into "批量解压失败存档"), and "终止批量解压".
 */
@Composable
fun BatchDecompressDialog(
    archiveFiles: List<File>,
    targetDir: File,
    onDismiss: () -> Unit,
    onFinished: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val isDark = LocalDarkTheme.current
    val nativeLoaded = remember { NativeArchiveBridge.isNativeLoaded }
    val filteredArchives = remember(archiveFiles) {
        archiveFiles.filter { it.isFile && !ArchiveEngine.isSecondarySplitPart(it) }
    }
    val autoSkippedPartCount = remember(archiveFiles, filteredArchives) {
        (archiveFiles.size - filteredArchives.size).coerceAtLeast(0)
    }

    var unzipToSameFolder by remember { mutableStateOf(false) }
    val todayFolderName = remember { SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date()) }

    var rememberDecompressPwd by remember { mutableStateOf(AppSettingsStore.isRememberDecompressPassword()) }
    var password by remember {
        mutableStateOf(if (rememberDecompressPwd) AppSettingsStore.getSavedDecompressPassword() else "")
    }
    var saveToCommonList by remember { mutableStateOf(true) }
    var savedCommonPasswords by remember { mutableStateOf(AppSettingsStore.getSavedCommonPasswords()) }
    var showPwd by remember { mutableStateOf(false) }
    var showPasswordManager by remember { mutableStateOf(false) }

    var isRunning by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf(0f) }
    var statusText by remember { mutableStateOf("准备开始批量解压...") }
    var startTimeMs by remember { mutableStateOf(0L) }
    var nowMs by remember { mutableStateOf(System.currentTimeMillis()) }
    var errorPrompt by remember { mutableStateOf<BatchDecompressPrompt?>(null) }
    var pendingAction by remember { mutableStateOf<CompletableDeferred<BatchDecompressAction>?>(null) }
    var summary by remember { mutableStateOf<BatchDecompressSummary?>(null) }
    var activeJob by remember { mutableStateOf<Job?>(null) }

    LaunchedEffect(isRunning) {
        while (isRunning) {
            nowMs = System.currentTimeMillis()
            delay(500L)
        }
    }

    fun startBatchExtraction() {
        AppSettingsStore.setDecompressPasswordMemory(rememberDecompressPwd, password)
        if (saveToCommonList && password.isNotBlank()) {
            savedCommonPasswords = AppSettingsStore.saveCommonPassword(password)
        }
        if (filteredArchives.isEmpty()) {
            summary = BatchDecompressSummary(
                isCancelled = true,
                successCount = 0,
                skippedCount = 0,
                autoSkippedParts = autoSkippedPartCount,
                targetDir = targetDir,
                errorMessage = "未找到有效的独立或首分卷压缩包可供解压。"
            )
            return
        }

        isRunning = true
        progress = 0f
        startTimeMs = System.currentTimeMillis()
        statusText = "智能批量解压加载中..."
        summary = null
        errorPrompt = null

        val total = filteredArchives.size
        val sameFolderMode = unzipToSameFolder
        val initialPwd = password

        activeJob = scope.launch(Dispatchers.IO) {
            var activePassword = initialPwd
            var currentIndex = 0
            var successCount = 0
            var skippedCount = 0
            var isCancelled = false

            try {
                val batchSameDir = if (sameFolderMode) File(targetDir, todayFolderName) else null
                while (currentIndex < total && !isCancelled) {
                    ensureActive()
                    val file = filteredArchives[currentIndex]
                    val destDir = if (sameFolderMode) {
                        batchSameDir!!
                    } else {
                        ArchiveEngine.resolveExtractSubfolderDir(file, targetDir)
                    }

                    val existedInitially = destDir.exists()
                    val initialSnapshot = if (existedInitially && destDir.isDirectory) {
                        destDir.walkTopDown().filter { it.isFile }.map { it.absolutePath }.toSet()
                    } else emptySet()

                    var itemSucceeded = false
                    var usedPasswordForAttempt = activePassword

                    while (!itemSucceeded && !isCancelled) {
                        ensureActive()
                        try {
                            withContext(Dispatchers.Main) {
                                statusText = "正在解压 (${currentIndex + 1}/$total):\n${file.name}"
                            }
                            ArchiveEngine.extractArchiveWithStrategy(
                                archiveFile = file,
                                destDir = destDir,
                                password = usedPasswordForAttempt,
                                codePage = 0,
                                conflictStrategy = ConflictStrategy.RENAME,
                                onProgress = { p, msg ->
                                    val overall = ((currentIndex.toFloat() + p.coerceIn(0f, 1f)) / total.toFloat()).coerceIn(0f, 0.99f)
                                    progress = overall
                                    statusText = "正在解压 (${currentIndex + 1}/$total):\n${file.name}\n$msg"
                                }
                            )
                            itemSucceeded = true
                            successCount++
                            currentIndex++
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (e: Exception) {
                            ArchiveEngine.cleanupFailedExtraction(destDir, existedInitially, initialSnapshot)
                            val isPwdErr = ArchiveEngine.isPasswordRelatedError(e)
                            val deferred = CompletableDeferred<BatchDecompressAction>()
                            withContext(Dispatchers.Main) {
                                pendingAction = deferred
                                errorPrompt = BatchDecompressPrompt(
                                    file = file,
                                    index = currentIndex,
                                    total = total,
                                    isPasswordError = isPwdErr,
                                    errorMessage = e.message ?: "解压发生异常"
                                )
                            }
                            val action = deferred.await()
                            withContext(Dispatchers.Main) {
                                pendingAction = null
                                errorPrompt = null
                            }
                            when (action) {
                                is BatchDecompressAction.Retry -> {
                                    usedPasswordForAttempt = action.newPassword
                                    if (action.applyToRemaining) {
                                        activePassword = action.newPassword
                                    }
                                    if (action.newPassword.isNotBlank()) {
                                        AppSettingsStore.saveCommonPassword(action.newPassword)
                                        withContext(Dispatchers.Main) {
                                            savedCommonPasswords = AppSettingsStore.getSavedCommonPasswords()
                                        }
                                    }
                                }
                                BatchDecompressAction.Skip -> {
                                    val failedDir = File(file.parentFile ?: targetDir, "批量解压失败存档")
                                    runCatching { ArchiveEngine.moveArchiveToDirectory(file, failedDir) }
                                    skippedCount++
                                    currentIndex++
                                    break
                                }
                                BatchDecompressAction.Cancel -> {
                                    isCancelled = true
                                    break
                                }
                            }
                        }
                    }
                }

                DesktopTaskManager.notifyFilesChanged()
                withContext(Dispatchers.Main) {
                    isRunning = false
                    if (!isCancelled) progress = 1f
                    summary = BatchDecompressSummary(
                        isCancelled = isCancelled,
                        successCount = successCount,
                        skippedCount = skippedCount,
                        autoSkippedParts = autoSkippedPartCount,
                        targetDir = targetDir
                    )
                    onFinished()
                }
            } catch (ce: CancellationException) {
                pendingAction?.cancel()
                DesktopTaskManager.notifyFilesChanged()
                withContext(Dispatchers.Main) {
                    isRunning = false
                    errorPrompt = null
                    pendingAction = null
                    summary = BatchDecompressSummary(
                        isCancelled = true,
                        successCount = successCount,
                        skippedCount = skippedCount,
                        autoSkippedParts = autoSkippedPartCount,
                        targetDir = targetDir,
                        errorMessage = "批量解压已终止。"
                    )
                    onFinished()
                }
            } catch (e: Exception) {
                pendingAction?.cancel()
                DesktopTaskManager.notifyFilesChanged()
                withContext(Dispatchers.Main) {
                    isRunning = false
                    errorPrompt = null
                    pendingAction = null
                    summary = BatchDecompressSummary(
                        isCancelled = true,
                        successCount = successCount,
                        skippedCount = skippedCount,
                        autoSkippedParts = autoSkippedPartCount,
                        targetDir = targetDir,
                        errorMessage = "批量解压异常：${e.message ?: e.javaClass.simpleName}"
                    )
                    onFinished()
                }
            }
        }
    }

    BouncyGlassDialog(
        onDismissRequest = { if (!isRunning) onDismiss() },
        width = 620.dp,
        maxHeight = 760.dp
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Unarchive, null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "智能批量解压 (${filteredArchives.size} 个压缩包)",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold
                    )
                    if (nativeLoaded) {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = (if (isDark) Color(0xFF34D399) else Color(0xFF10B981)).copy(alpha = 0.16f)
                        ) {
                            Text(
                                "原生 7-Zip / UnRAR 优先",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (isDark) Color(0xFF34D399) else Color(0xFF047857),
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
                Text(
                    "目标目录：${targetDir.absolutePath}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (!isRunning) {
                IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, "关闭") }
            }
        }
        Spacer(Modifier.height(12.dp))

        when {
            summary != null -> {
                val res = summary!!
                Column(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        if (!res.isCancelled && res.skippedCount == 0) Icons.Default.CheckCircle
                        else if (res.successCount > 0) Icons.Default.Info
                        else Icons.Default.Warning,
                        null,
                        tint = if (!res.isCancelled && res.skippedCount == 0) Color(0xFF10B981) else Color(0xFFF59E0B),
                        modifier = Modifier.size(52.dp)
                    )
                    Text(
                        if (res.isCancelled) "批量解压已停止" else "批量解压完成",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                "成功解压：${res.successCount} 个压缩包",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (isDark) Color(0xFF34D399) else Color(0xFF059669)
                            )
                            if (res.skippedCount > 0) {
                                Text(
                                    "跳过失败：${res.skippedCount} 个（已自动移入原目录「批量解压失败存档」文件夹）",
                                    fontSize = 12.sp,
                                    color = if (isDark) Color(0xFFFBBF24) else Color(0xFFD97706)
                                )
                            }
                            if (res.autoSkippedParts > 0) {
                                Text(
                                    "自动过滤从属分卷：${res.autoSkippedParts} 个",
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            res.errorMessage?.let {
                                Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        OutlinedButton(onClick = { DesktopHelpers.revealInExplorer(res.targetDir) }) {
                            Icon(Icons.Default.FolderOpen, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("打开目标目录")
                        }
                        Spacer(Modifier.width(8.dp))
                        Button(onClick = onDismiss) { Text("完成") }
                    }
                }
            }

            isRunning -> {
                val elapsed = (nowMs - startTimeMs).coerceAtLeast(0L)
                val etaText = DesktopTaskManager.estimateEtaText(progress, elapsed)
                Column(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 18.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.size(104.dp)) {
                        CircularProgressIndicator(
                            progress = { progress.coerceIn(0f, 1f) },
                            strokeWidth = 7.dp,
                            modifier = Modifier.fillMaxSize()
                        )
                        Text(
                            "${(progress * 100).toInt().coerceIn(0, 100)}%",
                            fontWeight = FontWeight.Bold,
                            fontSize = 20.sp,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    Text(
                        statusText,
                        fontSize = 13.sp,
                        textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        Text("已用时 ${DesktopTaskManager.formatDurationCompact(elapsed)}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(etaText, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
                    }
                    Spacer(Modifier.height(6.dp))
                    OutlinedButton(
                        onClick = {
                            pendingAction?.complete(BatchDecompressAction.Cancel)
                            activeJob?.cancel()
                        },
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
                    ) {
                        Icon(Icons.Default.Stop, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("终止批量解压")
                    }
                }
            }

            else -> {
                val scroll = rememberScrollState()
                val setupFocusRequester = remember { FocusRequester() }
                LaunchedEffect(Unit) { runCatching { setupFocusRequester.requestFocus() } }
                Box(modifier = Modifier.weight(1f, fill = false).fillMaxWidth()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .keyboardColumnScroll(scroll, scope, setupFocusRequester, allowHomeEnd = false)
                        .verticalScroll(scroll)
                        .padding(end = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    // Detected archives preview list
                    if (autoSkippedPartCount > 0) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                "已自动识别并过滤 $autoSkippedPartCount 个后续分卷文件，仅对首卷执行完整分卷解压。",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
                            )
                        }
                    }

                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                        modifier = Modifier.fillMaxWidth().heightIn(max = 165.dp)
                    ) {
                        val archiveListState = rememberLazyListState()
                        val listFocusRequester = remember { FocusRequester() }
                        Box(Modifier.fillMaxWidth()) {
                            LazyColumn(
                                state = archiveListState,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .keyboardListScroll(archiveListState, scope, filteredArchives.size, listFocusRequester)
                                    .padding(start = 8.dp, top = 8.dp, bottom = 8.dp, end = 16.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                items(filteredArchives, key = { it.absolutePath }) { f ->
                                    val design = remember(f.name) { ArchiveDesignUtils.getArchiveTypeDesign(f) }
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp, horizontal = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        ArchiveTypeFileIcon(file = f, modifier = Modifier.size(28.dp), iconSize = 16.dp)
                                        Spacer(Modifier.width(8.dp))
                                        Text(f.name, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                        Spacer(Modifier.width(8.dp))
                                        Surface(shape = RoundedCornerShape(5.dp), color = design.containerBgColor) {
                                            Text(design.badgeLabel, fontSize = 10.sp, fontWeight = FontWeight.Bold, color = design.tintColor, modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp))
                                        }
                                        Spacer(Modifier.width(6.dp))
                                        Text(ArchiveEngine.formatFileSize(f.length()), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                            LiquidVerticalScrollbar(archiveListState)
                        }
                    }

                    // Destination Mode — 100% synced with Android
                    Text("解压目录方式:", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                    listOf(
                        false to ("解压到各自独立的文件夹下" to "每个压缩包自动创建独立同名子目录，互不干扰"),
                        true to ("解压到同一个文件夹下" to "所有压缩包统一解压到今日目录「$todayFolderName」中")
                    ).forEach { (sameFlag, pair) ->
                        val selected = unzipToSameFolder == sameFlag
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                            else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                            border = BorderStroke(1.2.dp, if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
                            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { unzipToSameFolder = sameFlag }
                        ) {
                            Row(Modifier.padding(horizontal = 10.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                                RadioButton(selected = selected, onClick = { unzipToSameFolder = sameFlag })
                                Column {
                                    Text(pair.first, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                    Text(pair.second, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }

                    // Common Passwords Bar (Android-synced)
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.Lock, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(15.dp))
                                Spacer(Modifier.width(5.dp))
                                Text("常用提取口令 (点击一键极速填充)：", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                                TextButton(
                                    onClick = { showPasswordManager = true },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                    modifier = Modifier.height(28.dp)
                                ) {
                                    Text("管理口令 (${savedCommonPasswords.size})", fontSize = 11.sp)
                                }
                            }
                            if (savedCommonPasswords.isNotEmpty()) {
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    items(savedCommonPasswords) { pwd ->
                                        val display = if (pwd.length > 5) pwd.take(2) + "..." + pwd.takeLast(2) else pwd
                                        FilterChip(
                                            selected = password == pwd,
                                            onClick = { password = pwd },
                                            label = { Text(display, fontSize = 11.sp) }
                                        )
                                    }
                                }
                            } else {
                                Text("暂无常用口令，可留空直接解压或在遇加密包时输入。", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }

                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        label = { Text("统一解压密码 (选填，留空则无密解压)") },
                        singleLine = true,
                        visualTransformation = if (showPwd) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            IconButton(onClick = { showPwd = !showPwd }) {
                                Icon(if (showPwd) Icons.Default.VisibilityOff else Icons.Default.Visibility, "显隐密码")
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    )

                    Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { rememberDecompressPwd = !rememberDecompressPwd }.padding(end = 4.dp)
                        ) {
                            Checkbox(checked = rememberDecompressPwd, onCheckedChange = { rememberDecompressPwd = it }, modifier = Modifier.size(30.dp))
                            Text("记住密码", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { saveToCommonList = !saveToCommonList }.padding(end = 4.dp)
                        ) {
                            Checkbox(checked = saveToCommonList, onCheckedChange = { saveToCommonList = it }, modifier = Modifier.size(30.dp))
                            Text("保存至常用密码本", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                LiquidVerticalScrollbar(scroll)
                }

                Spacer(Modifier.height(14.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onDismiss) { Text("取消") }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        enabled = filteredArchives.isNotEmpty(),
                        onClick = { startBatchExtraction() }
                    ) {
                        Icon(Icons.Default.Unarchive, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("开始批量解压 (${filteredArchives.size})")
                    }
                }
            }
        }
    }

    // Android-synced Interactive Error / Wrong Password Prompt
    errorPrompt?.let { prompt ->
        var retryPwd by remember(prompt) { mutableStateOf("") }
        var showRetryPwd by remember(prompt) { mutableStateOf(false) }
        var applyToRemaining by remember(prompt) { mutableStateOf(true) }

        val promptScroll = rememberScrollState()
        val promptFocusRequester = remember { FocusRequester() }
        LaunchedEffect(prompt) { runCatching { promptFocusRequester.requestFocus() } }
        BouncyGlassDialog(
            onDismissRequest = { /* Must choose Retry, Skip, or Cancel */ },
            width = 540.dp,
            maxHeight = 640.dp
        ) {
            Box(modifier = Modifier.weight(1f, fill = false).fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .keyboardColumnScroll(promptScroll, scope, promptFocusRequester, allowHomeEnd = false)
                    .verticalScroll(promptScroll)
                    .padding(end = 14.dp)
            ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    if (prompt.isPasswordError) Icons.Default.Lock else Icons.Default.ErrorOutline,
                    null,
                    tint = if (prompt.isPasswordError) Color(0xFFF59E0B) else MaterialTheme.colorScheme.error
                )
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        if (prompt.isPasswordError) "需要密码或密码错误 (${prompt.index + 1}/${prompt.total})"
                        else "压缩包解压失败 (${prompt.index + 1}/${prompt.total})",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        "${prompt.file.name} · ${ArchiveEngine.formatFileSize(prompt.file.length())}",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Spacer(Modifier.height(10.dp))

            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    prompt.errorMessage,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(10.dp)
                )
            }

            if (savedCommonPasswords.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(savedCommonPasswords) { pwd ->
                        val display = if (pwd.length > 5) pwd.take(2) + "..." + pwd.takeLast(2) else pwd
                        AssistChip(onClick = { retryPwd = pwd }, label = { Text(display, fontSize = 11.sp) })
                    }
                }
            }

            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = retryPwd,
                onValueChange = { retryPwd = it },
                label = { Text("重新输入解压密码") },
                singleLine = true,
                visualTransformation = if (showRetryPwd) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = { showRetryPwd = !showRetryPwd }) {
                        Icon(if (showRetryPwd) Icons.Default.VisibilityOff else Icons.Default.Visibility, "显隐")
                    }
                },
                modifier = Modifier.fillMaxWidth()
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { applyToRemaining = !applyToRemaining }.padding(vertical = 4.dp)
            ) {
                Checkbox(checked = applyToRemaining, onCheckedChange = { applyToRemaining = it }, modifier = Modifier.size(30.dp))
                Text("将此密码同时应用至后续压缩包", fontSize = 12.sp)
            }
            Text(
                "选择「跳过继续解压」会将该失败存档移入原目录下的「批量解压失败存档」文件夹。",
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            }
            LiquidVerticalScrollbar(promptScroll)
            }

            Spacer(Modifier.height(14.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                TextButton(
                    onClick = { pendingAction?.complete(BatchDecompressAction.Cancel) },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                ) { Text("终止批量解压") }
                OutlinedButton(onClick = { pendingAction?.complete(BatchDecompressAction.Skip) }) {
                    Text("跳过继续解压")
                }
                Button(onClick = { pendingAction?.complete(BatchDecompressAction.Retry(retryPwd, applyToRemaining)) }) {
                    Text("重新输入密码继续解压")
                }
            }
        }
    }

    if (showPasswordManager) {
        SavedPasswordManagerDialog(
            onDismiss = { showPasswordManager = false },
            onSelectPassword = { selected ->
                password = selected
                showPasswordManager = false
            },
            onChanged = {
                savedCommonPasswords = AppSettingsStore.getSavedCommonPasswords()
            }
        )
    }
}
