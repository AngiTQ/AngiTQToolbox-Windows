package com.angitq.toolbox.desktop.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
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

private data class ConfusionLoadedImage(
    val id: String = UUID.randomUUID().toString(),
    val sourceFile: File,
    val displayName: String,
    val originalExtension: String,
    val originalBuffered: BufferedImage,
    val currentBuffered: BufferedImage,
    val currentBitmap: ImageBitmap,
    val thumbBitmap: ImageBitmap,
    val isProcessed: Boolean = false,
    val lastAlgoUsed: String = ""
)

private val ANDROID_CONFUSION_MODES: List<Pair<String, ConfusionAlgorithm>> = listOf(
    "空间曲线混淆（番茄图)" to ConfusionAlgorithm.TOMATO,
    "方块混淆（B)" to ConfusionAlgorithm.BLOCK,
    "像素混淆（C)" to ConfusionAlgorithm.PER_PIXEL,
    "行像素混淆（C2)" to ConfusionAlgorithm.ROW_PIXEL,
    "兼容PE：行模式（PE1)" to ConfusionAlgorithm.PIC_ENCRYPT_ROW,
    "兼容PE：行+列（PE2)" to ConfusionAlgorithm.PIC_ENCRYPT_ROW_COL
)

private fun scaleBuffered(src: BufferedImage, maxDim: Int): ImageBitmap {
    val maxSide = maxOf(src.width, src.height)
    if (maxSide <= maxDim) return src.toComposeImageBitmap()
    val scale = maxDim.toDouble() / maxSide.toDouble()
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
 * 100% Android-synced `ImageConfusionPage` layout, logic, algorithms, dialogs, and exact 2-row action buttons.
 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalComposeUiApi::class)
@Composable
fun ImageConfusionTab(
    droppedFiles: List<File>,
    onConsumeDropped: () -> Unit,
    onShowMessage: (String) -> Unit
) {
    val isDark = LocalDarkTheme.current
    val coroutineScope = rememberCoroutineScope()
    val focusRequester = remember { FocusRequester() }

    var loadedImages by remember { mutableStateOf(listOf<ConfusionLoadedImage>()) }
    var selectedIndex by remember { mutableStateOf(0) }

    var selectedMode by remember { mutableStateOf(ANDROID_CONFUSION_MODES.first().first) }
    var keyInput by remember { mutableStateOf("1.0") }
    var isModeMenuExpanded by remember { mutableStateOf(false) }

    var isProcessing by remember { mutableStateOf(false) }
    var processingMessage by remember { mutableStateOf("") }
    var processingProgress by remember { mutableStateOf<Float?>(null) }

    var showOptionsDialog by remember { mutableStateOf<ConfusionLoadedImage?>(null) }
    var showDetailsDialog by remember { mutableStateOf<ConfusionLoadedImage?>(null) }

    var dragOffsetX by remember { mutableStateOf(0f) }

    fun currentAlgorithm(): ConfusionAlgorithm {
        return ANDROID_CONFUSION_MODES.firstOrNull { it.first == selectedMode }?.second ?: ConfusionAlgorithm.TOMATO
    }

    fun effectiveKeyString(): String {
        val defaultKeyStr = if (selectedMode == "空间曲线混淆（番茄图)") "1.0" else "0.666"
        return if (keyInput.isBlank() || keyInput.contains("NaN", ignoreCase = true) || keyInput.contains("Infinity", ignoreCase = true)) {
            defaultKeyStr
        } else {
            keyInput.trim()
        }
    }

    fun importFiles(files: List<File>) {
        val valid = files.filter { it.isFile && DesktopHelpers.isImageFile(it) }
        if (valid.isEmpty()) {
            onShowMessage("未检测到有效图片文件")
            return
        }
        isProcessing = true
        processingProgress = 0f
        val total = valid.size
        processingMessage = "正在准备导入图片 (0/$total)..."
        coroutineScope.launch(Dispatchers.IO) {
            val newList = loadedImages.toMutableList()
            valid.forEachIndexed { idx, file ->
                withContext(Dispatchers.Main) {
                    processingProgress = idx.toFloat() / total
                    processingMessage = "正在导入载入图片 (${idx + 1}/$total)..."
                }
                try {
                    val raw = ImageIO.read(file)
                    if (raw != null) {
                        val argb = if (raw.type == BufferedImage.TYPE_INT_ARGB) raw else {
                            BufferedImage(raw.width, raw.height, BufferedImage.TYPE_INT_ARGB).also { dst ->
                                val g = dst.createGraphics()
                                g.drawImage(raw, 0, 0, null)
                                g.dispose()
                            }
                        }
                        val disp = scaleBuffered(argb, 1800)
                        val thumb = scaleBuffered(argb, 144)
                        newList.add(
                            ConfusionLoadedImage(
                                sourceFile = file,
                                displayName = file.name,
                                originalExtension = file.extension.ifBlank { "png" },
                                originalBuffered = argb,
                                currentBuffered = argb,
                                currentBitmap = disp,
                                thumbBitmap = thumb
                            )
                        )
                    }
                } catch (e: Exception) {
                    withContext(Dispatchers.Main) {
                        onShowMessage("导入异常: ${e.message}")
                    }
                }
            }
            withContext(Dispatchers.Main) {
                processingProgress = 1f
                loadedImages = newList
                if (selectedIndex >= newList.size) {
                    selectedIndex = (newList.size - 1).coerceAtLeast(0)
                }
                isProcessing = false
            }
        }
    }

    fun launchImagePicker() {
        LiquidGlassFilePicker.pickMultipleFiles(
            title = "选择图片（允许多选）",
            filterDesc = "图片文件 (*.png, *.jpg, *.jpeg, *.bmp, *.webp, *.gif)",
            extensions = listOf("png", "jpg", "jpeg", "bmp", "webp", "gif")
        ) { picked ->
            if (picked.isNotEmpty()) importFiles(picked)
        }
    }

    val applyAlgorithm = { decrypt: Boolean ->
        val currentList = loadedImages.toMutableList()
        if (currentList.isNotEmpty() && selectedIndex in currentList.indices) {
            val item = currentList[selectedIndex]
            val algo = currentAlgorithm()
            val keyStr = effectiveKeyString()
            isProcessing = true
            processingProgress = null
            val actionName = if (decrypt) "解密" else "混淆"
            processingMessage = "正在执行【$selectedMode】$actionName 运算..."
            coroutineScope.launch(Dispatchers.Default) {
                try {
                    val outBuf = ImageConfusionEngine.processImage(item.currentBuffered, algo, keyStr, decrypt = decrypt)
                    val outDisp = scaleBuffered(outBuf, 1800)
                    val outThumb = scaleBuffered(outBuf, 144)
                    withContext(Dispatchers.Main) {
                        currentList[selectedIndex] = item.copy(
                            currentBuffered = outBuf,
                            currentBitmap = outDisp,
                            thumbBitmap = outThumb,
                            isProcessed = true,
                            lastAlgoUsed = selectedMode + if (decrypt) " [解密]" else " [混淆]"
                        )
                        loadedImages = currentList
                        isProcessing = false
                        onShowMessage("【$selectedMode】$actionName 处理完毕！")
                    }
                } catch (e: Throwable) {
                    withContext(Dispatchers.Main) {
                        isProcessing = false
                        onShowMessage("处理失败: ${e.localizedMessage ?: "计算异常"}")
                    }
                }
            }
        } else {
            onShowMessage("请先点击「添加图片」！")
        }
    }

    val applyBatchAlgorithm = { decrypt: Boolean ->
        if (loadedImages.isEmpty()) {
            onShowMessage("当前无图片，请先添加！")
        } else {
            val algo = currentAlgorithm()
            val keyStr = effectiveKeyString()
            isProcessing = true
            processingProgress = 0f
            val snapshot = loadedImages.toList()
            val total = snapshot.size
            val actionName = if (decrypt) "批量解密" else "批量混淆"
            processingMessage = "正在准备 $actionName (0/$total)..."
            coroutineScope.launch(Dispatchers.Default) {
                try {
                    val resultList = snapshot.mapIndexed { idx, item ->
                        withContext(Dispatchers.Main) {
                            processingProgress = idx.toFloat() / total
                            processingMessage = "正在进行 $actionName (${idx + 1}/$total)..."
                        }
                        val outBuf = try {
                            ImageConfusionEngine.processImage(item.currentBuffered, algo, keyStr, decrypt = decrypt)
                        } catch (_: Throwable) {
                            item.currentBuffered
                        }
                        item.copy(
                            currentBuffered = outBuf,
                            currentBitmap = scaleBuffered(outBuf, 1800),
                            thumbBitmap = scaleBuffered(outBuf, 144),
                            isProcessed = true,
                            lastAlgoUsed = selectedMode + if (decrypt) " [批量解密]" else " [批量混淆]"
                        )
                    }
                    withContext(Dispatchers.Main) {
                        processingProgress = 1f
                        loadedImages = resultList
                        isProcessing = false
                        onShowMessage("已完成【$selectedMode】$actionName (${resultList.size}张)！")
                    }
                } catch (e: Throwable) {
                    withContext(Dispatchers.Main) {
                        isProcessing = false
                        onShowMessage("批量处理失败: ${e.localizedMessage ?: "计算异常"}")
                    }
                }
            }
        }
    }

    val saveSingleImage = { img: ConfusionLoadedImage ->
        val suffix = when {
            img.lastAlgoUsed.contains("解密") -> "_dec"
            img.lastAlgoUsed.contains("混淆") -> "_enc"
            else -> "_out"
        }
        val baseName = img.sourceFile.nameWithoutExtension
        val defaultSave = File(img.sourceFile.parentFile ?: File(System.getProperty("user.home", ".")), "${baseName}${suffix}.png")
        LiquidGlassFilePicker.pickSaveFile("保存图片（无损 PNG）", defaultSave, filterDesc = "PNG 图片", extensions = listOf("png")) { target ->
            if (target != null) {
                val finalFile = if (target.extension.isBlank()) File(target.parentFile, "${target.name}.png") else target
                isProcessing = true
                processingProgress = null
                processingMessage = "正在导出图片 ${finalFile.name}..."
                coroutineScope.launch(Dispatchers.IO) {
                    val err = runCatching {
                        finalFile.parentFile?.mkdirs()
                        ImageIO.write(img.currentBuffered, "png", finalFile)
                    }.exceptionOrNull()
                    withContext(Dispatchers.Main) {
                        isProcessing = false
                        if (err == null) {
                            onShowMessage("已成功导出图片：${finalFile.absolutePath}")
                        } else {
                            onShowMessage("保存失败: ${err.message}")
                        }
                    }
                }
            }
        }
    }

    val saveBatchImages = {
        if (loadedImages.isEmpty()) {
            onShowMessage("无可保存的图片数据！")
        } else {
            LiquidGlassFilePicker.pickDirectory("选择批量保存输出文件夹") { outDir ->
                if (outDir != null) {
                    isProcessing = true
                    processingProgress = 0f
                    val snapshot = loadedImages.toList()
                    val total = snapshot.size
                    processingMessage = "正在准备批量导出 (0/$total)..."
                    coroutineScope.launch(Dispatchers.IO) {
                        var successCount = 0
                        val usedNames = mutableSetOf<String>()
                        snapshot.forEachIndexed { idx, img ->
                            withContext(Dispatchers.Main) {
                                processingProgress = idx.toFloat() / total
                                processingMessage = "正在批量导出照片 (${idx + 1}/$total)..."
                            }
                            val suffix = when {
                                img.lastAlgoUsed.contains("解密") -> "_dec"
                                img.lastAlgoUsed.contains("混淆") -> "_enc"
                                else -> "_out"
                            }
                            val stem = img.sourceFile.nameWithoutExtension
                            var candidate = "${stem}${suffix}.png"
                            var seq = 1
                            while (candidate.lowercase() in usedNames || File(outDir, candidate).exists()) {
                                candidate = "${stem}${suffix}_${seq++}.png"
                            }
                            usedNames += candidate.lowercase()
                            val dest = File(outDir, candidate)
                            val ok = runCatching { ImageIO.write(img.currentBuffered, "png", dest) }.getOrDefault(false)
                            if (ok) successCount++
                        }
                        withContext(Dispatchers.Main) {
                            processingProgress = 1f
                            isProcessing = false
                            onShowMessage("批量保存完毕！共 $successCount / $total 张照片已导出至 ${outDir.absolutePath}")
                        }
                    }
                }
            }
        }
    }

    val restoreImage = {
        val currentList = loadedImages.toMutableList()
        if (currentList.isNotEmpty() && selectedIndex in currentList.indices) {
            val item = currentList[selectedIndex]
            currentList[selectedIndex] = item.copy(
                currentBuffered = item.originalBuffered,
                currentBitmap = scaleBuffered(item.originalBuffered, 1800),
                thumbBitmap = scaleBuffered(item.originalBuffered, 144),
                isProcessed = false,
                lastAlgoUsed = ""
            )
            loadedImages = currentList
            onShowMessage("当前图片已还原原始状态")
        }
    }

    val restoreBatchImages = {
        if (loadedImages.isEmpty()) {
            onShowMessage("当前无图片可以还原")
        } else {
            loadedImages = loadedImages.map { item ->
                item.copy(
                    currentBuffered = item.originalBuffered,
                    currentBitmap = scaleBuffered(item.originalBuffered, 1800),
                    thumbBitmap = scaleBuffered(item.originalBuffered, 144),
                    isProcessed = false,
                    lastAlgoUsed = ""
                )
            }
            onShowMessage("已批量还原所有图片原件")
        }
    }

    val removeImage = {
        val currentList = loadedImages.toMutableList()
        if (currentList.isNotEmpty() && selectedIndex in currentList.indices) {
            currentList.removeAt(selectedIndex)
            loadedImages = currentList
            selectedIndex = if (selectedIndex >= currentList.size) (currentList.size - 1).coerceAtLeast(0) else selectedIndex
            onShowMessage("已移出当前图片项")
        }
    }

    val removeBatchImages = {
        if (loadedImages.isNotEmpty()) {
            loadedImages = emptyList()
            selectedIndex = 0
            onShowMessage("已清空队列中所有图片")
        }
    }

    LaunchedEffect(droppedFiles) {
        if (droppedFiles.isNotEmpty()) {
            importFiles(droppedFiles)
            onConsumeDropped()
        }
    }

    // Exact Android single-card full-size layout (no scrolling clutter, no extra redundant toolbars!)
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(12.dp)
            .focusRequester(focusRequester)
            .focusable()
            .onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyDown && loadedImages.size > 1) {
                    when (ev.key) {
                        Key.DirectionLeft -> {
                            if (selectedIndex > 0) selectedIndex--
                            true
                        }
                        Key.DirectionRight -> {
                            if (selectedIndex < loadedImages.lastIndex) selectedIndex++
                            true
                        }
                        else -> false
                    }
                } else false
            }
    ) {
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.95f)),
            shape = RoundedCornerShape(16.dp),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.2f)),
            modifier = Modifier.fillMaxSize()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(12.dp)
            ) {
                // Header bar (exact Android parity)
                Row(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "图片空间密钥加解密混淆",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
                    ) {
                        Text(
                            text = "控制轨: ${loadedImages.size}张",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }

                // Controls Row: ONLY Mode Dropdown + Mathematical Key Field (exact Android parity)
                Row(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(modifier = Modifier.weight(1.3f)) {
                        Button(
                            onClick = { isModeMenuExpanded = true },
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth().height(56.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = selectedMode,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                Icon(
                                    Icons.Default.ArrowDropDown,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                        DropdownMenu(
                            expanded = isModeMenuExpanded,
                            onDismissRequest = { isModeMenuExpanded = false }
                        ) {
                            ANDROID_CONFUSION_MODES.forEach { (md, _) ->
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = md,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                    },
                                    onClick = {
                                        selectedMode = md
                                        if (md == "空间曲线混淆（番茄图)") {
                                            if (keyInput == "0.666" || keyInput.isEmpty()) keyInput = "1.0"
                                        } else {
                                            if (keyInput == "1.0" || keyInput.isEmpty()) keyInput = "0.666"
                                        }
                                        isModeMenuExpanded = false
                                    }
                                )
                            }
                        }
                    }

                    OutlinedTextField(
                        value = keyInput,
                        onValueChange = { keyInput = it },
                        label = {
                            Text(
                                if (selectedMode == "空间曲线混淆（番茄图)") "数学密钥 (默认 1.0)" else "数学密钥 (默认 0.666)",
                                fontSize = 11.sp
                            )
                        },
                        singleLine = true,
                        textStyle = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Bold),
                        modifier = Modifier.weight(1f).height(56.dp),
                        shape = RoundedCornerShape(10.dp)
                    )
                }

                // Big Preview Box (exact Android parity + desktop right-click & subtle prev/next arrows)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .background(
                            if (isDark) Color.White.copy(alpha = 0.05f) else Color.Black.copy(alpha = 0.05f),
                            RoundedCornerShape(14.dp)
                        )
                        .border(
                            BorderStroke(1.dp, if (isDark) Color.White.copy(alpha = 0.15f) else Color.Gray.copy(alpha = 0.2f)),
                            RoundedCornerShape(14.dp)
                        )
                        .clip(RoundedCornerShape(14.dp))
                        .pointerInput(loadedImages.size) {
                            detectDragGestures(
                                onDragEnd = {
                                    if (dragOffsetX > 120f && selectedIndex > 0) {
                                        selectedIndex--
                                    } else if (dragOffsetX < -120f && selectedIndex < loadedImages.size - 1) {
                                        selectedIndex++
                                    }
                                    dragOffsetX = 0f
                                },
                                onDragCancel = { dragOffsetX = 0f }
                            ) { change, dragAmount ->
                                change.consume()
                                dragOffsetX += dragAmount.x
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    if (loadedImages.isNotEmpty() && selectedIndex in loadedImages.indices) {
                        val currentImg = loadedImages[selectedIndex]
                        Image(
                            bitmap = currentImg.currentBitmap,
                            contentDescription = "预览区 大图",
                            contentScale = ContentScale.Fit,
                            filterQuality = FilterQuality.High,
                            modifier = Modifier
                                .fillMaxSize()
                                .onPointerEvent(PointerEventType.Press) { ev ->
                                    if (ev.buttons.isSecondaryPressed) {
                                        showOptionsDialog = currentImg
                                    }
                                }
                                .combinedClickable(
                                    onClick = { runCatching { focusRequester.requestFocus() } },
                                    onLongClick = { showOptionsDialog = currentImg }
                                )
                        )

                        // Subtle desktop prev/next arrows when multiple images are in track
                        if (loadedImages.size > 1) {
                            IconButton(
                                onClick = { if (selectedIndex > 0) selectedIndex-- },
                                enabled = selectedIndex > 0,
                                modifier = Modifier
                                    .align(Alignment.CenterStart)
                                    .padding(8.dp)
                                    .size(34.dp)
                                    .background(Color.Black.copy(alpha = if (selectedIndex > 0) 0.45f else 0.15f), CircleShape)
                            ) {
                                Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "上一张", tint = Color.White)
                            }
                            IconButton(
                                onClick = { if (selectedIndex < loadedImages.lastIndex) selectedIndex++ },
                                enabled = selectedIndex < loadedImages.lastIndex,
                                modifier = Modifier
                                    .align(Alignment.CenterEnd)
                                    .padding(8.dp)
                                    .size(34.dp)
                                    .background(Color.Black.copy(alpha = if (selectedIndex < loadedImages.lastIndex) 0.45f else 0.15f), CircleShape)
                            ) {
                                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "下一张", tint = Color.White)
                            }
                        }

                        // Exact Android Bottom-Start float indicator
                        Column(
                            modifier = Modifier
                                .align(Alignment.BottomStart)
                                .padding(8.dp)
                                .background(Color.Black.copy(alpha = 0.65f), RoundedCornerShape(6.dp))
                                .padding(horizontal = 8.dp, vertical = 5.dp)
                        ) {
                            Text(
                                text = currentImg.displayName,
                                color = Color.White,
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (currentImg.isProcessed) {
                                Text(
                                    text = "方式: ${currentImg.lastAlgoUsed}",
                                    color = Color(0xFF10B981),
                                    fontSize = 9.5.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            } else {
                                Text(
                                    text = "未混淆 (原件)",
                                    color = Color.LightGray,
                                    fontSize = 9.5.sp
                                )
                            }
                        }
                    } else {
                        // Exact Android empty state
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                            modifier = Modifier
                                .fillMaxSize()
                                .clickable { launchImagePicker() }
                                .padding(16.dp)
                        ) {
                            IconButton(
                                onClick = { launchImagePicker() },
                                modifier = Modifier
                                    .size(48.dp)
                                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f), RoundedCornerShape(12.dp))
                            ) {
                                Icon(
                                    Icons.Default.AddPhotoAlternate,
                                    contentDescription = "添加图片",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(24.dp)
                                )
                            }
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = "轻点击添加图片 (允许多选)",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "提供 空间/方块/行像素重挂 及兼容PE级重编",
                                fontSize = 10.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))

                // Exact Android Scrollable bottom thumbnails slide (`控制轨`)
                val scrollTh = rememberScrollState()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(60.dp)
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f), RoundedCornerShape(12.dp))
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(modifier = Modifier.weight(1f)) {
                        Row(
                            modifier = Modifier
                                .fillMaxSize()
                                .horizontalScroll(scrollTh),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            loadedImages.forEachIndexed { idx, item ->
                                val isSelected = idx == selectedIndex
                                Box(
                                    modifier = Modifier
                                        .size(48.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .border(
                                            width = if (isSelected) 2.2.dp else 1.dp,
                                            color = if (isSelected) MaterialTheme.colorScheme.primary else Color.Gray.copy(alpha = 0.4f),
                                            shape = RoundedCornerShape(8.dp)
                                        )
                                        .background(Color.White)
                                        .onPointerEvent(PointerEventType.Press) { ev ->
                                            if (ev.buttons.isSecondaryPressed) {
                                                selectedIndex = idx
                                                showOptionsDialog = item
                                            }
                                        }
                                        .combinedClickable(
                                            onClick = { selectedIndex = idx },
                                            onLongClick = {
                                                selectedIndex = idx
                                                showOptionsDialog = item
                                            }
                                        )
                                ) {
                                    Image(
                                        bitmap = item.thumbBitmap,
                                        contentDescription = item.displayName,
                                        contentScale = ContentScale.Crop,
                                        filterQuality = FilterQuality.High,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                    if (item.isProcessed) {
                                        Box(
                                            modifier = Modifier
                                                .align(Alignment.TopEnd)
                                                .padding(2.dp)
                                                .size(7.dp)
                                                .background(Color(0xFF10B981), RoundedCornerShape(4.dp))
                                        )
                                    }
                                }
                            }

                            // Exact Android suffix '+' adding button inside thumbnail row
                            IconButton(
                                onClick = { launchImagePicker() },
                                modifier = Modifier
                                    .size(46.dp)
                                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.1f), RoundedCornerShape(8.dp))
                                    .border(
                                        BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)),
                                        RoundedCornerShape(8.dp)
                                    )
                            ) {
                                Icon(
                                    Icons.Default.Add,
                                    contentDescription = "添加更多图片",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                // Exact Android 2-Row Bottom Action Buttons (exact order, labels, colors, weights)
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Button(
                            onClick = { applyAlgorithm(false) },
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.weight(1f).height(38.dp),
                            contentPadding = PaddingValues(0.dp)
                        ) {
                            Text("当前混淆", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                        Button(
                            onClick = { applyAlgorithm(true) },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFEF4444), contentColor = Color.White),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.weight(1f).height(38.dp),
                            contentPadding = PaddingValues(0.dp)
                        ) {
                            Text("当前解密", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                        Button(
                            onClick = { applyBatchAlgorithm(false) },
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.85f)),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.weight(1.1f).height(38.dp),
                            contentPadding = PaddingValues(0.dp)
                        ) {
                            Text("批量混淆", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                        Button(
                            onClick = { applyBatchAlgorithm(true) },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFDC2626), contentColor = Color.White),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.weight(1.1f).height(38.dp),
                            contentPadding = PaddingValues(0.dp)
                        ) {
                            Text("批量解密", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        FilledTonalButton(
                            onClick = {
                                if (loadedImages.isNotEmpty() && selectedIndex in loadedImages.indices) {
                                    saveSingleImage(loadedImages[selectedIndex])
                                } else {
                                    onShowMessage("无可保存大图")
                                }
                            },
                            shape = RoundedCornerShape(9.dp),
                            modifier = Modifier.weight(1f).height(34.dp),
                            contentPadding = PaddingValues(0.dp)
                        ) {
                            Text("存本图", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                        FilledTonalButton(
                            onClick = { saveBatchImages() },
                            shape = RoundedCornerShape(9.dp),
                            modifier = Modifier.weight(1.1f).height(34.dp),
                            contentPadding = PaddingValues(0.dp)
                        ) {
                            Text("批量保存", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                        FilledTonalButton(
                            onClick = { restoreImage() },
                            shape = RoundedCornerShape(9.dp),
                            modifier = Modifier.weight(1f).height(34.dp),
                            contentPadding = PaddingValues(0.dp)
                        ) {
                            Text("还原原图", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                        FilledTonalButton(
                            onClick = { restoreBatchImages() },
                            shape = RoundedCornerShape(9.dp),
                            modifier = Modifier.weight(1.1f).height(34.dp),
                            contentPadding = PaddingValues(0.dp)
                        ) {
                            Text("批量还原", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                        FilledTonalButton(
                            onClick = { removeImage() },
                            shape = RoundedCornerShape(9.dp),
                            modifier = Modifier.weight(0.95f).height(34.dp),
                            contentPadding = PaddingValues(0.dp),
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = MaterialTheme.colorScheme.errorContainer,
                                contentColor = MaterialTheme.colorScheme.onErrorContainer
                            )
                        ) {
                            Text("移除本图", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                        FilledTonalButton(
                            onClick = { removeBatchImages() },
                            shape = RoundedCornerShape(9.dp),
                            modifier = Modifier.weight(1f).height(34.dp),
                            contentPadding = PaddingValues(0.dp),
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = MaterialTheme.colorScheme.errorContainer,
                                contentColor = MaterialTheme.colorScheme.onErrorContainer
                            )
                        ) {
                            Text("批量移除", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }

    // Exact Android Context Dialog: 工作流图片操作选项
    showOptionsDialog?.let { currentImg ->
        BouncyGlassDialog(onDismissRequest = { showOptionsDialog = null }, width = 400.dp) {
            Text(
                text = "工作流图片操作选项",
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = currentImg.displayName,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
            )
            Spacer(Modifier.height(8.dp))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ConfusionDialogListItemButton(
                    icon = Icons.Default.OpenInNew,
                    text = "外部应用打开",
                    onClick = {
                        showOptionsDialog = null
                        coroutineScope.launch(Dispatchers.IO) {
                            runCatching {
                                val tmp = File.createTempFile("angitq_preview_", ".png")
                                tmp.deleteOnExit()
                                ImageIO.write(currentImg.currentBuffered, "png", tmp)
                                DesktopHelpers.openWithSystemDefault(tmp)
                            }
                        }
                    }
                )
                ConfusionDialogListItemButton(
                    icon = Icons.Default.Save,
                    text = "保存图片",
                    onClick = {
                        showOptionsDialog = null
                        saveSingleImage(currentImg)
                    }
                )
                ConfusionDialogListItemButton(
                    icon = Icons.Default.Info,
                    text = "查看属性详情 (位图宽高度)",
                    onClick = {
                        showOptionsDialog = null
                        showDetailsDialog = currentImg
                    }
                )
                HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp), color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
                ConfusionDialogListItemButton(
                    icon = Icons.Default.Delete,
                    text = "从当前工作轨移除",
                    onClick = {
                        showOptionsDialog = null
                        val idx = loadedImages.indexOfFirst { it.id == currentImg.id }
                        if (idx >= 0) {
                            val updated = loadedImages.toMutableList()
                            updated.removeAt(idx)
                            loadedImages = updated
                            selectedIndex = if (selectedIndex >= updated.size) (updated.size - 1).coerceAtLeast(0) else selectedIndex
                            onShowMessage("已移出该图片")
                        }
                    },
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                    textColor = MaterialTheme.colorScheme.onErrorContainer,
                    iconTint = MaterialTheme.colorScheme.onErrorContainer
                )
            }
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = { showOptionsDialog = null }) {
                    Text("关闭", fontWeight = FontWeight.Bold)
                }
            }
        }
    }

    // Exact Android Detail Dialog: 图片物理属性详情
    showDetailsDialog?.let { currentImg ->
        BouncyGlassDialog(onDismissRequest = { showDetailsDialog = null }, width = 420.dp) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Default.Info, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                Text("图片物理属性详情", fontWeight = FontWeight.Bold, fontSize = 15.sp)
            }
            Spacer(Modifier.height(10.dp))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f), RoundedCornerShape(14.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                ConfusionDetailRow(label = "显示名称", value = currentImg.displayName)
                ConfusionDetailRow(label = "原始扩展", value = "." + currentImg.originalExtension)
                ConfusionDetailRow(label = "图像宽度", value = "${currentImg.originalBuffered.width} px")
                ConfusionDetailRow(label = "图像高度", value = "${currentImg.originalBuffered.height} px")

                HorizontalDivider(color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("混淆状态", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = if (currentImg.isProcessed) Color(0xFF10B981).copy(alpha = 0.15f) else Color.Gray.copy(alpha = 0.15f)
                    ) {
                        Text(
                            text = if (currentImg.isProcessed) "已密加算混淆" else "原始原画",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (currentImg.isProcessed) Color(0xFF10B981) else Color.Gray,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
                if (currentImg.lastAlgoUsed.isNotEmpty()) {
                    ConfusionDetailRow(
                        label = "最后使用算法",
                        value = currentImg.lastAlgoUsed,
                        valueColor = MaterialTheme.colorScheme.primary
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                Button(onClick = { showDetailsDialog = null }, shape = RoundedCornerShape(8.dp)) {
                    Text("确认", fontWeight = FontWeight.Bold)
                }
            }
        }
    }

    // Exact Android Processing Overlay Dialog
    if (isProcessing) {
        Dialog(
            onDismissRequest = { /* prevent dismiss while processing */ },
            properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false)
        ) {
            LiquidGlassCard(cornerRadius = 18.dp) {
                Column(
                    modifier = Modifier
                        .padding(horizontal = 24.dp, vertical = 20.dp)
                        .widthIn(min = 220.dp, max = 320.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    val currentProgress = processingProgress
                    if (currentProgress != null) {
                        CircularProgressIndicator(
                            progress = { currentProgress.coerceIn(0f, 1f) },
                            color = MaterialTheme.colorScheme.primary,
                            trackColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.2f),
                            modifier = Modifier.size(44.dp)
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        Text(
                            text = "${(currentProgress.coerceIn(0f, 1f) * 100).toInt()}%",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = MaterialTheme.colorScheme.primary
                        )
                    } else {
                        CircularProgressIndicator(
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(44.dp)
                        )
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = processingMessage,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center
                    )
                }
            }
        }
    }
}

@Composable
private fun ConfusionDialogListItemButton(
    icon: ImageVector,
    text: String,
    onClick: () -> Unit,
    containerColor: Color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
    textColor: Color = MaterialTheme.colorScheme.onSurface,
    iconTint: Color = MaterialTheme.colorScheme.primary
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        color = containerColor,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(imageVector = icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(18.dp))
            Text(text = text, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = textColor)
        }
    }
}

@Composable
private fun ConfusionDetailRow(
    label: String,
    value: String,
    valueColor: Color = MaterialTheme.colorScheme.onSurface
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text = label, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            text = value,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            color = valueColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false).padding(start = 12.dp)
        )
    }
}
