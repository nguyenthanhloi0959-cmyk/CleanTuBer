package com.cleantuber.app.ui.theme

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import com.cleantuber.app.data.settings.AppThemeMode

val LocalIsDarkTheme = compositionLocalOf { true }

private val CleanTuberDarkScheme = darkColorScheme(
    primary = Color(0xFFFF0033),
    onPrimary = Color.White,
    secondary = Color(0xFF4CA6FF),
    onSecondary = Color.Black,
    background = Color(0xFF07090E),
    onBackground = Color(0xFFF1F4FA),
    surface = Color(0xFF07090E),
    onSurface = Color(0xFFF1F4FA),
    surfaceVariant = Color(0xFF121620),
    onSurfaceVariant = Color(0xFFA8B0C2),
    outline = Color(0xFF2B3245)
)

private val CleanTuberLightScheme = lightColorScheme(
    primary = Color(0xFFFF0033),
    onPrimary = Color.White,
    secondary = Color(0xFF1976D2),
    onSecondary = Color.White,
    background = Color(0xFFF4F6FB),
    onBackground = Color(0xFF11141C),
    surface = Color(0xFFF4F6FB),
    onSurface = Color(0xFF11141C),
    surfaceVariant = Color(0xFFFFFFFF),
    onSurfaceVariant = Color(0xFF5A6378),
    outline = Color(0xFFD0D7E5)
)

@Composable
fun CleanTuberTheme(
    themeMode: AppThemeMode = AppThemeMode.DARK,
    content: @Composable () -> Unit
) {
    val isDark = when (themeMode) {
        AppThemeMode.DARK -> true
        AppThemeMode.LIGHT -> false
        AppThemeMode.SYSTEM -> isSystemInDarkTheme()
    }

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window
            if (window != null) {
                val controller = WindowCompat.getInsetsController(window, view)
                controller.isAppearanceLightStatusBars = !isDark
                controller.isAppearanceLightNavigationBars = !isDark
            }
        }
    }

    CompositionLocalProvider(LocalIsDarkTheme provides isDark) {
        MaterialTheme(
            colorScheme = if (isDark) CleanTuberDarkScheme else CleanTuberLightScheme,
            content = content
        )
    }
}
