package com.angitq.toolbox.desktop.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.angitq.toolbox.desktop.theme.LiquidGlassCard
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.atomic.AtomicLong

data class BackgroundTaskItem(
    val id: Long,
    val title: String,
    val detail: String = "准备中...",
    val progress: Float = -1f, // <0f = indeterminate, 0f..1f = determinate
    val startTimeMs: Long = System.currentTimeMillis(),
    val lastUpdateMs: Long = System.currentTimeMillis()
)

enum class ToastKind { SUCCESS, ERROR, WARNING, INFO }

data class DesktopToastItem(
    val id: Long,
    val kind: ToastKind,
    val title: String,
    val message: String,
    val actionLabel: String? = null,
    val onAction: (() -> Unit)? = null
)

/**
 * Application-lifetime background task manager.
 * Survives window resizing, layout breakpoints, tab switching, and minimizing to background.
 */
object DesktopTaskManager {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val idGen = AtomicLong(1L)

    private val _tasks = MutableStateFlow<List<BackgroundTaskItem>>(emptyList())
    val tasks: StateFlow<List<BackgroundTaskItem>> = _tasks.asStateFlow()

    private val _fileRefreshNonce = MutableStateFlow(0)
    val fileRefreshNonce: StateFlow<Int> = _fileRefreshNonce.asStateFlow()

    fun notifyFilesChanged() {
        _fileRefreshNonce.update { it + 1 }
    }

    fun <T> launchTask(
        title: String,
        initialDetail: String = "正在初始化...",
        refreshFilesOnSuccess: Boolean = true,
        successTitle: String = "操作成功",
        errorTitle: String = "操作失败",
        successMessage: ((T) -> String)? = null,
        successActionLabel: String? = null,
        successAction: ((T) -> Unit)? = null,
        onCompleted: ((Result<T>) -> Unit)? = null,
        block: suspend (updateProgress: (Float, String) -> Unit) -> T
    ): Long {
        val taskId = idGen.getAndIncrement()
        val now = System.currentTimeMillis()
        _tasks.update { list ->
            list + BackgroundTaskItem(
                id = taskId,
                title = title,
                detail = initialDetail,
                progress = -1f,
                startTimeMs = now,
                lastUpdateMs = now
            )
        }

        scope.launch {
            val result = runCatching {
                block { p, msg ->
                    val clamped = if (p < 0f) -1f else p.coerceIn(0f, 1f)
                    val ts = System.currentTimeMillis()
                    _tasks.update { list ->
                        list.map { item ->
                            if (item.id == taskId) {
                                val smoothProgress = when {
                                    clamped < 0f -> item.progress
                                    item.progress >= 0f && clamped < item.progress -> item.progress
                                    else -> clamped
                                }
                                item.copy(
                                    progress = smoothProgress,
                                    detail = msg.ifBlank { item.detail },
                                    lastUpdateMs = ts
                                )
                            } else item
                        }
                    }
                }
            }

            _tasks.update { list -> list.filterNot { it.id == taskId } }

            result.onSuccess { value ->
                if (refreshFilesOnSuccess) notifyFilesChanged()
                val msg = successMessage?.invoke(value) ?: "$title 已完成"
                DesktopToastManager.show(
                    kind = ToastKind.SUCCESS,
                    title = successTitle,
                    message = msg,
                    actionLabel = successActionLabel,
                    onAction = successAction?.let { fn -> { fn(value) } }
                )
            }.onFailure { err ->
                val reason = err.message?.takeIf { it.isNotBlank() } ?: err.javaClass.simpleName
                DesktopToastManager.show(
                    kind = ToastKind.ERROR,
                    title = "$errorTitle：$title",
                    message = reason
                )
            }

            onCompleted?.let { cb ->
                withContext(Dispatchers.Main.immediate) {
                    runCatching { cb(result) }
                }
            }
        }
        return taskId
    }

    fun formatDurationCompact(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val h = totalSec / 3600L
        val m = (totalSec % 3600L) / 60L
        val s = totalSec % 60L
        return when {
            h > 0 -> String.format("%d时%02d分%02d秒", h, m, s)
            m > 0 -> String.format("%d分%02d秒", m, s)
            else -> "${s}秒"
        }
    }

    fun estimateEtaText(progress: Float, elapsedMs: Long): String {
        if (progress < 0f) return "处理中..."
        if (progress >= 0.995f) return "即将完成"
        if (progress < 0.01f || elapsedMs < 500L) return "正在计算剩余时间..."
        val remainingMs = (elapsedMs.toDouble() * (1.0 - progress) / progress).toLong().coerceAtLeast(0L)
        if (remainingMs > 24L * 3600L * 1000L) return "预计剩余 > 24小时"
        return "预计剩余 ${formatDurationCompact(remainingMs)}"
    }
}

/**
 * Top-right color-coded floating toast notification manager for unmistakable success/error feedback.
 */
object DesktopToastManager {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val idGen = AtomicLong(1L)

    private val _toasts = MutableStateFlow<List<DesktopToastItem>>(emptyList())
    val toasts: StateFlow<List<DesktopToastItem>> = _toasts.asStateFlow()

    fun show(
        kind: ToastKind,
        title: String,
        message: String,
        actionLabel: String? = null,
        onAction: (() -> Unit)? = null
    ) {
        val id = idGen.getAndIncrement()
        val item = DesktopToastItem(id, kind, title, message, actionLabel, onAction)
        _toasts.update { current -> (current + item).takeLast(4) }
        val durationMs = when (kind) {
            ToastKind.ERROR -> 7500L
            ToastKind.SUCCESS -> 5000L
            ToastKind.WARNING -> 4500L
            ToastKind.INFO -> 3500L
        }
        scope.launch {
            delay(durationMs)
            dismiss(id)
        }
    }

    fun showAuto(message: String) {
        val text = message.trim()
        if (text.isEmpty()) return
        val lower = text.lowercase()
        val isError = listOf("失败", "错误", "异常", "无法", "未检测到", "不存在", "无效", "error", "failed").any { lower.contains(it) }
        val isWarn = !isError && listOf("警告", "冲突", "请先", "未找到", "为空", "取消").any { lower.contains(it) }
        val isSuccess = !isError && !isWarn && listOf(
            "完成", "成功", "已保存", "已解压", "已压缩", "已删除", "已移至", "已复制", "已移动",
            "已重命名", "已修复", "已清除", "已撤销", "已创建", "已恢复", "已解析", "已纠错", "已启动", "已解包"
        ).any { lower.contains(it) }

        val (kind, title) = when {
            isError -> ToastKind.ERROR to "操作失败"
            isWarn -> ToastKind.WARNING to "提示"
            isSuccess -> ToastKind.SUCCESS to "操作成功"
            else -> ToastKind.INFO to "通知"
        }
        show(kind = kind, title = title, message = text)
    }

    fun dismiss(id: Long) {
        _toasts.update { list -> list.filterNot { it.id == id } }
    }
}

@Composable
fun GlobalTaskProgressOverlay(modifier: Modifier = Modifier) {
    val tasks by DesktopTaskManager.tasks.collectAsState()
    var collapsed by remember { mutableStateOf(false) }

    // 500ms ticker so elapsed time and ETA stay live continuously even while native C++ works
    var nowMs by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(tasks.isNotEmpty()) {
        while (tasks.isNotEmpty()) {
            nowMs = System.currentTimeMillis()
            delay(500L)
        }
    }

    AnimatedVisibility(
        visible = tasks.isNotEmpty(),
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = modifier
    ) {
        LiquidGlassCard(
            modifier = Modifier.width(380.dp),
            cornerRadius = 18.dp,
            accentTint = MaterialTheme.colorScheme.primary
        ) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.2.dp
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        "后台任务进行中 (${tasks.size})",
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        onClick = { collapsed = !collapsed },
                        modifier = Modifier.size(28.dp)
                    ) {
                        Icon(
                            if (collapsed) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = if (collapsed) "展开任务进度" else "折叠任务进度",
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                val shown = if (collapsed) tasks.take(1) else tasks
                shown.forEach { task ->
                    val elapsed = (nowMs - task.startTimeMs).coerceAtLeast(0L)
                    val pctText = if (task.progress >= 0f) "${(task.progress * 100f).toInt().coerceIn(0, 100)}%" else "处理中"
                    val etaText = DesktopTaskManager.estimateEtaText(task.progress, elapsed)

                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.48f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    task.title,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    pctText,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }

                            if (task.progress >= 0f) {
                                LinearProgressIndicator(
                                    progress = { task.progress.coerceIn(0f, 1f) },
                                    modifier = Modifier.fillMaxWidth().height(6.dp)
                                )
                            } else {
                                LinearProgressIndicator(
                                    modifier = Modifier.fillMaxWidth().height(6.dp)
                                )
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    "已用时 ${DesktopTaskManager.formatDurationCompact(elapsed)}",
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    etaText,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }

                            if (!collapsed && task.detail.isNotBlank()) {
                                Text(
                                    task.detail,
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun GlobalToastHostOverlay(modifier: Modifier = Modifier) {
    val toasts by DesktopToastManager.toasts.collectAsState()
    if (toasts.isEmpty()) return

    Column(
        modifier = modifier.width(380.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        toasts.forEach { toast ->
            val (accent, icon) = when (toast.kind) {
                ToastKind.SUCCESS -> Color(0xFF10B981) to Icons.Default.CheckCircle
                ToastKind.ERROR -> Color(0xFFEF4444) to Icons.Default.Error
                ToastKind.WARNING -> Color(0xFFF59E0B) to Icons.Default.Warning
                ToastKind.INFO -> MaterialTheme.colorScheme.primary to Icons.Default.Info
            }
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f),
                shadowElevation = 8.dp,
                border = BorderStroke(1.2.dp, accent.copy(alpha = 0.55f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    Icon(icon, toast.title, tint = accent, modifier = Modifier.size(20.dp).padding(top = 1.dp))
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(toast.title, fontWeight = FontWeight.Bold, fontSize = 13.sp, color = accent)
                        Text(
                            toast.message,
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (toast.actionLabel != null && toast.onAction != null) {
                            TextButton(
                                onClick = {
                                    toast.onAction.invoke()
                                    DesktopToastManager.dismiss(toast.id)
                                },
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                modifier = Modifier.height(28.dp)
                            ) {
                                Text(toast.actionLabel, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                    IconButton(
                        onClick = { DesktopToastManager.dismiss(toast.id) },
                        modifier = Modifier.size(24.dp)
                    ) {
                        Icon(Icons.Default.Close, "关闭提示", modifier = Modifier.size(15.dp))
                    }
                }
            }
        }
    }
}
