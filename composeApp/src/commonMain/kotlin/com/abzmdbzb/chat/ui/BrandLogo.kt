package com.abzmdbzb.chat.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 软件 Logo —— 与启动图标（res/drawable/ic_launcher_foreground.xml）完全同源：
 * 深海军蓝圆角底 + 浅蓝四芒星 + 青蓝小星。
 * 首页空状态、助手头像、抽屉头部统一使用该组件，保证和桌面图标一致。
 */
@Composable
fun BrandLogo(modifier: Modifier = Modifier, size: Dp = 64.dp) {
    Canvas(modifier.size(size)) {
        val s = this.size.minDimension / 108f
        // 深海军蓝圆角底（对应 ic_launcher_background #0B1220）
        drawRoundRect(
            color = Color(0xFF0B1220),
            topLeft = Offset.Zero,
            size = Size(this.size.minDimension, this.size.minDimension),
            cornerRadius = CornerRadius(24f * s, 24f * s),
        )
        // 光晕圆 #7DD3FC 18%
        drawCircle(
            color = Color(0xFF7DD3FC).copy(alpha = 0.18f),
            radius = 36f * s,
            center = Offset(54f * s, 54f * s),
        )
        // 主四芒星 #E0F2FE
        val bigStar = Path().apply {
            moveTo(54f * s, 28f * s)
            lineTo(59.5f * s, 46.5f * s)
            lineTo(78f * s, 52f * s)
            lineTo(59.5f * s, 57.5f * s)
            lineTo(54f * s, 76f * s)
            lineTo(48.5f * s, 57.5f * s)
            lineTo(30f * s, 52f * s)
            lineTo(48.5f * s, 46.5f * s)
            close()
        }
        drawPath(bigStar, Color(0xFFE0F2FE))
        // 小四芒星 #38BDF8
        val smallStar = Path().apply {
            moveTo(72f * s, 30f * s)
            lineTo(74.2f * s, 37.8f * s)
            lineTo(82f * s, 40f * s)
            lineTo(74.2f * s, 42.2f * s)
            lineTo(72f * s, 50f * s)
            lineTo(69.8f * s, 42.2f * s)
            lineTo(62f * s, 40f * s)
            lineTo(69.8f * s, 37.8f * s)
            close()
        }
        drawPath(smallStar, Color(0xFF38BDF8))
    }
}