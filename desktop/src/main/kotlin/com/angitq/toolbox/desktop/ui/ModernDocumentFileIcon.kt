package com.angitq.toolbox.desktop.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import com.angitq.toolbox.desktop.theme.LocalDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File
import java.util.Locale

/**
 * Supported dedicated modern document & Office file icon types.
 */
enum class DocumentFileIconType(val badgeLabel: String, val tagSuffix: String) {
    PDF("PDF", "pdf"),
    TXT("TXT", "txt"),
    WORD("DOC", "doc"),
    EXCEL("XLS", "xls"),
    PPT("PPT", "ppt")
}

private val WORD_EXTENSIONS = setOf(
    "doc", "docx", "docm", "dot", "dotx", "wps", "wpt", "rtf", "odt"
)

private val EXCEL_EXTENSIONS = setOf(
    "xls", "xlsx", "xlsm", "xlsb", "xlt", "xltx", "et", "ett", "ods"
)

private val PPT_EXTENSIONS = setOf(
    "ppt", "pptx", "pptm", "pot", "potx", "pps", "ppsx", "dps", "odp"
)

/**
 * Resolves a file extension (with or without leading dot) or filename to a dedicated
 * [DocumentFileIconType], or null if the file should fall back to standard icon rendering.
 */
fun resolveDocumentFileIconType(extensionOrName: String): DocumentFileIconType? {
    val trimmed = extensionOrName.trim()
    if (trimmed.isEmpty()) return null
    val baseName = trimmed.substringAfterLast('/', trimmed)
    val normalized = baseName.substringAfterLast('.', baseName).lowercase(Locale.ROOT)
    return when {
        normalized == "pdf" -> DocumentFileIconType.PDF
        normalized == "txt" -> DocumentFileIconType.TXT
        normalized in WORD_EXTENSIONS -> DocumentFileIconType.WORD
        normalized in EXCEL_EXTENSIONS -> DocumentFileIconType.EXCEL
        normalized in PPT_EXTENSIONS -> DocumentFileIconType.PPT
        else -> null
    }
}

fun isDedicatedDocumentFileExt(extensionOrName: String): Boolean =
    resolveDocumentFileIconType(extensionOrName) != null

fun isDedicatedDocumentFile(file: File): Boolean =
    !file.isDirectory && resolveDocumentFileIconType(file.extension) != null

internal data class DocumentIconPalette(
    val backSheetTop: Color,
    val backSheetBottom: Color,
    val paperTop: Color,
    val paperBottom: Color,
    val paperBorder: Color,
    val foldTop: Color,
    val foldBottom: Color,
    val foldTintShadow: Color,
    val accentPrimary: Color,
    val accentSecondary: Color,
    val accentSoft: Color,
    val linePrimary: Color,
    val lineSecondary: Color,
    val badgeStart: Color,
    val badgeEnd: Color,
    val badgeBorder: Color,
    val topSheen: Color
)

private fun buildDocumentPalette(
    type: DocumentFileIconType,
    isDark: Boolean
): DocumentIconPalette {
    return when (type) {
        DocumentFileIconType.PDF -> if (isDark) {
            DocumentIconPalette(
                backSheetTop = Color(0xFFFF6B81),
                backSheetBottom = Color(0xFFE11D48),
                paperTop = Color(0xFFFFF5F7),
                paperBottom = Color(0xFFFFDCE3),
                paperBorder = Color(0xFFFF758F).copy(alpha = 0.65f),
                foldTop = Color(0xFFFF8FA3),
                foldBottom = Color(0xFFF43F5E),
                foldTintShadow = Color(0xFFF43F5E).copy(alpha = 0.24f),
                accentPrimary = Color(0xFFE11D48),
                accentSecondary = Color(0xFFFF4D6D),
                accentSoft = Color(0xFFFFCCD5),
                linePrimary = Color(0xFFF43F5E).copy(alpha = 0.72f),
                lineSecondary = Color(0xFFFB7185).copy(alpha = 0.56f),
                badgeStart = Color(0xFFFF4D6D),
                badgeEnd = Color(0xFFE11D48),
                badgeBorder = Color(0xFFFFFFFF).copy(alpha = 0.55f),
                topSheen = Color(0xFFFFFFFF).copy(alpha = 0.92f)
            )
        } else {
            DocumentIconPalette(
                backSheetTop = Color(0xFFFF758F),
                backSheetBottom = Color(0xFFF43F5E),
                paperTop = Color(0xFFFFFFFF),
                paperBottom = Color(0xFFFFE4E9),
                paperBorder = Color(0xFFFB7185).copy(alpha = 0.52f),
                foldTop = Color(0xFFFF758F),
                foldBottom = Color(0xFFE11D48),
                foldTintShadow = Color(0xFFF43F5E).copy(alpha = 0.22f),
                accentPrimary = Color(0xFFE11D48),
                accentSecondary = Color(0xFFFF4D6D),
                accentSoft = Color(0xFFFFD6DF),
                linePrimary = Color(0xFFF43F5E).copy(alpha = 0.68f),
                lineSecondary = Color(0xFFFB7185).copy(alpha = 0.52f),
                badgeStart = Color(0xFFFF4D6D),
                badgeEnd = Color(0xFFE11D48),
                badgeBorder = Color(0xFFFFFFFF).copy(alpha = 0.65f),
                topSheen = Color(0xFFFFFFFF).copy(alpha = 0.95f)
            )
        }

        DocumentFileIconType.TXT -> if (isDark) {
            DocumentIconPalette(
                backSheetTop = Color(0xFF38BDF8),
                backSheetBottom = Color(0xFF4F46E5),
                paperTop = Color(0xFFF0F9FF),
                paperBottom = Color(0xFFDBEAFE),
                paperBorder = Color(0xFF60A5FA).copy(alpha = 0.68f),
                foldTop = Color(0xFF38BDF8),
                foldBottom = Color(0xFF4F46E5),
                foldTintShadow = Color(0xFF3B82F6).copy(alpha = 0.24f),
                accentPrimary = Color(0xFF2563EB),
                accentSecondary = Color(0xFF0EA5E9),
                accentSoft = Color(0xFFBFDBFE),
                linePrimary = Color(0xFF4F46E5).copy(alpha = 0.72f),
                lineSecondary = Color(0xFF60A5FA).copy(alpha = 0.62f),
                badgeStart = Color(0xFF38BDF8),
                badgeEnd = Color(0xFF4F46E5),
                badgeBorder = Color(0xFFFFFFFF).copy(alpha = 0.55f),
                topSheen = Color(0xFFFFFFFF).copy(alpha = 0.92f)
            )
        } else {
            DocumentIconPalette(
                backSheetTop = Color(0xFF38BDF8),
                backSheetBottom = Color(0xFF4F46E5),
                paperTop = Color(0xFFFFFFFF),
                paperBottom = Color(0xFFE0F2FE),
                paperBorder = Color(0xFF60A5FA).copy(alpha = 0.55f),
                foldTop = Color(0xFF38BDF8),
                foldBottom = Color(0xFF4F46E5),
                foldTintShadow = Color(0xFF3B82F6).copy(alpha = 0.22f),
                accentPrimary = Color(0xFF2563EB),
                accentSecondary = Color(0xFF0EA5E9),
                accentSoft = Color(0xFFDBEAFE),
                linePrimary = Color(0xFF4F46E5).copy(alpha = 0.68f),
                lineSecondary = Color(0xFF60A5FA).copy(alpha = 0.58f),
                badgeStart = Color(0xFF2563EB),
                badgeEnd = Color(0xFF4F46E5),
                badgeBorder = Color(0xFFFFFFFF).copy(alpha = 0.65f),
                topSheen = Color(0xFFFFFFFF).copy(alpha = 0.95f)
            )
        }

        DocumentFileIconType.WORD -> if (isDark) {
            DocumentIconPalette(
                backSheetTop = Color(0xFF60A5FA),
                backSheetBottom = Color(0xFF1D4ED8),
                paperTop = Color(0xFFEFF6FF),
                paperBottom = Color(0xFFCEE3FF),
                paperBorder = Color(0xFF3B82F6).copy(alpha = 0.68f),
                foldTop = Color(0xFF60A5FA),
                foldBottom = Color(0xFF1D4ED8),
                foldTintShadow = Color(0xFF2563EB).copy(alpha = 0.24f),
                accentPrimary = Color(0xFF1D4ED8),
                accentSecondary = Color(0xFF3B82F6),
                accentSoft = Color(0xFFBFDBFE),
                linePrimary = Color(0xFF2563EB).copy(alpha = 0.74f),
                lineSecondary = Color(0xFF60A5FA).copy(alpha = 0.62f),
                badgeStart = Color(0xFF3B82F6),
                badgeEnd = Color(0xFF1D4ED8),
                badgeBorder = Color(0xFFFFFFFF).copy(alpha = 0.58f),
                topSheen = Color(0xFFFFFFFF).copy(alpha = 0.92f)
            )
        } else {
            DocumentIconPalette(
                backSheetTop = Color(0xFF60A5FA),
                backSheetBottom = Color(0xFF1D4ED8),
                paperTop = Color(0xFFFFFFFF),
                paperBottom = Color(0xFFDBEAFE),
                paperBorder = Color(0xFF3B82F6).copy(alpha = 0.54f),
                foldTop = Color(0xFF60A5FA),
                foldBottom = Color(0xFF1D4ED8),
                foldTintShadow = Color(0xFF2563EB).copy(alpha = 0.22f),
                accentPrimary = Color(0xFF1D4ED8),
                accentSecondary = Color(0xFF3B82F6),
                accentSoft = Color(0xFFDBEAFE),
                linePrimary = Color(0xFF2563EB).copy(alpha = 0.70f),
                lineSecondary = Color(0xFF60A5FA).copy(alpha = 0.58f),
                badgeStart = Color(0xFF3B82F6),
                badgeEnd = Color(0xFF1D4ED8),
                badgeBorder = Color(0xFFFFFFFF).copy(alpha = 0.65f),
                topSheen = Color(0xFFFFFFFF).copy(alpha = 0.95f)
            )
        }

        DocumentFileIconType.EXCEL -> if (isDark) {
            DocumentIconPalette(
                backSheetTop = Color(0xFF34D399),
                backSheetBottom = Color(0xFF059669),
                paperTop = Color(0xFFECFDF5),
                paperBottom = Color(0xFFC6F6DC),
                paperBorder = Color(0xFF34D399).copy(alpha = 0.70f),
                foldTop = Color(0xFF34D399),
                foldBottom = Color(0xFF059669),
                foldTintShadow = Color(0xFF10B981).copy(alpha = 0.24f),
                accentPrimary = Color(0xFF059669),
                accentSecondary = Color(0xFF10B981),
                accentSoft = Color(0xFFA7F3D0),
                linePrimary = Color(0xFF059669).copy(alpha = 0.68f),
                lineSecondary = Color(0xFF34D399).copy(alpha = 0.62f),
                badgeStart = Color(0xFF10B981),
                badgeEnd = Color(0xFF047857),
                badgeBorder = Color(0xFFFFFFFF).copy(alpha = 0.58f),
                topSheen = Color(0xFFFFFFFF).copy(alpha = 0.92f)
            )
        } else {
            DocumentIconPalette(
                backSheetTop = Color(0xFF34D399),
                backSheetBottom = Color(0xFF059669),
                paperTop = Color(0xFFFFFFFF),
                paperBottom = Color(0xFFD1FAE5),
                paperBorder = Color(0xFF10B981).copy(alpha = 0.54f),
                foldTop = Color(0xFF34D399),
                foldBottom = Color(0xFF059669),
                foldTintShadow = Color(0xFF10B981).copy(alpha = 0.22f),
                accentPrimary = Color(0xFF059669),
                accentSecondary = Color(0xFF10B981),
                accentSoft = Color(0xFFA7F3D0),
                linePrimary = Color(0xFF059669).copy(alpha = 0.64f),
                lineSecondary = Color(0xFF34D399).copy(alpha = 0.58f),
                badgeStart = Color(0xFF10B981),
                badgeEnd = Color(0xFF047857),
                badgeBorder = Color(0xFFFFFFFF).copy(alpha = 0.65f),
                topSheen = Color(0xFFFFFFFF).copy(alpha = 0.95f)
            )
        }

        DocumentFileIconType.PPT -> if (isDark) {
            DocumentIconPalette(
                backSheetTop = Color(0xFFFDBA74),
                backSheetBottom = Color(0xFFEA580C),
                paperTop = Color(0xFFFFF7ED),
                paperBottom = Color(0xFFFED7AA),
                paperBorder = Color(0xFFFB923C).copy(alpha = 0.70f),
                foldTop = Color(0xFFFB923C),
                foldBottom = Color(0xFFEA580C),
                foldTintShadow = Color(0xFFF97316).copy(alpha = 0.24f),
                accentPrimary = Color(0xFFEA580C),
                accentSecondary = Color(0xFFFFB020),
                accentSoft = Color(0xFFFED7AA),
                linePrimary = Color(0xFFEA580C).copy(alpha = 0.72f),
                lineSecondary = Color(0xFFFB923C).copy(alpha = 0.62f),
                badgeStart = Color(0xFFFB923C),
                badgeEnd = Color(0xFFEA580C),
                badgeBorder = Color(0xFFFFFFFF).copy(alpha = 0.58f),
                topSheen = Color(0xFFFFFFFF).copy(alpha = 0.92f)
            )
        } else {
            DocumentIconPalette(
                backSheetTop = Color(0xFFFDBA74),
                backSheetBottom = Color(0xFFEA580C),
                paperTop = Color(0xFFFFFFFF),
                paperBottom = Color(0xFFFFEDD5),
                paperBorder = Color(0xFFFB923C).copy(alpha = 0.55f),
                foldTop = Color(0xFFFB923C),
                foldBottom = Color(0xFFEA580C),
                foldTintShadow = Color(0xFFF97316).copy(alpha = 0.22f),
                accentPrimary = Color(0xFFEA580C),
                accentSecondary = Color(0xFFFFB020),
                accentSoft = Color(0xFFFED7AA),
                linePrimary = Color(0xFFEA580C).copy(alpha = 0.68f),
                lineSecondary = Color(0xFFFB923C).copy(alpha = 0.58f),
                badgeStart = Color(0xFFF97316),
                badgeEnd = Color(0xFFD9480F),
                badgeBorder = Color(0xFFFFFFFF).copy(alpha = 0.65f),
                topSheen = Color(0xFFFFFFFF).copy(alpha = 0.95f)
            )
        }
    }
}

/**
 * Multi-layered, 3D-styled dedicated document & Office file icon for `.pdf`, `.txt`,
 * Word (`doc`/`docx`/`wps`/`rtf`/`odt`), Excel (`xls`/`xlsx`/`et`/`ods`), and
 * PowerPoint (`ppt`/`pptx`/`dps`/`odp`) files.
 *
 * Visually harmonizes with [ModernFolderIcon] using stacked paper depth, a dog-ear folded
 * top-right corner with vibrant colored crease tint, specular sheen, format-distinctive vector
 * page details, and a crisp floating gradient format pill.
 */
@Composable
fun ModernDocumentFileIcon(
    extensionOrName: String,
    modifier: Modifier = Modifier,
    size: Dp = 44.dp,
    showFormatBadge: Boolean = true,
    contentDescriptionText: String? = null
) {
    val type = remember(extensionOrName) {
        resolveDocumentFileIconType(extensionOrName) ?: DocumentFileIconType.TXT
    }
    ModernDocumentFileIcon(
        type = type,
        modifier = modifier,
        size = size,
        showFormatBadge = showFormatBadge,
        contentDescriptionText = contentDescriptionText
    )
}

@Composable
fun ModernDocumentFileIcon(
    type: DocumentFileIconType,
    modifier: Modifier = Modifier,
    size: Dp = 44.dp,
    showFormatBadge: Boolean = true,
    contentDescriptionText: String? = null
) {
    val surfaceLuminance = MaterialTheme.colorScheme.surface.luminance()
    val isDark = LocalDarkTheme.current || surfaceLuminance < 0.35f
    val palette = remember(type, isDark) { buildDocumentPalette(type, isDark) }
    val renderBadge = showFormatBadge && size >= 24.dp

    val semanticsModifier = if (contentDescriptionText != null) {
        Modifier.semantics { contentDescription = contentDescriptionText }
    } else {
        Modifier
    }

    Box(
        modifier = modifier
            .size(size)
            .testTag("modern_document_file_icon_${type.tagSuffix}")
            .then(semanticsModifier),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawLayeredDocumentCanvas(
                type = type,
                palette = palette,
                hasBottomBadge = renderBadge
            )
        }

        if (renderBadge) {
            val badgeFontSize = (size.value * 0.205f).coerceIn(6.5f, 10.5f).sp
            val badgeCorner = (size.value * 0.115f).coerceIn(3.5f, 6f).dp
            val horizontalPad = (size.value * 0.105f).coerceIn(3.5f, 6.5f).dp
            val verticalPad = (size.value * 0.025f).coerceIn(0.8f, 2f).dp
            val bottomOffset = -(size.value * 0.055f).dp

            Surface(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .offset(y = bottomOffset),
                shape = RoundedCornerShape(badgeCorner),
                color = Color.Transparent,
                border = BorderStroke(0.75.dp, palette.badgeBorder)
            ) {
                Box(
                    modifier = Modifier
                        .background(
                            brush = Brush.horizontalGradient(
                                colors = listOf(palette.badgeStart, palette.badgeEnd)
                            )
                        )
                        .padding(horizontal = horizontalPad, vertical = verticalPad),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = type.badgeLabel,
                        color = Color.White,
                        fontSize = badgeFontSize,
                        lineHeight = badgeFontSize * 1.05f,
                        fontWeight = FontWeight.ExtraBold,
                        letterSpacing = 0.5.sp,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }
    }
}
