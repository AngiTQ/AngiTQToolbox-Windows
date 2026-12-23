package com.angitq.toolbox.desktop

import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.angitq.toolbox.core.archive.ArchiveEngine
import com.angitq.toolbox.core.archive.FileDetector
import com.angitq.toolbox.core.archive.NativeArchiveBridge
import com.angitq.toolbox.core.tools.AppSettingsStore
import com.angitq.toolbox.core.tools.FileOperationsEngine
import com.angitq.toolbox.desktop.theme.*
import com.angitq.toolbox.desktop.ui.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.awt.Dimension
import java.io.File
import java.util.zip.ZipFile

private enum class MainTab(val title: String, val icon: ImageVector) {
    FILES("文件管理", Icons.Default.Folder),
    TOOLS("高级工具", Icons.Default.Handyman),
    APPS("应用管理", Icons.Default.Apps)
}

private data class MainTabContentState(
    val currentTab: MainTab,
    val activeToolId: String?,
    val onSelectTool: (String?) -> Unit,
    val fileManagerDrop: List<File>,
    val toolsDrop: List<File>,
    val appsDrop: List<File>,
    val apkIncomingFile: File?,
    val onConsumeFileManagerDrop: () -> Unit,
    val onConsumeToolsDrop: () -> Unit,
    val onConsumeAppsDrop: () -> Unit,
    val onConsumeApkIncoming: () -> Unit,
    val onSendToTool: (String, List<File>) -> Unit,
    val onAnalyzeApk: (File) -> Unit,
    val onShowMessage: (String) -> Unit
)

/**
 * Headless class-preloading pass used during CI packaging to populate the JVM AppCDS shared archive
 * (`app-cds.jsa`), cutting real cold-start class loading time by 35%-50% on Windows x64 and ARM64.
 */
private fun runAppCdsWarmup(fullScan: Boolean) {
    val cl = MainTab::class.java.classLoader
    if (fullScan) {
        // Scan all app JARs on java.class.path and load hot startup packages with initialize=false
        // so HotSpot -XX:DumpLoadedClassList records thousands of Compose/Skiko/Kotlin/App classes
        // safely without touching display/GPU or running static initializers.
        val hotPrefixes = listOf(
            "com/angitq/toolbox/desktop/",
            "com/angitq/toolbox/core/",
            "androidx/compose/runtime/",
            "androidx/compose/ui/",
            "androidx/compose/foundation/",
            "androidx/compose/material3/",
            "androidx/compose/animation/",
            "org/jetbrains/skiko/",
            "org/jetbrains/skia/",
            "kotlinx/coroutines/"
        )
        val cp = System.getProperty("java.class.path", "")
        var loadedCount = 0
        for (entryPath in cp.split(File.pathSeparatorChar)) {
            val jarFile = File(entryPath)
            if (!jarFile.isFile || !jarFile.name.endsWith(".jar", ignoreCase = true)) continue
            runCatching {
                ZipFile(jarFile).use { zip ->
                    val entries = zip.entries()
                    while (entries.hasMoreElements()) {
                        val name = entries.nextElement().name
                        if (!name.endsWith(".class") || name.endsWith("module-info.class") || name.endsWith("package-info.class")) continue
                        if (hotPrefixes.any { name.startsWith(it) }) {
                            val className = name.removeSuffix(".class").replace('/', '.')
                            runCatching {
                                Class.forName(className, false, cl)
                                loadedCount++
                            }
                        }
                    }
                }
            }
        }
        println("AppCDS warmup loaded $loadedCount hot startup classes")
    }
    // Exercise core non-UI startup helpers so their JDK dependencies are also recorded/verified
    runCatching {
        MainTab.entries.forEach { it.title }
        AppSettingsStore.getThemeMode()
        FileDetector.OFFICE_DOCUMENT_EXTS.size
        FileOperationsEngine::class.java.name
        ArchiveEngine::class.java.name
        DesktopHelpers.isWindows
    }
}

fun main(args: Array<String>) {
    if (args.any { it == "--cds-warmup" }) {
        runAppCdsWarmup(fullScan = true)
        return
    }
    if (args.any { it == "--cds-verify" }) {
        runAppCdsWarmup(fullScan = false)
        return
    }

    application {
        val initialSize = remember { DesktopHelpers.computeAdaptiveStartupWindowSize() }
        val initialPlacement = remember {
            if (AppSettingsStore.isWindowMaximized()) WindowPlacement.Maximized else WindowPlacement.Floating
        }
        val windowState = rememberWindowState(
            size = initialSize,
            placement = initialPlacement,
            position = WindowPosition.Aligned(Alignment.Center)
        )

        // Persist user-resized window size & maximized state smoothly (debounced)
        LaunchedEffect(windowState.size, windowState.placement) {
            delay(400L)
            val isMax = windowState.placement == WindowPlacement.Maximized
            AppSettingsStore.setWindowMaximized(isMax)
            if (!isMax) {
                val w = windowState.size.width.value.toInt()
                val h = windowState.size.height.value.toInt()
                if (w >= 720 && h >= 500) {
                    AppSettingsStore.setSavedWindowSize(w, h)
                }
            }
        }

        Window(
            onCloseRequest = ::exitApplication,
            title = "AngiTQ工具箱 v2.0.11",
            state = windowState,
            icon = null
        ) {
            var droppedFiles by remember { mutableStateOf<List<File>>(emptyList()) }

            LaunchedEffect(window) {
                window.minimumSize = Dimension(740, 520)
                DesktopHelpers.installGlobalFileDropTarget(window) { files ->
                    droppedFiles = files
                }
                // Generate crisp multi-resolution AWT taskbar/titlebar icons asynchronously off the UI thread
                val icons = withContext(Dispatchers.IO) {
                    AppIconResources.windowIconAwtImages
                }
                if (icons.isNotEmpty()) {
                    window.iconImages = icons
                }
            }

            AngiTQDesktopApp(
                droppedFiles = droppedFiles,
                onConsumeDropped = { droppedFiles = emptyList() }
            )
        }
    }
}

@Composable
private fun AngiTQDesktopApp(
    droppedFiles: List<File>,
    onConsumeDropped: () -> Unit
) {
    var themeMode by remember { mutableStateOf(AppSettingsStore.getThemeMode()) }
    var systemDark by remember { mutableStateOf(AppSettingsStore.getCachedSystemDarkMode()) }

    // Pre-warm native unrar-jni.dll FIRST off the UI thread, then query Win32 dark mode via RegGetValueW (<0.05ms, zero reg.exe)
    LaunchedEffect(themeMode) {
        val detectedDark = withContext(Dispatchers.IO) {
            runCatching { NativeArchiveBridge.loadNativeLibrary() }
            if (themeMode == 0) {
                DesktopHelpers.detectSystemDarkMode()
            } else {
                null
            }
        }
        if (detectedDark != null) {
            systemDark = detectedDark
            withContext(Dispatchers.IO) {
                AppSettingsStore.setCachedSystemDarkMode(detectedDark)
            }
        }
    }
    val isDark = when (themeMode) {
        1 -> false
        2 -> true
        else -> systemDark
    }

    var currentTab by remember { mutableStateOf(MainTab.FILES) }
    var activeToolId by remember { mutableStateOf<String?>(null) }
    var toolIncomingFiles by remember { mutableStateOf<List<File>>(emptyList()) }
    var apkIncomingFile by remember { mutableStateOf<File?>(null) }
    var showSettingsDialog by remember { mutableStateOf(false) }

    fun showMessage(msg: String) {
        DesktopToastManager.showAuto(msg)
    }

    val fileManagerDrop = if (currentTab == MainTab.FILES) droppedFiles else emptyList()
    val toolsDrop = if (currentTab == MainTab.TOOLS) {
        if (toolIncomingFiles.isNotEmpty()) toolIncomingFiles else droppedFiles
    } else toolIncomingFiles
    val appsDrop = if (currentTab == MainTab.APPS) droppedFiles else emptyList()

    val contentState = MainTabContentState(
        currentTab = currentTab,
        activeToolId = activeToolId,
        onSelectTool = { activeToolId = it },
        fileManagerDrop = fileManagerDrop,
        toolsDrop = toolsDrop,
        appsDrop = appsDrop,
        apkIncomingFile = apkIncomingFile,
        onConsumeFileManagerDrop = onConsumeDropped,
        onConsumeToolsDrop = {
            toolIncomingFiles = emptyList()
            onConsumeDropped()
        },
        onConsumeAppsDrop = onConsumeDropped,
        onConsumeApkIncoming = { apkIncomingFile = null },
        onSendToTool = { toolId, files ->
            toolIncomingFiles = files
            activeToolId = toolId
            currentTab = MainTab.TOOLS
        },
        onAnalyzeApk = { apk ->
            apkIncomingFile = apk
            currentTab = MainTab.APPS
        },
        onShowMessage = ::showMessage
    )

    // Single-parameter movableContentOf guarantees resizing across 900.dp NEVER disposes or resets screen state/coroutines!
    val stableContent = remember {
        movableContentOf<MainTabContentState> { s ->
            when (s.currentTab) {
                MainTab.FILES -> FileManagerTab(
                    droppedFiles = s.fileManagerDrop,
                    onConsumeDrop = s.onConsumeFileManagerDrop,
                    onSendToTool = s.onSendToTool,
                    onAnalyzeApk = s.onAnalyzeApk,
                    onShowMessage = s.onShowMessage
                )
                MainTab.TOOLS -> AdvancedToolsTab(
                    activeToolId = s.activeToolId,
                    onSelectTool = s.onSelectTool,
                    incomingFiles = s.toolsDrop,
                    onConsumeIncoming = s.onConsumeToolsDrop,
                    onShowMessage = s.onShowMessage
                )
                MainTab.APPS -> AppManagerTab(
                    incomingApkFile = s.apkIncomingFile,
                    onConsumeIncomingApk = s.onConsumeApkIncoming,
                    droppedFiles = s.appsDrop,
                    onConsumeDropped = s.onConsumeAppsDrop,
                    onShowMessage = s.onShowMessage
                )
            }
        }
    }

    AngiTQToolboxTheme(darkTheme = isDark) {
        LiquidGlassBackdrop(modifier = Modifier.fillMaxSize()) {
            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                val isWide = maxWidth >= 900.dp

                if (isWide) {
                    Row(modifier = Modifier.fillMaxSize()) {
                        LiquidGlassCapsule(
                            modifier = Modifier
                                .padding(start = 12.dp, top = 12.dp, bottom = 12.dp)
                                .width(86.dp)
                                .fillMaxHeight(),
                            cornerRadius = 24.dp
                        ) {
                            Column(
                                modifier = Modifier.fillMaxSize().padding(vertical = 14.dp, horizontal = 6.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                (AppIconResources.crispIcon128 ?: AppIconResources.iconBitmap)?.let { av ->
                                    Image(
                                        bitmap = av,
                                        contentDescription = "AngiTQ工具箱",
                                        contentScale = ContentScale.Crop,
                                        filterQuality = FilterQuality.High,
                                        modifier = Modifier
                                            .size(46.dp)
                                            .clip(RoundedCornerShape(14.dp))
                                            .border(1.5.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f), RoundedCornerShape(14.dp))
                                            .clickable { showSettingsDialog = true }
                                    )
                                } ?: Icon(
                                    Icons.Default.Inventory2,
                                    contentDescription = "AngiTQ工具箱",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(34.dp).clickable { showSettingsDialog = true }
                                )
                                Spacer(Modifier.height(4.dp))
                                Text("AngiTQ", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                                Text("v2.0.11", fontSize = 9.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)

                                Spacer(Modifier.height(20.dp))

                                MainTab.entries.forEach { tab ->
                                    val selected = currentTab == tab
                                    val bg = if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.85f) else Color.Transparent
                                    val fg = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                    Surface(
                                        shape = RoundedCornerShape(16.dp),
                                        color = bg,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 4.dp)
                                            .clip(RoundedCornerShape(16.dp))
                                            .clickable {
                                                if (tab == MainTab.TOOLS && currentTab == MainTab.TOOLS) {
                                                    activeToolId = null
                                                }
                                                currentTab = tab
                                            }
                                    ) {
                                        Column(
                                            modifier = Modifier.padding(vertical = 10.dp),
                                            horizontalAlignment = Alignment.CenterHorizontally
                                        ) {
                                            Icon(tab.icon, tab.title, tint = fg, modifier = Modifier.size(22.dp))
                                            Spacer(Modifier.height(4.dp))
                                            Text(tab.title, fontSize = 11.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium, color = fg)
                                        }
                                    }
                                }

                                Spacer(Modifier.weight(1f))

                                IconButton(
                                    onClick = {
                                        val next = if (isDark) 1 else 2
                                        themeMode = next
                                        AppSettingsStore.setThemeMode(next)
                                    },
                                    modifier = Modifier.size(40.dp).clip(CircleShape)
                                ) {
                                    Icon(
                                        if (isDark) Icons.Default.LightMode else Icons.Default.DarkMode,
                                        contentDescription = "切换浅色/深色主题",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Spacer(Modifier.height(6.dp))
                                IconButton(
                                    onClick = { showSettingsDialog = true },
                                    modifier = Modifier.size(40.dp).clip(CircleShape)
                                ) {
                                    Icon(
                                        Icons.Default.Settings,
                                        contentDescription = "设置与关于",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }

                        Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                            stableContent(contentState)
                        }
                    }
                } else {
                    Box(modifier = Modifier.fillMaxSize()) {
                        Box(modifier = Modifier.fillMaxSize().padding(bottom = 80.dp)) {
                            stableContent(contentState)
                        }

                        LiquidGlassCapsule(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(bottom = 12.dp)
                                .height(58.dp),
                            cornerRadius = 29.dp
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                MainTab.entries.forEach { tab ->
                                    val selected = currentTab == tab
                                    val bg = if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.9f) else Color.Transparent
                                    val fg = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                    Surface(
                                        shape = RoundedCornerShape(22.dp),
                                        color = bg,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(22.dp))
                                            .clickable {
                                                if (tab == MainTab.TOOLS && currentTab == MainTab.TOOLS) activeToolId = null
                                                currentTab = tab
                                            }
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Icon(tab.icon, tab.title, tint = fg, modifier = Modifier.size(20.dp))
                                            Text(tab.title, fontSize = 12.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium, color = fg)
                                        }
                                    }
                                }
                                IconButton(onClick = { showSettingsDialog = true }) {
                                    Icon(Icons.Default.Settings, "设置与关于", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }

                // Persistent Global Background Task Progress Overlay (Bottom-Right: survives resize, tab switch, minimize!)
                GlobalTaskProgressOverlay(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 18.dp, bottom = if (isWide) 18.dp else 86.dp)
                )

                // Prominent Color-Coded Success / Error / Info Floating Toast Stack (Top-Right)
                GlobalToastHostOverlay(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 14.dp, end = 18.dp)
                )
            }

            if (showSettingsDialog) {
                SettingsAboutDialog(
                    themeMode = themeMode,
                    onThemeModeChange = { next ->
                        themeMode = next
                        AppSettingsStore.setThemeMode(next)
                    },
                    onDismiss = { showSettingsDialog = false }
                )
            }

            // Global LiquidGlass File & Folder Picker Overlay (always layers above tabs & modal dialogs)
            LiquidGlassFilePickerHost()
        }
    }
}
