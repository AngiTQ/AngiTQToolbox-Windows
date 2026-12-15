package com.angitq.toolbox.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.angitq.toolbox.core.archive.SplitArchiveNameUtils
import java.io.File
import java.util.Locale

/**
 * Exact Android-synced archive file type visual design model (colors, badges, icons).
 */
data class ArchiveTypeDesign(
    val icon: ImageVector,
    val tintColor: Color,
    val containerBgColor: Color,
    val badgeLabel: String,
    val description: String
)

object ArchiveDesignUtils {

    fun getArchiveTypeDesign(file: File): ArchiveTypeDesign {
        return getArchiveTypeDesign(file.extension, file.name)
    }

    fun getArchiveTypeDesign(ext: String, fileName: String = ""): ArchiveTypeDesign {
        val normalizedName = if (fileName.isNotEmpty()) SplitArchiveNameUtils.normalizeArchiveFileName(fileName) else ""
        val lowerName = normalizedName.lowercase(Locale.ROOT)
        val lowerExt = if (normalizedName.isNotEmpty()) {
            SplitArchiveNameUtils.getNormalizedExtension(normalizedName)
        } else {
            ext.lowercase(Locale.ROOT)
        }

        val isSplitPart = (normalizedName.isNotEmpty() && SplitArchiveNameUtils.isSplitArchiveFileName(normalizedName)) ||
            lowerExt.matches(Regex("^\\d{3,5}$")) ||
            lowerExt.matches(Regex("^(z|r|s)\\d{2,3}$")) ||
            SplitArchiveNameUtils.isNoDotNumericSplitExt(lowerExt) ||
            lowerName.matches(Regex(".*[._-]part\\d+\\.(rar5|rar|7zip|7z|zipx|zip|tar|gz)$")) ||
            lowerName.matches(Regex(".*\\.(rar5|rar|7zip|7z|zipx|zip|tar|gz)\\.\\d{2,5}$"))

        val isNumberedVideo = lowerExt.matches(Regex("^(mp4|mkv|avi|mov|flv|3gp|wmv|webm|rmvb|mpeg|mpg)\\d+$")) ||
            lowerExt.matches(Regex("^(mp4|mkv|avi|mov|flv|3gp|wmv|webm|rmvb|mpeg|mpg)_\\d+$"))

        if (isNumberedVideo) {
            return ArchiveTypeDesign(
                icon = Icons.Default.AutoAwesome,
                tintColor = Color(0xFFEA580C),
                containerBgColor = Color(0xFFFFEDD5),
                badgeLabel = "伪装包",
                description = "伪装归档包"
            )
        }

        if (isSplitPart) {
            return getSplitArchiveDesign(lowerExt, lowerName)
        }

        return when {
            lowerExt in listOf("zip", "zipx", "jar", "war") -> ArchiveTypeDesign(
                icon = Icons.Default.FolderZip,
                tintColor = Color(0xFFF59E0B),
                containerBgColor = Color(0xFFFFEDD5),
                badgeLabel = "ZIP",
                description = "ZIP 压缩包"
            )
            lowerExt in listOf("rar", "rar5", "rev") -> ArchiveTypeDesign(
                icon = Icons.Default.Inventory2,
                tintColor = Color(0xFF8B5CF6),
                containerBgColor = Color(0xFFF3E8FF),
                badgeLabel = "RAR",
                description = "RAR 压缩包"
            )
            lowerExt in listOf("7z", "7zip", "cb7") -> ArchiveTypeDesign(
                icon = Icons.Default.Layers,
                tintColor = Color(0xFF059669),
                containerBgColor = Color(0xFFD1FAE5),
                badgeLabel = "7Z",
                description = "7-Zip 压缩包"
            )
            lowerExt in listOf("tar", "gz", "tgz", "bz2", "tbz", "tbz2", "xz", "txz", "zst", "tzst", "z", "taz", "lzma") -> ArchiveTypeDesign(
                icon = Icons.Default.Unarchive,
                tintColor = Color(0xFFDC2626),
                containerBgColor = Color(0xFFFEE2E2),
                badgeLabel = when (lowerExt) {
                    "tar" -> "TAR"
                    "gz", "tgz" -> "GZ"
                    "xz", "txz" -> "XZ"
                    "bz2", "tbz", "tbz2" -> "BZ2"
                    "zst", "tzst" -> "ZST"
                    "z", "taz" -> "Z"
                    "lzma" -> "LZMA"
                    else -> "TAR"
                },
                description = if (lowerExt == "lzma") "LZMA 压缩文件" else "Tarball/流式压缩"
            )
            lowerExt in listOf("iso", "img", "nrg", "udf", "dmg", "hfs", "hfsx", "apfs", "vhd", "vhdx", "vdi", "vmdk", "qcow", "qcow2") -> ArchiveTypeDesign(
                icon = Icons.Default.DiscFull,
                tintColor = Color(0xFF0284C7),
                containerBgColor = Color(0xFFE0F2FE),
                badgeLabel = when (lowerExt) {
                    "dmg" -> "DMG"
                    "vhd", "vhdx" -> "VHD"
                    "vdi" -> "VDI"
                    "vmdk" -> "VMDK"
                    "qcow", "qcow2" -> "QCOW"
                    "udf" -> "UDF"
                    else -> "ISO"
                },
                description = "磁盘/光盘镜像"
            )
            lowerExt in listOf("deb", "rpm", "cpio", "ar", "xar", "pkg") -> ArchiveTypeDesign(
                icon = Icons.Default.Inventory2,
                tintColor = Color(0xFF7C3AED),
                containerBgColor = Color(0xFFEDE9FE),
                badgeLabel = lowerExt.uppercase(Locale.ROOT),
                description = "Linux/Unix 软件包"
            )
            lowerExt in listOf("chm", "chw", "chi", "chq") -> ArchiveTypeDesign(
                icon = Icons.Default.Description,
                tintColor = Color(0xFF0D9488),
                containerBgColor = Color(0xFFCCFBF1),
                badgeLabel = "CHM",
                description = "Compiled HTML 帮助文档"
            )
            lowerExt in listOf("squashfs", "sqfs", "cramfs", "ext", "ext2", "ext3", "ext4", "fat", "vfat", "ntfs") -> ArchiveTypeDesign(
                icon = Icons.Default.Storage,
                tintColor = Color(0xFF475569),
                containerBgColor = Color(0xFFF1F5F9),
                badgeLabel = "FS",
                description = "文件系统镜像"
            )
            lowerExt in listOf("wim", "swm", "esd", "cab", "msi", "msp", "arj", "lzh", "lha", "nsis") -> ArchiveTypeDesign(
                icon = Icons.Default.Topic,
                tintColor = Color(0xFFD97706),
                containerBgColor = Color(0xFFFEF3C7),
                badgeLabel = if (lowerExt.isNotEmpty()) lowerExt.uppercase(Locale.ROOT) else "WIM",
                description = "系统/其它归档包"
            )
            lowerExt in listOf("pe", "exe", "dll", "sys", "elf", "so", "macho") -> ArchiveTypeDesign(
                icon = Icons.Default.Storage,
                tintColor = Color(0xFF4338CA),
                containerBgColor = Color(0xFFE0E7FF),
                badgeLabel = when (lowerExt) {
                    "exe", "pe" -> "EXE"
                    "dll" -> "DLL"
                    "sys" -> "SYS"
                    "elf" -> "ELF"
                    "so" -> "SO"
                    "macho" -> "MACHO"
                    else -> "BIN"
                },
                description = "可执行程序/系统二进制归档"
            )
            lowerExt in listOf("mbr", "gpt", "sparse", "lvm", "avb", "lp", "uefic", "uefis") -> ArchiveTypeDesign(
                icon = Icons.Default.Memory,
                tintColor = Color(0xFF0F766E),
                containerBgColor = Color(0xFFCCFBF1),
                badgeLabel = when (lowerExt) {
                    "mbr" -> "MBR"
                    "gpt" -> "GPT"
                    "sparse" -> "SPARSE"
                    "uefic", "uefis" -> "UEFI"
                    else -> lowerExt.uppercase(Locale.ROOT)
                },
                description = "分区/固件镜像"
            )
            lowerExt in listOf("swf", "swfc", "flv") -> ArchiveTypeDesign(
                icon = Icons.Default.Layers,
                tintColor = Color(0xFFB45309),
                containerBgColor = Color(0xFFFEF3C7),
                badgeLabel = lowerExt.uppercase(Locale.ROOT),
                description = "Flash/流媒体归档"
            )
            lowerExt in listOf("mslz", "hxs", "ihex", "hex") -> ArchiveTypeDesign(
                icon = Icons.Default.Topic,
                tintColor = Color(0xFF6366F1),
                containerBgColor = Color(0xFFEEF2FF),
                badgeLabel = lowerExt.uppercase(Locale.ROOT),
                description = "固件/帮助源归档"
            )
            else -> ArchiveTypeDesign(
                icon = Icons.Default.FolderZip,
                tintColor = Color(0xFFF59E0B),
                containerBgColor = Color(0xFFFFEDD5),
                badgeLabel = if (lowerExt.isNotEmpty()) lowerExt.take(4).uppercase(Locale.ROOT) else "ZIP",
                description = "压缩包"
            )
        }
    }

    private fun extractPartNum(lowerExt: String, lowerName: String): String {
        val partMatch = Regex(".*[._-]part(\\d+)\\.[a-z0-9]+$").find(lowerName)
        if (partMatch != null) {
            val num = partMatch.groupValues[1].toIntOrNull()
            if (num != null) return String.format(Locale.ROOT, "%02d", num)
        }
        val noDotMatch = SplitArchiveNameUtils.NO_DOT_NUMERIC_EXT_REGEX.find(lowerExt)
        if (noDotMatch != null) {
            val num = noDotMatch.groupValues[2].toIntOrNull()
            if (num != null) return String.format(Locale.ROOT, "%02d", num)
        }
        val numExtMatch = Regex("^\\d{2,5}$").find(lowerExt)
        if (numExtMatch != null) {
            val num = lowerExt.toIntOrNull()
            if (num != null) return String.format(Locale.ROOT, "%02d", num)
        }
        val rzMatch = Regex("^[rzs](\\d{2,3})$").find(lowerExt)
        if (rzMatch != null) {
            val num = rzMatch.groupValues[1].toIntOrNull()
            if (num != null) return String.format(Locale.ROOT, "%02d", num)
        }
        return ""
    }

    private fun getSplitArchiveDesign(lowerExt: String, lowerName: String): ArchiveTypeDesign {
        val partNum = extractPartNum(lowerExt, lowerName)
        val partSuffix = if (partNum.isNotEmpty()) ".$partNum" else "卷"

        val isRar = lowerName.contains(".rar.") || lowerName.contains(".rar5.") || lowerName.endsWith(".rar") || lowerName.endsWith(".rar5") ||
            lowerExt in listOf("rar", "rar5", "rev") || lowerExt.matches(Regex("^r\\d{2,3}$")) ||
            lowerExt.matches(Regex("^(rar5|rar)\\d{2,5}$"))
        val is7z = lowerName.contains(".7z.") || lowerName.contains(".7zip.") || lowerName.endsWith(".7z") || lowerName.endsWith(".7zip") ||
            lowerExt in listOf("7z", "7zip", "cb7") ||
            lowerExt.matches(Regex("^(7zip|7z)\\d{2,5}$"))
        val isZip = lowerName.contains(".zip.") || lowerName.contains(".zipx.") || lowerName.endsWith(".zip") || lowerName.endsWith(".zipx") ||
            lowerExt in listOf("zip", "zipx") || lowerExt.matches(Regex("^z\\d{2,3}$")) ||
            lowerExt.matches(Regex("^(zipx|zip)\\d{2,5}$"))
        val isTar = lowerName.contains(".tar.") || lowerName.contains(".gz.") ||
            lowerName.endsWith(".tar") || lowerName.endsWith(".gz")

        return when {
            is7z -> ArchiveTypeDesign(
                icon = Icons.Default.Layers,
                tintColor = Color(0xFF059669),
                containerBgColor = Color(0xFFD1FAE5),
                badgeLabel = "7Z$partSuffix",
                description = "7-Zip 分卷压缩包"
            )
            isRar -> ArchiveTypeDesign(
                icon = Icons.Default.Inventory2,
                tintColor = Color(0xFF8B5CF6),
                containerBgColor = Color(0xFFF3E8FF),
                badgeLabel = "RAR$partSuffix",
                description = "RAR 分卷压缩包"
            )
            isZip -> ArchiveTypeDesign(
                icon = Icons.Default.FolderZip,
                tintColor = Color(0xFFF59E0B),
                containerBgColor = Color(0xFFFFEDD5),
                badgeLabel = "ZIP$partSuffix",
                description = "ZIP 分卷压缩包"
            )
            isTar -> ArchiveTypeDesign(
                icon = Icons.Default.Unarchive,
                tintColor = Color(0xFFDC2626),
                containerBgColor = Color(0xFFFEE2E2),
                badgeLabel = "TAR$partSuffix",
                description = "TAR 分卷压缩包"
            )
            else -> ArchiveTypeDesign(
                icon = Icons.Default.DynamicFeed,
                tintColor = Color(0xFF2563EB),
                containerBgColor = Color(0xFFDBEAFE),
                badgeLabel = if (partNum.isNotEmpty()) "卷.$partNum" else "分卷",
                description = "分卷压缩包"
            )
        }
    }
}

/**
 * Reusable Jetpack Compose icon displaying Android-identical archive visual style & badge tag.
 */
@Composable
fun ArchiveTypeFileIcon(
    file: File,
    modifier: Modifier = Modifier,
    iconSize: Dp = 22.dp,
    showBadge: Boolean = true
) {
    val design = remember(file.absolutePath) { ArchiveDesignUtils.getArchiveTypeDesign(file) }

    Box(
        modifier = modifier
            .background(design.containerBgColor, shape = RoundedCornerShape(10.dp)),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = design.icon,
            contentDescription = design.description,
            tint = design.tintColor,
            modifier = Modifier.size(iconSize)
        )
        if (showBadge && design.badgeLabel.isNotEmpty()) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(1.dp)
                    .background(design.tintColor, shape = RoundedCornerShape(3.dp))
                    .padding(
                        horizontal = if (iconSize >= 28.dp) 3.dp else 2.dp,
                        vertical = 0.5.dp
                    )
            ) {
                Text(
                    text = design.badgeLabel,
                    fontSize = if (iconSize >= 28.dp) 7.5.sp else 6.5.sp,
                    lineHeight = if (iconSize >= 28.dp) 8.5.sp else 7.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                    maxLines = 1
                )
            }
        }
    }
}
