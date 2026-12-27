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
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

@Composable
fun BrandLogo(modifier: Modifier = Modifier, size: Dp = 64.dp, shine: Float = -1f) {
    Canvas(modifier.size(size)) {
        val u = this.size.minDimension / 1254f
        val radius = CornerRadius(283f * u, 283f * u)
        drawRoundRect(Color(0xFF141E20), cornerRadius = radius)
        drawRoundRect(Color(0xFF374244), Offset(6f * u, 6f * u),
            Size(1242f * u, 1242f * u), radius, style = Stroke(12f * u))
        val jade = Path().apply {
            moveTo(604f * u, 727f * u)
            lineTo(821f * u, 727f * u)
            lineTo(1086f * u, 1034f * u)
            lineTo(873f * u, 1034f * u)
            close()
        }
        drawPath(jade, Color(0xFF31E5AE))
        val monogram = Path().apply {
            moveTo(116f * u, 272f * u)
            lineTo(349f * u, 272f * u)
            lineTo(530f * u, 478f * u)
            lineTo(736f * u, 272f * u)
            lineTo(1028f * u, 272f * u)
            lineTo(914f * u, 387f * u)
            cubicTo(999f * u, 393f * u, 1046f * u, 451f * u, 1046f * u, 532f * u)
            cubicTo(1046f * u, 636f * u, 979f * u, 729f * u, 894f * u, 729f * u)
            lineTo(606f * u, 729f * u)
            lineTo(578f * u, 699f * u)
            lineTo(640f * u, 632f * u)
            lineTo(838f * u, 632f * u)
            lineTo(898f * u, 565f * u)
            cubicTo(921f * u, 537f * u, 901f * u, 491f * u, 865f * u, 491f * u)
            lineTo(767f * u, 491f * u)
            lineTo(571f * u, 693f * u)
            lineTo(571f * u, 964f * u)
            lineTo(503f * u, 1034f * u)
            lineTo(430f * u, 1034f * u)
            lineTo(430f * u, 609f * u)
            close()
        }
        drawPath(monogram, Color(0xFFFAF5E9))
    }
}
