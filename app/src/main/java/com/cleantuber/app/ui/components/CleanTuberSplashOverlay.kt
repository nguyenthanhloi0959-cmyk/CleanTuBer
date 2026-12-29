package com.cleantuber.app.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cleantuber.app.R
import com.cleantuber.app.ui.theme.LiquidGlassColors
import com.cleantuber.app.ui.theme.LocalIsDarkTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Custom Liquid Glass startup splash animation for CleanTuber.
 * Adapts seamlessly to both Dark (#07090E) and Light (#F6F7FA) themes using
 * the CleanTuber teal-to-blue palette and orbiting glass ring.
 */
@Composable
fun CleanTuberSplashOverlay(
    onFinished: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isDark = LocalIsDarkTheme.current

    val bgColor = if (isDark) LiquidGlassColors.DeepNightBackground else LiquidGlassColors.LightCloudBackground
    val glassSurface = if (isDark) Color(0xFF101726).copy(alpha = 0.78f) else Color.White.copy(alpha = 0.86f)
    val glassBorder = if (isDark) {
        listOf(Color(0xFF2DD4BF).copy(alpha = 0.45f), Color.White.copy(alpha = 0.08f), Color(0xFF38BDF8).copy(alpha = 0.35f))
    } else {
        listOf(Color.White.copy(alpha = 0.95f), Color(0xFF0EA5E9).copy(alpha = 0.25f), Color(0xFF14B8A6).copy(alpha = 0.35f))
    }
    val glowPrimary = if (isDark) Color(0xFF0EA5E9).copy(alpha = 0.28f) else Color(0xFF38BDF8).copy(alpha = 0.16f)
    val glowSecondary = if (isDark) Color(0xFF14B8A6).copy(alpha = 0.24f) else Color(0xFF5EEAD4).copy(alpha = 0.18f)
    val glowViolet = if (isDark) Color(0xFF4C1D95).copy(alpha = 0.28f) else Color(0xFFC4B5FD).copy(alpha = 0.16f)
    val wordmarkPrimary = if (isDark) Color(0xFFF1F5F9) else Color(0xFF0F172A)
    val subtitleColor = if (isDark) Color(0xFF94A3B8) else Color(0xFF475569)
    val trackColor = if (isDark) Color.White.copy(alpha = 0.12f) else Color(0xFF0F172A).copy(alpha = 0.10f)

    val brandGradient = Brush.linearGradient(
        colors = listOf(Color(0xFF14B8A6), Color(0xFF0EA5E9), Color(0xFF2563EB))
    )

    val iconScale = remember { Animatable(0.62f) }
    val iconAlpha = remember { Animatable(0f) }
    val ringSweep = remember { Animatable(0f) }
    val ringRotation = remember { Animatable(-90f) }
    val wordmarkAlpha = remember { Animatable(0f) }
    val wordmarkShiftY = remember { Animatable(18f) }
    val progress = remember { Animatable(0f) }
    val exitAlpha = remember { Animatable(1f) }
    val exitScale = remember { Animatable(1f) }

    LaunchedEffect(Unit) {
        launch {
            iconAlpha.animateTo(1f, tween(durationMillis = 280, easing = FastOutSlowInEasing))
        }
        launch {
            iconScale.animateTo(
                targetValue = 1f,
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioMediumBouncy,
                    stiffness = Spring.StiffnessLow
                )
            )
        }
        launch {
            ringSweep.animateTo(300f, tween(durationMillis = 620, easing = FastOutSlowInEasing))
        }
        launch {
            ringRotation.animateTo(270f, tween(durationMillis = 1_100, easing = LinearEasing))
        }
        launch {
            delay(180L)
            wordmarkAlpha.animateTo(1f, tween(durationMillis = 360, easing = FastOutSlowInEasing))
        }
        launch {
            delay(180L)
            wordmarkShiftY.animateTo(0f, tween(durationMillis = 420, easing = FastOutSlowInEasing))
        }
        launch {
            delay(260L)
            progress.animateTo(1f, tween(durationMillis = 820, easing = FastOutSlowInEasing))
        }
        delay(1_180L)
        launch {
            exitScale.animateTo(1.06f, tween(durationMillis = 280, easing = FastOutSlowInEasing))
        }
        exitAlpha.animateTo(0f, tween(durationMillis = 280, easing = FastOutSlowInEasing))
        onFinished()
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .graphicsLayer {
                alpha = exitAlpha.value
                scaleX = exitScale.value
                scaleY = exitScale.value
            }
            .background(bgColor),
        contentAlignment = Alignment.Center
    ) {
        // Soft ambient Liquid Glass glows
        Canvas(modifier = Modifier.fillMaxSize()) {
            val orbShift = (progress.value - 0.5f) * 32.dp.toPx()
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(glowPrimary, Color.Transparent),
                    center = Offset(size.width * 0.22f + orbShift, size.height * 0.26f),
                    radius = size.width * 0.72f
                ),
                radius = size.width * 0.72f,
                center = Offset(size.width * 0.22f + orbShift, size.height * 0.26f)
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(glowSecondary, Color.Transparent),
                    center = Offset(size.width * 0.78f - orbShift, size.height * 0.70f),
                    radius = size.width * 0.65f
                ),
                radius = size.width * 0.65f,
                center = Offset(size.width * 0.78f - orbShift, size.height * 0.70f)
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(glowViolet, Color.Transparent),
                    center = Offset(size.width * 0.52f, size.height * 0.48f),
                    radius = size.width * 0.56f
                ),
                radius = size.width * 0.56f,
                center = Offset(size.width * 0.52f, size.height * 0.48f)
            )
        }

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            // Orbiting luminous ring around frosted Liquid Glass logo disc
            Box(
                modifier = Modifier
                    .size(124.dp)
                    .graphicsLayer {
                        scaleX = iconScale.value
                        scaleY = iconScale.value
                        alpha = iconAlpha.value
                    },
                contentAlignment = Alignment.Center
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val strokeWidth = 3.5.dp.toPx()
                    val inset = strokeWidth / 2f + 2.dp.toPx()
                    val arcSize = Size(size.width - inset * 2f, size.height - inset * 2f)
                    // Faint track circle
                    drawCircle(
                        color = trackColor,
                        radius = arcSize.width / 2f,
                        center = center,
                        style = Stroke(width = 1.5.dp.toPx())
                    )
                    // Luminous cyan -> blue orbital sweep
                    drawArc(
                        brush = Brush.sweepGradient(
                            colors = listOf(
                                Color.Transparent,
                                Color(0xFF14B8A6),
                                Color(0xFF0EA5E9),
                                Color(0xFF60A5FA)
                            )
                        ),
                        startAngle = ringRotation.value,
                        sweepAngle = ringSweep.value,
                        useCenter = false,
                        topLeft = Offset(inset, inset),
                        size = arcSize,
                        style = Stroke(width = strokeWidth, cap = StrokeCap.Round)
                    )
                }

                Box(
                    modifier = Modifier
                        .size(96.dp)
                        .clip(CircleShape)
                        .background(glassSurface)
                        .border(
                            width = 1.dp,
                            brush = Brush.linearGradient(glassBorder),
                            shape = CircleShape
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.ic_cleantuber_mark),
                        contentDescription = "CleanTuber",
                        modifier = Modifier.size(62.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(22.dp))

            // Brand wordmark with gradient "Clean" + theme-adapted "Tuber"
            Text(
                text = buildAnnotatedString {
                    withStyle(
                        SpanStyle(
                            brush = brandGradient,
                            fontWeight = FontWeight.ExtraBold
                        )
                    ) {
                        append("Clean")
                    }
                    withStyle(
                        SpanStyle(
                            color = wordmarkPrimary,
                            fontWeight = FontWeight.SemiBold
                        )
                    ) {
                        append("Tuber")
                    }
                },
                style = TextStyle(
                    fontSize = 30.sp,
                    letterSpacing = (-0.5).sp
                ),
                modifier = Modifier.graphicsLayer {
                    alpha = wordmarkAlpha.value
                    translationY = wordmarkShiftY.value
                }
            )

            Spacer(modifier = Modifier.height(6.dp))

            Text(
                text = "Gọn nhẹ • Sắc nét • Không xao nhãng",
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                letterSpacing = 0.2.sp,
                color = subtitleColor,
                modifier = Modifier.alpha(wordmarkAlpha.value * 0.9f)
            )

            Spacer(modifier = Modifier.height(26.dp))

            // Sleek rounded cyan -> blue progress capsule (distinct from YouTube's flat line)
            Canvas(
                modifier = Modifier
                    .width(140.dp)
                    .height(4.dp)
                    .graphicsLayer { alpha = wordmarkAlpha.value }
            ) {
                val radius = CornerRadius(size.height / 2f, size.height / 2f)
                drawRoundRect(
                    color = trackColor,
                    cornerRadius = radius
                )
                val fillW = (size.width * progress.value).coerceAtLeast(0f)
                if (fillW > 0f) {
                    drawRoundRect(
                        brush = brandGradient,
                        size = Size(fillW, size.height),
                        cornerRadius = radius
                    )
                }
            }
        }
    }
}
