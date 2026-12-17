package com.cleantuber.app.ui.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeEffect

object LiquidGlassColors {
    // Dark palette
    val DeepNightBackground = Color(0xFF07090E)
    val DarkGlassSurface = Color(0xFF141824)
    val DarkGlassCardSurface = Color(0xFF121620)
    val DarkAmbientBlueGlow = Color(0xFF173668)
    val DarkAmbientVioletGlow = Color(0xFF2B1B4D)

    // Light palette
    val LightCloudBackground = Color(0xFFF4F6FB)
    val LightGlassSurface = Color(0xFFFFFFFF)
    val LightGlassCardSurface = Color(0xFFFFFFFF)
    val LightAmbientBlueGlow = Color(0xFF93C5FD)
    val LightAmbientVioletGlow = Color(0xFFC4B5FD)

    val LiquidIndicatorDark = Color(0xFF4CA6FF)
    val LiquidIndicatorLight = Color(0xFF1976D2)

    val DarkSpecularBorderBrush = Brush.linearGradient(
        colors = listOf(
            Color.White.copy(alpha = 0.35f),
            Color.White.copy(alpha = 0.08f),
            Color.White.copy(alpha = 0.22f)
        )
    )

    val LightSpecularBorderBrush = Brush.linearGradient(
        colors = listOf(
            Color.White.copy(alpha = 0.90f),
            Color(0xFF0F172A).copy(alpha = 0.12f),
            Color.White.copy(alpha = 0.75f)
        )
    )

    val DarkSubtleCardBorderBrush = Brush.linearGradient(
        colors = listOf(
            Color.White.copy(alpha = 0.16f),
            Color.White.copy(alpha = 0.04f),
            Color.White.copy(alpha = 0.10f)
        )
    )

    val LightSubtleCardBorderBrush = Brush.linearGradient(
        colors = listOf(
            Color(0xFF0F172A).copy(alpha = 0.10f),
            Color(0xFF0F172A).copy(alpha = 0.04f),
            Color(0xFF0F172A).copy(alpha = 0.08f)
        )
    )
}

/**
 * Real-time Liquid Glass modifier adapting automatically to Dark and Light modes.
 */
fun Modifier.liquidGlass(
    hazeState: HazeState? = null,
    shape: Shape = RoundedCornerShape(24.dp),
    containerAlpha: Float? = null,
    blurRadius: Dp = 20.dp,
    borderWidth: Dp = 1.dp,
    forceDarkOverlay: Boolean = false
): Modifier = composed {
    val isDark = forceDarkOverlay || LocalIsDarkTheme.current
    val baseColor = if (isDark) LiquidGlassColors.DarkGlassSurface else LiquidGlassColors.LightGlassSurface
    val alpha = containerAlpha ?: if (isDark) 0.68f else 0.78f
    val borderBrush = if (isDark) {
        LiquidGlassColors.DarkSpecularBorderBrush
    } else {
        LiquidGlassColors.LightSpecularBorderBrush
    }

    val clipped = this.clip(shape)
    val blurred = if (hazeState != null) {
        clipped.hazeEffect(
            state = hazeState,
            style = HazeStyle(
                backgroundColor = baseColor,
                blurRadius = blurRadius,
                tint = HazeTint(baseColor.copy(alpha = alpha))
            )
        )
    } else {
        clipped.background(baseColor.copy(alpha = alpha))
    }

    blurred.border(
        width = borderWidth,
        brush = borderBrush,
        shape = shape
    )
}

/**
 * Performance-optimized translucent glass card for scrolling lists (60-120fps) in Dark & Light modes.
 */
fun Modifier.liquidGlassCard(
    shape: Shape = RoundedCornerShape(18.dp)
): Modifier = composed {
    val isDark = LocalIsDarkTheme.current
    val bgColor = if (isDark) {
        LiquidGlassColors.DarkGlassCardSurface.copy(alpha = 0.86f)
    } else {
        LiquidGlassColors.LightGlassCardSurface.copy(alpha = 0.92f)
    }
    val borderBrush = if (isDark) {
        LiquidGlassColors.DarkSubtleCardBorderBrush
    } else {
        LiquidGlassColors.LightSubtleCardBorderBrush
    }

    this
        .clip(shape)
        .background(bgColor)
        .border(
            width = 0.75.dp,
            brush = borderBrush,
            shape = shape
        )
}

/**
 * Adaptive Liquid Glass background with soft ambient radial glows and proper LocalContentColor.
 */
@Composable
fun LiquidGlassBackground(
    modifier: Modifier = Modifier,
    forceDark: Boolean = false,
    content: @Composable BoxScope.() -> Unit
) {
    val isDark = forceDark || LocalIsDarkTheme.current
    val bgColor = if (isDark) LiquidGlassColors.DeepNightBackground else LiquidGlassColors.LightCloudBackground
    val glow1 = if (isDark) {
        LiquidGlassColors.DarkAmbientBlueGlow.copy(alpha = 0.32f)
    } else {
        LiquidGlassColors.LightAmbientBlueGlow.copy(alpha = 0.35f)
    }
    val glow2 = if (isDark) {
        LiquidGlassColors.DarkAmbientVioletGlow.copy(alpha = 0.26f)
    } else {
        LiquidGlassColors.LightAmbientVioletGlow.copy(alpha = 0.28f)
    }
    val contentColor = if (forceDark) Color(0xFFF1F4FA) else MaterialTheme.colorScheme.onBackground

    CompositionLocalProvider(LocalContentColor provides contentColor) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(bgColor)
                .drawBehind {
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(glow1, Color.Transparent),
                            center = Offset(size.width * 0.18f, size.height * 0.08f),
                            radius = size.width * 0.9f
                        ),
                        radius = size.width * 0.9f,
                        center = Offset(size.width * 0.18f, size.height * 0.08f)
                    )
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(glow2, Color.Transparent),
                            center = Offset(size.width * 0.88f, size.height * 0.24f),
                            radius = size.width * 0.75f
                        ),
                        radius = size.width * 0.75f,
                        center = Offset(size.width * 0.88f, size.height * 0.24f)
                    )
                },
            content = content
        )
    }
}
