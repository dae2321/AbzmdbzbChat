package com.abzmdbzb.chat.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlin.math.cos
import kotlin.math.sin

private val SplashBrand = Color(0xFF4D6BFE)
private val SplashIce = Color(0xFF8FC2FF)
private val SplashInk = Color(0xFFF4F7FF)

/**
 * 启动页：曜石底 + 缓慢呼吸的冷蓝辉光、双轨道旋转光环、折面 Logo 弹性入场与斜向流光，
 * 文字逐字错峰浮现。
 */
@Composable
fun BrandSplashScreen() {
    val emblem = remember { Animatable(0f) }
    val halo = remember { Animatable(0f) }
    val content = remember { Animatable(0f) }
    val shine = remember { Animatable(-0.4f) }

    LaunchedEffect(Unit) {
        emblem.animateTo(1f, spring(dampingRatio = 0.74f, stiffness = 250f))
    }
    LaunchedEffect(Unit) {
        delay(100)
        halo.animateTo(1f, tween(1150, easing = FastOutSlowInEasing))
    }
    LaunchedEffect(Unit) {
        delay(260)
        content.animateTo(1f, tween(780, easing = FastOutSlowInEasing))
    }
    LaunchedEffect(Unit) {
        delay(520)
        shine.animateTo(1.55f, tween(950, easing = LinearOutSlowInEasing))
    }

    val ambient = rememberInfiniteTransition(label = "splashAmbient")
    val orbitAngle by ambient.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(6800, easing = LinearEasing)),
        label = "orbitAngle",
    )
    val counterAngle by ambient.animateFloat(
        initialValue = 360f,
        targetValue = 0f,
        animationSpec = infiniteRepeatable(tween(10800, easing = LinearEasing)),
        label = "counterAngle",
    )
    val breathe by ambient.animateFloat(
        initialValue = 0.72f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(2200, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "breathe",
    )
    val shimmer by ambient.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1500, easing = LinearEasing), RepeatMode.Restart),
        label = "shimmer",
    )

    Box(
        modifier = Modifier.fillMaxSize().background(Color(0xFF050810)),
        contentAlignment = Alignment.Center,
    ) {
        // 背景：深色渐变 + 两团低饱和冷蓝光晕 + 极淡的地平线细纹
        Canvas(Modifier.fillMaxSize()) {
            drawRect(
                brush = Brush.verticalGradient(
                    colors = listOf(Color(0xFF04070F), Color(0xFF0A1020), Color(0xFF060913)),
                ),
                size = size,
            )
            val pulse = halo.value * breathe
            drawRect(
                brush = Brush.radialGradient(
                    colors = listOf(SplashBrand.copy(alpha = 0.17f * pulse), Color.Transparent),
                    center = Offset(size.width * 0.5f, size.height * 0.43f),
                    radius = size.minDimension * 0.62f,
                ),
                size = size,
            )
            drawRect(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0xFF6EA8FF).copy(alpha = 0.055f * pulse), Color.Transparent),
                    center = Offset(size.width * 0.78f, size.height * 0.80f),
                    radius = size.minDimension * 0.55f,
                ),
                size = size,
            )
            // 底部柔和压暗，避免屏幕边缘发灰
            drawRect(
                brush = Brush.verticalGradient(
                    colors = listOf(Color.Transparent, Color(0xFF03050A).copy(alpha = 0.55f)),
                    startY = size.height * 0.62f,
                    endY = size.height,
                ),
                size = size,
            )
        }

        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(contentAlignment = Alignment.Center) {
                // 轨道光环与微粒
                Canvas(Modifier.size(248.dp)) {
                    val c = center
                    val m = size.minDimension
                    val hv = halo.value.coerceIn(0f, 1f)
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                SplashBrand.copy(alpha = 0.32f * hv * breathe),
                                SplashIce.copy(alpha = 0.07f * hv * breathe),
                                Color.Transparent,
                            ),
                            center = c,
                            radius = m * 0.50f,
                        ),
                        radius = m * 0.50f,
                        center = c,
                    )
                    val r1 = m * 0.385f
                    val r2 = m * 0.452f
                    drawCircle(
                        color = Color.White.copy(alpha = 0.10f * hv),
                        radius = r1,
                        center = c,
                        style = Stroke(width = 1.dp.toPx()),
                    )
                    drawCircle(
                        color = SplashBrand.copy(alpha = 0.18f * hv),
                        radius = r2,
                        center = c,
                        style = Stroke(width = 0.8.dp.toPx()),
                    )
                    // 主弧：沿轨道扫过的冷白蓝高光
                    drawArc(
                        brush = Brush.sweepGradient(
                            colors = listOf(
                                Color.Transparent,
                                SplashIce.copy(alpha = 0f),
                                SplashIce.copy(alpha = 0.92f * hv),
                                Color.White.copy(alpha = 0.75f * hv),
                                Color.Transparent,
                            ),
                            center = c,
                        ),
                        startAngle = orbitAngle,
                        sweepAngle = 68f,
                        useCenter = false,
                        topLeft = Offset(c.x - r1, c.y - r1),
                        size = Size(r1 * 2f, r1 * 2f),
                        style = Stroke(width = 1.7.dp.toPx(), cap = StrokeCap.Round),
                    )
                    // 副弧：反向缓慢转动
                    drawArc(
                        color = SplashBrand.copy(alpha = 0.62f * hv),
                        startAngle = counterAngle,
                        sweepAngle = 30f,
                        useCenter = false,
                        topLeft = Offset(c.x - r2, c.y - r2),
                        size = Size(r2 * 2f, r2 * 2f),
                        style = Stroke(width = 1.1.dp.toPx(), cap = StrokeCap.Round),
                    )
                    // 外圈精密刻度
                    for (i in 0 until 24) {
                        if (i % 2 != 0) continue
                        val a = Math.toRadians((i * 15f + orbitAngle * 0.12f).toDouble())
                        val inner = r2 + 3.5.dp.toPx()
                        val outer = r2 + (if (i % 6 == 0) 7.5.dp.toPx() else 5.5.dp.toPx())
                        drawLine(
                            color = Color.White.copy(alpha = (if (i % 6 == 0) 0.22f else 0.12f) * hv),
                            start = Offset(c.x + cos(a).toFloat() * inner, c.y + sin(a).toFloat() * inner),
                            end = Offset(c.x + cos(a).toFloat() * outer, c.y + sin(a).toFloat() * outer),
                            strokeWidth = 1.dp.toPx(),
                            cap = StrokeCap.Round,
                        )
                    }
                    // 沿主轨道运行的亮点
                    val sparkAngle = Math.toRadians((orbitAngle + 118f).toDouble())
                    val spark = Offset(
                        c.x + cos(sparkAngle).toFloat() * r1,
                        c.y + sin(sparkAngle).toFloat() * r1,
                    )
                    drawCircle(
                        color = SplashIce.copy(alpha = 0.26f * hv),
                        radius = 5.5.dp.toPx(),
                        center = spark,
                    )
                    drawCircle(
                        color = Color.White.copy(alpha = 0.95f * hv),
                        radius = 1.5.dp.toPx(),
                        center = spark,
                    )
                }

                // Logo 本体：弹性缩放 + 轻微回正 + 斜向扫光
                Box(
                    modifier = Modifier.graphicsLayer {
                        val e = emblem.value
                        val clamped = e.coerceIn(0f, 1f)
                        alpha = clamped
                        val scale = (0.56f + 0.44f * e) * (0.992f + 0.008f * breathe)
                        scaleX = scale
                        scaleY = scale
                        rotationZ = (1f - e) * -14f
                        translationY = (1f - clamped) * 20f
                    },
                ) {
                    BrandLogo(size = 112.dp, shine = shine.value)
                }
            }

            Spacer(Modifier.height(6.dp))

            val start = content.value
            val gap = (0.6f + 2.8f * (1f - start)).dp
            Row(verticalAlignment = Alignment.CenterVertically) {
                Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                    "Abzmdbzb".forEachIndexed { i, ch ->
                        val local = ((start - i * 0.034f) / 0.62f).coerceIn(0f, 1f)
                        Text(
                            text = ch.toString(),
                            color = SplashInk.copy(alpha = local),
                            fontSize = 22.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.graphicsLayer {
                                alpha = local
                                translationY = (1f - local) * 9.dp.toPx()
                            },
                        )
                    }
                }
                Spacer(Modifier.width(7.dp))
                Text(
                    text = "AI",
                    color = SplashIce.copy(alpha = start.coerceIn(0f, 1f)),
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Medium,
                    letterSpacing = 1.sp,
                    modifier = Modifier
                        .graphicsLayer { translationY = (1f - start.coerceIn(0f, 1f)) * 8.dp.toPx() }
                        .padding(top = 1.dp),
                )
            }

            Spacer(Modifier.height(15.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.width((18f * start).dp).height(1.dp)
                        .background(Brush.horizontalGradient(listOf(Color.Transparent, SplashIce.copy(alpha = 0.55f * start)))),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "INTELLIGENT WORKSPACE",
                    color = Color.White.copy(alpha = 0.46f * start.coerceIn(0f, 1f)),
                    fontSize = 8.5.sp,
                    fontWeight = FontWeight.Medium,
                    letterSpacing = 2.8.sp,
                )
                Spacer(Modifier.width(8.dp))
                Box(
                    Modifier.width((18f * start).dp).height(1.dp)
                        .background(Brush.horizontalGradient(listOf(SplashIce.copy(alpha = 0.55f * start), Color.Transparent))),
                )
            }

            Spacer(Modifier.height(28.dp))
            Canvas(
                Modifier.width(148.dp).height(2.dp)
                    .graphicsLayer { alpha = start.coerceIn(0f, 1f) },
            ) {
                val h = size.height
                val radius = CornerRadius(h / 2f, h / 2f)
                drawRoundRect(
                    color = Color.White.copy(alpha = 0.09f),
                    size = size,
                    cornerRadius = radius,
                )
                val seg = size.width * 0.32f
                val x = (size.width - seg) * shimmer
                drawRoundRect(
                    brush = Brush.horizontalGradient(
                        colors = listOf(
                            Color.Transparent,
                            SplashIce.copy(alpha = 0.85f),
                            Color.White,
                            SplashIce.copy(alpha = 0.85f),
                            Color.Transparent,
                        ),
                        startX = x,
                        endX = x + seg,
                    ),
                    topLeft = Offset(x, 0f),
                    size = Size(seg, h),
                    cornerRadius = radius,
                )
            }
        }
    }
}