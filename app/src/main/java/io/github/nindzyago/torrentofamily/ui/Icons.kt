package io.github.nindzyago.torrentofamily.ui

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
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.cos
import kotlin.math.sin

/** Simple 24×24 icons, drawn by hand without an icon library. */
enum class Icon {
    Mic, Play, Prev, ChevronRight, Gear, Globe, Contrast, Info, Check, Heart, HeartFilled, Turn,
    Folder, Library, All, Picture, Frame, Shuffle, Disk, Nas, Film, Clock, Broom, Eye, EyeOff, Trash, Return, Download, Bulb,
}

@Composable
fun TvIcon(icon: Icon, color: Color, size: Dp = 20.dp, modifier: Modifier = Modifier) {
    Canvas(modifier.size(size)) {
        val u = this.size.width / 24f
        val stroke = Stroke(width = 2f * u, cap = StrokeCap.Round, join = StrokeJoin.Round)
        fun p(x: Float, y: Float) = Offset(x * u, y * u)
        fun line(x1: Float, y1: Float, x2: Float, y2: Float, width: Float = 2f) =
            drawLine(color, p(x1, y1), p(x2, y2), width * u, StrokeCap.Round)
        /** A line through [points] (x, y, x, y…). */
        fun shape(vararg points: Float, closed: Boolean = true) = Path().apply {
            moveTo(points[0] * u, points[1] * u)
            for (i in 2 until points.size step 2) lineTo(points[i] * u, points[i + 1] * u)
            if (closed) close()
        }
        when (icon) {
            Icon.Mic -> {
                drawRoundRect(color, p(9f, 3f), Size(6f * u, 11f * u), CornerRadius(3f * u), style = stroke)
                drawArc(color, 0f, 180f, false, p(5f, 4f), Size(14f * u, 14f * u), style = stroke)
                line(12f, 18f, 12f, 21f)
            }
            Icon.Bulb -> {
                drawArc(color, 125f, 290f, false, p(6f, 3f), Size(12f * u, 12f * u), style = stroke)
                drawPath(shape(8.6f, 13.9f, 9.5f, 17f, 14.5f, 17f, 15.4f, 13.9f, closed = false), color, style = stroke)
                line(10.5f, 21f, 13.5f, 21f)
            }
            Icon.Play -> drawPath(shape(7f, 4f, 20f, 12f, 7f, 20f), color)
            Icon.Prev -> {
                drawPath(shape(19f, 5f, 8f, 12f, 19f, 19f), color)
                line(6f, 5f, 6f, 19f, 2.5f)
            }
            Icon.ChevronRight -> drawPath(shape(9f, 5f, 16f, 12f, 9f, 19f, closed = false), color, style = Stroke(2.6f * u, cap = StrokeCap.Round, join = StrokeJoin.Round))
            Icon.Gear -> {
                // eight teeth around a ring, with a hole in the middle
                val teeth = Path()
                for (i in 0 until 8) {
                    val c = i * 45f
                    fun at(deg: Float, r: Float): Offset {
                        val a = Math.toRadians(deg.toDouble())
                        return p(12f + r * cos(a).toFloat(), 12f + r * sin(a).toFloat())
                    }
                    listOf(at(c - 14f, 7.4f), at(c - 8f, 10f), at(c + 8f, 10f), at(c + 14f, 7.4f)).forEachIndexed { k, pt ->
                        if (i == 0 && k == 0) teeth.moveTo(pt.x, pt.y) else teeth.lineTo(pt.x, pt.y)
                    }
                }
                teeth.close()
                drawPath(teeth, color, style = Stroke(width = 1.8f * u, join = StrokeJoin.Round))
                drawCircle(color, 3f * u, p(12f, 12f), style = Stroke(width = 1.8f * u))
            }
            // half of it dark: how things look
            Icon.Contrast -> {
                drawCircle(color, 9f * u, p(12f, 12f), style = Stroke(width = 2f * u))
                drawArc(color, -90f, 180f, true, p(5f, 5f), Size(14f * u, 14f * u))
            }
            Icon.Globe -> {
                drawCircle(color, 9f * u, p(12f, 12f), style = stroke)
                drawOval(color, p(8f, 3f), Size(8f * u, 18f * u), style = Stroke(width = 1.6f * u))
                line(3f, 12f, 21f, 12f, 1.6f)
                line(4.6f, 7.5f, 19.4f, 7.5f, 1.4f)
                line(4.6f, 16.5f, 19.4f, 16.5f, 1.4f)
            }
            Icon.Info -> {
                drawCircle(color, 9f * u, p(12f, 12f), style = stroke)
                drawCircle(color, 1.3f * u, p(12f, 7.8f))
                line(12f, 11f, 12f, 17f)
            }
            Icon.Check -> drawPath(shape(5f, 12.5f, 10f, 17.5f, 19f, 7f, closed = false), color, style = Stroke(2.4f * u, cap = StrokeCap.Round, join = StrokeJoin.Round))
            Icon.Heart, Icon.HeartFilled -> {
                val heart = Path().apply {
                    moveTo(12f * u, 20.5f * u)
                    cubicTo(6f * u, 16f * u, 3f * u, 12.8f * u, 3f * u, 9f * u)
                    cubicTo(3f * u, 6.2f * u, 5.2f * u, 4f * u, 7.8f * u, 4f * u)
                    cubicTo(9.6f * u, 4f * u, 11.2f * u, 5f * u, 12f * u, 6.6f * u)
                    cubicTo(12.8f * u, 5f * u, 14.4f * u, 4f * u, 16.2f * u, 4f * u)
                    cubicTo(18.8f * u, 4f * u, 21f * u, 6.2f * u, 21f * u, 9f * u)
                    cubicTo(21f * u, 12.8f * u, 18f * u, 16f * u, 12f * u, 20.5f * u)
                    close()
                }
                if (icon == Icon.HeartFilled) drawPath(heart, color) else drawPath(heart, color, style = stroke)
            }
            Icon.Folder -> {
                drawPath(shape(2f, 5f, 8.5f, 5f, 11f, 7.5f, 11f, 10f, 2f, 10f), color)
                drawRoundRect(color, p(2f, 7.5f), Size(20f * u, 12.5f * u), CornerRadius(2f * u))
            }
            Icon.Library -> {
                // a clapperboard: a box and a raised bar
                drawRoundRect(color, p(3f, 10f), Size(18f * u, 11f * u), CornerRadius(1.6f * u))
                line(3.6f, 6.6f, 19.6f, 3.6f, 3f)
            }
            Icon.All -> {
                listOf(2.5f to 2.5f, 13f to 2.5f, 2.5f to 13f, 13f to 13f).forEach { (x, y) ->
                    drawRoundRect(color, p(x, y), Size(8.5f * u, 8.5f * u), CornerRadius(1.8f * u))
                }
            }
            Icon.Picture -> {
                drawRoundRect(color, p(3f, 5f), Size(18f * u, 14f * u), CornerRadius(2f * u), style = stroke)
                drawPath(shape(5.5f, 17f, 10f, 11.5f, 12.8f, 14.6f, 15f, 12f, 18.5f, 17f), color)
            }
            Icon.Frame -> {
                drawRoundRect(color, p(2.5f, 4f), Size(19f * u, 14f * u), CornerRadius(2f * u), style = stroke)
                drawRoundRect(color, p(7f, 8.2f), Size(10f * u, 5.6f * u), CornerRadius(0.8f * u))
                line(9f, 21f, 15f, 21f)
            }
            Icon.Shuffle -> {
                drawPath(shape(3f, 7f, 7f, 7f, 15f, 17f, 20f, 17f, closed = false), color, style = stroke)
                drawPath(shape(3f, 17f, 7f, 17f, 9.2f, 14.2f, closed = false), color, style = stroke)
                drawPath(shape(12.8f, 9.8f, 15f, 7f, 20f, 7f, closed = false), color, style = stroke)
                drawPath(shape(18f, 4.4f, 20.8f, 7f, 18f, 9.6f, closed = false), color, style = stroke)
                drawPath(shape(18f, 14.4f, 20.8f, 17f, 18f, 19.6f, closed = false), color, style = stroke)
            }
            Icon.Disk -> {
                drawOval(color, p(4f, 3f), Size(16f * u, 6f * u), style = stroke)
                line(4f, 6f, 4f, 18f)
                line(20f, 6f, 20f, 18f)
                drawArc(color, 0f, 180f, false, p(4f, 9f), Size(16f * u, 6f * u), style = stroke)
                drawArc(color, 0f, 180f, false, p(4f, 15f), Size(16f * u, 6f * u), style = stroke)
            }
            Icon.Nas -> {
                drawRoundRect(color, p(4f, 3f), Size(16f * u, 18f * u), CornerRadius(2f * u), style = stroke)
                line(8f, 7f, 8f, 13f)
                line(12f, 7f, 12f, 13f)
                drawCircle(color, 1.3f * u, p(16f, 17f))
            }
            Icon.Download -> {
                line(12f, 3.5f, 12f, 14.5f)
                drawPath(shape(7f, 10f, 12f, 15f, 17f, 10f, closed = false), color, style = stroke)
                line(5f, 20f, 19f, 20f)
            }
            Icon.Clock -> {
                drawCircle(color, 9f * u, p(12f, 12f), style = stroke)
                drawPath(shape(12f, 6.8f, 12f, 12f, 15.6f, 14.2f, closed = false), color, style = stroke)
            }
            Icon.Broom -> {
                line(20f, 3.5f, 13.4f, 10.4f, 2.2f)
                drawPath(shape(10.6f, 8.4f, 15.6f, 13.4f, 11.4f, 20.6f, 3.4f, 12.6f), color)
            }
            Icon.Eye, Icon.EyeOff -> {
                val lid = Path().apply {
                    moveTo(2.5f * u, 12f * u)
                    cubicTo(6f * u, 3.8f * u, 18f * u, 3.8f * u, 21.5f * u, 12f * u)
                    cubicTo(18f * u, 20.2f * u, 6f * u, 20.2f * u, 2.5f * u, 12f * u)
                    close()
                }
                drawPath(lid, color, style = stroke)
                drawCircle(color, 3f * u, p(12f, 12f))
                if (icon == Icon.EyeOff) line(4f, 20f, 20f, 4f, 2.2f)
            }
            Icon.Turn -> {
                // most of a circle, clockwise, with an arrow at its end
                drawArc(color, 0f, 290f, false, p(4f, 5f), Size(16f * u, 16f * u), style = stroke)
                drawPath(shape(11.2f, 1.8f, 15f, 5.5f, 11f, 9f, closed = false), color, style = stroke)
            }
            Icon.Trash -> {
                line(4f, 6.5f, 20f, 6.5f)
                line(9.5f, 3.4f, 14.5f, 3.4f)
                drawPath(shape(6f, 6.5f, 7f, 20.5f, 17f, 20.5f, 18f, 6.5f, closed = false), color, style = stroke)
                line(10.2f, 10.5f, 10.4f, 16.5f, 1.6f)
                line(13.8f, 10.5f, 13.6f, 16.5f, 1.6f)
            }
            Icon.Return -> {
                drawPath(shape(9f, 4.5f, 4f, 9.5f, 9f, 14.5f, closed = false), color, style = stroke)
                line(4.5f, 9.5f, 14f, 9.5f)
                drawArc(color, -90f, 180f, false, p(9f, 9.5f), Size(10f * u, 10f * u), style = stroke)
                line(14f, 19.5f, 9f, 19.5f)
            }
            Icon.Film -> {
                drawRoundRect(color, p(3f, 5f), Size(18f * u, 14f * u), CornerRadius(2f * u), style = stroke)
                line(7.5f, 5f, 7.5f, 19f, 1.6f)
                line(16.5f, 5f, 16.5f, 19f, 1.6f)
                line(3f, 12f, 21f, 12f, 1.6f)
            }
        }
    }
}
