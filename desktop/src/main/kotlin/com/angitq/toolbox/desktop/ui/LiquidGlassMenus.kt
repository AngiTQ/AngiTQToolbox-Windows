package com.angitq.toolbox.desktop.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import com.angitq.toolbox.desktop.theme.LiquidVerticalScrollbar
import com.angitq.toolbox.desktop.theme.LocalDarkTheme

/**
 * Smart position provider for desktop context menus:
 * anchors at [anchorOffset] relative to anchor bounds and automatically clamps/flips
 * inside the window so top/bottom/right edges are never clipped.
 */
private class ClampedContextMenuPositionProvider(
    private val offsetPx: IntOffset,
    private val marginPx: Int
) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize
    ): IntOffset {
        val desiredX = anchorBounds.left + offsetPx.x
        val desiredY = anchorBounds.top + offsetPx.y

        val x = when {
            desiredX + popupContentSize.width <= windowSize.width - marginPx -> desiredX
            desiredX - popupContentSize.width >= marginPx -> desiredX - popupContentSize.width
            else -> (windowSize.width - popupContentSize.width - marginPx).coerceAtLeast(marginPx)
        }
        val y = when {
            desiredY + popupContentSize.height <= windowSize.height - marginPx -> desiredY
            desiredY - popupContentSize.height >= marginPx -> desiredY - popupContentSize.height
            else -> (windowSize.height - popupContentSize.height - marginPx).coerceAtLeast(marginPx)
        }
        return IntOffset(x.coerceAtLeast(marginPx), y.coerceAtLeast(marginPx))
    }
}

/**
 * Frosted LiquidGlass Context Menu matching AngiTQToolbox's signature visual language
 * (Light & Dark aware, multi-stop translucent glass, specular highlight border, top sheen,
 * ambient elevation shadow, optional header badge, and automatic vertical scrollbar).
 */
@Composable
fun LiquidGlassContextMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    offset: DpOffset = DpOffset.Zero,
    headerTitle: String? = null,
    headerSubtitle: String? = null,
    headerIcon: ImageVector? = null,
    minWidth: Dp = 224.dp,
    maxWidth: Dp = 286.dp,
    maxHeight: Dp = 470.dp,
    content: @Composable ColumnScope.() -> Unit
) {
    if (!expanded) return
    val isDark = LocalDarkTheme.current
    val density = LocalDensity.current
    val primary = MaterialTheme.colorScheme.primary
    val secondary = MaterialTheme.colorScheme.secondary
    val offsetPx = with(density) { IntOffset(offset.x.roundToPx(), offset.y.roundToPx()) }
    val marginPx = with(density) { 10.dp.roundToPx() }
    val positionProvider = remember(offsetPx, marginPx) {
        ClampedContextMenuPositionProvider(offsetPx, marginPx)
    }

    val shape = RoundedCornerShape(18.dp)
    val glassGradient = remember(isDark) {
        if (isDark) {
            Brush.verticalGradient(
                colors = listOf(
                    Color(0xF51A2036),
                    Color(0xF0151A2C),
                    Color(0xF5111626)
                )
            )
        } else {
            Brush.verticalGradient(
                colors = listOf(
                    Color(0xF7FFFFFF),
                    Color(0xF2F5F8FF),
                    Color(0xF5EDF2FF)
                )
            )
        }
    }
    val borderBrush = remember(isDark, primary, secondary) {
        if (isDark) {
            Brush.linearGradient(
                colors = listOf(
                    Color.White.copy(alpha = 0.28f),
                    primary.copy(alpha = 0.42f),
                    secondary.copy(alpha = 0.24f),
                    Color.White.copy(alpha = 0.10f)
                )
            )
        } else {
            Brush.linearGradient(
                colors = listOf(
                    Color.White.copy(alpha = 0.96f),
                    primary.copy(alpha = 0.28f),
                    secondary.copy(alpha = 0.18f),
                    Color.White.copy(alpha = 0.72f)
                )
            )
        }
    }
    val scrollState = rememberScrollState()

    Popup(
        popupPositionProvider = positionProvider,
        onDismissRequest = onDismissRequest,
        properties = PopupProperties(focusable = true)
    ) {
        Box(
            modifier = Modifier
                .widthIn(min = minWidth, max = maxWidth)
                .heightIn(max = maxHeight)
                .shadow(
                    elevation = if (isDark) 24.dp else 18.dp,
                    shape = shape,
                    ambientColor = if (isDark) Color(0xBB000000) else Color(0x453B4CCA),
                    spotColor = if (isDark) Color(0xCC000000) else Color(0x554F46E5)
                )
                .clip(shape)
                .background(glassGradient)
                .border(1.1.dp, borderBrush, shape)
        ) {
            // Subtle LiquidGlass specular sheen & aurora accent glow
            Canvas(modifier = Modifier.matchParentSize()) {
                // Top glass specular reflection band
                drawRoundRect(
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            Color.White.copy(alpha = if (isDark) 0.11f else 0.75f),
                            Color.Transparent
                        ),
                        startY = 0f,
                        endY = size.height * 0.22f
                    ),
                    topLeft = Offset.Zero,
                    size = Size(size.width, size.height * 0.22f),
                    cornerRadius = CornerRadius(18.dp.toPx(), 18.dp.toPx())
                )
                // Soft indigo corner aura
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            primary.copy(alpha = if (isDark) 0.14f else 0.08f),
                            Color.Transparent
                        ),
                        center = Offset(size.width * 0.92f, size.height * 0.08f),
                        radius = size.width * 0.65f
                    ),
                    center = Offset(size.width * 0.92f, size.height * 0.08f),
                    radius = size.width * 0.65f
                )
            }

            Column(modifier = Modifier.fillMaxWidth()) {
                if (!headerTitle.isNullOrBlank()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                Brush.horizontalGradient(
                                    colors = listOf(
                                        primary.copy(alpha = if (isDark) 0.16f else 0.10f),
                                        secondary.copy(alpha = if (isDark) 0.08f else 0.04f)
                                    )
                                )
                            )
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (headerIcon != null) {
                            Box(
                                modifier = Modifier
                                    .size(24.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(primary.copy(alpha = if (isDark) 0.26f else 0.15f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = headerIcon,
                                    contentDescription = null,
                                    tint = primary,
                                    modifier = Modifier.size(14.dp)
                                )
                            }
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = headerTitle,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (!headerSubtitle.isNullOrBlank()) {
                                Text(
                                    text = headerSubtitle,
                                    fontSize = 10.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                    LiquidGlassMenuDivider(verticalPadding = 0.dp)
                }

                Box(modifier = Modifier.fillMaxWidth().weight(1f, fill = false)) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(scrollState)
                            .padding(horizontal = 6.dp, vertical = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                        content = content
                    )
                    if (scrollState.maxValue > 0) {
                        LiquidVerticalScrollbar(scrollState)
                    }
                }
            }
        }
    }
}

/**
 * Single action row inside [LiquidGlassContextMenu] with glass hover pill,
 * color-tinted icon badge, crisp Chinese label, and optional shortcut pill.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun LiquidGlassContextMenuItem(
    text: String,
    icon: ImageVector,
    onClick: () -> Unit,
    shortcut: String? = null,
    tint: Color? = null,
    destructive: Boolean = false,
    selected: Boolean = false,
    enabled: Boolean = true
) {
    val isDark = LocalDarkTheme.current
    var hovered by remember { mutableStateOf(false) }

    val effectiveAccent = when {
        destructive -> MaterialTheme.colorScheme.error
        tint != null -> tint
        selected -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.primary
    }
    val textColor = when {
        !enabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
        destructive -> MaterialTheme.colorScheme.error
        tint != null -> tint
        selected -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.onSurface
    }

    val targetBg = when {
        !enabled -> Color.Transparent
        hovered && destructive -> MaterialTheme.colorScheme.error.copy(alpha = if (isDark) 0.22f else 0.13f)
        hovered -> effectiveAccent.copy(alpha = if (isDark) 0.22f else 0.13f)
        selected -> effectiveAccent.copy(alpha = if (isDark) 0.15f else 0.09f)
        else -> Color.Transparent
    }
    val bgColor by animateColorAsState(targetBg, animationSpec = tween(120))
    val borderColor = when {
        hovered && enabled -> effectiveAccent.copy(alpha = if (isDark) 0.38f else 0.24f)
        selected -> effectiveAccent.copy(alpha = if (isDark) 0.28f else 0.18f)
        else -> Color.Transparent
    }
    val iconChipBg = when {
        destructive -> MaterialTheme.colorScheme.error.copy(alpha = if (isDark) 0.20f else 0.11f)
        hovered || selected -> effectiveAccent.copy(alpha = if (isDark) 0.26f else 0.16f)
        else -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = if (isDark) 0.55f else 0.72f)
    }
    val iconTint = when {
        !enabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
        destructive -> MaterialTheme.colorScheme.error
        tint != null -> tint
        hovered || selected -> effectiveAccent
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(11.dp))
            .background(bgColor)
            .border(0.8.dp, borderColor, RoundedCornerShape(11.dp))
            .onPointerEvent(PointerEventType.Enter) { hovered = true }
            .onPointerEvent(PointerEventType.Exit) { hovered = false }
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(9.dp)
    ) {
        Box(
            modifier = Modifier
                .size(25.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(iconChipBg),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(15.dp)
            )
        }
        Text(
            text = text,
            fontSize = 12.5.sp,
            fontWeight = if (hovered || selected || destructive) FontWeight.SemiBold else FontWeight.Medium,
            color = textColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        if (!shortcut.isNullOrBlank()) {
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = if (isDark) 0.65f else 0.78f)
            ) {
                Text(
                    text = shortcut,
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.5.dp)
                )
            }
        }
    }
}

@Composable
fun LiquidGlassMenuDivider(verticalPadding: Dp = 3.dp) {
    val isDark = LocalDarkTheme.current
    val lineColor = if (isDark) Color.White.copy(alpha = 0.14f) else Color(0xFF4F46E5).copy(alpha = 0.14f)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = verticalPadding, horizontal = 8.dp)
            .height(1.dp)
            .background(
                Brush.horizontalGradient(
                    colors = listOf(Color.Transparent, lineColor, lineColor, Color.Transparent)
                )
            )
    )
}
