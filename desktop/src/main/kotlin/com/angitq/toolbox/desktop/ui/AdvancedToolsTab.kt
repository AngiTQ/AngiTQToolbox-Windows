package com.angitq.toolbox.desktop.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.angitq.toolbox.desktop.theme.*
import java.io.File

private data class ToolCardSpec(
    val id: String,
    val title: String,
    val subtitle: String,
    val badge: String,
    val icon: ImageVector,
    val accent: Color
)

@Composable
fun AdvancedToolsTab(
    activeToolId: String?,
    onSelectTool: (String?) -> Unit,
    incomingFiles: List<File>,
    onConsumeIncoming: () -> Unit,
    onShowMessage: (String) -> Unit
) {
    val tools = remember {
        listOf(
            ToolCardSpec(
                id = "batch_compress",
                title = "批量压缩",
                subtitle = "与 Android 端一致：支持多选文件/文件夹合并打包或分别打包，ZIP/7Z 加密与日期命名",
                badge = "合并 / 分别打包",
                icon = Icons.Default.FolderZip,
                accent = Color(0xFF2563EB)
            ),
            ToolCardSpec(
                id = "ezconvert",
                title = "音视频格式转换",
                subtitle = "内置 FFmpeg：视频转码压缩、无损裁剪、音频提取、视频转 GIF",
                badge = "内置 FFmpeg",
                icon = Icons.Default.MovieFilter,
                accent = Color(0xFF4F46E5)
            ),
            ToolCardSpec(
                id = "bili_merge",
                title = "B 站缓存音视频合并",
                subtitle = "自动扫描手机与 PC 端 B 站 m4s/blv 缓存，无损直出 MP4",
                badge = "m4s 无损合并",
                icon = Icons.Default.VideoLibrary,
                accent = Color(0xFFEC4899)
            ),
            ToolCardSpec(
                id = "camouflage",
                title = "文件伪装 / 图种加密",
                subtitle = "支持图种/视频种隐写制作与深度识别还原",
                badge = "100% 互通",
                icon = Icons.Default.EnhancedEncryption,
                accent = Color(0xFF8B5CF6)
            ),
            ToolCardSpec(
                id = "confusion",
                title = "图片像素混淆 & 还原",
                subtitle = "小番茄(Gilbert)、方块乱序、行像素、像素置乱 4 种算法无损互通",
                badge = "4 种算法",
                icon = Icons.Default.GridOn,
                accent = Color(0xFF06B6D4)
            ),
            ToolCardSpec(
                id = "exif",
                title = "EXIF 编辑 & 隐私去 GPS",
                subtitle = "无损修改 JPEG 拍摄信息、批量清除 GPS 定位、克隆 EXIF 与修日期",
                badge = "无损读写",
                icon = Icons.Default.CameraAlt,
                accent = Color(0xFF10B981)
            ),
            ToolCardSpec(
                id = "batch_rename",
                title = "批量重命名引擎",
                subtitle = "模板占位符、正则替换、序号递增、大小写转换，两阶段防冲突 + 撤销",
                badge = "实时预览",
                icon = Icons.Default.DriveFileRenameOutline,
                accent = Color(0xFFF59E0B)
            ),
            ToolCardSpec(
                id = "magic_fix",
                title = "魔数格式检测 & 乱码修复",
                subtitle = "二进制文件头深度识别 40+ 格式，一键修复错误后缀与网盘乱码分卷",
                badge = "二进制深度",
                icon = Icons.Default.AutoFixHigh,
                accent = Color(0xFFEF4444)
            )
        )
    }

    if (activeToolId == null) {
        Column(modifier = Modifier.fillMaxSize().padding(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 14.dp)) {
                Column(Modifier.weight(1f)) {
                    Text("高级工具箱", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    Text(
                        "完整同步 Android 端全部核心工具，支持直接拖入文件或从文件管理器右键发送",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            val gridState = rememberLazyGridState()
            val gridScope = rememberCoroutineScope()
            val gridFocus = remember { FocusRequester() }
            LaunchedEffect(Unit) { runCatching { gridFocus.requestFocus() } }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .keyboardGridScroll(gridState, gridScope, tools.size, gridFocus)
            ) {
            LazyVerticalGrid(
                state = gridState,
                columns = GridCells.Adaptive(minSize = 300.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                modifier = Modifier.fillMaxSize().padding(end = 14.dp)
            ) {
                items(tools, key = { it.id }) { spec ->
                    LiquidGlassCard(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(148.dp)
                            .clickable { onSelectTool(spec.id) },
                        accentTint = spec.accent
                    ) {
                        Column(
                            modifier = Modifier.fillMaxSize().padding(16.dp),
                            verticalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = spec.accent.copy(alpha = 0.16f),
                                    modifier = Modifier.size(42.dp)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(spec.icon, spec.title, tint = spec.accent, modifier = Modifier.size(24.dp))
                                    }
                                }
                                Spacer(Modifier.width(12.dp))
                                Text(spec.title, fontWeight = FontWeight.Bold, fontSize = 15.sp, modifier = Modifier.weight(1f))
                                Surface(
                                    shape = RoundedCornerShape(999.dp),
                                    color = spec.accent.copy(alpha = 0.14f)
                                ) {
                                    Text(
                                        spec.badge,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = spec.accent,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                    )
                                }
                            }
                            Text(
                                spec.subtitle,
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                lineHeight = 17.sp
                            )
                        }
                    }
                }
            }
                LiquidVerticalScrollbar(gridState)
            }
        }
    } else {
        val currentSpec = tools.firstOrNull { it.id == activeToolId }
        Column(modifier = Modifier.fillMaxSize()) {
            // Sub-page top bar with quick switcher
            Surface(
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.72f),
                tonalElevation = 1.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(onClick = { onSelectTool(null) }) {
                        Icon(Icons.Default.ArrowBack, "返回工具箱", modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("全部工具", fontWeight = FontWeight.SemiBold)
                    }
                    Spacer(Modifier.width(6.dp))
                    currentSpec?.let { spec ->
                        Icon(spec.icon, null, tint = spec.accent, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(spec.title, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    }
                    Spacer(Modifier.weight(1f))
                    // Quick jump pills for rapid switching on desktop
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        tools.forEach { t ->
                            FilterChip(
                                selected = t.id == activeToolId,
                                onClick = { onSelectTool(t.id) },
                                label = { Text(t.title.take(4), fontSize = 11.sp) }
                            )
                        }
                    }
                }
            }

            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                when (activeToolId) {
                    "batch_compress" -> BatchCompressTab(incomingFiles, onConsumeIncoming, onShowMessage)
                    "ezconvert" -> EzConvertTab(incomingFiles, onConsumeIncoming, onShowMessage)
                    "bili_merge" -> BiliMergeTab(incomingFiles, onConsumeIncoming, onShowMessage)
                    "camouflage" -> CamouflageTab(incomingFiles, onConsumeIncoming, onShowMessage)
                    "confusion" -> ImageConfusionTab(incomingFiles, onConsumeIncoming, onShowMessage)
                    "exif" -> ExifToolsTab(incomingFiles, onConsumeIncoming, onShowMessage)
                    "batch_rename" -> BatchRenameTab(incomingFiles, onConsumeIncoming, onShowMessage)
                    "magic_fix" -> MagicFixTab(incomingFiles, onConsumeIncoming, onShowMessage)
                    else -> onSelectTool(null)
                }
            }
        }
    }
}
