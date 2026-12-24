package eu.kanade.presentation.theme.colorscheme

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color

/**
 * Calm botanical palette inspired by stone-ground matcha, soft cream, and deep forest moss.
 */
internal object MatchaColorScheme : BaseColorScheme() {

    override val darkScheme = darkColorScheme(
        primary = Color(0xFFA6CA8F),
        onPrimary = Color(0xFF1A330E),
        primaryContainer = Color(0xFF334E24),
        onPrimaryContainer = Color(0xFFD3EFC0),
        inversePrimary = Color(0xFF4D6B3C),
        secondary = Color(0xFFCEC0A4),
        onSecondary = Color(0xFF342C1A),
        secondaryContainer = Color(0xFF4B422E),
        onSecondaryContainer = Color(0xFFEADEC4),
        tertiary = Color(0xFF8FC8C0),
        onTertiary = Color(0xFF0A332F),
        tertiaryContainer = Color(0xFF234D48),
        onTertiaryContainer = Color(0xFFC0ECE5),
        background = Color(0xFF141A12),
        onBackground = Color(0xFFE1E8DC),
        surface = Color(0xFF141A12),
        onSurface = Color(0xFFE1E8DC),
        surfaceVariant = Color(0xFF262E22),
        onSurfaceVariant = Color(0xFFC4CEC0),
        surfaceTint = Color(0xFFA6CA8F),
        inverseSurface = Color(0xFFE1E8DC),
        inverseOnSurface = Color(0xFF262E22),
        outline = Color(0xFF8A9485),
        outlineVariant = Color(0xFF404A3B),
        error = Color(0xFFFFB4AB),
        onError = Color(0xFF690005),
        errorContainer = Color(0xFF93000A),
        onErrorContainer = Color(0xFFFFDAD6),
        surfaceContainerLowest = Color(0xFF0F140D),
        surfaceContainerLow = Color(0xFF1B2218),
        surfaceContainer = Color(0xFF20271D),
        surfaceContainerHigh = Color(0xFF2A3226),
        surfaceContainerHighest = Color(0xFF343D30),
    )

    override val lightScheme = lightColorScheme(
        primary = Color(0xFF4D6B3C),
        onPrimary = Color(0xFFFFFFFF),
        primaryContainer = Color(0xFFD3EFC0),
        onPrimaryContainer = Color(0xFF122308),
        inversePrimary = Color(0xFFA6CA8F),
        secondary = Color(0xFF6B5F47),
        onSecondary = Color(0xFFFFFFFF),
        secondaryContainer = Color(0xFFEDE2CC),
        onSecondaryContainer = Color(0xFF261E0F),
        tertiary = Color(0xFF3F6A64),
        onTertiary = Color(0xFFFFFFFF),
        tertiaryContainer = Color(0xFFC6EAE4),
        onTertiaryContainer = Color(0xFF0A2420),
        background = Color(0xFFF5F7F0),
        onBackground = Color(0xFF1B2418),
        surface = Color(0xFFF5F7F0),
        onSurface = Color(0xFF1B2418),
        surfaceVariant = Color(0xFFE1E7DA),
        onSurfaceVariant = Color(0xFF414A3B),
        surfaceTint = Color(0xFF4D6B3C),
        inverseSurface = Color(0xFF2E362A),
        inverseOnSurface = Color(0xFFEDF2E7),
        outline = Color(0xFF707A69),
        outlineVariant = Color(0xFFC8D0BF),
        error = Color(0xFFBA1A1A),
        onError = Color(0xFFFFFFFF),
        errorContainer = Color(0xFFFFDAD6),
        onErrorContainer = Color(0xFF410002),
        surfaceContainerLowest = Color(0xFFFCFDF9),
        surfaceContainerLow = Color(0xFFEFF3E8),
        surfaceContainer = Color(0xFFE8EDE1),
        surfaceContainerHigh = Color(0xFFE1E7D9),
        surfaceContainerHighest = Color(0xFFDAE1D1),
    )
}
