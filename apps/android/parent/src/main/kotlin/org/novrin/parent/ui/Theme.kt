package org.novrin.parent.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp
import org.novrin.parent.Tab
import org.novrin.parent.domain.Devices

/** Brand colours, as on the website (apps/parent/app/globals.css). */
val BrandGreen = Color(0xFF12724A)
val BrandYellow = Color(0xFFF5C542)

private val Light = lightColorScheme(
    primary = BrandGreen, onPrimary = Color.White,
    primaryContainer = Color(0xFFD5EBDE), onPrimaryContainer = Color(0xFF0D5A3A),
    secondary = Color(0xFF39433D), tertiary = BrandYellow, onTertiary = Color(0xFF3A2A00),
    background = Color(0xFFF7F7F4), onBackground = Color(0xFF1B221E),
    surface = Color.White, onSurface = Color(0xFF1B221E),
    surfaceVariant = Color(0xFFF1F2EE), onSurfaceVariant = Color(0xFF56615B),
    surfaceContainer = Color.White, surfaceContainerHigh = Color.White, surfaceContainerLow = Color.White,
    outline = Color(0xFFC6CDC7), outlineVariant = Color(0xFFE3E6E1),
    error = Color(0xFFB3261E),
)

private val Dark = darkColorScheme(
    primary = Color(0xFF7BD8A8), onPrimary = Color(0xFF003822),
    primaryContainer = Color(0xFF0D5A3A), onPrimaryContainer = Color(0xFFD5EBDE),
    secondary = Color(0xFFC0C9C3), tertiary = BrandYellow, onTertiary = Color(0xFF3A2A00),
    background = Color(0xFF111714), onBackground = Color(0xFFE2E8E3),
    surface = Color(0xFF1A211D), onSurface = Color(0xFFE2E8E3),
    surfaceVariant = Color(0xFF242C27), onSurfaceVariant = Color(0xFFA9B4AD),
    surfaceContainer = Color(0xFF1A211D), surfaceContainerHigh = Color(0xFF202823), surfaceContainerLow = Color(0xFF1A211D),
    outline = Color(0xFF56615B), outlineVariant = Color(0xFF2E3832),
    error = Color(0xFFF2B8B5),
)

@Composable
fun NovrinTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) Dark else Light, content = content)
}

/** Text and background for a status chip, like the website's .status ok / warn / danger / muted. */
@Composable
@ReadOnlyComposable
fun toneColors(tone: Devices.Tone): Pair<Color, Color> {
    val dark = isSystemInDarkTheme()
    return when (tone) {
        Devices.Tone.OK -> if (dark) Color(0xFF9FE0BE) to Color(0xFF173A28) else Color(0xFF0F6A44) to Color(0xFFE9F5EE)
        Devices.Tone.WARN -> if (dark) Color(0xFFFFD58A) to Color(0xFF3D2E10) else Color(0xFF8A4B00) to Color(0xFFFFF4DC)
        Devices.Tone.DANGER -> if (dark) Color(0xFFF2B8B5) to Color(0xFF4A1B18) else Color(0xFFB3261E) to Color(0xFFFDECEB)
        Devices.Tone.MUTED -> MaterialTheme.colorScheme.onSurfaceVariant to MaterialTheme.colorScheme.surfaceVariant
    }
}

/** The website's line icons (components/icons.tsx): 24-unit grid, 2-unit round strokes. */
private fun lineIcon(name: String, vararg paths: String, filled: Boolean = false): ImageVector =
    ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
        for (d in paths) {
            if (filled) {
                addPath(addPathNodes(d), fill = SolidColor(Color.Black))
            } else {
                addPath(
                    addPathNodes(d), stroke = SolidColor(Color.Black), strokeLineWidth = 2f,
                    strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
                )
            }
        }
    }.build()

object Icons {
    val Home = lineIcon("home", "M3 10.5 12 3l9 7.5V20a1 1 0 0 1-1 1h-5v-6H9v6H4a1 1 0 0 1-1-1z")
    val Device = lineIcon("device", "M9 2.5h6a2.5 2.5 0 0 1 2.5 2.5v14a2.5 2.5 0 0 1-2.5 2.5H9a2.5 2.5 0 0 1-2.5-2.5V5A2.5 2.5 0 0 1 9 2.5z", "M11 18h2")
    val Inbox = lineIcon("inbox", "M5 4h14l2 9v6a1 1 0 0 1-1 1H4a1 1 0 0 1-1-1v-6z", "M3 13h5l1.5 2.5h5L16 13h5")
    val Children = lineIcon(
        "children", "M12.5 8a3.5 3.5 0 1 1-7 0a3.5 3.5 0 1 1 7 0z", "M2.5 20c.6-3.6 3.2-6 6.5-6s5.9 2.4 6.5 6",
        "M19.5 8.5a2.5 2.5 0 1 1-5 0a2.5 2.5 0 1 1 5 0z", "M16.5 13.7c2.6.3 4.4 2.5 5 6.3",
    )
    val More = lineIcon(
        "more", "M6.2 12a1.2 1.2 0 1 1-2.4 0a1.2 1.2 0 1 1 2.4 0z", "M13.2 12a1.2 1.2 0 1 1-2.4 0a1.2 1.2 0 1 1 2.4 0z",
        "M20.2 12a1.2 1.2 0 1 1-2.4 0a1.2 1.2 0 1 1 2.4 0z", filled = true,
    )

    val Back = lineIcon("back", "M19 12H5", "M12 19l-7-7 7-7")
    val Chevron = lineIcon("chevron", "M9 6l6 6-6 6")

    fun of(tab: Tab) = when (tab) {
        Tab.HOME -> Home
        Tab.CHILDREN -> Children
        Tab.DEVICES -> Device
        Tab.REQUESTS -> Inbox
        Tab.MORE -> More
    }
}
