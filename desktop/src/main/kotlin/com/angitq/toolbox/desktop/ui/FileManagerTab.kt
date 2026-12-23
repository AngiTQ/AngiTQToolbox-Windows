package com.angitq.toolbox.desktop.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.*
import androidx.compose.ui.awt.awtEventOrNull
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.angitq.toolbox.core.archive.*
import com.angitq.toolbox.core.tools.*
import com.angitq.toolbox.desktop.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

enum class FileSortField(val label: String) {
    NAME("名称"), SIZE("大小"), DATE("修改时间"), TYPE("类型")
}

data class FileClipboard(val files: List<File>, val isCut: Boolean)

private data class PendingPasteRequest(
    val clipboard: FileClipboard,
    val targetDir: File,
    val conflicts: ConflictCheckResult
)

private data class FormatFixPrompt(
    val file: File,
    val detectedExt: String,
    val suggestedName: String,
    val isDisguisedArchiveInOffice: Boolean,
    val isDisguisedOfficeInArchive: Boolean
)

private data class PendingExtractRequest(
    val archiveFile: File,
    val destDir: File,
    val password: String,
    val codePage: Int,
    val openDialogOnFailure: Boolean,
    val conflicts: ConflictCheckResult
)

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun FileManagerTab(
    droppedFiles: List<File>,
    onConsumeDrop: () -> Unit,
    onSendToTool: (toolId: String, files: List<File>) -> Unit,
    onAnalyzeApk: (File) -> Unit,
    onShowMessage: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    val focusRequester = remember { FocusRequester() }

    val homeDir = remember { File(System.getProperty("user.home", ".")) }
    var drives by remember { mutableStateOf<List<File>>(emptyList()) }
    var quickDirs by remember {
        mutableStateOf(listOf("桌面" to File(homeDir, "Desktop"), "用户主目录" to homeDir))
    }

    var currentDir by remember { mutableStateOf(File(homeDir, "Desktop")) }
    var dirHistory by remember { mutableStateOf<List<File>>(emptyList()) }
    var files by remember { mutableStateOf<List<File>>(emptyList()) }
    var refreshNonce by remember { mutableStateOf(0) }

    var searchQuery by remember { mutableStateOf("") }
    var sortField by remember { mutableStateOf(FileSortField.NAME) }
    var sortAsc by remember { mutableStateOf(true) }
    var sortMenuOpen by remember { mutableStateOf(false) }

    var isGridView by remember { mutableStateOf(AppSettingsStore.isGridView()) }
    var showHidden by remember { mutableStateOf(AppSettingsStore.isShowHidden()) }
    var favorites by remember { mutableStateOf(AppSettingsStore.getFavoritesRaw()) }

    // Probe drives, quick-access folders, and saved favorites asynchronously on IO so offline/network drives never stall startup
    LaunchedEffect(Unit) {
        var loadedDrives: List<File> = emptyList()
        var loadedQuick: List<Pair<String, File>> = emptyList()
        var loadedFavs: List<String> = emptyList()
        var desktopExists = true
        withContext(Dispatchers.IO) {
            loadedDrives = DesktopHelpers.getSystemDrives()
            loadedQuick = DesktopHelpers.getQuickAccessDirs()
            loadedFavs = AppSettingsStore.getFavorites()
            desktopExists = File(homeDir, "Desktop").let { it.exists() && it.isDirectory }
        }
        drives = loadedDrives
        if (loadedQuick.isNotEmpty()) quickDirs = loadedQuick
        favorites = loadedFavs
        if (!desktopExists && currentDir == File(homeDir, "Desktop")) {
            currentDir = homeDir
        }
    }

    var editingPath by remember { mutableStateOf(false) }
    var pathInput by remember { mutableStateOf(currentDir.absolutePath) }

    var selectedPaths by remember { mutableStateOf<Set<String>>(emptySet()) }
    var lastClickedIndex by remember { mutableStateOf(-1) }
    var clipboard by remember { mutableStateOf<FileClipboard?>(null) }

    val globalRefreshNonce by DesktopTaskManager.fileRefreshNonce.collectAsState()
    val listState = rememberLazyListState()
    val gridState = rememberLazyGridState()
    val sidebarScroll = rememberScrollState()

    // Android-synced recently viewed / exited file & folder highlight + scroll restoration
    var highlightsByPath by remember { mutableStateOf<Map<String, Long>>(emptyMap()) }
    var lastImageViewerFile by remember { mutableStateOf<File?>(null) }
    var pendingScrollTargetPath by remember { mutableStateOf<String?>(null) }
    val dirScrollPositions = remember { mutableMapOf<String, Pair<Int, Int>>() }

    fun markRecentlyViewed(filePath: String, autoScroll: Boolean = false) {
        highlightsByPath = mapOf(filePath to System.currentTimeMillis())
        if (autoScroll) {
            pendingScrollTargetPath = filePath
        }
    }

    LaunchedEffect(highlightsByPath) {
        if (highlightsByPath.isNotEmpty()) {
            kotlinx.coroutines.delay(6500L)
            val now = System.currentTimeMillis()
            val remaining = highlightsByPath.filterValues { now - it < 6400L }
            if (remaining.size != highlightsByPath.size) {
                highlightsByPath = remaining
            }
        }
    }

    LaunchedEffect(Unit) {
        runCatching { focusRequester.requestFocus() }
    }

    // Dialog states
    var showCompressDialog by remember { mutableStateOf(false) }
    var showBatchCompressDialog by remember { mutableStateOf(false) }
    var batchDecompressTargets by remember { mutableStateOf<List<File>?>(null) }
    var extractTargetFile by remember { mutableStateOf<File?>(null) }
    var formatFixPrompt by remember { mutableStateOf<FormatFixPrompt?>(null) }

    // Desktop marquee box-selection & empty-space context menu states
    val density = LocalDensity.current
    var viewportCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val itemBounds = remember { mutableStateMapOf<String, Rect>() }
    var marqueeStart by remember { mutableStateOf<Offset?>(null) }
    var marqueeCurrent by remember { mutableStateOf<Offset?>(null) }
    var blankMenuExpanded by remember { mutableStateOf(false) }
    var blankMenuOffset by remember { mutableStateOf(DpOffset.Zero) }
    val latestSelectedPaths by rememberUpdatedState(selectedPaths)
    LaunchedEffect(currentDir, isGridView) {
        itemBounds.clear()
        marqueeStart = null
        marqueeCurrent = null
    }
    var imageViewerState by remember { mutableStateOf<Pair<List<File>, Int>?>(null) }
    var largeViewerFile by remember { mutableStateOf<File?>(null) }
    var propertiesFile by remember { mutableStateOf<File?>(null) }
    var showRecentDialog by remember { mutableStateOf(false) }
    var showNewFolderDialog by remember { mutableStateOf(false) }
    var renameTargetFile by remember { mutableStateOf<File?>(null) }
    var pendingPasteConflicts by remember { mutableStateOf<PendingPasteRequest?>(null) }
    var pendingExtractConflict by remember { mutableStateOf<PendingExtractRequest?>(null) }
    var batchCorrectionPlan by remember { mutableStateOf<List<RenamePlanItem>?>(null) }

    fun findExitedChildInside(ancestorDir: File, fromDir: File): File? {
        val targetNorm = ancestorDir.toPath().normalize()
        var cursor: File? = fromDir
        var guard = 0
        while (cursor != null && guard++ < 64) {
            val parent = cursor.parentFile ?: break
            if (parent.toPath().normalize() == targetNorm) {
                return cursor
            }
            cursor = parent
        }
        return null
    }

    fun navigateTo(dir: File, pushHistory: Boolean = true) {
        if (!dir.exists() || !dir.isDirectory) {
            onShowMessage("目录不存在或无访问权限: ${dir.absolutePath}")
            return
        }
        val previousDir = currentDir
        if (previousDir.absolutePath != dir.absolutePath) {
            // Save scroll offset of current directory before leaving
            val pos = if (isGridView) {
                gridState.firstVisibleItemIndex to gridState.firstVisibleItemScrollOffset
            } else {
                listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset
            }
            dirScrollPositions[previousDir.absolutePath] = pos

            // If navigating up to an ancestor directory, highlight & focus the exited subfolder (Android parity)
            val exitedChild = findExitedChildInside(dir, previousDir)
            if (exitedChild != null) {
                markRecentlyViewed(exitedChild.absolutePath, autoScroll = true)
            } else {
                pendingScrollTargetPath = null
            }

            if (pushHistory) {
                dirHistory = (dirHistory + previousDir).takeLast(30)
            }
        }
        currentDir = dir
        pathInput = dir.absolutePath
        editingPath = false
        selectedPaths = emptySet()
        lastClickedIndex = -1
        refreshNonce++
    }

    fun navigateBack() {
        val prev = dirHistory.lastOrNull()
        if (prev != null) {
            dirHistory = dirHistory.dropLast(1)
            navigateTo(prev, pushHistory = false)
        } else {
            currentDir.parentFile?.let { navigateTo(it, pushHistory = false) }
        }
    }

    // Load directory listing & restore scroll / scroll to recently viewed or exited item
    LaunchedEffect(currentDir, refreshNonce, globalRefreshNonce, showHidden, sortField, sortAsc, searchQuery) {
        val loaded = withContext(Dispatchers.IO) {
            val raw = currentDir.listFiles()?.toList().orEmpty()
            val filtered = raw.filter { f ->
                (showHidden || (!f.isHidden && !f.name.startsWith("."))) &&
                    (searchQuery.isBlank() || f.name.contains(searchQuery.trim(), ignoreCase = true))
            }
            val comparator = when (sortField) {
                FileSortField.NAME -> compareBy<File> { !it.isDirectory }.thenBy { it.name.lowercase(Locale.ROOT) }
                FileSortField.SIZE -> compareBy<File> { !it.isDirectory }.thenBy { if (it.isDirectory) 0L else it.length() }
                FileSortField.DATE -> compareBy<File> { !it.isDirectory }.thenBy { it.lastModified() }
                FileSortField.TYPE -> compareBy<File> { !it.isDirectory }.thenBy { it.extension.lowercase(Locale.ROOT) }.thenBy { it.name.lowercase(Locale.ROOT) }
            }
            val sorted = filtered.sortedWith(comparator)
            if (sortAsc) sorted else {
                val dirs = sorted.filter { it.isDirectory }.reversed()
                val regular = sorted.filter { !it.isDirectory }.reversed()
                dirs + regular
            }
        }
        files = loaded

        val targetPath = pendingScrollTargetPath
        if (targetPath != null) {
            val idx = loaded.indexOfFirst { it.absolutePath == targetPath }
            pendingScrollTargetPath = null
            if (idx >= 0) {
                lastClickedIndex = idx
                val anchor = (idx - 2).coerceAtLeast(0)
                if (isGridView) gridState.scrollToItem(anchor) else listState.scrollToItem(anchor)
            }
        } else {
            val savedPos = dirScrollPositions[currentDir.absolutePath]
            if (savedPos != null && savedPos.first < loaded.size) {
                if (isGridView) gridState.scrollToItem(savedPos.first, savedPos.second)
                else listState.scrollToItem(savedPos.first, savedPos.second)
            } else if (loaded.isNotEmpty()) {
                if (isGridView) gridState.scrollToItem(0) else listState.scrollToItem(0)
            }
        }
    }

    val selectedFiles = remember(files, selectedPaths) {
        files.filter { it.absolutePath in selectedPaths }
    }

    fun scrollFileIntoView(filePath: String) {
        val idx = files.indexOfFirst { it.absolutePath == filePath }
        if (idx >= 0) {
            lastClickedIndex = idx
            scope.launch {
                val anchor = (idx - 2).coerceAtLeast(0)
                if (isGridView) gridState.animateScrollToItem(anchor) else listState.animateScrollToItem(anchor)
            }
        }
    }

    fun openFileItem(file: File) {
        if (file.isDirectory) {
            navigateTo(file)
            return
        }
        markRecentlyViewed(file.absolutePath)
        when {
            DesktopHelpers.isImageFile(file) -> {
                val imgs = files.filter { DesktopHelpers.isImageFile(it) }
                val idx = imgs.indexOfFirst { it.absolutePath == file.absolutePath }.coerceAtLeast(0)
                lastImageViewerFile = file
                imageViewerState = imgs to idx
            }
            DesktopHelpers.isVideoFile(file) || DesktopHelpers.isAudioFile(file) -> {
                scope.launch {
                    val ok = withContext(Dispatchers.IO) { DesktopHelpers.openWithSystemDefault(file) }
                    if (!ok) {
                        onShowMessage("无法调用系统默认播放器打开: ${file.name}")
                    }
                }
            }
            DesktopHelpers.isApkFile(file) -> {
                onAnalyzeApk(file)
            }
            DesktopHelpers.isWindowsLaunchableInstallerOrApp(file) -> {
                // Launch Windows .exe/.msi/.lnk installers & apps natively via Win32 ShellExecuteExW (UAC-aware),
                // NEVER falling back to the Text/Hex viewer on double-click.
                scope.launch {
                    val status = withContext(Dispatchers.IO) { DesktopHelpers.launchWindowsExecutableStatus(file) }
                    if (status == 0) {
                        onShowMessage("无法启动程序: ${file.name}（如需查看二进制内容请右键选择十六进制查看）")
                    }
                }
            }
            DesktopHelpers.isOfficeDocumentFile(file) -> {
                // Bidirectional Office <-> Archive guard (Direction 1: Archive disguised as Office suffix)
                scope.launch {
                    val disguisedArchiveExt = withContext(Dispatchers.IO) {
                        runCatching { FileDetector.detectDisguisedArchiveInOfficeFile(file) }.getOrNull()
                    }
                    if (disguisedArchiveExt != null) {
                        val suggested = withContext(Dispatchers.IO) {
                            runCatching {
                                FileDetector.resolveCorrectedFileName(file, disguisedArchiveExt)
                            }.getOrNull() ?: "${file.nameWithoutExtension}.$disguisedArchiveExt"
                        }
                        formatFixPrompt = FormatFixPrompt(
                            file = file,
                            detectedExt = disguisedArchiveExt,
                            suggestedName = suggested,
                            isDisguisedArchiveInOffice = true,
                            isDisguisedOfficeInArchive = false
                        )
                    } else {
                        val ok = withContext(Dispatchers.IO) { DesktopHelpers.openWithSystemDefault(file) }
                        if (!ok) {
                            onShowMessage("无法调用系统默认办公软件打开: ${file.name}")
                        }
                    }
                }
            }
            ArchiveEngine.isArchiveOrSplitFile(file) -> {
                // Bidirectional Office <-> Archive guard (Direction 2: Office document disguised as Archive suffix)
                scope.launch {
                    val realOfficeExt = withContext(Dispatchers.IO) {
                        runCatching { FileDetector.detectRealOfficeDocumentExtension(file) }.getOrNull()
                    }
                    if (realOfficeExt != null) {
                        val suggested = withContext(Dispatchers.IO) {
                            runCatching {
                                FileDetector.resolveCorrectedFileName(file, realOfficeExt)
                            }.getOrNull() ?: "${file.nameWithoutExtension}.$realOfficeExt"
                        }
                        formatFixPrompt = FormatFixPrompt(
                            file = file,
                            detectedExt = realOfficeExt,
                            suggestedName = suggested,
                            isDisguisedArchiveInOffice = false,
                            isDisguisedOfficeInArchive = true
                        )
                    } else {
                        extractTargetFile = file
                    }
                }
            }
            DesktopHelpers.isTextFile(file) -> {
                largeViewerFile = file
            }
            else -> {
                scope.launch {
                    val ok = withContext(Dispatchers.IO) { DesktopHelpers.openWithSystemDefault(file) }
                    if (!ok) {
                        largeViewerFile = file
                    }
                }
            }
        }
    }

    // Handle external dropped files into File Manager
    LaunchedEffect(droppedFiles) {
        if (droppedFiles.isNotEmpty()) {
            val first = droppedFiles.first()
            if (droppedFiles.size == 1 && first.isDirectory) {
                navigateTo(first)
                onShowMessage("已定位到拖入目录: ${first.name}")
            } else if (droppedFiles.size == 1 && DesktopHelpers.isApkFile(first)) {
                onAnalyzeApk(first)
            } else if (droppedFiles.size == 1 && (ArchiveEngine.isArchiveOrSplitFile(first) || DesktopHelpers.isOfficeDocumentFile(first))) {
                first.parentFile?.let { navigateTo(it) }
                openFileItem(first)
            } else {
                first.parentFile?.let { navigateTo(it) }
                selectedPaths = droppedFiles.map { it.absolutePath }.toSet()
                onShowMessage("已选中拖入的 ${droppedFiles.size} 个项目，可直接压缩/解压/批量处理")
            }
            onConsumeDrop()
        }
    }

    fun moveSelectionBy(delta: Int, extendShift: Boolean) {
        if (files.isEmpty()) return
        val currentIdx = when {
            lastClickedIndex in files.indices -> lastClickedIndex
            selectedPaths.isNotEmpty() -> files.indexOfFirst { it.absolutePath in selectedPaths }.coerceAtLeast(0)
            else -> if (delta > 0) -1 else files.size
        }
        val nextIdx = (currentIdx + delta).coerceIn(0, files.lastIndex)
        if (extendShift && currentIdx in files.indices) {
            val lo = minOf(currentIdx, nextIdx)
            val hi = maxOf(currentIdx, nextIdx)
            selectedPaths = selectedPaths + files.subList(lo, hi + 1).map { it.absolutePath }
        } else {
            selectedPaths = setOf(files[nextIdx].absolutePath)
        }
        lastClickedIndex = nextIdx
        scope.launch {
            if (isGridView) {
                gridState.animateScrollToItem(nextIdx)
            } else {
                listState.animateScrollToItem(nextIdx)
            }
        }
    }

    fun jumpSelectionTo(targetIdx: Int) {
        if (files.isEmpty()) return
        val safe = targetIdx.coerceIn(0, files.lastIndex)
        selectedPaths = setOf(files[safe].absolutePath)
        lastClickedIndex = safe
        scope.launch {
            if (isGridView) gridState.animateScrollToItem(safe)
            else listState.animateScrollToItem(safe)
        }
    }

    fun runPaste(cb: FileClipboard, targetDir: File, strategy: ConflictStrategy) {
        val opName = if (cb.isCut) "移动" else "复制"
        DesktopTaskManager.launchTask(
            title = "${opName} ${cb.files.size} 个项目",
            initialDetail = "目标目录：${targetDir.name}",
            successTitle = "${opName}完成",
            errorTitle = "${opName}失败",
            successMessage = { (ok, skip) ->
                "成功${opName} $ok 项${if (skip > 0) "，跳过 $skip 项" else ""}"
            },
            onCompleted = { res ->
                if (res.isSuccess && cb.isCut) clipboard = null
                refreshNonce++
            }
        ) { onProgress ->
            FileOperationsEngine.copyOrMoveItems(cb.files, targetDir, cb.isCut, strategy, onProgress)
        }
    }

    fun initiatePaste() {
        val cb = clipboard ?: return
        val targetDir = currentDir
        scope.launch {
            val check = withContext(Dispatchers.IO) {
                FileOperationsEngine.detectPasteConflicts(cb.files, targetDir)
            }
            if (check.hasConflicts) {
                pendingPasteConflicts = PendingPasteRequest(cb, targetDir, check)
            } else {
                runPaste(cb, targetDir, ConflictStrategy.OVERWRITE)
            }
        }
    }

    fun deleteSelected(permanent: Boolean) {
        val targets = selectedFiles
        if (targets.isEmpty()) return
        selectedPaths = emptySet()
        val label = if (permanent) "永久删除" else "移入回收站"
        DesktopTaskManager.launchTask(
            title = "$label ${targets.size} 个项目",
            initialDetail = targets.first().name,
            successTitle = if (permanent) "删除成功" else "已移至系统回收站",
            errorTitle = "删除失败",
            successMessage = { n ->
                if (permanent) "已永久删除 $n 个项目" else "已将 $n 个项目移至 Windows 系统回收站"
            },
            onCompleted = { refreshNonce++ }
        ) { onProgress ->
            FileOperationsEngine.deleteItems(targets, permanent, onProgress)
        }
    }

    fun executeExtract(
        file: File,
        dest: File,
        pwd: String,
        cp: Int,
        strategy: ConflictStrategy,
        openDialogOnFailure: Boolean
    ) {
        DesktopTaskManager.launchTask(
            title = "解压 ${file.name}",
            initialDetail = "输出到 ${dest.name}",
            successTitle = "解压成功",
            errorTitle = "解压失败",
            successMessage = { stats ->
                buildString {
                    append("已解压到：${dest.absolutePath}")
                    val extras = buildList {
                        if (stats.renamedCount > 0) add("重命名 ${stats.renamedCount} 项")
                        if (stats.skippedCount > 0) add("跳过 ${stats.skippedCount} 项")
                    }
                    if (extras.isNotEmpty()) append("（${extras.joinToString("，")}）")
                }
            },
            successActionLabel = "打开输出目录",
            successAction = { DesktopHelpers.revealInExplorer(dest) },
            onCompleted = { res ->
                refreshNonce++
                if (res.isFailure && openDialogOnFailure) {
                    // Open full extract dialog so user can enter password or choose codepage
                    extractTargetFile = file
                }
            }
        ) { onProgress ->
            ArchiveEngine.extractArchiveWithStrategy(file, dest, pwd, cp, strategy, onProgress)
        }
    }

    fun initiateExtract(
        file: File,
        dest: File,
        pwd: String,
        cp: Int,
        openDialogOnFailure: Boolean
    ) {
        scope.launch {
            val conflicts = withContext(Dispatchers.IO) {
                ArchiveEngine.detectExtractConflicts(file, dest, pwd, cp)
            }
            if (conflicts.hasConflicts) {
                pendingExtractConflict = PendingExtractRequest(
                    archiveFile = file,
                    destDir = dest,
                    password = pwd,
                    codePage = cp,
                    openDialogOnFailure = openDialogOnFailure,
                    conflicts = conflicts
                )
            } else {
                executeExtract(file, dest, pwd, cp, ConflictStrategy.OVERWRITE, openDialogOnFailure)
            }
        }
    }

    fun runQuickExtract(file: File, toSubfolder: Boolean) {
        val dest = if (toSubfolder) ArchiveEngine.resolveExtractSubfolderDir(file, file.parentFile ?: currentDir)
        else (file.parentFile ?: currentDir)
        val pwd = if (AppSettingsStore.isRememberDecompressPassword()) AppSettingsStore.getSavedDecompressPassword() else ""
        initiateExtract(file, dest, pwd, 0, openDialogOnFailure = true)
    }

    fun runBinaryCorrectionScan(targets: List<File>) {
        DesktopTaskManager.launchTask(
            title = "二进制真伪分卷与魔数诊断",
            initialDetail = "扫描 ${targets.size} 个文件...",
            refreshFilesOnSuccess = false,
            successTitle = "魔数扫描完成",
            errorTitle = "扫描失败",
            successMessage = { plan ->
                if (plan.isEmpty()) "所选文件格式后缀均准确，无需纠错"
                else "发现 ${plan.size} 个可纠错文件，请在预览窗口确认"
            },
            onCompleted = { res ->
                val plan = res.getOrNull().orEmpty()
                if (plan.isNotEmpty()) batchCorrectionPlan = plan
            }
        ) { onProgress ->
            onProgress(0.25f, "正在读取文件二进制头部与分卷链...")
            val plan = ArchiveEngine.planBatchCorrection(targets)
            onProgress(1f, "诊断完成")
            plan
        }
    }

    Row(
        modifier = Modifier
            .fillMaxSize()
            .focusRequester(focusRequester)
            .focusable()
            .onPreviewKeyEvent { ev ->
                if (ev.type != KeyEventType.KeyDown || editingPath) return@onPreviewKeyEvent false
                val ctrl = ev.isCtrlPressed
                val shift = ev.isShiftPressed
                when {
                    ctrl && shift && ev.key == Key.N -> {
                        showNewFolderDialog = true
                        true
                    }
                    ctrl && ev.key == Key.A -> {
                        selectedPaths = files.map { it.absolutePath }.toSet()
                        true
                    }
                    ctrl && ev.key == Key.C && selectedFiles.isNotEmpty() -> {
                        clipboard = FileClipboard(selectedFiles, isCut = false)
                        onShowMessage("已复制 ${selectedFiles.size} 项")
                        true
                    }
                    ctrl && ev.key == Key.X && selectedFiles.isNotEmpty() -> {
                        clipboard = FileClipboard(selectedFiles, isCut = true)
                        onShowMessage("已剪切 ${selectedFiles.size} 项")
                        true
                    }
                    ctrl && ev.key == Key.V && clipboard != null -> {
                        initiatePaste()
                        true
                    }
                    ctrl && ev.key == Key.Z -> {
                        scope.launch {
                            val msg = withContext(Dispatchers.IO) { DesktopUndoManager.undoLast() }
                            refreshNonce++
                            onShowMessage(msg ?: "没有可撤销的操作")
                        }
                        true
                    }
                    ev.key == Key.F2 && selectedFiles.size == 1 -> {
                        renameTargetFile = selectedFiles.first()
                        true
                    }
                    ev.key == Key.F5 -> {
                        refreshNonce++
                        true
                    }
                    ev.key == Key.Delete && selectedFiles.isNotEmpty() -> {
                        deleteSelected(permanent = shift)
                        true
                    }
                    ev.key == Key.Backspace -> {
                        navigateBack()
                        true
                    }
                    ev.key == Key.DirectionDown -> {
                        moveSelectionBy(if (isGridView) 4 else 1, extendShift = shift)
                        true
                    }
                    ev.key == Key.DirectionUp -> {
                        moveSelectionBy(if (isGridView) -4 else -1, extendShift = shift)
                        true
                    }
                    ev.key == Key.DirectionRight && isGridView -> {
                        moveSelectionBy(1, extendShift = shift)
                        true
                    }
                    ev.key == Key.DirectionLeft && isGridView -> {
                        moveSelectionBy(-1, extendShift = shift)
                        true
                    }
                    ev.key == Key.PageDown -> {
                        moveSelectionBy(10, extendShift = shift)
                        true
                    }
                    ev.key == Key.PageUp -> {
                        moveSelectionBy(-10, extendShift = shift)
                        true
                    }
                    ev.key == Key.MoveHome -> {
                        jumpSelectionTo(0)
                        true
                    }
                    ev.key == Key.MoveEnd -> {
                        jumpSelectionTo(files.lastIndex)
                        true
                    }
                    (ev.key == Key.Enter || ev.key == Key.NumPadEnter) && selectedFiles.size == 1 -> {
                        openFileItem(selectedFiles.first())
                        true
                    }
                    ev.key == Key.Escape -> {
                        selectedPaths = emptySet()
                        true
                    }
                    else -> false
                }
            },
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Left Windows Quick Access & Drives Panel
        LiquidGlassCard(
            modifier = Modifier.width(210.dp).fillMaxHeight(),
            cornerRadius = 20.dp
        ) {
            Box(Modifier.fillMaxSize()) {
                Column(Modifier.fillMaxSize().verticalScroll(sidebarScroll).padding(start = 12.dp, top = 12.dp, bottom = 12.dp, end = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("快速访问", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp))
                quickDirs.forEach { (label, dir) ->
                    val active = currentDir.absolutePath.equals(dir.absolutePath, ignoreCase = true)
                    SidebarNavItem(
                        label = label,
                        icon = when (label) {
                            "桌面" -> Icons.Default.DesktopWindows
                            "下载" -> Icons.Default.Download
                            "文档" -> Icons.Default.Description
                            "图片" -> Icons.Default.Image
                            "视频" -> Icons.Default.Movie
                            "音乐" -> Icons.Default.MusicNote
                            else -> Icons.Default.Home
                        },
                        selected = active,
                        onClick = { navigateTo(dir) }
                    )
                }

                SidebarNavItem(
                    label = "最近修改文件",
                    icon = Icons.Default.History,
                    selected = false,
                    onClick = { showRecentDialog = true }
                )


                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                Text("磁盘驱动器", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp))
                drives.forEach { drive ->
                    val freeGb = drive.usableSpace / (1024.0 * 1024.0 * 1024.0)
                    val totalGb = drive.totalSpace / (1024.0 * 1024.0 * 1024.0)
                    val label = if (totalGb > 0.1) "${drive.absolutePath} (${"%.0f".format(freeGb)}G 可用)" else drive.absolutePath
                    SidebarNavItem(
                        label = label,
                        icon = Icons.Default.Storage,
                        selected = currentDir.absolutePath.equals(drive.absolutePath, ignoreCase = true),
                        onClick = { navigateTo(drive) }
                    )
                }

                if (favorites.isNotEmpty()) {
                    HorizontalDivider(Modifier.padding(vertical = 8.dp))
                    Text("收藏夹", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp))
                    favorites.forEach { favPath ->
                        val f = File(favPath)
                        SidebarNavItem(
                            label = f.name.ifBlank { favPath },
                            icon = Icons.Default.Star,
                            selected = currentDir.absolutePath.equals(f.absolutePath, ignoreCase = true),
                            onClick = { navigateTo(f) }
                        )
                    }
                }
                }
                LiquidVerticalScrollbar(sidebarScroll)
            }
        }

        // Main File Explorer Glass Area
        Box(Modifier.weight(1f).fillMaxHeight()) {
            LiquidGlassCard(Modifier.fillMaxSize(), cornerRadius = 20.dp) {
                Column(Modifier.fillMaxSize().padding(14.dp)) {
                    // Top Toolbar Row
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        IconButton(onClick = { navigateBack() }, modifier = Modifier.size(36.dp)) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回")
                        }
                        IconButton(onClick = { currentDir.parentFile?.let { navigateTo(it) } }, modifier = Modifier.size(36.dp)) {
                            Icon(Icons.Default.ArrowUpward, "上级目录")
                        }
                        IconButton(onClick = { refreshNonce++ }, modifier = Modifier.size(36.dp)) {
                            Icon(Icons.Default.Refresh, "刷新 (F5)")
                        }

                        // Breadcrumbs / Editable Address Bar
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
                            modifier = Modifier.weight(1f).height(40.dp)
                        ) {
                            if (editingPath) {
                                Row(Modifier.fillMaxSize().padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                                    BasicTextFieldCompat(
                                        value = pathInput,
                                        onValueChange = { pathInput = it },
                                        onEnter = { navigateTo(File(pathInput.trim())) },
                                        modifier = Modifier.weight(1f)
                                    )
                                    IconButton(onClick = { navigateTo(File(pathInput.trim())) }, modifier = Modifier.size(28.dp)) {
                                        Icon(Icons.Default.Check, "跳转", modifier = Modifier.size(16.dp))
                                    }
                                    IconButton(onClick = { editingPath = false; pathInput = currentDir.absolutePath }, modifier = Modifier.size(28.dp)) {
                                        Icon(Icons.Default.Close, "取消", modifier = Modifier.size(16.dp))
                                    }
                                }
                            } else {
                                Row(
                                    modifier = Modifier.fillMaxSize().clickable { editingPath = true; pathInput = currentDir.absolutePath }.padding(horizontal = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    val crumbs = remember(currentDir) {
                                        val list = mutableListOf<File>()
                                        var p: File? = currentDir
                                        while (p != null) {
                                            list.add(p)
                                            p = p.parentFile
                                        }
                                        list.reversed()
                                    }
                                    Row(
                                        modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        crumbs.forEachIndexed { idx, seg ->
                                            if (idx > 0) Text(" › ", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
                                            Text(
                                                text = seg.name.ifBlank { seg.absolutePath },
                                                fontSize = 13.sp,
                                                fontWeight = if (idx == crumbs.lastIndex) FontWeight.Bold else FontWeight.Normal,
                                                color = if (idx == crumbs.lastIndex) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(6.dp))
                                                    .clickable { navigateTo(seg) }
                                                    .padding(horizontal = 4.dp, vertical = 2.dp)
                                            )
                                        }
                                    }
                                    IconButton(onClick = { editingPath = true; pathInput = currentDir.absolutePath }, modifier = Modifier.size(28.dp)) {
                                        Icon(Icons.Default.Edit, "输入路径", modifier = Modifier.size(15.dp))
                                    }
                                }
                            }
                        }

                        // Favorite star
                        val isFav = favorites.any { it.equals(currentDir.absolutePath, ignoreCase = true) }
                        IconButton(onClick = {
                            favorites = AppSettingsStore.toggleFavorite(currentDir.absolutePath)
                            onShowMessage(if (!isFav) "已添加到收藏夹" else "已取消收藏")
                        }, modifier = Modifier.size(36.dp)) {
                            Icon(if (isFav) Icons.Default.Star else Icons.Default.StarBorder, "收藏目录", tint = if (isFav) Color(0xFFF59E0B) else MaterialTheme.colorScheme.onSurfaceVariant)
                        }

                        // Undo button
                        IconButton(
                            onClick = {
                                scope.launch {
                                    val msg = withContext(Dispatchers.IO) { DesktopUndoManager.undoLast() }
                                    refreshNonce++
                                    onShowMessage(msg ?: "没有可撤销的操作")
                                }
                            },
                            modifier = Modifier.size(36.dp)
                        ) {
                            Icon(Icons.AutoMirrored.Filled.Undo, "撤销 (Ctrl+Z)")
                        }

                        // New folder
                        IconButton(onClick = { showNewFolderDialog = true }, modifier = Modifier.size(36.dp)) {
                            Icon(Icons.Default.CreateNewFolder, "新建文件夹")
                        }
                    }

                    Spacer(Modifier.height(8.dp))

                    // Second Toolbar Row: Search + Quick Actions + Sort + Grid/List + Hidden
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                            border = BorderStroke(
                                1.dp,
                                if (searchQuery.isNotEmpty()) MaterialTheme.colorScheme.primary.copy(alpha = 0.7f)
                                else MaterialTheme.colorScheme.outlineVariant
                            ),
                            modifier = Modifier.width(250.dp).height(38.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxSize().padding(horizontal = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    Icons.Default.Search,
                                    contentDescription = "过滤",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(Modifier.width(6.dp))
                                Box(
                                    modifier = Modifier.weight(1f),
                                    contentAlignment = Alignment.CenterStart
                                ) {
                                    if (searchQuery.isEmpty()) {
                                        Text(
                                            "过滤当前目录文件...",
                                            fontSize = 13.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    BasicTextField(
                                        value = searchQuery,
                                        onValueChange = { searchQuery = it },
                                        singleLine = true,
                                        textStyle = LocalTextStyle.current.copy(
                                            fontSize = 13.sp,
                                            color = MaterialTheme.colorScheme.onSurface
                                        ),
                                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                                if (searchQuery.isNotEmpty()) {
                                    IconButton(
                                        onClick = { searchQuery = "" },
                                        modifier = Modifier.size(24.dp)
                                    ) {
                                        Icon(Icons.Default.Close, "清空", modifier = Modifier.size(14.dp))
                                    }
                                }
                            }
                        }

                        if (clipboard != null) {
                            FilledTonalButton(onClick = { initiatePaste() }) {
                                Icon(Icons.Default.ContentPaste, null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("粘贴 (${clipboard!!.files.size})", fontSize = 12.sp)
                            }
                        }

                        OutlinedButton(onClick = { runBinaryCorrectionScan(if (selectedFiles.isNotEmpty()) selectedFiles else files) }) {
                            Icon(Icons.Default.AutoFixHigh, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("真伪分卷/后缀纠错", fontSize = 12.sp)
                        }

                        Spacer(Modifier.weight(1f))

                        // Sort dropdown
                        Box {
                            OutlinedButton(onClick = { sortMenuOpen = true }) {
                                Icon(Icons.AutoMirrored.Filled.Sort, null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("${sortField.label} ${if (sortAsc) "↑" else "↓"}", fontSize = 12.sp)
                            }
                            LiquidGlassContextMenu(
                                expanded = sortMenuOpen,
                                onDismissRequest = { sortMenuOpen = false },
                                offset = DpOffset(0.dp, 40.dp),
                                headerTitle = "排序与显示",
                                headerIcon = Icons.AutoMirrored.Filled.Sort,
                                minWidth = 200.dp,
                                maxWidth = 236.dp
                            ) {
                                FileSortField.entries.forEach { sf ->
                                    val isCurrent = sortField == sf
                                    LiquidGlassContextMenuItem(
                                        text = sf.label,
                                        icon = when (sf) {
                                            FileSortField.NAME -> Icons.Default.SortByAlpha
                                            FileSortField.SIZE -> Icons.Default.DataUsage
                                            FileSortField.DATE -> Icons.Default.Schedule
                                            FileSortField.TYPE -> Icons.Default.Category
                                        },
                                        shortcut = if (isCurrent) (if (sortAsc) "升序 ↑" else "降序 ↓") else null,
                                        selected = isCurrent,
                                        onClick = {
                                            if (sortField == sf) sortAsc = !sortAsc else { sortField = sf; sortAsc = true }
                                            sortMenuOpen = false
                                        }
                                    )
                                }
                                LiquidGlassMenuDivider()
                                LiquidGlassContextMenuItem(
                                    text = if (showHidden) "隐藏隐藏文件" else "显示隐藏文件",
                                    icon = if (showHidden) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                    selected = showHidden,
                                    onClick = {
                                        showHidden = !showHidden
                                        AppSettingsStore.setShowHidden(showHidden)
                                        sortMenuOpen = false
                                    }
                                )
                            }
                        }

                        IconButton(onClick = {
                            isGridView = !isGridView
                            AppSettingsStore.setGridView(isGridView)
                        }) {
                            Icon(if (isGridView) Icons.AutoMirrored.Filled.ViewList else Icons.Default.GridView, "切换视图")
                        }
                    }

                    Spacer(Modifier.height(8.dp))

                    // Multi-file Checkbox Selection Bar (Single / Multi / All / Invert)
                    if (files.isNotEmpty()) {
                        val allSelected = selectedPaths.size == files.size
                        val someSelected = selectedPaths.isNotEmpty() && !allSelected
                        val triState = when {
                            allSelected -> ToggleableState.On
                            someSelected -> ToggleableState.Indeterminate
                            else -> ToggleableState.Off
                        }
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (selectedPaths.isNotEmpty()) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
                            else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                            modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState())
                                    .padding(horizontal = 8.dp, vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                TriStateCheckbox(
                                    state = triState,
                                    onClick = {
                                        selectedPaths = if (allSelected) emptySet()
                                        else files.map { it.absolutePath }.toSet()
                                    },
                                    modifier = Modifier.size(32.dp)
                                )
                                TextButton(
                                    onClick = {
                                        selectedPaths = if (allSelected) emptySet()
                                        else files.map { it.absolutePath }.toSet()
                                    },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                                ) {
                                    Text(if (allSelected) "取消全选" else "全选 (${files.size})", fontSize = 12.sp)
                                }
                                TextButton(
                                    onClick = {
                                        val all = files.map { it.absolutePath }.toSet()
                                        selectedPaths = all - selectedPaths
                                    },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                                ) {
                                    Text("反选", fontSize = 12.sp)
                                }
                                if (selectedPaths.isNotEmpty()) {
                                    TextButton(
                                        onClick = { selectedPaths = emptySet() },
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                                    ) {
                                        Text("清空选择", fontSize = 12.sp)
                                    }
                                }
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = if (selectedPaths.isNotEmpty()) "已勾选 ${selectedPaths.size} / ${files.size} 项"
                                    else "勾选复选框可单选、多选或全选文件",
                                    fontSize = 11.sp,
                                    color = if (selectedPaths.isNotEmpty()) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontWeight = if (selectedPaths.isNotEmpty()) FontWeight.SemiBold else FontWeight.Normal
                                )
                            }
                        }
                    }

                    // File list or grid with Windows desktop marquee box-selection & blank-space right-click menu
                    val selectedArchives = remember(selectedFiles) {
                        selectedFiles.filter { !it.isDirectory && ArchiveEngine.isArchiveOrSplitFile(it) }
                    }
                    val marqueePrimaryColor = MaterialTheme.colorScheme.primary
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .onGloballyPositioned { viewportCoords = it }
                            .pointerInput(currentDir, isGridView, files) {
                                val scrollbarGuardPx = 18.dp.toPx()
                                awaitPointerEventScope {
                                    while (true) {
                                        val downEv = awaitPointerEvent(PointerEventPass.Initial)
                                        if (downEv.type != PointerEventType.Press || !downEv.buttons.isPrimaryPressed) continue
                                        val firstChange = downEv.changes.firstOrNull() ?: continue
                                        if (firstChange.isConsumed) continue
                                        // Never steal touch scrolling/tapping for rubber-band marquee
                                        if (firstChange.type == PointerType.Touch) continue
                                        val downPos = firstChange.position
                                        if (downPos.x >= size.width - scrollbarGuardPx) continue

                                        val ctrlHeld = downEv.keyboardModifiers.isCtrlPressed
                                        val shiftHeld = downEv.keyboardModifiers.isShiftPressed
                                        val initialSel = latestSelectedPaths
                                        val startedOnItem = itemBounds.values.any { rect ->
                                            rect.width > 1f && rect.height > 1f && rect.contains(downPos)
                                        }
                                        // Windows Explorer parity: marquee box-selection ONLY starts on blank space.
                                        // Never intercept presses on file/folder items so mouse jitter or touchscreen
                                        // finger roll during double-tap never swallows double-click or checks items.
                                        if (startedOnItem) continue
                                        // Single-clicking blank space immediately clears selection
                                        if (!ctrlHeld && !shiftHeld) {
                                            if (selectedPaths.isNotEmpty()) {
                                                selectedPaths = emptySet()
                                                lastClickedIndex = -1
                                            }
                                            runCatching { focusRequester.requestFocus() }
                                        }
                                        var dragging = false
                                        val marqueeSlopPx = 10.dp.toPx()
                                        val marqueeSlopSq = marqueeSlopPx * marqueeSlopPx

                                        while (true) {
                                            val ev = awaitPointerEvent(PointerEventPass.Initial)
                                            val ch = ev.changes.firstOrNull() ?: break
                                            if (ev.type == PointerEventType.Move && ev.buttons.isPrimaryPressed) {
                                                val pos = ch.position
                                                if (!dragging) {
                                                    val dx = pos.x - downPos.x
                                                    val dy = pos.y - downPos.y
                                                    if (dx * dx + dy * dy >= marqueeSlopSq) {
                                                        dragging = true
                                                    }
                                                }
                                                if (dragging) {
                                                    ch.consume()
                                                    marqueeStart = downPos
                                                    marqueeCurrent = pos
                                                    val selRect = Rect(
                                                        left = minOf(downPos.x, pos.x),
                                                        top = minOf(downPos.y, pos.y),
                                                        right = maxOf(downPos.x, pos.x),
                                                        bottom = maxOf(downPos.y, pos.y)
                                                    )
                                                    val hits = itemBounds.entries
                                                        .asSequence()
                                                        .filter { it.value.width > 1f && it.value.height > 1f && it.value.overlaps(selRect) }
                                                        .map { it.key }
                                                        .toSet()
                                                    selectedPaths = if (ctrlHeld) (initialSel + hits) else hits
                                                }
                                            } else if (ev.type == PointerEventType.Release || !ev.buttons.isPrimaryPressed) {
                                                if (dragging) {
                                                    ch.consume()
                                                    marqueeStart = null
                                                    marqueeCurrent = null
                                                } else if (!startedOnItem && !ctrlHeld && !shiftHeld) {
                                                    selectedPaths = emptySet()
                                                    lastClickedIndex = -1
                                                    runCatching { focusRequester.requestFocus() }
                                                }
                                                break
                                            }
                                        }
                                    }
                                }
                            }
                            .onPointerEvent(PointerEventType.Press, PointerEventPass.Main) { ev ->
                                if (ev.changes.any { it.isConsumed }) return@onPointerEvent
                                if (ev.buttons.isSecondaryPressed) {
                                    ev.changes.forEach { it.consume() }
                                    if (selectedPaths.isNotEmpty()) {
                                        selectedPaths = emptySet()
                                        lastClickedIndex = -1
                                    }
                                    val pos = ev.changes.first().position
                                    blankMenuOffset = with(density) { DpOffset(pos.x.toDp(), pos.y.toDp()) }
                                    blankMenuExpanded = true
                                }
                            }
                    ) {
                        if (files.isEmpty()) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Icon(Icons.Default.FolderOpen, null, modifier = Modifier.size(48.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f))
                                    Text("当前目录为空（右键空白处可新建文件夹，或直接拖入文件）", color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        } else if (isGridView) {
                            LazyVerticalGrid(
                                state = gridState,
                                columns = GridCells.Adaptive(minSize = 148.dp),
                                modifier = Modifier.fillMaxSize().padding(end = 12.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                                contentPadding = PaddingValues(start = 2.dp, end = 6.dp, top = 2.dp, bottom = if (selectedFiles.isNotEmpty()) 112.dp else 96.dp)
                            ) {
                                itemsIndexed(files, key = { _, f -> f.absolutePath }) { idx, file ->
                                    val effectiveTargets = if (file.absolutePath in selectedPaths) selectedFiles else listOf(file)
                                    val effectiveArchives = effectiveTargets.filter { !it.isDirectory && ArchiveEngine.isArchiveOrSplitFile(it) }
                                    DisposableEffect(file.absolutePath) {
                                        onDispose { itemBounds.remove(file.absolutePath) }
                                    }
                                    FileItemContainer(
                                        file = file,
                                        isSelected = file.absolutePath in selectedPaths,
                                        selectedTargetCount = effectiveTargets.size,
                                        isRecentViewed = file.absolutePath in highlightsByPath,
                                        isGrid = true,
                                        hasBatchArchives = effectiveArchives.isNotEmpty(),
                                        batchArchiveCount = effectiveArchives.size,
                                        onReportBounds = { coords ->
                                            val vc = viewportCoords
                                            if (vc != null && vc.isAttached && coords.isAttached) {
                                                val box = vc.localBoundingBoxOf(coords, clipBounds = true)
                                                if (box.width > 1f && box.height > 1f) {
                                                    itemBounds[file.absolutePath] = box
                                                } else {
                                                    itemBounds.remove(file.absolutePath)
                                                }
                                            }
                                        },
                                        onToggleCheck = {
                                            focusRequester.requestFocus()
                                            val p = file.absolutePath
                                            selectedPaths = if (p in selectedPaths) selectedPaths - p else selectedPaths + p
                                            lastClickedIndex = idx
                                        },
                                        onSelect = { ctrl, shift ->
                                            focusRequester.requestFocus()
                                            selectedPaths = computeNextSelection(files, selectedPaths, idx, lastClickedIndex, ctrl, shift)
                                            lastClickedIndex = idx
                                        },
                                        onEnsureContextSelection = {
                                            focusRequester.requestFocus()
                                            if (file.absolutePath !in selectedPaths) {
                                                selectedPaths = setOf(file.absolutePath)
                                                lastClickedIndex = idx
                                            }
                                        },
                                        onDoubleClick = {
                                            if (selectedPaths.size == 1 && file.absolutePath in selectedPaths) {
                                                selectedPaths = emptySet()
                                            }
                                            openFileItem(file)
                                        },
                                        onCompress = {
                                            if (file.absolutePath !in selectedPaths) selectedPaths = setOf(file.absolutePath)
                                            showCompressDialog = true
                                        },
                                        onBatchCompress = {
                                            if (file.absolutePath !in selectedPaths) selectedPaths = setOf(file.absolutePath)
                                            showBatchCompressDialog = true
                                        },
                                        onBatchDecompress = {
                                            if (effectiveArchives.isNotEmpty()) {
                                                batchDecompressTargets = effectiveArchives
                                            }
                                        },
                                        onRename = { renameTargetFile = file },
                                        onCopy = {
                                            clipboard = FileClipboard(effectiveTargets, isCut = false)
                                            onShowMessage("已复制 ${effectiveTargets.size} 项")
                                        },
                                        onCut = {
                                            clipboard = FileClipboard(effectiveTargets, isCut = true)
                                            onShowMessage("已剪切 ${effectiveTargets.size} 项")
                                        },
                                        onDelete = {
                                            if (file.absolutePath !in selectedPaths) selectedPaths = setOf(file.absolutePath)
                                            deleteSelected(permanent = false)
                                        },
                                        onSendToTool = { tool ->
                                            onSendToTool(tool, effectiveTargets)
                                        },
                                        onProperties = { propertiesFile = file },
                                        onHexView = { largeViewerFile = file }
                                    )
                                }
                            }
                            LiquidVerticalScrollbar(gridState)
                        } else {
                            LazyColumn(
                                state = listState,
                                modifier = Modifier.fillMaxSize().padding(end = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                                contentPadding = PaddingValues(start = 2.dp, end = 6.dp, top = 2.dp, bottom = if (selectedFiles.isNotEmpty()) 112.dp else 96.dp)
                            ) {
                                itemsIndexed(files, key = { _, f -> f.absolutePath }) { idx, file ->
                                    val effectiveTargets = if (file.absolutePath in selectedPaths) selectedFiles else listOf(file)
                                    val effectiveArchives = effectiveTargets.filter { !it.isDirectory && ArchiveEngine.isArchiveOrSplitFile(it) }
                                    DisposableEffect(file.absolutePath) {
                                        onDispose { itemBounds.remove(file.absolutePath) }
                                    }
                                    FileItemContainer(
                                        file = file,
                                        isSelected = file.absolutePath in selectedPaths,
                                        selectedTargetCount = effectiveTargets.size,
                                        isRecentViewed = file.absolutePath in highlightsByPath,
                                        isGrid = false,
                                        hasBatchArchives = effectiveArchives.isNotEmpty(),
                                        batchArchiveCount = effectiveArchives.size,
                                        onReportBounds = { coords ->
                                            val vc = viewportCoords
                                            if (vc != null && vc.isAttached && coords.isAttached) {
                                                val box = vc.localBoundingBoxOf(coords, clipBounds = true)
                                                if (box.width > 1f && box.height > 1f) {
                                                    itemBounds[file.absolutePath] = box
                                                } else {
                                                    itemBounds.remove(file.absolutePath)
                                                }
                                            }
                                        },
                                        onToggleCheck = {
                                            focusRequester.requestFocus()
                                            val p = file.absolutePath
                                            selectedPaths = if (p in selectedPaths) selectedPaths - p else selectedPaths + p
                                            lastClickedIndex = idx
                                        },
                                        onSelect = { ctrl, shift ->
                                            focusRequester.requestFocus()
                                            selectedPaths = computeNextSelection(files, selectedPaths, idx, lastClickedIndex, ctrl, shift)
                                            lastClickedIndex = idx
                                        },
                                        onEnsureContextSelection = {
                                            focusRequester.requestFocus()
                                            if (file.absolutePath !in selectedPaths) {
                                                selectedPaths = setOf(file.absolutePath)
                                                lastClickedIndex = idx
                                            }
                                        },
                                        onDoubleClick = {
                                            if (selectedPaths.size == 1 && file.absolutePath in selectedPaths) {
                                                selectedPaths = emptySet()
                                            }
                                            openFileItem(file)
                                        },
                                        onCompress = {
                                            if (file.absolutePath !in selectedPaths) selectedPaths = setOf(file.absolutePath)
                                            showCompressDialog = true
                                        },
                                        onBatchCompress = {
                                            if (file.absolutePath !in selectedPaths) selectedPaths = setOf(file.absolutePath)
                                            showBatchCompressDialog = true
                                        },
                                        onBatchDecompress = {
                                            if (effectiveArchives.isNotEmpty()) {
                                                batchDecompressTargets = effectiveArchives
                                            }
                                        },
                                        onRename = { renameTargetFile = file },
                                        onCopy = {
                                            clipboard = FileClipboard(effectiveTargets, isCut = false)
                                            onShowMessage("已复制 ${effectiveTargets.size} 项")
                                        },
                                        onCut = {
                                            clipboard = FileClipboard(effectiveTargets, isCut = true)
                                            onShowMessage("已剪切 ${effectiveTargets.size} 项")
                                        },
                                        onDelete = {
                                            if (file.absolutePath !in selectedPaths) selectedPaths = setOf(file.absolutePath)
                                            deleteSelected(permanent = false)
                                        },
                                        onSendToTool = { tool ->
                                            onSendToTool(tool, effectiveTargets)
                                        },
                                        onProperties = { propertiesFile = file },
                                        onHexView = { largeViewerFile = file }
                                    )
                                }
                            }
                            LiquidVerticalScrollbar(listState)
                        }

                        // Translucent Windows-style Marquee Rubber-Band Selection Overlay
                        val mStart = marqueeStart
                        val mCurr = marqueeCurrent
                        if (mStart != null && mCurr != null) {
                            Canvas(modifier = Modifier.fillMaxSize()) {
                                val left = minOf(mStart.x, mCurr.x)
                                val top = minOf(mStart.y, mCurr.y)
                                val w = kotlin.math.abs(mCurr.x - mStart.x)
                                val h = kotlin.math.abs(mCurr.y - mStart.y)
                                if (w > 1f || h > 1f) {
                                    drawRect(
                                        color = marqueePrimaryColor.copy(alpha = 0.16f),
                                        topLeft = Offset(left, top),
                                        size = Size(w, h)
                                    )
                                    drawRect(
                                        color = marqueePrimaryColor.copy(alpha = 0.85f),
                                        topLeft = Offset(left, top),
                                        size = Size(w, h),
                                        style = Stroke(width = 1.4.dp.toPx())
                                    )
                                }
                            }
                        }

                        // LiquidGlass Empty-Space Right-Click Context Menu (Windows Explorer ergonomics)
                        LiquidGlassContextMenu(
                            expanded = blankMenuExpanded,
                            onDismissRequest = { blankMenuExpanded = false },
                            offset = blankMenuOffset,
                            headerTitle = currentDir.name.ifBlank { currentDir.absolutePath },
                            headerSubtitle = "空白处快捷操作",
                            headerIcon = Icons.Default.FolderOpen,
                            minWidth = 232.dp,
                            maxWidth = 282.dp
                        ) {
                            LiquidGlassContextMenuItem(
                                text = "新建文件夹",
                                icon = Icons.Default.CreateNewFolder,
                                shortcut = "Ctrl+Shift+N",
                                tint = MaterialTheme.colorScheme.primary,
                                onClick = { blankMenuExpanded = false; showNewFolderDialog = true }
                            )
                            if (clipboard != null) {
                                LiquidGlassContextMenuItem(
                                    text = "粘贴 (${clipboard!!.files.size} 项)",
                                    icon = Icons.Default.ContentPaste,
                                    shortcut = "Ctrl+V",
                                    tint = MaterialTheme.colorScheme.secondary,
                                    onClick = { blankMenuExpanded = false; initiatePaste() }
                                )
                            }
                            LiquidGlassMenuDivider()
                            LiquidGlassContextMenuItem(
                                text = "刷新当前目录",
                                icon = Icons.Default.Refresh,
                                shortcut = "F5",
                                onClick = { blankMenuExpanded = false; refreshNonce++ }
                            )
                            if (files.isNotEmpty()) {
                                LiquidGlassContextMenuItem(
                                    text = "全选所有项",
                                    icon = Icons.Default.SelectAll,
                                    shortcut = "Ctrl+A",
                                    onClick = {
                                        blankMenuExpanded = false
                                        selectedPaths = files.map { it.absolutePath }.toSet()
                                    }
                                )
                            }
                            LiquidGlassMenuDivider()
                            LiquidGlassContextMenuItem(
                                text = if (isGridView) "切换为列表视图" else "切换为网格视图",
                                icon = if (isGridView) Icons.AutoMirrored.Filled.ViewList else Icons.Default.GridView,
                                onClick = {
                                    blankMenuExpanded = false
                                    isGridView = !isGridView
                                    AppSettingsStore.setGridView(isGridView)
                                }
                            )
                            LiquidGlassContextMenuItem(
                                text = if (showHidden) "隐藏系统/隐藏文件" else "显示隐藏文件",
                                icon = if (showHidden) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                selected = showHidden,
                                onClick = {
                                    blankMenuExpanded = false
                                    showHidden = !showHidden
                                    AppSettingsStore.setShowHidden(showHidden)
                                }
                            )
                            LiquidGlassMenuDivider()
                            LiquidGlassContextMenuItem(
                                text = "在资源管理器中打开",
                                icon = Icons.Default.OpenInNew,
                                onClick = { blankMenuExpanded = false; DesktopHelpers.revealInExplorer(currentDir) }
                            )
                        }
                    }

                    // Status Footer (clicking blank footer area also clears selection like Windows Explorer)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 6.dp)
                            .onPointerEvent(PointerEventType.Press) { ev ->
                                if (ev.buttons.isPrimaryPressed && selectedPaths.isNotEmpty()) {
                                    selectedPaths = emptySet()
                                    lastClickedIndex = -1
                                }
                            },
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "共 ${files.size} 项${if (selectedFiles.isNotEmpty()) "  ·  已选 ${selectedFiles.size} 项" else ""}",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            "单击空白取消选择 · 拖拽框选 · 空白右键新建 · Ctrl/Shift 多选 · 支持拖入",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f)
                        )
                    }
                }
            }

            // Floating Android-style LiquidGlass Batch Selection Toolbar
            if (selectedFiles.isNotEmpty()) {
                val selectedArchives = remember(selectedFiles) {
                    selectedFiles.filter { !it.isDirectory && ArchiveEngine.isArchiveOrSplitFile(it) }
                }
                LiquidGlassCapsule(
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 26.dp),
                    cornerRadius = 24.dp
                ) {
                    Row(
                        modifier = Modifier
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 14.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text("已选 ${selectedFiles.size} 项", fontWeight = FontWeight.Bold, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(horizontal = 6.dp))
                        TextButton(onClick = { showCompressDialog = true }) {
                            Icon(Icons.Default.FolderZip, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("压缩/分卷", fontSize = 12.sp)
                        }
                        TextButton(onClick = { showBatchCompressDialog = true }) {
                            Icon(Icons.Default.Archive, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("批量压缩", fontSize = 12.sp)
                        }
                        if (selectedArchives.isNotEmpty()) {
                            TextButton(onClick = { batchDecompressTargets = selectedArchives }) {
                                Icon(Icons.Default.Unarchive, null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("批量解压 (${selectedArchives.size})", fontSize = 12.sp)
                            }
                        }
                        TextButton(onClick = {
                            clipboard = FileClipboard(selectedFiles, isCut = false)
                            onShowMessage("已复制 ${selectedFiles.size} 项")
                        }) { Text("复制", fontSize = 12.sp) }
                        TextButton(onClick = {
                            clipboard = FileClipboard(selectedFiles, isCut = true)
                            onShowMessage("已剪切 ${selectedFiles.size} 项")
                        }) { Text("剪切", fontSize = 12.sp) }
                        TextButton(onClick = { onSendToTool("batch_rename", selectedFiles) }) { Text("批量重命名", fontSize = 12.sp) }
                        TextButton(
                            onClick = { deleteSelected(permanent = false) },
                            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                        ) { Text("删除", fontSize = 12.sp) }
                        IconButton(onClick = { selectedPaths = emptySet() }, modifier = Modifier.size(30.dp)) {
                            Icon(Icons.Default.Close, "取消多选", modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }
        }
    }

    // ---- Dialogs ----
    if (showCompressDialog && selectedFiles.isNotEmpty()) {
        CompressArchiveDialog(
            sourceFiles = selectedFiles,
            defaultDir = currentDir,
            onDismiss = { showCompressDialog = false },
            onConfirm = { req ->
                val sources = selectedFiles.toList()
                showCompressDialog = false
                selectedPaths = emptySet()
                DesktopTaskManager.launchTask(
                    title = "压缩打包 ${req.destFile.name}",
                    initialDetail = "共 ${sources.size} 项 · 格式 ${req.format.uppercase()}",
                    successTitle = "压缩成功",
                    errorTitle = "压缩失败",
                    successMessage = { "已生成压缩包：${req.destFile.name}" },
                    successActionLabel = "打开所在目录",
                    successAction = { DesktopHelpers.revealInExplorer(req.destFile.parentFile ?: currentDir) },
                    onCompleted = { refreshNonce++ }
                ) { onProgress ->
                    ArchiveEngine.compressArchive(
                        sourceFiles = sources,
                        destFile = req.destFile,
                        format = req.format,
                        password = req.password,
                        level = req.level,
                        solid = req.solid,
                        methodAlgo = req.methodAlgo,
                        dictSize = req.dictSize,
                        volumeSizeBytes = req.volumeSizeBytes,
                        zipSplitMode = req.zipSplitMode,
                        zipEnginePreference = req.zipEnginePreference,
                        zipEncryptionMode = req.zipEncryptionMode,
                        onProgress = onProgress
                    )
                }
            }
        )
    }

    if (showBatchCompressDialog && selectedFiles.isNotEmpty()) {
        BatchCompressDialog(
            sourceFiles = selectedFiles,
            defaultDir = currentDir,
            onDismiss = { showBatchCompressDialog = false },
            onCompleted = {
                selectedPaths = emptySet()
                refreshNonce++
            }
        )
    }

    batchDecompressTargets?.let { targets ->
        BatchDecompressDialog(
            archiveFiles = targets,
            targetDir = currentDir,
            onDismiss = { batchDecompressTargets = null },
            onFinished = {
                selectedPaths = emptySet()
                refreshNonce++
            }
        )
    }

    extractTargetFile?.let { target ->
        ExtractArchiveDialog(
            archiveFile = target,
            onDismiss = {
                extractTargetFile = null
                markRecentlyViewed(target.absolutePath)
                scrollFileIntoView(target.absolutePath)
            },
            onExtract = { destDir, pwd, cp ->
                extractTargetFile = null
                markRecentlyViewed(target.absolutePath)
                initiateExtract(target, destDir, pwd, cp, openDialogOnFailure = false)
            }
        )
    }

    formatFixPrompt?.let { prompt ->
        val detectedUpper = prompt.detectedExt.uppercase(Locale.ROOT)
        val titleText = if (prompt.isDisguisedOfficeInArchive) {
            "检测到 Office 文档被改为了压缩包后缀"
        } else {
            "检测到压缩包伪装为 Office 后缀"
        }
        val detectedDesc = if (prompt.isDisguisedOfficeInArchive) {
            ".$detectedUpper（${FileDetector.getOfficeDocumentDisplayLabel(prompt.detectedExt)}）"
        } else {
            ".$detectedUpper 压缩包"
        }
        val bodyText = if (prompt.isDisguisedOfficeInArchive) {
            "经文件头与内部结构深度校验，当前文件「${prompt.file.name}」实际是 $detectedDesc，而非普通压缩包。\n\n建议将后缀修正为「${prompt.suggestedName}」，或直接按 Office 文档临时打开查看（不修改原文件）。"
        } else {
            "经二进制魔数与 ZIP 中央目录结构校验，当前文件「${prompt.file.name}」实际是一个 $detectedDesc，并非真正的 Office 文档。\n\n建议将后缀修正为「${prompt.suggestedName}」，或直接按压缩包打开解压。"
        }
        BouncyGlassDialog(onDismissRequest = { formatFixPrompt = null }, width = 490.dp) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(
                    imageVector = if (prompt.isDisguisedOfficeInArchive) Icons.Default.Description else Icons.Default.AutoFixHigh,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Text(titleText, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.height(12.dp))
            Text(
                text = bodyText,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                lineHeight = 20.sp
            )
            Spacer(Modifier.height(16.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(onClick = { formatFixPrompt = null }) {
                    Text("取消")
                }
                if (prompt.isDisguisedOfficeInArchive) {
                    OutlinedButton(onClick = {
                        val targetFile = prompt.file
                        val realExt = prompt.detectedExt
                        formatFixPrompt = null
                        scope.launch {
                            val ok = withContext(Dispatchers.IO) {
                                DesktopHelpers.openOfficeDocumentWithRealExtension(targetFile, realExt)
                            }
                            if (!ok) {
                                onShowMessage("无法调用系统默认办公软件打开: ${targetFile.name}")
                            }
                        }
                    }) {
                        Text("按文档打开")
                    }
                } else {
                    OutlinedButton(onClick = {
                        val targetFile = prompt.file
                        formatFixPrompt = null
                        extractTargetFile = targetFile
                    }) {
                        Text("直接解压")
                    }
                }
                Button(onClick = {
                    val src = prompt.file
                    val parent = src.parentFile
                    val desiredName = prompt.suggestedName
                    formatFixPrompt = null
                    if (parent != null) {
                        scope.launch {
                            val renamedFile = withContext(Dispatchers.IO) {
                                var dst = File(parent, desiredName)
                                if (dst.exists() && dst.absolutePath != src.absolutePath) {
                                    val base = desiredName.substringBeforeLast('.', desiredName)
                                    val extPart = desiredName.substringAfterLast('.', "")
                                    var n = 1
                                    while (dst.exists() && n < 1000) {
                                        val nextName = if (extPart.isNotEmpty()) "$base ($n).$extPart" else "$base ($n)"
                                        dst = File(parent, nextName)
                                        n++
                                    }
                                }
                                if (src.renameTo(dst)) dst else null
                            }
                            if (renamedFile != null) {
                                DesktopUndoManager.push(UndoRecord.Rename(src.absolutePath, renamedFile.absolutePath))
                                markRecentlyViewed(renamedFile.absolutePath, autoScroll = true)
                                selectedPaths = setOf(renamedFile.absolutePath)
                                refreshNonce++
                                onShowMessage("已修正后缀为: ${renamedFile.name}")
                            } else {
                                onShowMessage("修正后缀失败（文件可能正被其他程序占用）")
                            }
                        }
                    }
                }) {
                    Text("确认修正")
                }
            }
        }
    }

    imageViewerState?.let { (imgs, idx) ->
        ImageViewerDialog(
            images = imgs,
            initialIndex = idx,
            onViewedFileChanged = { viewed -> lastImageViewerFile = viewed },
            onDismiss = {
                val lastViewed = lastImageViewerFile ?: imgs.getOrNull(idx)
                imageViewerState = null
                if (lastViewed != null) {
                    markRecentlyViewed(lastViewed.absolutePath)
                    scrollFileIntoView(lastViewed.absolutePath)
                }
            }
        )
    }

    largeViewerFile?.let { f ->
        LargeFileViewerDialog(
            file = f,
            onDismiss = {
                largeViewerFile = null
                markRecentlyViewed(f.absolutePath)
                scrollFileIntoView(f.absolutePath)
            }
        )
    }

    propertiesFile?.let { f ->
        FilePropertiesDialog(
            file = f,
            onDismiss = {
                propertiesFile = null
                markRecentlyViewed(f.absolutePath)
            }
        )
    }

    if (showRecentDialog) {
        RecentFilesDialog(
            onDismiss = { showRecentDialog = false },
            onLocateFile = { f ->
                f.parentFile?.let { navigateTo(it) }
                markRecentlyViewed(f.absolutePath, autoScroll = true)
                selectedPaths = setOf(f.absolutePath)
            }
        )
    }

    if (showNewFolderDialog) {
        var name by remember { mutableStateOf("新建文件夹") }
        BouncyGlassDialog(onDismissRequest = { showNewFolderDialog = false }, width = 420.dp) {
            Text("新建文件夹", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("文件夹名称") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(14.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = { showNewFolderDialog = false }) { Text("取消") }
                Spacer(Modifier.width(8.dp))
                Button(onClick = {
                    val err = ArchiveEngine.validateFileName(name.trim())
                    if (err != null) {
                        onShowMessage(err)
                    } else {
                        val f = File(currentDir, name.trim())
                        if (f.mkdirs()) {
                            refreshNonce++
                            showNewFolderDialog = false
                            onShowMessage("已创建文件夹: ${f.name}")
                        } else {
                            onShowMessage("创建失败（文件夹可能已存在）")
                        }
                    }
                }) { Text("创建") }
            }
        }
    }

    renameTargetFile?.let { f ->
        var newName by remember(f) { mutableStateOf(f.name) }
        BouncyGlassDialog(onDismissRequest = { renameTargetFile = null }, width = 440.dp) {
            Text("重命名", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(value = newName, onValueChange = { newName = it }, label = { Text("新名称") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(14.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = { renameTargetFile = null }) { Text("取消") }
                Spacer(Modifier.width(8.dp))
                Button(onClick = {
                    val clean = newName.trim()
                    val err = ArchiveEngine.validateFileName(clean)
                    if (err != null) {
                        onShowMessage(err)
                    } else {
                        val dst = File(f.parentFile, clean)
                        if (f.renameTo(dst)) {
                            DesktopUndoManager.push(UndoRecord.Rename(f.absolutePath, dst.absolutePath))
                            renameTargetFile = null
                            refreshNonce++
                            onShowMessage("已重命名为: $clean")
                        } else {
                            onShowMessage("重命名失败（目标可能已存在或被占用）")
                        }
                    }
                }) { Text("确定") }
            }
        }
    }

    pendingPasteConflicts?.let { req ->
        ConflictStrategyDialog(
            conflictCount = req.conflicts.totalConflicts,
            operationLabel = if (req.clipboard.isCut) "剪切粘贴" else "复制粘贴",
            conflictNames = req.conflicts.conflictNames,
            hasSamePathConflict = req.conflicts.hasSamePathConflict,
            onDismiss = { pendingPasteConflicts = null },
            onSelect = { strat ->
                pendingPasteConflicts = null
                runPaste(req.clipboard, req.targetDir, strat)
            }
        )
    }

    pendingExtractConflict?.let { req ->
        ConflictStrategyDialog(
            conflictCount = req.conflicts.totalConflicts,
            operationLabel = "解压",
            conflictNames = req.conflicts.conflictNames,
            hasSamePathConflict = false,
            onDismiss = { pendingExtractConflict = null },
            onSelect = { strat ->
                pendingExtractConflict = null
                executeExtract(
                    file = req.archiveFile,
                    dest = req.destDir,
                    pwd = req.password,
                    cp = req.codePage,
                    strategy = strat,
                    openDialogOnFailure = req.openDialogOnFailure
                )
            }
        )
    }

    batchCorrectionPlan?.let { plan ->
        BouncyGlassDialog(onDismissRequest = { batchCorrectionPlan = null }, width = 640.dp, maxHeight = 680.dp) {
            Text("二进制真伪分卷与后缀纠错预览 (${plan.size} 项)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(10.dp))
            val planListState = rememberLazyListState()
            Box(Modifier.weight(1f, fill = false).heightIn(max = 380.dp).fillMaxWidth()) {
                LazyColumn(state = planListState, modifier = Modifier.fillMaxWidth().padding(end = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    itemsIndexed(plan) { _, item ->
                        Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f), modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(10.dp)) {
                                Text("${item.sourceFile.name}  →  ${item.targetName}", fontWeight = FontWeight.SemiBold, fontSize = 13.sp, color = MaterialTheme.colorScheme.primary)
                                Text("诊断原因：${item.reason}", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
                LiquidVerticalScrollbar(planListState)
            }
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = { batchCorrectionPlan = null }) { Text("取消") }
                Spacer(Modifier.width(8.dp))
                Button(onClick = {
                    val toRun = plan
                    batchCorrectionPlan = null
                    scope.launch {
                        val n = withContext(Dispatchers.IO) { ArchiveEngine.applyBatchRenamePlan(toRun) }
                        refreshNonce++
                        onShowMessage("已纠错重命名 $n 个文件")
                    }
                }) { Text("执行批量纠错") }
            }
        }
    }
}

private fun computeNextSelection(
    files: List<File>,
    current: Set<String>,
    index: Int,
    lastIndex: Int,
    ctrl: Boolean,
    shift: Boolean
): Set<String> {
    val path = files.getOrNull(index)?.absolutePath ?: return current
    return when {
        shift && lastIndex in files.indices -> {
            val lo = minOf(lastIndex, index)
            val hi = maxOf(lastIndex, index)
            current + files.subList(lo, hi + 1).map { it.absolutePath }
        }
        ctrl -> if (path in current) current - path else current + path
        else -> setOf(path)
    }
}

@Composable
private fun SidebarNavItem(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    selected: Boolean,
    onClick: () -> Unit
) {
    val bg = if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f) else Color.Transparent
    val fg = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(bg)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, modifier = Modifier.size(16.dp), tint = fg)
        Spacer(Modifier.width(8.dp))
        Text(label, fontSize = 12.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal, color = fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun BasicTextFieldCompat(
    value: String,
    onValueChange: (String) -> Unit,
    onEnter: () -> Unit,
    modifier: Modifier = Modifier
) {
    androidx.compose.foundation.text.BasicTextField(
        value = value,
        onValueChange = onValueChange,
        singleLine = true,
        textStyle = LocalTextStyle.current.copy(fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface),
        modifier = modifier.onPreviewKeyEvent { ev ->
            if (ev.type == KeyEventType.KeyDown && (ev.key == Key.Enter || ev.key == Key.NumPadEnter)) {
                onEnter(); true
            } else false
        }
    )
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun FileItemContainer(
    file: File,
    isSelected: Boolean,
    selectedTargetCount: Int,
    isRecentViewed: Boolean,
    isGrid: Boolean,
    hasBatchArchives: Boolean,
    batchArchiveCount: Int,
    onReportBounds: (LayoutCoordinates) -> Unit,
    onToggleCheck: () -> Unit,
    onSelect: (ctrl: Boolean, shift: Boolean) -> Unit,
    onEnsureContextSelection: () -> Unit,
    onDoubleClick: () -> Unit,
    onCompress: () -> Unit,
    onBatchCompress: () -> Unit,
    onBatchDecompress: () -> Unit,
    onRename: () -> Unit,
    onCopy: () -> Unit,
    onCut: () -> Unit,
    onDelete: () -> Unit,
    onSendToTool: (String) -> Unit,
    onProperties: () -> Unit,
    onHexView: () -> Unit
) {
    var menuExpanded by remember { mutableStateOf(false) }
    var menuOffset by remember { mutableStateOf(DpOffset.Zero) }
    var isHovered by remember { mutableStateOf(false) }
    var lastPrimaryTapAtMs by remember(file.absolutePath) { mutableStateOf(0L) }
    var lastDoubleClickAtMs by remember(file.absolutePath) { mutableStateOf(0L) }
    var activePrimaryDownPos by remember(file.absolutePath) { mutableStateOf<Offset?>(null) }
    var activePrimaryDownCtrl by remember(file.absolutePath) { mutableStateOf(false) }
    var activePrimaryDownShift by remember(file.absolutePath) { mutableStateOf(false) }
    var activePrimaryHandledAsDouble by remember(file.absolutePath) { mutableStateOf(false) }
    var activePrimaryDragged by remember(file.absolutePath) { mutableStateOf(false) }
    val density = LocalDensity.current
    val mouseTapSlopSq = remember(density) {
        val px = with(density) { 18.dp.toPx() }
        px * px
    }
    val touchTapSlopSq = remember(density) {
        val px = with(density) { 28.dp.toPx() }
        px * px
    }
    val isApk = remember(file.absolutePath) { DesktopHelpers.isApkFile(file) }
    val isWinExe = remember(file.absolutePath) { DesktopHelpers.isWindowsExecutableFile(file) }
    val isWinIconFile = remember(file.absolutePath) { DesktopHelpers.isWindowsIconSourceFile(file) }
    val isArchive = remember(file.absolutePath) { !file.isDirectory && !isApk && !isWinIconFile && ArchiveEngine.isArchiveOrSplitFile(file) }
    val archiveDesign = remember(file.absolutePath, isArchive) {
        if (isArchive) ArchiveDesignUtils.getArchiveTypeDesign(file) else null
    }
    val isImage = remember(file.absolutePath) { DesktopHelpers.isImageFile(file) }
    val isVideo = remember(file.absolutePath) { DesktopHelpers.isVideoFile(file) }
    val isAudio = remember(file.absolutePath) { DesktopHelpers.isAudioFile(file) }
    val isDarkTheme = LocalDarkTheme.current

    val thumbMaxDim = if (isGrid) 180 else 112
    val initialThumb = remember(file.absolutePath, file.length(), file.lastModified(), thumbMaxDim) {
        if (isImage || isVideo) DesktopHelpers.getCachedThumbnail(file, thumbMaxDim) else null
    }
    val thumb by produceState<androidx.compose.ui.graphics.ImageBitmap?>(
        initialValue = initialThumb,
        file.absolutePath,
        file.length(),
        file.lastModified(),
        thumbMaxDim
    ) {
        if (value != null) return@produceState
        when {
            isImage && file.length() in 1L..(30L * 1024 * 1024) -> {
                value = withContext(Dispatchers.IO) {
                    DesktopHelpers.loadThumbnailBitmap(file, maxDim = thumbMaxDim)
                }
            }
            isVideo && file.length() > 0L -> {
                value = withContext(Dispatchers.IO) {
                    DesktopHelpers.loadVideoThumbnailBitmap(file, maxDim = thumbMaxDim)
                }
            }
        }
    }

    val bg = when {
        isSelected -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
        isRecentViewed -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.28f)
        isHovered -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f)
        else -> MaterialTheme.colorScheme.surface.copy(alpha = 0.45f)
    }
    val border = when {
        isSelected -> BorderStroke(1.4.dp, MaterialTheme.colorScheme.primary)
        isRecentViewed -> BorderStroke(1.8.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.88f))
        else -> BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
    }

    // List-view rows occupy 2/3 width so the trailing 1/3 stays open blank space for click-to-deselect, marquee & blank right-click
    Box(modifier = Modifier.fillMaxWidth()) {
        Box(
            modifier = Modifier
                .fillMaxWidth(if (isGrid) 1f else 0.67f)
                .onGloballyPositioned { onReportBounds(it) }
        ) {
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = bg,
            border = border,
            modifier = Modifier
                .fillMaxWidth()
                .onPointerEvent(PointerEventType.Enter) { isHovered = true }
                .onPointerEvent(PointerEventType.Exit) { isHovered = false }
                .onPointerEvent(PointerEventType.Press) { ev ->
                    if (ev.changes.any { it.isConsumed }) return@onPointerEvent
                    if (ev.buttons.isSecondaryPressed) {
                        ev.changes.forEach { it.consume() }
                        activePrimaryDownPos = null
                        onEnsureContextSelection()
                        val pos = ev.changes.firstOrNull()?.position ?: Offset.Zero
                        menuOffset = with(density) { DpOffset(pos.x.toDp(), pos.y.toDp()) }
                        menuExpanded = true
                    } else if (ev.buttons.isPrimaryPressed || (ev.changes.firstOrNull()?.type == PointerType.Touch && !ev.buttons.isSecondaryPressed)) {
                        val change = ev.changes.firstOrNull() ?: return@onPointerEvent
                        val now = System.currentTimeMillis()
                        val ctrl = ev.keyboardModifiers.isCtrlPressed
                        val shift = ev.keyboardModifiers.isShiftPressed
                        val awtClickCount = ev.awtEventOrNull?.clickCount ?: 1
                        val canDouble = !ctrl && !shift && (now - lastDoubleClickAtMs) > 250L
                        val isSystemDouble = canDouble && awtClickCount >= 2
                        val isTimedDouble = canDouble && lastPrimaryTapAtMs > 0L && (now - lastPrimaryTapAtMs) in 1L..550L
                        if (isSystemDouble || isTimedDouble) {
                            lastPrimaryTapAtMs = 0L
                            lastDoubleClickAtMs = now
                            activePrimaryDownPos = null
                            activePrimaryHandledAsDouble = true
                            activePrimaryDragged = false
                            ev.changes.forEach { it.consume() }
                            onDoubleClick()
                        } else {
                            activePrimaryDownPos = change.position
                            activePrimaryDownCtrl = ctrl
                            activePrimaryDownShift = shift
                            activePrimaryHandledAsDouble = false
                            activePrimaryDragged = false
                        }
                    }
                }
                .onPointerEvent(PointerEventType.Move) { ev ->
                    val down = activePrimaryDownPos ?: return@onPointerEvent
                    if (!activePrimaryDragged) {
                        val ch = ev.changes.firstOrNull() ?: return@onPointerEvent
                        val pos = ch.position
                        val slopSq = if (ch.type == PointerType.Touch) touchTapSlopSq else mouseTapSlopSq
                        val dx = pos.x - down.x
                        val dy = pos.y - down.y
                        if (dx * dx + dy * dy > slopSq) {
                            activePrimaryDragged = true
                            lastPrimaryTapAtMs = 0L
                        }
                    }
                }
                .onPointerEvent(PointerEventType.Release) { ev ->
                    if (activePrimaryHandledAsDouble) {
                        activePrimaryHandledAsDouble = false
                        activePrimaryDownPos = null
                        return@onPointerEvent
                    }
                    val down = activePrimaryDownPos ?: return@onPointerEvent
                    activePrimaryDownPos = null
                    if (ev.changes.any { it.isConsumed }) return@onPointerEvent
                    val ch = ev.changes.firstOrNull()
                    val pos = ch?.position ?: down
                    val slopSq = if (ch?.type == PointerType.Touch) touchTapSlopSq else mouseTapSlopSq
                    val dx = pos.x - down.x
                    val dy = pos.y - down.y
                    val movedTooFar = activePrimaryDragged || (dx * dx + dy * dy > slopSq)
                    activePrimaryDragged = false
                    if (!movedTooFar) {
                        val now = System.currentTimeMillis()
                        if (!activePrimaryDownCtrl && !activePrimaryDownShift) {
                            lastPrimaryTapAtMs = now
                        } else {
                            lastPrimaryTapAtMs = 0L
                        }
                        onSelect(activePrimaryDownCtrl, activePrimaryDownShift)
                    } else {
                        lastPrimaryTapAtMs = 0L
                    }
                }
        ) {
            if (isGrid) {
                Box(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(10.dp).height(122.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Box(Modifier.size(56.dp), contentAlignment = Alignment.Center) {
                            when {
                                file.isDirectory -> ModernFolderIcon(folder = file, folderName = file.name, size = 50.dp)
                                isWinIconFile -> WindowsExeFileIcon(file = file, size = 50.dp, showFormatBadge = true)
                                isApk -> AndroidApkFileIcon(file = file, size = 50.dp, showFormatBadge = true)
                                isArchive -> ArchiveTypeFileIcon(file = file, modifier = Modifier.size(54.dp), iconSize = 30.dp)
                                resolveDocumentFileIconType(file.name) != null -> ModernDocumentFileIcon(extensionOrName = file.name, size = 50.dp)
                                thumb != null -> Box(
                                    modifier = Modifier.size(56.dp).clip(RoundedCornerShape(10.dp)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Image(
                                        bitmap = thumb!!,
                                        contentDescription = file.name,
                                        contentScale = ContentScale.Crop,
                                        filterQuality = FilterQuality.High,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                    if (isVideo) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .background(Color.Black.copy(alpha = 0.22f)),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.PlayCircle,
                                                contentDescription = "视频缩略图",
                                                tint = Color.White.copy(alpha = 0.94f),
                                                modifier = Modifier.size(22.dp)
                                            )
                                        }
                                    }
                                }
                                else -> FileTypeGlyph(file, isArchive, isImage, isVideo, isAudio, 38.dp)
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            file.name,
                            fontSize = 12.sp,
                            fontWeight = if (isRecentViewed) FontWeight.Bold else FontWeight.Medium,
                            color = if (isRecentViewed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            when {
                                file.isDirectory -> "文件夹"
                                archiveDesign != null -> "${ArchiveEngine.formatFileSize(file.length())} · ${archiveDesign.badgeLabel}"
                                else -> ArchiveEngine.formatFileSize(file.length())
                            },
                            fontSize = 10.sp,
                            color = archiveDesign?.tintColor ?: MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(2.dp)
                            .onPointerEvent(PointerEventType.Press) { ev ->
                                if (ev.buttons.isPrimaryPressed || (ev.changes.firstOrNull()?.type == PointerType.Touch && !ev.buttons.isSecondaryPressed)) {
                                    ev.changes.forEach { it.consume() }
                                }
                            }
                            .onPointerEvent(PointerEventType.Release) { ev ->
                                ev.changes.forEach { it.consume() }
                            }
                    ) {
                        CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified) {
                            Checkbox(
                                checked = isSelected,
                                onCheckedChange = { onToggleCheck() },
                                modifier = Modifier.size(28.dp)
                            )
                        }
                    }
                    if (isRecentViewed) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.align(Alignment.TopEnd).padding(6.dp)
                        ) {
                            Text(
                                "刚查看",
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                            )
                        }
                    }
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(start = 4.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .onPointerEvent(PointerEventType.Press) { ev ->
                                if (ev.buttons.isPrimaryPressed || (ev.changes.firstOrNull()?.type == PointerType.Touch && !ev.buttons.isSecondaryPressed)) {
                                    ev.changes.forEach { it.consume() }
                                }
                            }
                            .onPointerEvent(PointerEventType.Release) { ev ->
                                ev.changes.forEach { it.consume() }
                            }
                    ) {
                        CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified) {
                            Checkbox(
                                checked = isSelected,
                                onCheckedChange = { onToggleCheck() },
                                modifier = Modifier.size(32.dp)
                            )
                        }
                    }
                    Spacer(Modifier.width(4.dp))
                    Box(Modifier.size(38.dp), contentAlignment = Alignment.Center) {
                        when {
                            file.isDirectory -> ModernFolderIcon(folder = file, folderName = file.name, size = 34.dp)
                            isWinIconFile -> WindowsExeFileIcon(file = file, size = 36.dp, showFormatBadge = true)
                            isApk -> AndroidApkFileIcon(file = file, size = 36.dp, showFormatBadge = true)
                            isArchive -> ArchiveTypeFileIcon(file = file, modifier = Modifier.size(36.dp), iconSize = 20.dp)
                            resolveDocumentFileIconType(file.name) != null -> ModernDocumentFileIcon(extensionOrName = file.name, size = 36.dp)
                            thumb != null -> Box(
                                modifier = Modifier.size(36.dp).clip(RoundedCornerShape(8.dp)),
                                contentAlignment = Alignment.Center
                            ) {
                                Image(
                                    bitmap = thumb!!,
                                    contentDescription = file.name,
                                    contentScale = ContentScale.Crop,
                                    filterQuality = FilterQuality.High,
                                    modifier = Modifier.fillMaxSize()
                                )
                                if (isVideo) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .background(Color.Black.copy(alpha = 0.24f)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.PlayCircle,
                                            contentDescription = "视频缩略图",
                                            tint = Color.White.copy(alpha = 0.94f),
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                            }
                            else -> FileTypeGlyph(file, isArchive, isImage, isVideo, isAudio, 24.dp)
                        }
                    }
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                file.name,
                                fontSize = 13.sp,
                                fontWeight = if (isRecentViewed) FontWeight.Bold else FontWeight.Medium,
                                color = if (isRecentViewed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                            if (isRecentViewed) {
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                                ) {
                                    Text(
                                        "刚查看",
                                        fontSize = 9.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                    )
                                }
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                if (file.isDirectory) "文件夹" else ArchiveEngine.formatFileSize(file.length()),
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(DesktopHelpers.formatDateTime(file.lastModified()), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            when {
                                isApk -> {
                                    Surface(
                                        shape = RoundedCornerShape(5.dp),
                                        color = if (isDarkTheme) Color(0xFF14532D).copy(alpha = 0.65f) else Color(0xFFDCFCE7)
                                    ) {
                                        Text(
                                            resolveApkTypeDescription(file.name),
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = if (isDarkTheme) Color(0xFF86EFAC) else Color(0xFF15803D),
                                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                        )
                                    }
                                }
                                isWinExe -> {
                                    Surface(
                                        shape = RoundedCornerShape(5.dp),
                                        color = if (isDarkTheme) Color(0xFF1E3A8A).copy(alpha = 0.65f) else Color(0xFFDBEAFE)
                                    ) {
                                        Text(
                                            "Windows 应用程序",
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = if (isDarkTheme) Color(0xFF93C5FD) else Color(0xFF1D4ED8),
                                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                        )
                                    }
                                }
                                archiveDesign != null -> {
                                    Surface(
                                        shape = RoundedCornerShape(5.dp),
                                        color = archiveDesign.containerBgColor
                                    ) {
                                        Text(
                                            archiveDesign.description,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = archiveDesign.tintColor,
                                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                    IconButton(
                        onClick = {
                            onEnsureContextSelection()
                            menuOffset = DpOffset(0.dp, 36.dp)
                            menuExpanded = true
                        },
                        modifier = Modifier.size(28.dp)
                    ) {
                        Icon(Icons.Default.MoreVert, "更多操作", modifier = Modifier.size(16.dp))
                    }
                }
            }
        }

        // Compact LiquidGlass Frosted Context Menu with top Quick-Action Bar (fits 100% cleanly without clipping or scrolling)
        val isMulti = selectedTargetCount > 1
        LiquidGlassContextMenu(
            expanded = menuExpanded,
            onDismissRequest = { menuExpanded = false },
            offset = menuOffset,
            headerTitle = if (isMulti) "已选择 $selectedTargetCount 项" else file.name,
            headerSubtitle = when {
                isMulti -> "批量操作"
                file.isDirectory -> "文件夹"
                else -> ArchiveEngine.formatFileSize(file.length())
            },
            headerIcon = when {
                isMulti -> Icons.Default.Checklist
                file.isDirectory -> Icons.Default.Folder
                isApk -> Icons.Default.Android
                isWinExe -> Icons.Default.Apps
                isArchive -> Icons.Default.FolderZip
                else -> Icons.Default.InsertDriveFile
            },
            minWidth = 248.dp,
            maxWidth = 296.dp,
            maxHeight = 640.dp
        ) {
            // Top Windows 11-style LiquidGlass Quick Action Row (saves 4 vertical rows!)
            LiquidGlassQuickActionRow(
                actions = listOf(
                    LiquidGlassQuickAction(
                        label = "复制",
                        icon = Icons.Default.ContentCopy,
                        onClick = { menuExpanded = false; onCopy() }
                    ),
                    LiquidGlassQuickAction(
                        label = "剪切",
                        icon = Icons.Default.ContentCut,
                        onClick = { menuExpanded = false; onCut() }
                    ),
                    LiquidGlassQuickAction(
                        label = "重命名",
                        icon = Icons.Default.DriveFileRenameOutline,
                        enabled = !isMulti,
                        onClick = { menuExpanded = false; onRename() }
                    ),
                    LiquidGlassQuickAction(
                        label = "删除",
                        icon = Icons.Default.DeleteOutline,
                        destructive = true,
                        onClick = { menuExpanded = false; onDelete() }
                    )
                )
            )
            LiquidGlassMenuDivider()
            if (!isMulti) {
                LiquidGlassContextMenuItem(
                    text = if (DesktopHelpers.isWindowsLaunchableInstallerOrApp(file)) "运行 / 安装程序" else "打开",
                    icon = if (DesktopHelpers.isWindowsLaunchableInstallerOrApp(file)) Icons.Default.PlayArrow else Icons.Default.OpenInNew,
                    shortcut = "Enter",
                    tint = MaterialTheme.colorScheme.primary,
                    onClick = { menuExpanded = false; onDoubleClick() }
                )
                if (file.isFile) {
                    LiquidGlassContextMenuItem(
                        text = "用系统默认程序打开",
                        icon = Icons.Default.Launch,
                        onClick = { menuExpanded = false; DesktopHelpers.openWithSystemDefault(file) }
                    )
                }
                LiquidGlassMenuDivider()
            }
            LiquidGlassContextMenuItem(
                text = "压缩 / 自定义分卷打包...",
                icon = Icons.Default.FolderZip,
                tint = MaterialTheme.colorScheme.primary,
                onClick = { menuExpanded = false; onCompress() }
            )
            LiquidGlassContextMenuItem(
                text = "批量压缩...",
                icon = Icons.Default.Archive,
                tint = MaterialTheme.colorScheme.secondary,
                onClick = { menuExpanded = false; onBatchCompress() }
            )
            if (hasBatchArchives) {
                LiquidGlassContextMenuItem(
                    text = if (batchArchiveCount > 1) "批量解压 ($batchArchiveCount 个)..." else "批量解压...",
                    icon = Icons.Default.Unarchive,
                    tint = MaterialTheme.colorScheme.tertiary,
                    onClick = { menuExpanded = false; onBatchDecompress() }
                )
            }
            if (file.isFile && (isImage || isVideo || isAudio)) {
                LiquidGlassMenuDivider()
                if (isImage) {
                    LiquidGlassContextMenuItem(
                        text = "发送到：图片混淆",
                        icon = Icons.Default.GridOn,
                        onClick = { menuExpanded = false; onSendToTool("confusion") }
                    )
                    LiquidGlassContextMenuItem(
                        text = "发送到：EXIF 元数据编辑",
                        icon = Icons.Default.CameraAlt,
                        onClick = { menuExpanded = false; onSendToTool("exif") }
                    )
                }
                if (isVideo || isAudio) {
                    LiquidGlassContextMenuItem(
                        text = "发送到：音视频转换",
                        icon = Icons.Default.MovieFilter,
                        onClick = { menuExpanded = false; onSendToTool("ezconvert") }
                    )
                }
            }
            LiquidGlassMenuDivider()
            if (!isMulti && file.isFile) {
                LiquidGlassContextMenuItem(
                    text = "文本 / Hex 十六进制查看",
                    icon = Icons.Default.Code,
                    onClick = { menuExpanded = false; onHexView() }
                )
            }
            if (!isMulti) {
                LiquidGlassContextMenuItem(
                    text = "复制完整路径",
                    icon = Icons.Default.Link,
                    onClick = { menuExpanded = false; DesktopHelpers.copyToClipboard(file.absolutePath) }
                )
            }
            LiquidGlassContextMenuItem(
                text = "在资源管理器中显示",
                icon = Icons.Default.FolderOpen,
                onClick = { menuExpanded = false; DesktopHelpers.revealInExplorer(file) }
            )
            LiquidGlassContextMenuItem(
                text = "属性与 SHA-256",
                icon = Icons.Default.Info,
                onClick = { menuExpanded = false; onProperties() }
            )
        }
        }
    }
}

@Composable
private fun FileTypeGlyph(
    file: File,
    isArchive: Boolean,
    isImage: Boolean,
    isVideo: Boolean,
    isAudio: Boolean,
    size: androidx.compose.ui.unit.Dp
) {
    if (!file.isDirectory && DesktopHelpers.isWindowsIconSourceFile(file)) {
        WindowsExeFileIcon(file = file, size = size, showFormatBadge = size >= 30.dp)
        return
    }
    if (!file.isDirectory && DesktopHelpers.isApkFile(file)) {
        AndroidApkFileIcon(file = file, size = size, showFormatBadge = size >= 30.dp)
        return
    }
    if (!file.isDirectory && !isArchive && resolveDocumentFileIconType(file.name) != null) {
        ModernDocumentFileIcon(extensionOrName = file.name, size = size)
        return
    }
    val (icon, tint) = when {
        isArchive -> Icons.Default.FolderZip to Color(0xFF4F46E5)
        DesktopHelpers.isApkFile(file) -> Icons.Default.Android to Color(0xFF10B981)
        isImage -> Icons.Default.Image to Color(0xFFEC4899)
        isVideo -> Icons.Default.Movie to Color(0xFF8B5CF6)
        isAudio -> Icons.Default.Audiotrack to Color(0xFF06B6D4)
        DesktopHelpers.isTextFile(file) -> Icons.Default.Description to Color(0xFF2563EB)
        else -> Icons.Default.InsertDriveFile to MaterialTheme.colorScheme.onSurfaceVariant
    }
    Icon(icon, null, tint = tint, modifier = Modifier.size(size))
}
