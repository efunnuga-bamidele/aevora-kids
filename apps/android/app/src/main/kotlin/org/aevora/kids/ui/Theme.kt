package org.aevora.kids.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Family colours (apps/parent/public/icons/icon.svg): green #12724a and yellow #f5c542. */
object Brand {
    val Green = Color(0xFF12724A)
    val Yellow = Color(0xFFF5C542)
    /** Page background, also res/values/colors.xml window_background so launch shows no white flash. */
    val Cream = Color(0xFFFFFAF0)
}

// Light only: the app is the same warm page in system dark mode, like the launch window behind it.
private val KidsColors = lightColorScheme(
    primary = Brand.Green,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD5F2E2),
    onPrimaryContainer = Color(0xFF07391F),
    secondary = Brand.Yellow,
    onSecondary = Color(0xFF3A2E00),
    secondaryContainer = Color(0xFFFFEFBF),
    onSecondaryContainer = Color(0xFF3A2E00),
    tertiary = Color(0xFF4A55A2),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFE2E5FF),
    onTertiaryContainer = Color(0xFF18215E),
    error = Color(0xFFB3261E),
    onError = Color.White,
    errorContainer = Color(0xFFFDE3E0),
    onErrorContainer = Color(0xFF5C0F0A),
    background = Brand.Cream,
    onBackground = Color(0xFF1F1B13),
    surface = Brand.Cream,
    onSurface = Color(0xFF1F1B13),
    surfaceVariant = Color(0xFFF3EBD9),
    onSurfaceVariant = Color(0xFF4D4637),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFFFF6E5),
    surfaceContainer = Color(0xFFFBF1DE),
    surfaceContainerHigh = Color(0xFFF6ECD8),
    surfaceContainerHighest = Color(0xFFF0E6D2),
    outline = Color(0xFF8A8170),
    outlineVariant = Color(0xFFE2D8C3),
)

// The system font, a size up and bolder than the defaults: easier for young readers.
private val KidsType = Typography().run {
    copy(
        headlineLarge = headlineLarge.copy(fontWeight = FontWeight.ExtraBold),
        headlineMedium = headlineMedium.copy(fontWeight = FontWeight.ExtraBold),
        headlineSmall = headlineSmall.copy(fontWeight = FontWeight.Bold),
        titleLarge = titleLarge.copy(fontWeight = FontWeight.Bold),
        titleMedium = titleMedium.copy(fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.Bold),
        bodyLarge = bodyLarge.copy(fontSize = 18.sp, lineHeight = 26.sp),
        bodyMedium = bodyMedium.copy(fontSize = 16.sp, lineHeight = 22.sp),
        labelLarge = labelLarge.copy(fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.Bold),
    )
}

private val KidsShapes = Shapes(
    extraSmall = RoundedCornerShape(10.dp),
    small = RoundedCornerShape(14.dp),
    medium = RoundedCornerShape(20.dp),
    large = RoundedCornerShape(28.dp),
    extraLarge = RoundedCornerShape(32.dp),
)

@Composable
fun AevoraKidsTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = KidsColors, typography = KidsType, shapes = KidsShapes, content = content)
}
