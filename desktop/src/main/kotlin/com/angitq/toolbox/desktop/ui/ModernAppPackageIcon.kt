package com.angitq.toolbox.desktop.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.angitq.toolbox.desktop.theme.LocalDarkTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/**
 * Displays the authentic embedded Windows icon for .exe installers / executables / .ico / .lnk files,
 * falling back cleanly to a vibrant Azure-Sapphire Windows application emblem when extraction is
 * unavailable or still loading.
 */
@Composable
fun WindowsExeFileIcon(
    file: File,
    size: Dp = 48.dp,
    showFormatBadge: Boolean = true,
    modifier: Modifier = Modifier
) {
    val requestPx = remember(size) { if (size >= 44.dp) 96 else 64 }
    val initialBmp = remember(file.absolutePath, file.length(), file.lastModified(), requestPx) {
        DesktopHelpers.getCachedWindowsExeIcon(file, requestPx)
    }
    val iconBitmap by produceState<ImageBitmap?>(
        initialValue = initialBmp,
        file.absolutePath,
        file.length(),
        file.lastModified(),
        requestPx
    ) {
        if (value != null) return@produceState
        if (DesktopHelpers.isWindowsExeIconKnownMissing(file, requestPx)) return@produceState
        value = withContext(Dispatchers.IO) {
            DesktopHelpers.loadWindowsExecutableIconBitmap(file, size = requestPx)
        }
    }

    if (iconBitmap != null) {
        Box(
            modifier = modifier
                .size(size)
                .semantics { contentDescription = "${file.name} Windows 应用程序图标" },
            contentAlignment = Alignment.Center
        ) {
            Image(
                bitmap = iconBitmap!!,
                contentDescription = file.name,
                contentScale = ContentScale.Fit,
                filterQuality = FilterQuality.High,
                modifier = Modifier
                    .fillMaxSize()
                    .padding((size.value * 0.04f).dp)
            )
        }
    } else {
        WindowsExeFallbackIcon(
            size = size,
            showFormatBadge = showFormatBadge,
            modifier = modifier
        )
    }
}

/**
 * Vibrant Azure-Sapphire Windows executable fallback icon (used when an .exe has no embedded icon
 * or inside archive entry previews).
 */
@Composable
fun WindowsExeFallbackIcon(
    size: Dp = 48.dp,
    showFormatBadge: Boolean = true,
    modifier: Modifier = Modifier
) {
    val isDark = LocalDarkTheme.current
    val topColor = if (isDark) Color(0xFF38BDF8) else Color(0xFF38BDF8)
    val bottomColor = if (isDark) Color(0xFF2563EB) else Color(0xFF1D4ED8)
    val borderColor = if (isDark) Color(0xFF93C5FD).copy(alpha = 0.65f) else Color(0xFF60A5FA).copy(alpha = 0.8f)

    Box(
        modifier = modifier
            .size(size)
            .semantics { contentDescription = "Windows 应用程序图标" },
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = this.size.width
            val h = this.size.height
            val pad = w * 0.08f
            val cardW = w - pad * 2f
            val cardH = h - pad * 2f
            val radius = w * 0.22f

            // Soft luminous halo
            drawRoundRect(
                color = Color(0xFF3B82F6).copy(alpha = if (isDark) 0.28f else 0.16f),
                topLeft = Offset(pad, pad + h * 0.04f),
                size = Size(cardW, cardH),
                cornerRadius = CornerRadius(radius, radius)
            )

            // Main vibrant gradient window card
            drawRoundRect(
                brush = Brush.linearGradient(
                    colors = listOf(topColor, bottomColor),
                    start = Offset(pad, pad),
                    end = Offset(pad + cardW, pad + cardH)
                ),
                topLeft = Offset(pad, pad),
                size = Size(cardW, cardH),
                cornerRadius = CornerRadius(radius, radius)
            )

            // Crisp specular border
            drawRoundRect(
                color = borderColor,
                topLeft = Offset(pad, pad),
                size = Size(cardW, cardH),
                cornerRadius = CornerRadius(radius, radius),
                style = Stroke(width = (w * 0.03f).coerceAtLeast(1f))
            )

            // Window title header strip
            val barH = cardH * 0.23f
            drawRoundRect(
                color = Color.White.copy(alpha = 0.24f),
                topLeft = Offset(pad + cardW * 0.08f, pad + cardH * 0.09f),
                size = Size(cardW * 0.84f, barH),
                cornerRadius = CornerRadius(radius * 0.45f, radius * 0.45f)
            )

            // Window control dots
            val dotR = (w * 0.036f).coerceAtLeast(1.2f)
            val dotY = pad + cardH * 0.09f + barH * 0.5f
            drawCircle(Color(0xFFFDE047), radius = dotR, center = Offset(pad + cardW * 0.20f, dotY))
            drawCircle(Color(0xFF86EFAC), radius = dotR, center = Offset(pad + cardW * 0.33f, dotY))
            drawCircle(Color(0xFFBAE6FD), radius = dotR, center = Offset(pad + cardW * 0.46f, dotY))

            // 4-pane luminous Windows grid emblem inside window body
            val gridW = cardW * 0.44f
            val gridH = cardH * 0.40f
            val gx = pad + (cardW - gridW) * 0.5f
            val gy = pad + cardH * 0.39f
            val gap = (w * 0.045f).coerceAtLeast(1.4f)
            val cellW = (gridW - gap) * 0.5f
            val cellH = (gridH - gap) * 0.5f
            val cellR = CornerRadius(w * 0.04f, w * 0.04f)
            val paneColor = Color.White.copy(alpha = 0.94f)
            drawRoundRect(paneColor, Offset(gx, gy), Size(cellW, cellH), cellR)
            drawRoundRect(paneColor.copy(alpha = 0.86f), Offset(gx + cellW + gap, gy), Size(cellW, cellH), cellR)
            drawRoundRect(paneColor.copy(alpha = 0.86f), Offset(gx, gy + cellH + gap), Size(cellW, cellH), cellR)
            drawRoundRect(paneColor, Offset(gx + cellW + gap, gy + cellH + gap), Size(cellW, cellH), cellR)
        }

        if (showFormatBadge && size >= 30.dp) {
            val badgeFont = (size.value * 0.175f).coerceIn(7.0f, 10.5f).sp
            Surface(
                shape = RoundedCornerShape((size.value * 0.11f).dp),
                color = Color(0xFF1E40AF),
                border = BorderStroke(0.75.dp, Color.White.copy(alpha = 0.7f)),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .offset(x = 1.dp, y = 1.dp)
            ) {
                Text(
                    text = "EXE",
                    fontSize = badgeFont,
                    fontWeight = FontWeight.ExtraBold,
                    color = Color.White,
                    lineHeight = badgeFont,
                    modifier = Modifier.padding(horizontal = 3.5.dp, vertical = 1.dp)
                )
            }
        }
    }
}

/**
 * Displays the authentic embedded Android app icon extracted from .apk / .xapk / .apks / .apkm
 * files with a vibrant Android Emerald corner badge, falling back to a dedicated Android Emerald
 * package icon (unmistakably distinct from ZIP archives!).
 */
@Composable
fun AndroidApkFileIcon(
    file: File,
    size: Dp = 48.dp,
    showFormatBadge: Boolean = true,
    modifier: Modifier = Modifier
) {
    val badgeLabel = remember(file.name) { resolveApkBadgeLabel(file.name) }
    val initialBmp = remember(file.absolutePath, file.length(), file.lastModified()) {
        DesktopHelpers.getCachedApkIcon(file)
    }
    val apkBitmap by produceState<ImageBitmap?>(
        initialValue = initialBmp,
        file.absolutePath,
        file.length(),
        file.lastModified()
    ) {
        if (value != null) return@produceState
        if (DesktopHelpers.isApkIconKnownMissing(file)) return@produceState
        value = withContext(Dispatchers.IO) {
            DesktopHelpers.loadApkIconBitmap(file)
        }
    }

    if (apkBitmap != null) {
        val cornerRadius = (size.value * 0.22f).dp
        Box(
            modifier = modifier
                .size(size)
                .semantics { contentDescription = "${file.name} Android 安装包图标" },
            contentAlignment = Alignment.Center
        ) {
            Image(
                bitmap = apkBitmap!!,
                contentDescription = file.name,
                contentScale = ContentScale.Fit,
                filterQuality = FilterQuality.High,
                modifier = Modifier
                    .fillMaxSize()
                    .padding((size.value * 0.04f).dp)
                    .clip(RoundedCornerShape(cornerRadius))
            )
            if (showFormatBadge && size >= 30.dp) {
                val badgeFont = (size.value * 0.165f).coerceIn(6.8f, 9.8f).sp
                Surface(
                    shape = RoundedCornerShape((size.value * 0.11f).dp),
                    color = Color(0xFF16A34A),
                    border = BorderStroke(0.8.dp, Color.White.copy(alpha = 0.85f)),
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .offset(x = 1.dp, y = 1.dp)
                ) {
                    Text(
                        text = badgeLabel,
                        fontSize = badgeFont,
                        fontWeight = FontWeight.ExtraBold,
                        color = Color.White,
                        lineHeight = badgeFont,
                        modifier = Modifier.padding(horizontal = 3.5.dp, vertical = 1.dp)
                    )
                }
            }
        }
    } else {
        AndroidApkFallbackIcon(
            badgeLabel = badgeLabel,
            size = size,
            showFormatBadge = showFormatBadge,
            modifier = modifier
        )
    }
}

/**
 * Dedicated vibrant Android Emerald APK icon for entries without a raster bitmap or archive entry lists.
 */
@Composable
fun AndroidApkFallbackIcon(
    badgeLabel: String = "APK",
    size: Dp = 48.dp,
    showFormatBadge: Boolean = true,
    modifier: Modifier = Modifier
) {
    val isDark = LocalDarkTheme.current
    val topGreen = Color(0xFF34D399)
    val midGreen = Color(0xFF22C55E)
    val bottomGreen = Color(0xFF15803D)
    val borderColor = if (isDark) Color(0xFF86EFAC).copy(alpha = 0.65f) else Color(0xFF4ADE80).copy(alpha = 0.85f)

    Box(
        modifier = modifier
            .size(size)
            .semantics { contentDescription = "Android 安装包图标" },
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = this.size.width
            val h = this.size.height
            val pad = w * 0.08f
            val cardW = w - pad * 2f
            val cardH = h - pad * 2f
            val radius = w * 0.24f

            // Soft emerald shadow glow
            drawRoundRect(
                color = Color(0xFF22C55E).copy(alpha = if (isDark) 0.28f else 0.18f),
                topLeft = Offset(pad, pad + h * 0.04f),
                size = Size(cardW, cardH),
                cornerRadius = CornerRadius(radius, radius)
            )

            // Vibrant Android emerald squircle card
            drawRoundRect(
                brush = Brush.linearGradient(
                    colors = listOf(topGreen, midGreen, bottomGreen),
                    start = Offset(pad, pad),
                    end = Offset(pad + cardW, pad + cardH)
                ),
                topLeft = Offset(pad, pad),
                size = Size(cardW, cardH),
                cornerRadius = CornerRadius(radius, radius)
            )

            // Crisp luminous border
            drawRoundRect(
                color = borderColor,
                topLeft = Offset(pad, pad),
                size = Size(cardW, cardH),
                cornerRadius = CornerRadius(radius, radius),
                style = Stroke(width = (w * 0.03f).coerceAtLeast(1f))
            )

            // Subtle glossy top highlight
            drawRoundRect(
                brush = Brush.verticalGradient(
                    colors = listOf(Color.White.copy(alpha = 0.28f), Color.Transparent),
                    startY = pad,
                    endY = pad + cardH * 0.42f
                ),
                topLeft = Offset(pad + cardW * 0.06f, pad + cardH * 0.05f),
                size = Size(cardW * 0.88f, cardH * 0.36f),
                cornerRadius = CornerRadius(radius * 0.75f, radius * 0.75f)
            )

            // Crisp white Android robot head dome + antennae + emerald eyes
            val cx = w * 0.5f
            val domeW = cardW * 0.62f
            val domeH = cardH * 0.50f
            val domeLeft = cx - domeW * 0.5f
            val domeTop = pad + cardH * 0.32f
            val antStroke = (w * 0.052f).coerceAtLeast(1.5f)

            // Left & right antennae
            drawLine(
                color = Color.White,
                start = Offset(cx - domeW * 0.22f, domeTop + domeH * 0.10f),
                end = Offset(cx - domeW * 0.36f, domeTop - domeH * 0.22f),
                strokeWidth = antStroke,
                cap = StrokeCap.Round
            )
            drawLine(
                color = Color.White,
                start = Offset(cx + domeW * 0.22f, domeTop + domeH * 0.10f),
                end = Offset(cx + domeW * 0.36f, domeTop - domeH * 0.22f),
                strokeWidth = antStroke,
                cap = StrokeCap.Round
            )

            // Android head semi-dome arc
            drawArc(
                color = Color.White,
                startAngle = 180f,
                sweepAngle = 180f,
                useCenter = true,
                topLeft = Offset(domeLeft, domeTop),
                size = Size(domeW, domeH)
            )
            // Flat base bar under dome
            drawRoundRect(
                color = Color.White,
                topLeft = Offset(domeLeft, domeTop + domeH * 0.46f),
                size = Size(domeW, domeH * 0.14f),
                cornerRadius = CornerRadius(w * 0.03f, w * 0.03f)
            )

            // Bright green Android eyes
            val eyeR = (w * 0.042f).coerceAtLeast(1.3f)
            val eyeY = domeTop + domeH * 0.32f
            drawCircle(color = bottomGreen, radius = eyeR, center = Offset(cx - domeW * 0.21f, eyeY))
            drawCircle(color = bottomGreen, radius = eyeR, center = Offset(cx + domeW * 0.21f, eyeY))
        }

        if (showFormatBadge && size >= 30.dp) {
            val badgeFont = (size.value * 0.165f).coerceIn(6.8f, 9.8f).sp
            Surface(
                shape = RoundedCornerShape((size.value * 0.11f).dp),
                color = Color(0xFF065F46),
                border = BorderStroke(0.75.dp, Color(0xFFA7F3D0).copy(alpha = 0.85f)),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .offset(x = 1.dp, y = 1.dp)
            ) {
                Text(
                    text = badgeLabel,
                    fontSize = badgeFont,
                    fontWeight = FontWeight.ExtraBold,
                    color = Color.White,
                    lineHeight = badgeFont,
                    modifier = Modifier.padding(horizontal = 3.5.dp, vertical = 1.dp)
                )
            }
        }
    }
}

fun resolveApkBadgeLabel(fileNameOrExt: String): String {
    val ext = fileNameOrExt.substringAfterLast('.', fileNameOrExt).lowercase(Locale.ROOT)
    return when (ext) {
        "xapk" -> "XAPK"
        "apks" -> "APKS"
        "apkm" -> "APKM"
        else -> "APK"
    }
}

fun resolveApkTypeDescription(fileNameOrExt: String): String {
    val ext = fileNameOrExt.substringAfterLast('.', fileNameOrExt).lowercase(Locale.ROOT)
    return when (ext) {
        "xapk" -> "Android XAPK 安装包"
        "apks" -> "Android APKS 安装包"
        "apkm" -> "Android APKM 安装包"
        else -> "Android 安装包"
    }
}
