package com.angitq.toolbox.desktop.ui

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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.angitq.toolbox.core.archive.ArchiveEngine
import com.angitq.toolbox.core.tools.*
import com.angitq.toolbox.desktop.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

@Composable
fun EzConvertTab(
    droppedFiles: List<File>,
    onConsumeDropped: () -> Unit,
    onShowMessage: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    var inputFiles by remember { mutableStateOf<List<File>>(emptyList()) }
    var probeInfo by remember { mutableStateOf<MediaProbeInfo?>(null) }
    var outputDir by remember {
        mutableStateOf(File(System.getProperty("user.home", "."), "Videos/AngiTQ_Converted"))
    }
    var mode by remember { mutableStateOf(ConvertTaskMode.VIDEO_CONVERT) }
    var targetFormat by remember { mutableStateOf("mp4") }
    var videoCodec by remember { mutableStateOf("libx264") }
    var crf by remember { mutableStateOf(23) }
    var maxHeight by remember { mutableStateOf(0) }
    var audioBitrate by remember { mutableStateOf("192k") }
    var trimStart by remember { mutableStateOf("00:00:00") }
    var trimEnd by remember { mutableStateOf("") }
    var losslessTrim by remember { mutableStateOf(true) }
    var gifFps by remember { mutableStateOf(12) }
    var gifWidth by remember { mutableStateOf(480) }

    var ffmpegStatus by remember {
        mutableStateOf(FfmpegLocator.detectStatus(AppSettingsStore.getCustomFfmpegPath().ifBlank { null }))
    }
    var isRunning by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf(0f) }
    var statusText by remember { mutableStateOf("请选择或拖入音视频文件开始转换（支持批量队列）") }
    var logs by remember { mutableStateOf("") }
    val cancelFlag = remember { AtomicBoolean(false) }

    fun probeFirst(files: List<File>) {
        val first = files.firstOrNull { it.isFile } ?: return
        scope.launch {
            val info = withContext(Dispatchers.IO) {
                runCatching {
                    EzConvertEngine.probeMedia(first, AppSettingsStore.getCustomFfmpegPath().ifBlank { null })
                }.getOrNull()
            }
            probeInfo = info
        }
    }

    LaunchedEffect(droppedFiles) {
        if (droppedFiles.isNotEmpty()) {
            val valid = droppedFiles.filter { it.isFile }
            if (valid.isNotEmpty()) {
                inputFiles = valid
                probeFirst(valid)
                statusText = "已载入 ${valid.size} 个媒体文件"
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
        // FFmpeg status card
        LiquidGlassCard(
            modifier = Modifier.fillMaxWidth(),
            accentTint = if (ffmpegStatus.isAvailable) Color(0xFF10B981) else MaterialTheme.colorScheme.error
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    if (ffmpegStatus.isAvailable) Icons.Default.CheckCircle else Icons.Default.Warning,
                    contentDescription = null,
                    tint = if (ffmpegStatus.isAvailable) Color(0xFF10B981) else MaterialTheme.colorScheme.error
                )
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        if (ffmpegStatus.isBundled) "内置 FFmpeg 引擎就绪（开箱即用）"
                        else if (ffmpegStatus.isAvailable) "系统 / 自定义 FFmpeg 就绪"
                        else "未检测到 FFmpeg，请前往设置指定路径",
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp
                    )
                    Text(
                        ffmpegStatus.ffmpegPath ?: ffmpegStatus.versionLine,
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                TextButton(onClick = {
                    ffmpegStatus = FfmpegLocator.detectStatus(AppSettingsStore.getCustomFfmpegPath().ifBlank { null }, forceRefresh = true)
                }) {
                    Text("刷新检测", fontSize = 12.sp)
                }
            }
        }

        // Input & Output selection card
        LiquidGlassCard(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.MovieFilter, null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(8.dp))
                    Text("输入媒体队列与输出目录", fontWeight = FontWeight.Bold, fontSize = 15.sp, modifier = Modifier.weight(1f))
                    Button(
                        onClick = {
                            LiquidGlassFilePicker.pickMultipleFiles(
                                title = "选择视频或音频文件",
                                filterDesc = "音视频文件",
                                extensions = listOf("mp4", "mkv", "mov", "avi", "flv", "webm", "wmv", "ts", "m4s", "mp3", "flac", "wav", "aac", "m4a", "ogg", "opus")
                            ) { picked ->
                                if (picked.isNotEmpty()) {
                                    inputFiles = picked
                                    probeFirst(picked)
                                    statusText = "已选择 ${picked.size} 个媒体文件"
                                }
                            }
                        },
                        enabled = !isRunning
                    ) {
                        Icon(Icons.Default.VideoLibrary, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("选择文件")
                    }
                    if (inputFiles.isNotEmpty()) {
                        Spacer(Modifier.width(6.dp))
                        TextButton(onClick = { inputFiles = emptyList(); probeInfo = null }, enabled = !isRunning) {
                            Text("清空")
                        }
                    }
                }

                if (inputFiles.isEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            "支持直接将 MP4 / MKV / MOV / AVI / FLV / MP3 / FLAC 等文件拖入窗口",
                            modifier = Modifier.padding(14.dp),
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            val first = inputFiles.first()
                            Text(
                                if (inputFiles.size == 1) "${first.name} (${ArchiveEngine.formatFileSize(first.length())})"
                                else "共 ${inputFiles.size} 个文件：${first.name} 等",
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 13.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            probeInfo?.let { info ->
                                val res = if (info.width > 0) "${info.width}×${info.height}" else "纯音频"
                                Text(
                                    "时长 ${EzConvertEngine.formatDuration(info.durationSec)} · 分辨率 $res · 视频 ${info.videoCodec.ifBlank { "-" }} · 音频 ${info.audioCodec.ifBlank { "-" }} · 码率 ${info.bitrateKbps} kbps",
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = outputDir.absolutePath,
                        onValueChange = { outputDir = File(it) },
                        label = { Text("输出目录") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedButton(onClick = {
                        LiquidGlassFilePicker.pickDirectory("选择转换输出目录", outputDir) { dir ->
                            if (dir != null) outputDir = dir
                        }
                    }) { Text("浏览") }
                    IconButton(onClick = {
                        if (!outputDir.exists()) outputDir.mkdirs()
                        DesktopHelpers.revealInExplorer(outputDir)
                    }) {
                        Icon(Icons.Default.FolderOpen, "打开输出目录")
                    }
                }
            }
        }

        // Mode & parameters card
        LiquidGlassCard(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("转换模式", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    ConvertTaskMode.entries.forEach { m ->
                        FilterChip(
                            selected = mode == m,
                            onClick = {
                                mode = m
                                targetFormat = when (m) {
                                    ConvertTaskMode.VIDEO_CONVERT -> "mp4"
                                    ConvertTaskMode.AUDIO_EXTRACT -> "mp3"
                                    ConvertTaskMode.TRIM_CUT -> inputFiles.firstOrNull()?.extension?.lowercase()?.ifBlank { "mp4" } ?: "mp4"
                                    ConvertTaskMode.VIDEO_TO_GIF -> "gif"
                                }
                            },
                            label = { Text(m.label, fontSize = 12.sp) }
                        )
                    }
                }

                when (mode) {
                    ConvertTaskMode.VIDEO_CONVERT -> {
                        Text("目标封装格式", fontSize = 12.sp, fontWeight = FontWeight.Medium)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf("mp4", "mkv", "mov", "webm", "avi").forEach { fmt ->
                                FilterChip(
                                    selected = targetFormat == fmt,
                                    onClick = { targetFormat = fmt },
                                    label = { Text(fmt.uppercase(), fontSize = 12.sp) }
                                )
                            }
                        }

                        Text("视频编码器与压缩画质 (CRF)", fontSize = 12.sp, fontWeight = FontWeight.Medium)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(
                                "libx264" to "H.264 通用",
                                "libx265" to "H.265 高压缩",
                                "copy" to "无损流拷贝 (极速)"
                            ).forEach { (codec, label) ->
                                FilterChip(
                                    selected = videoCodec == codec,
                                    onClick = { videoCodec = codec },
                                    label = { Text(label, fontSize = 12.sp) }
                                )
                            }
                        }

                        if (videoCodec != "copy") {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text("画质：", fontSize = 12.sp)
                                listOf(18 to "极清 (CRF 18)", 23 to "标准 (CRF 23)", 28 to "高压缩 (CRF 28)").forEach { (v, l) ->
                                    FilterChip(selected = crf == v, onClick = { crf = v }, label = { Text(l, fontSize = 11.sp) })
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text("分辨率上限：", fontSize = 12.sp)
                                listOf(0 to "保持原尺寸", 1080 to "1080P", 720 to "720P", 480 to "480P").forEach { (h, l) ->
                                    FilterChip(selected = maxHeight == h, onClick = { maxHeight = h }, label = { Text(l, fontSize = 11.sp) })
                                }
                            }
                        }
                    }

                    ConvertTaskMode.AUDIO_EXTRACT -> {
                        Text("输出音频格式", fontSize = 12.sp, fontWeight = FontWeight.Medium)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf("mp3", "flac", "aac", "m4a", "wav", "ogg", "opus").forEach { fmt ->
                                FilterChip(
                                    selected = targetFormat == fmt,
                                    onClick = { targetFormat = fmt },
                                    label = { Text(fmt.uppercase(), fontSize = 12.sp) }
                                )
                            }
                        }
                        if (targetFormat !in setOf("flac", "wav")) {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text("音频码率：", fontSize = 12.sp)
                                listOf("128k", "192k", "256k", "320k").forEach { br ->
                                    FilterChip(selected = audioBitrate == br, onClick = { audioBitrate = br }, label = { Text(br, fontSize = 12.sp) })
                                }
                            }
                        }
                    }

                    ConvertTaskMode.TRIM_CUT -> {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                            OutlinedTextField(
                                value = trimStart,
                                onValueChange = { trimStart = it },
                                label = { Text("起始时间 (HH:MM:SS)") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedTextField(
                                value = trimEnd,
                                onValueChange = { trimEnd = it },
                                label = { Text("结束时间 (留空到末尾)") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = losslessTrim, onCheckedChange = { losslessTrim = it })
                            Text("无损流拷贝裁剪（秒级完成；取消勾选可帧级精确重编码）", fontSize = 12.sp)
                        }
                    }

                    ConvertTaskMode.VIDEO_TO_GIF -> {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("帧率：", fontSize = 12.sp)
                            listOf(10, 12, 15, 20).forEach { fps ->
                                FilterChip(selected = gifFps == fps, onClick = { gifFps = fps }, label = { Text("${fps} FPS", fontSize = 11.sp) })
                            }
                            Spacer(Modifier.width(10.dp))
                            Text("宽度：", fontSize = 12.sp)
                            listOf(320, 480, 640, 720).forEach { w ->
                                FilterChip(selected = gifWidth == w, onClick = { gifWidth = w }, label = { Text("${w}px", fontSize = 11.sp) })
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                            OutlinedTextField(
                                value = trimStart,
                                onValueChange = { trimStart = it },
                                label = { Text("截取起始时间") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedTextField(
                                value = trimEnd,
                                onValueChange = { trimEnd = it },
                                label = { Text("截取结束时间 (留空全片)") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }

                // Action row
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Button(
                        enabled = !isRunning && inputFiles.isNotEmpty() && ffmpegStatus.isAvailable,
                        onClick = {
                            cancelFlag.set(false)
                            isRunning = true
                            progress = 0f
                            logs = ""
                            val opts = ConvertOptions(
                                mode = mode,
                                targetFormat = targetFormat,
                                videoCodec = videoCodec,
                                crf = crf,
                                maxHeight = maxHeight,
                                audioBitrate = audioBitrate,
                                trimStart = trimStart,
                                trimEnd = trimEnd,
                                gifFps = gifFps,
                                gifWidth = gifWidth,
                                losslessTrim = losslessTrim
                            )
                            val filesSnapshot = inputFiles.toList()
                            DesktopTaskManager.launchTask(
                                title = "音视频转换 (${filesSnapshot.size} 项)",
                                initialDetail = "准备启动 FFmpeg...",
                                refreshFilesOnSuccess = true,
                                successTitle = "音视频转换完成",
                                successMessage = { it },
                                successActionLabel = "打开输出目录",
                                successAction = { DesktopHelpers.revealInExplorer(outputDir) }
                            ) { report ->
                                val outputs = mutableListOf<File>()
                                val errors = mutableListOf<String>()
                                try {
                                    filesSnapshot.forEachIndexed { idx, file ->
                                        if (cancelFlag.get()) return@forEachIndexed
                                        val baseFrac = idx.toFloat() / filesSnapshot.size
                                        val span = 1f / filesSnapshot.size
                                        runCatching {
                                            val out = EzConvertEngine.convertFile(
                                                input = file,
                                                outputDir = outputDir,
                                                options = opts,
                                                customFfmpegPath = AppSettingsStore.getCustomFfmpegPath().ifBlank { null },
                                                onProgress = { p, msg ->
                                                    val overall = (baseFrac + p * span).coerceIn(0f, 1f)
                                                    progress = overall
                                                    val lineMsg = "[${idx + 1}/${filesSnapshot.size}] $msg"
                                                    statusText = lineMsg
                                                    report(overall, lineMsg)
                                                },
                                                onLog = { line ->
                                                    logs = (logs + "\n" + line).takeLast(4000)
                                                },
                                                cancelCheck = { cancelFlag.get() }
                                            )
                                            outputs.add(out)
                                        }.onFailure { err ->
                                            errors.add("${file.name}: ${err.message}")
                                        }
                                    }
                                } finally {
                                    isRunning = false
                                }
                                if (outputs.isNotEmpty()) {
                                    progress = 1f
                                    val summary = "转换完成：成功 ${outputs.size} 个" + if (errors.isNotEmpty()) "，失败 ${errors.size} 个" else ""
                                    statusText = summary
                                    "$summary，已保存到 ${outputDir.absolutePath}"
                                } else {
                                    val failMsg = errors.firstOrNull() ?: "任务已取消"
                                    statusText = "转换失败：$failMsg"
                                    throw RuntimeException(failMsg)
                                }
                            }
                        }
                    ) {
                        Icon(Icons.Default.PlayArrow, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (isRunning) "正在转换..." else "开始转换 (${inputFiles.size})")
                    }

                    if (isRunning) {
                        OutlinedButton(onClick = { cancelFlag.set(true) }) {
                            Icon(Icons.Default.Stop, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("中止任务")
                        }
                    }

                    Text(statusText, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                }

                if (isRunning || progress > 0f) {
                    LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                }
                if (logs.isNotBlank()) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                        modifier = Modifier.fillMaxWidth().heightIn(max = 140.dp)
                    ) {
                        val logScroll = rememberScrollState()
                        Box(Modifier.fillMaxWidth()) {
                            Text(
                                logs.trim(),
                                fontFamily = FontFamily.Monospace,
                                fontSize = 10.sp,
                                modifier = Modifier.fillMaxWidth().verticalScroll(logScroll).padding(start = 8.dp, top = 8.dp, bottom = 8.dp, end = 16.dp)
                            )
                            LiquidVerticalScrollbar(logScroll)
                        }
                    }
                }
            }
        }
    }
        LiquidVerticalScrollbar(mainScroll)
    }
}
