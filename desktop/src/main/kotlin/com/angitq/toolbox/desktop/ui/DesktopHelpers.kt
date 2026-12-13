package com.angitq.toolbox.desktop.ui

import java.awt.Desktop
import java.awt.datatransfer.DataFlavor
import java.awt.dnd.DnDConstants
import java.awt.dnd.DropTarget
import java.awt.dnd.DropTargetAdapter
import java.awt.dnd.DropTargetDropEvent
import java.io.File
import javax.swing.JFileChooser
import javax.swing.SwingUtilities
import javax.swing.filechooser.FileNameExtensionFilter

object DesktopHelpers {

    fun pickSingleFile(
        title: String = "选择文件",
        initialDir: File? = null,
        filterDesc: String? = null,
        extensions: List<String> = emptyList()
    ): File? {
        var result: File? = null
        val action = {
            val chooser = JFileChooser(initialDir ?: File(System.getProperty("user.home"))).apply {
                dialogTitle = title
                fileSelectionMode = JFileChooser.FILES_ONLY
                isMultiSelectionEnabled = false
                if (filterDesc != null && extensions.isNotEmpty()) {
                    fileFilter = FileNameExtensionFilter(filterDesc, *extensions.toTypedArray())
                }
            }
            if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) {
                result = chooser.selectedFile
            }
        }
        if (SwingUtilities.isEventDispatchThread()) action() else SwingUtilities.invokeAndWait(action)
        return result
    }

    fun pickMultipleFiles(
        title: String = "选择文件（可多选）",
        initialDir: File? = null,
        allowDirectories: Boolean = false
    ): List<File> {
        var result: List<File> = emptyList()
        val action = {
            val chooser = JFileChooser(initialDir ?: File(System.getProperty("user.home"))).apply {
                dialogTitle = title
                fileSelectionMode = if (allowDirectories) JFileChooser.FILES_AND_DIRECTORIES else JFileChooser.FILES_ONLY
                isMultiSelectionEnabled = true
            }
            if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) {
                result = chooser.selectedFiles?.toList().orEmpty()
            }
        }
        if (SwingUtilities.isEventDispatchThread()) action() else SwingUtilities.invokeAndWait(action)
        return result
    }

    fun pickDirectory(title: String = "选择文件夹", initialDir: File? = null): File? {
        var result: File? = null
        val action = {
            val chooser = JFileChooser(initialDir ?: File(System.getProperty("user.home"))).apply {
                dialogTitle = title
                fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
                isAcceptAllFileFilterUsed = false
            }
            if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) {
                result = chooser.selectedFile
            }
        }
        if (SwingUtilities.isEventDispatchThread()) action() else SwingUtilities.invokeAndWait(action)
        return result
    }

    fun pickSaveFile(title: String = "保存到...", defaultFile: File): File? {
        var result: File? = null
        val action = {
            val chooser = JFileChooser(defaultFile.parentFile ?: File(System.getProperty("user.home"))).apply {
                dialogTitle = title
                selectedFile = defaultFile
            }
            if (chooser.showSaveDialog(null) == JFileChooser.APPROVE_OPTION) {
                result = chooser.selectedFile
            }
        }
        if (SwingUtilities.isEventDispatchThread()) action() else SwingUtilities.invokeAndWait(action)
        return result
    }

    fun openInSystemExplorer(target: File) {
        try {
            val isWin = System.getProperty("os.name", "").lowercase().contains("win")
            if (isWin) {
                if (target.isFile) {
                    ProcessBuilder("explorer.exe", "/select,${target.absolutePath}").start()
                } else {
                    ProcessBuilder("explorer.exe", target.absolutePath).start()
                }
            } else if (Desktop.isDesktopSupported()) {
                Desktop.getDesktop().open(if (target.isFile) target.parentFile else target)
            }
        } catch (_: Throwable) {
        }
    }

    fun attachFileDropTarget(component: java.awt.Component, onFilesDropped: (List<File>) -> Unit) {
        component.dropTarget = DropTarget(
            component,
            DnDConstants.ACTION_COPY_OR_MOVE,
            object : DropTargetAdapter() {
                @Suppress("UNCHECKED_CAST")
                override fun drop(event: DropTargetDropEvent) {
                    try {
                        event.acceptDrop(DnDConstants.ACTION_COPY)
                        val transferable = event.transferable
                        if (transferable.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) {
                            val dropped = transferable.getTransferData(DataFlavor.javaFileListFlavor) as? List<File>
                            if (!dropped.isNullOrEmpty()) {
                                onFilesDropped(dropped)
                            }
                            event.dropComplete(true)
                        } else {
                            event.dropComplete(false)
                        }
                    } catch (_: Throwable) {
                        event.dropComplete(false)
                    }
                }
            },
            true
        )
    }
}
