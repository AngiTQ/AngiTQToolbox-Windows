package com.angitq.toolbox.desktop.theme

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.ScrollbarStyle
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.defaultScrollbarStyle
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.Image
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import org.jetbrains.skia.Image as SkiaImage
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.Surface
import org.jetbrains.skia.Rect as SkiaRect
import java.util.Locale
import javax.imageio.ImageIO

val LocalDarkTheme = compositionLocalOf { false }

// Exact Android Theme.kt LightColorScheme
private val LightColorScheme = lightColorScheme(
    primary = Color(0xFF4F46E5),          // Indigo
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE0E7FF), // Indigo 100
    onPrimaryContainer = Color(0xFF1E1B4B),
    secondary = Color(0xFF2563EB),        // Blue
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFDBEAFE),
    onSecondaryContainer = Color(0xFF1E3A8A),
    tertiary = Color(0xFF7C3AED),         // Purple
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFF3E8FF),
    onTertiaryContainer = Color(0xFF3B0764),
    background = Color(0xFFF6F8FC),       // Slate-light 50
    onBackground = Color(0xFF0F172A),
    surface = Color(0xEEFFFFFF),          // Frosted white glass base
    onSurface = Color(0xFF0F172A),
    surfaceVariant = Color(0xFFF1F5F9),
    onSurfaceVariant = Color(0xFF334155),
    outline = Color(0x33000000),
    outlineVariant = Color(0x1A000000),
    error = Color(0xFFEF4444),
    onError = Color.White
)

// High-contrast DarkColorScheme (WCAG-readable white text on colored buttons & crisp outlines)
private val DarkColorScheme = darkColorScheme(
    primary = Color(0xFF686DF5),          // Vibrant Indigo (high contrast both with White text & on dark cards)
    onPrimary = Color.White,
    primaryContainer = Color(0xFF2B2E66),
    onPrimaryContainer = Color(0xFFEEF2FF),
    secondary = Color(0xFF3B82F6),        // Crisp Blue
    onSecondary = Color.White,
    secondaryContainer = Color(0xFF1E3A6E),
    onSecondaryContainer = Color(0xFFDBEAFE),
    tertiary = Color(0xFF8B5CF6),         // Crisp Purple
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFF4C1D95),
    onTertiaryContainer = Color(0xFFF3E8FF),
    background = Color(0xFF060811),       // Deep OLED Dark
    onBackground = Color(0xFFF8FAFC),
    surface = Color(0xFF141826),          // Elevated Dark Surface
    onSurface = Color(0xFFF8FAFC),
    surfaceVariant = Color(0xFF23293D),
    onSurfaceVariant = Color(0xFFD6E0EE),
    surfaceContainerLowest = Color(0xFF0A0D18),
    surfaceContainerLow = Color(0xFF111522),
    surfaceContainer = Color(0xFF191E2F),
    surfaceContainerHigh = Color(0xFF21273C),
    surfaceContainerHighest = Color(0xFF2A314A),
    outline = Color(0xFF64748B),
    outlineVariant = Color(0xFF3B455E),
    error = Color(0xFFEF4444),
    onError = Color.White,
    errorContainer = Color(0xFF4C1D24),
    onErrorContainer = Color(0xFFFECDD3)
)

@Composable
fun AngiTQToolboxTheme(
    darkTheme: Boolean,
    content: @Composable () -> Unit
) {
    val scheme = if (darkTheme) DarkColorScheme else LightColorScheme
    CompositionLocalProvider(LocalDarkTheme provides darkTheme) {
        MaterialTheme(colorScheme = scheme) {
            // Ensure default Text / Icon inside raw Box / Column / LiquidGlass containers never fall back to Color.Black in Dark Mode
            CompositionLocalProvider(LocalContentColor provides scheme.onSurface) {
                content()
            }
        }
    }
}

object AppIconResources {
    private val iconPngBytes: ByteArray? by lazy {
        runCatching {
            AppIconResources::class.java.getResourceAsStream("/app_icon.png")?.use { it.readBytes() }
        }.getOrNull()
    }

    private val iconSkiaImage: SkiaImage? by lazy {
        iconPngBytes?.let { bytes ->
            runCatching { SkiaImage.makeFromEncoded(bytes) }.getOrNull()
        }
    }

    val iconBufferedImage: BufferedImage? by lazy {
        iconPngBytes?.let { bytes ->
            runCatching { ImageIO.read(bytes.inputStream()) }.getOrNull()
        }
    }

    private fun downscaleSkia(src: SkiaImage, targetSize: Int): ImageBitmap? = runCatching {
        Surface.makeRasterN32Premul(targetSize, targetSize).use { surface ->
            surface.canvas.drawImageRect(
                src,
                SkiaRect.makeWH(src.width.toFloat(), src.height.toFloat()),
                SkiaRect.makeWH(targetSize.toFloat(), targetSize.toFloat()),
                SamplingMode.MITCHELL,
                null,
                true
            )
            surface.makeImageSnapshot().toComposeImageBitmap()
        }
    }.getOrNull()

    /**
     * Multi-step progressive half-size bicubic downscaler so high-resolution icons
     * remain razor-sharp at 46dp/54dp and across Windows 100%-200% DPI scaling.
     */
    fun downscaleHighQuality(src: BufferedImage, targetSize: Int): BufferedImage {
        if (src.width <= targetSize && src.height <= targetSize) return src
        var current = src
        var w = src.width
        var h = src.height
        while (w / 2 >= targetSize && h / 2 >= targetSize) {
            w = (w / 2).coerceAtLeast(targetSize)
            h = (h / 2).coerceAtLeast(targetSize)
            val tmp = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
            val g = tmp.createGraphics()
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.drawImage(current, 0, 0, w, h, null)
            g.dispose()
            current = tmp
        }
        if (w == targetSize && h == targetSize) return current
        val out = BufferedImage(targetSize, targetSize, BufferedImage.TYPE_INT_ARGB)
        val g = out.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.drawImage(current, 0, 0, targetSize, targetSize, null)
        g.dispose()
        return out
    }

    val iconBitmap: ImageBitmap? by lazy {
        iconSkiaImage?.toComposeImageBitmap() ?: iconBufferedImage?.toComposeImageBitmap()
    }

    /** Crisp 128x128 mipmap decoded via native Skia (zero ImageIO SPI scan on frame 1). */
    val crispIcon128: ImageBitmap? by lazy {
        iconSkiaImage?.let { downscaleSkia(it, 128) }
            ?: iconBufferedImage?.let { downscaleHighQuality(it, 128).toComposeImageBitmap() }
            ?: iconBitmap
    }

    /** Crisp 256x256 mipmap decoded via native Skia. */
    val crispIcon256: ImageBitmap? by lazy {
        iconSkiaImage?.let { downscaleSkia(it, 256) }
            ?: iconBufferedImage?.let { downscaleHighQuality(it, 256).toComposeImageBitmap() }
            ?: iconBitmap
    }

    /**
     * Multi-resolution AWT icon images for crisp Windows titlebar, taskbar, and Alt+Tab.
     * Built via chained descending halving (256->128->64->48->32->24->16) to cut CPU work ~5x.
     */
    val windowIconAwtImages: List<BufferedImage> by lazy {
        val src = iconBufferedImage ?: return@lazy emptyList()
        val img256 = downscaleHighQuality(src, 256)
        val img128 = downscaleHighQuality(img256, 128)
        val img64 = downscaleHighQuality(img128, 64)
        val img48 = downscaleHighQuality(img64, 48)
        val img32 = downscaleHighQuality(img64, 32)
        val img24 = downscaleHighQuality(img48, 24)
        val img16 = downscaleHighQuality(img32, 16)
        listOf(img16, img24, img32, img48, img64, img128, img256)
    }

    /** Always use crisp downsampled app_icon.png instead of low-bitrate compressed avatar. */
    val avatarBitmap: ImageBitmap? by lazy {
        crispIcon128 ?: iconBitmap
    }
}

/**
 * Ambient soft gradient backdrop synced with Android LiquidGlassDesignSystem.
 */
@Composable
fun LiquidGlassBackdrop(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    val isDark = LocalDarkTheme.current
    val bgBrush = remember(isDark) {
        if (isDark) {
            Brush.linearGradient(
                colors = listOf(Color(0xFF02040A), Color(0xFF090B16), Color(0xFF000000))
            )
        } else {
            Brush.linearGradient(
                colors = listOf(Color(0xFFEEF2FF), Color(0xFFF6F8FC), Color(0xFFF0F9FF))
            )
        }
    }
    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
        Box(modifier = modifier.background(bgBrush), content = content)
    }
}

/**
 * Signature translucent LiquidGlass card with subtle specular top edge highlight and crisp border.
 */
@Composable
fun LiquidGlassCard(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 18.dp,
    accentTint: Color? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val isDark = LocalDarkTheme.current
    val shape = RoundedCornerShape(cornerRadius)
    val baseFill = if (isDark) Color(0xEB161A28) else Color(0xEEFFFFFF)
    val topHighlight = if (isDark) Color(0x36A5B4FC) else Color(0x99FFFFFF)
    val borderBrush = Brush.verticalGradient(
        colors = if (isDark) {
            listOf(Color(0x55A5B4FC), Color(0x28CBD5E1))
        } else {
            listOf(Color(0xCCFFFFFF), Color(0x284F46E5))
        }
    )
    val surfaceBrush = Brush.verticalGradient(
        colors = listOf(
            accentTint?.copy(alpha = if (isDark) 0.16f else 0.08f) ?: topHighlight.copy(alpha = if (isDark) 0.09f else 0.96f),
            baseFill
        )
    )
    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
        Column(
            modifier = modifier
                .clip(shape)
                .background(surfaceBrush)
                .border(BorderStroke(1.dp, borderBrush), shape),
            content = content
        )
    }
}

/**
 * Floating LiquidGlass capsule container for the adaptive navigation bar / batch toolbar.
 */
@Composable
fun LiquidGlassCapsule(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 26.dp,
    content: @Composable BoxScope.() -> Unit
) {
    val isDark = LocalDarkTheme.current
    val shape = RoundedCornerShape(cornerRadius)
    val bg = if (isDark) Color(0xF0181D2E) else Color(0xF0FFFFFF)
    val borderColor = if (isDark) Color(0x55A5B4FC) else Color(0x304F46E5)
    Surface(
        modifier = modifier,
        shape = shape,
        color = bg,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shadowElevation = if (isDark) 8.dp else 6.dp,
        border = BorderStroke(1.dp, borderColor)
    ) {
        Box(content = content)
    }
}

/**
 * Spring-animated BouncyGlassDialog synced with Android BouncyGlassDialog.kt.
 */
@Composable
fun BouncyGlassDialog(
    onDismissRequest: () -> Unit,
    width: Dp = 560.dp,
    maxHeight: Dp = 740.dp,
    content: @Composable ColumnScope.() -> Unit
) {
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { visible = true }
    val scale by animateFloatAsState(
        targetValue = if (visible) 1f else 0.92f,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = 420f)
    )
    val contentColor = MaterialTheme.colorScheme.onSurface
    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        CompositionLocalProvider(LocalContentColor provides contentColor) {
            BoxWithConstraints(
                modifier = Modifier.fillMaxSize().padding(16.dp),
                contentAlignment = Alignment.Center
            ) {
                val adaptiveMaxW = minOf(width, (this.maxWidth * 0.96f).coerceAtLeast(320.dp))
                val adaptiveMaxH = minOf(maxHeight, (this.maxHeight * 0.94f).coerceAtLeast(300.dp))
                LiquidGlassCard(
                    modifier = Modifier
                        .scale(scale)
                        .widthIn(min = minOf(360.dp, adaptiveMaxW), max = adaptiveMaxW)
                        .heightIn(max = adaptiveMaxH),
                    cornerRadius = 24.dp
                ) {
                    Column(
                        modifier = Modifier.padding(20.dp),
                        content = content
                    )
                }
            }
        }
    }
}

/**
 * Exact Android-synced folder categories for intelligent folder styling and badges.
 */
enum class FolderSpecialType {
    DEFAULT,
    CAMERA_PHOTO,
    DOWNLOADS,
    MUSIC_AUDIO,
    MOVIES_VIDEO,
    DOCUMENTS,
    ANDROID_SYSTEM,
    ARCHIVE_BACKUP,
    CODE_DEV,
    FAVORITE_STARRED,
    TENCENT_WECHAT,
    BILIBILI,
    CLOUD_NETDISK,
    QQ_BROWSER,
    UC_BROWSER,
    QUARK_BROWSER,
    ANGITQ_TOOLBOX
}

data class FolderThemeSpec(
    val type: FolderSpecialType,
    val backColorTop: Color,
    val backColorBottom: Color,
    val frontColorTop: Color,
    val frontColorBottom: Color,
    val badgeIcon: ImageVector?,
    val badgeBgColor: Color,
    val badgeTintColor: Color
)

object FolderDesignHelper {

    fun detectFolderType(folderName: String): FolderSpecialType {
        val lower = folderName.trim().lowercase(Locale.ROOT)
        return when {
            lower in listOf("dcim", "camera", "pictures", "photos", "photo", "screenshots", "screenshot", "相册", "相机", "截图", "图片", "saved pictures") ||
                lower.startsWith("camera_") || lower.startsWith("dcim_") -> FolderSpecialType.CAMERA_PHOTO

            lower in listOf("download", "downloads", "downloaded", "下载", "我的下载") ||
                lower.startsWith("download_") -> FolderSpecialType.DOWNLOADS

            lower in listOf(
                "music", "audio", "podcasts", "ringtones", "alarms", "notifications", "sound", "sounds", "音乐", "音频", "铃声",
                "kgmusic", "qqmusic", "kugou", "kugoumusic", "qq_music", "cloudmusic", "netease"
            ) || lower.startsWith("kgmusic") || lower.startsWith("qqmusic") || lower.startsWith("kugou") -> FolderSpecialType.MUSIC_AUDIO

            lower in listOf("movies", "movie", "video", "videos", "screenrecorder", "recordings", "clips", "影视", "视频", "录屏", "captures") -> FolderSpecialType.MOVIES_VIDEO

            lower in listOf("documents", "document", "doc", "docs", "books", "ebooks", "pdf", "txt", "word", "文档", "书籍", "desktop", "桌面") -> FolderSpecialType.DOCUMENTS

            lower in listOf("android", "data", "obb", "system", ".android", ".system", "系统", "windows", "program files", "program files (x86)", "appdata") -> FolderSpecialType.ANDROID_SYSTEM

            lower in listOf("backup", "backups", "archive", "archives", "compressed", "zip", "rar", "7z", "备份", "压缩包") -> FolderSpecialType.ARCHIVE_BACKUP

            lower in listOf("code", "projects", "dev", "develop", "src", "git", "github", "workspace", "代码", "工程", "repos", "source") -> FolderSpecialType.CODE_DEV

            lower in listOf("tencent", "qq", "micromsg", "weixin", "wechat", "wechat files", "tencent files") -> FolderSpecialType.TENCENT_WECHAT
            lower in listOf("bili", "bilibili", "danmaku") -> FolderSpecialType.BILIBILI
            lower in listOf("baidu", "baidunetdisk", "netdisk", "pan", "cloud", "云盘", "网盘", "onedrive", "dropbox", "icloud") -> FolderSpecialType.CLOUD_NETDISK

            lower in listOf("qqbrowser", "qq_browser", "qqbrowserdownload", "qqbrowserdownloads", "qqbrowser_download", "qqbrowser_downloads", "qq浏览器", "qq下载") ||
                lower.startsWith("qqbrowser") || lower.startsWith("qq_browser") -> FolderSpecialType.QQ_BROWSER

            lower in listOf("ucdownloads", "ucdownload", "uc_downloads", "uc_download", "uc-downloads", "uc browser", "ucbrowser", "uc_browser", "uc", "uc浏览器", "uc下载") ||
                lower.startsWith("ucdownload") || lower.startsWith("uc_download") || lower.startsWith("ucbrowser") -> FolderSpecialType.UC_BROWSER

            lower in listOf("quarkdownloads", "quarkdownload", "quark_downloads", "quark_download", "quark-downloads", "quark", "quarkarchive", "夸克", "夸克浏览器", "夸克下载") ||
                lower.startsWith("quarkdownload") || lower.startsWith("quark_download") || lower.startsWith("quarkarchive") -> FolderSpecialType.QUARK_BROWSER

            lower in listOf("angitq", "angitq 工具箱", "angitq工具箱", "angitq toolbox", "angitq_toolbox", "angitq-toolbox") ||
                lower.contains("angitq") -> FolderSpecialType.ANGITQ_TOOLBOX

            lower in listOf("favorite", "favorites", "star", "starred", "收藏") -> FolderSpecialType.FAVORITE_STARRED

            else -> FolderSpecialType.DEFAULT
        }
    }

    fun getThemeSpec(type: FolderSpecialType): FolderThemeSpec {
        return when (type) {
            FolderSpecialType.CAMERA_PHOTO -> FolderThemeSpec(
                type = type,
                backColorTop = Color(0xFFFB923C),
                backColorBottom = Color(0xFFEA580C),
                frontColorTop = Color(0xFFFDBA74),
                frontColorBottom = Color(0xFFF97316),
                badgeIcon = Icons.Default.PhotoCamera,
                badgeBgColor = Color(0xFFEA580C),
                badgeTintColor = Color.White
            )
            FolderSpecialType.DOWNLOADS -> FolderThemeSpec(
                type = type,
                backColorTop = Color(0xFF38BDF8),
                backColorBottom = Color(0xFF0284C7),
                frontColorTop = Color(0xFF7DD3FC),
                frontColorBottom = Color(0xFF0EA5E9),
                badgeIcon = Icons.Default.Download,
                badgeBgColor = Color(0xFF0284C7),
                badgeTintColor = Color.White
            )
            FolderSpecialType.MUSIC_AUDIO -> FolderThemeSpec(
                type = type,
                backColorTop = Color(0xFF34D399),
                backColorBottom = Color(0xFF059669),
                frontColorTop = Color(0xFF6EE7B7),
                frontColorBottom = Color(0xFF10B981),
                badgeIcon = Icons.Default.MusicNote,
                badgeBgColor = Color(0xFF059669),
                badgeTintColor = Color.White
            )
            FolderSpecialType.MOVIES_VIDEO -> FolderThemeSpec(
                type = type,
                backColorTop = Color(0xFFA78BFA),
                backColorBottom = Color(0xFF7C3AED),
                frontColorTop = Color(0xFFC4B5FD),
                frontColorBottom = Color(0xFF8B5CF6),
                badgeIcon = Icons.Default.Movie,
                badgeBgColor = Color(0xFF7C3AED),
                badgeTintColor = Color.White
            )
            FolderSpecialType.DOCUMENTS -> FolderThemeSpec(
                type = type,
                backColorTop = Color(0xFF60A5FA),
                backColorBottom = Color(0xFF2563EB),
                frontColorTop = Color(0xFF93C5FD),
                frontColorBottom = Color(0xFF3B82F6),
                badgeIcon = Icons.Default.Description,
                badgeBgColor = Color(0xFF2563EB),
                badgeTintColor = Color.White
            )
            FolderSpecialType.ANDROID_SYSTEM -> FolderThemeSpec(
                type = type,
                backColorTop = Color(0xFF4ADE80),
                backColorBottom = Color(0xFF16A34A),
                frontColorTop = Color(0xFF86EFAC),
                frontColorBottom = Color(0xFF22C55E),
                badgeIcon = Icons.Default.Android,
                badgeBgColor = Color(0xFF16A34A),
                badgeTintColor = Color.White
            )
            FolderSpecialType.ARCHIVE_BACKUP -> FolderThemeSpec(
                type = type,
                backColorTop = Color(0xFFFBBF24),
                backColorBottom = Color(0xFFD97706),
                frontColorTop = Color(0xFFFDE68A),
                frontColorBottom = Color(0xFFF59E0B),
                badgeIcon = Icons.Default.FolderZip,
                badgeBgColor = Color(0xFFD97706),
                badgeTintColor = Color.White
            )
            FolderSpecialType.CODE_DEV -> FolderThemeSpec(
                type = type,
                backColorTop = Color(0xFF818CF8),
                backColorBottom = Color(0xFF4F46E5),
                frontColorTop = Color(0xFFA5B4FC),
                frontColorBottom = Color(0xFF6366F1),
                badgeIcon = Icons.Default.Code,
                badgeBgColor = Color(0xFF4F46E5),
                badgeTintColor = Color.White
            )
            FolderSpecialType.TENCENT_WECHAT -> FolderThemeSpec(
                type = type,
                backColorTop = Color(0xFF2DD4BF),
                backColorBottom = Color(0xFF0D9488),
                frontColorTop = Color(0xFF5EEAD4),
                frontColorBottom = Color(0xFF14B8A6),
                badgeIcon = Icons.Default.ChatBubble,
                badgeBgColor = Color(0xFF0D9488),
                badgeTintColor = Color.White
            )
            FolderSpecialType.BILIBILI -> FolderThemeSpec(
                type = type,
                backColorTop = Color(0xFFF472B6),
                backColorBottom = Color(0xFFDB2777),
                frontColorTop = Color(0xFFF9A8D4),
                frontColorBottom = Color(0xFFEC4899),
                badgeIcon = Icons.Default.Tv,
                badgeBgColor = Color(0xFFDB2777),
                badgeTintColor = Color.White
            )
            FolderSpecialType.CLOUD_NETDISK -> FolderThemeSpec(
                type = type,
                backColorTop = Color(0xFF38BDF8),
                backColorBottom = Color(0xFF0284C7),
                frontColorTop = Color(0xFF7DD3FC),
                frontColorBottom = Color(0xFF0284C7),
                badgeIcon = Icons.Default.Cloud,
                badgeBgColor = Color(0xFF0284C7),
                badgeTintColor = Color.White
            )
            FolderSpecialType.FAVORITE_STARRED -> FolderThemeSpec(
                type = type,
                backColorTop = Color(0xFFFDE047),
                backColorBottom = Color(0xFFCA8A04),
                frontColorTop = Color(0xFFFEF08A),
                frontColorBottom = Color(0xFFEAB308),
                badgeIcon = Icons.Default.Star,
                badgeBgColor = Color(0xFFCA8A04),
                badgeTintColor = Color.White
            )
            FolderSpecialType.QQ_BROWSER -> FolderThemeSpec(
                type = type,
                backColorTop = Color(0xFF38BDF8),
                backColorBottom = Color(0xFF0284C7),
                frontColorTop = Color(0xFF7DD3FC),
                frontColorBottom = Color(0xFF0EA5E9),
                badgeIcon = Icons.Default.Language,
                badgeBgColor = Color(0xFF0284C7),
                badgeTintColor = Color.White
            )
            FolderSpecialType.UC_BROWSER -> FolderThemeSpec(
                type = type,
                backColorTop = Color(0xFFFB923C),
                backColorBottom = Color(0xFFEA580C),
                frontColorTop = Color(0xFFFDBA74),
                frontColorBottom = Color(0xFFF97316),
                badgeIcon = Icons.Default.Public,
                badgeBgColor = Color(0xFFEA580C),
                badgeTintColor = Color.White
            )
            FolderSpecialType.QUARK_BROWSER -> FolderThemeSpec(
                type = type,
                backColorTop = Color(0xFF818CF8),
                backColorBottom = Color(0xFF4F46E5),
                frontColorTop = Color(0xFFA5B4FC),
                frontColorBottom = Color(0xFF6366F1),
                badgeIcon = Icons.Default.Explore,
                badgeBgColor = Color(0xFF4F46E5),
                badgeTintColor = Color.White
            )
            FolderSpecialType.ANGITQ_TOOLBOX -> FolderThemeSpec(
                type = type,
                backColorTop = Color(0xFF60A5FA),
                backColorBottom = Color(0xFF1D4ED8),
                frontColorTop = Color(0xFF93C5FD),
                frontColorBottom = Color(0xFF2563EB),
                badgeIcon = Icons.Default.Build,
                badgeBgColor = Color(0xFF1D4ED8),
                badgeTintColor = Color.White
            )
            FolderSpecialType.DEFAULT -> FolderThemeSpec(
                type = type,
                backColorTop = Color(0xFFFFA000),
                backColorBottom = Color(0xFFFF8F00),
                frontColorTop = Color(0xFFFFCA28),
                frontColorBottom = Color(0xFFFFB300),
                badgeIcon = null,
                badgeBgColor = Color(0xFFFF8F00),
                badgeTintColor = Color.White
            )
        }
    }
}

/**
 * Exact Android-synced multi-layered 3D folder icon with 17 category colors,
 * realistic tab, inner document peek with rule lines, front pocket gradient,
 * top specular highlight, and center category badge.
 */
@Composable
fun ModernFolderIcon(
    modifier: Modifier = Modifier,
    folder: File? = null,
    folderName: String = folder?.name ?: "",
    size: Dp = 32.dp,
    showCategoryBadge: Boolean = true
) {
    val folderType = remember(folderName) { FolderDesignHelper.detectFolderType(folderName) }
    val themeSpec = remember(folderType) { FolderDesignHelper.getThemeSpec(folderType) }

    Box(
        modifier = modifier.size(size),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = this.size.width
            val h = this.size.height

            val tabWidth = w * 0.44f
            val tabHeight = h * 0.22f
            val cornerRadius = w * 0.12f
            val smallCorner = w * 0.08f

            // 1. Back Plate with Top-Left Tab
            val backPlatePath = Path().apply {
                moveTo(0f, smallCorner)
                quadraticTo(0f, 0f, smallCorner, 0f)
                lineTo(tabWidth - smallCorner, 0f)
                cubicTo(
                    tabWidth + w * 0.04f, 0f,
                    tabWidth + w * 0.06f, tabHeight,
                    tabWidth + w * 0.12f, tabHeight
                )
                lineTo(w - smallCorner, tabHeight)
                quadraticTo(w, tabHeight, w, tabHeight + smallCorner)
                lineTo(w, h - cornerRadius)
                quadraticTo(w, h, w - cornerRadius, h)
                lineTo(cornerRadius, h)
                quadraticTo(0f, h, 0f, h - cornerRadius)
                close()
            }
            drawPath(
                path = backPlatePath,
                brush = Brush.verticalGradient(
                    colors = listOf(themeSpec.backColorTop, themeSpec.backColorBottom),
                    startY = 0f,
                    endY = h
                )
            )

            // 2. Inner Document Peek
            val sheetMarginLeft = w * 0.12f
            val sheetMarginRight = w * 0.12f
            val sheetTop = tabHeight * 0.72f
            val sheetHeight = h * 0.42f
            val sheetCorner = w * 0.05f

            val sheetPath = Path().apply {
                addRoundRect(
                    RoundRect(
                        left = sheetMarginLeft,
                        top = sheetTop,
                        right = w - sheetMarginRight,
                        bottom = sheetTop + sheetHeight,
                        topLeftCornerRadius = CornerRadius(sheetCorner, sheetCorner),
                        topRightCornerRadius = CornerRadius(sheetCorner, sheetCorner),
                        bottomLeftCornerRadius = CornerRadius(0f, 0f),
                        bottomRightCornerRadius = CornerRadius(0f, 0f)
                    )
                )
            }
            drawPath(
                path = sheetPath,
                brush = Brush.verticalGradient(
                    colors = listOf(Color(0xFFFFFFFF), Color(0xFFF8FAFC)),
                    startY = sheetTop,
                    endY = sheetTop + sheetHeight
                )
            )
            val lineY1 = sheetTop + sheetHeight * 0.35f
            val lineY2 = sheetTop + sheetHeight * 0.60f
            drawLine(
                color = Color(0xFFCBD5E1).copy(alpha = 0.75f),
                start = Offset(sheetMarginLeft + w * 0.06f, lineY1),
                end = Offset(w - sheetMarginRight - w * 0.15f, lineY1),
                strokeWidth = (w * 0.025f).coerceAtLeast(1f),
                cap = StrokeCap.Round
            )
            drawLine(
                color = Color(0xFFCBD5E1).copy(alpha = 0.55f),
                start = Offset(sheetMarginLeft + w * 0.06f, lineY2),
                end = Offset(w - sheetMarginRight - w * 0.25f, lineY2),
                strokeWidth = (w * 0.025f).coerceAtLeast(1f),
                cap = StrokeCap.Round
            )

            // 3. Front Pocket / Flap
            val frontTopY = h * 0.30f
            val frontSlopeY = h * 0.35f
            val frontPath = Path().apply {
                moveTo(0f, frontTopY + smallCorner)
                quadraticTo(0f, frontTopY, smallCorner, frontTopY)
                cubicTo(
                    w * 0.35f, frontTopY - h * 0.01f,
                    w * 0.65f, frontSlopeY + h * 0.01f,
                    w - smallCorner, frontSlopeY
                )
                quadraticTo(w, frontSlopeY, w, frontSlopeY + smallCorner)
                lineTo(w, h - cornerRadius)
                quadraticTo(w, h, w - cornerRadius, h)
                lineTo(cornerRadius, h)
                quadraticTo(0f, h, 0f, h - cornerRadius)
                close()
            }
            drawPath(
                path = frontPath,
                brush = Brush.verticalGradient(
                    colors = listOf(themeSpec.frontColorTop, themeSpec.frontColorBottom),
                    startY = frontTopY,
                    endY = h
                )
            )

            // Specular highlight along front top edge
            val highlightPath = Path().apply {
                moveTo(smallCorner, frontTopY + 1f)
                cubicTo(
                    w * 0.35f, frontTopY - h * 0.01f + 1f,
                    w * 0.65f, frontSlopeY + h * 0.01f + 1f,
                    w - smallCorner, frontSlopeY + 1f
                )
            }
            drawPath(
                path = highlightPath,
                brush = Brush.horizontalGradient(
                    colors = listOf(
                        Color.White.copy(alpha = 0.85f),
                        Color.White.copy(alpha = 0.35f),
                        Color.Transparent
                    )
                ),
                style = Stroke(width = (w * 0.035f).coerceAtLeast(1f), cap = StrokeCap.Round)
            )

            // Subtle bottom bevel
            val bottomBevelPath = Path().apply {
                moveTo(cornerRadius, h - 1.5f)
                lineTo(w - cornerRadius, h - 1.5f)
            }
            drawPath(
                path = bottomBevelPath,
                color = Color.Black.copy(alpha = 0.15f),
                style = Stroke(width = (w * 0.03f).coerceAtLeast(1f), cap = StrokeCap.Round)
            )
        }

        // 4. Center Category Badge
        if (showCategoryBadge && themeSpec.badgeIcon != null) {
            val badgeSize = (size.value * 0.38f).dp.coerceAtLeast(13.dp)
            val iconSize = (badgeSize.value * 0.72f).dp
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .offset(y = (size.value * 0.10f).dp)
                    .size(badgeSize)
                    .background(color = Color.White.copy(alpha = 0.28f), shape = CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = themeSpec.badgeIcon,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(iconSize)
                )
            }
        }
    }
}


@Composable
fun liquidScrollbarStyle(): ScrollbarStyle {
    val isDark = LocalDarkTheme.current
    return defaultScrollbarStyle().copy(
        minimalHeight = 32.dp,
        thickness = 9.dp,
        shape = RoundedCornerShape(6.dp),
        hoverDurationMillis = 250,
        unhoverColor = if (isDark) Color(0x55A5B4FC) else Color(0x444F46E5),
        hoverColor = if (isDark) Color(0xB8818CF8) else Color(0xAA4F46E5)
    )
}

@Composable
fun BoxScope.LiquidVerticalScrollbar(
    scrollState: ScrollState,
    modifier: Modifier = Modifier
) {
    VerticalScrollbar(
        adapter = rememberScrollbarAdapter(scrollState),
        style = liquidScrollbarStyle(),
        modifier = modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(vertical = 4.dp, horizontal = 2.dp)
    )
}

@Composable
fun BoxScope.LiquidVerticalScrollbar(
    listState: LazyListState,
    modifier: Modifier = Modifier
) {
    VerticalScrollbar(
        adapter = rememberScrollbarAdapter(listState),
        style = liquidScrollbarStyle(),
        modifier = modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(vertical = 4.dp, horizontal = 2.dp)
    )
}

@Composable
fun BoxScope.LiquidVerticalScrollbar(
    gridState: LazyGridState,
    modifier: Modifier = Modifier
) {
    VerticalScrollbar(
        adapter = rememberScrollbarAdapter(gridState),
        style = liquidScrollbarStyle(),
        modifier = modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(vertical = 4.dp, horizontal = 2.dp)
    )
}

/**
 * Enables keyboard Up / Down / PageUp / PageDown / Home / End smooth scrolling for LazyColumn lists.
 */
fun Modifier.keyboardListScroll(
    state: LazyListState,
    scope: CoroutineScope,
    totalItems: Int,
    focusRequester: FocusRequester? = null,
    stepPx: Float = 96f,
    pagePx: Float = 420f
): Modifier {
    var mod = this
    if (focusRequester != null) mod = mod.focusRequester(focusRequester)
    return mod
        .focusable()
        .onPreviewKeyEvent { ev ->
            if (ev.type != KeyEventType.KeyDown || totalItems <= 0) return@onPreviewKeyEvent false
            when (ev.key) {
                Key.DirectionDown -> { scope.launch { state.animateScrollBy(stepPx) }; true }
                Key.DirectionUp -> { scope.launch { state.animateScrollBy(-stepPx) }; true }
                Key.PageDown -> { scope.launch { state.animateScrollBy(pagePx) }; true }
                Key.PageUp -> { scope.launch { state.animateScrollBy(-pagePx) }; true }
                Key.MoveHome -> { scope.launch { state.animateScrollToItem(0) }; true }
                Key.MoveEnd -> { scope.launch { state.animateScrollToItem((totalItems - 1).coerceAtLeast(0)) }; true }
                else -> false
            }
        }
}

/**
 * Enables keyboard Up / Down / PageUp / PageDown / Home / End smooth scrolling for LazyVerticalGrid.
 */
fun Modifier.keyboardGridScroll(
    state: LazyGridState,
    scope: CoroutineScope,
    totalItems: Int,
    focusRequester: FocusRequester? = null,
    stepPx: Float = 120f,
    pagePx: Float = 440f
): Modifier {
    var mod = this
    if (focusRequester != null) mod = mod.focusRequester(focusRequester)
    return mod
        .focusable()
        .onPreviewKeyEvent { ev ->
            if (ev.type != KeyEventType.KeyDown || totalItems <= 0) return@onPreviewKeyEvent false
            when (ev.key) {
                Key.DirectionDown -> { scope.launch { state.animateScrollBy(stepPx) }; true }
                Key.DirectionUp -> { scope.launch { state.animateScrollBy(-stepPx) }; true }
                Key.PageDown -> { scope.launch { state.animateScrollBy(pagePx) }; true }
                Key.PageUp -> { scope.launch { state.animateScrollBy(-pagePx) }; true }
                Key.MoveHome -> { scope.launch { state.animateScrollToItem(0) }; true }
                Key.MoveEnd -> { scope.launch { state.animateScrollToItem((totalItems - 1).coerceAtLeast(0)) }; true }
                else -> false
            }
        }
}

/**
 * Enables keyboard Up / Down / PageUp / PageDown / Home / End smooth scrolling for verticalScroll Columns.
 */
fun Modifier.keyboardColumnScroll(
    state: ScrollState,
    scope: CoroutineScope,
    focusRequester: FocusRequester? = null,
    stepPx: Int = 96,
    pagePx: Int = 420,
    allowHomeEnd: Boolean = true
): Modifier {
    var mod = this
    if (focusRequester != null) mod = mod.focusRequester(focusRequester)
    return mod
        .focusable()
        .onPreviewKeyEvent { ev ->
            if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
            when (ev.key) {
                Key.DirectionDown -> { scope.launch { state.animateScrollTo((state.value + stepPx).coerceAtMost(state.maxValue)) }; true }
                Key.DirectionUp -> { scope.launch { state.animateScrollTo((state.value - stepPx).coerceAtLeast(0)) }; true }
                Key.PageDown -> { scope.launch { state.animateScrollTo((state.value + pagePx).coerceAtMost(state.maxValue)) }; true }
                Key.PageUp -> { scope.launch { state.animateScrollTo((state.value - pagePx).coerceAtLeast(0)) }; true }
                Key.MoveHome -> if (allowHomeEnd) { scope.launch { state.animateScrollTo(0) }; true } else false
                Key.MoveEnd -> if (allowHomeEnd) { scope.launch { state.animateScrollTo(state.maxValue) }; true } else false
                else -> false
            }
        }
}
