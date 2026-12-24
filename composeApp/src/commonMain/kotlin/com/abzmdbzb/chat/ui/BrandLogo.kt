package com.abzmdbzb.chat.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 软件 Logo —— 与启动图标（res/drawable/ic_launcher_foreground.xml）和
 * tools/render_brand_icon.py 使用同一套 108 网格坐标：
 * 曜石蓝渐变圆角底 + 左侧冰白、右侧钴蓝的折面几何 A。
 *
 * @param shine -1 表示不绘制流光；0..1 表示高光带从左扫到右的进度。
 */
@Composable
fun BrandLogo(modifier: Modifier = Modifier, size: Dp = 64.dp, shine: Float = -1f) {
    Canvas(modifier.size(size)) {
        val tile = this.size.minDimension
        val s = tile / 108f
        fun p(x: Float, y: Float) = Offset(x * s, y * s)

        val tilePath = Path().apply {
            addRoundRect(
                androidx.compose.ui.geometry.RoundRect(
                    left = 0f, top = 0f, right = tile, bottom = tile,
                    cornerRadius = CornerRadius(26f * s, 26f * s),
                )
            )
        }
        // 底色：深色曜石蓝，右上稍亮，保留玻璃质感
        drawRoundRect(
            brush = Brush.linearGradient(
                colors = listOf(Color(0xFF1D2740), Color(0xFF0E1424), Color(0xFF070A13)),
                start = Offset(tile * 0.15f, 0f),
                end = Offset(tile * 0.85f, tile),
            ),
            size = Size(tile, tile),
            cornerRadius = CornerRadius(26f * s, 26f * s),
        )
        // 折面 A 背后的冷蓝辉光
        drawRoundRect(
            brush = Brush.radialGradient(
                colors = listOf(Color(0xFF3D5BFF).copy(alpha = 0.34f), Color(0xFF3D5BFF).copy(alpha = 0.06f), Color.Transparent),
                center = Offset(tile * 0.5f, tile * 0.56f),
                radius = tile * 0.6f,
            ),
            size = Size(tile, tile),
            cornerRadius = CornerRadius(26f * s, 26f * s),
        )
        // 边缘高光描边
        drawRoundRect(
            brush = Brush.linearGradient(
                colors = listOf(
                    Color.White.copy(alpha = 0.30f),
                    Color.White.copy(alpha = 0.05f),
                    Color.White.copy(alpha = 0.14f),
                ),
                start = Offset.Zero,
                end = Offset(tile, tile),
            ),
            topLeft = Offset(0.9f * s, 0.9f * s),
            size = Size(tile - 1.8f * s, tile - 1.8f * s),
            cornerRadius = CornerRadius(25.2f * s, 25.2f * s),
            style = Stroke(width = 1.1f * s),
        )

        val left = Path().apply {
            moveTo(p(50.2f, 20f).x, p(50.2f, 20f).y)
            lineTo(p(54f, 20f).x, p(54f, 20f).y)
            lineTo(p(54f, 43f).x, p(54f, 43f).y)
            lineTo(p(46.2f, 61f).x, p(46.2f, 61f).y)
            lineTo(p(54f, 61f).x, p(54f, 61f).y)
            lineTo(p(54f, 70f).x, p(54f, 70f).y)
            lineTo(p(44.3f, 70f).x, p(44.3f, 70f).y)
            lineTo(p(38f, 82f).x, p(38f, 82f).y)
            lineTo(p(23f, 82f).x, p(23f, 82f).y)
            close()
        }
        val right = Path().apply {
            moveTo(p(54f, 20f).x, p(54f, 20f).y)
            lineTo(p(57.8f, 20f).x, p(57.8f, 20f).y)
            lineTo(p(85f, 82f).x, p(85f, 82f).y)
            lineTo(p(70f, 82f).x, p(70f, 82f).y)
            lineTo(p(63.7f, 70f).x, p(63.7f, 70f).y)
            lineTo(p(54f, 70f).x, p(54f, 70f).y)
            lineTo(p(54f, 61f).x, p(54f, 61f).y)
            lineTo(p(61.8f, 61f).x, p(61.8f, 61f).y)
            lineTo(p(54f, 43f).x, p(54f, 43f).y)
            close()
        }
        val highlight = Path().apply {
            moveTo(p(54f, 20f).x, p(54f, 20f).y)
            lineTo(p(57.8f, 20f).x, p(57.8f, 20f).y)
            lineTo(p(71.5f, 53f).x, p(71.5f, 53f).y)
            lineTo(p(54f, 43f).x, p(54f, 43f).y)
            close()
        }

        // 折面投影
        val dx = 1.1f * s
        val dy = 1.4f * s
        translate(dx, dy) {
            drawPath(path = left, color = Color.Black.copy(alpha = 0.34f))
            drawPath(path = right, color = Color.Black.copy(alpha = 0.34f))
        }

        // 右折面：冰蓝 → 钴蓝
        drawPath(
            path = right,
            brush = Brush.linearGradient(
                colors = listOf(Color(0xFF9CC8FF), Color(0xFF6E95FF), Color(0xFF3D5BFF)),
                start = p(54f, 20f),
                end = p(85f, 82f),
            ),
        )
        // 左上切面高光
        drawPath(
            path = highlight,
            brush = Brush.linearGradient(
                colors = listOf(Color.White.copy(alpha = 0.52f), Color.White.copy(alpha = 0.06f)),
                start = p(55f, 20f),
                end = p(70f, 52f),
            ),
        )
        // 左折面：纯白 → 冰蓝
        drawPath(
            path = left,
            brush = Brush.linearGradient(
                colors = listOf(Color(0xFFFFFFFF), Color(0xFFE6EEFF), Color(0xFFADC5FF)),
                start = p(23f, 24f),
                end = p(54f, 82f),
            ),
        )
        // 中央折线与横杠棱线
        drawLine(
            color = Color.White.copy(alpha = 0.42f),
            start = p(54f, 20f),
            end = p(54f, 43f),
            strokeWidth = 0.7f * s,
        )
        drawLine(
            color = Color.White.copy(alpha = 0.16f),
            start = p(46.2f, 61f),
            end = p(61.8f, 61f),
            strokeWidth = 0.7f * s,
        )

        // 启动/交互时的斜向流光，裁剪在圆角底板内
        if (shine >= 0f) {
            clipPath(tilePath) {
                rotate(degrees = -24f, pivot = Offset(tile / 2f, tile / 2f)) {
                    val cx = (-0.6f + shine * 1.45f) * tile
                    val half = 0.13f * tile
                    drawRect(
                        brush = Brush.linearGradient(
                            colorStops = arrayOf(
                                0.00f to Color.Transparent,
                                0.42f to Color.White.copy(alpha = 0f),
                                0.50f to Color.White.copy(alpha = 0.30f),
                                0.58f to Color.White.copy(alpha = 0f),
                                1.00f to Color.Transparent,
                            ),
                            start = Offset(cx - half, 0f),
                            end = Offset(cx + half, 0f),
                        ),
                        topLeft = Offset(-tile * 0.25f, -tile * 0.25f),
                        size = Size(tile * 1.5f, tile * 1.5f),
                    )
                }
            }
        }
    }
}