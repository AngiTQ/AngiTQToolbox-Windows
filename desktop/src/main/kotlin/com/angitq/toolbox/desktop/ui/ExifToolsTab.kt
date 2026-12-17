package com.angitq.toolbox.desktop.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.angitq.toolbox.core.archive.ArchiveEngine
import com.angitq.toolbox.core.tools.ExifSummary
import com.angitq.toolbox.core.tools.ExifToolEngine
import com.angitq.toolbox.desktop.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun ExifToolsTab(
    droppedFiles: List<File>,
    onConsumeDropped: () -> Unit,
    onShowMessage: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    var selectedFiles by remember { mutableStateOf<List<File>>(emptyList()) }
    var currentFile by remember { mutableStateOf<File?>(null) }
    var summary by remember { mutableStateOf<ExifSummary?>(null) }
    var previewBitmap by remember { mutableStateOf<ImageBitmap?>(null) }

    var editDate by remember { mutableStateOf("") }
    var editMake by remember { mutableStateOf("") }
    var editModel by remember { mutableStateOf("") }
    var editSoftware by remember { mutableStateOf("") }
    var isBusy by remember { mutableStateOf(false) }

    fun loadFile(file: File) {
        currentFile = file
        scope.launch {
            isBusy = true
            val (s, bmp) = withContext(Dispatchers.IO) {
                val info = runCatching { ExifToolEngine.readSummary(file) }.getOrNull()
                val img = DesktopHelpers.loadImageBitmap(file)
                info to img
            }
            summary = s
            previewBitmap = bmp
            if (s != null) {
                editDate = s.dateTimeOriginal
                editMake = s.make
                editModel = s.model
                editSoftware = s.software
            }
            isBusy = false
        }
    }

    LaunchedEffect(droppedFiles) {
        if (droppedFiles.isNotEmpty()) {
            val imgs = droppedFiles.filter { it.isFile }
            if (imgs.isNotEmpty()) {
                selectedFiles = imgs
                loadFile(imgs.first())
            }
            onConsumeDropped()
        }
    }

    val mainScroll = rememberScrollState()
    Box(modifier = Modifier.fillMaxSize()) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(mainScroll)
            .padding(start = 16.dp, top = 16.dp, bottom = 16.dp, end = 22.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Header selection card
        LiquidGlassCard(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(Icons.Default.CameraAlt, null, tint = MaterialTheme.colorScheme.primary)
                Column(Modifier.weight(1f)) {
                    Text("EXIF 照片元数据编辑 & 隐私去 GPS 工具", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    Text(
                        "无损读写 JPEG EXIF（不重新压缩图像画质）、一键清除 GPS 隐私坐标、EXIF 克隆与日期修复",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Button(onClick = {
                    LiquidGlassFilePicker.pickMultipleFiles(
                        title = "选择图片文件",
                        filterDesc = "图片文件",
                        extensions = listOf("jpg", "jpeg", "png", "webp", "tif", "tiff")
                    ) { picked ->
                        if (picked.isNotEmpty()) {
                            selectedFiles = picked
                            loadFile(picked.first())
                        }
                    }
                }) {
                    Icon(Icons.Default.PhotoLibrary, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("选择图片")
                }
            }
        }

        if (currentFile == null) {
            LiquidGlassCard(modifier = Modifier.fillMaxWidth()) {
                Box(Modifier.fillMaxWidth().padding(40.dp), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Default.ImageSearch, null, modifier = Modifier.size(44.dp), tint = MaterialTheme.colorScheme.primary)
                        Text("拖入或选择一张/多张 JPEG 照片查看和无损修改 EXIF", fontWeight = FontWeight.Medium)
                        Text("多选照片时可使用下方“批量去 GPS”一键清理整批图片位置隐私", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            return@Column
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            // Left: Thumbnail & quick summary
            LiquidGlassCard(modifier = Modifier.width(300.dp)) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(210.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)),
                        contentAlignment = Alignment.Center
                    ) {
                        val bmp = previewBitmap
                        if (bmp != null) {
                            Image(bmp, currentFile!!.name, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
                        } else {
                            Icon(Icons.Default.Image, null, modifier = Modifier.size(48.dp))
                        }
                    }

                    Text(currentFile!!.name, fontWeight = FontWeight.Bold, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    summary?.let { s ->
                        Text("尺寸：${s.width} × ${s.height} · ${ArchiveEngine.formatFileSize(s.file.length())}", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("文件修改时间：${DesktopHelpers.formatDateTime(s.lastModifiedMillis)}", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = if (s.hasGps) MaterialTheme.colorScheme.errorContainer else Color(0x2210B981),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                if (s.hasGps) "包含 GPS 定位：${"%.5f".format(s.gpsLat ?: 0.0)}, ${"%.5f".format(s.gpsLon ?: 0.0)}"
                                else "未检测到 GPS 定位隐私信息",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (s.hasGps) MaterialTheme.colorScheme.error else Color(0xFF059669),
                                modifier = Modifier.padding(8.dp)
                            )
                        }
                    }
                    if (selectedFiles.size > 1) {
                        Text("已排队 ${selectedFiles.size} 张图片（当前预览第 1 张）", fontSize = 11.sp, color = MaterialTheme.colorScheme.primary)
                    }
                }
            }

            // Right: Editor & Actions
            LiquidGlassCard(modifier = Modifier.weight(1f)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("无损 EXIF 字段编辑（仅 JPEG 支持写回）", fontWeight = FontWeight.Bold, fontSize = 14.sp)

                    OutlinedTextField(
                        value = editDate,
                        onValueChange = { editDate = it },
                        label = { Text("拍摄时间 DateTimeOriginal (格式: yyyy:MM:dd HH:mm:ss)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedTextField(
                            value = editMake,
                            onValueChange = { editMake = it },
                            label = { Text("相机品牌 (Make)") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = editModel,
                            onValueChange = { editModel = it },
                            label = { Text("设备型号 (Model)") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    OutlinedTextField(
                        value = editSoftware,
                        onValueChange = { editSoftware = it },
                        label = { Text("软件标识 (Software)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    val editable = summary?.isJpegEditable == true
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(
                            enabled = editable && !isBusy,
                            onClick = {
                                val f = currentFile ?: return@Button
                                scope.launch {
                                    isBusy = true
                                    val res = withContext(Dispatchers.IO) {
                                        runCatching {
                                            ExifToolEngine.editJpegExif(
                                                file = f,
                                                dateTimeOriginal = editDate,
                                                make = editMake,
                                                model = editModel,
                                                software = editSoftware
                                            )
                                        }
                                    }
                                    isBusy = false
                                    if (res.isSuccess) {
                                        onShowMessage("已无损保存 EXIF 元数据：${f.name}")
                                        loadFile(f)
                                    } else {
                                        onShowMessage("保存失败：${res.exceptionOrNull()?.message}")
                                    }
                                }
                            }
                        ) {
                            Icon(Icons.Default.Save, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("无损保存 EXIF")
                        }

                        OutlinedButton(
                            enabled = editable && !isBusy,
                            onClick = {
                                val targets = selectedFiles.filter { it.extension.lowercase() in setOf("jpg", "jpeg") }.ifEmpty { listOfNotNull(currentFile) }
                                scope.launch {
                                    isBusy = true
                                    val ok = withContext(Dispatchers.IO) {
                                        targets.count { runCatching { ExifToolEngine.stripGps(it) }.getOrDefault(false) }
                                    }
                                    isBusy = false
                                    onShowMessage("已清除 $ok / ${targets.size} 张图片的 GPS 位置隐私")
                                    currentFile?.let { loadFile(it) }
                                }
                            }
                        ) {
                            Icon(Icons.Default.LocationOff, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(if (selectedFiles.size > 1) "批量去 GPS (${selectedFiles.size})" else "一键去 GPS")
                        }

                        OutlinedButton(
                            enabled = editable && !isBusy,
                            onClick = {
                                val f = currentFile ?: return@OutlinedButton
                                scope.launch {
                                    isBusy = true
                                    val ok = withContext(Dispatchers.IO) {
                                        runCatching { ExifToolEngine.stripAllExif(f) }.getOrDefault(false)
                                    }
                                    isBusy = false
                                    onShowMessage(if (ok) "已清空全部 EXIF 元数据" else "清空失败")
                                    loadFile(f)
                                }
                            }
                        ) {
                            Text("清空全部 EXIF", color = MaterialTheme.colorScheme.error)
                        }
                    }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                    Text("进阶同步与克隆工具", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            enabled = editable && !isBusy,
                            onClick = {
                                val target = currentFile ?: return@OutlinedButton
                                LiquidGlassFilePicker.pickSingleFile(
                                    title = "选择要复制 EXIF 来源的 JPEG 图片",
                                    filterDesc = "JPEG 图片",
                                    extensions = listOf("jpg", "jpeg")
                                ) { src ->
                                    if (src != null) {
                                        scope.launch {
                                            isBusy = true
                                            val ok = withContext(Dispatchers.IO) {
                                                runCatching { ExifToolEngine.copyExif(src, target) }.getOrDefault(false)
                                            }
                                            isBusy = false
                                            onShowMessage(if (ok) "已从 ${src.name} 克隆 EXIF 到 ${target.name}" else "克隆 EXIF 失败")
                                            loadFile(target)
                                        }
                                    }
                                }
                            }
                        ) { Text("从另一张照片克隆 EXIF") }

                        OutlinedButton(
                            enabled = !isBusy,
                            onClick = {
                                val targets = selectedFiles.ifEmpty { listOfNotNull(currentFile) }
                                scope.launch {
                                    isBusy = true
                                    val ok = withContext(Dispatchers.IO) {
                                        targets.count { runCatching { ExifToolEngine.syncFileDateFromExif(it) }.getOrDefault(false) }
                                    }
                                    isBusy = false
                                    onShowMessage("已根据 EXIF 拍摄时间修复 $ok 个文件的系统修改日期")
                                    currentFile?.let { loadFile(it) }
                                }
                            }
                        ) { Text("用 EXIF 修复文件日期") }

                        OutlinedButton(
                            enabled = editable && !isBusy,
                            onClick = {
                                val f = currentFile ?: return@OutlinedButton
                                scope.launch {
                                    isBusy = true
                                    val ok = withContext(Dispatchers.IO) {
                                        runCatching { ExifToolEngine.writeExifDateFromFileModified(f) }.getOrDefault(false)
                                    }
                                    isBusy = false
                                    onShowMessage(if (ok) "已将文件修改时间写入 EXIF 拍摄时间" else "写入失败")
                                    loadFile(f)
                                }
                            }
                        ) { Text("文件日期写入 EXIF") }
                    }
                }
            }
        }
    }
        LiquidVerticalScrollbar(mainScroll)
    }
}
