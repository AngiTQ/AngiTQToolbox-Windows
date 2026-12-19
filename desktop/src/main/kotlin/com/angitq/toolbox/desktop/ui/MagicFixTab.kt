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
import com.angitq.toolbox.core.archive.ArchiveEngine
import com.angitq.toolbox.core.archive.FileDetector
import com.angitq.toolbox.desktop.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private data class MagicFixItem(
    val file: File,
    val detectedExt: String?,
    val suggestedName: String?,
    val isEncryptedVideoPng: Boolean
)

@Composable
fun MagicFixTab(
    droppedFiles: List<File>,
    onConsumeDropped: () -> Unit,
    onShowMessage: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    var items by remember { mutableStateOf<List<MagicFixItem>>(emptyList()) }
    var selectedPaths by remember { mutableStateOf<Set<String>>(emptySet()) }
    var isScanning by remember { mutableStateOf(false) }

    fun scanFiles(input: List<File>) {
        val flat = input.flatMap { f ->
            if (f.isDirectory) f.listFiles()?.filter { it.isFile }.orEmpty() else if (f.isFile) listOf(f) else emptyList()
        }.distinctBy { it.absolutePath }
        if (flat.isEmpty()) return

        scope.launch {
            isScanning = true
            val scanned = withContext(Dispatchers.IO) {
                val batchFixes = FileDetector.resolveBatchCorrectedFileNames(flat)
                flat.map { f ->
                    val ext = runCatching { FileDetector.detectExtension(f) }.getOrNull()
                    val enc = runCatching { FileDetector.isEncryptedVideoPng(f) }.getOrDefault(false)
                    MagicFixItem(
                        file = f,
                        detectedExt = ext,
                        suggestedName = batchFixes[f.absolutePath],
                        isEncryptedVideoPng = enc
                    )
                }
            }
            items = scanned
            selectedPaths = scanned.filter { it.suggestedName != null }.map { it.file.absolutePath }.toSet()
            isScanning = false
            val fixable = scanned.count { it.suggestedName != null }
            onShowMessage("魔数深度扫描完成：共 ${scanned.size} 个文件，发现 $fixable 个后缀异常或乱码分卷")
        }
    }

    LaunchedEffect(droppedFiles) {
        if (droppedFiles.isNotEmpty()) {
            scanFiles(droppedFiles)
            onConsumeDropped()
        }
    }

    val fixableItems = remember(items) { items.filter { it.suggestedName != null } }
    val selectedFixableItems = remember(fixableItems, selectedPaths) { fixableItems.filter { it.file.absolutePath in selectedPaths } }

    Column(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        LiquidGlassCard(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Default.AutoFixHigh, null, tint = MaterialTheme.colorScheme.primary)
                Column(Modifier.weight(1f)) {
                    Text("二进制魔数识别 & 乱码/伪装后缀一键修复", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    Text(
                        "同步 Android FileDetector 与 SplitArchiveBinaryCorrector 引擎，支持 Office 与压缩包双向伪装智能识别、乱码分卷、无后缀媒体文件一键还原",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Button(enabled = !isScanning, onClick = {
                    LiquidGlassFilePicker.pickMultipleFiles("选择要魔数检测的文件", allowDirectories = true) { picked ->
                        if (picked.isNotEmpty()) scanFiles(picked)
                    }
                }) {
                    Icon(Icons.Default.FindInPage, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("扫描文件")
                }
                OutlinedButton(enabled = !isScanning, onClick = {
                    LiquidGlassFilePicker.pickDirectory("扫描整个目录内文件") { dir ->
                        if (dir != null) scanFiles(listOf(dir))
                    }
                }) { Text("扫描目录") }
                Button(
                    enabled = !isScanning && selectedFixableItems.isNotEmpty(),
                    onClick = {
                        val chosenPaths = selectedPaths.toSet()
                        scope.launch {
                            isScanning = true
                            var fixed = 0
                            val nextFiles = mutableListOf<File>()
                            withContext(Dispatchers.IO) {
                                for (it in items) {
                                    val sug = it.suggestedName
                                    if (sug != null && it.file.absolutePath in chosenPaths) {
                                        val dest = File(it.file.parentFile, sug)
                                        if (!dest.exists() && it.file.renameTo(dest)) {
                                            fixed++
                                            nextFiles.add(dest)
                                        } else {
                                            nextFiles.add(it.file)
                                        }
                                    } else {
                                        nextFiles.add(it.file)
                                    }
                                }
                            }
                            isScanning = false
                            onShowMessage("批量修复完成：成功修正 $fixed 个选中文件的真实后缀 / 分卷名")
                            scanFiles(nextFiles)
                        }
                    }
                ) {
                    Icon(Icons.Default.Build, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("修复选中 (${selectedFixableItems.size})")
                }
            }
        }

        if (isScanning) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }

        LiquidGlassCard(modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (items.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Default.VerifiedUser, null, modifier = Modifier.size(44.dp), tint = MaterialTheme.colorScheme.primary)
                        Text("拖入疑似后缀损坏、被修改后缀或网盘乱码分卷的文件", fontWeight = FontWeight.Medium)
                        Text("支持 ZIP / RAR4 / RAR5 / 7Z / TAR / GZ / PNG / JPG / WebP / MP4 / MKV / PDF / APK 等 40+ 二进制魔数", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            } else {
                val listState = rememberLazyListState()
                val listFocus = remember { FocusRequester() }
                LaunchedEffect(items.size) {
                    if (items.isNotEmpty()) runCatching { listFocus.requestFocus() }
                }
                Column(Modifier.fillMaxSize()) {
                if (fixableItems.isNotEmpty()) {
                    val allFixSel = selectedFixableItems.size == fixableItems.size
                    val someFixSel = selectedFixableItems.isNotEmpty() && !allFixSel
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        TriStateCheckbox(
                            state = when {
                                allFixSel -> ToggleableState.On
                                someFixSel -> ToggleableState.Indeterminate
                                else -> ToggleableState.Off
                            },
                            onClick = {
                                selectedPaths = if (allFixSel) emptySet()
                                else fixableItems.map { it.file.absolutePath }.toSet()
                            },
                            modifier = Modifier.size(28.dp)
                        )
                        TextButton(
                            onClick = {
                                selectedPaths = if (allFixSel) emptySet()
                                else fixableItems.map { it.file.absolutePath }.toSet()
                            },
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                        ) { Text(if (allFixSel) "取消全选" else "全选可修复 (${fixableItems.size})", fontSize = 12.sp) }
                        TextButton(
                            onClick = {
                                val allFix = fixableItems.map { it.file.absolutePath }.toSet()
                                selectedPaths = allFix - selectedPaths
                            },
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                        ) { Text("反选", fontSize = 12.sp) }
                        Spacer(Modifier.weight(1f))
                        Text(
                            "已勾选 ${selectedFixableItems.size} / ${fixableItems.size} 个可修复文件",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.Medium
                        )
                    }
                    HorizontalDivider()
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .keyboardListScroll(listState, scope, items.size, listFocus)
                ) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize().padding(start = 12.dp, top = 12.dp, bottom = 12.dp, end = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(items, key = { it.file.absolutePath }) { item ->
                        val isFixable = item.suggestedName != null
                        val isChecked = isFixable && item.file.absolutePath in selectedPaths
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (isChecked) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.48f)
                            else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(
                                    checked = isChecked,
                                    enabled = isFixable,
                                    onCheckedChange = { c ->
                                        selectedPaths = if (c) selectedPaths + item.file.absolutePath else selectedPaths - item.file.absolutePath
                                    },
                                    modifier = Modifier.size(30.dp)
                                )
                                Spacer(Modifier.width(4.dp))
                                Icon(
                                    if (item.suggestedName != null) Icons.Default.AutoFixHigh else Icons.Default.CheckCircle,
                                    null,
                                    tint = if (item.suggestedName != null) MaterialTheme.colorScheme.primary else Color(0xFF10B981)
                                )
                                Spacer(Modifier.width(10.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(item.file.name, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    val detLabel = when {
                                        item.isEncryptedVideoPng -> "检测到 AngiTQ 加密伪装 PNG (_ANGITQ_MENC_)"
                                        item.detectedExt != null -> "真实魔数格式：.${item.detectedExt} · ${ArchiveEngine.formatFileSize(item.file.length())}"
                                        else -> "未识别到已知二进制魔数 · ${ArchiveEngine.formatFileSize(item.file.length())}"
                                    }
                                    Text(detLabel, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    item.suggestedName?.let { sug ->
                                        Text("建议修复为：$sug", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                                    }
                                }
                                item.suggestedName?.let { sug ->
                                    Button(onClick = {
                                        val dest = File(item.file.parentFile, sug)
                                        if (!dest.exists() && item.file.renameTo(dest)) {
                                            onShowMessage("已修复：${dest.name}")
                                            items = items.map {
                                                if (it.file.absolutePath == item.file.absolutePath) it.copy(file = dest, suggestedName = null) else it
                                            }
                                        } else {
                                            onShowMessage("修复失败：目标文件已存在或被占用")
                                        }
                                    }) { Text("修复此项", fontSize = 12.sp) }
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
