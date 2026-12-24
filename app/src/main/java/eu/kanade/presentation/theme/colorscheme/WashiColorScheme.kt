package eu.kanade.presentation.theme.colorscheme

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color

/**
 * Signature Tankobon palette inspired by warm Japanese washi paper, sumi ink, and vermilion hanko seals.
 */
internal object WashiColorScheme : BaseColorScheme() {

    override val darkScheme = darkColorScheme(
        primary = Color(0xFFF28B80),
        onPrimary = Color(0xFF47110C),
        primaryContainer = Color(0xFF7D251C),
        onPrimaryContainer = Color(0xFFFFDAD5),
        inversePrimary = Color(0xFFB83227),
        secondary = Color(0xFFD9A773),
        onSecondary = Color(0xFF3E2610),
        secondaryContainer = Color(0xFF563A20),
        onSecondaryContainer = Color(0xFFFFDFC1),
        tertiary = Color(0xFF8FB59B),
        onTertiary = Color(0xFF143322),
        tertiaryContainer = Color(0xFF2E4D39),
        onTertiaryContainer = Color(0xFFCDE9D5),
        background = Color(0xFF181412),
        onBackground = Color(0xFFF0E6D6),
        surface = Color(0xFF181412),
        onSurface = Color(0xFFF0E6D6),
        surfaceVariant = Color(0xFF2B2420),
        onSurfaceVariant = Color(0xFFD8CBB8),
        surfaceTint = Color(0xFFF28B80),
        inverseSurface = Color(0xFFF0E6D6),
        inverseOnSurface = Color(0xFF2B2420),
        outline = Color(0xFF9C8E7D),
        outlineVariant = Color(0xFF4B4036),
        error = Color(0xFFFFB4AB),
        onError = Color(0xFF690005),
        errorContainer = Color(0xFF93000A),
        onErrorContainer = Color(0xFFFFDAD6),
        surfaceContainerLowest = Color(0xFF120F0D),
        surfaceContainerLow = Color(0xFF201A17),
        surfaceContainer = Color(0xFF26201C),
        surfaceContainerHigh = Color(0xFF312924),
        surfaceContainerHighest = Color(0xFF3C332D),
    )

    override val lightScheme = lightColorScheme(
        primary = Color(0xFFB83227),
        onPrimary = Color(0xFFFFFFFF),
        primaryContainer = Color(0xFFFFDAD5),
        onPrimaryContainer = Color(0xFF410A06),
        inversePrimary = Color(0xFFF28B80),
        secondary = Color(0xFF8C5A2B),
        onSecondary = Color(0xFFFFFFFF),
        secondaryContainer = Color(0xFFF5E0C8),
        onSecondaryContainer = Color(0xFF311B07),
        tertiary = Color(0xFF4E6E58),
        onTertiary = Color(0xFFFFFFFF),
        tertiaryContainer = Color(0xFFD0E8D7),
        onTertiaryContainer = Color(0xFF102418),
        background = Color(0xFFFBF6EC),
        onBackground = Color(0xFF1D1815),
        surface = Color(0xFFFBF6EC),
        onSurface = Color(0xFF1D1815),
        surfaceVariant = Color(0xFFECE2D0),
        onSurfaceVariant = Color(0xFF4E4337),
        surfaceTint = Color(0xFFB83227),
        inverseSurface = Color(0xFF322B25),
        inverseOnSurface = Color(0xFFF6EFE2),
        outline = Color(0xFF7D7061),
        outlineVariant = Color(0xFFD7CBB7),
        error = Color(0xFFBA1A1A),
        onError = Color(0xFFFFFFFF),
        errorContainer = Color(0xFFFFDAD6),
        onErrorContainer = Color(0xFF410002),
        surfaceContainerLowest = Color(0xFFFFFCF7),
        surfaceContainerLow = Color(0xFFF7F0E4),
        surfaceContainer = Color(0xFFF1E8D9),
        surfaceContainerHigh = Color(0xFFEBE1D0),
        surfaceContainerHighest = Color(0xFFE4D9C6),
    )
}
