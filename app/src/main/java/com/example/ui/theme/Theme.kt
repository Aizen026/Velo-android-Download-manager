package com.example.ui.theme

import android.app.Activity
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat

val LocalGlassColors = staticCompositionLocalOf {
    GlassExtendedColors(
        isDark = true,
        glassSurface = Color(0xCC101724),
        glassSurfaceElevated = Color(0xE0172133),
        glassBorder = Color(0x28FFFFFF),
        glassHighlight = Color(0x18FFFFFF),
        ambientGlowPrimary = Color(0xFF22D3EE),
        ambientGlowSecondary = Color(0xFF818CF8),
        ambientGlowTertiary = Color(0xFF34D399),
        success = StreamSuccessDark,
        warning = StreamWarningDark,
        danger = StreamErrorDark,
        lanePalette = listOf(
            Color(0xFF22D3EE),
            Color(0xFF818CF8),
            Color(0xFF34D399),
            Color(0xFF38BDF8),
            Color(0xFFA78BFA),
            Color(0xFF2DD4BF)
        )
    )
}

private val SlipstreamShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

@Composable
fun SlipstreamTheme(
    themeMode: ThemeMode = ThemeMode.DARK,
    accent: AccentPreset = AccentPreset.TEAL,
    content: @Composable () -> Unit
) {
    val useDark = when (themeMode) {
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
    }

    val primaryColor by animateColorAsState(
        targetValue = if (useDark) accent.darkPrimary else accent.lightPrimary,
        animationSpec = tween(260),
        label = "stream_primary"
    )
    val primaryContainer by animateColorAsState(
        targetValue = if (useDark) accent.darkContainer else accent.lightContainer,
        animationSpec = tween(260),
        label = "stream_primary_container"
    )
    val secondaryStream by animateColorAsState(
        targetValue = accent.secondaryStream,
        animationSpec = tween(260),
        label = "stream_secondary"
    )
    val tertiaryStream by animateColorAsState(
        targetValue = accent.tertiaryStream,
        animationSpec = tween(260),
        label = "stream_tertiary"
    )

    val colorScheme = if (useDark) {
        darkColorScheme(
            primary = primaryColor,
            onPrimary = Color(0xFF04131B),
            primaryContainer = primaryContainer,
            onPrimaryContainer = primaryColor,
            secondary = secondaryStream,
            onSecondary = Color(0xFF0A0618),
            tertiary = tertiaryStream,
            background = ObsidianCanvas,
            onBackground = ObsidianOnSurface,
            surface = ObsidianSurface,
            onSurface = ObsidianOnSurface,
            surfaceVariant = ObsidianSurfaceVariant,
            onSurfaceVariant = ObsidianOnSurfaceMuted,
            outline = ObsidianOutline,
            outlineVariant = Color(0xFF1E293B),
            error = StreamErrorDark,
            onError = Color(0xFF2B0610)
        )
    } else {
        lightColorScheme(
            primary = primaryColor,
            onPrimary = Color.White,
            primaryContainer = primaryContainer,
            onPrimaryContainer = primaryColor,
            secondary = secondaryStream,
            onSecondary = Color.White,
            tertiary = tertiaryStream,
            background = AlabasterCanvas,
            onBackground = AlabasterOnSurface,
            surface = AlabasterSurface,
            onSurface = AlabasterOnSurface,
            surfaceVariant = AlabasterSurfaceVariant,
            onSurfaceVariant = AlabasterOnSurfaceMuted,
            outline = AlabasterOutline,
            outlineVariant = Color(0xFFDCE5F0),
            error = StreamErrorLight,
            onError = Color.White
        )
    }

    val extendedColors = if (useDark) {
        GlassExtendedColors(
            isDark = true,
            glassSurface = Color(0xFF10151E),
            glassSurfaceElevated = Color(0xFF151C28),
            glassBorder = Color(0x1CFFFFFF),
            glassHighlight = Color(0x0CFFFFFF),
            ambientGlowPrimary = primaryColor,
            ambientGlowSecondary = secondaryStream,
            ambientGlowTertiary = tertiaryStream,
            success = StreamSuccessDark,
            warning = StreamWarningDark,
            danger = StreamErrorDark,
            lanePalette = listOf(
                primaryColor,
                secondaryStream,
                tertiaryStream,
                primaryColor.copy(alpha = 0.78f),
                secondaryStream.copy(alpha = 0.82f),
                tertiaryStream.copy(alpha = 0.82f)
            )
        )
    } else {
        GlassExtendedColors(
            isDark = false,
            glassSurface = Color(0xFFFFFFFF),
            glassSurfaceElevated = Color(0xFFFAFCFF),
            glassBorder = Color(0xFFE2E8F0),
            glassHighlight = Color(0x66FFFFFF),
            ambientGlowPrimary = primaryColor,
            ambientGlowSecondary = secondaryStream,
            ambientGlowTertiary = tertiaryStream,
            success = StreamSuccessLight,
            warning = StreamWarningLight,
            danger = StreamErrorLight,
            lanePalette = listOf(
                primaryColor,
                secondaryStream,
                tertiaryStream,
                primaryColor.copy(alpha = 0.75f),
                secondaryStream.copy(alpha = 0.78f),
                tertiaryStream.copy(alpha = 0.78f)
            )
        )
    }

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !useDark
                isAppearanceLightNavigationBars = !useDark
            }
        }
    }

    CompositionLocalProvider(
        LocalGlassColors provides extendedColors,
        LocalContentColor provides colorScheme.onBackground
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = SlipstreamTypography,
            shapes = SlipstreamShapes,
            content = content
        )
    }
}
