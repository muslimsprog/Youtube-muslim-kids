package org.naslnoor.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.shape.RoundedCornerShape
import org.naslnoor.R
import org.naslnoor.core.ThemeMode

private val light = lightColorScheme(
    primary = Color(0xFF166557), onPrimary = Color.White,
    primaryContainer = Color(0xFFD2EBE2), onPrimaryContainer = Color(0xFF123E35),
    secondary = Color(0xFF4B645D), secondaryContainer = Color(0xFFE4EFE9),
    onSecondaryContainer = Color(0xFF203F37), tertiary = Color(0xFF865421),
    tertiaryContainer = Color(0xFFF8E8D3), onTertiaryContainer = Color(0xFF5A3414),
    surface = Color(0xFFF8F7F2), background = Color(0xFFF8F7F2),
    surfaceContainer = Color(0xFFEFEEE7), surfaceContainerHigh = Color(0xFFEAEAE2),
    surfaceContainerHighest = Color(0xFFE4E8DF), onSurface = Color(0xFF172723),
    onSurfaceVariant = Color(0xFF515D56), outline = Color(0xFF6E7D75), outlineVariant = Color(0xFFCCD7CF)
)

private val dark = darkColorScheme(
    primary = Color(0xFF99D9C0), onPrimary = Color(0xFF123E35),
    primaryContainer = Color(0xFF255145), onPrimaryContainer = Color(0xFFD4F2E7),
    secondary = Color(0xFFB4CDC2), secondaryContainer = Color(0xFF253E36),
    onSecondaryContainer = Color(0xFFD3E8DF), tertiary = Color(0xFFF3BA73),
    tertiaryContainer = Color(0xFF4A3725), onTertiaryContainer = Color(0xFFFFD9AC),
    surface = Color(0xFF141B19), background = Color(0xFF141B19),
    surfaceContainer = Color(0xFF1E2925), surfaceContainerHigh = Color(0xFF263530),
    surfaceContainerHighest = Color(0xFF30413B), onSurface = Color(0xFFE2EEE8),
    onSurfaceVariant = Color(0xFFB9C9C1), outline = Color(0xFF899A91), outlineVariant = Color(0xFF3D5047)
)

@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
private val font = FontFamily(
    Font(R.font.vazirmatn, FontWeight.Normal, variationSettings = FontVariation.Settings(FontVariation.weight(400))),
    Font(R.font.vazirmatn, FontWeight.Medium, variationSettings = FontVariation.Settings(FontVariation.weight(500))),
    Font(R.font.vazirmatn, FontWeight.SemiBold, variationSettings = FontVariation.Settings(FontVariation.weight(600))),
    Font(R.font.vazirmatn, FontWeight.Bold, variationSettings = FontVariation.Settings(FontVariation.weight(700)))
)

private val type = Typography().run {
    copy(headlineLarge = headlineLarge.copy(fontFamily = font, fontWeight = FontWeight.Bold),
        headlineMedium = headlineMedium.copy(fontFamily = font, fontWeight = FontWeight.Bold),
        headlineSmall = headlineSmall.copy(fontFamily = font, fontWeight = FontWeight.Bold),
        titleLarge = titleLarge.copy(fontFamily = font, fontWeight = FontWeight.Bold),
        titleMedium = titleMedium.copy(fontFamily = font, fontWeight = FontWeight.SemiBold),
        titleSmall = titleSmall.copy(fontFamily = font, fontWeight = FontWeight.Medium),
        bodyLarge = bodyLarge.copy(fontFamily = font), bodyMedium = bodyMedium.copy(fontFamily = font),
        bodySmall = bodySmall.copy(fontFamily = font), labelLarge = labelLarge.copy(fontFamily = font),
        labelMedium = labelMedium.copy(fontFamily = font), labelSmall = labelSmall.copy(fontFamily = font))
}

@Composable
fun NoorTheme(mode: ThemeMode, content: @Composable () -> Unit) {
    val system = isSystemInDarkTheme()
    val darkMode = mode == ThemeMode.DARK || (mode == ThemeMode.SYSTEM && system)
    MaterialTheme(colorScheme = if (darkMode) dark else light, typography = type,
        shapes = Shapes(small = RoundedCornerShape(10.dp), medium = RoundedCornerShape(16.dp),
            large = RoundedCornerShape(22.dp), extraLarge = RoundedCornerShape(28.dp)), content = content)
}
