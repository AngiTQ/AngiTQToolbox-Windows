package com.angitq.toolbox.desktop.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import com.angitq.toolbox.desktop.theme.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.angitq.toolbox.core.tools.ConfusionAlgorithm
import com.angitq.toolbox.core.tools.ImageConfusionEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

@Composable
fun ImageConfusionTab(
    droppedFiles: List<File>,
    onConsumeDropped: () -> Unit,
    onShowMessage: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    var selectedFiles by remember { mutableStateOf<List<File>>(emptyList()) }
    var algorithm by remember { mutableStateOf(ConfusionAlgorithm.TOMATO) }
    var keyText by remember { mutableStateOf(ConfusionAlgorithm.TOMATO.defaultKey) }

    var originalPreview by remember { mutableStateOf<ImageBitmap?>(null) }
    var processedImage by remember { mutableStateOf<BufferedImage?>(null) }
    var processedPreview by remember { mutableStateOf<ImageBitmap?>(null) }
    var isProcessing by remember { mutableStateOf(false) }

    fun loadFirstPreview(files: List<File>) {
        val first = files.firstOrNull { it.isFile } ?: return
        scope.launch {
            val bmp = withContext(Dispatchers.IO) {
                runCatching { ImageIO.read(first)?.toComposeImageBitmap() }.getOrNull()
            }
            originalPreview = bmp
            processedImage = null
            processedPreview = null
        }
    }

    LaunchedEffect(droppedFiles) {
        if (droppedFiles.isNotEmpty()) {
            val imgs = droppedFiles.filter { it.isFile }
            if (imgs.isNotEmpty()) {
                selectedFiles = imgs
                loadFirstPreview(imgs)
            }
            onConsumeDropped()
        }
    }

    val mainScroll = rememberScrollState()
    Box(modifier = Modifier.fillMaxSize()) {
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(mainScroll).padding(start = 20.dp, top = 20.dp, bottom = 20.dp, end = 26.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text("图片像素混淆与还原（6 种算法）", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text(
            "与 Android 端 AngiTQ工具箱 完全同源，像素级无损互通（输出为无损 PNG 格式以确保完美还原）。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        // Algorithm selector
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            ConfusionAlgorithm.entries.forEach { algo ->
                FilterChip(
                    selected = algorithm == algo,
                    onClick = {
                        algorithm = algo
                        keyText = algo.defaultKey
                    },
                    label = { Text(algo.displayName) }
                )
            }
        }

        // Controls row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedButton(onClick = {
                val picked = DesktopHelpers.pickMultipleFiles("选择图片（支持单张预览或多张批处理）")
                if (picked.isNotEmpty()) {
                    selectedFiles = picked
                    loadFirstPreview(picked)
                }
            }) {
                Icon(Icons.Default.PhotoLibrary, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("选择图片 (${selectedFiles.size})")
            }

            OutlinedTextField(
                value = keyText,
                onValueChange = { keyText = it },
                label = { Text("混淆密钥") },
                supportingText = { Text(algorithm.hint) },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )

            Button(
                onClick = {
                    val first = selectedFiles.firstOrNull() ?: return@Button
                    scope.launch {
                        isProcessing = true
                        val res = withContext(Dispatchers.IO) {
                            runCatching {
                                val src = ImageIO.read(first) ?: error("无法解码图片")
                                ImageConfusionEngine.processImage(src, algorithm, keyText, decrypt = false)
                            }
                        }
                        isProcessing = false
                        res.onSuccess { out ->
                            processedImage = out
                            processedPreview = out.toComposeImageBitmap()
                            onShowMessage("混淆预览已生成（点击保存或批量导出）")
                        }.onFailure { onShowMessage("混淆失败：${it.message}") }
                    }
                },
                enabled = selectedFiles.isNotEmpty() && !isProcessing
            ) {
                Icon(Icons.Default.Shuffle, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("混淆预览")
            }

            FilledTonalButton(
                onClick = {
                    val first = selectedFiles.firstOrNull() ?: return@FilledTonalButton
                    scope.launch {
                        isProcessing = true
                        val res = withContext(Dispatchers.IO) {
                            runCatching {
                                val src = ImageIO.read(first) ?: error("无法解码图片")
                                ImageConfusionEngine.processImage(src, algorithm, keyText, decrypt = true)
                            }
                        }
                        isProcessing = false
                        res.onSuccess { out ->
                            processedImage = out
                            processedPreview = out.toComposeImageBitmap()
                            onShowMessage("还原预览已生成")
                        }.onFailure { onShowMessage("还原失败：${it.message}") }
                    }
                },
                enabled = selectedFiles.isNotEmpty() && !isProcessing
            ) {
                Icon(Icons.Default.Restore, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("还原预览")
            }
        }

        // Save / Batch export bar
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(
                onClick = {
                    val outImg = processedImage ?: return@Button
                    val first = selectedFiles.firstOrNull() ?: return@Button
                    val defaultSave = File(first.parentFile, "${first.nameWithoutExtension}_out.png")
                    val target = DesktopHelpers.pickSaveFile("保存为无损 PNG", defaultSave) ?: return@Button
                    scope.launch {
                        val err = withContext(Dispatchers.IO) {
                            runCatching { ImageIO.write(outImg, "png", target) }.exceptionOrNull()
                        }
                        if (err == null) onShowMessage("已保存至：${target.absolutePath}")
                        else onShowMessage("保存失败：${err.message}")
                    }
                },
                enabled = processedImage != null && !isProcessing
            ) {
                Icon(Icons.Default.Save, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("保存当前预览")
            }

            if (selectedFiles.size > 1) {
                OutlinedButton(
                    onClick = {
                        val outDir = DesktopHelpers.pickDirectory("选择批量混淆输出文件夹") ?: return@OutlinedButton
                        scope.launch {
                            isProcessing = true
                            val count = withContext(Dispatchers.IO) {
                                var ok = 0
                                selectedFiles.forEach { f ->
                                    runCatching {
                                        val dest = File(outDir, "${f.nameWithoutExtension}_enc.png")
                                        ImageConfusionEngine.processImageFile(f, dest, algorithm, keyText, decrypt = false)
                                        ok++
                                    }
                                }
                                ok
                            }
                            isProcessing = false
                            onShowMessage("批量混淆完成：$count / ${selectedFiles.size} 张已输出至 ${outDir.absolutePath}")
                        }
                    },
                    enabled = !isProcessing
                ) { Text("批量混淆导出 (${selectedFiles.size})") }

                OutlinedButton(
                    onClick = {
                        val outDir = DesktopHelpers.pickDirectory("选择批量还原输出文件夹") ?: return@OutlinedButton
                        scope.launch {
                            isProcessing = true
                            val count = withContext(Dispatchers.IO) {
                                var ok = 0
                                selectedFiles.forEach { f ->
                                    runCatching {
                                        val dest = File(outDir, "${f.nameWithoutExtension}_dec.png")
                                        ImageConfusionEngine.processImageFile(f, dest, algorithm, keyText, decrypt = true)
                                        ok++
                                    }
                                }
                                ok
                            }
                            isProcessing = false
                            onShowMessage("批量还原完成：$count / ${selectedFiles.size} 张已输出至 ${outDir.absolutePath}")
                        }
                    },
                    enabled = !isProcessing
                ) { Text("批量还原导出 (${selectedFiles.size})") }
            }

            if (isProcessing) {
                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                Text("正在处理像素...", style = MaterialTheme.typography.bodySmall)
            }
        }

        // Side-by-side preview
        Row(modifier = Modifier.fillMaxWidth().height(380.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            PreviewPane(
                title = "原图预览${selectedFiles.firstOrNull()?.let { " · ${it.name}" } ?: ""}",
                bitmap = originalPreview,
                placeholder = "点击“选择图片”或直接拖入图片到窗口",
                modifier = Modifier.weight(1f).fillMaxHeight()
            )
            PreviewPane(
                title = "处理结果预览",
                bitmap = processedPreview,
                placeholder = "点击“混淆预览”或“还原预览”查看效果",
                modifier = Modifier.weight(1f).fillMaxHeight()
            )
        }
    }
        LiquidVerticalScrollbar(mainScroll)
    }
}

@Composable
private fun PreviewPane(
    title: String,
    bitmap: ImageBitmap?,
    placeholder: String,
    modifier: Modifier = Modifier
) {
    Card(modifier = modifier, shape = RoundedCornerShape(14.dp)) {
        Column(modifier = Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)),
                contentAlignment = Alignment.Center
            ) {
                if (bitmap != null) {
                    Image(
                        bitmap = bitmap,
                        contentDescription = title,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize().padding(8.dp)
                    )
                } else {
                    Text(placeholder, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}
