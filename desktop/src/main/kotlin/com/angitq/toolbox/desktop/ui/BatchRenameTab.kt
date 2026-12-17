package com.angitq.toolbox.desktop.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.state.ToggleableState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.angitq.toolbox.core.tools.*
import com.angitq.toolbox.desktop.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun BatchRenameTab(
    droppedFiles: List<File>,
    onConsumeDropped: () -> Unit,
    onShowMessage: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    var files by remember { mutableStateOf<List<File>>(emptyList()) }
    var selectedPaths by remember { mutableStateOf<Set<String>>(emptySet()) }
    var template by remember { mutableStateOf("{name}") }
    var findText by remember { mutableStateOf("") }
    var replaceText by remember { mutableStateOf("") }
    var useRegex by remember { mutableStateOf(false) }
    var startIndex by remember { mutableStateOf("1") }
    var step by remember { mutableStateOf("1") }
    var caseMode by remember { mutableStateOf(RenameCaseMode.KEEP) }
    var applyToExt by remember { mutableStateOf(false) }

    var lastBatch by remember { mutableStateOf<List<CompletedRenamePair>>(emptyList()) }
    var isRunning by remember { mutableStateOf(false) }

    LaunchedEffect(droppedFiles) {
        if (droppedFiles.isNotEmpty()) {
            val expanded = droppedFiles.flatMap { f ->
                if (f.isDirectory) f.listFiles()?.toList().orEmpty().sortedBy { it.name.lowercase() } else listOf(f)
            }
            if (expanded.isNotEmpty()) {
                files = (files + expanded).distinctBy { it.absolutePath }
                selectedPaths = selectedPaths + expanded.map { it.absolutePath }
            }
            onConsumeDropped()
        }
    }

    val rule = remember(template, findText, replaceText, useRegex, startIndex, step, caseMode, applyToExt) {
        BatchRenameRule(
            template = template,
            findText = findText,
            replaceText = replaceText,
            useRegex = useRegex,
            startIndex = startIndex.toIntOrNull() ?: 1,
            step = (step.toIntOrNull() ?: 1).coerceAtLeast(1),
            caseMode = caseMode,
            applyToExtension = applyToExt
        )
    }

    val selectedFiles = remember(files, selectedPaths) { files.filter { it.absolutePath in selectedPaths } }
    val selectedPreviews = remember(selectedFiles, rule) { BatchRenameEngine.preview(selectedFiles, rule) }
    val previewByPath = remember(selectedPreviews) { selectedPreviews.associateBy { it.source.absolutePath } }
    val changedCount = remember(selectedPreviews) { selectedPreviews.count { it.changed && it.conflictWarning == null } }
    val conflictCount = remember(selectedPreviews) { selectedPreviews.count { it.conflictWarning != null } }

    Column(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Rule controls card
        LiquidGlassCard(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Default.DriveFileRenameOutline, null, tint = MaterialTheme.colorScheme.primary)
                    Text("批量重命名引擎（两阶段无冲突执行 + 一键撤销）", fontWeight = FontWeight.Bold, fontSize = 15.sp, modifier = Modifier.weight(1f))
                    Button(onClick = {
                        LiquidGlassFilePicker.pickMultipleFiles("选择要批量重命名的文件", allowDirectories = true) { picked ->
                            if (picked.isNotEmpty()) {
                                files = (files + picked).distinctBy { it.absolutePath }
                                selectedPaths = selectedPaths + picked.map { it.absolutePath }
                            }
                        }
                    }) {
                        Icon(Icons.Default.Add, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("添加文件")
                    }
                    OutlinedButton(onClick = {
                        LiquidGlassFilePicker.pickDirectory("导入整个文件夹内文件") { dir ->
                            if (dir != null) {
                                val children = dir.listFiles()?.toList().orEmpty().sortedBy { it.name.lowercase() }
                                files = (files + children).distinctBy { it.absolutePath }
                                selectedPaths = selectedPaths + children.map { it.absolutePath }
                            }
                        }
                    }) { Text("导入文件夹") }
                    if (files.isNotEmpty()) {
                        TextButton(onClick = { files = emptyList(); selectedPaths = emptySet() }) { Text("清空列表") }
                    }
                }

                // Template & quick chips
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = template,
                        onValueChange = { template = it },
                        label = { Text("命名模板（不含后缀）") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = startIndex,
                        onValueChange = { startIndex = it.filter { c -> c.isDigit() || c == '-' } },
                        label = { Text("起始序号") },
                        singleLine = true,
                        modifier = Modifier.width(96.dp)
                    )
                    OutlinedTextField(
                        value = step,
                        onValueChange = { step = it.filter { c -> c.isDigit() } },
                        label = { Text("步长") },
                        singleLine = true,
                        modifier = Modifier.width(80.dp)
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("占位符快捷插入：", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    listOf(
                        "{name}" to "原名",
                        "{num:3}" to "3位序号",
                        "{date}" to "修改日期",
                        "{parent}" to "父目录名",
                        "{parent}_{num:3}" to "目录+序号"
                    ).forEach { (token, label) ->
                        AssistChip(
                            onClick = { template = if (token.contains("_")) token else template + token },
                            label = { Text("$label $token", fontSize = 11.sp) }
                        )
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = findText,
                        onValueChange = { findText = it },
                        label = { Text("查找文本 / 正则") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = replaceText,
                        onValueChange = { replaceText = it },
                        label = { Text("替换为") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = useRegex, onCheckedChange = { useRegex = it })
                        Text("正则", fontSize = 12.sp)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = applyToExt, onCheckedChange = { applyToExt = it })
                        Text("作用于扩展名", fontSize = 12.sp)
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("大小写：", fontSize = 12.sp)
                    RenameCaseMode.entries.forEach { m ->
                        FilterChip(
                            selected = caseMode == m,
                            onClick = { caseMode = m },
                            label = { Text(m.label, fontSize = 11.sp) }
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    if (lastBatch.isNotEmpty()) {
                        OutlinedButton(
                            enabled = !isRunning,
                            onClick = {
                                scope.launch {
                                    isRunning = true
                                    val undone = withContext(Dispatchers.IO) { BatchRenameEngine.undo(lastBatch) }
                                    val restoredFiles = lastBatch.map { File(it.originalPath) }.filter { it.exists() }
                                    files = restoredFiles
                                    selectedPaths = restoredFiles.map { it.absolutePath }.toSet()
                                    lastBatch = emptyList()
                                    isRunning = false
                                    onShowMessage("已撤销上次批量重命名（恢复 $undone 个文件）")
                                }
                            }
                        ) {
                            Icon(Icons.Default.Undo, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("撤销上次 (${lastBatch.size})")
                        }
                    }
                    Button(
                        enabled = !isRunning && changedCount > 0 && conflictCount == 0,
                        onClick = {
                            scope.launch {
                                isRunning = true
                                val done = withContext(Dispatchers.IO) { BatchRenameEngine.execute(selectedPreviews) }
                                lastBatch = done
                                val mapped = done.associate { it.originalPath to File(it.newPath) }
                                files = files.map { mapped[it.absolutePath] ?: it }
                                selectedPaths = selectedPaths.map { mapped[it]?.absolutePath ?: it }.toSet()
                                isRunning = false
                                onShowMessage("批量重命名完成：成功重命名 ${done.size} 个项目")
                            }
                        }
                    ) {
                        Icon(Icons.Default.DoneAll, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("执行重命名 ($changedCount)")
                    }
                }
            }
        }

        // Preview table card
        LiquidGlassCard(modifier = Modifier.weight(1f).fillMaxWidth()) {
            Column(Modifier.fillMaxSize().padding(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (files.isNotEmpty()) {
                        val allChecked = selectedPaths.size == files.size
                        val someChecked = selectedPaths.isNotEmpty() && !allChecked
                        TriStateCheckbox(
                            state = when {
                                allChecked -> ToggleableState.On
                                someChecked -> ToggleableState.Indeterminate
                                else -> ToggleableState.Off
                            },
                            onClick = {
                                selectedPaths = if (allChecked) emptySet() else files.map { it.absolutePath }.toSet()
                            },
                            modifier = Modifier.size(28.dp)
                        )
                        TextButton(
                            onClick = { selectedPaths = if (allChecked) emptySet() else files.map { it.absolutePath }.toSet() },
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                        ) { Text(if (allChecked) "取消全选" else "全选", fontSize = 12.sp) }
                        TextButton(
                            onClick = { selectedPaths = files.map { it.absolutePath }.toSet() - selectedPaths },
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                        ) { Text("反选", fontSize = 12.sp) }
                    }
                    Text(
                        "实时预览（已勾选 ${selectedFiles.size}/${files.size} 项，待变更 $changedCount 项）",
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp,
                        modifier = Modifier.weight(1f)
                    )
                    if (conflictCount > 0) {
                        Text("发现 $conflictCount 处命名冲突，请先调整规则", color = MaterialTheme.colorScheme.error, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
                HorizontalDivider()
                if (files.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("拖入文件或点击上方“添加文件”开始批量重命名", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                } else {
                    val listState = rememberLazyListState()
                    val listFocus = remember { FocusRequester() }
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .keyboardListScroll(listState, scope, files.size, listFocus)
                    ) {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize().padding(end = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        items(files, key = { it.absolutePath }) { f ->
                            val isChecked = f.absolutePath in selectedPaths
                            val p = previewByPath[f.absolutePath]
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = when {
                                    !isChecked -> Color.Transparent
                                    p?.conflictWarning != null -> MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.5f)
                                    p?.changed == true -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
                                    else -> Color.Transparent
                                }
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 5.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Checkbox(
                                        checked = isChecked,
                                        onCheckedChange = { c ->
                                            selectedPaths = if (c) selectedPaths + f.absolutePath else selectedPaths - f.absolutePath
                                        },
                                        modifier = Modifier.size(30.dp)
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text(f.name, fontSize = 12.sp, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Icon(Icons.Default.ArrowForward, null, modifier = Modifier.size(14.dp).padding(horizontal = 2.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Text(
                                        if (isChecked) (p?.targetName ?: f.name) else "（未勾选，保持不变）",
                                        fontSize = 12.sp,
                                        fontWeight = if (isChecked && p?.changed == true) FontWeight.SemiBold else FontWeight.Normal,
                                        color = when {
                                            !isChecked -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f)
                                            p?.conflictWarning != null -> MaterialTheme.colorScheme.error
                                            p?.changed == true -> MaterialTheme.colorScheme.primary
                                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                        modifier = Modifier.weight(1f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    p?.conflictWarning?.takeIf { isChecked }?.let { w ->
                                        Text(w, fontSize = 11.sp, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(start = 8.dp))
                                    }
                                    IconButton(
                                        onClick = {
                                            files = files.filterNot { it.absolutePath == f.absolutePath }
                                            selectedPaths = selectedPaths - f.absolutePath
                                        },
                                        modifier = Modifier.size(28.dp)
                                    ) {
                                        Icon(Icons.Default.Close, "移除", modifier = Modifier.size(14.dp))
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
    }
}
