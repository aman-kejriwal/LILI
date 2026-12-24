package com.example.skydive.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.skydive.R
import kotlin.math.sin

@Composable
fun SkydiveBloom(
    size: Dp,
    listening: Boolean,
    busy: Boolean,
    modifier: Modifier = Modifier,
) {
    val infinite = rememberInfiniteTransition(label = "bloom")
    val phase by infinite.animateFloat(
        initialValue = 0f,
        targetValue = (Math.PI * 2).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = if (listening) 3400 else 5800, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "phase",
    )
    val tilt by infinite.animateFloat(
        initialValue = -3.2f,
        targetValue = 3.2f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 4200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "tilt",
    )
    val targetScale = when {
        listening -> 1.06f
        busy -> 0.96f
        else -> 1f
    }
    val scale by animateFloatAsState(
        targetValue = targetScale,
        animationSpec = spring(dampingRatio = 0.65f, stiffness = 280f),
        label = "scale",
    )

    val breath = sin(phase)
    val glowAlpha = if (listening) 0.28f + 0.12f * breath else 0.16f + 0.05f * breath

    Box(
        modifier = modifier.size(width = size * 1.18f, height = size * 1.24f),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.size(size * 1.18f)) {
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        Color(0xFF174AAE).copy(alpha = glowAlpha),
                        Color(0xFF4F8FF7).copy(alpha = glowAlpha * 0.35f),
                        Color.Transparent,
                    ),
                ),
                radius = this.size.minDimension / 2f,
            )
        }
        Image(
            painter = painterResource(id = R.drawable.skydive_hero),
            contentDescription = null,
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .size(size)
                .graphicsLayer {
                    val pulse = if (listening) 1f + 0.025f * breath else 1f + 0.012f * breath
                    scaleX = scale * pulse
                    scaleY = scale * pulse
                    translationY = breath * (if (listening) 8f else 5f)
                    rotationZ = if (listening) tilt * 1.4f else tilt * 0.7f
                }
                .shadow(
                    elevation = if (listening) 24.dp else 16.dp,
                    shape = CircleShape,
                    ambientColor = Color(0xFF174AAE),
                    spotColor = Color(0xFF174AAE),
                )
                .clip(CircleShape),
        )
    }
}
