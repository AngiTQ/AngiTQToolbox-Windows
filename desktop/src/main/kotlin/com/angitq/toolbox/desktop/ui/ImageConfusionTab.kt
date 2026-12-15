package com.angitq.toolbox.desktop.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.angitq.toolbox.core.archive.ArchiveEngine
import com.angitq.toolbox.core.tools.ConfusionAlgorithm
import com.angitq.toolbox.core.tools.ImageConfusionEngine
import com.angitq.toolbox.desktop.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import java.util.UUID
import javax.imageio.ImageIO

private data class LoadedConfusionImage(
    val id: String = UUID.randomUUID().toString(),
    val sourceFile: File,
    val name: String,
    val width: Int,
    val height: Int,
    val originalBuffered: BufferedImage,
    val originalBitmap: ImageBitmap,
    val currentBuffered: BufferedImage,
    val currentBitmap: ImageBitmap,
    val thumbBitmap: ImageBitmap,
    val isModified: Boolean = false,
    val lastActionLabel: String? = null
)

private fun makeCrispThumb(src: BufferedImage, maxSide: Int = 220): ImageBitmap {
    val maxDim = maxOf(src.width, src.height)
    if (maxDim <= maxSide) return src.toComposeImageBitmap()
    val scale = maxSide.toDouble() / maxDim.toDouble()
    val tw = (src.width * scale).toInt().coerceAtLeast(1)
    val th = (src.height * scale).toInt().coerceAtLeast(1)
    val out = BufferedImage(tw, th, BufferedImage.TYPE_INT_ARGB)
    val g = out.createGraphics()
    g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
    g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
    g.drawImage(src, 0, 0, tw, th, null)
    g.dispose()
    return out.toComposeImageBitmap()
}

private fun makeDisplayBitmap(src: BufferedImage, maxSide: Int = 1600): ImageBitmap {
    val maxDim = maxOf(src.width, src.height)
    if (maxDim <= maxSide) return src.toComposeImageBitmap()
    val scale = maxSide.toDouble() / maxDim.toDouble()
    val tw = (src.width * scale).toInt().coerceAtLeast(1)
    val th = (src.height * scale).toInt().coerceAtLeast(1)
    val out = BufferedImage(tw, th, BufferedImage.TYPE_INT_ARGB)
    val g = out.createGraphics()
    g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
    g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
    g.drawImage(src, 0, 0, tw, th, null)
    g.dispose()
    return out.toComposeImageBitmap()
}

/**
 * 100% Android-synced Image Pixel Confusion & Restoration workspace (`ImageConfusionPage`)
 * enhanced for Windows desktop with:
 * - Multi-image track (`控制轨`) + live simultaneous multi-image grid preview (`多图网格同时预览`)
 * - Exact 6 algorithms + smart key default switching (Tomato `1.0` vs others `0.666`)
 * - Exact 2-row Android action buttons:
 *   Row 1: 当前混淆 / 当前解密 / 批量混淆 / 批量解密
 *   Row 2: 存本图 / 批量保存 / 还原原图 / 批量还原 / 移除本图 / 批量移除
 * - Per-image single save directly from both big preview AND multi-image preview cards
 * - Right-click options menu & physical image details dialog
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun ImageConfusionTab(
    droppedFiles: List<File>,
    onConsumeDropped: () -> Unit,
    onShowMessage: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    val images = remember { mutableStateListOf<LoadedConfusionImage>() }
    var selectedIndex by remember { mutableStateOf(0) }
    var algorithm by remember { mutableStateOf(ConfusionAlgorithm.TOMATO) }
    var keyText by remember { mutableStateOf(ConfusionAlgorithm.TOMATO.defaultKey) }
    var algoMenuExpanded by remember { mutableStateOf(false) }

    // Preview mode: false = Android Big Preview + Bottom Thumbnail Strip; true = Simultaneous Multi-Image Grid Preview
    var multiGridPreviewMode by remember { mutableStateOf(false) }
    var compareOriginal by remember { mutableStateOf(false) }

    var isProcessing by remember { mutableStateOf(false) }
    var processingStatus by remember { mutableStateOf("") }
    var processingProgress by remember { mutableStateOf(0f) }

    var optionsTargetImage by remember { mutableStateOf<LoadedConfusionImage?>(null) }
    var detailsTargetImage by remember { mutableStateOf<LoadedConfusionImage?>(null) }

    val thumbRowState = rememberLazyListState()
    val multiGridState = rememberLazyGridState()
    val pageScroll = rememberScrollState()

    val currentImage = images.getOrNull(selectedIndex)

    fun switchAlgorithm(next: ConfusionAlgorithm) {
        val oldDefault = algorithm.defaultKey
        algorithm = next
        if (keyText.isBlank() || keyText == oldDefault || keyText == "1.0" || keyText == "0.666") {
            keyText = next.defaultKey
        }
    }

    fun importImages(files: List<File>) {
        val valid = files.filter { it.isFile && DesktopHelpers.isImageFile(it) }
        if (valid.isEmpty()) {
            onShowMessage("未检测到有效图片文件（支持 PNG/JPG/JPEG/BMP/WEBP/GIF）")
            return
        }
        scope.launch {
            isProcessing = true
            processingStatus = "正在导入 ${valid.size} 张图片..."
            processingProgress = 0f
            val firstNewIdx = images.size
            var added = 0
            valid.forEachIndexed { i, file ->
                processingStatus = "正在导入 (${i + 1}/${valid.size}): ${file.name}"
                processingProgress = (i + 1).toFloat() / valid.size.coerceAtLeast(1)
                val loaded = withContext(Dispatchers.IO) {
                    runCatching {
                        val raw = ImageIO.read(file) ?: return@runCatching null
                        // Convert to ARGB for fast consistent pixel processing
                        val argb = if (raw.type == BufferedImage.TYPE_INT_ARGB) raw else {
                            BufferedImage(raw.width, raw.height, BufferedImage.TYPE_INT_ARGB).also { dst ->
                                val g = dst.createGraphics()
                                g.drawImage(raw, 0, 0, null)
                                g.dispose()
                            }
                        }
                        val disp = makeDisplayBitmap(argb)
                        val thumb = makeCrispThumb(argb)
                        LoadedConfusionImage(
                            sourceFile = file,
                            name = file.name,
                            width = argb.width,
                            height = argb.height,
                            originalBuffered = argb,
                            originalBitmap = disp,
                            currentBuffered = argb,
                            currentBitmap = disp,
                            thumbBitmap = thumb,
                            isModified = false,
                            lastActionLabel = null
                        )
                    }.getOrNull()
                }
                if (loaded != null) {
                    images.add(loaded)
                    added++
                }
            }
            isProcessing = false
            if (added > 0) {
                selectedIndex = firstNewIdx.coerceIn(0, images.lastIndex)
                if (images.size > 1 && added > 1) {
                    onShowMessage("已导入 $added 张图片（共 ${images.size} 张），可切换「多图网格预览」同时查看每张效果")
                } else {
                    onShowMessage("已导入 $added 张图片（当前队列共 ${images.size} 张）")
                }
            } else {
                onShowMessage("图片解码失败，请确认文件未损坏")
            }
        }
    }

    fun pickMoreImages() {
        val picked = DesktopHelpers.pickFiles(
            title = "选择图片（支持 Ctrl/Shift 多选）",
            multiSelect = true,
            filterDesc = "图片文件 (*.png, *.jpg, *.jpeg, *.bmp, *.webp, *.gif)",
            extensions = listOf("png", "jpg", "jpeg", "bmp", "webp", "gif")
        )
        if (picked.isNotEmpty()) importImages(picked)
    }

    fun processSingleImageAt(index: Int, decrypt: Boolean) {
        val target = images.getOrNull(index) ?: return
        val effectiveKey = keyText.trim().ifBlank { algorithm.defaultKey }
        val actionWord = if (decrypt) "解密" else "混淆"
        scope.launch {
            isProcessing = true
            processingStatus = "正在${actionWord}: ${target.name}..."
            processingProgress = 0.35f
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val out = ImageConfusionEngine.processImage(target.currentBuffered, algorithm, effectiveKey, decrypt = decrypt)
                    Triple(out, makeDisplayBitmap(out), makeCrispThumb(out))
                }
            }
            isProcessing = false
            res.onSuccess { (outBuf, outDisp, outThumb) ->
                if (index in images.indices && images[index].id == target.id) {
                    images[index] = target.copy(
                        currentBuffered = outBuf,
                        currentBitmap = outDisp,
                        thumbBitmap = outThumb,
                        isModified = true,
                        lastActionLabel = "已$actionWord · ${algorithm.displayName.substringBefore(" ")}"
                    )
                    compareOriginal = false
                    onShowMessage("${target.name} ${actionWord}完成")
                }
            }.onFailure {
                onShowMessage("${actionWord}失败：${it.message}")
            }
        }
    }

    fun processBatchImages(decrypt: Boolean) {
        if (images.isEmpty()) return
        val effectiveKey = keyText.trim().ifBlank { algorithm.defaultKey }
        val actionWord = if (decrypt) "批量解密" else "批量混淆"
        val shortAction = if (decrypt) "解密" else "混淆"
        val snapshot = images.toList()
        scope.launch {
            isProcessing = true
            processingProgress = 0f
            var successCount = 0
            snapshot.forEachIndexed { idx, item ->
                processingStatus = "正在$actionWord (${idx + 1}/${snapshot.size}): ${item.name}"
                val res = withContext(Dispatchers.IO) {
                    runCatching {
                        val out = ImageConfusionEngine.processImage(item.currentBuffered, algorithm, effectiveKey, decrypt = decrypt)
                        Triple(out, makeDisplayBitmap(out), makeCrispThumb(out))
                    }
                }
                res.onSuccess { (outBuf, outDisp, outThumb) ->
                    val currentIdx = images.indexOfFirst { it.id == item.id }
                    if (currentIdx >= 0) {
                        images[currentIdx] = images[currentIdx].copy(
                            currentBuffered = outBuf,
                            currentBitmap = outDisp,
                            thumbBitmap = outThumb,
                            isModified = true,
                            lastActionLabel = "已$shortAction · ${algorithm.displayName.substringBefore(" ")}"
                        )
                        successCount++
                    }
                }
                processingProgress = (idx + 1).toFloat() / snapshot.size.coerceAtLeast(1)
            }
            isProcessing = false
            compareOriginal = false
            if (images.size > 1) {
                // Auto-enable multi-image simultaneous preview when batch processing multiple images!
                multiGridPreviewMode = true
            }
            onShowMessage("${actionWord}完成：$successCount / ${snapshot.size} 张，可实时对比每张效果并单张或批量保存")
        }
    }

    fun saveSingleImage(item: LoadedConfusionImage) {
        val baseName = item.sourceFile.nameWithoutExtension
        val suffix = if (item.lastActionLabel?.contains("解密") == true) "_dec" else "_enc"
        val defaultSave = File(item.sourceFile.parentFile ?: File(System.getProperty("user.home", ".")), "${baseName}${suffix}.png")
        val target = DesktopHelpers.pickSaveFile("保存单张图片（无损 PNG）", defaultSave) ?: return
        val finalTarget = if (target.extension.isBlank()) File(target.parentFile, "${target.name}.png") else target
        scope.launch {
            isProcessing = true
            processingStatus = "正在保存 ${finalTarget.name}..."
            processingProgress = 0.5f
            val err = withContext(Dispatchers.IO) {
                runCatching {
                    finalTarget.parentFile?.mkdirs()
                    ImageIO.write(item.currentBuffered, "png", finalTarget)
                }.exceptionOrNull()
            }
            isProcessing = false
            if (err == null) {
                onShowMessage("已保存单张图片：${finalTarget.absolutePath}")
            } else {
                onShowMessage("保存失败：${err.message}")
            }
        }
    }

    fun saveBatchImages() {
        if (images.isEmpty()) return
        val outDir = DesktopHelpers.pickDirectory("选择批量保存输出文件夹") ?: return
        val snapshot = images.toList()
        scope.launch {
            isProcessing = true
            processingProgress = 0f
            var saved = 0
            val usedNames = mutableSetOf<String>()
            snapshot.forEachIndexed { idx, item ->
                processingStatus = "正在批量保存 (${idx + 1}/${snapshot.size}): ${item.name}"
                val suffix = when {
                    item.lastActionLabel?.contains("解密") == true -> "_dec"
                    item.lastActionLabel?.contains("混淆") == true -> "_enc"
                    else -> "_out"
                }
                val baseName = item.sourceFile.nameWithoutExtension
                var candidate = "${baseName}${suffix}.png"
                var seq = 1
                while (candidate.lowercase() in usedNames || File(outDir, candidate).exists()) {
                    candidate = "${baseName}${suffix}_${seq++}.png"
                }
                usedNames += candidate.lowercase()
                val dest = File(outDir, candidate)
                val ok = withContext(Dispatchers.IO) {
                    runCatching { ImageIO.write(item.currentBuffered, "png", dest) }.getOrDefault(false)
                }
                if (ok) saved++
                processingProgress = (idx + 1).toFloat() / snapshot.size.coerceAtLeast(1)
            }
            isProcessing = false
            onShowMessage("批量保存完成：$saved / ${snapshot.size} 张已保存至 ${outDir.absolutePath}")
        }
    }

    fun restoreSingleAt(index: Int) {
        val item = images.getOrNull(index) ?: return
        images[index] = item.copy(
            currentBuffered = item.originalBuffered,
            currentBitmap = item.originalBitmap,
            thumbBitmap = makeCrispThumb(item.originalBuffered),
            isModified = false,
            lastActionLabel = null
        )
        onShowMessage("已还原原图：${item.name}")
    }

    fun restoreAll() {
        if (images.isEmpty()) return
        for (i in images.indices) {
            val item = images[i]
            if (item.isModified) {
                images[i] = item.copy(
                    currentBuffered = item.originalBuffered,
                    currentBitmap = item.originalBitmap,
                    thumbBitmap = makeCrispThumb(item.originalBuffered),
                    isModified = false,
                    lastActionLabel = null
                )
            }
        }
        onShowMessage("已全部还原为原图（共 ${images.size} 张）")
    }

    fun removeSingleAt(index: Int) {
        val item = images.getOrNull(index) ?: return
        images.removeAt(index)
        selectedIndex = when {
            images.isEmpty() -> 0
            selectedIndex >= images.size -> images.lastIndex
            else -> selectedIndex
        }
        onShowMessage("已移除：${item.name}")
    }

    fun removeAll() {
        if (images.isEmpty()) return
        images.clear()
        selectedIndex = 0
        compareOriginal = false
        onShowMessage("已清空全部图片队列")
    }

    LaunchedEffect(droppedFiles) {
        if (droppedFiles.isNotEmpty()) {
            importImages(droppedFiles)
            onConsumeDropped()
        }
    }

    LaunchedEffect(selectedIndex, images.size) {
        if (selectedIndex in images.indices && !multiGridPreviewMode) {
            runCatching { thumbRowState.animateScrollToItem(selectedIndex) }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyDown && images.size > 1 && !multiGridPreviewMode) {
                    when (ev.key) {
                        Key.DirectionLeft -> {
                            if (selectedIndex > 0) selectedIndex--
                            true
                        }
                        Key.DirectionRight -> {
                            if (selectedIndex < images.lastIndex) selectedIndex++
                            true
                        }
                        else -> false
                    }
                } else false
            }
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(pageScroll)
                .padding(start = 16.dp, top = 12.dp, bottom = 18.dp, end = 22.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Header + Add Images + View Mode Toggle
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "图片像素混淆 & 还原（Android 同步工作台）",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        "支持多图同时导入、批量处理后多图网格同时预览、以及处理后单张独立保存（与 Android 端 6 种算法 100% 互通）",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                // Dual preview mode switcher
                if (images.isNotEmpty()) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(
                            selected = !multiGridPreviewMode,
                            onClick = { multiGridPreviewMode = false },
                            label = { Text("大图控制轨", fontSize = 12.sp) },
                            leadingIcon = { Icon(Icons.Default.PhotoSizeSelectLarge, null, Modifier.size(16.dp)) }
                        )
                        FilterChip(
                            selected = multiGridPreviewMode,
                            onClick = { multiGridPreviewMode = true },
                            label = { Text("多图网格同时预览 (${images.size})", fontSize = 12.sp) },
                            leadingIcon = { Icon(Icons.Default.GridView, null, Modifier.size(16.dp)) }
                        )
                    }
                }

                Button(
                    onClick = ::pickMoreImages,
                    enabled = !isProcessing
                ) {
                    Icon(Icons.Default.AddPhotoAlternate, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (images.isEmpty()) "选择图片 (支持多选)" else "追加图片 (+)")
                }
            }

            // Algorithm + Key Control Panel (synced with Android)
            LiquidGlassCard(modifier = Modifier.fillMaxWidth(), cornerRadius = 16.dp) {
                Column(modifier = Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        // Algorithm dropdown
                        Box(Modifier.weight(1.3f)) {
                            OutlinedTextField(
                                value = algorithm.displayName,
                                onValueChange = {},
                                readOnly = true,
                                label = { Text("混淆模式（共 6 种）") },
                                trailingIcon = {
                                    IconButton(onClick = { algoMenuExpanded = true }) {
                                        Icon(Icons.Default.ArrowDropDown, "选择算法")
                                    }
                                },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth().clickable { algoMenuExpanded = true }
                            )
                            DropdownMenu(expanded = algoMenuExpanded, onDismissRequest = { algoMenuExpanded = false }) {
                                ConfusionAlgorithm.entries.forEach { algo ->
                                    DropdownMenuItem(
                                        text = {
                                            Column {
                                                Text(algo.displayName, fontWeight = if (algo == algorithm) FontWeight.Bold else FontWeight.Normal)
                                                Text(algo.hint, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            }
                                        },
                                        onClick = {
                                            switchAlgorithm(algo)
                                            algoMenuExpanded = false
                                        }
                                    )
                                }
                            }
                        }

                        // Key input
                        OutlinedTextField(
                            value = keyText,
                            onValueChange = { keyText = it },
                            label = { Text("密钥 (默认 ${algorithm.defaultKey})") },
                            placeholder = { Text(algorithm.defaultKey) },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                            trailingIcon = {
                                if (keyText != algorithm.defaultKey) {
                                    IconButton(onClick = { keyText = algorithm.defaultKey }) {
                                        Icon(Icons.Default.RestartAlt, "重置默认密钥", Modifier.size(18.dp))
                                    }
                                }
                            }
                        )
                    }

                    // Quick algorithm chips for one-click switching
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        ConfusionAlgorithm.entries.forEach { algo ->
                            FilterChip(
                                selected = algorithm == algo,
                                onClick = { switchAlgorithm(algo) },
                                label = { Text(algo.displayName.substringBefore(" ("), fontSize = 11.5.sp) }
                            )
                        }
                    }

                    Text(
                        "提示：${algorithm.hint}。加密与解密必须使用相同模式和相同密钥，导出均采用无损 PNG 避免压缩失真。",
                        fontSize = 11.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Exact Android 2-Row Action Buttons
            LiquidGlassCard(modifier = Modifier.fillMaxWidth(), cornerRadius = 16.dp) {
                Column(modifier = Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    // Row 1: 当前混淆 / 当前解密 / 批量混淆 / 批量解密
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = { processSingleImageAt(selectedIndex, decrypt = false) },
                            enabled = currentImage != null && !isProcessing,
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp)
                        ) {
                            Icon(Icons.Default.Lock, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("当前混淆", fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
                        }
                        FilledTonalButton(
                            onClick = { processSingleImageAt(selectedIndex, decrypt = true) },
                            enabled = currentImage != null && !isProcessing,
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp)
                        ) {
                            Icon(Icons.Default.LockOpen, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("当前解密", fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
                        }
                        Button(
                            onClick = { processBatchImages(decrypt = false) },
                            enabled = images.isNotEmpty() && !isProcessing,
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF4F46E5)),
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp)
                        ) {
                            Icon(Icons.Default.AutoFixHigh, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("批量混淆 (${images.size})", fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
                        }
                        FilledTonalButton(
                            onClick = { processBatchImages(decrypt = true) },
                            enabled = images.isNotEmpty() && !isProcessing,
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp)
                        ) {
                            Icon(Icons.Default.RestorePage, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("批量解密 (${images.size})", fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
                        }
                    }

                    // Row 2: 存本图 / 批量保存 / 还原原图 / 批量还原 / 移除本图 / 批量移除
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Button(
                            onClick = { currentImage?.let(::saveSingleImage) },
                            enabled = currentImage != null && !isProcessing,
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF059669)),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                        ) {
                            Icon(Icons.Default.Save, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("存本图", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                        OutlinedButton(
                            onClick = ::saveBatchImages,
                            enabled = images.isNotEmpty() && !isProcessing,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                        ) {
                            Icon(Icons.Default.SaveAlt, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("批量保存 (${images.size})", fontSize = 12.sp)
                        }
                        OutlinedButton(
                            onClick = { restoreSingleAt(selectedIndex) },
                            enabled = currentImage != null && currentImage.isModified && !isProcessing,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                        ) {
                            Icon(Icons.Default.Undo, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("还原原图", fontSize = 12.sp)
                        }
                        OutlinedButton(
                            onClick = ::restoreAll,
                            enabled = images.any { it.isModified } && !isProcessing,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                        ) {
                            Icon(Icons.Default.Restore, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("批量还原", fontSize = 12.sp)
                        }
                        OutlinedButton(
                            onClick = { removeSingleAt(selectedIndex) },
                            enabled = currentImage != null && !isProcessing,
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                        ) {
                            Icon(Icons.Default.DeleteOutline, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("移除本图", fontSize = 12.sp)
                        }
                        OutlinedButton(
                            onClick = ::removeAll,
                            enabled = images.isNotEmpty() && !isProcessing,
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                        ) {
                            Icon(Icons.Default.DeleteSweep, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("批量移除", fontSize = 12.sp)
                        }
                    }
                }
            }

            // Processing Progress Banner
            if (isProcessing) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                            Text(processingStatus.ifBlank { "正在处理像素..." }, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
                        }
                        LinearProgressIndicator(
                            progress = { processingProgress.coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp))
                        )
                    }
                }
            }

            // Main Preview Area: Empty / Big Preview + Track / Multi-Image Simultaneous Grid
            if (images.isEmpty()) {
                LiquidGlassCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(380.dp)
                        .clickable { pickMoreImages() },
                    cornerRadius = 18.dp
                ) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.padding(24.dp)
                        ) {
                            Icon(
                                Icons.Default.AddPhotoAlternate,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.7f),
                                modifier = Modifier.size(56.dp)
                            )
                            Text("点击选择一张或多张图片，或直接将图片拖入窗口", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                            Text(
                                "支持同时导入多张图片，批量混淆/解密后立即在多图网格与缩略图轨中预览所有结果，并支持单张独立保存",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            } else if (multiGridPreviewMode) {
                // =========================================================================
                // Mode B: Simultaneous Multi-Image Grid Preview + Per-Image Single Save!
                // =========================================================================
                LiquidGlassCard(modifier = Modifier.fillMaxWidth(), cornerRadius = 18.dp) {
                    Column(modifier = Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                "多图实时效果同时预览（共 ${images.size} 张 · 已处理 ${images.count { it.isModified }} 张）",
                                fontWeight = FontWeight.Bold,
                                fontSize = 13.5.sp
                            )
                            Text(
                                "单击选中 · 双击查看大图 · 每张卡片均可单独混淆/解密/保存本图",
                                fontSize = 11.5.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        Box(Modifier.fillMaxWidth().height(490.dp)) {
                            LazyVerticalGrid(
                                state = multiGridState,
                                columns = GridCells.Adaptive(minSize = 230.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier.fillMaxSize().padding(end = 12.dp)
                            ) {
                                itemsIndexed(images, key = { _, it -> it.id }) { idx, item ->
                                    val isSelected = idx == selectedIndex
                                    Surface(
                                        shape = RoundedCornerShape(14.dp),
                                        color = if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                                        else MaterialTheme.colorScheme.surface.copy(alpha = 0.72f),
                                        border = BorderStroke(
                                            if (isSelected) 2.dp else 0.8.dp,
                                            if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
                                        ),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .onPointerEvent(PointerEventType.Press) { ev ->
                                                if (ev.buttons.isSecondaryPressed) {
                                                    selectedIndex = idx
                                                    optionsTargetImage = item
                                                }
                                            }
                                            .pointerInput(item.id) {
                                                detectTapGestures(
                                                    onTap = { selectedIndex = idx },
                                                    onDoubleTap = {
                                                        selectedIndex = idx
                                                        multiGridPreviewMode = false
                                                    }
                                                )
                                            }
                                    ) {
                                        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                            // Preview Image Box
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .height(172.dp)
                                                    .clip(RoundedCornerShape(10.dp))
                                                    .background(Color(0xFF0E111B)),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Image(
                                                    bitmap = item.currentBitmap,
                                                    contentDescription = item.name,
                                                    contentScale = ContentScale.Fit,
                                                    filterQuality = FilterQuality.High,
                                                    modifier = Modifier.fillMaxSize().padding(4.dp)
                                                )
                                                // Top-left index badge
                                                Surface(
                                                    shape = RoundedCornerShape(6.dp),
                                                    color = Color(0xBB000000),
                                                    modifier = Modifier.align(Alignment.TopStart).padding(6.dp)
                                                ) {
                                                    Text(
                                                        "#${idx + 1}",
                                                        color = Color.White,
                                                        fontSize = 10.sp,
                                                        fontWeight = FontWeight.Bold,
                                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                                    )
                                                }
                                                // Top-right status badge
                                                Surface(
                                                    shape = RoundedCornerShape(6.dp),
                                                    color = if (item.isModified) Color(0xDD059669) else Color(0xAA334155),
                                                    modifier = Modifier.align(Alignment.TopEnd).padding(6.dp)
                                                ) {
                                                    Text(
                                                        item.lastActionLabel ?: "原图",
                                                        color = Color.White,
                                                        fontSize = 9.5.sp,
                                                        fontWeight = FontWeight.Bold,
                                                        maxLines = 1,
                                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                                    )
                                                }
                                            }

                                            // Name & dims
                                            Column {
                                                Text(item.name, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                Text("${item.width} × ${item.height}", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            }

                                            // Per-Card Single Actions: 存本图 / 混淆 / 解密 / 还原 / 更多
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Button(
                                                    onClick = { saveSingleImage(item) },
                                                    enabled = !isProcessing,
                                                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF059669)),
                                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                                    modifier = Modifier.height(30.dp)
                                                ) {
                                                    Icon(Icons.Default.Save, null, Modifier.size(13.dp))
                                                    Spacer(Modifier.width(3.dp))
                                                    Text("存本图", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                                }
                                                OutlinedButton(
                                                    onClick = { selectedIndex = idx; processSingleImageAt(idx, decrypt = false) },
                                                    enabled = !isProcessing,
                                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
                                                    modifier = Modifier.height(30.dp)
                                                ) { Text("混淆", fontSize = 10.5.sp) }
                                                OutlinedButton(
                                                    onClick = { selectedIndex = idx; processSingleImageAt(idx, decrypt = true) },
                                                    enabled = !isProcessing,
                                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
                                                    modifier = Modifier.height(30.dp)
                                                ) { Text("解密", fontSize = 10.5.sp) }
                                                Spacer(Modifier.weight(1f))
                                                IconButton(
                                                    onClick = { selectedIndex = idx; optionsTargetImage = item },
                                                    modifier = Modifier.size(28.dp)
                                                ) {
                                                    Icon(Icons.Default.MoreVert, "更多选项", Modifier.size(16.dp))
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            LiquidVerticalScrollbar(multiGridState)
                        }
                    }
                }
            } else {
                // =========================================================================
                // Mode A: Android Big Preview + Live Bottom Thumbnail Strip (`控制轨`)
                // =========================================================================
                val active = currentImage!!
                LiquidGlassCard(modifier = Modifier.fillMaxWidth(), cornerRadius = 18.dp) {
                    Column(modifier = Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        // Top info bar inside preview card
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                "${selectedIndex + 1} / ${images.size}  ·  ${active.name}",
                                fontWeight = FontWeight.Bold,
                                fontSize = 13.5.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                "${active.width} × ${active.height}",
                                fontSize = 11.5.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = if (active.isModified) Color(0x22059669) else MaterialTheme.colorScheme.surfaceVariant
                            ) {
                                Text(
                                    if (compareOriginal) "正在对比原图" else (active.lastActionLabel ?: "未处理原图"),
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (active.isModified && !compareOriginal) Color(0xFF059669) else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                )
                            }
                            if (active.isModified) {
                                FilterChip(
                                    selected = compareOriginal,
                                    onClick = { compareOriginal = !compareOriginal },
                                    label = { Text(if (compareOriginal) "看效果图" else "对比原图", fontSize = 11.sp) }
                                )
                            }
                            IconButton(
                                onClick = { detailsTargetImage = active },
                                modifier = Modifier.size(32.dp)
                            ) {
                                Icon(Icons.Default.Info, "图片属性", Modifier.size(18.dp))
                            }
                            IconButton(
                                onClick = { optionsTargetImage = active },
                                modifier = Modifier.size(32.dp)
                            ) {
                                Icon(Icons.Default.MoreVert, "更多选项", Modifier.size(18.dp))
                            }
                        }

                        // Large Preview Canvas with Left/Right Arrows + Right-click menu
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(370.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(Color(0xFF0B0E18))
                                .onPointerEvent(PointerEventType.Press) { ev ->
                                    if (ev.buttons.isSecondaryPressed) {
                                        optionsTargetImage = active
                                    }
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Image(
                                bitmap = if (compareOriginal) active.originalBitmap else active.currentBitmap,
                                contentDescription = active.name,
                                contentScale = ContentScale.Fit,
                                filterQuality = FilterQuality.High,
                                modifier = Modifier.fillMaxSize().padding(10.dp)
                            )

                            if (images.size > 1) {
                                IconButton(
                                    onClick = { if (selectedIndex > 0) selectedIndex-- },
                                    enabled = selectedIndex > 0,
                                    modifier = Modifier
                                        .align(Alignment.CenterStart)
                                        .padding(10.dp)
                                        .background(Color(0x88000000), CircleShape)
                                ) {
                                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "上一张", tint = Color.White)
                                }
                                IconButton(
                                    onClick = { if (selectedIndex < images.lastIndex) selectedIndex++ },
                                    enabled = selectedIndex < images.lastIndex,
                                    modifier = Modifier
                                        .align(Alignment.CenterEnd)
                                        .padding(10.dp)
                                        .background(Color(0x88000000), CircleShape)
                                ) {
                                    Icon(Icons.AutoMirrored.Filled.ArrowForward, "下一张", tint = Color.White)
                                }
                            }
                        }

                        // Android Bottom Control Track Thumbnail Strip (`控制轨`)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                "图片控制轨（点击切换 · 实时同步混淆/解密效果）",
                                fontSize = 11.5.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                "方向键 ← / → 快速切换 · 右键图片可单张保存/详情",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f)
                            )
                        }

                        LazyRow(
                            state = thumbRowState,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth().height(84.dp)
                        ) {
                            itemsIndexed(images, key = { _, it -> it.id }) { idx, item ->
                                val selected = idx == selectedIndex
                                Box(
                                    modifier = Modifier
                                        .size(76.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(Color(0xFF0E111B))
                                        .border(
                                            width = if (selected) 2.5.dp else 1.dp,
                                            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                                            shape = RoundedCornerShape(10.dp)
                                        )
                                        .onPointerEvent(PointerEventType.Press) { ev ->
                                            if (ev.buttons.isSecondaryPressed) {
                                                selectedIndex = idx
                                                optionsTargetImage = item
                                            }
                                        }
                                        .clickable { selectedIndex = idx }
                                ) {
                                    Image(
                                        bitmap = item.thumbBitmap,
                                        contentDescription = item.name,
                                        contentScale = ContentScale.Crop,
                                        filterQuality = FilterQuality.High,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                    // Index number
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.BottomStart)
                                            .background(Color(0xAA000000), RoundedCornerShape(topEnd = 6.dp))
                                            .padding(horizontal = 4.dp, vertical = 1.dp)
                                    ) {
                                        Text("${idx + 1}", color = Color.White, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                                    }
                                    // Modified dot indicator (Android parity)
                                    if (item.isModified) {
                                        Box(
                                            modifier = Modifier
                                                .align(Alignment.TopEnd)
                                                .padding(4.dp)
                                                .size(10.dp)
                                                .clip(CircleShape)
                                                .background(Color(0xFF10B981))
                                                .border(1.dp, Color.White, CircleShape)
                                        )
                                    }
                                }
                            }
                            // Trailing '+' Add More tile (Android parity)
                            item(key = "add_more_tile") {
                                Box(
                                    modifier = Modifier
                                        .size(76.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f))
                                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(10.dp))
                                        .clickable { pickMoreImages() },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        Icon(Icons.Default.Add, "追加图片", tint = MaterialTheme.colorScheme.primary)
                                        Text("添加", fontSize = 10.sp, color = MaterialTheme.colorScheme.primary)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        LiquidVerticalScrollbar(pageScroll)
    }

    // Context Options Dialog (Android parity: Save / Details / Restore / Remove / Reveal)
    optionsTargetImage?.let { target ->
        val targetIdx = images.indexOfFirst { it.id == target.id }
        BouncyGlassDialog(onDismissRequest = { optionsTargetImage = null }, width = 420.dp) {
            Text(target.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("${target.width} × ${target.height}  ·  ${target.lastActionLabel ?: "未处理原图"}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(12.dp))
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Button(
                    onClick = { optionsTargetImage = null; saveSingleImage(target) },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF059669))
                ) {
                    Icon(Icons.Default.Save, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("保存这张图片为无损 PNG")
                }
                if (targetIdx >= 0) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(
                            onClick = { optionsTargetImage = null; processSingleImageAt(targetIdx, decrypt = false) },
                            modifier = Modifier.weight(1f)
                        ) { Text("混淆此图") }
                        FilledTonalButton(
                            onClick = { optionsTargetImage = null; processSingleImageAt(targetIdx, decrypt = true) },
                            modifier = Modifier.weight(1f)
                        ) { Text("解密此图") }
                    }
                }
                OutlinedButton(
                    onClick = { optionsTargetImage = null; detailsTargetImage = target },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.Info, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("查看图片物理属性")
                }
                OutlinedButton(
                    onClick = { optionsTargetImage = null; DesktopHelpers.revealInExplorer(target.sourceFile) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.FolderOpen, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("在资源管理器中定位原文件")
                }
                if (targetIdx >= 0 && target.isModified) {
                    OutlinedButton(
                        onClick = { optionsTargetImage = null; restoreSingleAt(targetIdx) },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("还原此图为原图") }
                }
                if (targetIdx >= 0) {
                    OutlinedButton(
                        onClick = { optionsTargetImage = null; removeSingleAt(targetIdx) },
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("从队列移除此图") }
                }
            }
        }
    }

    // Physical Image Details Dialog (Android parity)
    detailsTargetImage?.let { target ->
        BouncyGlassDialog(onDismissRequest = { detailsTargetImage = null }, width = 460.dp) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("图片物理详情", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                IconButton(onClick = { detailsTargetImage = null }) { Icon(Icons.Default.Close, "关闭") }
            }
            Spacer(Modifier.height(10.dp))
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("文件名：${target.name}", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                Text("分辨率：${target.width} × ${target.height} 像素", fontSize = 12.5.sp)
                Text("原文件大小：${ArchiveEngine.formatFileSize(target.sourceFile.length())}", fontSize = 12.5.sp)
                Text("当前状态：${target.lastActionLabel ?: "未修改原图"}", fontSize = 12.5.sp, color = if (target.isModified) Color(0xFF059669) else MaterialTheme.colorScheme.onSurfaceVariant)
                Text("原文件路径：${target.sourceFile.absolutePath}", fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.height(14.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = { DesktopHelpers.copyToClipboard(target.sourceFile.absolutePath); onShowMessage("已复制文件路径") }) {
                    Text("复制路径")
                }
                Spacer(Modifier.width(8.dp))
                Button(onClick = { detailsTargetImage = null }) { Text("关闭") }
            }
        }
    }
}
