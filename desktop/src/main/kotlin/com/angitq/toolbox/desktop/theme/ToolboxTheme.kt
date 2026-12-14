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
import java.awt.image.BufferedImage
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

// Exact Android Theme.kt DarkColorScheme (AMOLED / OLED Pure Black)
private val DarkColorScheme = darkColorScheme(
    primary = Color(0xFF818CF8),          // Indigo light
    onPrimary = Color(0xFF000000),
    primaryContainer = Color(0xFF1E1B4B),
    onPrimaryContainer = Color(0xFFE0E7FF),
    secondary = Color(0xFF60A5FA),        // Blue light
    onSecondary = Color(0xFF000000),
    secondaryContainer = Color(0xFF1E3A8A),
    onSecondaryContainer = Color(0xFFDBEAFE),
    tertiary = Color(0xFFA78BFA),         // Purple light
    onTertiary = Color(0xFF000000),
    tertiaryContainer = Color(0xFF581C87),
    onTertiaryContainer = Color(0xFFF3E8FF),
    background = Color(0xFF000000),       // OLED Pure Black
    onBackground = Color(0xFFF8FAFC),
    surface = Color(0xF1121212),          // AMOLED Dark Surface
    onSurface = Color(0xFFF8FAFC),
    surfaceVariant = Color(0xFF1E1E24),
    onSurfaceVariant = Color(0xFFCBD5E1),
    outline = Color(0x4DD1D5DB),
    outlineVariant = Color(0x339CA3AF),
    error = Color(0xFFF87171),
    onError = Color(0xFF000000)
)

@Composable
fun AngiTQToolboxTheme(
    darkTheme: Boolean,
    content: @Composable () -> Unit
) {
    CompositionLocalProvider(LocalDarkTheme provides darkTheme) {
        MaterialTheme(
            colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme,
            content = content
        )
    }
}

object AppIconResources {
    val iconBufferedImage: BufferedImage? by lazy {
        runCatching {
            AppIconResources::class.java.getResourceAsStream("/app_icon.png")?.use { ImageIO.read(it) }
        }.getOrNull()
    }

    val iconBitmap: ImageBitmap? by lazy {
        iconBufferedImage?.toComposeImageBitmap()
    }

    val avatarBitmap: ImageBitmap? by lazy {
        runCatching {
            AppIconResources::class.java.getResourceAsStream("/app_avatar.png")?.use { ImageIO.read(it)?.toComposeImageBitmap() }
        }.getOrNull() ?: iconBitmap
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
    Box(modifier = modifier.background(bgBrush), content = content)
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
    val baseFill = if (isDark) Color(0xCC161822) else Color(0xE8FFFFFF)
    val topHighlight = if (isDark) Color(0x28FFFFFF) else Color(0x99FFFFFF)
    val borderBrush = Brush.verticalGradient(
        colors = if (isDark) {
            listOf(Color(0x40FFFFFF), Color(0x18FFFFFF))
        } else {
            listOf(Color(0xCCFFFFFF), Color(0x224F46E5))
        }
    )
    val surfaceBrush = Brush.verticalGradient(
        colors = listOf(
            accentTint?.copy(alpha = if (isDark) 0.14f else 0.08f) ?: topHighlight.copy(alpha = if (isDark) 0.06f else 0.96f),
            baseFill
        )
    )
    Column(
        modifier = modifier
            .clip(shape)
            .background(surfaceBrush)
            .border(BorderStroke(1.dp, borderBrush), shape),
        content = content
    )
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
    val bg = if (isDark) Color(0xE6141620) else Color(0xF0FFFFFF)
    val borderColor = if (isDark) Color(0x38A5B4FC) else Color(0x304F46E5)
    Surface(
        modifier = modifier,
        shape = shape,
        color = bg,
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
    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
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

/**
 * Synced 3D modern gradient folder icon inspired by Android ModernFolderIcon.kt.
 */
@Composable
fun ModernFolderIcon(
    modifier: Modifier = Modifier.size(32.dp),
    tintPrimary: Color = Color(0xFFF59E0B),
    tintSecondary: Color = Color(0xFFD97706)
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        // Back tab
        val backPath = Path().apply {
            moveTo(w * 0.08f, h * 0.22f)
            lineTo(w * 0.40f, h * 0.22f)
            lineTo(w * 0.50f, h * 0.32f)
            lineTo(w * 0.92f, h * 0.32f)
            lineTo(w * 0.92f, h * 0.84f)
            lineTo(w * 0.08f, h * 0.84f)
            close()
        }
        drawPath(backPath, color = tintSecondary)

        // Inner paper peek
        drawRoundRect(
            color = Color.White.copy(alpha = 0.82f),
            topLeft = Offset(w * 0.14f, h * 0.30f),
            size = Size(w * 0.72f, h * 0.16f),
            cornerRadius = CornerRadius(w * 0.06f, w * 0.06f)
        )

        // Front translucent gradient flap
        drawRoundRect(
            brush = Brush.verticalGradient(
                colors = listOf(tintPrimary.copy(alpha = 0.96f), tintSecondary)
            ),
            topLeft = Offset(w * 0.06f, h * 0.36f),
            size = Size(w * 0.88f, h * 0.50f),
            cornerRadius = CornerRadius(w * 0.12f, w * 0.12f)
        )

        // Subtle glass sheen line on top of front flap
        drawLine(
            color = Color.White.copy(alpha = 0.45f),
            start = Offset(w * 0.14f, h * 0.40f),
            end = Offset(w * 0.86f, h * 0.40f),
            strokeWidth = (h * 0.035f).coerceAtLeast(1f)
        )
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
    pagePx: Int = 420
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
                Key.MoveHome -> { scope.launch { state.animateScrollTo(0) }; true }
                Key.MoveEnd -> { scope.launch { state.animateScrollTo(state.maxValue) }; true }
                else -> false
            }
        }
}
