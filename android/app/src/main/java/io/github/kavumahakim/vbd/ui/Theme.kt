package io.github.kavumahakim.vbd.ui

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import io.github.kavumahakim.vbd.SettingsStore
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

// Phones before Android 12 have no wallpaper colours, so they get a full
// tonal palette generated from the app's blue, every container role included.
private val LightFallback = lightColorScheme(
    primary = Color(0xFF415F91), onPrimary = Color.White,
    primaryContainer = Color(0xFFD6E3FF), onPrimaryContainer = Color(0xFF001B3E),
    secondary = Color(0xFF565F71), onSecondary = Color.White,
    secondaryContainer = Color(0xFFDAE2F9), onSecondaryContainer = Color(0xFF131C2B),
    tertiary = Color(0xFF705575), onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFAD8FD), onTertiaryContainer = Color(0xFF28132E),
    background = Color(0xFFF9F9FF), onBackground = Color(0xFF191C20),
    surface = Color(0xFFF9F9FF), onSurface = Color(0xFF191C20),
    surfaceVariant = Color(0xFFE0E2EC), onSurfaceVariant = Color(0xFF44474E),
    outline = Color(0xFF74777F), outlineVariant = Color(0xFFC4C6D0),
    surfaceContainerLowest = Color(0xFFFFFFFF), surfaceContainerLow = Color(0xFFF3F3FA),
    surfaceContainer = Color(0xFFEDEDF4), surfaceContainerHigh = Color(0xFFE7E8EE),
    surfaceContainerHighest = Color(0xFFE2E2E9),
)

private val DarkFallback = darkColorScheme(
    primary = Color(0xFFAAC7FF), onPrimary = Color(0xFF0A305F),
    primaryContainer = Color(0xFF284777), onPrimaryContainer = Color(0xFFD6E3FF),
    secondary = Color(0xFFBEC6DC), onSecondary = Color(0xFF283141),
    secondaryContainer = Color(0xFF3E4759), onSecondaryContainer = Color(0xFFDAE2F9),
    tertiary = Color(0xFFDDBCE0), onTertiary = Color(0xFF3F2844),
    tertiaryContainer = Color(0xFF573E5C), onTertiaryContainer = Color(0xFFFAD8FD),
    background = Color(0xFF111318), onBackground = Color(0xFFE2E2E9),
    surface = Color(0xFF111318), onSurface = Color(0xFFE2E2E9),
    surfaceVariant = Color(0xFF44474E), onSurfaceVariant = Color(0xFFC4C6D0),
    outline = Color(0xFF8E9099), outlineVariant = Color(0xFF44474E),
    surfaceContainerLowest = Color(0xFF0C0E13), surfaceContainerLow = Color(0xFF191C20),
    surfaceContainer = Color(0xFF1D2024), surfaceContainerHigh = Color(0xFF282A2F),
    surfaceContainerHighest = Color(0xFF33353A),
)

private val RoundShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(32.dp),
)

/** The primary tones of one accent colour, for light and dark mode. */
class Accent(
    val name: String,
    val light: List<Color>,   // primary, onPrimary, primaryContainer, onPrimaryContainer
    val dark: List<Color>,
)

private fun tones(vararg argb: Long) = argb.map { Color(it) }

/** The accent colours Settings offers, besides following the wallpaper. */
val Accents: Map<String, Accent> = linkedMapOf(
    "blue" to Accent("Blue", tones(0xFF415F91, 0xFFFFFFFF, 0xFFD6E3FF, 0xFF001B3E),
        tones(0xFFAAC7FF, 0xFF0A305F, 0xFF284777, 0xFFD6E3FF)),
    "purple" to Accent("Purple", tones(0xFF6750A4, 0xFFFFFFFF, 0xFFEADDFF, 0xFF21005D),
        tones(0xFFD0BCFF, 0xFF381E72, 0xFF4F378B, 0xFFEADDFF)),
    "pink" to Accent("Pink", tones(0xFF8E4957, 0xFFFFFFFF, 0xFFFFD9DE, 0xFF3B0716),
        tones(0xFFFFB2BE, 0xFF561D2A, 0xFF72333F, 0xFFFFD9DE)),
    "red" to Accent("Red", tones(0xFF8F4C38, 0xFFFFFFFF, 0xFFFFDBD1, 0xFF3A0B01),
        tones(0xFFFFB5A0, 0xFF561F0F, 0xFF723523, 0xFFFFDBD1)),
    "orange" to Accent("Orange", tones(0xFF8B5000, 0xFFFFFFFF, 0xFFFFDCBE, 0xFF2C1600),
        tones(0xFFFFB870, 0xFF4A2800, 0xFF693C00, 0xFFFFDCBE)),
    "green" to Accent("Green", tones(0xFF4C662B, 0xFFFFFFFF, 0xFFCDEDA3, 0xFF102000),
        tones(0xFFB1D18A, 0xFF1F3701, 0xFF354E16, 0xFFCDEDA3)),
    "teal" to Accent("Teal", tones(0xFF006A6A, 0xFFFFFFFF, 0xFF9CF1F0, 0xFF002020),
        tones(0xFF80D5D4, 0xFF003737, 0xFF004F4F, 0xFF9CF1F0)),
)

/** True where the phone can lend its wallpaper colours (Android 12+). */
val wallpaperColorsAvailable: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

private fun ColorScheme.withAccent(a: Accent, dark: Boolean): ColorScheme {
    val (p, onP, pc, onPc) = if (dark) a.dark else a.light
    // The navigation bar and chips use the secondary container: tint it to match.
    return copy(primary = p, onPrimary = onP, primaryContainer = pc, onPrimaryContainer = onPc,
        secondaryContainer = pc, onSecondaryContainer = onPc, surfaceTint = p, inversePrimary = if (dark) a.light[0] else a.dark[0])
}

private fun ColorScheme.pureBlack(): ColorScheme = copy(
    background = Color.Black, surface = Color.Black,
    surfaceContainerLowest = Color.Black, surfaceContainerLow = Color(0xFF0A0A0C),
    surfaceContainer = Color(0xFF111114), surfaceContainerHigh = Color(0xFF1A1A1E),
    surfaceContainerHighest = Color(0xFF242428),
)

@Composable
fun VbdTheme(content: @Composable () -> Unit) {
    val settings by SettingsStore.state.collectAsState()
    val dark = when (settings.themeMode) {
        "light" -> false
        "dark" -> true
        else -> isSystemInDarkTheme()
    }
    val context = LocalContext.current
    val accent = Accents[settings.accent]
    var scheme = when {
        // Android 12+ can take its colours from the wallpaper, like the rest of the phone.
        accent == null && wallpaperColorsAvailable ->
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dark -> DarkFallback
        else -> LightFallback
    }
    if (accent != null) scheme = scheme.withAccent(accent, dark)
    if (dark && settings.pureBlack) scheme = scheme.pureBlack()
    MaterialTheme(colorScheme = scheme, shapes = RoundShapes, content = content)
}

/** A row of colour swatches; the chosen one carries a tick. */
@Composable
fun AccentPicker(selected: String, onSelect: (String) -> Unit, modifier: Modifier = Modifier) {
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val choices = buildList {
        if (wallpaperColorsAvailable) add(Triple("wallpaper", "Wallpaper", null as Color?))
        Accents.forEach { (key, a) -> add(Triple(key, a.name, if (dark) a.dark[0] else a.light[0])) }
    }
    // Before Android 12 "wallpaper" cannot apply, so blue (the default look) shows as chosen.
    val current = if (selected == "wallpaper" && !wallpaperColorsAvailable) "blue" else selected
    Row(
        modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        for ((key, label, color) in choices) {
            val chosen = key == current
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Box(
                    Modifier.size(48.dp).clip(CircleShape)
                        .background(
                            if (color != null) SolidColor(color)
                            else Brush.sweepGradient(listOf(Color(0xFF6750A4), Color(0xFF006A6A),
                                Color(0xFF4C662B), Color(0xFF8B5000), Color(0xFF8E4957), Color(0xFF6750A4))),
                        )
                        .border(if (chosen) 3.dp else 1.dp,
                            if (chosen) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outlineVariant,
                            CircleShape)
                        .clickable { onSelect(key) }
                        .semantics { contentDescription = "$label colour" + if (chosen) ", selected" else "" },
                    contentAlignment = Alignment.Center,
                ) {
                    if (chosen) Icon(Icons.Rounded.Check, null,
                        tint = if (color == null || color.luminance() < 0.5f) Color.White else Color.Black)
                }
                Text(label, style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
            }
        }
    }
}
