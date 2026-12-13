package com.angitq.toolbox.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.angitq.toolbox.desktop.theme.ToolboxTheme
import com.angitq.toolbox.desktop.ui.*
import kotlinx.coroutines.launch
import java.awt.Dimension
import java.io.File
import javax.swing.UIManager

private enum class ToolboxTab(val label: String, val icon: ImageVector) {
    FILES("文件解压", Icons.Default.FolderZip),
    CAMOUFLAGE("文件伪装", Icons.Default.Security),
    CONFUSION("图片混淆", Icons.Default.AutoAwesome),
    BILI("B站合并", Icons.Default.MovieCreation),
    ABOUT("引擎设置", Icons.Default.Tune)
}

fun main() {
    runCatching { UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName()) }

    application {
        val windowState = rememberWindowState(width = 1180.dp, height = 760.dp)
        var darkTheme by remember { mutableStateOf(false) }
        var activeTab by remember { mutableStateOf(ToolboxTab.FILES) }
        var droppedFiles by remember { mutableStateOf<List<File>>(emptyList()) }
        val snackbarHostState = remember { SnackbarHostState() }
        val scope = rememberCoroutineScope()

        fun showToast(msg: String) {
            scope.launch {
                snackbarHostState.currentSnackbarData?.dismiss()
                snackbarHostState.showSnackbar(msg, duration = SnackbarDuration.Short)
            }
        }

        Window(
            onCloseRequest = ::exitApplication,
            title = "AngiTQ工具箱 · Windows 桌面版",
            state = windowState
        ) {
            LaunchedEffect(window) {
                window.minimumSize = Dimension(960, 640)
                DesktopHelpers.attachFileDropTarget(window) { files ->
                    droppedFiles = files
                }
            }

            ToolboxTheme(darkTheme = darkTheme) {
                Scaffold(
                    snackbarHost = { SnackbarHost(snackbarHostState) }
                ) { innerPadding ->
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                            .background(MaterialTheme.colorScheme.background)
                    ) {
                        NavigationRail(
                            containerColor = MaterialTheme.colorScheme.surface,
                            modifier = Modifier.fillMaxHeight()
                        ) {
                            Spacer(Modifier.height(12.dp))
                            ToolboxTab.entries.forEach { tab ->
                                NavigationRailItem(
                                    selected = activeTab == tab,
                                    onClick = { activeTab = tab },
                                    icon = { Icon(tab.icon, contentDescription = tab.label) },
                                    label = { Text(tab.label) },
                                    alwaysShowLabel = true
                                )
                            }
                        }
                        VerticalDivider(thickness = 1.dp, color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))
                        Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                            when (activeTab) {
                                ToolboxTab.FILES -> FileManagerTab(
                                    droppedFiles = droppedFiles,
                                    onConsumeDropped = { droppedFiles = emptyList() },
                                    onShowMessage = ::showToast
                                )
                                ToolboxTab.CAMOUFLAGE -> CamouflageTab(
                                    droppedFiles = droppedFiles,
                                    onConsumeDropped = { droppedFiles = emptyList() },
                                    onShowMessage = ::showToast
                                )
                                ToolboxTab.CONFUSION -> ImageConfusionTab(
                                    droppedFiles = droppedFiles,
                                    onConsumeDropped = { droppedFiles = emptyList() },
                                    onShowMessage = ::showToast
                                )
                                ToolboxTab.BILI -> BiliMergeTab(
                                    droppedFiles = droppedFiles,
                                    onConsumeDropped = { droppedFiles = emptyList() },
                                    onShowMessage = ::showToast
                                )
                                ToolboxTab.ABOUT -> AboutTab(
                                    darkTheme = darkTheme,
                                    onToggleTheme = { darkTheme = it }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
