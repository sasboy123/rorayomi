package eu.kanade.presentation.theme.colorscheme

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color

/**
 * SY-specific file
 * Default Rorayomi palette: deep obsidian-slate surfaces paired with a coral-rose accent.
 */
internal object RorayomiColorScheme : BaseColorScheme() {

    override val darkScheme = darkColorScheme(
        primary = Color(0xFFFF6B81),
        onPrimary = Color(0xFF2A0009),
        primaryContainer = Color(0xFF4A1B27),
        onPrimaryContainer = Color(0xFFFFB3BF),
        secondary = Color(0xFFFF6B81),
        onSecondary = Color(0xFF2A0009),
        secondaryContainer = Color(0xFF451F2A),
        onSecondaryContainer = Color(0xFFFFCCD4),
        tertiary = Color(0xFF7C8CFF),
        onTertiary = Color(0xFF0A1040),
        tertiaryContainer = Color(0xFF222B5E),
        onTertiaryContainer = Color(0xFFC5CEFF),
        error = Color(0xFFFF5F6D),
        onError = Color(0xFF2B0007),
        errorContainer = Color(0xFF5C1520),
        onErrorContainer = Color(0xFFFFC1C6),
        background = Color(0xFF0F1117),
        onBackground = Color(0xFFECEEF4),
        surface = Color(0xFF0F1117),
        onSurface = Color(0xFFECEEF4),
        surfaceVariant = Color(0xFF1C202C),
        onSurfaceVariant = Color(0xFFA0A8BD),
        outline = Color(0xFF3D465E),
        outlineVariant = Color(0xFF2D3447),
        scrim = Color(0xFF000000),
        inverseSurface = Color(0xFFECEEF4),
        inverseOnSurface = Color(0xFF151821),
        inversePrimary = Color(0xFFD93654),
        surfaceDim = Color(0xFF0F1117),
        surfaceBright = Color(0xFF293042),
        surfaceContainerLowest = Color(0xFF0C0E13),
        surfaceContainerLow = Color(0xFF13161E),
        surfaceContainer = Color(0xFF161922),
        surfaceContainerHigh = Color(0xFF1C202C),
        surfaceContainerHighest = Color(0xFF232838),
    )

    override val lightScheme = lightColorScheme(
        primary = Color(0xFFD93654),
        onPrimary = Color(0xFFFFFFFF),
        primaryContainer = Color(0xFFFFE2E7),
        onPrimaryContainer = Color(0xFF8F1630),
        secondary = Color(0xFFD93654),
        onSecondary = Color(0xFFFFFFFF),
        secondaryContainer = Color(0xFFFFD9E0),
        onSecondaryContainer = Color(0xFF7D1028),
        tertiary = Color(0xFF4A5BE6),
        onTertiary = Color(0xFFFFFFFF),
        tertiaryContainer = Color(0xFFE0E4FF),
        onTertiaryContainer = Color(0xFF14227A),
        error = Color(0xFFC62828),
        onError = Color(0xFFFFFFFF),
        errorContainer = Color(0xFFFFDAD6),
        onErrorContainer = Color(0xFF410002),
        background = Color(0xFFF6F7FB),
        onBackground = Color(0xFF151821),
        surface = Color(0xFFF6F7FB),
        onSurface = Color(0xFF151821),
        surfaceVariant = Color(0xFFEEF0F7),
        onSurfaceVariant = Color(0xFF525B70),
        outline = Color(0xFF8B93A7),
        outlineVariant = Color(0xFFCFD5E3),
        scrim = Color(0xFF000000),
        inverseSurface = Color(0xFF232838),
        inverseOnSurface = Color(0xFFECEEF4),
        inversePrimary = Color(0xFFFF6B81),
        surfaceDim = Color(0xFFDADEEB),
        surfaceBright = Color(0xFFFFFFFF),
        surfaceContainerLowest = Color(0xFFFFFFFF),
        surfaceContainerLow = Color(0xFFF1F3F8),
        surfaceContainer = Color(0xFFFFFFFF),
        surfaceContainerHigh = Color(0xFFEEF0F7),
        surfaceContainerHighest = Color(0xFFE3E6F0),
    )
}
