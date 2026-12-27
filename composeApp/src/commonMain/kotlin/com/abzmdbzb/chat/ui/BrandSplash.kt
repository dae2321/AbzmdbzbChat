package com.abzmdbzb.chat.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.abzmdbzb.chat.ui.theme.appSansFont
import kotlinx.coroutines.delay

private val SplashBg = Color(0xFF101516)
private val SplashInk = Color(0xFFF9F9F3)
private val SplashTrack = Color(0xFF253530)
private val SplashAccent = Color(0xFF69D9B5)

/**
 * 极简启动页：无旋转光环、无发光粒子。
 */
@Composable
fun BrandSplashScreen() {
    val reveal = remember { Animatable(0f) }
    val progress = remember { Animatable(0f) }

    LaunchedEffect(Unit) {
        reveal.animateTo(1f, tween(650, easing = FastOutSlowInEasing))
    }
    LaunchedEffect(Unit) {
        delay(120)
        progress.animateTo(1f, tween(1100, easing = FastOutSlowInEasing))
    }

    Box(
        modifier = Modifier.fillMaxSize().background(SplashBg),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.graphicsLayer {
                alpha = reveal.value
                translationY = (1f - reveal.value) * 14.dp.toPx()
            },
        ) {
            BrandLogo(size = 84.dp)

            Spacer(Modifier.height(22.dp))

            Text(
                text = "YunRuan",
                color = SplashInk,
                fontFamily = appSansFont(),
                fontSize = 26.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.3.sp,
            )

            Spacer(Modifier.height(34.dp))

            Box(
                modifier = Modifier
                    .width(96.dp)
                    .height(1.5.dp)
                    .background(SplashTrack),
            ) {
                Box(
                    modifier = Modifier
                        .width((96f * progress.value).dp)
                        .height(1.5.dp)
                        .background(SplashAccent),
                )
            }
        }
    }
}
