package com.angitq.toolbox.desktop.ui

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke

internal fun DrawScope.drawLayeredDocumentCanvas(
    type: DocumentFileIconType,
    palette: DocumentIconPalette,
    hasBottomBadge: Boolean
) {
    val w = size.width
    val h = size.height

    val docW = w * 0.72f
    val docH = h * 0.86f
    val docLeft = (w - docW) * 0.5f + w * 0.025f
    val docTop = (h - docH) * 0.5f - h * 0.015f
    val docRight = docLeft + docW
    val docBottom = docTop + docH

    val cornerR = docW * 0.145f
    val foldSize = docW * 0.285f
    val strokeWidth = (w * 0.022f).coerceIn(1f, 2.4f)

    // 1. Vibrant Layered Back Stack Sheet (offset left-bottom to give 3D depth like ModernFolderIcon)
    val backOffsetX = docW * 0.10f
    val backOffsetY = docH * 0.05f
    val backSheetRect = RoundRect(
        left = (docLeft - backOffsetX).coerceAtLeast(w * 0.04f),
        top = docTop + backOffsetY,
        right = docRight - backOffsetX * 0.50f,
        bottom = (docBottom + backOffsetY * 0.65f).coerceAtMost(h * 0.96f),
        cornerRadius = CornerRadius(cornerR * 0.92f, cornerR * 0.92f)
    )
    drawPath(
        path = Path().apply { addRoundRect(backSheetRect) },
        brush = Brush.verticalGradient(
            colors = listOf(palette.backSheetTop, palette.backSheetBottom),
            startY = backSheetRect.top,
            endY = backSheetRect.bottom
        )
    )

    // 2. Main Front Document Sheet with Top-Right Dog-Ear Cut
    val mainSheetPath = Path().apply {
        moveTo(docLeft + cornerR, docTop)
        lineTo(docRight - foldSize, docTop)
        lineTo(docRight, docTop + foldSize)
        lineTo(docRight, docBottom - cornerR)
        quadraticTo(docRight, docBottom, docRight - cornerR, docBottom)
        lineTo(docLeft + cornerR, docBottom)
        quadraticTo(docLeft, docBottom, docLeft, docBottom - cornerR)
        lineTo(docLeft, docTop + cornerR)
        quadraticTo(docLeft, docTop, docLeft + cornerR, docTop)
        close()
    }

    drawPath(
        path = mainSheetPath,
        brush = Brush.verticalGradient(
            colors = listOf(palette.paperTop, palette.paperBottom),
            startY = docTop,
            endY = docBottom
        )
    )

    // Specular highlight along the front sheet's top edge
    drawLine(
        color = palette.topSheen,
        start = Offset(docLeft + cornerR * 0.9f, docTop + strokeWidth * 0.85f),
        end = Offset(docRight - foldSize - strokeWidth, docTop + strokeWidth * 0.85f),
        strokeWidth = strokeWidth * 0.95f,
        cap = StrokeCap.Round
    )

    // Crisp colored hairline stroke for paper definition
    drawPath(
        path = mainSheetPath,
        color = palette.paperBorder,
        style = Stroke(width = strokeWidth)
    )

    // 3. Vibrant Colored Crease Tint Under Folded Corner Flap (no black/gray muddiness)
    val foldTintPath = Path().apply {
        moveTo(docRight - foldSize, docTop + foldSize * 0.30f)
        lineTo(docRight - foldSize + foldSize * 0.14f, docTop + foldSize + foldSize * 0.20f)
        lineTo(docRight, docTop + foldSize + foldSize * 0.20f)
        lineTo(docRight, docTop + foldSize)
        close()
    }
    drawPath(
        path = foldTintPath,
        color = palette.foldTintShadow
    )

    // 4. Folded Top-Right Dog-Ear Triangle
    val foldCornerR = foldSize * 0.24f
    val foldPath = Path().apply {
        moveTo(docRight - foldSize, docTop)
        lineTo(docRight - foldSize, docTop + foldSize - foldCornerR)
        quadraticTo(
            docRight - foldSize,
            docTop + foldSize,
            docRight - foldSize + foldCornerR,
            docTop + foldSize
        )
        lineTo(docRight, docTop + foldSize)
        close()
    }
    drawPath(
        path = foldPath,
        brush = Brush.linearGradient(
            colors = listOf(palette.foldTop, palette.foldBottom),
            start = Offset(docRight - foldSize, docTop),
            end = Offset(docRight, docTop + foldSize)
        )
    )

    // 5. Format-Specific Interior Artwork
    val contentLeft = docLeft + docW * 0.15f
    val contentRight = docRight - docW * 0.15f
    val contentTop = docTop + docH * 0.16f
    val contentBottom = if (hasBottomBadge) docBottom - docH * 0.30f else docBottom - docH * 0.16f
    val contentW = contentRight - contentLeft
    val contentH = (contentBottom - contentTop).coerceAtLeast(docH * 0.28f)

    when (type) {
        DocumentFileIconType.PDF -> drawPdfInteriorMotif(
            left = contentLeft,
            top = contentTop,
            width = contentW,
            height = contentH,
            docWidth = docW,
            palette = palette,
            hasBottomBadge = hasBottomBadge
        )

        DocumentFileIconType.TXT -> drawTxtInteriorMotif(
            left = contentLeft,
            top = contentTop,
            width = contentW,
            height = contentH,
            docWidth = docW,
            palette = palette,
            hasBottomBadge = hasBottomBadge
        )

        DocumentFileIconType.WORD -> drawWordInteriorMotif(
            left = contentLeft,
            top = contentTop,
            width = contentW,
            height = contentH,
            docWidth = docW,
            palette = palette,
            hasBottomBadge = hasBottomBadge
        )

        DocumentFileIconType.EXCEL -> drawExcelInteriorMotif(
            left = contentLeft,
            top = contentTop,
            width = contentW,
            height = contentH,
            docWidth = docW,
            palette = palette,
            hasBottomBadge = hasBottomBadge
        )

        DocumentFileIconType.PPT -> drawPptInteriorMotif(
            left = contentLeft,
            top = contentTop,
            width = contentW,
            height = contentH,
            docWidth = docW,
            palette = palette,
            hasBottomBadge = hasBottomBadge
        )
    }
}

private fun DrawScope.drawPdfInteriorMotif(
    left: Float,
    top: Float,
    width: Float,
    height: Float,
    docWidth: Float,
    palette: DocumentIconPalette,
    hasBottomBadge: Boolean
) {
    val lineStroke = (docWidth * 0.056f).coerceIn(1.2f, 3.6f)

    val emblemSize = (width * 0.36f).coerceAtMost(height * 0.44f)
    val emblemRect = Rect(
        left = left,
        top = top,
        right = left + emblemSize,
        bottom = top + emblemSize
    )
    drawRoundRect(
        color = palette.accentSoft,
        topLeft = emblemRect.topLeft,
        size = Size(emblemRect.width, emblemRect.height),
        cornerRadius = CornerRadius(emblemSize * 0.24f, emblemSize * 0.24f)
    )

    val cx = emblemRect.center.x
    val cy = emblemRect.center.y
    val r = emblemSize * 0.29f
    val ribbonPath = Path().apply {
        moveTo(cx - r * 0.78f, cy + r * 0.62f)
        cubicTo(
            cx - r * 0.18f, cy + r * 0.25f,
            cx - r * 0.12f, cy - r * 0.85f,
            cx + r * 0.05f, cy - r * 0.72f
        )
        cubicTo(
            cx + r * 0.28f, cy - r * 0.52f,
            cx + r * 0.20f, cy + r * 0.12f,
            cx + r * 0.82f, cy + r * 0.24f
        )
        cubicTo(
            cx + r * 0.45f, cy + r * 0.56f,
            cx - r * 0.35f, cy + r * 0.48f,
            cx - r * 0.78f, cy + r * 0.62f
        )
    }
    drawPath(
        path = ribbonPath,
        color = palette.accentPrimary,
        style = Stroke(
            width = (lineStroke * 0.82f).coerceIn(1.1f, 2.8f),
            cap = StrokeCap.Round
        )
    )

    val sideLineX = emblemRect.right + width * 0.11f
    val sideLineEnd = left + width * 0.74f
    if (sideLineEnd > sideLineX + lineStroke) {
        drawLine(
            color = palette.linePrimary,
            start = Offset(sideLineX, top + emblemSize * 0.34f),
            end = Offset(sideLineEnd, top + emblemSize * 0.34f),
            strokeWidth = lineStroke * 0.92f,
            cap = StrokeCap.Round
        )
        drawLine(
            color = palette.lineSecondary,
            start = Offset(sideLineX, top + emblemSize * 0.74f),
            end = Offset(sideLineX + (sideLineEnd - sideLineX) * 0.76f, top + emblemSize * 0.74f),
            strokeWidth = lineStroke * 0.84f,
            cap = StrokeCap.Round
        )
    }

    val bodyStartY = emblemRect.bottom + height * 0.22f
    val lineGap = height * 0.22f
    drawLine(
        color = palette.lineSecondary,
        start = Offset(left, bodyStartY),
        end = Offset(left + width, bodyStartY),
        strokeWidth = lineStroke * 0.86f,
        cap = StrokeCap.Round
    )
    if (!hasBottomBadge) {
        drawLine(
            color = palette.lineSecondary,
            start = Offset(left, bodyStartY + lineGap),
            end = Offset(left + width * 0.78f, bodyStartY + lineGap),
            strokeWidth = lineStroke * 0.86f,
            cap = StrokeCap.Round
        )
        val barTop = bodyStartY + lineGap * 1.75f
        drawRoundRect(
            color = palette.accentPrimary,
            topLeft = Offset(left, barTop),
            size = Size(width * 0.56f, lineStroke * 1.25f),
            cornerRadius = CornerRadius(lineStroke, lineStroke)
        )
    } else {
        drawLine(
            color = palette.linePrimary.copy(alpha = palette.linePrimary.alpha * 0.75f),
            start = Offset(left, bodyStartY + lineGap),
            end = Offset(left + width * 0.72f, bodyStartY + lineGap),
            strokeWidth = lineStroke * 0.86f,
            cap = StrokeCap.Round
        )
    }
}

private fun DrawScope.drawTxtInteriorMotif(
    left: Float,
    top: Float,
    width: Float,
    height: Float,
    docWidth: Float,
    palette: DocumentIconPalette,
    hasBottomBadge: Boolean
) {
    val lineStroke = (docWidth * 0.056f).coerceIn(1.2f, 3.6f)

    val railX = left + width * 0.04f
    val railBottom = top + height * (if (hasBottomBadge) 0.92f else 0.96f)
    drawLine(
        color = palette.accentSecondary.copy(alpha = 0.72f),
        start = Offset(railX, top + lineStroke * 0.2f),
        end = Offset(railX, railBottom),
        strokeWidth = (lineStroke * 0.72f).coerceIn(1f, 2.4f),
        cap = StrokeCap.Round
    )

    val textStartX = railX + width * 0.14f
    val maxLineW = (left + width) - textStartX
    val lineCount = 4
    val stepY = (railBottom - top - lineStroke) / (lineCount - 1)

    val y0 = top + lineStroke * 0.5f
    drawLine(
        color = palette.accentPrimary,
        start = Offset(textStartX, y0),
        end = Offset(textStartX + maxLineW * 0.62f, y0),
        strokeWidth = lineStroke * 0.96f,
        cap = StrokeCap.Round
    )

    val y1 = y0 + stepY
    drawLine(
        color = palette.lineSecondary,
        start = Offset(textStartX, y1),
        end = Offset(textStartX + maxLineW * 0.98f, y1),
        strokeWidth = lineStroke * 0.86f,
        cap = StrokeCap.Round
    )

    val y2 = y0 + stepY * 2f
    drawLine(
        color = palette.lineSecondary,
        start = Offset(textStartX, y2),
        end = Offset(textStartX + maxLineW * 0.84f, y2),
        strokeWidth = lineStroke * 0.86f,
        cap = StrokeCap.Round
    )

    val y3 = y0 + stepY * 3f
    val lastEnd = textStartX + maxLineW * 0.50f
    drawLine(
        color = palette.linePrimary,
        start = Offset(textStartX, y3),
        end = Offset(lastEnd, y3),
        strokeWidth = lineStroke * 0.86f,
        cap = StrokeCap.Round
    )

    val caretX = lastEnd + maxLineW * 0.11f
    val caretHalfH = lineStroke * 0.85f
    drawLine(
        color = palette.accentSecondary,
        start = Offset(caretX, y3 - caretHalfH),
        end = Offset(caretX, y3 + caretHalfH),
        strokeWidth = (lineStroke * 0.68f).coerceIn(1f, 2.4f),
        cap = StrokeCap.Round
    )
}

private fun DrawScope.drawWordInteriorMotif(
    left: Float,
    top: Float,
    width: Float,
    height: Float,
    docWidth: Float,
    palette: DocumentIconPalette,
    hasBottomBadge: Boolean
) {
    val lineStroke = (docWidth * 0.056f).coerceIn(1.2f, 3.6f)

    // Royal sapphire "W" monogram tile on upper-left
    val tileSize = (width * 0.41f).coerceAtMost(height * 0.48f)
    val tileRect = Rect(
        left = left,
        top = top,
        right = left + tileSize,
        bottom = top + tileSize
    )
    drawRoundRect(
        brush = Brush.linearGradient(
            colors = listOf(palette.accentSecondary, palette.accentPrimary),
            start = tileRect.topLeft,
            end = tileRect.bottomRight
        ),
        topLeft = tileRect.topLeft,
        size = Size(tileRect.width, tileRect.height),
        cornerRadius = CornerRadius(tileSize * 0.24f, tileSize * 0.24f)
    )

    // Crisp white vector "W" inside the tile
    val padX = tileSize * 0.20f
    val padY = tileSize * 0.27f
    val wTop = tileRect.top + padY
    val wBottom = tileRect.bottom - padY
    val wMidY = tileRect.top + tileSize * 0.46f
    val wSpan = tileSize - padX * 2f
    val wPath = Path().apply {
        moveTo(tileRect.left + padX, wTop)
        lineTo(tileRect.left + padX + wSpan * 0.23f, wBottom)
        lineTo(tileRect.left + padX + wSpan * 0.50f, wMidY)
        lineTo(tileRect.left + padX + wSpan * 0.77f, wBottom)
        lineTo(tileRect.right - padX, wTop)
    }
    drawPath(
        path = wPath,
        color = Color.White,
        style = Stroke(
            width = (lineStroke * 0.74f).coerceIn(1.1f, 2.6f),
            cap = StrokeCap.Round,
            join = StrokeJoin.Round
        )
    )

    // Two aligned header lines next to the "W" tile (clearing the dog-ear fold)
    val sideLineX = tileRect.right + width * 0.11f
    val sideLineEnd = left + width * 0.78f
    if (sideLineEnd > sideLineX + lineStroke) {
        drawLine(
            color = palette.linePrimary,
            start = Offset(sideLineX, top + tileSize * 0.30f),
            end = Offset(sideLineEnd, top + tileSize * 0.30f),
            strokeWidth = lineStroke * 0.90f,
            cap = StrokeCap.Round
        )
        drawLine(
            color = palette.lineSecondary,
            start = Offset(sideLineX, top + tileSize * 0.72f),
            end = Offset(sideLineX + (sideLineEnd - sideLineX) * 0.78f, top + tileSize * 0.72f),
            strokeWidth = lineStroke * 0.84f,
            cap = StrokeCap.Round
        )
    }

    // Structured rich-text paragraph lines below the header
    val bodyStartY = tileRect.bottom + height * 0.21f
    val lineGap = height * 0.22f
    drawLine(
        color = palette.lineSecondary,
        start = Offset(left, bodyStartY),
        end = Offset(left + width, bodyStartY),
        strokeWidth = lineStroke * 0.86f,
        cap = StrokeCap.Round
    )
    if (!hasBottomBadge) {
        drawLine(
            color = palette.lineSecondary,
            start = Offset(left, bodyStartY + lineGap),
            end = Offset(left + width * 0.82f, bodyStartY + lineGap),
            strokeWidth = lineStroke * 0.86f,
            cap = StrokeCap.Round
        )
        val barTop = bodyStartY + lineGap * 1.72f
        drawRoundRect(
            color = palette.accentPrimary,
            topLeft = Offset(left, barTop),
            size = Size(width * 0.56f, lineStroke * 1.25f),
            cornerRadius = CornerRadius(lineStroke, lineStroke)
        )
    } else {
        drawLine(
            color = palette.linePrimary.copy(alpha = palette.linePrimary.alpha * 0.78f),
            start = Offset(left, bodyStartY + lineGap),
            end = Offset(left + width * 0.74f, bodyStartY + lineGap),
            strokeWidth = lineStroke * 0.86f,
            cap = StrokeCap.Round
        )
    }
}

private fun DrawScope.drawExcelInteriorMotif(
    left: Float,
    top: Float,
    width: Float,
    height: Float,
    docWidth: Float,
    palette: DocumentIconPalette,
    hasBottomBadge: Boolean
) {
    val gridStroke = (docWidth * 0.040f).coerceIn(0.95f, 2.3f)
    val gridTop = top + height * 0.14f
    val gridBottom = top + height * (if (hasBottomBadge) 0.94f else 0.92f)
    val gridH = (gridBottom - gridTop).coerceAtLeast(height * 0.58f)
    val gridCorner = (width * 0.12f).coerceIn(2f, 6f)

    // Soft mint table base
    drawRoundRect(
        color = palette.accentSoft.copy(alpha = 0.70f),
        topLeft = Offset(left, gridTop),
        size = Size(width, gridH),
        cornerRadius = CornerRadius(gridCorner, gridCorner)
    )

    // Vibrant emerald table header row
    val headerH = gridH * 0.34f
    val headerPath = Path().apply {
        addRoundRect(
            RoundRect(
                left = left,
                top = gridTop,
                right = left + width,
                bottom = gridTop + headerH,
                topLeftCornerRadius = CornerRadius(gridCorner, gridCorner),
                topRightCornerRadius = CornerRadius(gridCorner, gridCorner),
                bottomLeftCornerRadius = CornerRadius(0f, 0f),
                bottomRightCornerRadius = CornerRadius(0f, 0f)
            )
        )
    }
    drawPath(
        path = headerPath,
        brush = Brush.horizontalGradient(
            colors = listOf(palette.accentSecondary, palette.accentPrimary),
            startX = left,
            endX = left + width
        )
    )

    // Highlighted active cell in middle-left column for unmistakable spreadsheet feel
    val row2Top = gridTop + headerH
    val dataRowH = (gridH - headerH) * 0.5f
    val col1X = left + width * 0.36f
    val col2X = left + width * 0.68f
    drawRect(
        color = palette.accentSecondary.copy(alpha = 0.30f),
        topLeft = Offset(col1X, row2Top),
        size = Size(col2X - col1X, dataRowH)
    )

    // Crisp horizontal & vertical grid dividers
    val row3Top = row2Top + dataRowH
    drawLine(
        color = palette.linePrimary,
        start = Offset(left, row3Top),
        end = Offset(left + width, row3Top),
        strokeWidth = gridStroke
    )
    drawLine(
        color = palette.linePrimary,
        start = Offset(col1X, row2Top),
        end = Offset(col1X, gridTop + gridH),
        strokeWidth = gridStroke
    )
    drawLine(
        color = palette.lineSecondary,
        start = Offset(col2X, row2Top),
        end = Offset(col2X, gridTop + gridH),
        strokeWidth = gridStroke
    )

    // Subtle white ticks inside the emerald header to suggest column headers
    drawLine(
        color = Color.White.copy(alpha = 0.65f),
        start = Offset(col1X, gridTop + headerH * 0.22f),
        end = Offset(col1X, gridTop + headerH * 0.78f),
        strokeWidth = gridStroke * 0.85f,
        cap = StrokeCap.Round
    )
    drawLine(
        color = Color.White.copy(alpha = 0.65f),
        start = Offset(col2X, gridTop + headerH * 0.22f),
        end = Offset(col2X, gridTop + headerH * 0.78f),
        strokeWidth = gridStroke * 0.85f,
        cap = StrokeCap.Round
    )

    // Crisp emerald outer table border
    drawRoundRect(
        color = palette.accentPrimary.copy(alpha = 0.75f),
        topLeft = Offset(left, gridTop),
        size = Size(width, gridH),
        cornerRadius = CornerRadius(gridCorner, gridCorner),
        style = Stroke(width = gridStroke)
    )
}

private fun DrawScope.drawPptInteriorMotif(
    left: Float,
    top: Float,
    width: Float,
    height: Float,
    docWidth: Float,
    palette: DocumentIconPalette,
    hasBottomBadge: Boolean
) {
    val lineStroke = (docWidth * 0.056f).coerceIn(1.2f, 3.6f)

    // Top slide title bar (kept clear of the folded corner)
    val titleY = top + lineStroke * 0.55f
    drawLine(
        color = palette.accentPrimary,
        start = Offset(left, titleY),
        end = Offset(left + width * 0.62f, titleY),
        strokeWidth = lineStroke * 0.96f,
        cap = StrokeCap.Round
    )

    // Left: vibrant presentation pie-chart emblem
    val chartTop = titleY + height * 0.16f
    val chartBottom = top + height * (if (hasBottomBadge) 0.94f else 0.86f)
    val chartAvailH = (chartBottom - chartTop).coerceAtLeast(width * 0.34f)
    val pieDiameter = (width * 0.46f).coerceAtMost(chartAvailH)
    val pieTopLeft = Offset(left, chartTop + (chartAvailH - pieDiameter) * 0.5f)
    val pieSize = Size(pieDiameter, pieDiameter)

    // Main sunset-orange 265° pie slice
    drawArc(
        color = palette.accentPrimary,
        startAngle = 5f,
        sweepAngle = 265f,
        useCenter = true,
        topLeft = pieTopLeft,
        size = pieSize
    )
    // Popped golden-tangerine 80° slice slightly offset top-right
    val popOffset = pieDiameter * 0.075f
    drawArc(
        color = palette.accentSecondary,
        startAngle = -85f,
        sweepAngle = 82f,
        useCenter = true,
        topLeft = Offset(pieTopLeft.x + popOffset, pieTopLeft.y - popOffset),
        size = pieSize
    )

    // Right: two slide bullet points beside the pie chart
    val bulletAreaX = pieTopLeft.x + pieDiameter + width * 0.12f
    val bulletDotR = (lineStroke * 0.48f).coerceIn(1f, 2.2f)
    val lineStartX = bulletAreaX + bulletDotR * 2.4f
    val lineEndX = left + width
    val row1Y = pieTopLeft.y + pieDiameter * 0.30f
    val row2Y = pieTopLeft.y + pieDiameter * 0.72f

    if (lineEndX > lineStartX + lineStroke * 0.5f) {
        drawCircle(
            color = palette.accentSecondary,
            radius = bulletDotR,
            center = Offset(bulletAreaX, row1Y)
        )
        drawLine(
            color = palette.linePrimary,
            start = Offset(lineStartX, row1Y),
            end = Offset(lineEndX, row1Y),
            strokeWidth = lineStroke * 0.84f,
            cap = StrokeCap.Round
        )

        drawCircle(
            color = palette.accentPrimary,
            radius = bulletDotR,
            center = Offset(bulletAreaX, row2Y)
        )
        drawLine(
            color = palette.lineSecondary,
            start = Offset(lineStartX, row2Y),
            end = Offset(lineStartX + (lineEndX - lineStartX) * 0.78f, row2Y),
            strokeWidth = lineStroke * 0.84f,
            cap = StrokeCap.Round
        )
    }

    if (!hasBottomBadge) {
        val barTop = chartBottom + height * 0.04f
        drawRoundRect(
            color = palette.accentPrimary,
            topLeft = Offset(left, barTop),
            size = Size(width * 0.58f, lineStroke * 1.15f),
            cornerRadius = CornerRadius(lineStroke, lineStroke)
        )
    }
}
