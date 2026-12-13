package com.angitq.toolbox.desktop.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.angitq.toolbox.core.archive.ArchiveEngine
import com.angitq.toolbox.core.archive.ArchivePreviewEntry
import com.angitq.toolbox.core.archive.RenamePlanItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun FileManagerTab(
    droppedFiles: List<File>,
    onConsumeDropped: () -> Unit,
    onShowMessage: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    val homeDir = remember { File(System.getProperty("user.home", ".")) }
    var currentDir by remember {
        mutableStateOf(
            listOf(File(homeDir, "Downloads"), File(homeDir, "Desktop"), homeDir)
                .firstOrNull { it.exists() && it.isDirectory } ?: homeDir
        )
    }
    var searchQuery by remember { mutableStateOf("") }
    var refreshTrigger by remember { mutableStateOf(0) }
    var selectedPaths by remember { mutableStateOf<Set<String>>(emptySet()) }

    // Operation state
    var busyMessage by remember { mutableStateOf<String?>(null) }
    var busyProgress by remember { mutableStateOf(0f) }

    // Dialog states
    var extractTarget by remember { mutableStateOf<File?>(null) }
    var showCompressDialog by remember { mutableStateOf(false) }
    var previewTarget by remember { mutableStateOf<File?>(null) }
    var previewEntries by remember { mutableStateOf<List<ArchivePreviewEntry>>(emptyList()) }
    var renamePlanItems by remember { mutableStateOf<List<RenamePlanItem>?>(null) }
    var showNewFolderDialog by remember { mutableStateOf(false) }

    // Handle drag & drop from Windows Explorer
    LaunchedEffect(droppedFiles) {
        if (droppedFiles.isNotEmpty()) {
            val first = droppedFiles.first()
            if (first.isDirectory) {
                currentDir = first
                selectedPaths = emptySet()
            } else {
                first.parentFile?.let { currentDir = it }
                selectedPaths = droppedFiles.map { it.absolutePath }.toSet()
                if (droppedFiles.size == 1 && ArchiveEngine.isArchiveOrSplitFile(first)) {
                    extractTarget = first
                }
            }
            onConsumeDropped()
        }
    }

    val entries by produceState<List<File>>(initialValue = emptyList(), currentDir, searchQuery, refreshTrigger) {
        value = withContext(Dispatchers.IO) {
            val raw = currentDir.listFiles()?.toList().orEmpty()
            val filtered = if (searchQuery.isBlank()) raw else raw.filter {
                it.name.contains(searchQuery.trim(), ignoreCase = true)
            }
            filtered.sortedWith(compareBy<File> { !it.isDirectory }.thenBy { it.name.lowercase() })
        }
    }

    val selectedFiles = remember(entries, selectedPaths) {
        entries.filter { it.absolutePath in selectedPaths }
    }

    val driveRoots = remember {
        File.listRoots()?.toList().orEmpty().filter { it.exists() }
    }

    val quickDirs = remember(homeDir) {
        buildList {
            File(homeDir, "Desktop").takeIf { it.exists() }?.let { add("桌面" to it) }
            File(homeDir, "Downloads").takeIf { it.exists() }?.let { add("下载" to it) }
            File(homeDir, "Documents").takeIf { it.exists() }?.let { add("文档" to it) }
            add("主目录" to homeDir)
        }
    }

    Column(modifier = Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // Quick shortcuts & Drive roots
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            quickDirs.forEach { (label, dir) ->
                FilterChip(
                    selected = currentDir.absolutePath == dir.absolutePath,
                    onClick = { currentDir = dir; selectedPaths = emptySet() },
                    label = { Text(label) },
                    leadingIcon = { Icon(Icons.Default.FolderSpecial, contentDescription = null, modifier = Modifier.size(16.dp)) }
                )
            }
            VerticalDivider(modifier = Modifier.height(22.dp))
            driveRoots.forEach { root ->
                AssistChip(
                    onClick = { currentDir = root; selectedPaths = emptySet() },
                    label = { Text(root.path.trimEnd('\\').ifEmpty { root.path }) },
                    leadingIcon = { Icon(Icons.Default.Storage, contentDescription = null, modifier = Modifier.size(16.dp)) }
                )
            }
        }

        // Address bar + Search
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = { currentDir.parentFile?.let { currentDir = it; selectedPaths = emptySet() } },
                enabled = currentDir.parentFile != null
            ) {
                Icon(Icons.Default.ArrowUpward, contentDescription = "上一级目录")
            }
            Surface(
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = currentDir.absolutePath,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = { Text("过滤当前目录...") },
                singleLine = true,
                modifier = Modifier.width(220.dp),
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
                shape = RoundedCornerShape(10.dp)
            )
            IconButton(onClick = {
                DesktopHelpers.pickDirectory("切换到文件夹", currentDir)?.let {
                    currentDir = it; selectedPaths = emptySet()
                }
            }) {
                Icon(Icons.Default.DriveFolderUpload, contentDescription = "选择文件夹")
            }
            IconButton(onClick = { refreshTrigger++ }) {
                Icon(Icons.Default.Refresh, contentDescription = "刷新")
            }
        }

        // Primary action toolbar
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Button(
                onClick = {
                    val target = selectedFiles.firstOrNull { it.isFile }
                    if (target != null) extractTarget = target
                    else onShowMessage("请先选中一个压缩包或分卷文件")
                },
                enabled = selectedFiles.any { it.isFile } && busyMessage == null
            ) {
                Icon(Icons.Default.Unarchive, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("解压选中")
            }

            FilledTonalButton(
                onClick = { showCompressDialog = true },
                enabled = selectedFiles.isNotEmpty() && busyMessage == null
            ) {
                Icon(Icons.Default.Archive, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("压缩打包 (${selectedFiles.size})")
            }

            FilledTonalButton(
                onClick = {
                    val target = selectedFiles.firstOrNull { it.isFile } ?: return@FilledTonalButton
                    scope.launch {
                        busyMessage = "正在读取压缩包目录..."
                        busyProgress = 0.5f
                        val list = withContext(Dispatchers.IO) { ArchiveEngine.listArchiveEntries(target) }
                        busyMessage = null
                        previewEntries = list
                        previewTarget = target
                    }
                },
                enabled = selectedFiles.size == 1 && selectedFiles.first().isFile && busyMessage == null
            ) {
                Icon(Icons.Default.Visibility, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("预览包内文件")
            }

            FilledTonalButton(
                onClick = {
                    scope.launch {
                        busyMessage = "正在进行真伪分卷与二进制魔数深度扫描..."
                        busyProgress = 0.4f
                        val targetList = if (selectedFiles.any { it.isFile }) selectedFiles else entries.filter { it.isFile }
                        val plan = withContext(Dispatchers.IO) { ArchiveEngine.planBatchCorrection(targetList) }
                        busyMessage = null
                        if (plan.isEmpty()) {
                            onShowMessage("检测完成：所选文件的格式与分卷后缀均正常，无需纠错")
                        } else {
                            renamePlanItems = plan
                        }
                    }
                },
                enabled = entries.any { it.isFile } && busyMessage == null
            ) {
                Icon(Icons.Default.AutoFixHigh, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("真伪分卷智能纠错")
            }

            OutlinedButton(onClick = { showNewFolderDialog = true }, enabled = busyMessage == null) {
                Icon(Icons.Default.CreateNewFolder, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("新建文件夹")
            }

            OutlinedButton(
                onClick = { DesktopHelpers.openInSystemExplorer(selectedFiles.firstOrNull() ?: currentDir) }
            ) {
                Icon(Icons.Default.OpenInNew, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("系统打开")
            }

            if (selectedPaths.isNotEmpty()) {
                TextButton(onClick = { selectedPaths = emptySet() }) {
                    Text("取消选择 (${selectedPaths.size})")
                }
            }
        }

        // Progress banner
        busyMessage?.let { msg ->
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
                Column(modifier = Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(msg, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    LinearProgressIndicator(progress = { busyProgress.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                }
            }
        }

        // File list card
        Card(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            if (entries.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("目录为空（支持直接拖入文件或压缩包到窗口）", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                LazyColumn(modifier = Modifier.fillMaxSize()) {
                    items(entries, key = { it.absolutePath }) { file ->
                        val isSelected = file.absolutePath in selectedPaths
                        val isArchive = remember(file.absolutePath, file.length()) {
                            !file.isDirectory && ArchiveEngine.isArchiveOrSplitFile(file)
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(
                                    if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                                    else MaterialTheme.colorScheme.surface
                                )
                                .combinedClickable(
                                    onClick = {
                                        selectedPaths = if (isSelected) selectedPaths - file.absolutePath else selectedPaths + file.absolutePath
                                    },
                                    onDoubleClick = {
                                        if (file.isDirectory) {
                                            currentDir = file
                                            selectedPaths = emptySet()
                                        } else if (isArchive) {
                                            extractTarget = file
                                        } else {
                                            DesktopHelpers.openInSystemExplorer(file)
                                        }
                                    }
                                )
                                .padding(horizontal = 14.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = isSelected,
                                onCheckedChange = { checked ->
                                    selectedPaths = if (checked) selectedPaths + file.absolutePath else selectedPaths - file.absolutePath
                                }
                            )
                            Spacer(Modifier.width(8.dp))
                            Icon(
                                imageVector = when {
                                    file.isDirectory -> Icons.Default.Folder
                                    isArchive -> Icons.Default.FolderZip
                                    else -> Icons.Default.InsertDriveFile
                                },
                                contentDescription = null,
                                tint = when {
                                    file.isDirectory -> MaterialTheme.colorScheme.primary
                                    isArchive -> MaterialTheme.colorScheme.secondary
                                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                modifier = Modifier.size(22.dp)
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = file.name,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = if (file.isDirectory) FontWeight.SemiBold else FontWeight.Normal,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (isArchive) {
                                    Text(
                                        text = "压缩包/分卷 · 双击解压",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.secondary
                                    )
                                }
                            }
                            Text(
                                text = if (file.isDirectory) "文件夹" else ArchiveEngine.formatFileSize(file.length()),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.width(100.dp)
                            )
                            if (isArchive) {
                                TextButton(onClick = { extractTarget = file }) {
                                    Text("解压")
                                }
                            }
                        }
                        HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))
                    }
                }
            }
        }
    }

    // Extract dialog
    extractTarget?.let { target ->
        var password by remember(target) { mutableStateOf("") }
        var codePage by remember(target) { mutableStateOf(0) }
        var destPath by remember(target) {
            val cleanBase = ArchiveEngine.getBaseCleanName(target).substringBeforeLast('.')
            mutableStateOf(File(target.parentFile ?: currentDir, cleanBase.ifBlank { "extracted" }).absolutePath)
        }
        AlertDialog(
            onDismissRequest = { extractTarget = null },
            title = { Text("解压压缩包") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("源文件：${target.name}", style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(
                        value = destPath,
                        onValueChange = { destPath = it },
                        label = { Text("解压输出目录") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        trailingIcon = {
                            IconButton(onClick = {
                                DesktopHelpers.pickDirectory("选择解压目标目录", File(destPath).parentFile)?.let {
                                    destPath = it.absolutePath
                                }
                            }) { Icon(Icons.Default.FolderOpen, contentDescription = "浏览") }
                        }
                    )
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        label = { Text("解压密码（无密码可留空）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("文件名编码：", style = MaterialTheme.typography.bodySmall)
                        listOf(0 to "自动", 936 to "GBK/中文", 950 to "Big5", 932 to "Shift-JIS").forEach { (cp, lbl) ->
                            FilterChip(selected = codePage == cp, onClick = { codePage = cp }, label = { Text(lbl) })
                        }
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    val outDir = File(destPath)
                    val pwd = password
                    val cp = codePage
                    extractTarget = null
                    scope.launch {
                        busyMessage = "正在解压 ${target.name}..."
                        busyProgress = 0.05f
                        val err = withContext(Dispatchers.IO) {
                            runCatching {
                                ArchiveEngine.extractArchive(target, outDir, pwd, cp) { p, m ->
                                    busyProgress = p
                                    busyMessage = m
                                }
                            }.exceptionOrNull()
                        }
                        busyMessage = null
                        refreshTrigger++
                        if (err == null) {
                            onShowMessage("解压成功！已输出至：${outDir.absolutePath}")
                        } else {
                            onShowMessage("解压失败：${err.message}")
                        }
                    }
                }) { Text("开始解压") }
            },
            dismissButton = { TextButton(onClick = { extractTarget = null }) { Text("取消") } }
        )
    }

    // Compress dialog
    if (showCompressDialog) {
        val defaultName = remember(selectedFiles) {
            if (selectedFiles.size == 1) selectedFiles.first().nameWithoutExtension.ifBlank { selectedFiles.first().name }
            else "archive_${System.currentTimeMillis() % 10000}"
        }
        var archiveName by remember { mutableStateOf(defaultName) }
        var format by remember { mutableStateOf("zip") }
        var password by remember { mutableStateOf("") }
        var splitMbText by remember { mutableStateOf("") }
        var level by remember { mutableStateOf(5) }
        AlertDialog(
            onDismissRequest = { showCompressDialog = false },
            title = { Text("压缩打包 (${selectedFiles.size} 项)") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = archiveName,
                        onValueChange = { archiveName = it },
                        label = { Text("压缩包文件名（不含后缀）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                        listOf("zip", "7z", "tar", "gz", "bz2", "xz", "wim").forEach { fmt ->
                            FilterChip(selected = format == fmt, onClick = { format = fmt }, label = { Text(fmt.uppercase()) })
                        }
                    }
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        label = { Text("加密密码（可选，7z/zip 支持）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = splitMbText,
                        onValueChange = { splitMbText = it.filter { c -> c.isDigit() } },
                        label = { Text("分卷大小 (MB，留空为不分卷)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text("压缩等级：$level (0=存储, 5=标准, 9=极限)", style = MaterialTheme.typography.bodySmall)
                    Slider(value = level.toFloat(), onValueChange = { level = it.toInt() }, valueRange = 0f..9f, steps = 8)
                }
            },
            confirmButton = {
                Button(onClick = {
                    val destFile = File(currentDir, "$archiveName.$format")
                    val splitBytes = (splitMbText.toLongOrNull() ?: 0L) * 1024L * 1024L
                    val srcList = selectedFiles.toList()
                    val fmt = format
                    val pwd = password
                    val lv = level
                    showCompressDialog = false
                    scope.launch {
                        busyMessage = "正在压缩 ${destFile.name}..."
                        busyProgress = 0.05f
                        val err = withContext(Dispatchers.IO) {
                            runCatching {
                                ArchiveEngine.compressArchive(
                                    sourceFiles = srcList,
                                    destFile = destFile,
                                    format = fmt,
                                    password = pwd,
                                    level = lv,
                                    volumeSizeBytes = splitBytes
                                ) { p, m ->
                                    busyProgress = p
                                    busyMessage = m
                                }
                            }.exceptionOrNull()
                        }
                        busyMessage = null
                        refreshTrigger++
                        if (err == null) onShowMessage("压缩完成：${destFile.name}")
                        else onShowMessage("压缩失败：${err.message}")
                    }
                }) { Text("开始压缩") }
            },
            dismissButton = { TextButton(onClick = { showCompressDialog = false }) { Text("取消") } }
        )
    }

    // Archive preview dialog
    previewTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { previewTarget = null },
            title = { Text("压缩包内容预览 (${previewEntries.size} 项)") },
            text = {
                Box(modifier = Modifier.width(520.dp).height(360.dp)) {
                    if (previewEntries.isEmpty()) {
                        Text("未能读取条目（可能需要密码或依赖原生引擎）", modifier = Modifier.align(Alignment.Center))
                    } else {
                        LazyColumn {
                            items(previewEntries) { entry ->
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = (if (entry.isDirectory) "📁 " else "📄 ") + entry.name,
                                        style = MaterialTheme.typography.bodySmall,
                                        modifier = Modifier.weight(1f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = if (entry.isDirectory) "" else ArchiveEngine.formatFileSize(entry.size),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(onClick = { previewTarget = null; extractTarget = target }) { Text("去解压") }
            },
            dismissButton = { TextButton(onClick = { previewTarget = null }) { Text("关闭") } }
        )
    }

    // Batch smart split/format correction preview dialog
    renamePlanItems?.let { plan ->
        AlertDialog(
            onDismissRequest = { renamePlanItems = null },
            title = { Text("真伪分卷智能纠错方案 (${plan.size} 项)") },
            text = {
                Box(modifier = Modifier.width(560.dp).height(340.dp)) {
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(plan) { item ->
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                            ) {
                                Column(modifier = Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text("${item.sourceFile.name}  →  ${item.targetName}", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodySmall)
                                    Text(item.reason, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    val itemsToApply = plan
                    renamePlanItems = null
                    scope.launch {
                        val count = withContext(Dispatchers.IO) { ArchiveEngine.applyBatchRenamePlan(itemsToApply) }
                        refreshTrigger++
                        selectedPaths = emptySet()
                        onShowMessage("已完成安全两阶段重命名，成功纠错 $count 个文件")
                    }
                }) { Text("确认执行纠错") }
            },
            dismissButton = { TextButton(onClick = { renamePlanItems = null }) { Text("取消") } }
        )
    }

    // New folder dialog
    if (showNewFolderDialog) {
        var folderName by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showNewFolderDialog = false },
            title = { Text("新建文件夹") },
            text = {
                OutlinedTextField(
                    value = folderName,
                    onValueChange = { folderName = it },
                    label = { Text("文件夹名称") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(onClick = {
                    val err = ArchiveEngine.validateFileName(folderName)
                    if (err != null) {
                        onShowMessage(err)
                    } else {
                        File(currentDir, folderName.trim()).mkdirs()
                        refreshTrigger++
                        showNewFolderDialog = false
                    }
                }) { Text("创建") }
            },
            dismissButton = { TextButton(onClick = { showNewFolderDialog = false }) { Text("取消") } }
        )
    }
}
