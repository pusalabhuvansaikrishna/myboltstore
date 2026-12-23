package com.myprivatestore.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/** Brand colours: black + lime, matching the lightning-bolt launcher icon. */
object BrandColors {
    val Lime = Color(0xFFC1E328)
    val Black = Color(0xFF000000)
    /** Dark olive-black background of the launcher icon; used behind the in-app brand mark. */
    val IconBackground = Color(0xFF35372C)
}

/**
 * The app always uses its black brand theme (no light variant and no dynamic colour, which would
 * replace the brand colours). Primary = lime, so filled Install/Update buttons, progress
 * indicators, switches and highlights are lime, with black text on lime for strong contrast.
 */
private val BrandColorScheme = darkColorScheme(
    primary = BrandColors.Lime,
    onPrimary = BrandColors.Black,
    primaryContainer = Color(0xFF2E3608),
    onPrimaryContainer = Color(0xFFE0F58F),
    inversePrimary = Color(0xFF55650A),
    secondary = Color(0xFFC9CCBD),
    onSecondary = BrandColors.Black,
    secondaryContainer = Color(0xFF242622),
    onSecondaryContainer = Color(0xFFE4E6DA),
    tertiary = Color(0xFFFFD56B),
    onTertiary = BrandColors.Black,
    tertiaryContainer = Color(0xFF3A3000),
    onTertiaryContainer = Color(0xFFFFE597),
    background = BrandColors.Black,
    onBackground = Color(0xFFEDEDED),
    surface = BrandColors.Black,
    onSurface = Color(0xFFEDEDED),
    surfaceVariant = Color(0xFF1C1D1A),
    onSurfaceVariant = Color(0xFFB9BBB0),
    surfaceTint = BrandColors.Lime,
    surfaceDim = BrandColors.Black,
    surfaceBright = Color(0xFF2A2B27),
    surfaceContainerLowest = BrandColors.Black,
    surfaceContainerLow = Color(0xFF0D0D0C),
    surfaceContainer = Color(0xFF121311),
    surfaceContainerHigh = Color(0xFF171816),
    surfaceContainerHighest = Color(0xFF1D1E1B),
    outline = Color(0xFF5C5E55),
    outlineVariant = Color(0xFF34362F),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF3D0B08),
    onErrorContainer = Color(0xFFFFDAD6),
)

@Composable
fun MyPrivateStoreTheme(content: @Composable () -> Unit) {
    // Material 3 default typography uses sp units, so it follows the user's font scale.
    MaterialTheme(colorScheme = BrandColorScheme, typography = Typography(), content = content)
}
