package eu.kanade.presentation.theme.colorscheme

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color

/**
 * Bookish sepia and burnt-amber palette inspired by printed novels and Google Play Books sepia mode.
 */
internal object AmberInkColorScheme : BaseColorScheme() {

    override val darkScheme = darkColorScheme(
        primary = Color(0xFFE8B27A),
        onPrimary = Color(0xFF452707),
        primaryContainer = Color(0xFF6B3E13),
        onPrimaryContainer = Color(0xFFFFDDBB),
        inversePrimary = Color(0xFF8F511A),
        secondary = Color(0xFFD4C0A1),
        onSecondary = Color(0xFF382D1B),
        secondaryContainer = Color(0xFF51432D),
        onSecondaryContainer = Color(0xFFF1E0C4),
        tertiary = Color(0xFF8EBDC4),
        onTertiary = Color(0xFF0E3238),
        tertiaryContainer = Color(0xFF244C52),
        onTertiaryContainer = Color(0xFFBFE6EC),
        background = Color(0xFF1B1510),
        onBackground = Color(0xFFEDE1CE),
        surface = Color(0xFF1B1510),
        onSurface = Color(0xFFEDE1CE),
        surfaceVariant = Color(0xFF2E251D),
        onSurfaceVariant = Color(0xFFD6C6B2),
        surfaceTint = Color(0xFFE8B27A),
        inverseSurface = Color(0xFFEDE1CE),
        inverseOnSurface = Color(0xFF2E251D),
        outline = Color(0xFF9E8D79),
        outlineVariant = Color(0xFF4D4033),
        error = Color(0xFFFFB4AB),
        onError = Color(0xFF690005),
        errorContainer = Color(0xFF93000A),
        onErrorContainer = Color(0xFFFFDAD6),
        surfaceContainerLowest = Color(0xFF140F0B),
        surfaceContainerLow = Color(0xFF231C16),
        surfaceContainer = Color(0xFF29211A),
        surfaceContainerHigh = Color(0xFF342A22),
        surfaceContainerHighest = Color(0xFF3F342B),
    )

    override val lightScheme = lightColorScheme(
        primary = Color(0xFF8F511A),
        onPrimary = Color(0xFFFFFFFF),
        primaryContainer = Color(0xFFF9D9B8),
        onPrimaryContainer = Color(0xFF311600),
        inversePrimary = Color(0xFFE8B27A),
        secondary = Color(0xFF6E5B3E),
        onSecondary = Color(0xFFFFFFFF),
        secondaryContainer = Color(0xFFEFE1C6),
        onSecondaryContainer = Color(0xFF261C0A),
        tertiary = Color(0xFF3B6268),
        onTertiary = Color(0xFFFFFFFF),
        tertiaryContainer = Color(0xFFC1E5EB),
        onTertiaryContainer = Color(0xFF0A2226),
        background = Color(0xFFF4ECD8),
        onBackground = Color(0xFF2B2118),
        surface = Color(0xFFF4ECD8),
        onSurface = Color(0xFF2B2118),
        surfaceVariant = Color(0xFFE7DBC0),
        onSurfaceVariant = Color(0xFF524435),
        surfaceTint = Color(0xFF8F511A),
        inverseSurface = Color(0xFF3B3025),
        inverseOnSurface = Color(0xFFF6EFE0),
        outline = Color(0xFF80705B),
        outlineVariant = Color(0xFFD4C6AA),
        error = Color(0xFFBA1A1A),
        onError = Color(0xFFFFFFFF),
        errorContainer = Color(0xFFFFDAD6),
        onErrorContainer = Color(0xFF410002),
        surfaceContainerLowest = Color(0xFFFCF7EB),
        surfaceContainerLow = Color(0xFFF0E6CF),
        surfaceContainer = Color(0xFFEBE0C6),
        surfaceContainerHigh = Color(0xFFE4D8BC),
        surfaceContainerHighest = Color(0xFFDDD0B2),
    )
}
