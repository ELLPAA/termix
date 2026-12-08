package dev.termix.app.ui.theme

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import dev.termix.app.model.TerminalThemeProfile

fun isLightThemeChrome(activeProfile: TerminalThemeProfile): Boolean {
    return Color(activeProfile.backgroundColor).luminance() >= 0.45f
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

private val TermixShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(20.dp)
)

@Composable
fun TermixTheme(
    activeProfile: TerminalThemeProfile,
    content: @Composable () -> Unit
) {
    val bgColor = Color(activeProfile.backgroundColor)
    val fgColor = Color(activeProfile.foregroundColor)
    val accent = Color(activeProfile.accentColor)
    val secondary = Color(activeProfile.ansiColors.getOrElse(2) { 0xFF34D399 })
    val tertiary = Color(activeProfile.ansiColors.getOrElse(5) { 0xFFC084FC })
    val errorColor = Color(activeProfile.ansiColors.getOrElse(1) { 0xFFFB7185 })
    val isLightChrome = isLightThemeChrome(activeProfile)
    val isDark = !isLightChrome

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            view.context.findActivity()?.window?.let { window ->
                val controller = WindowCompat.getInsetsController(window, view)
                controller.isAppearanceLightStatusBars = isLightChrome
                controller.isAppearanceLightNavigationBars = isLightChrome
            }
        }
    }

    val colorScheme = if (isDark) {
        val surface = blendColors(bgColor, Color.White, 0.06f)
        val surfaceContainer = blendColors(bgColor, Color.White, 0.10f)
        val surfaceVariant = blendColors(bgColor, Color.White, 0.14f)
        val outline = blendColors(bgColor, fgColor, 0.22f)
        darkColorScheme(
            primary = accent,
            onPrimary = if (accent.luminance() > 0.5f) Color(0xFF0A0E14) else Color.White,
            primaryContainer = blendColors(bgColor, accent, 0.24f),
            onPrimaryContainer = fgColor,
            secondary = secondary,
            onSecondary = Color(0xFF081410),
            secondaryContainer = blendColors(bgColor, secondary, 0.20f),
            onSecondaryContainer = fgColor,
            tertiary = tertiary,
            background = bgColor,
            onBackground = fgColor,
            surface = surface,
            onSurface = fgColor,
            surfaceVariant = surfaceVariant,
            onSurfaceVariant = fgColor.copy(alpha = 0.72f),
            surfaceContainer = surfaceContainer,
            surfaceContainerHigh = surfaceVariant,
            outline = outline,
            outlineVariant = outline.copy(alpha = 0.55f),
            error = errorColor,
            onError = Color.White
        )
    } else {
        val surface = blendColors(bgColor, Color.Black, 0.03f)
        val surfaceContainer = blendColors(bgColor, Color.Black, 0.06f)
        val surfaceVariant = blendColors(bgColor, Color.Black, 0.10f)
        val outline = blendColors(bgColor, fgColor, 0.22f)
        lightColorScheme(
            primary = accent,
            onPrimary = Color.White,
            primaryContainer = blendColors(bgColor, accent, 0.16f),
            onPrimaryContainer = fgColor,
            secondary = secondary,
            onSecondary = Color.White,
            secondaryContainer = blendColors(bgColor, secondary, 0.16f),
            onSecondaryContainer = fgColor,
            tertiary = tertiary,
            background = bgColor,
            onBackground = fgColor,
            surface = surface,
            onSurface = fgColor,
            surfaceVariant = surfaceVariant,
            onSurfaceVariant = fgColor.copy(alpha = 0.72f),
            surfaceContainer = surfaceContainer,
            surfaceContainerHigh = surfaceVariant,
            outline = outline,
            outlineVariant = outline.copy(alpha = 0.55f),
            error = errorColor,
            onError = Color.White
        )
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        shapes = TermixShapes,
        content = content
    )
}

private fun blendColors(base: Color, overlay: Color, ratio: Float): Color {
    val inv = 1f - ratio
    return Color(
        red = base.red * inv + overlay.red * ratio,
        green = base.green * inv + overlay.green * ratio,
        blue = base.blue * inv + overlay.blue * ratio,
        alpha = 1f
    )
}
