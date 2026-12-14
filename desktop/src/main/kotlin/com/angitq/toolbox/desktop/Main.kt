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
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.angitq.toolbox.core.tools.AppSettingsStore
import com.angitq.toolbox.desktop.theme.*
import com.angitq.toolbox.desktop.ui.*
import kotlinx.coroutines.launch
import java.io.File
import javax.swing.UIManager

private enum class MainTab(val title: String, val icon: ImageVector) {
    FILES("文件管理", Icons.Default.Folder),
    TOOLS("高级工具", Icons.Default.Handyman),
    APPS("应用管理", Icons.Default.Apps)
}

fun main() {
    runCatching { UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName()) }

    application {
        val windowState = rememberWindowState(
            size = DpSize(1320.dp, 840.dp),
            position = WindowPosition.Aligned(Alignment.Center)
        )
        val windowIconPainter = remember {
            AppIconResources.iconBitmap?.let { BitmapPainter(it) }
        }

        Window(
            onCloseRequest = ::exitApplication,
            title = "AngiTQ工具箱 v2.0.0 — 全功能液态玻璃同步版",
            state = windowState,
            icon = windowIconPainter
        ) {
            var droppedFiles by remember { mutableStateOf<List<File>>(emptyList()) }

            LaunchedEffect(window) {
                DesktopHelpers.installGlobalFileDropTarget(window) { files ->
                    droppedFiles = files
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
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    var themeMode by remember { mutableStateOf(AppSettingsStore.getThemeMode()) } // 0=跟随系统, 1=浅色, 2=暗黑OLED
    val systemDark = remember { DesktopHelpers.detectSystemDarkMode() }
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
        scope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(msg, duration = SnackbarDuration.Short)
        }
    }

    // Route dropped files depending on current screen
    val fileManagerDrop = if (currentTab == MainTab.FILES) droppedFiles else emptyList()
    val toolsDrop = if (currentTab == MainTab.TOOLS) {
        if (toolIncomingFiles.isNotEmpty()) toolIncomingFiles else droppedFiles
    } else toolIncomingFiles
    val appsDrop = if (currentTab == MainTab.APPS) droppedFiles else emptyList()

    AngiTQToolboxTheme(darkTheme = isDark) {
        LiquidGlassBackdrop(modifier = Modifier.fillMaxSize()) {
            Scaffold(
                containerColor = Color.Transparent,
                snackbarHost = { SnackbarHost(snackbarHostState) }
            ) { innerPadding ->
                BoxWithConstraints(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
                    val isWide = maxWidth >= 900.dp

                    if (isWide) {
                        // Wide Desktop Layout: Floating LiquidGlass Left Navigation Rail + Content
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
                                    // Synced Android App Icon
                                    AppIconResources.avatarBitmap?.let { av ->
                                        Image(
                                            bitmap = av,
                                            contentDescription = "AngiTQ工具箱",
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
                                    Text("v2.0", fontSize = 9.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)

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

                                    // Quick Dark/Light toggle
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
                                    // Settings & About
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
                                MainTabContent(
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
                            }
                        }
                    } else {
                        // Narrow / Compact Window: Android-Synced Floating Bottom LiquidGlass Capsule Bar
                        Box(modifier = Modifier.fillMaxSize()) {
                            Box(modifier = Modifier.fillMaxSize().padding(bottom = 82.dp)) {
                                MainTabContent(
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
                            }

                            LiquidGlassCapsule(
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .padding(bottom = 14.dp)
                                    .height(60.dp),
                                cornerRadius = 30.dp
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
                }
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
        }
    }
}

@Composable
private fun MainTabContent(
    currentTab: MainTab,
    activeToolId: String?,
    onSelectTool: (String?) -> Unit,
    fileManagerDrop: List<File>,
    toolsDrop: List<File>,
    appsDrop: List<File>,
    apkIncomingFile: File?,
    onConsumeFileManagerDrop: () -> Unit,
    onConsumeToolsDrop: () -> Unit,
    onConsumeAppsDrop: () -> Unit,
    onConsumeApkIncoming: () -> Unit,
    onSendToTool: (String, List<File>) -> Unit,
    onAnalyzeApk: (File) -> Unit,
    onShowMessage: (String) -> Unit
) {
    when (currentTab) {
        MainTab.FILES -> FileManagerTab(
            droppedFiles = fileManagerDrop,
            onConsumeDrop = onConsumeFileManagerDrop,
            onSendToTool = onSendToTool,
            onAnalyzeApk = onAnalyzeApk,
            onShowMessage = onShowMessage
        )
        MainTab.TOOLS -> AdvancedToolsTab(
            activeToolId = activeToolId,
            onSelectTool = onSelectTool,
            incomingFiles = toolsDrop,
            onConsumeIncoming = onConsumeToolsDrop,
            onShowMessage = onShowMessage
        )
        MainTab.APPS -> AppManagerTab(
            incomingApkFile = apkIncomingFile,
            onConsumeIncomingApk = onConsumeApkIncoming,
            droppedFiles = appsDrop,
            onConsumeDropped = onConsumeAppsDrop,
            onShowMessage = onShowMessage
        )
    }
}
