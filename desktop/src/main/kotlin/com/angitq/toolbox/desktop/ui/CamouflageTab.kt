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
    var mode by remember { mutableStateOf(0) } // 0 = 图种/视频种, 1 = AES加密PNG(_ANGITQ_MENC_), 2 = 识别与还原

    // Mode 0 state
    var coverFile by remember { mutableStateOf<File?>(null) }
    var payloadFiles by remember { mutableStateOf<List<File>>(emptyList()) }
    var polyPassword by remember { mutableStateOf("") }

    // Mode 1 state
    var mencSourceFile by remember { mutableStateOf<File?>(null) }
    var mencPassword by remember { mutableStateOf("") }

    // Mode 2 state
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
                    if (coverFile == null && droppedFiles.size == 1) coverFile = droppedFiles.first()
                    else payloadFiles = (payloadFiles + droppedFiles).distinctBy { it.absolutePath }
                }
                1 -> mencSourceFile = droppedFiles.first()
                2 -> {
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
            "完全兼容 Android 端 AngiTQ工具箱 的图种/视频种与 _ANGITQ_MENC_ AES-256-CBC 加密伪装 PNG 格式。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            FilterChip(selected = mode == 0, onClick = { mode = 0 }, label = { Text("图种 / 视频种制作") })
            FilterChip(selected = mode == 1, onClick = { mode = 1 }, label = { Text("加密伪装 PNG (_ANGITQ_MENC_)") })
            FilterChip(selected = mode == 2, onClick = { mode = 2 }, label = { Text("智能探测与还原") })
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
                                DesktopHelpers.pickSingleFile("选择封面外壳文件")?.let { coverFile = it }
                            }) {
                                Icon(Icons.Default.Image, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("选择封面文件")
                            }
                            Text(coverFile?.absolutePath ?: "未选择（可直接拖入文件）", style = MaterialTheme.typography.bodySmall)
                        }

                        HorizontalDivider()
                        Text("2. 选择要隐藏的文件/文件夹（支持多选）", fontWeight = FontWeight.SemiBold)
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            OutlinedButton(onClick = {
                                val picked = DesktopHelpers.pickMultipleFiles("选择要隐藏的文件", allowDirectories = true)
                                if (picked.isNotEmpty()) payloadFiles = (payloadFiles + picked).distinctBy { it.absolutePath }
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
                            label = { Text("隐藏载荷 AES-256 密码（可选）") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )

                        Button(
                            onClick = {
                                val cover = coverFile ?: return@Button
                                val defaultOut = File(cover.parentFile, "disguised_${cover.name}")
                                val target = DesktopHelpers.pickSaveFile("保存伪装文件", defaultOut) ?: return@Button
                                val payloads = payloadFiles.toList()
                                val pwd = polyPassword
                                scope.launch {
                                    busyMsg = "正在合成伪装文件..."
                                    busyProgress = 0.1f
                                    val err = withContext(Dispatchers.IO) {
                                        runCatching {
                                            FileCamouflageEngine.createPolyglotDisguise(cover, payloads, target, pwd) { p, m ->
                                                busyProgress = p; busyMsg = m
                                            }
                                        }.exceptionOrNull()
                                    }
                                    busyMsg = null
                                    if (err == null) onShowMessage("伪装制作成功：${target.absolutePath}")
                                    else onShowMessage("制作失败：${err.message}")
                                }
                            },
                            enabled = coverFile != null && payloadFiles.isNotEmpty() && busyMsg == null
                        ) {
                            Icon(Icons.Default.Security, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("生成伪装文件")
                        }
                    }
                }
            }

            1 -> {
                Card(shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("将任意视频或文件使用 AES-256-CBC 加密伪装为 1×1 PNG（与手机端互通）", fontWeight = FontWeight.SemiBold)
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            OutlinedButton(onClick = {
                                DesktopHelpers.pickSingleFile("选择要加密的文件")?.let { mencSourceFile = it }
                            }) { Text("选择源文件") }
                            Text(mencSourceFile?.absolutePath ?: "未选择", style = MaterialTheme.typography.bodySmall)
                        }
                        OutlinedTextField(
                            value = mencPassword,
                            onValueChange = { mencPassword = it },
                            label = { Text("设置加密密码（必填）") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Button(
                            onClick = {
                                val src = mencSourceFile ?: return@Button
                                val defaultOut = File(src.parentFile, "${src.nameWithoutExtension}_menc.png")
                                val target = DesktopHelpers.pickSaveFile("保存加密伪装 PNG", defaultOut) ?: return@Button
                                val pwd = mencPassword
                                scope.launch {
                                    busyMsg = "正在加密伪装..."
                                    busyProgress = 0.2f
                                    val err = withContext(Dispatchers.IO) {
                                        runCatching {
                                            FileCamouflageEngine.createEncryptedPngDisguise(src, pwd, target) { p, m ->
                                                busyProgress = p; busyMsg = m
                                            }
                                        }.exceptionOrNull()
                                    }
                                    busyMsg = null
                                    if (err == null) onShowMessage("AES 加密伪装 PNG 已生成：${target.name}")
                                    else onShowMessage("加密失败：${err.message}")
                                }
                            },
                            enabled = mencSourceFile != null && mencPassword.isNotEmpty() && busyMsg == null
                        ) { Text("生成加密伪装 PNG") }
                    }
                }
            }

            2 -> {
                Card(shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("选择或拖入疑似伪装文件，自动探测隐藏载荷并还原", fontWeight = FontWeight.SemiBold)
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            OutlinedButton(onClick = {
                                DesktopHelpers.pickSingleFile("选择需要还原的伪装文件")?.let { f ->
                                    restoreFile = f
                                    scope.launch {
                                        probeResult = withContext(Dispatchers.IO) { FileCamouflageEngine.probeFile(f) }
                                    }
                                }
                            }) { Text("选择待还原文件") }
                            Text(restoreFile?.absolutePath ?: "未选择", style = MaterialTheme.typography.bodySmall)
                        }

                        probeResult?.let { probe ->
                            val (label, tint) = when (probe) {
                                is CamouflageProbe.EncryptedVideoPng -> "已识别：AngiTQ 加密伪装 PNG (_ANGITQ_MENC_)" to MaterialTheme.colorScheme.primary
                                is CamouflageProbe.EmbeddedArchive -> "已识别：尾部隐藏 ${probe.format.uppercase()} 压缩包（起始偏移 ${probe.offset} 字节）" to MaterialTheme.colorScheme.secondary
                                is CamouflageProbe.Clean -> "未检测到隐藏压缩包或加密载荷" to MaterialTheme.colorScheme.error
                            }
                            Text(label, color = tint, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium)
                        }

                        OutlinedTextField(
                            value = restorePassword,
                            onValueChange = { restorePassword = it },
                            label = { Text("解密 / 解压密码（无密码可留空）") },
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
                                DesktopHelpers.pickDirectory("选择还原输出目录", restoreOutDir)?.let { restoreOutDir = it }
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
