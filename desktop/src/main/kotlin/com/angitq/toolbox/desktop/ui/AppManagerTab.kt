package com.angitq.toolbox.desktop.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import java.util.concurrent.ConcurrentHashMap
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

private enum class AppSortMode(val label: String) {
    NAME("名称"),
    SIZE("占用空间"),
    DATE("安装日期")
}

private data class PendingApkUnpackRequest(
    val sourceFile: File,
    val targetDir: File,
    val conflicts: ConflictCheckResult
)

private object WindowsAppIconCache {
    private val cache = ConcurrentHashMap<String, ImageBitmap>()
    private val misses = ConcurrentHashMap.newKeySet<String>()

    fun get(key: String): ImageBitmap? = cache[key]
    fun isMiss(key: String): Boolean = key in misses

    fun clear() {
        cache.clear()
        misses.clear()
    }

    fun load(key: String, app: InstalledWindowsApp): ImageBitmap? {
        cache[key]?.let { return it }
        if (key in misses) return null
        val bmp = runCatching {
            WindowsAppManagerEngine.loadAppIconBufferedImage(app, 64)?.toComposeImageBitmap()
        }.getOrNull()
        if (bmp != null) {
            cache[key] = bmp
        } else {
            misses.add(key)
        }
        return bmp
    }
}

@Composable
fun AppManagerTab(
    incomingApkFile: File?,
    onConsumeIncomingApk: () -> Unit,
    droppedFiles: List<File>,
    onConsumeDropped: () -> Unit,
    onShowMessage: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    var subTab by remember { mutableStateOf(0) } // 0 = Windows 已安装软件管理, 1 = APK / APKS / XAPK 解析

    // Sub-tab 0: Windows Apps
    var installedApps by remember { mutableStateOf<List<InstalledWindowsApp>>(emptyList()) }
    var appsLoaded by remember { mutableStateOf(false) }
    var isLoadingApps by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var scopeFilter by remember { mutableStateOf("全部") }
    var sortMode by remember { mutableStateOf(AppSortMode.NAME) }

    // Sub-tab 1: APK Analyzer
    var apkResult by remember { mutableStateOf<ApkAnalysisResult?>(null) }
    var apkIcon by remember { mutableStateOf<ImageBitmap?>(null) }
    var isAnalyzingApk by remember { mutableStateOf(false) }
    var apkError by remember { mutableStateOf<String?>(null) }
    var pendingUnpackConflict by remember { mutableStateOf<PendingApkUnpackRequest?>(null) }

    fun executeApkUnpack(sourceFile: File, targetDir: File, strategy: ConflictStrategy) {
        DesktopTaskManager.launchTask(
            title = "解包 ${sourceFile.name}",
            initialDetail = "准备解包安装包...",
            refreshFilesOnSuccess = true,
            successTitle = "安装包解包完成",
            successMessage = { it },
            successActionLabel = "打开输出目录",
            successAction = { DesktopHelpers.revealInExplorer(targetDir) }
        ) { report ->
            val stats = ArchiveEngine.extractArchiveWithStrategy(
                archiveFile = sourceFile,
                destDir = targetDir,
                conflictStrategy = strategy,
                onProgress = { p, name ->
                    report(p.coerceIn(0f, 1f), name.ifBlank { "正在解包..." })
                }
            )
            buildString {
                append("已解包到：${targetDir.absolutePath}")
                val extras = buildList {
                    if (stats.renamedCount > 0) add("重命名 ${stats.renamedCount} 项")
                    if (stats.skippedCount > 0) add("跳过 ${stats.skippedCount} 项")
                }
                if (extras.isNotEmpty()) append("（${extras.joinToString("，")}）")
            }
        }
    }

    fun loadWindowsApps(notifyUser: Boolean = false) {
        scope.launch {
            isLoadingApps = true
            if (notifyUser) {
                WindowsAppIconCache.clear()
            }
            val result = withContext(Dispatchers.IO) {
                runCatching { WindowsAppManagerEngine.listInstalledApps() }
            }
            result.onSuccess { list ->
                installedApps = list
                appsLoaded = true
                if (notifyUser) {
                    DesktopToastManager.show(
                        kind = if (list.isNotEmpty()) ToastKind.SUCCESS else ToastKind.WARNING,
                        title = "软件列表已刷新",
                        message = if (list.isNotEmpty()) "已读取 ${list.size} 个已安装的 Windows 软件"
                        else "未扫描到已安装软件，请检查系统注册表访问权限"
                    )
                }
            }.onFailure { err ->
                appsLoaded = true
                DesktopToastManager.show(
                    kind = ToastKind.ERROR,
                    title = "读取 Windows 软件失败",
                    message = err.message ?: "无法读取系统卸载注册表"
                )
            }
            isLoadingApps = false
        }
    }

    fun analyzeApk(file: File) {
        subTab = 1
        scope.launch {
            isAnalyzingApk = true
            apkError = null
            val res = withContext(Dispatchers.IO) { runCatching { ApkAnalyzerEngine.analyze(file) } }
            if (res.isSuccess) {
                val data = res.getOrThrow()
                apkResult = data
                apkIcon = data.iconBytes?.let { DesktopHelpers.loadImageBitmapFromBytes(it) }
                onShowMessage("已解析安装包：${data.appLabel.ifBlank { data.packageName.ifBlank { file.name } }}")
            } else {
                apkResult = null
                apkIcon = null
                apkError = res.exceptionOrNull()?.message ?: "解析失败"
            }
            isAnalyzingApk = false
        }
    }

    LaunchedEffect(Unit) {
        if (!appsLoaded) loadWindowsApps()
    }

    LaunchedEffect(incomingApkFile) {
        if (incomingApkFile != null) {
            analyzeApk(incomingApkFile)
            onConsumeIncomingApk()
        }
    }

    LaunchedEffect(droppedFiles) {
        if (droppedFiles.isNotEmpty()) {
            val apk = droppedFiles.firstOrNull { DesktopHelpers.isApkFile(it) }
            if (apk != null) {
                analyzeApk(apk)
            } else {
                onShowMessage("请拖入 .apk / .apks / .xapk / .apkm 安卓安装包进行解析")
            }
            onConsumeDropped()
        }
    }

    val filteredApps = remember(installedApps, searchQuery, scopeFilter, sortMode) {
        val q = searchQuery.trim().lowercase()
        val list = installedApps.filter { app ->
            val scopeOk = when (scopeFilter) {
                "系统(64位)" -> app.scope.contains("64")
                "系统(32位)" -> app.scope.contains("32")
                "当前用户" -> app.scope.contains("用户")
                else -> true
            }
            val queryOk = q.isEmpty() ||
                app.displayName.lowercase().contains(q) ||
                app.publisher.lowercase().contains(q) ||
                app.version.lowercase().contains(q)
            scopeOk && queryOk
        }
        when (sortMode) {
            AppSortMode.NAME -> list.sortedBy { it.displayName.lowercase() }
            AppSortMode.SIZE -> list.sortedByDescending { it.estimatedSizeKb }
            AppSortMode.DATE -> list.sortedByDescending { it.installDate }
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Header & Sub-tab Switcher
        LiquidGlassCard(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(Icons.Default.Apps, null, tint = MaterialTheme.colorScheme.primary)
                Column(Modifier.weight(1f)) {
                    Text("应用管理中心", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    Text(
                        "Windows 已安装软件管理 + Android APK / APKS / XAPK 静态深度解析",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                FilterChip(
                    selected = subTab == 0,
                    onClick = { subTab = 0 },
                    leadingIcon = { Icon(Icons.Default.DesktopWindows, null, modifier = Modifier.size(16.dp)) },
                    label = { Text("Windows 软件 (${installedApps.size})", fontSize = 12.sp) }
                )
                FilterChip(
                    selected = subTab == 1,
                    onClick = { subTab = 1 },
                    leadingIcon = { Icon(Icons.Default.Android, null, modifier = Modifier.size(16.dp)) },
                    label = { Text("APK / XAPK 解析", fontSize = 12.sp) }
                )
            }
        }

        if (subTab == 0) {
            // Windows Installed Software Manager
            LiquidGlassCard(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        placeholder = { Text("搜索软件名称、发布者或版本号...") },
                        leadingIcon = { Icon(Icons.Default.Search, null, modifier = Modifier.size(18.dp)) },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    listOf("全部", "系统(64位)", "系统(32位)", "当前用户").forEach { s ->
                        FilterChip(
                            selected = scopeFilter == s,
                            onClick = { scopeFilter = s },
                            label = { Text(s, fontSize = 11.sp) }
                        )
                    }
                    AppSortMode.entries.forEach { m ->
                        AssistChip(
                            onClick = { sortMode = m },
                            label = {
                                Text(
                                    (if (sortMode == m) "✓ " else "") + m.label,
                                    fontSize = 11.sp
                                )
                            }
                        )
                    }
                    IconButton(onClick = { loadWindowsApps(notifyUser = true) }, enabled = !isLoadingApps) {
                        Icon(Icons.Default.Refresh, "重新扫描注册表")
                    }
                }
            }

            LiquidGlassCard(modifier = Modifier.weight(1f).fillMaxWidth()) {
                if (isLoadingApps) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            CircularProgressIndicator()
                            Text("正在扫描 Windows 注册表已安装程序...", fontSize = 13.sp)
                        }
                    }
                } else if (filteredApps.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            if (WindowsAppManagerEngine.isWindows) "未找到匹配的已安装程序"
                            else "Windows 软件注册表扫描仅在 Windows 系统上可用（可切换至右侧 APK 解析器）",
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    val appsListState = rememberLazyListState()
                    val appsListFocus = remember { FocusRequester() }
                    LaunchedEffect(appsLoaded) {
                        if (appsLoaded && filteredApps.isNotEmpty()) {
                            runCatching { appsListFocus.requestFocus() }
                        }
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .keyboardListScroll(appsListState, scope, filteredApps.size, appsListFocus)
                    ) {
                    LazyColumn(
                        state = appsListState,
                        modifier = Modifier.fillMaxSize().padding(start = 10.dp, top = 10.dp, bottom = 10.dp, end = 18.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(filteredApps, key = { "${it.scope}|${it.displayName}|${it.version}" }) { app ->
                            val appKey = "${app.scope}|${app.displayName}|${app.version}|${app.displayIcon}|${app.registryKeyName}"
                            val installDir = remember(app) { WindowsAppManagerEngine.resolveInstallDirectory(app) }
                            val appIconBmp by produceState<ImageBitmap?>(
                                initialValue = WindowsAppIconCache.get(appKey),
                                key1 = appKey
                            ) {
                                if (value == null && !WindowsAppIconCache.isMiss(appKey)) {
                                    value = withContext(Dispatchers.IO) {
                                        WindowsAppIconCache.load(appKey, app)
                                    }
                                }
                            }
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.36f)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = if (appIconBmp != null) Color.Transparent else MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f),
                                        modifier = Modifier.size(40.dp)
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            val ico = appIconBmp
                                            if (ico != null) {
                                                Image(
                                                    bitmap = ico,
                                                    contentDescription = app.displayName,
                                                    contentScale = ContentScale.Fit,
                                                    filterQuality = FilterQuality.High,
                                                    modifier = Modifier.size(36.dp)
                                                )
                                            } else {
                                                Icon(Icons.Default.Apps, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                                            }
                                        }
                                    }
                                    Spacer(Modifier.width(12.dp))
                                    Column(Modifier.weight(1f)) {
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            Text(app.displayName, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            if (app.version.isNotBlank()) {
                                                Surface(shape = RoundedCornerShape(6.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
                                                    Text(app.version, fontSize = 10.sp, modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp))
                                                }
                                            }
                                        }
                                        val sizeStr = if (app.estimatedSizeKb > 0) ArchiveEngine.formatFileSize(app.estimatedSizeKb * 1024L) else "未知大小"
                                        val dateStr = if (app.installDate.length == 8) "${app.installDate.substring(0, 4)}-${app.installDate.substring(4, 6)}-${app.installDate.substring(6, 8)}" else app.installDate.ifBlank { "-" }
                                        Text(
                                            "${app.publisher.ifBlank { "未知发布者" }} · $sizeStr · 安装于 $dateStr · ${app.scope}",
                                            fontSize = 11.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    if (installDir != null) {
                                        TextButton(onClick = {
                                            WindowsAppManagerEngine.openInstallDirectory(app)
                                        }) { Text("打开目录", fontSize = 12.sp) }
                                    }
                                    if (app.uninstallString.isNotBlank()) {
                                        IconButton(onClick = {
                                            DesktopHelpers.copyToClipboard(app.uninstallString)
                                            onShowMessage("已复制卸载命令到剪贴板")
                                        }) {
                                            Icon(Icons.Default.ContentCopy, "复制卸载命令", modifier = Modifier.size(16.dp))
                                        }
                                        OutlinedButton(onClick = {
                                            val ok = WindowsAppManagerEngine.launchUninstaller(app)
                                            onShowMessage(if (ok) "已启动 ${app.displayName} 卸载程序" else "无法自动启动卸载程序，可尝试复制卸载命令")
                                        }) {
                                            Text("卸载", fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                                        }
                                    }
                                }
                            }
                        }
                    }
                        LiquidVerticalScrollbar(appsListState)
                    }
                }
            }
        } else {
            // APK / APKS / XAPK Static Analyzer
            LiquidGlassCard(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Default.Android, null, tint = Color(0xFF10B981))
                    Text(
                        apkResult?.sourceFile?.absolutePath ?: "选择或直接拖入 .apk / .apks / .xapk / .apkm 文件进行静态深度解析",
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Button(onClick = {
                        LiquidGlassFilePicker.pickSingleFile(
                            title = "选择 Android 安装包",
                            filterDesc = "Android 安装包 (*.apk, *.apks, *.xapk, *.apkm)",
                            extensions = listOf("apk", "apks", "xapk", "apkm")
                        ) { picked ->
                            if (picked != null) analyzeApk(picked)
                        }
                    }) {
                        Icon(Icons.Default.UploadFile, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("选择安装包")
                    }
                    apkResult?.let { res ->
                        OutlinedButton(onClick = {
                            LiquidGlassFilePicker.pickDirectory("选择解包输出目录", res.sourceFile.parentFile) { outDir ->
                                if (outDir != null) {
                                    val targetDir = File(outDir, "${res.sourceFile.nameWithoutExtension}_unpacked")
                                    scope.launch {
                                        val conflicts = withContext(Dispatchers.IO) {
                                            ArchiveEngine.detectExtractConflicts(res.sourceFile, targetDir)
                                        }
                                        if (conflicts.hasConflicts) {
                                            pendingUnpackConflict = PendingApkUnpackRequest(res.sourceFile, targetDir, conflicts)
                                        } else {
                                            executeApkUnpack(res.sourceFile, targetDir, ConflictStrategy.OVERWRITE)
                                        }
                                    }
                                }
                            }
                        }) {
                            Icon(Icons.Default.Unarchive, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("一键解包")
                        }
                    }
                }
            }

            LiquidGlassCard(modifier = Modifier.weight(1f).fillMaxWidth()) {
                if (isAnalyzingApk) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            CircularProgressIndicator()
                            Text("正在解析二进制 AndroidManifest.xml、证书与 ABI 架构...", fontSize = 13.sp)
                        }
                    }
                } else if (apkError != null) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("解析失败：$apkError", color = MaterialTheme.colorScheme.error)
                    }
                } else if (apkResult == null) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(Icons.Default.Android, null, modifier = Modifier.size(52.dp), tint = Color(0xFF10B981))
                            Text("纯本地静态解析 APK / APKS / XAPK / APKM", fontWeight = FontWeight.Bold)
                            Text("支持二进制 Manifest 解码、应用图标提取、ABI/DEX 统计、X.509 签名指纹校验与权限中文标注", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                } else {
                    val res = apkResult!!
                    val apkScrollState = rememberScrollState()
                    val apkFocus = remember { FocusRequester() }
                    LaunchedEffect(res.sourceFile.absolutePath) {
                        runCatching { apkFocus.requestFocus() }
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .keyboardColumnScroll(apkScrollState, scope, apkFocus)
                    ) {
                    Column(
                        modifier = Modifier.fillMaxSize().verticalScroll(apkScrollState).padding(start = 16.dp, top = 16.dp, bottom = 16.dp, end = 22.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        // Top App Overview
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                            Box(
                                modifier = Modifier
                                    .size(64.dp)
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(MaterialTheme.colorScheme.surfaceVariant),
                                contentAlignment = Alignment.Center
                            ) {
                                val ico = apkIcon
                                if (ico != null) {
                                    Image(ico, res.appLabel, contentScale = ContentScale.Fit, filterQuality = FilterQuality.High, modifier = Modifier.fillMaxSize().padding(4.dp))
                                } else {
                                    Icon(Icons.Default.Android, null, tint = Color(0xFF10B981), modifier = Modifier.size(36.dp))
                                }
                            }
                            Column(Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(res.appLabel.ifBlank { res.sourceFile.nameWithoutExtension }, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                                    Surface(shape = RoundedCornerShape(999.dp), color = MaterialTheme.colorScheme.primaryContainer) {
                                        Text(res.bundleType, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp))
                                    }
                                }
                                Text("包名：${res.packageName.ifBlank { "未知" }}", fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                                Text(
                                    "版本：${res.versionName.ifBlank { "-" }} (${res.versionCode.ifBlank { "-" }}) · minSdk ${res.minSdk.ifBlank { "-" }} / targetSdk ${res.targetSdk.ifBlank { "-" }} · 体积 ${ArchiveEngine.formatFileSize(res.fileSize)}",
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            OutlinedButton(onClick = {
                                DesktopHelpers.copyToClipboard(res.packageName)
                                onShowMessage("已复制包名：${res.packageName}")
                            }) { Text("复制包名", fontSize = 12.sp) }
                        }

                        // Tech specs grid
                        Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f), modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("架构与组件统计", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                Text("原生库 ABI：${if (res.abis.isEmpty()) "纯 Java/Kotlin (无 .so)" else res.abis.joinToString(", ")}", fontSize = 12.sp)
                                Text("DEX 数量：${res.dexCount} · 四大组件：Activity(${res.activitiesCount}) / Service(${res.servicesCount}) / Receiver(${res.receiversCount}) / Provider(${res.providersCount})", fontSize = 12.sp)
                                if (res.splitEntries.isNotEmpty()) {
                                    Text("包含分包 (${res.splitEntries.size})：${res.splitEntries.joinToString(", ")}", fontSize = 12.sp)
                                }
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text("文件 SHA-256：${res.fileSha256}", fontSize = 11.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.weight(1f))
                                    TextButton(onClick = {
                                        DesktopHelpers.copyToClipboard(res.fileSha256)
                                        onShowMessage("已复制文件 SHA-256")
                                    }) { Text("复制", fontSize = 11.sp) }
                                }
                            }
                        }

                        // Signatures
                        Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f), modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text("签名校验信息", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                    Surface(
                                        shape = RoundedCornerShape(6.dp),
                                        color = if (res.hasV2OrV3SignatureBlock) Color(0x2210B981) else MaterialTheme.colorScheme.surfaceVariant
                                    ) {
                                        Text(
                                            if (res.hasV2OrV3SignatureBlock) "包含 APK Sig Block (V2/V3)" else "仅 V1 JAR 签名 / 未检测到 V2",
                                            fontSize = 11.sp,
                                            color = if (res.hasV2OrV3SignatureBlock) Color(0xFF059669) else MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                        )
                                    }
                                }
                                if (res.certificates.isEmpty()) {
                                    Text("未在 META-INF 中发现 V1 证书（可能为纯 V2/V3 签名或未签名包）", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                } else {
                                    res.certificates.forEach { cert ->
                                        Text("主体：${cert.subjectDn}", fontSize = 11.sp)
                                        Text("有效期：${cert.validFrom} ~ ${cert.validUntil} (${cert.sigAlgName})", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        Text("SHA-256：${cert.sha256}", fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                                        Text("SHA-1：${cert.sha1}", fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                                    }
                                }
                            }
                        }

                        // Permissions
                        Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f), modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("声明权限列表 (${res.permissions.size})", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                if (res.permissions.isEmpty()) {
                                    Text("未声明任何权限", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                } else {
                                    res.permissions.forEach { perm ->
                                        val cn = ApkAnalyzerEngine.permissionLabel(perm)
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Text(perm, fontSize = 11.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.weight(1f))
                                            if (cn.isNotEmpty()) {
                                                Surface(shape = RoundedCornerShape(6.dp), color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f)) {
                                                    Text(cn, fontSize = 10.sp, modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp))
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                        LiquidVerticalScrollbar(apkScrollState)
                    }
                }
            }
        }
    }

    pendingUnpackConflict?.let { req ->
        ConflictStrategyDialog(
            conflictCount = req.conflicts.totalConflicts,
            operationLabel = "安装包解包",
            conflictNames = req.conflicts.conflictNames,
            hasSamePathConflict = false,
            onDismiss = { pendingUnpackConflict = null },
            onSelect = { strat ->
                pendingUnpackConflict = null
                executeApkUnpack(req.sourceFile, req.targetDir, strat)
            }
        )
    }
}
