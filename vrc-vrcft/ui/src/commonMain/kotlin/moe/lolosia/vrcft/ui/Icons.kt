package moe.lolosia.vrcft.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** 对应 WinUI 原生界面用到的 Segoe Fluent 图标；wasm 下没有图标字体，用矢量绘制。 */
internal enum class FluentGlyph {
    HOME,
    LIST,
    DOCUMENT,
    PENCIL,
    OSC,
    AVATAR,
    WARNING,
    COPY,
    INFO,
}

@Composable
internal fun FluentIcon(
    glyph: FluentGlyph,
    tint: Color,
    modifier: Modifier = Modifier,
    size: Dp = 16.dp,
) {
    Canvas(modifier = modifier.size(size)) {
        val strokeWidth = (size.toPx() / 16f) * 1.35f
        val stroke = Stroke(width = strokeWidth, cap = StrokeCap.Round, join = StrokeJoin.Round)
        when (glyph) {
            FluentGlyph.HOME -> drawHome(tint, stroke)
            FluentGlyph.LIST -> drawList(tint, strokeWidth)
            FluentGlyph.DOCUMENT -> drawDocument(tint, stroke)
            FluentGlyph.PENCIL -> drawPencil(tint, stroke)
            FluentGlyph.OSC -> drawOsc(tint, strokeWidth)
            FluentGlyph.AVATAR -> drawAvatar(tint, stroke, strokeWidth)
            FluentGlyph.WARNING -> drawWarning(tint, stroke)
            FluentGlyph.COPY -> drawCopy(tint, stroke)
            FluentGlyph.INFO -> drawInfo(tint, strokeWidth)
        }
    }
}

private fun DrawScope.drawHome(tint: Color, stroke: Stroke) {
    val w = size.width
    val h = size.height
    val roof = Path().apply {
        moveTo(0.08f * w, 0.48f * h)
        lineTo(0.5f * w, 0.1f * h)
        lineTo(0.92f * w, 0.48f * h)
    }
    drawPath(roof, color = tint, style = stroke)
    val body = Path().apply {
        moveTo(0.2f * w, 0.45f * h)
        lineTo(0.2f * w, 0.88f * h)
        lineTo(0.44f * w, 0.88f * h)
        lineTo(0.44f * w, 0.62f * h)
        lineTo(0.56f * w, 0.62f * h)
        lineTo(0.56f * w, 0.88f * h)
        lineTo(0.8f * w, 0.88f * h)
        lineTo(0.8f * w, 0.45f * h)
    }
    drawPath(body, color = tint, style = stroke)
}

private fun DrawScope.drawList(tint: Color, stroke: Float) {
    val w = size.width
    val h = size.height
    val rows = listOf(0.24f, 0.5f, 0.76f)
    rows.forEach { y ->
        drawCircle(tint, radius = stroke * 0.85f, center = Offset(0.17f * w, y * h))
        drawLine(tint, Offset(0.34f * w, y * h), Offset(0.9f * w, y * h), stroke, StrokeCap.Round)
    }
}

private fun DrawScope.drawDocument(tint: Color, stroke: Stroke) {
    val w = size.width
    val h = size.height
    val page = Path().apply {
        moveTo(0.24f * w, 0.08f * h)
        lineTo(0.6f * w, 0.08f * h)
        lineTo(0.82f * w, 0.3f * h)
        lineTo(0.82f * w, 0.92f * h)
        lineTo(0.24f * w, 0.92f * h)
        close()
    }
    drawPath(page, color = tint, style = stroke)
    val fold = Path().apply {
        moveTo(0.6f * w, 0.08f * h)
        lineTo(0.6f * w, 0.3f * h)
        lineTo(0.82f * w, 0.3f * h)
    }
    drawPath(fold, color = tint, style = stroke)
}

private fun DrawScope.drawPencil(tint: Color, stroke: Stroke) {
    val w = size.width
    val h = size.height
    val body = Path().apply {
        moveTo(0.16f * w, 0.84f * h)
        lineTo(0.28f * w, 0.56f * h)
        lineTo(0.7f * w, 0.14f * h)
        lineTo(0.86f * w, 0.3f * h)
        lineTo(0.44f * w, 0.72f * h)
        close()
    }
    drawPath(body, color = tint, style = stroke)
    drawLine(tint, Offset(0.28f * w, 0.56f * h), Offset(0.44f * w, 0.72f * h), stroke.width, StrokeCap.Round)
}

private fun DrawScope.drawOsc(tint: Color, stroke: Float) {
    val w = size.width
    val h = size.height
    val c = Offset(0.5f * w, 0.62f * h)
    drawCircle(tint, radius = stroke * 0.9f, center = c)
    for (radiusFactor in listOf(0.2f, 0.36f)) {
        val r = radiusFactor * size.minDimension
        val topLeft = Offset(c.x - r, c.y - r)
        val arcSize = Size(r * 2, r * 2)
        drawArc(tint, -42f, 84f, false, topLeft, arcSize, style = Stroke(stroke, cap = StrokeCap.Round))
        drawArc(tint, 138f, 84f, false, topLeft, arcSize, style = Stroke(stroke, cap = StrokeCap.Round))
    }
}

private fun DrawScope.drawAvatar(tint: Color, stroke: Stroke, strokeWidth: Float) {
    val w = size.width
    val h = size.height
    drawRoundRect(
        color = tint,
        topLeft = Offset(0.16f * w, 0.2f * h),
        size = Size(0.68f * w, 0.7f * h),
        cornerRadius = CornerRadius(strokeWidth * 1.2f),
        style = stroke,
    )
    drawRoundRect(
        color = tint,
        topLeft = Offset(0.36f * w, 0.08f * h),
        size = Size(0.28f * w, 0.16f * h),
        cornerRadius = CornerRadius(strokeWidth),
    )
    drawLine(tint, Offset(0.32f * w, 0.5f * h), Offset(0.68f * w, 0.5f * h), strokeWidth * 0.8f, StrokeCap.Round)
    drawLine(tint, Offset(0.32f * w, 0.68f * h), Offset(0.58f * w, 0.68f * h), strokeWidth * 0.8f, StrokeCap.Round)
}

private fun DrawScope.drawWarning(tint: Color, stroke: Stroke) {
    val w = size.width
    val h = size.height
    val triangle = Path().apply {
        moveTo(0.5f * w, 0.1f * h)
        lineTo(0.94f * w, 0.86f * h)
        lineTo(0.06f * w, 0.86f * h)
        close()
    }
    drawPath(triangle, color = tint, style = stroke)
    drawLine(tint, Offset(0.5f * w, 0.38f * h), Offset(0.5f * w, 0.62f * h), stroke.width, StrokeCap.Round)
    drawCircle(tint, radius = stroke.width * 0.85f, center = Offset(0.5f * w, 0.74f * h))
}

private fun DrawScope.drawCopy(tint: Color, stroke: Stroke) {
    val w = size.width
    val h = size.height
    drawRoundRect(
        color = tint,
        topLeft = Offset(0.3f * w, 0.28f * h),
        size = Size(0.58f * w, 0.62f * h),
        cornerRadius = CornerRadius(stroke.width),
        style = stroke,
    )
    drawRoundRect(
        color = tint,
        topLeft = Offset(0.12f * w, 0.1f * h),
        size = Size(0.48f * w, 0.52f * h),
        cornerRadius = CornerRadius(stroke.width),
        style = stroke,
    )
}

private fun DrawScope.drawInfo(tint: Color, stroke: Float) {
    val c = Offset(size.width / 2f, size.height / 2f)
    drawCircle(tint, radius = size.minDimension * 0.4f, center = c, style = Stroke(stroke))
    drawCircle(tint, radius = stroke * 0.8f, center = Offset(c.x, c.y - size.height * 0.18f))
    drawLine(
        tint,
        Offset(c.x, c.y - size.height * 0.02f),
        Offset(c.x, c.y + size.height * 0.22f),
        stroke,
        StrokeCap.Round,
    )
}
