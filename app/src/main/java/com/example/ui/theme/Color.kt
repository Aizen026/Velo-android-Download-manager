package com.example.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

enum class ThemeMode(val label: String) {
    DARK("Dark Glass"),
    LIGHT("Light Glass"),
    SYSTEM("System")
}

enum class AccentPreset(
    val key: String,
    val label: String,
    val darkPrimary: Color,
    val lightPrimary: Color,
    val darkContainer: Color,
    val lightContainer: Color,
    val secondaryStream: Color,
    val tertiaryStream: Color
) {
    TEAL(
        key = "teal",
        label = "Arctic Teal",
        darkPrimary = Color(0xFF22D3EE),
        lightPrimary = Color(0xFF0891B2),
        darkContainer = Color(0xFF0C3544),
        lightContainer = Color(0xFFCFFAFE),
        secondaryStream = Color(0xFF818CF8),
        tertiaryStream = Color(0xFF34D399)
    ),
    INDIGO(
        key = "indigo",
        label = "Indigo Pulse",
        darkPrimary = Color(0xFF818CF8),
        lightPrimary = Color(0xFF4F46E5),
        darkContainer = Color(0xFF1F2254),
        lightContainer = Color(0xFFE0E7FF),
        secondaryStream = Color(0xFF22D3EE),
        tertiaryStream = Color(0xFFF472B6)
    ),
    MINT(
        key = "mint",
        label = "Mint Velocity",
        darkPrimary = Color(0xFF34D399),
        lightPrimary = Color(0xFF059669),
        darkContainer = Color(0xFF0A3628),
        lightContainer = Color(0xFFD1FAE5),
        secondaryStream = Color(0xFF22D3EE),
        tertiaryStream = Color(0xFF818CF8)
    ),
    AMBER(
        key = "amber",
        label = "Amber Drive",
        darkPrimary = Color(0xFFFBBF24),
        lightPrimary = Color(0xFFD97706),
        darkContainer = Color(0xFF422C07),
        lightContainer = Color(0xFFFEF3C7),
        secondaryStream = Color(0xFFFB7185),
        tertiaryStream = Color(0xFF22D3EE)
    ),
    CORAL(
        key = "coral",
        label = "Coral Flare",
        darkPrimary = Color(0xFFFB7185),
        lightPrimary = Color(0xFFE11D48),
        darkContainer = Color(0xFF4A1221),
        lightContainer = Color(0xFFFFE4E6),
        secondaryStream = Color(0xFF818CF8),
        tertiaryStream = Color(0xFFFBBF24)
    );

    companion object {
        fun fromKey(key: String?): AccentPreset =
            entries.firstOrNull { it.key == key } ?: TEAL
    }
}

// Obsidian Dark Base Tokens
val ObsidianCanvas = Color(0xFF080B12)
val ObsidianSurface = Color(0xFF101622)
val ObsidianSurfaceVariant = Color(0xFF182234)
val ObsidianOnSurface = Color(0xFFF4F7FC)
val ObsidianOnSurfaceMuted = Color(0xFFA6B5CB)
val ObsidianOutline = Color(0xFF28354C)

// Alabaster Light Base Tokens
val AlabasterCanvas = Color(0xFFF3F6FB)
val AlabasterSurface = Color(0xFFFFFFFF)
val AlabasterSurfaceVariant = Color(0xFFE7EEF7)
val AlabasterOnSurface = Color(0xFF0E1726)
val AlabasterOnSurfaceMuted = Color(0xFF52627A)
val AlabasterOutline = Color(0xFFCBD7E6)

// Semantic Status Tokens
val StreamSuccessDark = Color(0xFF34D399)
val StreamSuccessLight = Color(0xFF059669)
val StreamWarningDark = Color(0xFFFBBF24)
val StreamWarningLight = Color(0xFFD97706)
val StreamErrorDark = Color(0xFFFB7185)
val StreamErrorLight = Color(0xFFE11D48)

@Immutable
data class GlassExtendedColors(
    val isDark: Boolean,
    val glassSurface: Color,
    val glassSurfaceElevated: Color,
    val glassBorder: Color,
    val glassHighlight: Color,
    val ambientGlowPrimary: Color,
    val ambientGlowSecondary: Color,
    val ambientGlowTertiary: Color,
    val success: Color,
    val warning: Color,
    val danger: Color,
    val lanePalette: List<Color>
)
