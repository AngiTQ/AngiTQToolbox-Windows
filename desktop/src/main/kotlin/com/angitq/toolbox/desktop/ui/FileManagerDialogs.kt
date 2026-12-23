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
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.angitq.toolbox.core.archive.*
import com.angitq.toolbox.core.tools.*
import com.angitq.toolbox.desktop.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

data class CompressRequest(
    val destFile: File,
    val format: String,
    val password: String,
    val level: Int,
    val solid: Boolean,
    val methodAlgo: String = "LZMA2",
    val dictSize: Int = 0,
    val volumeSizeBytes: Long,
    val zipSplitMode: ZipSplitMode,
    val zipEnginePreference: ZipEnginePreference,
    val zipEncryptionMode: ZipEncryptionMode
)

/**
 * 100% Android-synced compression & split-archive dialog:
 * Supports ZIP numbered (.zip.001) & PKWare (.z01+.zip) split modes, custom decimal split size (KB/MB/GB),
 * quick presets, 7z/zip/tar/wim/gz/bz2/xz formats, compression levels 0-9, solid mode, and remembered password.
 */
@Composable
fun CompressArchiveDialog(
    sourceFiles: List<File>,
    defaultDir: File,
    onDismiss: () -> Unit,
    onConfirm: (CompressRequest) -> Unit
) {
    val defaultBase = remember(sourceFiles) {
        ArchiveEngine.resolveDefaultArchiveBaseName(sourceFiles)
    }
    var archiveName by remember { mutableStateOf(defaultBase) }
    var format by remember { mutableStateOf("zip") }
    var level by remember { mutableStateOf(5) }
    var solid by remember { mutableStateOf(true) }
    var sevenZMethod by remember { mutableStateOf("LZMA2") }
    var sevenZDictSizeMb by remember { mutableStateOf(16) } // 16 MB default like Android
    var zipEngine by remember { mutableStateOf(ZipEnginePreference.NATIVE) }
    var zipEncMode by remember { mutableStateOf(ZipEncryptionMode.AES_256) }

    var rememberPwd by remember { mutableStateOf(AppSettingsStore.isRememberPassword()) }
    var password by remember { mutableStateOf(if (rememberPwd) AppSettingsStore.getSavedPassword() else "") }
    var showPwd by remember { mutableStateOf(false) }

    var enableSplit by remember { mutableStateOf(false) }
    var splitSizeText by remember { mutableStateOf("100") }
    var splitUnit by remember { mutableStateOf(SplitSizeUnit.MB) }
    var splitUnitExpanded by remember { mutableStateOf(false) }
    var zipSplitMode by remember { mutableStateOf(ZipSplitMode.NUMBERED) }
    var validationError by remember { mutableStateOf<String?>(null) }

    // 100% aligned with Android FileManagerArchiveDialogs (all 10 formats)
    val formats = ArchiveEngine.SUPPORTED_COMPRESS_FORMATS
    val sevenZMethods = listOf("LZMA2", "LZMA", "PPMd", "Copy")
    val sevenZDictOptions = listOf(
        0 to "自动",
        1 to "1 MB",
        4 to "4 MB",
        8 to "8 MB",
        16 to "16 MB",
        32 to "32 MB",
        64 to "64 MB",
        128 to "128 MB"
    )
    val levels = listOf(0 to "存储", 1 to "极速", 3 to "快速", 5 to "标准", 7 to "最大", 9 to "极限")
    val streamLevels = listOf(1 to "极速", 3 to "快速", 5 to "标准", 7 to "最大", 9 to "极限")
    val resolvedPreviewFile = remember(archiveName, format, sourceFiles, defaultDir) {
        ArchiveEngine.resolveCompressOutputFile(
            targetDir = defaultDir,
            baseName = archiveName.trim().ifBlank { defaultBase },
            format = format,
            sourceFiles = sourceFiles
        )
    }
    val previewSuffix = remember(resolvedPreviewFile, archiveName, defaultBase) {
        val base = archiveName.trim().ifBlank { defaultBase }
        val fullName = resolvedPreviewFile.name
        if (fullName.startsWith(base, ignoreCase = true) && fullName.length > base.length) {
            fullName.substring(base.length)
        } else {
            ".$format"
        }
    }
    val supportsEncryption = format == "zip" || format == "7z"
    val supportsLevel = format != "tar" && format != "wim"
    val autoUpgradesToTar = format in ArchiveEngine.STREAM_ONLY_FORMATS && ArchiveEngine.isCompoundTarNeeded(format, sourceFiles)
    val presets = listOf(
        "10MB" to ("10" to SplitSizeUnit.MB),
        "50MB" to ("50" to SplitSizeUnit.MB),
        "100MB" to ("100" to SplitSizeUnit.MB),
        "500MB" to ("500" to SplitSizeUnit.MB),
        "1GB" to ("1" to SplitSizeUnit.GB),
        "2GB" to ("2" to SplitSizeUnit.GB),
        "4GB" to ("4" to SplitSizeUnit.GB)
    )

    BouncyGlassDialog(onDismissRequest = onDismiss, width = 620.dp, maxHeight = 760.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.FolderZip, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text("压缩与分卷打包", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text(
                    "已选 ${sourceFiles.size} 项 -> 目标目录: ${defaultDir.absolutePath}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, "关闭") }
        }
        Spacer(Modifier.height(12.dp))

        val compressScroll = rememberScrollState()
        Box(modifier = Modifier.weight(1f, fill = false).fillMaxWidth()) {
        Column(
            modifier = Modifier.fillMaxWidth().verticalScroll(compressScroll).padding(end = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Archive filename
            OutlinedTextField(
                value = archiveName,
                onValueChange = { archiveName = it; validationError = null },
                label = { Text("压缩包文件名 (不含扩展名)") },
                suffix = { Text(previewSuffix, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary) },
                supportingText = {
                    Text(
                        "输出文件名：${resolvedPreviewFile.name}",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            // Format selection (all 10 Android-aligned formats in 2 clean rows)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("压缩格式（与 Android 端 10 种格式完全对齐）", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                formats.chunked(5).forEach { rowFormats ->
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        rowFormats.forEach { f ->
                            FilterChip(
                                selected = format == f,
                                onClick = {
                                    format = f
                                    if (f in ArchiveEngine.STREAM_ONLY_FORMATS || f in ArchiveEngine.COMPOUND_TAR_FORMATS) {
                                        if (level <= 0) level = 5
                                    }
                                },
                                label = {
                                    Text(
                                        f.uppercase(),
                                        fontSize = 12.sp,
                                        fontWeight = if (format == f) FontWeight.Bold else FontWeight.Normal
                                    )
                                }
                            )
                        }
                    }
                }
                if (autoUpgradesToTar) {
                    Text(
                        "提示：${format.uppercase()} 为单文件流格式，当前选择了多个文件或文件夹，将自动按 Android 端逻辑打包为 .tar.$format。",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }

            // ZIP specific engine & encryption
            if (format == "zip") {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
                ) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("ZIP 打包引擎与加密", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ZipEnginePreference.entries.forEach { eng ->
                                FilterChip(
                                    selected = zipEngine == eng,
                                    onClick = { zipEngine = eng },
                                    label = { Text(eng.label, fontSize = 12.sp) }
                                )
                            }
                        }
                        if (password.isNotEmpty()) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                ZipEncryptionMode.entries.forEach { enc ->
                                    FilterChip(
                                        selected = zipEncMode == enc,
                                        onClick = { zipEncMode = enc },
                                        label = { Text(enc.label, fontSize = 12.sp) }
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Compression level (hidden for pure container formats tar / wim)
            if (supportsLevel) {
                val activeLevels = if (format in ArchiveEngine.STREAM_ONLY_FORMATS || format in ArchiveEngine.COMPOUND_TAR_FORMATS) {
                    streamLevels
                } else levels
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("压缩等级", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                        activeLevels.forEach { (lv, lbl) ->
                            FilterChip(
                                selected = level == lv,
                                onClick = { level = lv },
                                label = { Text("$lv · $lbl", fontSize = 12.sp) }
                            )
                        }
                    }
                }
            }

            if (format == "7z") {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("7Z 高级压缩参数（同步 Android 端）", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("压缩算法", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, fontWeight = FontWeight.Medium)
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                sevenZMethods.forEach { m ->
                                    FilterChip(
                                        selected = sevenZMethod == m,
                                        onClick = { sevenZMethod = m },
                                        label = { Text(m, fontSize = 12.sp, maxLines = 1) },
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            val selectedDictLabel = sevenZDictOptions.firstOrNull { it.first == sevenZDictSizeMb }?.second ?: "${sevenZDictSizeMb} MB"
                            Text(
                                "字典大小（当前：$selectedDictLabel）",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontWeight = FontWeight.Medium
                            )
                            sevenZDictOptions.chunked(4).forEach { rowItems ->
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    rowItems.forEach { (mb, lbl) ->
                                        FilterChip(
                                            selected = sevenZDictSizeMb == mb,
                                            onClick = { sevenZDictSizeMb = mb },
                                            label = { Text(lbl, fontSize = 12.sp, maxLines = 1) },
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                    repeat(4 - rowItems.size) {
                                        Spacer(Modifier.weight(1f))
                                    }
                                }
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = solid, onCheckedChange = { solid = it })
                            Text("启用 7z 固实压缩 (Solid，提高压缩率)", style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }

            // Password + Remember toggle (ZIP & 7Z only)
            if (supportsEncryption) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        label = { Text("压缩密码 (留空则不加密)") },
                        singleLine = true,
                        visualTransformation = if (showPwd) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            IconButton(onClick = { showPwd = !showPwd }) {
                                Icon(if (showPwd) Icons.Default.VisibilityOff else Icons.Default.Visibility, "显隐密码")
                            }
                        },
                        modifier = Modifier.weight(1f)
                    )
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { rememberPwd = !rememberPwd }) {
                        Checkbox(checked = rememberPwd, onCheckedChange = { rememberPwd = it })
                        Text("记住密码", fontSize = 12.sp)
                    }
                }
            } else {
                Text(
                    "说明：${format.uppercase()} 格式标准不支持密码加密；如需加密打包请选择 ZIP 或 7Z。",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            // Split Archive Section (100% synced with Android FileManagerArchiveDialogs)
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.28f))
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.ContentCut, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("启用大文件智能分卷拆分", fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                        Switch(checked = enableSplit, onCheckedChange = { enableSplit = it; validationError = null })
                    }

                    if (enableSplit) {
                        // Custom numeric input + Unit dropdown
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = splitSizeText,
                                onValueChange = { txt ->
                                    if (txt.all { it.isDigit() || it == '.' }) {
                                        splitSizeText = txt
                                        validationError = null
                                    }
                                },
                                label = { Text("自定义分卷大小 (支持小数)") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            Box {
                                OutlinedButton(onClick = { splitUnitExpanded = true }) {
                                    Text(splitUnit.label, fontWeight = FontWeight.Bold)
                                    Icon(Icons.Default.ArrowDropDown, null)
                                }
                                DropdownMenu(expanded = splitUnitExpanded, onDismissRequest = { splitUnitExpanded = false }) {
                                    SplitSizeUnit.entries.forEach { u ->
                                        DropdownMenuItem(
                                            text = { Text(u.label) },
                                            onClick = { splitUnit = u; splitUnitExpanded = false }
                                        )
                                    }
                                }
                            }
                        }

                        // Quick presets
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                            presets.forEach { (lbl, pair) ->
                                val active = splitSizeText == pair.first && splitUnit == pair.second
                                SuggestionChip(
                                    onClick = { splitSizeText = pair.first; splitUnit = pair.second; validationError = null },
                                    label = { Text(lbl, fontSize = 11.sp, fontWeight = if (active) FontWeight.Bold else FontWeight.Normal) }
                                )
                            }
                        }

                        // ZIP dual split format selector (numbered .zip.001 vs PKWare .z01+.zip)
                        if (format == "zip") {
                            Text("ZIP 分卷格式选择：", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                ZipSplitMode.entries.forEach { mode ->
                                    val selected = zipSplitMode == mode
                                    Surface(
                                        shape = RoundedCornerShape(12.dp),
                                        color = if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                                        else MaterialTheme.colorScheme.surface.copy(alpha = 0.6f),
                                        border = BorderStroke(
                                            1.dp,
                                            if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
                                        ),
                                        modifier = Modifier.fillMaxWidth().clickable { zipSplitMode = mode }
                                    ) {
                                        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                            RadioButton(selected = selected, onClick = { zipSplitMode = mode })
                                            Spacer(Modifier.width(6.dp))
                                            Column {
                                                Text(mode.label, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                                Text(mode.desc, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        val computedBytes = ArchiveEngine.parseCustomSplitSizeBytes(splitSizeText, splitUnit)
                        val hintText = when {
                            format == "zip" && zipSplitMode == ZipSplitMode.PKWARE ->
                                "提示：当前选择 PKWare 传统分卷 (.z01 ... .zip)，系统将自动调度 Zip4j 引擎完成标准跨盘分卷打包；单卷大小为 ${ArchiveEngine.formatFileSize(computedBytes)}。"
                            format == "zip" ->
                                "提示：已启用数字连续分卷 (.zip.001、.zip.002)，由 bit7z/7-Zip 原生引擎高速切片，零内存膨胀；单卷大小为 ${ArchiveEngine.formatFileSize(computedBytes)}。"
                            else ->
                                "提示：将生成 .$format.001、.$format.002 连续数字分卷，单卷大小为 ${ArchiveEngine.formatFileSize(computedBytes)}。"
                        }
                        Text(hintText, fontSize = 11.sp, color = MaterialTheme.colorScheme.primary)
                    }
                }
            }

            if (validationError != null) {
                Text(validationError!!, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
        }
            LiquidVerticalScrollbar(compressScroll)
        }

        Spacer(Modifier.height(14.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = onDismiss) { Text("取消") }
            Spacer(Modifier.width(10.dp))
            Button(onClick = {
                val clean = archiveName.trim()
                val err = ArchiveEngine.validateFileName(clean)
                if (err != null) {
                    validationError = err
                    return@Button
                }
                val volBytes = if (enableSplit) {
                    val v = splitSizeText.trim().toDoubleOrNull()
                    if (v == null || v <= 0.0) {
                        validationError = "请输入有效的分卷大小数值"
                        return@Button
                    }
                    val raw = (v * splitUnit.multiplier.toDouble()).toLong()
                    if (raw < 65536L) {
                        validationError = "分卷大小不能小于 64 KB"
                        return@Button
                    }
                    raw
                } else 0L

                AppSettingsStore.setPasswordMemory(rememberPwd, password)
                if (rememberPwd && supportsEncryption && password.isNotBlank()) {
                    AppSettingsStore.saveCommonPassword(password)
                }
                val dest = ArchiveEngine.resolveCompressOutputFile(defaultDir, clean, format, sourceFiles)
                onConfirm(
                    CompressRequest(
                        destFile = dest,
                        format = format,
                        password = if (supportsEncryption) password else "",
                        level = level,
                        solid = solid,
                        methodAlgo = sevenZMethod,
                        dictSize = if (format == "7z" && sevenZDictSizeMb > 0) sevenZDictSizeMb * 1024 * 1024 else 0,
                        volumeSizeBytes = volBytes,
                        zipSplitMode = zipSplitMode,
                        zipEnginePreference = zipEngine,
                        zipEncryptionMode = zipEncMode
                    )
                )
            }) {
                Icon(Icons.Default.Archive, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("开始压缩")
            }
        }
    }
}

/**
 * Full-featured Extract & Archive Preview dialog with binary split diagnosis banner,
 * collision-safe subfolder destination resolution, and Android-synced common password presets & manager.
 */
@Composable
fun ExtractArchiveDialog(
    archiveFile: File,
    onDismiss: () -> Unit,
    onExtract: (destDir: File, password: String, codePage: Int) -> Unit
) {
    val scope = rememberCoroutineScope()
    var rememberDecompressPwd by remember { mutableStateOf(AppSettingsStore.isRememberDecompressPassword()) }
    var password by remember {
        mutableStateOf(if (rememberDecompressPwd) AppSettingsStore.getSavedDecompressPassword() else "")
    }
    var saveToCommonList by remember { mutableStateOf(true) }
    var savedCommonPasswords by remember { mutableStateOf(AppSettingsStore.getSavedCommonPasswords()) }
    var passwordToDelete by remember { mutableStateOf<String?>(null) }
    var showPasswordManager by remember { mutableStateOf(false) }

    var showPwd by remember { mutableStateOf(false) }
    var codePage by remember { mutableStateOf(0) }
    var destMode by remember { mutableStateOf(1) } // 0 = current dir, 1 = subfolder, 2 = custom
    var customDir by remember { mutableStateOf(archiveFile.parentFile ?: File(System.getProperty("user.home", "."))) }

    var diagnosis by remember { mutableStateOf<SplitArchiveBinaryInspector.BinarySplitInspection?>(null) }
    var suggestedFixName by remember { mutableStateOf<String?>(null) }
    var splitParts by remember { mutableStateOf<List<File>>(emptyList()) }
    var entries by remember { mutableStateOf<List<ArchivePreviewEntry>>(emptyList()) }
    var loadingEntries by remember { mutableStateOf(false) }
    var previewError by remember { mutableStateOf<String?>(null) }

    val codePages = listOf(0 to "自动检测", 65001 to "UTF-8", 936 to "GBK / 简体中文", 950 to "Big5 / 繁体中文", 932 to "Shift-JIS / 日文")

    fun persistPasswordPrefs() {
        AppSettingsStore.setDecompressPasswordMemory(rememberDecompressPwd, password)
        if (saveToCommonList && password.isNotBlank()) {
            savedCommonPasswords = AppSettingsStore.saveCommonPassword(password)
        }
    }

    LaunchedEffect(archiveFile) {
        withContext(Dispatchers.IO) {
            splitParts = ArchiveEngine.findSplitParts(archiveFile)
            diagnosis = runCatching { SplitArchiveBinaryInspector.inspectSingleFile(archiveFile) }.getOrNull()
            suggestedFixName = runCatching { FileDetector.resolveCorrectedFileName(archiveFile, FileDetector.detectExtension(archiveFile)) }.getOrNull()
        }
    }

    fun loadEntries() {
        if (password.isNotBlank()) {
            persistPasswordPrefs()
        }
        loadingEntries = true
        previewError = null
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching { ArchiveEngine.listArchiveEntries(archiveFile, password, codePage) }
            }
            res.onSuccess { entries = it }.onFailure { previewError = it.message ?: "读取压缩包目录失败" }
            loadingEntries = false
        }
    }

    BouncyGlassDialog(onDismissRequest = onDismiss, width = 660.dp, maxHeight = 790.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Unarchive, null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text("解压与内容预览", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text(archiveFile.name, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, "关闭") }
        }
        Spacer(Modifier.height(10.dp))

        val resolvedDest = remember(destMode, customDir, archiveFile) {
            when (destMode) {
                0 -> archiveFile.parentFile ?: customDir
                1 -> ArchiveEngine.resolveExtractSubfolderDir(archiveFile, archiveFile.parentFile ?: customDir)
                else -> customDir
            }
        }
        val extractOuterScroll = rememberScrollState()
        Box(modifier = Modifier.weight(1f, fill = false).fillMaxWidth()) {
        Column(modifier = Modifier.fillMaxWidth().verticalScroll(extractOuterScroll).padding(end = 14.dp)) {
        // Binary Split Diagnosis Banner
        if (splitParts.size > 1 || diagnosis != null) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.5f),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary.copy(alpha = 0.35f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    val fmtLabel = diagnosis?.format?.displayLabel() ?: "自动识别"
                    Text(
                        "二进制真伪分卷探测：$fmtLabel · 关联分卷 ${splitParts.size} 个",
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                    suggestedFixName?.takeIf { it != archiveFile.name }?.let { sug ->
                        Text("建议纠错文件名：$sug（直接解压也将自动二进制合并/纠错，无需手动改名）", fontSize = 11.sp, color = MaterialTheme.colorScheme.primary)
                    }
                    if (splitParts.size > 1) {
                        Text(
                            "卷链：${splitParts.take(4).joinToString(" → ") { it.name }}${if (splitParts.size > 4) " ... 共 ${splitParts.size} 卷" else ""}",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
        }

        // Android-synced Common Extraction Password Presets & Password Manager
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                        Icon(
                            Icons.Default.Lock,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(Modifier.width(5.dp))
                        Text(
                            "常用提取口令 (点击一键极速填充)：",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    TextButton(
                        onClick = { showPasswordManager = true },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        modifier = Modifier.height(30.dp)
                    ) {
                        Icon(Icons.Default.VpnKey, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("记住的密码管理 (${savedCommonPasswords.size})", fontSize = 11.sp)
                    }
                }

                if (savedCommonPasswords.isNotEmpty()) {
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        items(savedCommonPasswords) { pwd ->
                            val displayPwd = if (pwd.length > 5) pwd.take(2) + "..." + pwd.takeLast(2) else pwd
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = if (password == pwd) {
                                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.9f)
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.85f)
                                },
                                border = BorderStroke(
                                    1.dp,
                                    if (password == pwd) MaterialTheme.colorScheme.primary.copy(alpha = 0.7f)
                                    else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
                                )
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .clickable { password = pwd }
                                        .padding(start = 9.dp, end = 5.dp, top = 5.dp, bottom = 5.dp)
                                ) {
                                    Icon(
                                        Icons.Default.Lock,
                                        contentDescription = null,
                                        modifier = Modifier.size(12.dp),
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text(
                                        text = displayPwd,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1
                                    )
                                    Spacer(Modifier.width(5.dp))
                                    Icon(
                                        Icons.Default.Cancel,
                                        contentDescription = "删除常用口令",
                                        modifier = Modifier
                                            .size(15.dp)
                                            .clip(CircleShape)
                                            .clickable { passwordToDelete = pwd },
                                        tint = MaterialTheme.colorScheme.error.copy(alpha = 0.78f)
                                    )
                                }
                            }
                        }
                    }
                } else {
                    Text(
                        "暂无已保存口令，输入密码解压并勾选「保存至常用密码本」，或点击右侧「记住的密码管理」添加。",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))

        // Password & Preview Button
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = password,
                onValueChange = { password = it },
                label = { Text("解压密码 (无密码留空)") },
                singleLine = true,
                visualTransformation = if (showPwd) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = { showPwd = !showPwd }) {
                        Icon(if (showPwd) Icons.Default.VisibilityOff else Icons.Default.Visibility, "显隐")
                    }
                },
                modifier = Modifier.weight(1f)
            )
            OutlinedButton(onClick = { loadEntries() }, enabled = !loadingEntries) {
                Icon(Icons.Default.Preview, null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(if (loadingEntries) "读取中..." else "预览目录")
            }
        }

        // Android-synced Remember Password + Save to Common Password Book Checkboxes
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { rememberDecompressPwd = !rememberDecompressPwd }.padding(end = 4.dp)
            ) {
                Checkbox(
                    checked = rememberDecompressPwd,
                    onCheckedChange = { rememberDecompressPwd = it },
                    modifier = Modifier.size(32.dp)
                )
                Text("记住密码", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { saveToCommonList = !saveToCommonList }.padding(end = 4.dp)
            ) {
                Checkbox(
                    checked = saveToCommonList,
                    onCheckedChange = { saveToCommonList = it },
                    modifier = Modifier.size(32.dp)
                )
                Text("保存至常用密码本", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Spacer(Modifier.height(6.dp))

        // Codepage chips
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
            codePages.forEach { (cp, lbl) ->
                FilterChip(selected = codePage == cp, onClick = { codePage = cp }, label = { Text(lbl, fontSize = 11.sp) })
            }
        }
        Spacer(Modifier.height(8.dp))

        // Destination Mode
        Text("解压目标位置", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(4.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = destMode == 1, onClick = { destMode = 1 }, label = { Text("独立同名文件夹") })
            FilterChip(selected = destMode == 0, onClick = { destMode = 0 }, label = { Text("当前目录") })
            FilterChip(selected = destMode == 2, onClick = {
                LiquidGlassFilePicker.pickDirectory("选择解压目标目录", customDir) { dir ->
                    if (dir != null) {
                        customDir = dir
                        destMode = 2
                    }
                }
            }, label = { Text("指定目录...") })
        }
        Text("将解压至：${resolvedDest.absolutePath}", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)

        if (previewError != null) {
            Spacer(Modifier.height(6.dp))
            Text(previewError!!, color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
        }

        if (entries.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Text("压缩包内共 ${entries.size} 项：", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                modifier = Modifier.fillMaxWidth().heightIn(max = 190.dp)
            ) {
                val entriesListState = rememberLazyListState()
                Box(Modifier.fillMaxWidth()) {
                LazyColumn(state = entriesListState, modifier = Modifier.fillMaxWidth().padding(start = 8.dp, top = 8.dp, bottom = 8.dp, end = 16.dp)) {
                    items(entries.take(500)) { e ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                            when {
                                e.isDirectory -> ModernFolderIcon(
                                    folderName = e.name.trimEnd('/'),
                                    size = 18.dp,
                                    showCategoryBadge = false
                                )
                                DesktopHelpers.isWindowsExecutableName(e.name) -> WindowsExeFallbackIcon(
                                    size = 18.dp,
                                    showFormatBadge = false
                                )
                                DesktopHelpers.isApkFileName(e.name) -> AndroidApkFallbackIcon(
                                    badgeLabel = resolveApkBadgeLabel(e.name),
                                    size = 18.dp,
                                    showFormatBadge = false
                                )
                                resolveDocumentFileIconType(e.name) != null -> ModernDocumentFileIcon(
                                    extensionOrName = e.name,
                                    size = 18.dp,
                                    showFormatBadge = false
                                )
                                else -> Icon(
                                    Icons.Default.InsertDriveFile,
                                    null,
                                    modifier = Modifier.size(15.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Spacer(Modifier.width(6.dp))
                            Text(e.name, fontSize = 12.sp, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (!e.isDirectory) {
                                Text(ArchiveEngine.formatFileSize(e.size), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
                    LiquidVerticalScrollbar(entriesListState)
                }
            }
        }
        }
            LiquidVerticalScrollbar(extractOuterScroll)
        }

        Spacer(Modifier.height(14.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = onDismiss) { Text("取消") }
            Spacer(Modifier.width(10.dp))
            Button(onClick = {
                persistPasswordPrefs()
                onExtract(resolvedDest, password, codePage)
            }) {
                Icon(Icons.Default.Unarchive, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("立即解压")
            }
        }
    }

    // Android-synced confirmation dialog before deleting a common password pill
    passwordToDelete?.let { pwdToDel ->
        AlertDialog(
            onDismissRequest = { passwordToDelete = null },
            icon = { Icon(Icons.Default.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
            title = { Text("确认删除常用口令", fontWeight = FontWeight.Bold) },
            text = { Text("确定要从本地密码本中永久移除口令 \"$pwdToDel\" 吗？\n删除后将无法点击自动填充。") },
            confirmButton = {
                Button(
                    onClick = {
                        savedCommonPasswords = AppSettingsStore.deleteCommonPassword(pwdToDel)
                        passwordToDelete = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("确认删除")
                }
            },
            dismissButton = {
                TextButton(onClick = { passwordToDelete = null }) {
                    Text("取消")
                }
            }
        )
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
                rememberDecompressPwd = AppSettingsStore.isRememberDecompressPassword()
            }
        )
    }
}

/**
 * Dedicated Android-synced Saved Password Manager dialog for common extraction passwords
 * and remembered default compression/decompression passwords.
 */
@Composable
fun SavedPasswordManagerDialog(
    onDismiss: () -> Unit,
    onSelectPassword: ((String) -> Unit)? = null,
    onChanged: () -> Unit = {}
) {
    var savedList by remember { mutableStateOf(AppSettingsStore.getSavedCommonPasswords()) }
    var newPwdInput by remember { mutableStateOf("") }
    var revealPlaintext by remember { mutableStateOf(false) }
    var pendingDeletePwd by remember { mutableStateOf<String?>(null) }
    var confirmClearAll by remember { mutableStateOf(false) }
    var statusTip by remember { mutableStateOf<String?>(null) }

    var hasDecompressDefault by remember {
        mutableStateOf(AppSettingsStore.isRememberDecompressPassword() && AppSettingsStore.getSavedDecompressPassword().isNotEmpty())
    }
    var hasCompressDefault by remember {
        mutableStateOf(AppSettingsStore.isRememberPassword() && AppSettingsStore.getSavedPassword().isNotEmpty())
    }

    BouncyGlassDialog(onDismissRequest = onDismiss, width = 560.dp, maxHeight = 680.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.VpnKey, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text("记住的密码管理", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text(
                    "常用提取口令本（共 ${savedList.size} / 20 条 · AES 加密本地存储）",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            IconButton(onClick = { revealPlaintext = !revealPlaintext }) {
                Icon(
                    if (revealPlaintext) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                    contentDescription = if (revealPlaintext) "隐藏明文" else "显示明文"
                )
            }
            IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, "关闭") }
        }
        Spacer(Modifier.height(10.dp))

        // Remembered Default Password Status
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("默认记住的密码状态", fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                    val decLabel = if (hasDecompressDefault) {
                        val p = AppSettingsStore.getSavedDecompressPassword()
                        if (revealPlaintext) "解压默认：$p" else "解压默认：已记住 (${p.length}位)"
                    } else "解压默认：未设置"
                    val cmpLabel = if (hasCompressDefault) {
                        val p = AppSettingsStore.getSavedPassword()
                        if (revealPlaintext) "压缩默认：$p" else "压缩默认：已记住 (${p.length}位)"
                    } else "压缩默认：未设置"
                    Text("$decLabel  ·  $cmpLabel", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (hasDecompressDefault || hasCompressDefault) {
                    TextButton(onClick = {
                        AppSettingsStore.setDecompressPasswordMemory(false, "")
                        AppSettingsStore.setPasswordMemory(false, "")
                        hasDecompressDefault = false
                        hasCompressDefault = false
                        statusTip = "已清除默认记住的压缩与解压密码"
                        onChanged()
                    }) {
                        Text("清除默认", fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
        Spacer(Modifier.height(10.dp))

        // Quick Add Input
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = newPwdInput,
                onValueChange = { newPwdInput = it; statusTip = null },
                label = { Text("添加新的常用提取口令") },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            Button(
                onClick = {
                    val trimmed = newPwdInput.trim()
                    if (trimmed.isNotEmpty()) {
                        savedList = AppSettingsStore.saveCommonPassword(trimmed)
                        newPwdInput = ""
                        statusTip = "已添加至常用提取口令本"
                        onChanged()
                    }
                },
                enabled = newPwdInput.trim().isNotEmpty()
            ) {
                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("添加")
            }
        }

        statusTip?.let { tip ->
            Spacer(Modifier.height(6.dp))
            Text(tip, fontSize = 11.sp, color = MaterialTheme.colorScheme.primary)
        }

        Spacer(Modifier.height(10.dp))

        // Saved Passwords List
        if (savedList.isEmpty()) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 28.dp, horizontal = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(Icons.Default.LockOpen, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(28.dp))
                    Text("常用提取口令本为空", fontWeight = FontWeight.Medium, fontSize = 13.sp)
                    Text("您可以在上方手动添加常用口令，或在解压界面勾选「保存至常用密码本」自动收录。", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        } else {
            val listState = rememberLazyListState()
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                modifier = Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(max = 320.dp)
            ) {
                Box(Modifier.fillMaxWidth()) {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxWidth().padding(start = 10.dp, top = 8.dp, bottom = 8.dp, end = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(savedList) { pwd ->
                            val masked = if (pwd.length > 5) pwd.take(2) + "•••" + pwd.takeLast(2) else "••••"
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(Icons.Default.Lock, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            text = if (revealPlaintext) pwd else masked,
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = FontWeight.Medium,
                                            fontSize = 13.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text("${pwd.length} 个字符", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    if (onSelectPassword != null) {
                                        FilledTonalButton(
                                            onClick = { onSelectPassword(pwd) },
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                                            modifier = Modifier.height(30.dp)
                                        ) {
                                            Text("一键填入", fontSize = 11.sp)
                                        }
                                    }
                                    IconButton(
                                        onClick = {
                                            DesktopHelpers.copyToClipboard(pwd)
                                            statusTip = "已复制该口令到剪贴板"
                                        },
                                        modifier = Modifier.size(32.dp)
                                    ) {
                                        Icon(Icons.Default.ContentCopy, contentDescription = "复制口令", modifier = Modifier.size(16.dp))
                                    }
                                    IconButton(
                                        onClick = { pendingDeletePwd = pwd },
                                        modifier = Modifier.size(32.dp)
                                    ) {
                                        Icon(Icons.Default.Delete, contentDescription = "删除口令", tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(17.dp))
                                    }
                                }
                            }
                        }
                    }
                    LiquidVerticalScrollbar(listState)
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (savedList.isNotEmpty()) {
                TextButton(
                    onClick = { confirmClearAll = true },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                ) {
                    Icon(Icons.Default.DeleteSweep, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("清空全部")
                }
            } else {
                Spacer(Modifier.width(1.dp))
            }
            Button(onClick = onDismiss) {
                Text("完成")
            }
        }
    }

    pendingDeletePwd?.let { pwdToDel ->
        AlertDialog(
            onDismissRequest = { pendingDeletePwd = null },
            icon = { Icon(Icons.Default.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
            title = { Text("确认删除常用口令", fontWeight = FontWeight.Bold) },
            text = { Text("确定要从本地密码本中永久移除口令 \"$pwdToDel\" 吗？\n删除后将无法点击自动填充。") },
            confirmButton = {
                Button(
                    onClick = {
                        savedList = AppSettingsStore.deleteCommonPassword(pwdToDel)
                        pendingDeletePwd = null
                        statusTip = "已删除该常用口令"
                        onChanged()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) { Text("确认删除") }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeletePwd = null }) { Text("取消") }
            }
        )
    }

    if (confirmClearAll) {
        AlertDialog(
            onDismissRequest = { confirmClearAll = false },
            icon = { Icon(Icons.Default.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
            title = { Text("清空常用提取口令本", fontWeight = FontWeight.Bold) },
            text = { Text("确定要清空全部 ${savedList.size} 条已保存的常用提取口令吗？此操作不可撤销。") },
            confirmButton = {
                Button(
                    onClick = {
                        AppSettingsStore.clearSavedCommonPasswords()
                        savedList = emptyList()
                        confirmClearAll = false
                        statusTip = "已清空全部常用提取口令"
                        onChanged()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) { Text("确认清空") }
            },
            dismissButton = {
                TextButton(onClick = { confirmClearAll = false }) { Text("取消") }
            }
        )
    }
}

/**
 * Built-in high-speed image viewer (User Choice #3: built-in image viewer + system player for videos).
 * Supports zoom, 90-degree rotation, keyboard arrow switching, and Reveal in Explorer.
 */
@Composable
fun ImageViewerDialog(
    images: List<File>,
    initialIndex: Int,
    onViewedFileChanged: (File) -> Unit = {},
    onDismiss: () -> Unit
) {
    var index by remember { mutableStateOf(initialIndex.coerceIn(0, (images.size - 1).coerceAtLeast(0))) }
    var zoom by remember { mutableStateOf(1f) }
    var rotation by remember { mutableStateOf(0f) }
    val currentFile = images.getOrNull(index)

    var bitmap by remember(currentFile) { mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null) }
    LaunchedEffect(currentFile) {
        currentFile?.let(onViewedFileChanged)
        zoom = 1f
        rotation = 0f
        bitmap = currentFile?.let { withContext(Dispatchers.IO) { DesktopHelpers.loadImageBitmap(it) } }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xEB05070E))
                .onPreviewKeyEvent { ev ->
                    if (ev.type == KeyEventType.KeyDown) {
                        when (ev.key) {
                            Key.Escape -> { onDismiss(); true }
                            Key.DirectionLeft -> { if (index > 0) index--; true }
                            Key.DirectionRight -> { if (index < images.lastIndex) index++; true }
                            Key.Equals, Key.NumPadAdd -> { zoom = (zoom * 1.2f).coerceAtMost(5f); true }
                            Key.Minus, Key.NumPadSubtract -> { zoom = (zoom / 1.2f).coerceAtLeast(0.25f); true }
                            else -> false
                        }
                    } else false
                }
        ) {
            // Image Canvas
            Box(Modifier.fillMaxSize().padding(top = 64.dp, bottom = 76.dp), contentAlignment = Alignment.Center) {
                val bmp = bitmap
                if (bmp != null) {
                    Image(
                        bitmap = bmp,
                        contentDescription = currentFile?.name,
                        contentScale = ContentScale.Fit,
                        filterQuality = FilterQuality.High,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(20.dp)
                            .graphicsLayer(
                                scaleX = zoom,
                                scaleY = zoom,
                                rotationZ = rotation
                            )
                    )
                } else {
                    Text("无法预览该图片或正在加载...", color = Color.White.copy(alpha = 0.7f))
                }
            }

            // Top Glass Header
            Row(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .background(Color(0x99000000))
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text(currentFile?.name.orEmpty(), color = Color.White, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val info = buildString {
                        append("${index + 1} / ${images.size}")
                        bitmap?.let { append("  ·  ${it.width} × ${it.height}") }
                        currentFile?.let { append("  ·  ${ArchiveEngine.formatFileSize(it.length())}") }
                        append("  ·  缩放 ${(zoom * 100).toInt()}%")
                    }
                    Text(info, color = Color.White.copy(alpha = 0.72f), fontSize = 12.sp)
                }
                if (currentFile != null) {
                    TextButton(onClick = { DesktopHelpers.revealInExplorer(currentFile) }) {
                        Icon(Icons.Default.FolderOpen, null, tint = Color.White, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("定位文件", color = Color.White)
                    }
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Default.Close, "关闭预览", tint = Color.White)
                }
            }

            // Bottom Floating Glass Controls
            LiquidGlassCapsule(
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 18.dp),
                cornerRadius = 24.dp
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    IconButton(onClick = { if (index > 0) index-- }, enabled = index > 0) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "上一张")
                    }
                    IconButton(onClick = { zoom = (zoom / 1.25f).coerceAtLeast(0.25f) }) {
                        Icon(Icons.Default.ZoomOut, "缩小")
                    }
                    TextButton(onClick = { zoom = 1f; rotation = 0f }) { Text("1:1") }
                    IconButton(onClick = { zoom = (zoom * 1.25f).coerceAtMost(5f) }) {
                        Icon(Icons.Default.ZoomIn, "放大")
                    }
                    IconButton(onClick = { rotation -= 90f }) {
                        Icon(Icons.Default.RotateLeft, "左旋90°")
                    }
                    IconButton(onClick = { rotation += 90f }) {
                        Icon(Icons.Default.RotateRight, "右旋90°")
                    }
                    IconButton(onClick = { if (index < images.lastIndex) index++ }, enabled = index < images.lastIndex) {
                        Icon(Icons.AutoMirrored.Filled.ArrowForward, "下一张")
                    }
                }
            }
        }
    }
}

/**
 * Large file chunked Text (UTF-8 / GBK) & Hex binary viewer synced with Android LargeFileViewerDialog.
 */
@Composable
fun LargeFileViewerDialog(
    file: File,
    onDismiss: () -> Unit
) {
    val pageSize = 64 * 1024
    val totalLen = file.length()
    var offset by remember { mutableStateOf(0L) }
    var hexMode by remember { mutableStateOf(!DesktopHelpers.isTextFile(file)) }
    var charset by remember { mutableStateOf("UTF-8") }
    var content by remember { mutableStateOf("正在读取...") }

    LaunchedEffect(file, offset, hexMode, charset) {
        content = withContext(Dispatchers.IO) {
            val bytes = FileOperationsEngine.readFileChunk(file, offset, pageSize)
            if (hexMode) FileOperationsEngine.formatHexDump(bytes, offset)
            else FileOperationsEngine.formatTextChunk(bytes, charset)
        }
    }

    BouncyGlassDialog(onDismissRequest = onDismiss, width = 820.dp, maxHeight = 760.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (resolveDocumentFileIconType(file.name) != null) {
                ModernDocumentFileIcon(extensionOrName = file.name, size = 30.dp)
            } else {
                Icon(Icons.Default.Description, null, tint = MaterialTheme.colorScheme.primary)
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(file.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    "总大小 ${ArchiveEngine.formatFileSize(totalLen)} · 当前偏移 0x${offset.toString(16).uppercase()} (${offset / pageSize + 1} / ${(totalLen / pageSize + 1).coerceAtLeast(1)} 页)",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            FilterChip(selected = !hexMode, onClick = { hexMode = false }, label = { Text("文本", fontSize = 12.sp) })
            Spacer(Modifier.width(6.dp))
            FilterChip(selected = hexMode, onClick = { hexMode = true }, label = { Text("Hex 十六进制", fontSize = 12.sp) })
            if (!hexMode) {
                Spacer(Modifier.width(6.dp))
                FilterChip(
                    selected = charset == "GBK",
                    onClick = { charset = if (charset == "UTF-8") "GBK" else "UTF-8" },
                    label = { Text(charset, fontSize = 12.sp) }
                )
            }
            IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, "关闭") }
        }
        Spacer(Modifier.height(10.dp))

        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
            modifier = Modifier.fillMaxWidth().weight(1f)
        ) {
            val viewerVScroll = rememberScrollState()
            val viewerHScroll = rememberScrollState()
            Box(Modifier.fillMaxSize()) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .verticalScroll(viewerVScroll)
                        .horizontalScroll(viewerHScroll)
                        .padding(start = 12.dp, top = 12.dp, bottom = 12.dp, end = 18.dp)
                ) {
                    Text(
                        text = content,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        lineHeight = 18.sp
                    )
                }
                LiquidVerticalScrollbar(viewerVScroll)
            }
        }

        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { offset = (offset - pageSize).coerceAtLeast(0L) }, enabled = offset > 0L) {
                    Text("上一页 64KB")
                }
                OutlinedButton(onClick = { offset = (offset + pageSize).coerceAtMost((totalLen - 1).coerceAtLeast(0L)) }, enabled = offset + pageSize < totalLen) {
                    Text("下一页 64KB")
                }
            }
            TextButton(onClick = { DesktopHelpers.copyToClipboard(content) }) {
                Icon(Icons.Default.ContentCopy, null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("复制当前页")
            }
        }
    }
}

@Composable
fun ConflictStrategyDialog(
    conflictCount: Int,
    operationLabel: String,
    conflictNames: List<String> = emptyList(),
    hasSamePathConflict: Boolean = false,
    onDismiss: () -> Unit,
    onSelect: (ConflictStrategy) -> Unit
) {
    BouncyGlassDialog(onDismissRequest = onDismiss, width = 500.dp, maxHeight = 620.dp) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(Icons.Default.WarningAmber, contentDescription = null, tint = Color(0xFFF59E0B), modifier = Modifier.size(28.dp))
            Column(Modifier.weight(1f)) {
                Text("检测到 $conflictCount 个同名文件冲突", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text("目标路径中已存在同名文件，请选择${operationLabel}时的处理方式：", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        if (conflictNames.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    conflictNames.take(5).forEach { name ->
                        Text(
                            text = "• $name",
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                    if (conflictCount > 5) {
                        Text(
                            text = "… 等共 $conflictCount 个同名项目",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        if (hasSamePathConflict) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = "提示：检测到源与目标为同一目录同名文件；选择「重命名」将创建编号副本，选择「覆盖」或「跳过」将保留原文件不覆盖以防丢失。",
                fontSize = 11.sp,
                color = if (LocalDarkTheme.current) Color(0xFFFBBF24) else Color(0xFFD97706)
            )
        }

        Spacer(Modifier.height(16.dp))
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { onSelect(ConflictStrategy.RENAME) }, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Default.DriveFileRenameOutline, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("重命名（自动编号保留两者，推荐）")
            }
            OutlinedButton(
                onClick = { onSelect(ConflictStrategy.OVERWRITE) },
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
            ) {
                Icon(Icons.Default.FileCopy, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("覆盖（替换目标路径已有文件）")
            }
            OutlinedButton(onClick = { onSelect(ConflictStrategy.SKIP) }, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Default.SkipNext, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("跳过（保留已有文件，仅处理不冲突项）")
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    }
}

@Composable
fun RecentFilesDialog(
    onDismiss: () -> Unit,
    onLocateFile: (File) -> Unit
) {
    var recent by remember { mutableStateOf<List<File>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }

    LaunchedEffect(Unit) {
        recent = withContext(Dispatchers.IO) {
            val roots = DesktopHelpers.getQuickAccessDirs().take(5).map { it.second }
            FileOperationsEngine.scanRecentFiles(roots, maxDepth = 3, maxResults = 100)
        }
        loading = false
    }

    BouncyGlassDialog(onDismissRequest = onDismiss, width = 680.dp, maxHeight = 680.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.History, null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(8.dp))
            Text("最近修改文件 (桌面/下载/文档/图片/视频)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, "关闭") }
        }
        Spacer(Modifier.height(10.dp))
        if (loading) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
        } else if (recent.isEmpty()) {
            Text("未扫描到最近文件", color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            val recentListState = rememberLazyListState()
            Box(Modifier.weight(1f).fillMaxWidth()) {
            LazyColumn(state = recentListState, modifier = Modifier.fillMaxSize().padding(end = 14.dp)) {
                items(recent) { f ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { onLocateFile(f); onDismiss() }
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        when {
                            f.isDirectory -> ModernFolderIcon(folder = f, folderName = f.name, size = 26.dp)
                            DesktopHelpers.isWindowsIconSourceFile(f) -> WindowsExeFileIcon(file = f, size = 28.dp, showFormatBadge = false)
                            DesktopHelpers.isApkFile(f) -> AndroidApkFileIcon(file = f, size = 28.dp, showFormatBadge = false)
                            ArchiveEngine.isArchiveOrSplitFile(f) -> ArchiveTypeFileIcon(file = f, modifier = Modifier.size(28.dp), iconSize = 16.dp)
                            resolveDocumentFileIconType(f.name) != null -> ModernDocumentFileIcon(extensionOrName = f.name, size = 28.dp)
                            else -> Icon(Icons.Default.InsertDriveFile, null, modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                        }
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(f.name, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(f.parent.orEmpty(), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Spacer(Modifier.width(8.dp))
                        Column(horizontalAlignment = Alignment.End) {
                            Text(ArchiveEngine.formatFileSize(f.length()), fontSize = 12.sp)
                            Text(DesktopHelpers.formatDateTime(f.lastModified()), fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
                LiquidVerticalScrollbar(recentListState)
            }
        }
    }
}

@Composable
fun FilePropertiesDialog(
    file: File,
    onDismiss: () -> Unit
) {
    var sha256 by remember { mutableStateOf("点击计算...") }
    var detectedMagic by remember { mutableStateOf("检测中...") }
    var computingHash by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(file) {
        detectedMagic = withContext(Dispatchers.IO) {
            if (file.isDirectory) "文件夹"
            else FileDetector.detectExtension(file)?.uppercase() ?: "未知 / 普通文件"
        }
    }

    BouncyGlassDialog(onDismissRequest = onDismiss, width = 540.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(if (file.isDirectory) Icons.Default.Folder else Icons.Default.Info, null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(8.dp))
            Text("文件属性与魔数校验", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, "关闭") }
        }
        Spacer(Modifier.height(12.dp))

        val rows = listOf(
            "文件名" to file.name,
            "所在路径" to (file.parent ?: file.absolutePath),
            "大小" to if (file.isFile) "${ArchiveEngine.formatFileSize(file.length())} (${file.length()} 字节)" else "目录 (${file.listFiles()?.size ?: 0} 项)",
            "修改时间" to DesktopHelpers.formatDateTime(file.lastModified()),
            "真实文件头魔数" to detectedMagic
        )
        val propScroll = rememberScrollState()
        Box(Modifier.weight(1f, fill = false).fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().verticalScroll(propScroll).padding(end = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            rows.forEach { (k, v) ->
                Row(Modifier.fillMaxWidth()) {
                    Text("$k：", fontWeight = FontWeight.SemiBold, modifier = Modifier.width(120.dp), fontSize = 13.sp)
                    Text(v, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                }
            }
            if (file.isFile) {
                HorizontalDivider(Modifier.padding(vertical = 4.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("SHA-256：", fontWeight = FontWeight.SemiBold, modifier = Modifier.width(120.dp), fontSize = 13.sp)
                    Text(sha256, fontSize = 11.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.weight(1f))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        enabled = !computingHash,
                        onClick = {
                            computingHash = true
                            sha256 = "计算中..."
                            scope.launch {
                                sha256 = withContext(Dispatchers.IO) {
                                    runCatching {
                                        val md = MessageDigest.getInstance("SHA-256")
                                        file.inputStream().use { ins ->
                                            val buf = ByteArray(256 * 1024)
                                            var n: Int
                                            while (ins.read(buf).also { n = it } != -1) md.update(buf, 0, n)
                                        }
                                        md.digest().joinToString("") { "%02x".format(it) }
                                    }.getOrElse { "计算失败: ${it.message}" }
                                }
                                computingHash = false
                            }
                        }
                    ) { Text("计算 SHA-256") }
                    TextButton(onClick = { DesktopHelpers.copyToClipboard(file.absolutePath) }) { Text("复制完整路径") }
                    TextButton(onClick = { DesktopHelpers.revealInExplorer(file) }) { Text("资源管理器定位") }
                }
            }
        }
            LiquidVerticalScrollbar(propScroll)
        }
    }
}

/**
 * Synced Settings, Engine Diagnostics, Keyboard Shortcuts & About dialog with Android avatar.
 */
@Composable
fun SettingsAboutDialog(
    themeMode: Int,
    onThemeModeChange: (Int) -> Unit,
    onDismiss: () -> Unit
) {
    var customFfmpeg by remember { mutableStateOf(AppSettingsStore.getCustomFfmpegPath()) }
    var ffmpegStatus by remember { mutableStateOf(FfmpegLocator.detectStatus(customFfmpeg.ifBlank { null }, forceRefresh = true)) }
    var showPasswordManager by remember { mutableStateOf(false) }
    var savedPasswordCount by remember { mutableStateOf(AppSettingsStore.getSavedCommonPasswords().size) }

    BouncyGlassDialog(onDismissRequest = onDismiss, width = 640.dp, maxHeight = 760.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            (AppIconResources.crispIcon128 ?: AppIconResources.iconBitmap)?.let { av ->
                Image(
                    bitmap = av,
                    contentDescription = "AngiTQ工具箱图标",
                    contentScale = ContentScale.Crop,
                    filterQuality = FilterQuality.High,
                    modifier = Modifier
                        .size(54.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .border(1.5.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f), RoundedCornerShape(14.dp))
                )
                Spacer(Modifier.width(12.dp))
            }
            Column(Modifier.weight(1f)) {
                Text("AngiTQ工具箱 Windows 桌面版", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                val runtimeArchLabel = remember {
                    val arch = System.getProperty("os.arch", "").lowercase()
                    when {
                        arch.contains("aarch64") || arch.contains("arm64") -> "Windows ARM64 原生"
                        arch.contains("64") -> "Windows x64 原生"
                        else -> arch.uppercase()
                    }
                }
                Text("v2.0.11 ($runtimeArchLabel) · 同步 Android v1.12.7 内核 · 极速冷启动优化", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, "关闭") }
        }
        Spacer(Modifier.height(14.dp))

        val settingsScroll = rememberScrollState()
        Box(Modifier.weight(1f, fill = false).fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().verticalScroll(settingsScroll).padding(end = 14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            // Theme Mode
            Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("外观主题（同步 Android LiquidGlass 配色）", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(0 to "跟随 Windows 系统", 1 to "浅色液态玻璃", 2 to "深色 OLED 纯黑").forEach { (m, lbl) ->
                            FilterChip(selected = themeMode == m, onClick = { onThemeModeChange(m) }, label = { Text(lbl) })
                        }
                    }
                }
            }

            // Saved Password Book Management (synced with Android)
            Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f), modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text("记住的密码管理（常用提取口令本）", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                        Text(
                            "当前已安全保存 $savedPasswordCount 条常用提取口令，支持解压界面一键极速填充与集中管理。",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    FilledTonalButton(onClick = { showPasswordManager = true }) {
                        Icon(Icons.Default.VpnKey, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("管理密码")
                    }
                }
            }

            // Native & FFmpeg Engine Status
            Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("底层原生内核状态", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    Text("• 7-Zip / LZMA SDK：${NativeArchiveBridge.get7zVersion()}  |  bit7z：${NativeArchiveBridge.getBit7zVersion()}（高速原生首选引擎）", fontSize = 12.sp)
                    Text("• UnRAR 原生引擎：${NativeArchiveBridge.getUnrarVersion()} (正式版，支持 64位伪装偏移 & 128MB 扫描)", fontSize = 12.sp)
                    Text("• Zip4j 引擎：2.12.0（备用兼容引擎 · PKWare .z01/.zip 分卷 & AES 回退）", fontSize = 12.sp)
                    Text("• 支持压缩格式（对齐 Android 端）：ZIP、7Z、TAR、TAR.GZ、TAR.BZ2、TAR.XZ、GZ、BZ2、XZ、WIM", fontSize = 12.sp)
                    Text(
                        "• FFmpeg 媒体引擎：${if (ffmpegStatus.isAvailable) (if (ffmpegStatus.isBundled) "已内置开箱即用" else "外部可用") else "未检测到"} (${ffmpegStatus.versionLine.take(60)})",
                        fontSize = 12.sp,
                        color = if (ffmpegStatus.isAvailable) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                    )
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = customFfmpeg,
                            onValueChange = { customFfmpeg = it },
                            label = { Text("自定义 FFmpeg 路径 (留空优先使用内置)") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedButton(onClick = {
                            LiquidGlassFilePicker.pickSingleFile("选择 ffmpeg.exe", filterDesc = "可执行文件", extensions = listOf("exe")) { picked ->
                                if (picked != null) {
                                    customFfmpeg = picked.absolutePath
                                    AppSettingsStore.setCustomFfmpegPath(customFfmpeg)
                                    ffmpegStatus = FfmpegLocator.detectStatus(customFfmpeg, forceRefresh = true)
                                }
                            }
                        }) { Text("浏览") }
                        Button(onClick = {
                            AppSettingsStore.setCustomFfmpegPath(customFfmpeg)
                            ffmpegStatus = FfmpegLocator.detectStatus(customFfmpeg.ifBlank { null }, forceRefresh = true)
                        }) { Text("应用") }
                    }
                }
            }

            // Windows Keyboard Shortcuts
            Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Windows 桌面快捷键速查", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    Text("• Ctrl+单击 / Shift+单击 / Ctrl+A：散选 / 连选 / 全选", fontSize = 12.sp)
                    Text("• 双击文件：图片内置查看、视频调用系统播放器、压缩包直开解压弹窗", fontSize = 12.sp)
                    Text("• 右键条目：打开桌面完整上下文菜单（解压/分卷/纠错/伪装/定位）", fontSize = 12.sp)
                    Text("• Ctrl+C / Ctrl+X / Ctrl+V / Ctrl+Z：复制 / 剪切 / 粘贴 / 撤销", fontSize = 12.sp)
                    Text("• F2 重命名 · F5 刷新 · Delete 系统回收站 · Shift+Delete 永久删除 · Backspace 返回上级", fontSize = 12.sp)
                    Text("• ↑ / ↓ / PageUp / PageDown / Home / End：键盘上下浏览列表并自动跟随滚动，Enter 打开选中项", fontSize = 12.sp)
                    Text("• 全局拖拽：直接从 Windows 资源管理器拖入文件/文件夹即可操作", fontSize = 12.sp)
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

            // 开发者信息与声明（与 Android 版保持一致）
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = "开发者：AngiTQ",
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.88f)
                )
                Text(
                    text = "声明：该应用为个人开发仅学习交流使用，不可用于商业用途。",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.error.copy(alpha = 0.88f),
                    textAlign = TextAlign.Center,
                    lineHeight = 17.sp,
                    modifier = Modifier.padding(horizontal = 8.dp)
                )
            }
        }
            LiquidVerticalScrollbar(settingsScroll)
        }
    }

    if (showPasswordManager) {
        SavedPasswordManagerDialog(
            onDismiss = { showPasswordManager = false },
            onChanged = { savedPasswordCount = AppSettingsStore.getSavedCommonPasswords().size }
        )
    }
}
