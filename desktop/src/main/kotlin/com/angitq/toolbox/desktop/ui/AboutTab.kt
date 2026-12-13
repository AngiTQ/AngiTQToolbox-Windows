package com.angitq.toolbox.desktop.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.angitq.toolbox.core.archive.NativeArchiveBridge
import com.angitq.toolbox.core.tools.BiliMergeEngine

@Composable
fun AboutTab(
    darkTheme: Boolean,
    onToggleTheme: (Boolean) -> Unit
) {
    val ffmpegPath = remember { BiliMergeEngine.detectFfmpegPath() }

    Column(
        modifier = Modifier.fillMaxSize().padding(20.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text("引擎状态与偏好设置", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)

        Card(shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(18.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column {
                    Text("深色外观模式", fontWeight = FontWeight.SemiBold)
                    Text("切换浅色 / 深色 Windows 桌面主题", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(checked = darkTheme, onCheckedChange = onToggleTheme)
            }
        }

        Card(shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("核心底层引擎状态", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                EngineRow(
                    title = "原生 JNI 动态库 (unrar-jni.dll)",
                    status = if (NativeArchiveBridge.isNativeLoaded) "已加载：${NativeArchiveBridge.loadedLibraryPath}"
                    else "未加载（纯 JVM 模式，仅支持 ZIP/伪装/混淆/B站合并）",
                    ok = NativeArchiveBridge.isNativeLoaded
                )
                EngineRow("7-Zip LZMA SDK", NativeArchiveBridge.get7zVersion(), NativeArchiveBridge.isNativeLoaded)
                EngineRow("bit7z C++17 封装", NativeArchiveBridge.getBit7zVersion(), NativeArchiveBridge.isNativeLoaded)
                EngineRow("UnRAR 原生内核", NativeArchiveBridge.getUnrarVersion(), NativeArchiveBridge.isNativeLoaded)
                EngineRow("Zip4j (纯 JVM ZIP/PKWare分卷)", "2.12.0 (内置就绪)", true)
                EngineRow("FFmpeg (B站缓存无损合并)", ffmpegPath ?: "未在 PATH 检测到（可在合并页手动指定）", ffmpegPath != null)
            }
        }

        Card(shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("AngiTQ工具箱 Windows 轻量桌面版 v1.0.0", fontWeight = FontWeight.Bold)
                Text(
                    "• 完整集成 Android 版 6 大二进制真伪分卷识别与重构引擎（含 PKWare ZIP 改后缀免改名合并修复）。\n" +
                        "• 完整集成 6 种图片像素混淆算法与 _ANGITQ_MENC_ 加密伪装 PNG，与手机端 100% 无损互通。\n" +
                        "• 原生支持 Windows PC 端与 Android 端 B 站缓存自动扫描与无损 MP4 封装。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun EngineRow(title: String, status: String, ok: Boolean) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Icon(
            imageVector = if (ok) Icons.Default.CheckCircle else Icons.Default.Info,
            contentDescription = null,
            tint = if (ok) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp)
        )
        Text(title, fontWeight = FontWeight.Medium, modifier = Modifier.width(240.dp), style = MaterialTheme.typography.bodyMedium)
        Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
