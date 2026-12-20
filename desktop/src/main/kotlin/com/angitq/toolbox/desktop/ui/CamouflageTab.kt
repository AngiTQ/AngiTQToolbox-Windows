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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.angitq.toolbox.core.archive.ArchiveEngine
import com.angitq.toolbox.core.tools.CamouflageProbe
import com.angitq.toolbox.core.tools.FileCamouflageEngine
import com.angitq.toolbox.desktop.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun CamouflageTab(
    droppedFiles: List<File>,
    onConsumeDropped: () -> Unit,
    onShowMessage: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    var mode by remember { mutableStateOf(0) } // 0 = 图种/视频种制作, 1 = 智能探测与还原

    // Mode 0 state
    var coverFile by remember { mutableStateOf<File?>(null) }
    var archiveFormat by remember { mutableStateOf("zip") } // "zip", "7z", "rar"
    var directAppendArchive by remember { mutableStateOf(false) }
    var payloadFiles by remember { mutableStateOf<List<File>>(emptyList()) }
    var existingArchiveFile by remember { mutableStateOf<File?>(null) }
    var polyPassword by remember { mutableStateOf("") }

    val isEffectiveDirectAppend = (archiveFormat == "rar") || directAppendArchive

    // Mode 1 state (Restore)
    var restoreFile by remember { mutableStateOf<File?>(null) }
    var probeResult by remember { mutableStateOf<CamouflageProbe?>(null) }
    var restorePassword by remember { mutableStateOf("") }
    var restoreOutDir by remember { mutableStateOf(File(System.getProperty("user.home"), "Downloads/AngiTQ_Restored")) }

    var busyMsg by remember { mutableStateOf<String?>(null) }
    var busyProgress by remember { mutableStateOf(0f) }

    LaunchedEffect(droppedFiles) {
        if (droppedFiles.isNotEmpty()) {
            when (mode) {
                0 -> {
                    if (coverFile == null && droppedFiles.size == 1) {
                        coverFile = droppedFiles.first()
                    } else if (isEffectiveDirectAppend) {
                        existingArchiveFile = droppedFiles.first()
                    } else {
                        payloadFiles = (payloadFiles + droppedFiles).distinctBy { it.absolutePath }
                    }
                }
                1 -> {
                    val f = droppedFiles.first()
                    restoreFile = f
                    probeResult = withContext(Dispatchers.IO) { FileCamouflageEngine.probeFile(f) }
                }
            }
            onConsumeDropped()
        }
    }

    val mainScroll = rememberScrollState()
    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(mainScroll).padding(start = 20.dp, top = 20.dp, bottom = 20.dp, end = 26.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text("文件伪装与加密还原", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Text(
                "支持原生多线程 7-Zip（ZIP / 7Z）高速打包及官方 RAR（RAR4 / RAR5）零重压直拼，与 Android 端 AngiTQ工具箱 完全互通。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                FilterChip(selected = mode == 0, onClick = { mode = 0 }, label = { Text("图种 / 视频种制作") })
                FilterChip(selected = mode == 1, onClick = { mode = 1 }, label = { Text("智能探测与还原") })
            }

            busyMsg?.let { msg ->
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
                    Column(modifier = Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(msg, fontWeight = FontWeight.Medium)
                        LinearProgressIndicator(progress = { busyProgress.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                    }
                }
            }

            when (mode) {
                0 -> {
                    Card(shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text("1. 选择封面外壳（图片 JPG/PNG/WebP 或视频 MP4）", fontWeight = FontWeight.SemiBold)
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                OutlinedButton(onClick = {
                                    LiquidGlassFilePicker.pickSingleFile("选择封面外壳文件") { picked ->
                                        if (picked != null) coverFile = picked
                                    }
                                }) {
                                    Icon(Icons.Default.Image, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("选择封面文件")
                                }
                                Text(coverFile?.absolutePath ?: "未选择（可直接拖入文件）", style = MaterialTheme.typography.bodySmall)
                            }

                            HorizontalDivider()
                            Text("2. 选择尾部隐藏载荷格式与处理引擎", fontWeight = FontWeight.SemiBold)
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                FilterChip(
                                    selected = archiveFormat == "zip",
                                    onClick = { archiveFormat = "zip" },
                                    label = { Text("ZIP (原生 7-Zip)") }
                                )
                                FilterChip(
                                    selected = archiveFormat == "7z",
                                    onClick = { archiveFormat = "7z" },
                                    label = { Text("7Z (原生 7-Zip)") }
                                )
                                FilterChip(
                                    selected = archiveFormat == "rar",
                                    onClick = { archiveFormat = "rar" },
                                    label = { Text("RAR (官方包直拼)") }
                                )
                            }

                            if (archiveFormat != "rar") {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Checkbox(
                                        checked = directAppendArchive,
                                        onCheckedChange = { directAppendArchive = it }
                                    )
                                    Text(
                                        "直接拼接已有 .${archiveFormat} 压缩包（免重新打包，保留原加密参数）",
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                }
                            } else {
                                Text(
                                    "RAR 格式采用零重压直拼模式：请先用官方 WinRAR / RAR 打包（支持加密 RAR4 / RAR5），本工具校验魔数头后直接无损拼接至封面尾部。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }

                            HorizontalDivider()
                            if (isEffectiveDirectAppend) {
                                Text(
                                    "3. 选择已有 .${archiveFormat} 压缩包（支持已加密包，零重压直拼）",
                                    fontWeight = FontWeight.SemiBold
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                    OutlinedButton(onClick = {
                                        LiquidGlassFilePicker.pickSingleFile("选择已有 .${archiveFormat} 压缩包") { picked ->
                                            if (picked != null) existingArchiveFile = picked
                                        }
                                    }) {
                                        Icon(Icons.Default.FolderZip, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("选择 .${archiveFormat} 压缩包")
                                    }
                                    Text(
                                        existingArchiveFile?.let { "${it.absolutePath} (${ArchiveEngine.formatFileSize(it.length())})" }
                                            ?: "未选择（支持已加密/未加密标准压缩包）",
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                }
                            } else {
                                Text("3. 选择要隐藏的文件/文件夹（支持多选，原生多线程 7-Zip 打包）", fontWeight = FontWeight.SemiBold)
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    OutlinedButton(onClick = {
                                        LiquidGlassFilePicker.pickMultipleFiles("选择要隐藏的文件", allowDirectories = true) { picked ->
                                            if (picked.isNotEmpty()) payloadFiles = (payloadFiles + picked).distinctBy { it.absolutePath }
                                        }
                                    }) {
                                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("添加隐藏文件 (${payloadFiles.size})")
                                    }
                                    if (payloadFiles.isNotEmpty()) {
                                        TextButton(onClick = { payloadFiles = emptyList() }) { Text("清空列表") }
                                    }
                                }
                                payloadFiles.take(8).forEach { f ->
                                    Text("• ${f.name} (${if (f.isDirectory) "文件夹" else ArchiveEngine.formatFileSize(f.length())})", style = MaterialTheme.typography.bodySmall)
                                }
                                if (payloadFiles.size > 8) {
                                    Text("... 等共 ${payloadFiles.size} 项", style = MaterialTheme.typography.labelSmall)
                                }

                                OutlinedTextField(
                                    value = polyPassword,
                                    onValueChange = { polyPassword = it },
                                    label = {
                                        Text(
                                            if (archiveFormat == "7z") "隐藏 7Z AES-256 密码（含加密文件头，可选）"
                                            else "隐藏 ZIP 密码（原生 7-Zip 加密，可选）"
                                        )
                                    },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }

                            val canStart = coverFile != null && busyMsg == null &&
                                if (isEffectiveDirectAppend) existingArchiveFile != null else payloadFiles.isNotEmpty()

                            Button(
                                onClick = {
                                    val cover = coverFile ?: return@Button
                                    val defaultOut = File(cover.parentFile, "disguised_${cover.name}")
                                    val fmt = archiveFormat
                                    val directMode = isEffectiveDirectAppend
                                    val existingArc = existingArchiveFile
                                    val payloads = payloadFiles.toList()
                                    val pwd = polyPassword
                                    LiquidGlassFilePicker.pickSaveFile("保存伪装文件", defaultOut) { target ->
                                        if (target != null) {
                                            scope.launch {
                                                busyMsg = "正在合成伪装文件..."
                                                busyProgress = 0.05f
                                                val err = withContext(Dispatchers.IO) {
                                                    runCatching {
                                                        if (directMode) {
                                                            FileCamouflageEngine.createPolyglotFromExistingArchive(
                                                                coverFile = cover,
                                                                archiveFile = existingArc!!,
                                                                outputFile = target,
                                                                expectedFormat = fmt
                                                            ) { p, m ->
                                                                busyProgress = p; busyMsg = m
                                                            }
                                                        } else {
                                                            FileCamouflageEngine.createPolyglotDisguise(
                                                                coverFile = cover,
                                                                payloadFiles = payloads,
                                                                outputFile = target,
                                                                password = pwd,
                                                                archiveFormat = fmt
                                                            ) { p, m ->
                                                                busyProgress = p; busyMsg = m
                                                            }
                                                        }
                                                    }.exceptionOrNull()
                                                }
                                                busyMsg = null
                                                if (err == null) onShowMessage("伪装制作成功 (${fmt.uppercase()})：${target.absolutePath}")
                                                else onShowMessage("制作失败：${err.message}")
                                            }
                                        }
                                    }
                                },
                                enabled = canStart
                            ) {
                                Icon(Icons.Default.Security, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(if (isEffectiveDirectAppend) "零重压拼接生成伪装文件" else "原生 7-Zip 生成伪装文件")
                            }
                        }
                    }
                }

                1 -> {
                    Card(shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text("选择或拖入疑似伪装文件，自动探测尾部 ZIP / 7Z / RAR 隐藏载荷并还原", fontWeight = FontWeight.SemiBold)
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                OutlinedButton(onClick = {
                                    LiquidGlassFilePicker.pickSingleFile("选择需要还原的伪装文件") { f ->
                                        if (f != null) {
                                            restoreFile = f
                                            scope.launch {
                                                probeResult = withContext(Dispatchers.IO) { FileCamouflageEngine.probeFile(f) }
                                            }
                                        }
                                    }
                                }) { Text("选择待还原文件") }
                                Text(restoreFile?.absolutePath ?: "未选择", style = MaterialTheme.typography.bodySmall)
                            }

                            probeResult?.let { probe ->
                                val (label, tint) = when (probe) {
                                    is CamouflageProbe.EmbeddedArchive -> "已识别：尾部隐藏 ${probe.format.uppercase()} 压缩包（起始偏移 ${probe.offset} 字节）" to MaterialTheme.colorScheme.secondary
                                    is CamouflageProbe.Clean -> "未检测到隐藏 ZIP / 7Z / RAR 压缩包载荷" to MaterialTheme.colorScheme.error
                                }
                                Text(label, color = tint, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium)
                            }

                            OutlinedTextField(
                                value = restorePassword,
                                onValueChange = { restorePassword = it },
                                label = { Text("解压密码（若隐藏压缩包已加密请填写，无密码留空）") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                OutlinedTextField(
                                    value = restoreOutDir.absolutePath,
                                    onValueChange = { restoreOutDir = File(it) },
                                    label = { Text("还原输出目录") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                                OutlinedButton(onClick = {
                                    LiquidGlassFilePicker.pickDirectory("选择还原输出目录", restoreOutDir) { dir ->
                                        if (dir != null) restoreOutDir = dir
                                    }
                                }) { Text("浏览") }
                            }

                            Button(
                                onClick = {
                                    val src = restoreFile ?: return@Button
                                    val outDir = restoreOutDir
                                    val pwd = restorePassword
                                    scope.launch {
                                        busyMsg = "正在还原伪装文件..."
                                        busyProgress = 0.15f
                                        val res = withContext(Dispatchers.IO) {
                                            runCatching {
                                                FileCamouflageEngine.restoreDisguisedFile(src, outDir, pwd) { p, m ->
                                                    busyProgress = p; busyMsg = m
                                                }
                                            }
                                        }
                                        busyMsg = null
                                        res.onSuccess { onShowMessage(it) }
                                            .onFailure { onShowMessage("还原失败：${it.message}") }
                                    }
                                },
                                enabled = restoreFile != null && probeResult !is CamouflageProbe.Clean && busyMsg == null
                            ) {
                                Icon(Icons.Default.LockOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("一键还原提取")
                            }
                        }
                    }
                }
            }
        }
        LiquidVerticalScrollbar(mainScroll)
    }
}
