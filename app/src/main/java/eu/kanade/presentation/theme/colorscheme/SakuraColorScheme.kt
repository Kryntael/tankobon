package eu.kanade.presentation.theme.colorscheme

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color

/**
 * Soft cherry-blossom palette balancing dusty rose accents with warm cream and deep plum surfaces.
 */
internal object SakuraColorScheme : BaseColorScheme() {

    override val darkScheme = darkColorScheme(
        primary = Color(0xFFF2A4BC),
        onPrimary = Color(0xFF4D1528),
        primaryContainer = Color(0xFF772D46),
        onPrimaryContainer = Color(0xFFFFD9E3),
        inversePrimary = Color(0xFFAD4466),
        secondary = Color(0xFFDFB3C1),
        onSecondary = Color(0xFF3E222D),
        secondaryContainer = Color(0xFF563743),
        onSecondaryContainer = Color(0xFFFBD8E3),
        tertiary = Color(0xFFC4BCE8),
        onTertiary = Color(0xFF2B234D),
        tertiaryContainer = Color(0xFF433B69),
        onTertiaryContainer = Color(0xFFE5DFFF),
        background = Color(0xFF1C1317),
        onBackground = Color(0xFFF2E4E8),
        surface = Color(0xFF1C1317),
        onSurface = Color(0xFFF2E4E8),
        surfaceVariant = Color(0xFF302329),
        onSurfaceVariant = Color(0xFFD8C2CA),
        surfaceTint = Color(0xFFF2A4BC),
        inverseSurface = Color(0xFFF2E4E8),
        inverseOnSurface = Color(0xFF302329),
        outline = Color(0xFF9C868E),
        outlineVariant = Color(0xFF4D3B42),
        error = Color(0xFFFFB4AB),
        onError = Color(0xFF690005),
        errorContainer = Color(0xFF93000A),
        onErrorContainer = Color(0xFFFFDAD6),
        surfaceContainerLowest = Color(0xFF160E12),
        surfaceContainerLow = Color(0xFF241A1F),
        surfaceContainer = Color(0xFF2A1F24),
        surfaceContainerHigh = Color(0xFF35292F),
        surfaceContainerHighest = Color(0xFF403339),
    )

    override val lightScheme = lightColorScheme(
        primary = Color(0xFFAD4466),
        onPrimary = Color(0xFFFFFFFF),
        primaryContainer = Color(0xFFFFD9E3),
        onPrimaryContainer = Color(0xFF3E0A1D),
        inversePrimary = Color(0xFFF2A4BC),
        secondary = Color(0xFF7B5060),
        onSecondary = Color(0xFFFFFFFF),
        secondaryContainer = Color(0xFFF9DAE4),
        onSecondaryContainer = Color(0xFF2E121D),
        tertiary = Color(0xFF5C5482),
        onTertiary = Color(0xFFFFFFFF),
        tertiaryContainer = Color(0xFFE5DFFF),
        onTertiaryContainer = Color(0xFF1A143A),
        background = Color(0xFFFDF5F7),
        onBackground = Color(0xFF26181E),
        surface = Color(0xFFFDF5F7),
        onSurface = Color(0xFF26181E),
        surfaceVariant = Color(0xFFF2DFE5),
        onSurfaceVariant = Color(0xFF523F47),
        surfaceTint = Color(0xFFAD4466),
        inverseSurface = Color(0xFF3A2930),
        inverseOnSurface = Color(0xFFFCEFF3),
        outline = Color(0xFF846D76),
        outlineVariant = Color(0xFFDDC7CE),
        error = Color(0xFFBA1A1A),
        onError = Color(0xFFFFFFFF),
        errorContainer = Color(0xFFFFDAD6),
        onErrorContainer = Color(0xFF410002),
        surfaceContainerLowest = Color(0xFFFFFAFB),
        surfaceContainerLow = Color(0xFFF9EDF1),
        surfaceContainer = Color(0xFFF4E5EA),
        surfaceContainerHigh = Color(0xFFEEDDE3),
        surfaceContainerHighest = Color(0xFFE8D5DC),
    )
}
