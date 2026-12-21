package com.angitq.toolbox.desktop.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.*
import androidx.compose.ui.awt.awtEventOrNull
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.angitq.toolbox.core.archive.ArchiveEngine
import com.angitq.toolbox.desktop.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.coroutines.resume

enum class PickerMode {
    SINGLE_FILE,
    MULTIPLE_FILES,
    DIRECTORY,
    SAVE_FILE
}

internal data class FilePickerRequest(
    val id: Long,
    val mode: PickerMode,
    val title: String,
    val initialDir: File,
    val allowDirectories: Boolean = false,
    val filterDesc: String? = null,
    val extensions: List<String> = emptyList(),
    val defaultFileName: String = "",
    val onFilesSelected: (List<File>) -> Unit,
    val onCancelled: () -> Unit
)

/**
 * Global non-blocking LiquidGlass File & Folder Picker controller.
 * Replaces all native Swing JFileChooser windows with an in-app frosted LiquidGlass picker
 * that mirrors Android's FileManagerDirectoryPickerDialog & Windows FileManagerTab ergonomics
 * (breadcrumbs, quick drives, search filter, new folder, right scrollbar, and mouse drag marquee box-selection).
 */
object LiquidGlassFilePicker {
    private var nextId = 1L
    private var lastVisitedDir: File? = null
    internal var currentRequest by mutableStateOf<FilePickerRequest?>(null)
        private set

    private fun resolveInitialDir(initialDir: File?): File {
        val candidate = when {
            initialDir != null && initialDir.exists() && initialDir.isDirectory -> initialDir
            initialDir != null && initialDir.parentFile?.exists() == true -> initialDir.parentFile!!
            lastVisitedDir?.exists() == true -> lastVisitedDir!!
            else -> File(System.getProperty("user.home", "."))
        }
        return candidate
    }

    internal fun rememberVisitedDir(dir: File) {
        if (dir.exists() && dir.isDirectory) {
            lastVisitedDir = dir
        }
    }

    internal fun completeRequest(req: FilePickerRequest, files: List<File>) {
        if (currentRequest?.id == req.id) {
            currentRequest = null
        }
        req.onFilesSelected(files)
    }

    internal fun cancelRequest(req: FilePickerRequest) {
        if (currentRequest?.id == req.id) {
            currentRequest = null
        }
        req.onCancelled()
    }

    fun pickSingleFile(
        title: String = "选择文件",
        initialDir: File? = null,
        filterDesc: String? = null,
        extensions: List<String> = emptyList(),
        onResult: (File?) -> Unit
    ) {
        val req = FilePickerRequest(
            id = nextId++,
            mode = PickerMode.SINGLE_FILE,
            title = title,
            initialDir = resolveInitialDir(initialDir),
            allowDirectories = false,
            filterDesc = filterDesc,
            extensions = extensions.map { it.trimStart('.').lowercase(Locale.ROOT) }.filter { it.isNotBlank() },
            onFilesSelected = { onResult(it.firstOrNull()) },
            onCancelled = { onResult(null) }
        )
        currentRequest = req
    }

    fun pickMultipleFiles(
        title: String = "选择文件",
        initialDir: File? = null,
        allowDirectories: Boolean = false,
        filterDesc: String? = null,
        extensions: List<String> = emptyList(),
        onResult: (List<File>) -> Unit
    ) {
        val req = FilePickerRequest(
            id = nextId++,
            mode = PickerMode.MULTIPLE_FILES,
            title = title,
            initialDir = resolveInitialDir(initialDir),
            allowDirectories = allowDirectories,
            filterDesc = filterDesc,
            extensions = extensions.map { it.trimStart('.').lowercase(Locale.ROOT) }.filter { it.isNotBlank() },
            onFilesSelected = onResult,
            onCancelled = { onResult(emptyList()) }
        )
        currentRequest = req
    }

    fun pickDirectory(
        title: String = "选择文件夹",
        initialDir: File? = null,
        onResult: (File?) -> Unit
    ) {
        val req = FilePickerRequest(
            id = nextId++,
            mode = PickerMode.DIRECTORY,
            title = title,
            initialDir = resolveInitialDir(initialDir),
            allowDirectories = true,
            onFilesSelected = { onResult(it.firstOrNull()) },
            onCancelled = { onResult(null) }
        )
        currentRequest = req
    }

    fun pickSaveFile(
        title: String = "保存文件",
        defaultFile: File? = null,
        filterDesc: String? = null,
        extensions: List<String> = emptyList(),
        onResult: (File?) -> Unit
    ) {
        val req = FilePickerRequest(
            id = nextId++,
            mode = PickerMode.SAVE_FILE,
            title = title,
            initialDir = resolveInitialDir(defaultFile?.parentFile),
            allowDirectories = false,
            filterDesc = filterDesc,
            extensions = extensions.map { it.trimStart('.').lowercase(Locale.ROOT) }.filter { it.isNotBlank() },
            defaultFileName = defaultFile?.name ?: "",
            onFilesSelected = { onResult(it.firstOrNull()) },
            onCancelled = { onResult(null) }
        )
        currentRequest = req
    }

    suspend fun awaitSingleFile(
        title: String = "选择文件",
        initialDir: File? = null,
        filterDesc: String? = null,
        extensions: List<String> = emptyList()
    ): File? = suspendCancellableCoroutine { cont ->
        pickSingleFile(title, initialDir, filterDesc, extensions) { file ->
            if (cont.isActive) cont.resume(file)
        }
    }

    suspend fun awaitMultipleFiles(
        title: String = "选择文件",
        initialDir: File? = null,
        allowDirectories: Boolean = false,
        filterDesc: String? = null,
        extensions: List<String> = emptyList()
    ): List<File> = suspendCancellableCoroutine { cont ->
        pickMultipleFiles(title, initialDir, allowDirectories, filterDesc, extensions) { files ->
            if (cont.isActive) cont.resume(files)
        }
    }

    suspend fun awaitDirectory(
        title: String = "选择文件夹",
        initialDir: File? = null
    ): File? = suspendCancellableCoroutine { cont ->
        pickDirectory(title, initialDir) { dir ->
            if (cont.isActive) cont.resume(dir)
        }
    }

    suspend fun awaitSaveFile(
        title: String = "保存文件",
        defaultFile: File? = null,
        filterDesc: String? = null,
        extensions: List<String> = emptyList()
    ): File? = suspendCancellableCoroutine { cont ->
        pickSaveFile(title, defaultFile, filterDesc, extensions) { file ->
            if (cont.isActive) cont.resume(file)
        }
    }
}

/**
 * Root host mounted at the end of Main.kt so the LiquidGlass File Picker always
 * renders cleanly on top of both main tabs and modal dialogs.
 */
@Composable
fun LiquidGlassFilePickerHost() {
    val req = LiquidGlassFilePicker.currentRequest ?: return
    key(req.id) {
        LiquidGlassFilePickerDialog(
            request = req,
            onConfirm = { files -> LiquidGlassFilePicker.completeRequest(req, files) },
            onDismiss = { LiquidGlassFilePicker.cancelRequest(req) }
        )
    }
}

@OptIn(ExperimentalComposeUiApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun LiquidGlassFilePickerDialog(
    request: FilePickerRequest,
    onConfirm: (List<File>) -> Unit,
    onDismiss: () -> Unit
) {
    val isDark = LocalDarkTheme.current
    val scope = rememberCoroutineScope()
    val focusRequester = remember { FocusRequester() }

    var currentDir by remember { mutableStateOf(request.initialDir) }
    val backStack = remember { mutableStateListOf<File>() }
    var searchQuery by remember { mutableStateOf("") }
    var showHidden by remember { mutableStateOf(false) }
    var isGridView by remember { mutableStateOf(false) }
    var useExtFilter by remember { mutableStateOf(request.extensions.isNotEmpty()) }
    var editingPath by remember { mutableStateOf(false) }
    var pathInput by remember { mutableStateOf(request.initialDir.absolutePath) }
    var saveFileName by remember { mutableStateOf(request.defaultFileName) }
    var refreshNonce by remember { mutableIntStateOf(0) }
    var showNewFolderDialog by remember { mutableStateOf(false) }
    var newFolderName by remember { mutableStateOf("") }
    var statusTip by remember { mutableStateOf<String?>(null) }

    var allEntries by remember { mutableStateOf<List<File>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }

    var selectedPaths by remember { mutableStateOf<Set<String>>(emptySet()) }
    var lastClickedIndex by remember { mutableIntStateOf(-1) }

    // Marquee rubber-band selection state (for MULTIPLE_FILES mode)
    val itemBounds = remember { mutableStateMapOf<String, Rect>() }
    var viewportCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var marqueeStart by remember { mutableStateOf<Offset?>(null) }
    var marqueeCurrent by remember { mutableStateOf<Offset?>(null) }
    val latestSelectedPaths by rememberUpdatedState(selectedPaths)

    val listState = rememberLazyListState()
    val gridState = rememberLazyGridState()
    val sidebarScroll = rememberScrollState()

    val quickDirs = remember {
        val home = File(System.getProperty("user.home", "."))
        listOf(
            Triple("桌面", Icons.Default.DesktopWindows, File(home, "Desktop")),
            Triple("下载", Icons.Default.Download, File(home, "Downloads")),
            Triple("文档", Icons.Default.Description, File(home, "Documents")),
            Triple("图片", Icons.Default.Image, File(home, "Pictures")),
            Triple("视频", Icons.Default.Movie, File(home, "Videos")),
            Triple("主目录", Icons.Default.Home, home)
        ).filter { it.third.exists() && it.third.isDirectory }
    }
    val drives = remember {
        (File.listRoots() ?: emptyArray()).filter { it.exists() }.toList()
    }

    fun navigateTo(dir: File, pushHistory: Boolean = true) {
        if (!dir.exists() || !dir.isDirectory) {
            statusTip = "目录不存在或无权限访问：${dir.absolutePath}"
            return
        }
        if (pushHistory && dir.absolutePath != currentDir.absolutePath) {
            backStack.add(currentDir)
        }
        currentDir = dir
        pathInput = dir.absolutePath
        editingPath = false
        searchQuery = ""
        selectedPaths = emptySet()
        lastClickedIndex = -1
        statusTip = null
        LiquidGlassFilePicker.rememberVisitedDir(dir)
    }

    // Load directory entries asynchronously
    LaunchedEffect(currentDir, showHidden, refreshNonce, request.mode, useExtFilter) {
        loading = true
        itemBounds.clear()
        val loaded = withContext(Dispatchers.IO) {
            val raw = runCatching { currentDir.listFiles()?.toList() ?: emptyList() }.getOrDefault(emptyList())
            raw.filter { f ->
                if (!showHidden && (f.isHidden || f.name.startsWith("."))) return@filter false
                if (request.mode == PickerMode.DIRECTORY) {
                    f.isDirectory
                } else {
                    if (f.isDirectory) true
                    else if (useExtFilter && request.extensions.isNotEmpty()) {
                        f.extension.lowercase(Locale.ROOT) in request.extensions
                    } else true
                }
            }.sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase(Locale.ROOT) }))
        }
        allEntries = loaded
        loading = false
        scope.launch {
            runCatching { listState.scrollToItem(0) }
            runCatching { gridState.scrollToItem(0) }
        }
    }

    val visibleFiles = remember(allEntries, searchQuery) {
        val q = searchQuery.trim()
        if (q.isEmpty()) allEntries
        else allEntries.filter { it.name.contains(q, ignoreCase = true) }
    }

    LaunchedEffect(visibleFiles, isGridView) {
        itemBounds.clear()
    }

    fun isItemSelectable(file: File): Boolean = when (request.mode) {
        PickerMode.DIRECTORY -> file.isDirectory
        PickerMode.SINGLE_FILE -> file.isFile
        PickerMode.MULTIPLE_FILES -> if (request.allowDirectories) true else file.isFile
        PickerMode.SAVE_FILE -> file.isFile
    }

    val selectableVisibleFiles = remember(visibleFiles, request.mode, request.allowDirectories) {
        visibleFiles.filter { isItemSelectable(it) }
    }
    val selectedFiles = remember(visibleFiles, selectedPaths) {
        visibleFiles.filter { it.absolutePath in selectedPaths }
    }

    fun confirmSelection() {
        LiquidGlassFilePicker.rememberVisitedDir(currentDir)
        when (request.mode) {
            PickerMode.DIRECTORY -> {
                val chosen = selectedFiles.firstOrNull { it.isDirectory } ?: currentDir
                onConfirm(listOf(chosen))
            }
            PickerMode.SINGLE_FILE -> {
                val chosen = selectedFiles.firstOrNull { it.isFile }
                if (chosen != null) onConfirm(listOf(chosen))
                else statusTip = "请先单击选择一个文件"
            }
            PickerMode.MULTIPLE_FILES -> {
                val chosen = selectedFiles.filter { isItemSelectable(it) }
                if (chosen.isNotEmpty()) onConfirm(chosen)
                else statusTip = "请先单击、勾选或鼠标拖拽框选至少一个项目"
            }
            PickerMode.SAVE_FILE -> {
                val trimmed = saveFileName.trim()
                if (trimmed.isEmpty()) {
                    statusTip = "请输入保存的文件名"
                } else {
                    val out = File(currentDir, trimmed)
                    onConfirm(listOf(out))
                }
            }
        }
    }

    fun handleItemClick(idx: Int, file: File, ctrl: Boolean, shift: Boolean) {
        statusTip = null
        when (request.mode) {
            PickerMode.DIRECTORY -> {
                selectedPaths = if (file.absolutePath in selectedPaths && selectedPaths.size == 1) {
                    setOf(file.absolutePath)
                } else {
                    setOf(file.absolutePath)
                }
                lastClickedIndex = idx
            }
            PickerMode.SINGLE_FILE -> {
                if (file.isFile) {
                    selectedPaths = setOf(file.absolutePath)
                    lastClickedIndex = idx
                } else {
                    selectedPaths = setOf(file.absolutePath)
                    lastClickedIndex = idx
                }
            }
            PickerMode.SAVE_FILE -> {
                selectedPaths = setOf(file.absolutePath)
                lastClickedIndex = idx
                if (file.isFile) {
                    saveFileName = file.name
                }
            }
            PickerMode.MULTIPLE_FILES -> {
                if (!isItemSelectable(file)) {
                    // Directory when allowDirectories=false: highlight only so double-click enters
                    selectedPaths = emptySet()
                    lastClickedIndex = idx
                    return
                }
                val p = file.absolutePath
                selectedPaths = when {
                    shift && lastClickedIndex in visibleFiles.indices -> {
                        val lo = minOf(lastClickedIndex, idx)
                        val hi = maxOf(lastClickedIndex, idx)
                        val range = visibleFiles.subList(lo, hi + 1)
                            .filter { isItemSelectable(it) }
                            .map { it.absolutePath }
                        selectedPaths + range
                    }
                    ctrl -> if (p in selectedPaths) selectedPaths - p else selectedPaths + p
                    else -> setOf(p)
                }
                lastClickedIndex = idx
            }
        }
    }

    fun handleItemDoubleClick(file: File) {
        if (file.isDirectory) {
            navigateTo(file)
        } else {
            when (request.mode) {
                PickerMode.SINGLE_FILE -> {
                    LiquidGlassFilePicker.rememberVisitedDir(currentDir)
                    onConfirm(listOf(file))
                }
                PickerMode.MULTIPLE_FILES -> {
                    if (isItemSelectable(file)) {
                        val targets = if (file.absolutePath in selectedPaths) selectedFiles else listOf(file)
                        LiquidGlassFilePicker.rememberVisitedDir(currentDir)
                        onConfirm(targets)
                    }
                }
                PickerMode.SAVE_FILE -> {
                    saveFileName = file.name
                    confirmSelection()
                }
                PickerMode.DIRECTORY -> Unit
            }
        }
    }

    val primary = MaterialTheme.colorScheme.primary
    val secondary = MaterialTheme.colorScheme.secondary
    val dialogShape = RoundedCornerShape(24.dp)
    val glassGradient = remember(isDark) {
        if (isDark) {
            Brush.verticalGradient(
                listOf(Color(0xF7161B2E), Color(0xF5111626), Color(0xF70D111E))
            )
        } else {
            Brush.verticalGradient(
                listOf(Color(0xFAFFFFFF), Color(0xF6F6F8FF), Color(0xF8EEF2FF))
            )
        }
    }
    val borderBrush = remember(isDark, primary, secondary) {
        if (isDark) {
            Brush.linearGradient(
                listOf(Color.White.copy(alpha = 0.24f), primary.copy(alpha = 0.44f), secondary.copy(alpha = 0.25f), Color.White.copy(alpha = 0.10f))
            )
        } else {
            Brush.linearGradient(
                listOf(Color.White.copy(alpha = 0.96f), primary.copy(alpha = 0.30f), secondary.copy(alpha = 0.20f), Color.White.copy(alpha = 0.75f))
            )
        }
    }

    val modeIcon = when (request.mode) {
        PickerMode.DIRECTORY -> Icons.Default.FolderOpen
        PickerMode.MULTIPLE_FILES -> Icons.Default.LibraryAddCheck
        PickerMode.SINGLE_FILE -> Icons.Default.InsertDriveFile
        PickerMode.SAVE_FILE -> Icons.Default.Save
    }
    val modeSubtitle = when (request.mode) {
        PickerMode.DIRECTORY -> "双击进入子文件夹 · 单击选择文件夹 · 点击「选择此目录」确认"
        PickerMode.MULTIPLE_FILES -> "支持鼠标拖拽框选多选 · Ctrl/Shift 多选 · 单击空白取消选择 · 双击文件夹进入"
        PickerMode.SINGLE_FILE -> "单击选择文件 · 双击文件立即确认 · 双击文件夹进入"
        PickerMode.SAVE_FILE -> "选择保存目录并确认下方文件名"
    }

    // Breadcrumb segments
    val breadcrumbSegments = remember(currentDir) {
        val list = mutableListOf<File>()
        var cur: File? = currentDir
        while (cur != null) {
            list.add(cur)
            cur = cur.parentFile
        }
        list.reversed()
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            dismissOnBackPress = true,
            dismissOnClickOutside = false,
            usePlatformDefaultWidth = false
        )
    ) {
        Box(
            modifier = Modifier
                .widthIn(min = 780.dp, max = 960.dp)
                .heightIn(min = 560.dp, max = 680.dp)
                .padding(16.dp)
                .shadow(
                    elevation = if (isDark) 32.dp else 22.dp,
                    shape = dialogShape,
                    ambientColor = if (isDark) Color(0xCC000000) else Color(0x404F46E5),
                    spotColor = if (isDark) Color(0xDD000000) else Color(0x554F46E5)
                )
                .clip(dialogShape)
                .background(glassGradient)
                .border(1.2.dp, borderBrush, dialogShape)
                .focusRequester(focusRequester)
                .focusable()
                .onPreviewKeyEvent { ev ->
                    if (ev.type != KeyEventType.KeyDown || editingPath || showNewFolderDialog) return@onPreviewKeyEvent false
                    when {
                        ev.key == Key.Escape -> {
                            if (selectedPaths.isNotEmpty()) {
                                selectedPaths = emptySet()
                            } else {
                                onDismiss()
                            }
                            true
                        }
                        ev.key == Key.A && ev.isCtrlPressed && request.mode == PickerMode.MULTIPLE_FILES -> {
                            selectedPaths = selectableVisibleFiles.map { it.absolutePath }.toSet()
                            true
                        }
                        ev.key == Key.Backspace -> {
                            currentDir.parentFile?.let { navigateTo(it) }
                            true
                        }
                        ev.key == Key.F5 -> {
                            refreshNonce++
                            true
                        }
                        ev.key == Key.DirectionDown -> {
                            scope.launch {
                                if (isGridView) gridState.scrollToItem((gridState.firstVisibleItemIndex + 4).coerceAtMost((visibleFiles.size - 1).coerceAtLeast(0)))
                                else listState.scrollToItem((listState.firstVisibleItemIndex + 2).coerceAtMost((visibleFiles.size - 1).coerceAtLeast(0)))
                            }
                            true
                        }
                        ev.key == Key.DirectionUp -> {
                            scope.launch {
                                if (isGridView) gridState.scrollToItem((gridState.firstVisibleItemIndex - 4).coerceAtLeast(0))
                                else listState.scrollToItem((listState.firstVisibleItemIndex - 2).coerceAtLeast(0))
                            }
                            true
                        }
                        else -> false
                    }
                }
        ) {
            // Subtle top LiquidGlass sheen + ambient indigo orb
            Canvas(modifier = Modifier.matchParentSize()) {
                drawRoundRect(
                    brush = Brush.verticalGradient(
                        colors = listOf(Color.White.copy(alpha = if (isDark) 0.08f else 0.72f), Color.Transparent),
                        startY = 0f,
                        endY = 96.dp.toPx()
                    ),
                    topLeft = Offset.Zero,
                    size = Size(size.width, 96.dp.toPx()),
                    cornerRadius = CornerRadius(24.dp.toPx(), 24.dp.toPx())
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(primary.copy(alpha = if (isDark) 0.14f else 0.07f), Color.Transparent),
                        center = Offset(size.width * 0.90f, 36.dp.toPx()),
                        radius = 220.dp.toPx()
                    ),
                    center = Offset(size.width * 0.90f, 36.dp.toPx()),
                    radius = 220.dp.toPx()
                )
            }

            Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
                // 1. Header Bar
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(
                                Brush.linearGradient(
                                    listOf(primary.copy(alpha = 0.22f), secondary.copy(alpha = 0.18f))
                                )
                            )
                            .border(1.dp, primary.copy(alpha = 0.35f), RoundedCornerShape(12.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(modeIcon, contentDescription = null, tint = primary, modifier = Modifier.size(20.dp))
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = request.title,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = modeSubtitle,
                            fontSize = 11.5.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    OutlinedButton(
                        onClick = { newFolderName = ""; showNewFolderDialog = true },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                        modifier = Modifier.height(34.dp),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Icon(Icons.Default.CreateNewFolder, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("新建文件夹", fontSize = 12.sp)
                    }
                    IconButton(onClick = { isGridView = !isGridView }, modifier = Modifier.size(34.dp)) {
                        Icon(
                            if (isGridView) Icons.AutoMirrored.Filled.ViewList else Icons.Default.GridView,
                            contentDescription = "切换列表/网格",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                    IconButton(onClick = { showHidden = !showHidden }, modifier = Modifier.size(34.dp)) {
                        Icon(
                            if (showHidden) Icons.Default.Visibility else Icons.Default.VisibilityOff,
                            contentDescription = "显示/隐藏隐藏文件",
                            tint = if (showHidden) primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                    IconButton(onClick = { refreshNonce++ }, modifier = Modifier.size(34.dp)) {
                        Icon(Icons.Default.Refresh, contentDescription = "刷新", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(19.dp))
                    }
                    IconButton(onClick = onDismiss, modifier = Modifier.size(34.dp)) {
                        Icon(Icons.Default.Close, contentDescription = "关闭", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(19.dp))
                    }
                }

                Spacer(Modifier.height(10.dp))

                // 2. Navigation Path Bar + Search Filter Row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    IconButton(
                        onClick = {
                            if (backStack.isNotEmpty()) {
                                val prev = backStack.removeAt(backStack.lastIndex)
                                navigateTo(prev, pushHistory = false)
                            }
                        },
                        enabled = backStack.isNotEmpty(),
                        modifier = Modifier.size(34.dp)
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回", modifier = Modifier.size(18.dp))
                    }
                    IconButton(
                        onClick = { currentDir.parentFile?.let { navigateTo(it) } },
                        enabled = currentDir.parentFile != null,
                        modifier = Modifier.size(34.dp)
                    ) {
                        Icon(Icons.Default.ArrowUpward, "上一级", modifier = Modifier.size(18.dp))
                    }

                    // Breadcrumb / Editable path glass capsule
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = if (isDark) 0.52f else 0.72f),
                        border = BorderStroke(
                            0.8.dp,
                            if (editingPath) primary else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
                        ),
                        modifier = Modifier.weight(1f).height(36.dp)
                    ) {
                        if (editingPath) {
                            Row(
                                modifier = Modifier.fillMaxSize().padding(horizontal = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                BasicTextField(
                                    value = pathInput,
                                    onValueChange = { pathInput = it },
                                    singleLine = true,
                                    textStyle = TextStyle(
                                        fontSize = 12.5.sp,
                                        color = MaterialTheme.colorScheme.onSurface
                                    ),
                                    cursorBrush = SolidColor(primary),
                                    modifier = Modifier
                                        .weight(1f)
                                        .onPreviewKeyEvent { ev ->
                                            if (ev.type == KeyEventType.KeyDown && ev.key == Key.Enter) {
                                                val target = File(pathInput.trim())
                                                if (target.exists() && target.isDirectory) navigateTo(target)
                                                else statusTip = "路径不存在：${pathInput.trim()}"
                                                true
                                            } else if (ev.type == KeyEventType.KeyDown && ev.key == Key.Escape) {
                                                editingPath = false
                                                pathInput = currentDir.absolutePath
                                                true
                                            } else false
                                        }
                                )
                                TextButton(
                                    onClick = {
                                        val target = File(pathInput.trim())
                                        if (target.exists() && target.isDirectory) navigateTo(target)
                                        else statusTip = "路径不存在：${pathInput.trim()}"
                                    },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                    modifier = Modifier.height(26.dp)
                                ) {
                                    Text("前往", fontSize = 11.5.sp)
                                }
                            }
                        } else {
                            Row(
                                modifier = Modifier.fillMaxSize().padding(horizontal = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    modifier = Modifier
                                        .weight(1f)
                                        .horizontalScroll(rememberScrollState()),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    breadcrumbSegments.forEachIndexed { idx, seg ->
                                        if (idx > 0) {
                                            Icon(
                                                Icons.Default.ChevronRight,
                                                null,
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                                                modifier = Modifier.size(14.dp)
                                            )
                                        }
                                        val label = seg.name.ifBlank { seg.absolutePath.trimEnd('\\', '/') + "\\" }
                                        val isLast = idx == breadcrumbSegments.lastIndex
                                        Surface(
                                            shape = RoundedCornerShape(7.dp),
                                            color = if (isLast) primary.copy(alpha = 0.14f) else Color.Transparent,
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(7.dp))
                                                .clickable { if (!isLast) navigateTo(seg) }
                                        ) {
                                            Text(
                                                text = label,
                                                fontSize = 12.sp,
                                                fontWeight = if (isLast) FontWeight.SemiBold else FontWeight.Normal,
                                                color = if (isLast) primary else MaterialTheme.colorScheme.onSurface,
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                                            )
                                        }
                                    }
                                }
                                IconButton(
                                    onClick = {
                                        pathInput = currentDir.absolutePath
                                        editingPath = true
                                    },
                                    modifier = Modifier.size(26.dp)
                                ) {
                                    Icon(Icons.Default.Edit, "手动输入路径", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(14.dp))
                                }
                            }
                        }
                    }

                    // Filter search input
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = if (isDark) 0.52f else 0.72f),
                        border = BorderStroke(0.8.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
                        modifier = Modifier.width(196.dp).height(36.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxSize().padding(horizontal = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Icon(Icons.Default.Search, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(15.dp))
                            Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                                if (searchQuery.isEmpty()) {
                                    Text("过滤当前目录...", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f))
                                }
                                BasicTextField(
                                    value = searchQuery,
                                    onValueChange = { searchQuery = it },
                                    singleLine = true,
                                    textStyle = TextStyle(fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface),
                                    cursorBrush = SolidColor(primary),
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                            if (searchQuery.isNotEmpty()) {
                                Icon(
                                    Icons.Default.Close,
                                    "清空过滤",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(14.dp).clickable { searchQuery = "" }
                                )
                            }
                        }
                    }
                }

                Spacer(Modifier.height(10.dp))

                // 3. Main Split Body: Left Quick Sidebar + Right File/Folder Viewport
                Row(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    // Left Quick-Access & Drives Glass Panel
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = if (isDark) 0.32f else 0.48f),
                        border = BorderStroke(0.8.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
                        modifier = Modifier.width(164.dp).fillMaxHeight()
                    ) {
                        Box(modifier = Modifier.fillMaxSize()) {
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .verticalScroll(sidebarScroll)
                                    .padding(horizontal = 8.dp, vertical = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Text(
                                    "常用位置",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                )
                                quickDirs.forEach { (label, icon, dir) ->
                                    PickerSidebarItem(
                                        label = label,
                                        icon = icon,
                                        selected = currentDir.absolutePath.equals(dir.absolutePath, ignoreCase = true),
                                        onClick = { navigateTo(dir) }
                                    )
                                }
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    "本地磁盘",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                )
                                drives.forEach { drv ->
                                    val label = drv.absolutePath.trimEnd('\\')
                                    PickerSidebarItem(
                                        label = "本地磁盘 ($label)",
                                        icon = Icons.Default.Storage,
                                        selected = currentDir.absolutePath.equals(drv.absolutePath, ignoreCase = true),
                                        onClick = { navigateTo(drv) }
                                    )
                                }
                            }
                            if (sidebarScroll.maxValue > 0) {
                                LiquidVerticalScrollbar(sidebarScroll)
                            }
                        }
                    }

                    // Right File Viewport (with Marquee Box Selection + Scrollbar)
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surface.copy(alpha = if (isDark) 0.52f else 0.68f),
                        border = BorderStroke(0.8.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
                        modifier = Modifier.weight(1f).fillMaxHeight()
                    ) {
                        Column(modifier = Modifier.fillMaxSize()) {
                            // Top Multi-Select / Extension Filter Helper Strip
                            if (request.mode == PickerMode.MULTIPLE_FILES || request.extensions.isNotEmpty()) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = if (isDark) 0.35f else 0.45f))
                                        .padding(horizontal = 10.dp, vertical = 5.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    if (request.mode == PickerMode.MULTIPLE_FILES) {
                                        val allSelected = selectableVisibleFiles.isNotEmpty() &&
                                            selectableVisibleFiles.all { it.absolutePath in selectedPaths }
                                        TextButton(
                                            onClick = {
                                                selectedPaths = if (allSelected) emptySet()
                                                else selectableVisibleFiles.map { it.absolutePath }.toSet()
                                            },
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                            modifier = Modifier.height(26.dp)
                                        ) {
                                            Text(if (allSelected) "取消全选" else "全选 (${selectableVisibleFiles.size})", fontSize = 11.5.sp)
                                        }
                                        if (selectedPaths.isNotEmpty()) {
                                            TextButton(
                                                onClick = {
                                                    val all = selectableVisibleFiles.map { it.absolutePath }.toSet()
                                                    selectedPaths = all - selectedPaths
                                                },
                                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                                modifier = Modifier.height(26.dp)
                                            ) {
                                                Text("反选", fontSize = 11.5.sp)
                                            }
                                            TextButton(
                                                onClick = { selectedPaths = emptySet() },
                                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                                modifier = Modifier.height(26.dp)
                                            ) {
                                                Text("清空", fontSize = 11.5.sp, color = MaterialTheme.colorScheme.error)
                                            }
                                        }
                                        Text(
                                            text = if (selectedFiles.isNotEmpty()) "已选中 ${selectedFiles.size} 项（可鼠标框选）" else "按住鼠标左键拖拽可框选多个项目",
                                            fontSize = 11.5.sp,
                                            fontWeight = if (selectedFiles.isNotEmpty()) FontWeight.SemiBold else FontWeight.Normal,
                                            color = if (selectedFiles.isNotEmpty()) primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.weight(1f)
                                        )
                                    } else {
                                        Spacer(Modifier.weight(1f))
                                    }

                                    if (request.extensions.isNotEmpty()) {
                                        val desc = request.filterDesc ?: request.extensions.joinToString("/")
                                        FilterChip(
                                            selected = useExtFilter,
                                            onClick = { useExtFilter = !useExtFilter },
                                            label = {
                                                Text(
                                                    if (useExtFilter) "仅显示: $desc" else "显示全部文件",
                                                    fontSize = 11.sp
                                                )
                                            },
                                            modifier = Modifier.height(26.dp)
                                        )
                                    }
                                }
                            }

                            // Interactive List / Grid with Marquee Rubber-Band Selection
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                                    .onGloballyPositioned { viewportCoords = it }
                                    .pointerInput(currentDir, isGridView, visibleFiles, request.mode) {
                                        val scrollbarGuardPx = 18.dp.toPx()
                                        val allowMarquee = request.mode == PickerMode.MULTIPLE_FILES
                                        awaitPointerEventScope {
                                            while (true) {
                                                val downEv = awaitPointerEvent(PointerEventPass.Initial)
                                                if (downEv.type != PointerEventType.Press || !downEv.buttons.isPrimaryPressed) continue
                                                val firstChange = downEv.changes.firstOrNull() ?: continue
                                                if (firstChange.isConsumed) continue
                                                if (firstChange.type == PointerType.Touch) continue
                                                val downPos = firstChange.position
                                                if (downPos.x >= size.width - scrollbarGuardPx) continue

                                                val ctrlHeld = downEv.keyboardModifiers.isCtrlPressed
                                                val shiftHeld = downEv.keyboardModifiers.isShiftPressed
                                                val initialSel = latestSelectedPaths
                                                val startedOnItem = itemBounds.values.any { rect ->
                                                    rect.width > 1f && rect.height > 1f && rect.contains(downPos)
                                                }
                                                // Windows Explorer parity: marquee box-selection ONLY starts on blank space
                                                if (startedOnItem) continue
                                                if (!ctrlHeld && !shiftHeld) {
                                                    if (selectedPaths.isNotEmpty()) {
                                                        selectedPaths = emptySet()
                                                        lastClickedIndex = -1
                                                    }
                                                }
                                                var dragging = false
                                                val marqueeSlopPx = 10.dp.toPx()
                                                val marqueeSlopSq = marqueeSlopPx * marqueeSlopPx

                                                while (true) {
                                                    val ev = awaitPointerEvent(PointerEventPass.Initial)
                                                    val ch = ev.changes.firstOrNull() ?: break
                                                    if (ev.type == PointerEventType.Move && ev.buttons.isPrimaryPressed) {
                                                        if (allowMarquee) {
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
                                                                val selectablePaths = visibleFiles
                                                                    .asSequence()
                                                                    .filter { isItemSelectable(it) }
                                                                    .map { it.absolutePath }
                                                                    .toSet()
                                                                val hits = itemBounds.entries
                                                                    .asSequence()
                                                                    .filter { (path, rect) ->
                                                                        path in selectablePaths &&
                                                                            rect.width > 1f &&
                                                                            rect.height > 1f &&
                                                                            rect.overlaps(selRect)
                                                                    }
                                                                    .map { it.key }
                                                                    .toSet()
                                                                selectedPaths = if (ctrlHeld) (initialSel + hits) else hits
                                                            }
                                                        }
                                                    } else if (ev.type == PointerEventType.Release || !ev.buttons.isPrimaryPressed) {
                                                        if (dragging) {
                                                            ch.consume()
                                                            marqueeStart = null
                                                            marqueeCurrent = null
                                                        } else if (!startedOnItem && !ctrlHeld && !shiftHeld) {
                                                            selectedPaths = emptySet()
                                                            lastClickedIndex = -1
                                                        }
                                                        break
                                                    }
                                                }
                                            }
                                        }
                                    }
                            ) {
                                when {
                                    loading -> {
                                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                            CircularProgressIndicator(strokeWidth = 2.5.dp, modifier = Modifier.size(30.dp))
                                        }
                                    }
                                    visibleFiles.isEmpty() -> {
                                        Column(
                                            modifier = Modifier.fillMaxSize(),
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            verticalArrangement = Arrangement.Center
                                        ) {
                                            Icon(
                                                Icons.Default.FolderOff,
                                                null,
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
                                                modifier = Modifier.size(44.dp)
                                            )
                                            Spacer(Modifier.height(8.dp))
                                            Text(
                                                if (request.mode == PickerMode.DIRECTORY) "此目录下无子文件夹（可直接点击右下角「选择此目录」）"
                                                else "当前目录没有符合条件的文件",
                                                fontSize = 13.sp,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                    isGridView -> {
                                        LazyVerticalGrid(
                                            state = gridState,
                                            columns = GridCells.Adaptive(minSize = 128.dp),
                                            modifier = Modifier.fillMaxSize().padding(end = 14.dp),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            verticalArrangement = Arrangement.spacedBy(8.dp),
                                            contentPadding = PaddingValues(start = 10.dp, top = 10.dp, end = 6.dp, bottom = 72.dp)
                                        ) {
                                            itemsIndexed(visibleFiles, key = { _, f -> f.absolutePath }) { idx, file ->
                                                val selectable = isItemSelectable(file)
                                                DisposableEffect(file.absolutePath) {
                                                    onDispose { itemBounds.remove(file.absolutePath) }
                                                }
                                                PickerFileItem(
                                                    file = file,
                                                    isGrid = true,
                                                    isSelected = file.absolutePath in selectedPaths,
                                                    showCheckbox = request.mode == PickerMode.MULTIPLE_FILES && selectable,
                                                    onReportBounds = { coords ->
                                                        val vc = viewportCoords
                                                        if (vc != null && vc.isAttached && coords.isAttached) {
                                                            val box = vc.localBoundingBoxOf(coords, clipBounds = true)
                                                            if (box.width > 1f && box.height > 1f) itemBounds[file.absolutePath] = box
                                                            else itemBounds.remove(file.absolutePath)
                                                        }
                                                    },
                                                    onToggleCheck = {
                                                        val p = file.absolutePath
                                                        selectedPaths = if (p in selectedPaths) selectedPaths - p else selectedPaths + p
                                                        lastClickedIndex = idx
                                                    },
                                                    onClick = { ctrl, shift -> handleItemClick(idx, file, ctrl, shift) },
                                                    onDoubleClick = { handleItemDoubleClick(file) }
                                                )
                                            }
                                        }
                                        LiquidVerticalScrollbar(gridState)
                                    }
                                    else -> {
                                        LazyColumn(
                                            state = listState,
                                            modifier = Modifier.fillMaxSize().padding(end = 14.dp),
                                            verticalArrangement = Arrangement.spacedBy(4.dp),
                                            contentPadding = PaddingValues(start = 10.dp, top = 8.dp, end = 6.dp, bottom = 72.dp)
                                        ) {
                                            itemsIndexed(visibleFiles, key = { _, f -> f.absolutePath }) { idx, file ->
                                                val selectable = isItemSelectable(file)
                                                DisposableEffect(file.absolutePath) {
                                                    onDispose { itemBounds.remove(file.absolutePath) }
                                                }
                                                PickerFileItem(
                                                    file = file,
                                                    isGrid = false,
                                                    isSelected = file.absolutePath in selectedPaths,
                                                    showCheckbox = request.mode == PickerMode.MULTIPLE_FILES && selectable,
                                                    onReportBounds = { coords ->
                                                        val vc = viewportCoords
                                                        if (vc != null && vc.isAttached && coords.isAttached) {
                                                            val box = vc.localBoundingBoxOf(coords, clipBounds = true)
                                                            if (box.width > 1f && box.height > 1f) itemBounds[file.absolutePath] = box
                                                            else itemBounds.remove(file.absolutePath)
                                                        }
                                                    },
                                                    onToggleCheck = {
                                                        val p = file.absolutePath
                                                        selectedPaths = if (p in selectedPaths) selectedPaths - p else selectedPaths + p
                                                        lastClickedIndex = idx
                                                    },
                                                    onClick = { ctrl, shift -> handleItemClick(idx, file, ctrl, shift) },
                                                    onDoubleClick = { handleItemDoubleClick(file) }
                                                )
                                            }
                                        }
                                        LiquidVerticalScrollbar(listState)
                                    }
                                }

                                // Translucent Marquee Rubber-Band Selection Overlay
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
                                                color = primary.copy(alpha = 0.18f),
                                                topLeft = Offset(left, top),
                                                size = Size(w, h)
                                            )
                                            drawRect(
                                                color = primary.copy(alpha = 0.88f),
                                                topLeft = Offset(left, top),
                                                size = Size(w, h),
                                                style = Stroke(width = 1.4.dp.toPx())
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                Spacer(Modifier.height(10.dp))

                // 4. Optional Save File Name Bar
                if (request.mode == PickerMode.SAVE_FILE) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text("保存文件名：", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                        Surface(
                            shape = RoundedCornerShape(11.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = if (isDark) 0.55f else 0.78f),
                            border = BorderStroke(1.dp, primary.copy(alpha = 0.45f)),
                            modifier = Modifier.weight(1f).height(36.dp)
                        ) {
                            Box(modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp), contentAlignment = Alignment.CenterStart) {
                                if (saveFileName.isEmpty()) {
                                    Text("请输入文件名（含扩展名）", fontSize = 12.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f))
                                }
                                BasicTextField(
                                    value = saveFileName,
                                    onValueChange = { saveFileName = it; statusTip = null },
                                    singleLine = true,
                                    textStyle = TextStyle(fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface),
                                    cursorBrush = SolidColor(primary),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .onPreviewKeyEvent { ev ->
                                            if (ev.type == KeyEventType.KeyDown && ev.key == Key.Enter) {
                                                confirmSelection()
                                                true
                                            } else false
                                        }
                                )
                            }
                        }
                    }
                }

                // 5. Footer Action Bar
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    val footerHint = statusTip ?: when (request.mode) {
                        PickerMode.DIRECTORY -> {
                            val chosen = selectedFiles.firstOrNull { it.isDirectory } ?: currentDir
                            "目标目录：${chosen.absolutePath}"
                        }
                        PickerMode.SINGLE_FILE -> {
                            val chosen = selectedFiles.firstOrNull { it.isFile }
                            if (chosen != null) "已选文件：${chosen.name}" else "共 ${visibleFiles.size} 项 · 请选择 1 个文件"
                        }
                        PickerMode.MULTIPLE_FILES -> {
                            val chosen = selectedFiles.filter { isItemSelectable(it) }
                            if (chosen.isNotEmpty()) "已选择 ${chosen.size} 项" else "共 ${visibleFiles.size} 项 · 支持鼠标框选、Ctrl/Shift 与勾选多选"
                        }
                        PickerMode.SAVE_FILE -> "保存到：${File(currentDir, saveFileName.ifBlank { "<文件名>" }).absolutePath}"
                    }
                    Text(
                        text = footerHint,
                        fontSize = 12.sp,
                        color = if (statusTip != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedButton(
                        onClick = onDismiss,
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text("取消")
                    }
                    val confirmLabel = when (request.mode) {
                        PickerMode.DIRECTORY -> {
                            val sub = selectedFiles.firstOrNull { it.isDirectory }
                            if (sub != null) "选择「${sub.name}」" else "选择此目录"
                        }
                        PickerMode.SINGLE_FILE -> "确定选择"
                        PickerMode.MULTIPLE_FILES -> {
                            val cnt = selectedFiles.count { isItemSelectable(it) }
                            if (cnt > 0) "确定选择 ($cnt 项)" else "确定选择"
                        }
                        PickerMode.SAVE_FILE -> "保存至此"
                    }
                    val confirmEnabled = when (request.mode) {
                        PickerMode.DIRECTORY -> true
                        PickerMode.SINGLE_FILE -> selectedFiles.any { it.isFile }
                        PickerMode.MULTIPLE_FILES -> selectedFiles.any { isItemSelectable(it) }
                        PickerMode.SAVE_FILE -> saveFileName.trim().isNotEmpty()
                    }
                    Button(
                        onClick = { confirmSelection() },
                        enabled = confirmEnabled,
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Default.Check, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(5.dp))
                        Text(confirmLabel, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }

    // Inline LiquidGlass "New Folder" Mini-Dialog
    if (showNewFolderDialog) {
        AlertDialog(
            onDismissRequest = { showNewFolderDialog = false },
            title = { Text("新建文件夹", fontWeight = FontWeight.Bold) },
            text = {
                OutlinedTextField(
                    value = newFolderName,
                    onValueChange = { newFolderName = it },
                    label = { Text("文件夹名称") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val name = newFolderName.trim()
                        if (name.isNotEmpty()) {
                            val target = File(currentDir, name)
                            if (target.exists() || target.mkdirs()) {
                                showNewFolderDialog = false
                                refreshNonce++
                                selectedPaths = setOf(target.absolutePath)
                                statusTip = null
                            } else {
                                statusTip = "创建文件夹失败：$name"
                                showNewFolderDialog = false
                            }
                        }
                    },
                    enabled = newFolderName.trim().isNotEmpty()
                ) { Text("创建") }
            },
            dismissButton = {
                TextButton(onClick = { showNewFolderDialog = false }) { Text("取消") }
            }
        )
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun PickerSidebarItem(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    onClick: () -> Unit
) {
    var hovered by remember { mutableStateOf(false) }
    val bg = when {
        selected -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f)
        hovered -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f)
        else -> Color.Transparent
    }
    val fg = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(bg)
            .onPointerEvent(PointerEventType.Enter) { hovered = true }
            .onPointerEvent(PointerEventType.Exit) { hovered = false }
            .clickable(onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Icon(icon, null, tint = fg, modifier = Modifier.size(16.dp))
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            color = fg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun PickerFileItem(
    file: File,
    isGrid: Boolean,
    isSelected: Boolean,
    showCheckbox: Boolean,
    onReportBounds: (LayoutCoordinates) -> Unit,
    onToggleCheck: () -> Unit,
    onClick: (ctrl: Boolean, shift: Boolean) -> Unit,
    onDoubleClick: () -> Unit
) {
    var hovered by remember { mutableStateOf(false) }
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
    val isArchive = remember(file.absolutePath) { !file.isDirectory && ArchiveEngine.isArchiveOrSplitFile(file) }
    val bg = when {
        isSelected -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.68f)
        hovered -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.68f)
        else -> MaterialTheme.colorScheme.surface.copy(alpha = 0.42f)
    }
    val border = when {
        isSelected -> BorderStroke(1.3.dp, MaterialTheme.colorScheme.primary)
        else -> BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
    }

    // List-view rows occupy 2/3 width so the trailing 1/3 stays open blank space for click-to-deselect & marquee box-selection
    Box(modifier = Modifier.fillMaxWidth()) {
        Box(
            modifier = Modifier
                .fillMaxWidth(if (isGrid) 1f else 0.67f)
                .onGloballyPositioned { onReportBounds(it) }
        ) {
        Surface(
            shape = RoundedCornerShape(11.dp),
            color = bg,
            border = border,
            modifier = Modifier
                .fillMaxWidth()
                .onPointerEvent(PointerEventType.Enter) { hovered = true }
                .onPointerEvent(PointerEventType.Exit) { hovered = false }
                .onPointerEvent(PointerEventType.Press) { ev ->
                    if (ev.changes.any { it.isConsumed }) return@onPointerEvent
                    val firstCh = ev.changes.firstOrNull() ?: return@onPointerEvent
                    if (ev.buttons.isPrimaryPressed || (firstCh.type == PointerType.Touch && !ev.buttons.isSecondaryPressed)) {
                        val change = firstCh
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
                        onClick(activePrimaryDownCtrl, activePrimaryDownShift)
                    } else {
                        lastPrimaryTapAtMs = 0L
                    }
                }
        ) {
            if (isGrid) {
                Box(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(9.dp).height(98.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) {
                            PickerItemIcon(file, isArchive, 38.dp)
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = file.name,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = if (file.isDirectory) "文件夹" else ArchiveEngine.formatFileSize(file.length()),
                            fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1
                        )
                    }
                    if (showCheckbox) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopStart)
                                .padding(2.dp)
                                .onPointerEvent(PointerEventType.Press) { ev ->
                                    if (ev.buttons.isPrimaryPressed || (ev.changes.firstOrNull()?.type == PointerType.Touch && !ev.buttons.isSecondaryPressed)) ev.changes.forEach { it.consume() }
                                }
                                .onPointerEvent(PointerEventType.Release) { ev ->
                                    ev.changes.forEach { it.consume() }
                                }
                        ) {
                            CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified) {
                                Checkbox(
                                    checked = isSelected,
                                    onCheckedChange = { onToggleCheck() },
                                    modifier = Modifier.size(26.dp)
                                )
                            }
                        }
                    }
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 9.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(9.dp)
                ) {
                    if (showCheckbox) {
                        Box(
                            modifier = Modifier
                                .onPointerEvent(PointerEventType.Press) { ev ->
                                    if (ev.buttons.isPrimaryPressed || (ev.changes.firstOrNull()?.type == PointerType.Touch && !ev.buttons.isSecondaryPressed)) ev.changes.forEach { it.consume() }
                                }
                                .onPointerEvent(PointerEventType.Release) { ev ->
                                    ev.changes.forEach { it.consume() }
                                }
                        ) {
                            CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified) {
                                Checkbox(
                                    checked = isSelected,
                                    onCheckedChange = { onToggleCheck() },
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        }
                    }
                    Box(Modifier.size(30.dp), contentAlignment = Alignment.Center) {
                        PickerItemIcon(file, isArchive, 26.dp)
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = file.name,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${if (file.isDirectory) "文件夹" else ArchiveEngine.formatFileSize(file.length())}  ·  ${DesktopHelpers.formatDateTime(file.lastModified())}",
                            fontSize = 10.5.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1
                        )
                    }
                    if (file.isDirectory) {
                        Icon(
                            Icons.Default.ChevronRight,
                            null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        }
        }
    }
}

@Composable
private fun PickerItemIcon(file: File, isArchive: Boolean, size: androidx.compose.ui.unit.Dp) {
    when {
        file.isDirectory -> ModernFolderIcon(folder = file, folderName = file.name, size = size)
        DesktopHelpers.isWindowsIconSourceFile(file) -> WindowsExeFileIcon(file = file, size = size, showFormatBadge = size >= 32.dp)
        DesktopHelpers.isApkFile(file) -> AndroidApkFileIcon(file = file, size = size, showFormatBadge = size >= 32.dp)
        isArchive -> ArchiveTypeFileIcon(file = file, modifier = Modifier.size(size), iconSize = (size.value * 0.56f).dp)
        resolveDocumentFileIconType(file.name) != null -> ModernDocumentFileIcon(extensionOrName = file.name, size = size)
        else -> {
            val (icon, tint) = when {
                DesktopHelpers.isApkFile(file) -> Icons.Default.Android to Color(0xFF10B981)
                DesktopHelpers.isImageFile(file) -> Icons.Default.Image to Color(0xFFEC4899)
                DesktopHelpers.isVideoFile(file) -> Icons.Default.Movie to Color(0xFF8B5CF6)
                DesktopHelpers.isAudioFile(file) -> Icons.Default.Audiotrack to Color(0xFF06B6D4)
                DesktopHelpers.isTextFile(file) -> Icons.Default.Description to Color(0xFF2563EB)
                else -> Icons.Default.InsertDriveFile to MaterialTheme.colorScheme.onSurfaceVariant
            }
            Icon(icon, null, tint = tint, modifier = Modifier.size(size * 0.85f))
        }
    }
}
